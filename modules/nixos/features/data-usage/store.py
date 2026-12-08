"""data-usage store: the collector's SQLite history (/var/lib/data-usage).

Written only by the root collector; read by the user CLI. Mode 0640, the
user's group. `ts` columns are epoch seconds at a minute boundary; rows
older than ROLLUP_AFTER are merged into the hour they fall in.
"""
import os
import sqlite3
from dataclasses import astuple, dataclass, fields
from datetime import date, datetime, timedelta
from pathlib import Path
from typing import Optional

ROLLUP_AFTER = 14 * 86400
REMOTES_KEEP = 90 * 86400  # remote prefixes are for explaining recent days
GB = 1_000_000_000

SCHEMA = """
CREATE TABLE IF NOT EXISTS consumers (
  id INTEGER PRIMARY KEY, boot TEXT, cgroup_id INTEGER, kind TEXT, name TEXT,
  thread_id TEXT, session_id TEXT, cwd TEXT, config_dir TEXT,
  ci_job TEXT, ci_ref TEXT, ci_project TEXT, image TEXT, first_seen INTEGER,
  UNIQUE (boot, cgroup_id, kind, name, thread_id, session_id)
);
CREATE TABLE IF NOT EXISTS traffic (
  ts INTEGER, quota INTEGER, conn TEXT, consumer INTEGER, program TEXT,
  rclass TEXT, peer TEXT, tx INTEGER, rx INTEGER,
  PRIMARY KEY (ts, consumer, program, rclass, peer, conn, quota)
);
DROP INDEX IF EXISTS traffic_ts;
CREATE TABLE IF NOT EXISTS iface (
  ts INTEGER, conn TEXT, dev TEXT, quota INTEGER, tx INTEGER, rx INTEGER,
  PRIMARY KEY (ts, dev, conn, quota)
);
CREATE TABLE IF NOT EXISTS lan (
  ts INTEGER, conn TEXT, dev TEXT, quota INTEGER, tx INTEGER, rx INTEGER,
  PRIMARY KEY (ts, dev, conn, quota)
);
CREATE TABLE IF NOT EXISTS iface_last (dev TEXT PRIMARY KEY, boot TEXT, tx INTEGER, rx INTEGER);
CREATE TABLE IF NOT EXISTS remotes (
  hour INTEGER, consumer INTEGER, prefix TEXT, tx INTEGER, rx INTEGER,
  PRIMARY KEY (hour, consumer, prefix)
);
CREATE TABLE IF NOT EXISTS backfill (
  day TEXT, dev TEXT, tx INTEGER, rx INTEGER, PRIMARY KEY (day, dev)
);
CREATE TABLE IF NOT EXISTS tokens_root (
  session_id TEXT, day TEXT, input INTEGER, cache_read INTEGER,
  cache_write INTEGER, output INTEGER, cwd TEXT, PRIMARY KEY (session_id, day)
);
CREATE TABLE IF NOT EXISTS offsets_root (file TEXT PRIMARY KEY, pos INTEGER, last_id TEXT);
CREATE TABLE IF NOT EXISTS tokens_root_hourly (
  src TEXT, hour INTEGER, model TEXT, input INTEGER, cache_read INTEGER,
  cache_write INTEGER, output INTEGER, PRIMARY KEY (src, hour, model)
);
"""


@dataclass
class Consumer:
    cgroup_id: int
    kind: str  # thread | container | unit | unknown
    name: str
    thread_id: Optional[str] = None
    session_id: Optional[str] = None
    cwd: Optional[str] = None
    config_dir: Optional[str] = None
    ci_job: Optional[str] = None
    ci_ref: Optional[str] = None
    ci_project: Optional[str] = None
    image: Optional[str] = None


def scope_sql(scope: str, traffic: bool = False, alias: str = ""):
    """(WHERE fragment, args) for a scope: "all" (every network), "quota", or
    "net:<connection>" (that connection's non-quota minutes). For the traffic
    table, scopes other than the quota keep internet bytes only (the quota
    flag already means public)."""
    a = f"{alias}." if alias else ""
    if scope == "quota":
        return f"{a}quota = 1", ()
    if scope.startswith("net:"):
        where, args = f"{a}quota = 0 AND {a}conn = ?", (scope[4:],)
    else:
        where, args = "1 = 1", ()
    if traffic:
        where += f" AND {a}rclass = 'public'"
    return where, args


def scope_label(scope: str) -> str:
    if scope == "quota":
        return "home · quota"
    if scope.startswith("net:"):
        return scope[4:] or "no connection"
    return "Every network"


def _local_day(ts: int) -> date:
    return datetime.fromtimestamp(ts).date()


class Store:
    def __init__(self, path: Path, readonly: bool = False):
        self.path = Path(path)
        if readonly:
            self.db = sqlite3.connect(f"file:{self.path}?mode=ro", uri=True, timeout=5)
            return
        self.path.parent.mkdir(parents=True, exist_ok=True)
        old = os.umask(0o027)
        try:
            self.db = sqlite3.connect(self.path, timeout=10)
        finally:
            os.umask(old)
        os.chmod(self.path, 0o640)
        # Rollback journal, not WAL: the user's group only reads, and WAL
        # readers need a writable -shm file.
        self._migrate()
        self.db.executescript(SCHEMA)
        self.db.commit()

    def _migrate(self):
        """iface/lan keys gained `quota` (a rollup must not merge quota and
        non-quota rows): rebuild tables created with the old key."""
        for table in ("iface", "lan"):
            cols = self.db.execute(f"PRAGMA table_info({table})").fetchall()
            if cols and not any(c[1] == "quota" and c[5] for c in cols):
                with self.db:
                    self.db.execute(f"ALTER TABLE {table} RENAME TO {table}_old")
                    self.db.execute(f"CREATE TABLE {table} (ts INTEGER, conn TEXT, dev TEXT, quota INTEGER, "
                                    "tx INTEGER, rx INTEGER, PRIMARY KEY (ts, dev, conn, quota))")
                    self.db.execute(f"INSERT INTO {table} SELECT ts, conn, dev, quota, tx, rx FROM {table}_old")
                    self.db.execute(f"DROP TABLE {table}_old")

    def close(self):
        self.db.close()

    # ------------------------------------------------------------ writes
    def consumer_id(self, c: Consumer, boot: str, now: int = 0) -> int:
        key = (boot, c.cgroup_id, c.kind, c.name, c.thread_id, c.session_id)
        row = self.db.execute(
            "SELECT id FROM consumers WHERE boot IS ? AND cgroup_id IS ? AND kind IS ? AND name IS ? "
            "AND thread_id IS ? AND session_id IS ?", key).fetchone()
        if row:
            return row[0]
        cols = [f.name for f in fields(Consumer)]
        cur = self.db.execute(
            f"INSERT INTO consumers (boot, {', '.join(cols)}, first_seen) VALUES (?, {', '.join('?' * len(cols))}, ?)",
            (boot, *astuple(c), now))
        self.db.commit()
        return cur.lastrowid

    def upsert_traffic(self, rows):
        self.db.executemany(
            "INSERT INTO traffic (ts, quota, conn, consumer, program, rclass, peer, tx, rx) VALUES (?,?,?,?,?,?,?,?,?) "
            "ON CONFLICT DO UPDATE SET tx = tx + excluded.tx, rx = rx + excluded.rx", rows)
        self.db.commit()

    def upsert_iface(self, ts, conn, dev, quota, tx, rx):
        self.db.execute(
            "INSERT INTO iface (ts, conn, dev, quota, tx, rx) VALUES (?,?,?,?,?,?) "
            "ON CONFLICT DO UPDATE SET tx = tx + excluded.tx, rx = rx + excluded.rx",
            (ts, conn, dev, quota, tx, rx))
        self.db.commit()

    def upsert_lan(self, ts, conn, dev, quota, tx, rx):
        """Socket bytes to the default-route device's own subnets: on the
        interface counters, but not quota (LAN copies, a LAN tailnet path)."""
        self.db.execute(
            "INSERT INTO lan (ts, conn, dev, quota, tx, rx) VALUES (?,?,?,?,?,?) "
            "ON CONFLICT DO UPDATE SET tx = tx + excluded.tx, rx = rx + excluded.rx",
            (ts, conn, dev, quota, tx, rx))
        self.db.commit()

    def iface_last(self, dev, boot):
        row = self.db.execute("SELECT tx, rx FROM iface_last WHERE dev = ? AND boot = ?", (dev, boot)).fetchone()
        return tuple(row) if row else None

    def set_iface_last(self, dev, boot, tx, rx):
        self.db.execute("INSERT OR REPLACE INTO iface_last (dev, boot, tx, rx) VALUES (?,?,?,?)", (dev, boot, tx, rx))
        self.db.commit()

    def upsert_remotes(self, rows):
        self.db.executemany(
            "INSERT INTO remotes (hour, consumer, prefix, tx, rx) VALUES (?,?,?,?,?) "
            "ON CONFLICT DO UPDATE SET tx = tx + excluded.tx, rx = rx + excluded.rx", rows)
        self.db.commit()

    def add_backfill(self, day: str, dev: str, tx: int, rx: int):
        self.db.execute("INSERT OR REPLACE INTO backfill (day, dev, tx, rx) VALUES (?,?,?,?)", (day, dev, tx, rx))
        self.db.commit()

    def rollup(self, now: int):
        cut = now - ROLLUP_AFTER
        with self.db:
            self.db.execute("DELETE FROM remotes WHERE hour < ?", (now - REMOTES_KEEP,))
            self.db.execute(
                "CREATE TEMP TABLE IF NOT EXISTS t_roll AS SELECT * FROM traffic WHERE 0")
            self.db.execute("DELETE FROM t_roll")
            self.db.execute(
                "INSERT INTO t_roll SELECT ts - ts % 3600, quota, conn, consumer, program, rclass, peer, sum(tx), sum(rx) "
                "FROM traffic WHERE ts < ? AND ts % 3600 != 0 GROUP BY 1, 2, 3, 4, 5, 6, 7", (cut,))
            self.db.execute("DELETE FROM traffic WHERE ts < ? AND ts % 3600 != 0", (cut,))
            self.db.execute(
                "INSERT INTO traffic SELECT * FROM t_roll WHERE 1 "
                "ON CONFLICT DO UPDATE SET tx = tx + excluded.tx, rx = rx + excluded.rx")
            for table in ("iface", "lan"):
                self.db.execute(f"CREATE TEMP TABLE IF NOT EXISTS {table}_roll AS SELECT * FROM {table} WHERE 0")
                self.db.execute(f"DELETE FROM {table}_roll")
                self.db.execute(
                    f"INSERT INTO {table}_roll SELECT ts - ts % 3600, conn, dev, quota, sum(tx), sum(rx) "
                    f"FROM {table} WHERE ts < ? AND ts % 3600 != 0 GROUP BY 1, 2, 3, 4", (cut,))
                self.db.execute(f"DELETE FROM {table} WHERE ts < ? AND ts % 3600 != 0", (cut,))
                self.db.execute(
                    f"INSERT INTO {table} SELECT * FROM {table}_roll WHERE 1 "
                    "ON CONFLICT DO UPDATE SET tx = tx + excluded.tx, rx = rx + excluded.rx")

    # ------------------------------------------------------------ reads
    def daily_gb(self, today: date, days: int, scope: str = "quota"):
        """GB per local day in `scope` (interface counters minus LAN); for the
        quota and every network, days with no tracked minute fall back to the
        vnstat backfill."""
        start = today - timedelta(days=days - 1)
        lo = int(datetime.combine(start, datetime.min.time()).timestamp())
        where, args = scope_sql(scope)
        out = {}
        for ts, tx, rx in self.db.execute(f"SELECT ts, tx, rx FROM iface WHERE {where} AND ts >= ?", (*args, lo)):
            d = _local_day(ts)
            out[d] = out.get(d, 0.0) + (tx + rx) / GB
        for ts, tx, rx in self.db.execute(f"SELECT ts, tx, rx FROM lan WHERE {where} AND ts >= ?", (*args, lo)):
            d = _local_day(ts)
            out[d] = max(out.get(d, 0.0) - (tx + rx) / GB, 0.0)
        if scope not in ("quota", "all"):
            return out
        tracked = {_local_day(ts) for (ts,) in self.db.execute("SELECT ts FROM iface WHERE ts >= ?", (lo,))}
        for day, tx, rx in self.db.execute("SELECT day, sum(tx), sum(rx) FROM backfill GROUP BY day"):
            d = date.fromisoformat(day)
            if start <= d <= today and d not in tracked:
                out[d] = out.get(d, 0.0) + (tx + rx) / GB
        return out

    def daily_quota_gb(self, today: date, days: int):
        return self.daily_gb(today, days, "quota")

    def split(self, lo, hi, scope: str = "quota"):
        """(tx, rx) internet bytes in [lo, hi) and `scope`: interface counters minus LAN."""
        where, args = scope_sql(scope)
        q = f"SELECT coalesce(sum(tx),0), coalesce(sum(rx),0) FROM {{}} WHERE {where} AND ts >= ? AND ts < ?"
        tx, rx = self.db.execute(q.format("iface"), (*args, lo, hi)).fetchone()
        ltx, lrx = self.db.execute(q.format("lan"), (*args, lo, hi)).fetchone()
        return max(tx - ltx, 0), max(rx - lrx, 0)

    def quota_split(self, lo, hi):
        """(tx, rx) quota bytes in [lo, hi): interface counters minus LAN."""
        return self.split(lo, hi, "quota")

    def networks(self, lo, hi):
        """Internet bytes per network in [lo, hi), biggest first:
        [{"scope", "label", "quota", "tx", "rx"}]. Quota minutes are one entry
        (home Wi-Fi and the home cable alike); the rest by connection name."""
        acc = {}
        for table, sign in (("iface", 1), ("lan", -1)):
            for conn, quota, tx, rx in self.db.execute(
                    f"SELECT conn, quota, sum(tx), sum(rx) FROM {table} WHERE ts >= ? AND ts < ? GROUP BY 1, 2", (lo, hi)):
                key = "quota" if quota else f"net:{conn or ''}"
                a = acc.setdefault(key, [0, 0])
                a[0] += sign * tx
                a[1] += sign * rx
        out = [{"scope": k, "label": scope_label(k), "quota": k == "quota", "tx": max(tx, 0), "rx": max(rx, 0)}
               for k, (tx, rx) in acc.items()]
        out = [n for n in out if n["tx"] + n["rx"] > 0]
        out.sort(key=lambda n: -(n["tx"] + n["rx"]))
        return out

    def backfill_days(self):
        return {date.fromisoformat(d) for (d,) in self.db.execute("SELECT DISTINCT day FROM backfill")}
