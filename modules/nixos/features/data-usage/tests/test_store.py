import os
import stat
import sys
import tempfile
import time
import unittest
from datetime import date, datetime
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

from store import Consumer, Store  # noqa: E402


def ts_of(y, m, d, hh=12, mm=0):
    return int(datetime(y, m, d, hh, mm).timestamp())


class StoreTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.path = Path(self.tmp.name) / "usage.sqlite"
        self.s = Store(self.path)

    def tearDown(self):
        self.s.close()
        self.tmp.cleanup()

    def test_db_mode_0640(self):
        self.assertEqual(stat.S_IMODE(os.stat(self.path).st_mode), 0o640)

    def test_consumer_id_stable(self):
        c = Consumer(cgroup_id=7, kind="unit", name="nix-daemon")
        a = self.s.consumer_id(c, boot="b1")
        self.assertEqual(a, self.s.consumer_id(c, boot="b1"))
        self.assertNotEqual(a, self.s.consumer_id(c, boot="b2"))

    def test_upsert_accumulates(self):
        cid = self.s.consumer_id(Consumer(cgroup_id=1, kind="unit", name="x"), boot="b")
        row = (ts_of(2026, 12, 3), 1, "meadow", cid, "curl", "public", "", 100, 10)
        self.s.upsert_traffic([row])
        self.s.upsert_traffic([row])
        self.assertEqual(self.s.db.execute("SELECT tx, rx FROM traffic").fetchall(), [(200, 20)])

    def test_iface_accumulates_and_daily(self):
        self.s.upsert_iface(ts_of(2026, 12, 3, 10), "meadow", "wlo1", 1, 1_000_000_000, 2_000_000_000)
        self.s.upsert_iface(ts_of(2026, 12, 3, 10), "meadow", "wlo1", 1, 0, 1_000_000_000)
        self.s.upsert_iface(ts_of(2026, 12, 3, 11), "office", "wlo1", 0, 5_000_000_000, 0)
        daily = self.s.daily_quota_gb(today=date(2026, 12, 3), days=3)
        self.assertAlmostEqual(daily[date(2026, 12, 3)], 4.0)

    def test_backfill_fills_untracked_days(self):
        self.s.add_backfill("2026-12-01", "wlo1", 1_000_000_000, 9_000_000_000)
        self.s.add_backfill("2026-12-03", "wlo1", 50_000_000_000, 0)  # tracked day wins
        self.s.upsert_iface(ts_of(2026, 12, 3, 10), "meadow", "wlo1", 1, 0, 1_000_000_000)
        daily = self.s.daily_quota_gb(today=date(2026, 12, 3), days=5)
        self.assertAlmostEqual(daily[date(2026, 12, 1)], 10.0)
        self.assertAlmostEqual(daily[date(2026, 12, 3)], 1.0)
        self.assertEqual(self.s.backfill_days(), {date(2026, 12, 1), date(2026, 12, 3)})

    def test_root_tokens_scan(self):
        import tokens
        root = Path(self.tmp.name) / "agents" / "nixconf" / "claude" / "projects" / "x"
        root.mkdir(parents=True)
        (root / "s.jsonl").write_text((Path(__file__).parent / "fixtures" / "session.jsonl").read_text())
        tokens.scan(self.s.db, [root.parent.parent], tokens="tokens_root", offsets="offsets_root")
        self.assertEqual(self.s.db.execute("SELECT sum(output) FROM tokens_root").fetchone(), (15,))

    def test_lan_subtracted_from_quota(self):
        ts = ts_of(2026, 12, 3, 10)
        self.s.upsert_iface(ts, "meadow", "wlo1", 1, 1_000_000_000, 4_000_000_000)
        self.s.upsert_lan(ts, "meadow", "wlo1", 1, 0, 3_000_000_000)
        self.s.upsert_lan(ts, "office", "wlo1", 0, 0, 9_000_000_000)  # not a quota minute: ignored
        self.assertAlmostEqual(self.s.daily_quota_gb(today=date(2026, 12, 3), days=1)[date(2026, 12, 3)], 2.0)
        self.assertEqual(self.s.quota_split(ts - 60, ts + 60), (1_000_000_000, 1_000_000_000))

    def test_iface_last_roundtrip(self):
        self.assertIsNone(self.s.iface_last("wlo1", "b1"))
        self.s.set_iface_last("wlo1", "b1", 10, 20)
        self.assertEqual(self.s.iface_last("wlo1", "b1"), (10, 20))
        self.assertIsNone(self.s.iface_last("wlo1", "b2"))

    def test_rollup_keeps_quota_split(self):
        old = ts_of(2026, 11, 1, 10, 0)
        self.s.upsert_iface(old + 60, "lan", "eno2", 1, 100, 0)
        self.s.upsert_iface(old + 120, "lan", "eno2", 0, 900, 0)
        self.s.rollup(now=int(time.time()))
        self.assertEqual(sorted(self.s.db.execute("SELECT quota, tx FROM iface").fetchall()), [(0, 900), (1, 100)])

    def test_migrates_old_iface_key(self):
        self.s.close()
        import sqlite3
        db = sqlite3.connect(self.path)
        db.executescript("DROP TABLE iface; CREATE TABLE iface (ts INTEGER, conn TEXT, dev TEXT, quota INTEGER, "
                         "tx INTEGER, rx INTEGER, PRIMARY KEY (ts, dev, conn)); INSERT INTO iface VALUES (60,'home','wlo1',1,5,6);")
        db.commit()
        db.close()
        self.s = Store(self.path)
        self.s.upsert_iface(60, "meadow", "wlo1", 0, 1, 1)
        self.assertEqual(sorted(self.s.db.execute("SELECT quota, tx, rx FROM iface").fetchall()), [(0, 1, 1), (1, 5, 6)])

    def test_rollup_prunes_old_remotes(self):
        now = int(time.time())
        self.s.upsert_remotes([(now - 100 * 86400, 1, "1.2.3.0/24", 1, 1), (now - 3600, 1, "1.2.3.0/24", 1, 1)])
        self.s.rollup(now=now)
        self.assertEqual(self.s.db.execute("SELECT count(*) FROM remotes").fetchone(), (1,))

    def test_rollup(self):
        cid = self.s.consumer_id(Consumer(cgroup_id=1, kind="unit", name="x"), boot="b")
        old = ts_of(2026, 11, 1, 10, 0)
        self.s.upsert_traffic([(old + 60, 1, "meadow", cid, "a", "public", "", 5, 1),
                               (old + 120, 1, "meadow", cid, "a", "public", "", 7, 2)])
        self.s.upsert_iface(old + 60, "meadow", "wlo1", 1, 10, 10)
        self.s.upsert_iface(old + 120, "meadow", "wlo1", 1, 10, 10)
        recent = int(time.time()) // 60 * 60
        self.s.upsert_traffic([(recent, 1, "meadow", cid, "a", "public", "", 3, 3)])
        self.s.rollup(now=recent)
        rows = self.s.db.execute("SELECT ts, tx, rx FROM traffic ORDER BY ts").fetchall()
        self.assertEqual(rows, [(old, 12, 3), (recent, 3, 3)])
        self.assertEqual(self.s.db.execute("SELECT ts, tx, rx FROM iface").fetchall(), [(old, 20, 20)])


if __name__ == "__main__":
    unittest.main()
