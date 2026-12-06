#!/usr/bin/env python3
"""Tests for phone-design.py: python3 -m unittest discover -s modules/packages/tests

Colours are pinned here on purpose; the script takes every value from its JSON.
"""
import importlib.util
import tempfile
import unittest
from pathlib import Path

SCRIPT = Path(__file__).parent.parent / "phone-design.py"
_spec = importlib.util.spec_from_file_location("phone_design", SCRIPT)
pd = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(pd)


def paper(accent, on_accent, surface, low, container):
    return {
        "surface": surface, "surfaceContainerLow": low, "surfaceContainer": container,
        "accent": accent, "onAccent": on_accent,
    }


def roles(prune_light="#9a4485"):
    return {
        "order": ["surface", "accent", "onAccent"],
        "light": paper("#297816", "#eff1f5", "#eff1f5", "#e6e9ef", "#ccd0da"),
        "dark": paper("#a6e3a1", "#11111b", "#1e1e2e", "#181825", "#313244"),
        "inks": {"prune": {
            "light": {"accent": prune_light, "onAccent": "#eff1f5"},
            "dark": {"accent": "#efabdb", "onAccent": "#11111b"},
        }},
    }


class InkTest(unittest.TestCase):
    def test_render_ink_overrides_only_the_ink(self):
        with tempfile.TemporaryDirectory() as tmp:
            pd.render_ink(roles(), "prune", tmp)
            light = (Path(tmp) / "values" / "palette_ink.xml").read_text()
            dark = (Path(tmp) / "values-night" / "palette_ink.xml").read_text()
        self.assertEqual(light.count("<color "), 2)
        self.assertIn('<color name="paper_accent">#9a4485</color>', light)
        self.assertIn('<color name="paper_on_accent">#eff1f5</color>', light)
        self.assertIn('<color name="paper_accent">#efabdb</color>', dark)
        self.assertIn("Prune's own ink", light)
        self.assertIn("nix run .#phone-design", light)

    def test_render_core_unchanged_by_inks(self):
        with tempfile.TemporaryDirectory() as a, tempfile.TemporaryDirectory() as b:
            pd.render(roles(), a)
            plain = roles()
            del plain["inks"]
            pd.render(plain, b)
            for f in ["values", "values-night"]:
                self.assertEqual((Path(a) / f / "palette.xml").read_bytes(),
                                 (Path(b) / f / "palette.xml").read_bytes())

    def test_check_passes_for_plum(self):
        self.assertTrue(pd.check(roles()))

    def test_check_fails_for_a_weak_module_ink(self):
        self.assertFalse(pd.check(roles(prune_light="#d8a0c8")))


if __name__ == "__main__":
    unittest.main()
