"""Claude token counts from transcripts (`<config dir>/projects/**/*.jsonl`).

Incremental: each file is read from its last offset, complete lines only.
Claude Code writes one line per content block of a response, all carrying the
same message id and usage, so consecutive lines with the same id count once.
Shared by the user DB (~/.claude*, userdb.py) and the root collector
(isolation-mode agents under /var/lib/agents/*/claude).

Two tables from the same lines: per (session, day), for the thread views, and
per (config dir, UTC hour, model), for `data-usage limits` (tokens against
the subscription's usage %). The hourly one only fills from lines read after
it was added: no backfill, the usage % it is compared with starts then too.
"""
import json
import os
import stat
import time
from datetime import datetime
from pathlib import Path

FIELDS = ("input_tokens", "cache_read_input_tokens", "cache_creation_input_tokens", "output_tokens")
SCHEMA = """
CREATE TABLE IF NOT EXISTS {tokens} (
  session_id TEXT, day TEXT, input INTEGER, cache_read INTEGER,
  cache_write INTEGER, output INTEGER, cwd TEXT, PRIMARY KEY (session_id, day)
);
CREATE TABLE IF NOT EXISTS {offsets} (file TEXT PRIMARY KEY, pos INTEGER, last_id TEXT);
CREATE TABLE IF NOT EXISTS {hourly} (
  src TEXT, hour INTEGER, model TEXT, input INTEGER, cache_read INTEGER,
  cache_write INTEGER, output INTEGER, PRIMARY KEY (src, hour, model)
);
"""
HOURLY = {"tokens": "tokens_hourly", "tokens_root": "tokens_root_hourly"}


def _when(ts: str):
    """(local day, UTC hour start in epoch seconds) of a transcript timestamp."""
    try:
        t = datetime.fromisoformat(ts.replace("Z", "+00:00"))
        if t.tzinfo is None:
            t = t.astimezone()
    except (ValueError, AttributeError):
        t = datetime.now().astimezone()
    return t.astimezone().date().isoformat(), int(t.timestamp()) // 3600 * 3600


CAP = 16 * 1024 * 1024  # bytes read per file per pass: a huge or sparse file can't exhaust memory


def _int(v) -> int:
    return v if isinstance(v, int) and not isinstance(v, bool) and v >= 0 else 0


def _str(v):
    return v if isinstance(v, str) else None


def _read(path: Path, pos: int, cap: int):
    """Bytes from `pos`, at most `cap`; regular files only, never following a
    symlink and never blocking on a FIFO (agent users write these dirs)."""
    fd = os.open(path, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
    try:
        if not stat.S_ISREG(os.fstat(fd).st_mode):
            return None
        os.lseek(fd, pos, os.SEEK_SET)
        return os.read(fd, cap)
    finally:
        os.close(fd)


def iter_usage(path: Path, pos: int, last_id, cap: int = CAP):
    """([(session, day, input, cache_read, cache_write, output, cwd, hour, model)], new pos, last id).
    Malformed lines are skipped; types are checked (the files are untrusted)."""
    data = _read(path, pos, cap)
    if not data:
        return [], pos, last_id
    end = data.rfind(b"\n") + 1  # complete lines only
    out = []
    for raw in data[:end].splitlines():
        try:
            ev = json.loads(raw)
        except ValueError:
            continue
        if not isinstance(ev, dict) or ev.get("type") != "assistant":
            continue
        msg = ev.get("message")
        usage = msg.get("usage") if isinstance(msg, dict) else None
        if not isinstance(usage, dict):
            continue
        mid = _str(msg.get("id"))
        if mid and mid == last_id:
            continue
        last_id = mid
        day, hour = _when(_str(ev.get("timestamp")))
        out.append((_str(ev.get("sessionId")) or path.stem, day,
                    *(_int(usage.get(k)) for k in FIELDS), _str(ev.get("cwd")),
                    hour, _str(msg.get("model")) or "unknown"))
    return out, pos + end, last_id


def _files(base: Path):
    """*.jsonl under base: regular files only, no symlinked dirs or files."""
    for root, dirs, files in os.walk(base, followlinks=False):
        for name in files:
            if name.endswith(".jsonl"):
                p = Path(root) / name
                try:
                    if stat.S_ISREG(os.lstat(p).st_mode):
                        yield p
                except OSError:
                    continue


def scan(db, roots, tokens="tokens", offsets="offsets"):
    """Scan every transcript under `roots` into `db` (sqlite3 connection).
    Reads and parses outside the write transaction; one short commit per
    changed file, so the collector's own writes never wait long."""
    hourly = HOURLY[tokens]
    db.executescript(SCHEMA.format(tokens=tokens, offsets=offsets, hourly=hourly))
    for root in roots:
        src = str(root)
        base = Path(root) / "projects"
        if not base.is_dir():
            continue
        for path in _files(base):
            key = str(path)
            row = db.execute(f"SELECT pos, last_id FROM {offsets} WHERE file = ?", (key,)).fetchone()
            pos, last_id = row if row else (0, None)
            try:
                size = os.lstat(path).st_size
                if size == pos and row:
                    continue  # unchanged
                if size < pos:  # rewritten: start over
                    pos, last_id = 0, None
                recs, pos, last_id = iter_usage(path, pos, last_id)
            except (OSError, ValueError):
                continue
            try:
                with db:
                    for rec in recs:
                        db.execute(
                            f"INSERT INTO {tokens} (session_id, day, input, cache_read, cache_write, output, cwd) "
                            "VALUES (?,?,?,?,?,?,?) ON CONFLICT DO UPDATE SET input = input + excluded.input, "
                            "cache_read = cache_read + excluded.cache_read, cache_write = cache_write + excluded.cache_write, "
                            "output = output + excluded.output, cwd = coalesce(excluded.cwd, cwd)", rec[:7])
                        if not any(rec[2:6]):
                            continue  # e.g. "<synthetic>" messages: nothing used
                        db.execute(
                            f"INSERT INTO {hourly} (src, hour, model, input, cache_read, cache_write, output) "
                            "VALUES (?,?,?,?,?,?,?) ON CONFLICT DO UPDATE SET input = input + excluded.input, "
                            "cache_read = cache_read + excluded.cache_read, cache_write = cache_write + excluded.cache_write, "
                            "output = output + excluded.output", (src, rec[7], rec[8], *rec[2:6]))
                    db.execute(f"INSERT OR REPLACE INTO {offsets} (file, pos, last_id) VALUES (?,?,?)",
                               (key, pos, last_id))
            except Exception:  # noqa: BLE001 - `with db` rolled back; next file
                continue


def root_loop(db_path: Path, agents=Path("/var/lib/agents"), every=300):
    """Collector thread: isolation-mode agents' transcripts (unreadable for
    the user) into the root store."""
    import sqlite3
    db = sqlite3.connect(db_path, timeout=10)
    while True:
        try:
            scan(db, sorted(agents.glob("*/claude")), tokens="tokens_root", offsets="offsets_root")
        except Exception as e:  # noqa: BLE001 - never hold the lock, never die
            if db.in_transaction:
                db.rollback()
            print(f"data-usage-collector: token scan failed: {e}", flush=True)
        time.sleep(every)
