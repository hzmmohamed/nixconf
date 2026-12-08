import io
import json
import sqlite3
import sys
import tempfile
import unittest
import urllib.error
from contextlib import redirect_stdout
from datetime import datetime, timezone
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

import limits  # noqa: E402
import userdb  # noqa: E402
from userdb import UserDB  # noqa: E402

FIX = Path(__file__).resolve().parent / "fixtures"
TOKEN = "sk-ant-oat01-FAKE-FIXTURE-TOKEN"


def utc(d, h, m=0):
    return int(datetime(2026, 12, d, h, m, tzinfo=timezone.utc).timestamp())


def week(rise):
    """Samples every 5 min over two 5-hour windows, 05:00-10:00Z on Mon Dec 7
    and Tue Dec 8, with `rise(day, hour)` % points added per hour; and the
    same tokens every hour (1 M cache reads, 10 k output on Opus 5.5)."""
    samples, hours = [], {}
    for day in (7, 8):
        end, util = utc(day, 10), 0.0
        for h in range(5, 10):
            step = rise(day, h) / 12
            hours[utc(day, h)] = {"claude-opus-5-5": [1000, 1_000_000, 0, 10_000]}
            for m in range(0, 60, 5):
                util += step
                samples.append((utc(day, h, m) + 150, round(util, 3), end + 7 * (m % 2)))  # reset jitters
    return samples, hours


class Analysis(unittest.TestCase):
    def test_monday_peak_costs_double(self):
        samples, hours = week(lambda d, h: 8 if d == 7 and h in (6, 7) else 4)
        rep = limits.report(samples, hours)
        self.assertEqual(len(rep["windows"]), 2)
        mon, tue = rep["windows"]
        self.assertAlmostEqual(mon["pct"], 28, places=1)
        self.assertAlmostEqual(tue["pct"], 20, places=1)
        self.assertEqual(mon["cache_read"], 5_000_000)
        self.assertEqual(mon["by_model"]["claude-opus-5-5"]["output"], 50_000)
        wd = {g["key"]: g for g in rep["weekday"]}
        self.assertEqual(set(wd), {0, 1})
        # Tuesday: 1 M cache reads buy 4 %; Monday's peak hours only 2 % … per 1 %:
        self.assertAlmostEqual(wd[1]["per_pct"]["cache_read"], 250_000, delta=2000)
        self.assertLess(wd[0]["per_pct"]["cache_read"], wd[1]["per_pct"]["cache_read"])
        utc_h = {g["key"]: g for g in rep["hour_utc"]}
        self.assertEqual(set(utc_h), {5, 6, 7, 8, 9})
        # hour 06Z: Monday 8 % + Tuesday 4 % for 2 M cache reads
        self.assertAlmostEqual(utc_h[6]["pct"], 12, delta=0.5)
        self.assertAlmostEqual(utc_h[5]["per_pct"]["cache_read"], 250_000, delta=5000)

    def test_cost_weighting_is_list_price(self):
        rep = limits.report(*week(lambda d, h: 4))
        w = rep["windows"][0]
        # per hour: 1000 in x $4 + 1 M cr x $0.20 + 10 k out x $20 per MTok = 0.004 + 0.2 + 0.2
        self.assertAlmostEqual(w["usd"], 5 * 0.404, places=6)
        self.assertAlmostEqual(w["per_pct"]["usd"], 5 * 0.404 / 20, places=3)

    def test_flags(self):
        samples, hours = week(lambda d, h: 0.5)
        # tokens in an hour after Tuesday's last sample
        samples = [s for s in samples if not (s[0] >= utc(8, 9))]
        rep = limits.report(samples, hours)
        mon, tue = rep["windows"]
        self.assertIn("low", mon["flags"])
        self.assertIn("tail", tue["flags"])
        self.assertTrue(all(g["thin"] for g in rep["weekday"]))
        self.assertNotIn("few-samples", mon["flags"])
        rep = limits.report(samples[:3], hours)
        self.assertIn("few-samples", rep["windows"][0]["flags"])

    def test_window_open_at_first_sample_left_out(self):
        samples, hours = week(lambda d, h: 4)
        rep = limits.report([s for s in samples if s[0] >= utc(7, 7)], hours)
        self.assertEqual([datetime.fromtimestamp(w["start"], timezone.utc).day for w in rep["windows"]], [8])

    def test_hours_without_boundary_samples_drop_from_cells_only(self):
        samples, hours = week(lambda d, h: 4)
        samples = [s for s in samples if not utc(7, 6, 30) <= s[0] < utc(7, 7, 30)]
        a = limits.analyse(samples, hours)
        mon_cells = [c for c in a["cells"] if c["hour"] < utc(8, 0)]
        self.assertEqual(sorted(datetime.fromtimestamp(c["hour"], timezone.utc).hour for c in mon_cells), [5, 8, 9])
        self.assertEqual(sum(t[1] for t in a["windows"][0]["models"].values()), 5_000_000)

    def test_unaligned_window_takes_hours_by_midpoint(self):
        start, end = utc(7, 5, 40), utc(7, 10, 40)
        samples = [(start + 300 * i, i * 0.1, end) for i in range(61)]
        hours = {utc(7, h): {"m": [1, 0, 0, 0]} for h in range(4, 12)}
        w = limits.analyse(samples, hours)["windows"][0]
        self.assertEqual(w["models"]["m"][0], 5)  # 06..10Z (05:00's midpoint 05:30 is before the start)

    def test_text_renders(self):
        out = limits.text(limits.report(*week(lambda d, h: 4)))
        self.assertIn("by hour of day (UTC)", out)
        self.assertIn("05:00Z", out)
        self.assertIn("claude-opus-5-5", out)

    def test_prices(self):
        self.assertEqual(limits.price("claude-opus-5-5"), (4, 0.20, 5.0, 20))
        self.assertEqual(limits.price("claude-opus-4-8")[0], 5)
        self.assertEqual(limits.price("claude-sonnet-5-5-20261101")[0], 2)
        self.assertEqual(limits.price("something-new"), limits.price("claude-opus-5-5"))


RESPONSE = {
    "five_hour": {"utilization": 37.0, "resets_at": "2026-12-08T10:00:00.412+00:00"},
    "seven_day": {"utilization": 12.5, "resets_at": "2026-12-12T08:00:00+00:00"},
    "seven_day_opus": None,
    "extra_usage": {"is_enabled": False},
}


class Sampling(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.root = Path(self.tmp.name) / ".claude"
        self.root.mkdir()
        self.now = utc(8, 9)
        self.creds(self.now + 3600)
        self.db = UserDB(Path(self.tmp.name) / "user.sqlite")
        self.calls = []

    def tearDown(self):
        self.db.close()
        self.tmp.cleanup()

    def creds(self, expires):
        (self.root / ".credentials.json").write_text(json.dumps(
            {"claudeAiOauth": {"accessToken": TOKEN, "refreshToken": "r", "expiresAt": expires * 1000}}))

    def get(self, token):
        self.calls.append(token)
        return RESPONSE

    def rows(self):
        return self.db.db.execute("SELECT ts, account, kind, utilization, resets_at FROM limit_samples "
                                  "ORDER BY kind").fetchall()

    def test_parse(self):
        self.assertEqual(limits.parse(RESPONSE), [("five_hour", 37.0, utc(8, 10)),
                                                  ("seven_day", 12.5, int(datetime(2026, 12, 12, 8, tzinfo=timezone.utc).timestamp()))])
        self.assertEqual(limits.parse([]), [])
        self.assertEqual(limits.parse({"five_hour": {"utilization": "x"}}), [])
        self.assertEqual(limits.parse({"five_hour": {"utilization": 0, "resets_at": None}}), [("five_hour", 0.0, None)])

    def test_sample_and_throttle(self):
        limits.sample(self.db.db, [self.root], self.now, get=self.get)
        limits.sample(self.db.db, [self.root], self.now + 60, get=self.get)  # too soon
        self.assertEqual(self.calls, [TOKEN])
        self.assertEqual(self.rows()[0], (self.now, ".claude", "five_hour", 37.0, utc(8, 10)))
        limits.sample(self.db.db, [self.root], self.now + 300, get=self.get)
        self.assertEqual(len(self.calls), 2)

    def test_expired_or_missing_login_is_skipped(self):
        self.creds(self.now - 10)
        limits.sample(self.db.db, [self.root], self.now, get=self.get)
        (self.root / ".credentials.json").unlink()
        limits.sample(self.db.db, [self.root, Path(self.tmp.name) / "nope"], self.now, get=self.get)
        self.assertEqual((self.calls, self.rows()), ([], []))

    def test_errors_never_print_the_token(self):
        def fail(token):
            raise urllib.error.HTTPError(limits.URL, 401, f"bad {token}", {}, io.BytesIO(b""))
        out = io.StringIO()
        with redirect_stdout(out):
            limits.sample(self.db.db, [self.root], self.now, get=fail)
        self.assertIn("HTTP 401", out.getvalue())
        self.assertNotIn(TOKEN, out.getvalue())
        self.assertEqual(self.rows(), [])

    def test_request_shape(self):
        seen = {}

        class Resp(io.BytesIO):
            def __enter__(self):
                return self

            def __exit__(self, *a):
                return False

        def opener(req, timeout):
            seen.update(url=req.full_url, auth=req.get_header("Authorization"), beta=req.get_header("Anthropic-beta"))
            return Resp(json.dumps(RESPONSE).encode())
        self.assertEqual(limits.fetch(TOKEN, opener=opener), RESPONSE)
        self.assertEqual(seen, {"url": limits.URL, "auth": f"Bearer {TOKEN}", "beta": "oauth-2025-04-20"})


class HourlyTokens(unittest.TestCase):
    def test_scan_fills_hourly_by_model(self):
        with tempfile.TemporaryDirectory() as d:
            root = Path(d) / ".claude"
            (root / "projects" / "p").mkdir(parents=True)
            (root / "projects" / "p" / "s1.jsonl").write_text((FIX / "session.jsonl").read_text())
            db = UserDB(Path(d) / "user.sqlite")
            userdb.scan_transcripts(db, [root])
            rows = db.db.execute("SELECT src, hour, model, input, cache_read, cache_write, output "
                                 "FROM tokens_hourly ORDER BY hour").fetchall()
            hours = limits.hourly_tokens([(db.db, "tokens_hourly", str(root)), (db.db, "no_such_table", "%")])
            db.close()
        self.assertEqual(rows, [(str(root), utc(2, 9), "claude-opus-5-5", 10, 100, 30, 5),
                                (str(root), utc(2, 10), "unknown", 5, 200, 0, 7),
                                (str(root), utc(3, 12), "unknown", 7, 70, 0, 3)])
        self.assertEqual(hours[utc(2, 9)], {"claude-opus-5-5": [10, 100, 30, 5]})

    def test_existing_db_gains_the_table(self):
        with tempfile.TemporaryDirectory() as d:
            p = Path(d) / "user.sqlite"
            old = sqlite3.connect(p)
            old.execute("CREATE TABLE tokens (session_id TEXT, day TEXT, input INTEGER, cache_read INTEGER, "
                        "cache_write INTEGER, output INTEGER, cwd TEXT, PRIMARY KEY (session_id, day))")
            old.execute("INSERT INTO tokens VALUES ('s', '2026-12-01', 1, 2, 3, 4, NULL)")
            old.commit()
            old.close()
            db = UserDB(p)
            self.assertEqual(db.db.execute("SELECT count(*) FROM tokens").fetchone(), (1,))
            self.assertEqual(db.db.execute("SELECT count(*) FROM tokens_hourly").fetchone(), (0,))
            self.assertEqual(db.db.execute("SELECT count(*) FROM limit_samples").fetchone(), (0,))
            db.close()


if __name__ == "__main__":
    unittest.main()
