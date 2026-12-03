import sys
import tempfile
import unittest
from datetime import date, timedelta
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

import core  # noqa: E402
from core import Settings  # noqa: E402


def weeks_of(today, weekday_gb, weekend_gb, weeks=8, weekend=(4, 5)):
    """Synthetic history: `weeks` full weeks before `today`."""
    daily = {}
    for i in range(1, weeks * 7 + 1):
        d = today - timedelta(days=i)
        daily[d] = weekend_gb if d.weekday() in weekend else weekday_gb
    return daily


class Cycle(unittest.TestCase):
    def test_cycle_reset_31_feb(self):
        self.assertEqual(core.cycle_bounds(date(2027, 2, 15), 31), (date(2027, 1, 31), date(2027, 2, 28)))

    def test_cycle_reset_31_feb_after(self):
        self.assertEqual(core.cycle_bounds(date(2027, 3, 2), 31), (date(2027, 2, 28), date(2027, 3, 31)))

    def test_cycle_reset_today(self):
        self.assertEqual(core.cycle_bounds(date(2026, 12, 14), 14), (date(2026, 12, 14), date(2027, 1, 14)))

    def test_cycle_before_reset_day(self):
        self.assertEqual(core.cycle_bounds(date(2026, 12, 3), 14), (date(2026, 11, 14), date(2026, 12, 14)))

    def test_budget_topup_share(self):
        s = Settings(reset_day=14, quota_gb=200, share_pct=60, topups=[(date(2026, 12, 20), 100.0)])
        self.assertAlmostEqual(core.budget_gb(s, date(2026, 12, 14), date(2027, 1, 14)), 180.0)

    def test_budget_ignores_other_cycle_topup(self):
        s = Settings(reset_day=14, topups=[(date(2026, 11, 20), 100.0)])
        self.assertAlmostEqual(core.budget_gb(s, date(2026, 12, 14), date(2027, 1, 14)), 120.0)


class Settings_(unittest.TestCase):
    def test_load_missing_gives_defaults(self):
        s = core.load_settings(Path("/nonexistent/settings.json"))
        self.assertEqual((s.reset_day, s.quota_gb, s.share_pct, s.topups), (None, 200, 60, []))

    def test_roundtrip(self):
        with tempfile.TemporaryDirectory() as t:
            p = Path(t) / "a" / "settings.json"
            core.save_settings(p, Settings(reset_day=9, share_pct=70, topups=[(date(2026, 12, 2), 100.0)]))
            s = core.load_settings(p)
            self.assertEqual((s.reset_day, s.share_pct, s.topups), (9, 70, [(date(2026, 12, 2), 100.0)]))

    def test_load_garbage_gives_defaults(self):
        with tempfile.TemporaryDirectory() as t:
            p = Path(t) / "settings.json"
            p.write_text("{not json")
            self.assertIsNone(core.load_settings(p).reset_day)


class Forecast(unittest.TestCase):
    def test_working_days_learned(self):
        today = date(2026, 12, 3)  # Thursday
        prof = core.weekday_profile(weeks_of(today, 10, 1), today)
        self.assertEqual(core.working_weekdays(prof), {6, 0, 1, 2, 3})

    def test_profile_needs_two_samples(self):
        today = date(2026, 12, 3)
        prof = core.weekday_profile({today - timedelta(days=7): 5.0}, today)
        self.assertIsNone(prof[3])

    def _mockup(self):
        # Reset on the 29th (a Sunday): Dec 3 is day 5 of the cycle (Nov 29 .. Dec 29).
        today = date(2026, 12, 3)
        s = Settings(reset_day=29)
        daily = weeks_of(today, 10, 1)
        cyc = [date(2026, 11, 29) + timedelta(days=i) for i in range(4)]
        per = 47.8 / 4
        for d in cyc:
            daily[d] = per
        daily[today] = 6.2  # so far today; cycle used = 54.0
        return today, s, daily

    def test_forecast_over_pace(self):
        today, s, daily = self._mockup()
        f = core.forecast(daily, today, 0.65, s)
        self.assertEqual(f.verdict, "over_pace")
        self.assertAlmostEqual(f.used_gb, 54.0, places=1)
        self.assertAlmostEqual(f.budget_gb, 120.0)
        self.assertIsNotNone(f.runout)
        self.assertLess(f.runout, date(2026, 12, 29))
        self.assertFalse(f.learning)
        # (budget - used - expected quiet-day use) / working days left (from tomorrow)
        days = [today + timedelta(days=i) for i in range(1, (date(2026, 12, 29) - today).days)]
        quiet = sum(1.0 for d in days if d.weekday() in (4, 5))
        work = sum(1 for d in days if d.weekday() not in (4, 5))
        self.assertAlmostEqual(f.per_working_day_gb, (120 - 54.0 - quiet) / work, delta=0.1)

    def test_forecast_on_track(self):
        today = date(2026, 12, 3)
        s = Settings(reset_day=28)
        daily = weeks_of(today, 2, 0.2)
        f = core.forecast(daily, today, 0.5, s)
        self.assertEqual(f.verdict, "on_track")
        self.assertIsNone(f.runout)

    def test_forecast_used_up(self):
        today, s, daily = self._mockup()
        daily[today] = 80
        self.assertEqual(core.forecast(daily, today, 0.5, s).verdict, "used_up")

    def test_forecast_no_history(self):
        today = date(2026, 12, 3)
        s = Settings(reset_day=28)
        f = core.forecast({today: 3.0}, today, 0.5, s)
        self.assertTrue(f.learning)
        self.assertIn(f.verdict, {"on_track", "over_pace"})

    def test_forecast_unset(self):
        f = core.forecast({}, date(2026, 12, 3), 0.5, Settings())
        self.assertEqual(f.verdict, "unset")
        self.assertIsNone(f.budget_gb)


class Misc(unittest.TestCase):
    def test_classify(self):
        for a in ["127.0.0.1", "192.168.100.1", "10.42.0.2", "fe80::1", "fd00::1", "::1", "224.0.0.251", "169.254.1.1"]:
            self.assertEqual(core.classify(a), "local", a)
        for a in ["100.105.41.75", "fd7a:115c:a1e0::1"]:
            self.assertEqual(core.classify(a), "tailnet", a)
        for a in ["160.79.104.10", "2606:4700::1"]:
            self.assertEqual(core.classify(a), "public", a)

    def test_classify_garbage_is_local(self):
        self.assertEqual(core.classify("nope"), "local")

    def test_in_agent_session(self):
        for k in ("T3CODE_THREAD_ID", "CLAUDECODE", "AGENT_DEVSHELL"):
            self.assertTrue(core.in_agent_session({k: "1"}), k)
        self.assertFalse(core.in_agent_session({}))
        self.assertFalse(core.in_agent_session({"CLAUDECODE": ""}))

    def test_fmt_gb(self):
        self.assertEqual(core.fmt_gb(0.42), "0.4G")
        self.assertEqual(core.fmt_gb(6.24), "6.2G")
        self.assertEqual(core.fmt_gb(12.3), "12G")


if __name__ == "__main__":
    unittest.main()
