import importlib.util
import json
import os
import re
import sys
import tempfile
import unittest
from datetime import date
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
sys.path.insert(0, str(Path(__file__).resolve().parent))

import cli  # noqa: E402
import core  # noqa: E402
import report  # noqa: E402
import userdb  # noqa: E402
from store import GB  # noqa: E402
from test_cli import TODAY, Fixture  # noqa: E402


def _repo_file(env, rel):
    """The file the sandbox check exports in `env`, else `rel` in the source tree
    (found by walking up, so a shallow path cannot raise here)."""
    if os.environ.get(env):
        return Path(os.environ[env])
    for d in Path(__file__).resolve().parents:
        if (d / rel).is_file():
            return d / rel
    raise FileNotFoundError(f"set {env} (or run from the source tree: {rel})")


_DDC_SPEC = importlib.util.spec_from_file_location(
    "design_data_check", _repo_file("DATA_USAGE_DDC_PY", "modules/packages/design-data-check.py"))
ddc = importlib.util.module_from_spec(_DDC_SPEC)
_DDC_SPEC.loader.exec_module(ddc)
TOKENS_JSON = _repo_file("DATA_USAGE_TOKENS_JSON", "design/tokens/system/tokens.json")
BAR_MIN_DELTA_E = 0.06  # pairwise, as-is and under deuteranopia / protanopia


class BarSlots(unittest.TestCase):
    def test_stacked_bar_slots_separate_pairwise(self):
        """Empty series are skipped, so any two stacked categories can touch:
        every pair of the slots the bars use must stay apart, also under
        colour-vision deficiency."""
        tmpl = report.TEMPLATE.read_text()
        col = re.search(r"const COL = \{(.*?)\};", tmpl, re.S).group(1)
        slots = sorted({int(n) for n in re.findall(r"var\(--data-(\d+)\)", col)})
        self.assertEqual(len(slots), 5)
        tokens = json.loads(TOKENS_JSON.read_text())
        for mode in ("light", "dark"):
            marks = tokens["data"][mode]
            for i, a in enumerate(slots):
                for b in slots[i + 1:]:
                    for name, matrix in ddc.VISIONS:
                        d = ddc.delta_e(ddc.simulate(marks[a - 1], matrix), ddc.simulate(marks[b - 1], matrix))
                        self.assertGreaterEqual(
                            d, BAR_MIN_DELTA_E, f"{mode} slots {a}/{b} under {name}: dE {d:.3f}")


class TokensLookup(unittest.TestCase):
    def test_env_wins_and_missing_file_is_a_clear_error(self):
        with tempfile.TemporaryDirectory() as d:
            css = Path(d) / "tokens.css"
            css.write_text(":root{--x:1}")
            with mock.patch.dict(os.environ, {"DATA_USAGE_TOKENS_CSS": str(css)}):
                self.assertEqual(report.read_tokens_css(), ":root{--x:1}")
            with mock.patch.dict(os.environ, {"DATA_USAGE_TOKENS_CSS": str(Path(d) / "nope.css")}):
                with self.assertRaisesRegex(RuntimeError, "DATA_USAGE_TOKENS_CSS.*nope.css"):
                    report.read_tokens_css()

    def test_shallow_path_does_not_raise_until_read(self):
        with mock.patch.dict(os.environ, {}):
            os.environ.pop("DATA_USAGE_TOKENS_CSS", None)
            with mock.patch.object(report, "__file__", "/a/report.py"):
                self.assertIsNone(report.tokens_css_path())
                with self.assertRaisesRegex(RuntimeError, "DATA_USAGE_TOKENS_CSS"):
                    report.read_tokens_css()


class ReportData(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.f = Fixture(Path(self.tmp.name))
        self.data = report.build_report_data(self.f.store, self.f.udb, TODAY, 0.6, core.Settings(reset_day=29))

    def tearDown(self):
        self.f.close()
        self.tmp.cleanup()

    def test_report_series_order(self):
        self.assertEqual(report.SERIES, ["agents", "ci", "nix", "media", "desktop", "untraced"])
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
        page = report.render_report(self.data)
        self.assertNotRegex(page, r'(src|href)\s*=\s*["\']https?:')
        outside = re.sub(r"/\*tokens:start\*/.*?/\*tokens:end\*/", "", page, flags=re.S)
        self.assertNotRegex(outside, r"#[0-9a-fA-F]{6}\b")
        self.assertIn("prefers-color-scheme:dark", page)
        self.assertIn('"Data usage accounting"', page)

    def test_report_escapes_script_close(self):
        self.data["views"]["all"]["threads"][0]["title"] = "</script><b>x"
        page = report.render_report(self.data)
        self.assertNotIn("</script><b>x", page)

    def test_report_escapes_comment_open(self):
        self.data["views"]["all"]["threads"][0]["title"] = "<!--<script"
        page = report.render_report(self.data)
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

    def test_report_inlines_linen_tokens(self):
        page = report.render_report(self.data)
        self.assertIn("--surface-container-low:#fefbf4", page)  # the sheet, light
        self.assertIn("--surface-container-low:#201d16", page)  # and dark
        self.assertNotRegex(page, r"series(\d|Other)")

    def test_template_uses_only_token_names(self):
        """Every custom property the page reads is one the tokens define."""
        page = report.render_report(self.data)
        defined = set(re.findall(r"(--[a-z0-9-]+):", report.read_tokens_css()))
        used = set(re.findall(r"var\((--[A-Za-z0-9-]+)\)", report.TEMPLATE.read_text()))
        self.assertTrue(used)
        self.assertEqual(used - defined, set())
        for name in ("--data-1", "--data-2", "--data-3", "--data-6", "--data-7", "--data-none", "--surface-container-low"):
            self.assertIn(f"var({name})", page)

    def test_burnup_keeps_series_and_status_apart(self):
        """The burn-up's actual line is the system ink, never a chart slot that
        could read as the warning-coloured forecast and run-out marker."""
        tmpl = report.TEMPLATE.read_text()
        burnup = tmpl[tmpl.index("function burnup()"):tmpl.index("function bars(")]
        self.assertRegex(burnup, r'line\(B\.actual, \{stroke: "var\(--accent\)"')
        self.assertIn("var(--warning)", burnup)
        self.assertNotRegex(burnup, r"var\(--data-")

    def test_report_renders_without_theme_file(self):
        """No data-usage.json (nor any theme directory) anywhere: still a page."""
        home = Path(self.tmp.name) / "home"
        home.mkdir()
        env = {**self.f.env, "HOME": str(home)}
        ctx = cli.Ctx(env)
        self.addCleanup(ctx.close)
        with mock.patch.dict(os.environ, {"HOME": str(home)}), \
                mock.patch.object(userdb, "scan_transcripts"), mock.patch.object(userdb, "sync_threads"), \
                mock.patch.object(report, "notify_send", return_value=lambda level, body: True):
            os.environ.pop("XDG_STATE_HOME", None)
            code = report.refresh(ctx)
        self.assertEqual(code, 0)
        self.assertEqual(list(Path(self.tmp.name).rglob("data-usage.json")), [])
        page = (ctx.state / "report.html").read_text()
        self.assertIn("--surface:#efeadd", page)
        self.assertIn('"Data usage accounting"', page)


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
