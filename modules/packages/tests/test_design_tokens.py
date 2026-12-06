#!/usr/bin/env python3
"""Tests for design-tokens.py: python3 -m unittest discover -s modules/packages/tests

Colours are pinned here on purpose (tests must pin values); the script itself
takes every value from its JSON input.
"""
import importlib.util
import json
import tempfile
import unittest
from pathlib import Path

SCRIPT = Path(__file__).parent.parent / "design-tokens.py"
_spec = importlib.util.spec_from_file_location("design_tokens", SCRIPT)
dt = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(dt)


def target(accent_light, accent_dark):
    return {
        "light": {"surface": "#efeadd", "surfaceContainerLow": "#fefbf4", "fgMuted": "#5d584c", "onAccent": "#fefbf4", "accent": accent_light},
        "dark": {"surface": "#121009", "surfaceContainerLow": "#201d16", "fgMuted": "#b8b4aa", "onAccent": "#121009", "accent": accent_dark},
        "data": {
            "light": {"data": ["#d05e20", "#236316", "#b03c90", "#94620f", "#0f7a80", "#c23848", "#1e66f5"], "none": "#7e7a71", "unknown": "#d9d2c2"},
            "dark": {"data": ["#e8a070", "#9bd08a", "#e0a0d0", "#e2cb99", "#80d0d0", "#f08090", "#8aadf4"], "none": "#8a867c", "unknown": "#3a362c"},
        },
        "design": {
            "font": {"ui": "IBM Plex Sans", "mono": "Plex Mono"},
            "space": {"sm": 4, "md": 8},
            "radius": {"control": 6, "panel": 8},
            "motion": {"fast": 90, "base": 170, "slow": 210},
        },
    }


ROLES = {
    "order": ["surface", "surfaceContainerLow", "fgMuted", "onAccent", "accent"],
    "targets": {"attn": target("#5259c8", "#b4c0fe"), "kb": target("#057488", "#85d2e5")},
}


class RenderTest(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.out = Path(self.tmp.name)
        dt.render(ROLES, self.out)
        self.css = {t: (self.out / t / "tokens.css").read_text() for t in ROLES["targets"]}

    def tearDown(self):
        self.tmp.cleanup()

    def test_css_has_three_blocks(self):
        css = self.css["attn"]
        self.assertIn(":root{\n  color-scheme:light;", css)
        self.assertIn(':root[data-theme="dark"]{', css)
        self.assertIn("@media (prefers-color-scheme:dark){\n:root:not([data-theme=\"light\"]){", css)
        self.assertEqual(css.count("--surface:"), 3)

    def test_kebab_names(self):
        css = self.css["attn"]
        self.assertIn("--surface-container-low:#fefbf4;", css)
        self.assertIn("--fg-muted:#5d584c;", css)
        self.assertIn("--on-accent:#fefbf4;", css)
        self.assertIn("--data-1:#d05e20;", css)
        self.assertIn("--data-7:#1e66f5;", css)
        self.assertIn("--data-none:#7e7a71;", css)
        self.assertIn("--data-unknown:#d9d2c2;", css)
        self.assertIn("--space-md:8px;", css)
        self.assertIn("--radius-control:6px;", css)
        self.assertIn("--motion-base:170ms;", css)
        self.assertIn('--font-ui:"IBM Plex Sans",', css)

    def test_ink_applied(self):
        self.assertIn("--accent:#5259c8;", self.css["attn"])
        self.assertIn("--accent:#057488;", self.css["kb"])
        self.assertNotIn("#057488", self.css["attn"])

    def test_json_roundtrip(self):
        for name, t in ROLES["targets"].items():
            j = json.loads((self.out / name / "tokens.json").read_text())
            expect = {k: t["light"][k] for k in ROLES["order"]}
            self.assertEqual(j["light"], expect)
            self.assertEqual(j["dark"], {k: t["dark"][k] for k in ROLES["order"]})
            self.assertEqual(j["data"]["light"], t["data"]["light"]["data"])
            self.assertEqual(j["data"]["dark"], t["data"]["dark"]["data"])
            self.assertEqual(j["design"], t["design"])

    def test_deterministic_and_self_contained(self):
        again = Path(self.tmp.name) / "again"
        dt.render(ROLES, again)
        for t in ROLES["targets"]:
            for f in ("tokens.css", "tokens.json"):
                self.assertEqual((self.out / t / f).read_bytes(), (again / t / f).read_bytes())
        self.assertIn("Generated", self.css["kb"].splitlines()[0] + self.css["kb"].splitlines()[1])
        self.assertIn("nix run .#design-tokens", self.css["kb"])


if __name__ == "__main__":
    unittest.main()
