import re
import sys
import tempfile
import unittest
from datetime import date
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
sys.path.insert(0, str(Path(__file__).resolve().parent))

import core  # noqa: E402
import report  # noqa: E402
from store import GB  # noqa: E402
from test_cli import TODAY, Fixture  # noqa: E402

PALETTE = {k: "#123456" for k in report.PALETTE_KEYS}


class ReportData(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.f = Fixture(Path(self.tmp.name))
        self.data = report.build_report_data(self.f.store, self.f.udb, TODAY, 0.6, core.Settings(reset_day=29))

    def tearDown(self):
        self.f.close()
        self.tmp.cleanup()

    def test_report_series_order(self):
        self.assertEqual(report.SERIES, ["agents", "ci", "nix", "desktop", "untraced"])
        today = self.data["views"]["quota"]["days"][-1]
        self.assertEqual(today["date"], TODAY.isoformat())
        self.assertEqual(list(today["gb"]), report.SERIES)
        self.assertAlmostEqual(today["gb"]["untraced"], 6.2 - 4.1, places=2)
        self.assertEqual(len(self.data["views"]["quota"]["days"]), 14)

    def test_tiles_and_burnup(self):
        t = self.data["tiles"]
        self.assertAlmostEqual(t["today_gb"], 6.2, places=2)
        self.assertEqual(t["verdict"], "over_pace")
        self.assertEqual(self.data["burnup"]["budget_gb"], 120)
        self.assertEqual(self.data["burnup"]["actual"][0]["date"], "2026-11-29")
        self.assertTrue(self.data["burnup"]["forecast"])
        self.assertEqual(self.data["views"]["quota"]["threads"][0]["title"], "Data usage accounting")

    def test_report_is_self_contained(self):
        page = report.render_report(self.data, PALETTE, PALETTE)
        self.assertNotRegex(page, r'(src|href)\s*=\s*["\']https?:')
        outside = re.sub(r"/\*palette:start\*/.*?/\*palette:end\*/", "", page, flags=re.S)
        self.assertNotRegex(outside, r"#[0-9a-fA-F]{6}\b")
        self.assertIn("prefers-color-scheme: dark", page)
        self.assertIn('"Data usage accounting"', page)

    def test_report_escapes_script_close(self):
        self.data["views"]["all"]["threads"][0]["title"] = "</script><b>x"
        page = report.render_report(self.data, PALETTE, PALETTE)
        self.assertNotIn("</script><b>x", page)

    def test_report_escapes_comment_open(self):
        self.data["views"]["all"]["threads"][0]["title"] = "<!--<script"
        page = report.render_report(self.data, PALETTE, PALETTE)
        self.assertNotIn("<!--<script", page)

    def test_views_per_network(self):
        f = self.f
        f.store.upsert_iface(int(__import__("datetime").datetime(2026, 12, 3, 11).timestamp()), "office", "wlo1", 0,
                             int(0.5 * GB), int(1.0 * GB))
        data = report.build_report_data(f.store, f.udb, TODAY, 0.6, core.Settings(reset_day=29))
        self.assertEqual([s["key"] for s in data["scopes"]], ["all", "quota", "net:office"])
        self.assertEqual([s["label"] for s in data["scopes"]], ["Every network", "home · quota", "office"])
        v = data["views"]
        self.assertAlmostEqual(v["all"]["today_gb"], 7.7, places=2)
        self.assertAlmostEqual(v["quota"]["today_gb"], 6.2, places=2)
        self.assertAlmostEqual(v["net:office"]["today_gb"], 1.5, places=2)
        self.assertEqual(v["quota"]["period"]["start"], "2026-11-29")  # the cycle
        self.assertEqual(v["all"]["period"]["days"], 30)
        self.assertEqual([n["label"] for n in data["networks"]], ["home · quota", "office"])
        self.assertFalse(data["typical"]["enough"])  # two threads are not a pattern

    def test_missing_palette_falls_back(self):
        page = report.render_report(self.data, None, None)
        self.assertIn("Canvas", page)


class Notify(unittest.TestCase):
    def f(self, verdict):
        return core.Forecast(verdict, 0, 120, None, None, False)

    def test_notify_levels(self):
        self.assertIsNone(report.notify_level(self.f("on_track"), 79))
        self.assertEqual(report.notify_level(self.f("over_pace"), 50), "over_pace")
        self.assertEqual(report.notify_level(self.f("on_track"), 80), "80")
        self.assertEqual(report.notify_level(self.f("over_pace"), 96), "95")
        self.assertEqual(report.notify_level(self.f("used_up"), 100), "95")
        self.assertIsNone(report.notify_level(self.f("unset"), 0))

    def test_notify_once_per_cycle(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        from userdb import UserDB
        db = UserDB(Path(tmp.name) / "u.sqlite")
        self.addCleanup(db.close)
        sent = []
        start = date(2026, 11, 29)
        for _ in range(3):
            report.maybe_notify(db, start, "over_pace", "body", send=lambda lvl, body: sent.append(lvl) or True)
        report.maybe_notify(db, start, "80", "body", send=lambda lvl, body: sent.append(lvl) or True)
        report.maybe_notify(db, start, "over_pace", "body", send=lambda lvl, body: sent.append(lvl) or True)
        report.maybe_notify(db, date(2026, 12, 29), "over_pace", "body", send=lambda lvl, body: sent.append(lvl) or True)
        self.assertEqual(sent, ["over_pace", "80", "over_pace"])

    def test_failed_send_not_recorded(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        from userdb import UserDB
        db = UserDB(Path(tmp.name) / "u.sqlite")
        self.addCleanup(db.close)
        start = date(2026, 11, 29)
        report.maybe_notify(db, start, "80", "b", send=lambda lvl, body: False)
        sent = []
        report.maybe_notify(db, start, "80", "b", send=lambda lvl, body: sent.append(lvl) or True)
        self.assertEqual(sent, ["80"])


if __name__ == "__main__":
    unittest.main()
