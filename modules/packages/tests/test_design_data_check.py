#!/usr/bin/env python3
"""Tests for design-data-check.py: python3 -m unittest discover -s modules/packages/tests

Colours are pinned here on purpose (tests must pin values); the script itself
takes every colour from its JSON inputs.
"""
import importlib.util
import json
import os
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

SCRIPT = Path(__file__).parent.parent / "design-data-check.py"
_spec = importlib.util.spec_from_file_location("design_data_check", SCRIPT)
ddc = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(ddc)

# Linen light: ground and sheet.
LINEN_LIGHT = {"surface": "#efeadd", "surfaceContainerLow": "#fefbf4"}
LINEN_DARK = {"surface": "#121009", "surfaceContainerLow": "#201d16"}
# The chosen Linen sets (modules/theme.nix dataPalette.linen).
LINEN_LIGHT_DATA = {
    "data": ["#d05e20", "#236316", "#b03c90", "#94620f", "#0f7a80", "#c23848", "#1e66f5"],
    "none": "#7e7a71",
    "unknown": "#d9d2c2",
}
INKS_LIGHT = ["#297816", "#796905", "#9a4485", "#5259c8", "#057488"]


def with_data(data, **over):
    d = dict(LINEN_LIGHT_DATA)
    d["data"] = list(data)
    d.update(over)
    return d


class Check(unittest.TestCase):
    def test_low_contrast_mark_fails(self):
        data = list(LINEN_LIGHT_DATA["data"])
        data[3] = "#f0e9d8"
        bad = ddc.check(LINEN_LIGHT, with_data(data))
        self.assertTrue(any("#f0e9d8" in b and "surfaceContainerLow" in b for b in bad), bad)

    def test_red_green_pair_fails(self):
        # Red beside green at equal lightness: fine in full colour, merged
        # under deuteranopia. #128546 is #27ae60 at #c0392b's OKLCH
        # lightness (0.54; #27ae60 itself is 0.66 and stays separable).
        data = list(LINEN_LIGHT_DATA["data"])
        data[0], data[1] = "#c0392b", "#128546"
        bad = ddc.check(LINEN_LIGHT, with_data(data))
        self.assertTrue(any("deuteranopia" in b and "#c0392b #128546" in b for b in bad), bad)
        self.assertFalse(any("full colour" in b and "slots 1/2" in b for b in bad), bad)

    def test_wraparound_pair_checked(self):
        data = list(LINEN_LIGHT_DATA["data"])
        data[6] = data[0]
        bad = ddc.check(LINEN_LIGHT, with_data(data))
        self.assertTrue(any("slots 7/1" in b for b in bad), bad)

    def test_valid_set_passes(self):
        self.assertEqual(ddc.check(LINEN_LIGHT, LINEN_LIGHT_DATA), [])

    def test_wrong_count_fails(self):
        bad = ddc.check(LINEN_LIGHT, with_data(LINEN_LIGHT_DATA["data"][:6]))
        self.assertTrue(any("7 marks" in b for b in bad), bad)

    def test_none_must_be_a_neutral_mark(self):
        bad = ddc.check(LINEN_LIGHT, with_data(LINEN_LIGHT_DATA["data"], none="#c2510b"))
        self.assertTrue(any("none" in b and "neutral" in b for b in bad), bad)
        bad = ddc.check(LINEN_LIGHT, with_data(LINEN_LIGHT_DATA["data"], none="#d9d2c2"))
        self.assertTrue(any("none" in b and "surface" in b for b in bad), bad)

    def test_unknown_distinct_from_none(self):
        bad = ddc.check(LINEN_LIGHT, with_data(LINEN_LIGHT_DATA["data"], unknown="#7e7a72"))
        self.assertTrue(any("unknown" in b for b in bad), bad)

    def test_slot1_hue_far_from_inks(self):
        self.assertEqual(ddc.check(LINEN_LIGHT, with_data(LINEN_LIGHT_DATA["data"], inks=INKS_LIGHT)), [])
        data = list(LINEN_LIGHT_DATA["data"])
        data[0], data[6] = data[6], data[0]  # blue first: 14 deg from attn's iris
        bad = ddc.check(LINEN_LIGHT, with_data(data, inks=INKS_LIGHT))
        self.assertTrue(any("slot 1" in b and "#5259c8" in b for b in bad), bad)

    def test_simulation_matches_machado(self):
        # Pure red under protanopia (Machado 2009, severity 1) loses most of
        # its luminance-bearing red; pure blue barely moves.
        r = ddc.simulate("#ff0000", ddc.PROTANOPIA)
        self.assertLess(ddc.to_rgb(r)[0], 120)
        b = ddc.simulate("#0000ff", ddc.DEUTERANOPIA)
        self.assertGreater(ddc.to_rgb(b)[2], 240)


class Cli(unittest.TestCase):
    def run_cli(self, palette, data):
        with tempfile.TemporaryDirectory() as d:
            p, q = os.path.join(d, "p.json"), os.path.join(d, "d.json")
            Path(p).write_text(json.dumps(palette))
            Path(q).write_text(json.dumps(data))
            return subprocess.run([sys.executable, str(SCRIPT), p, q], capture_output=True, text=True)

    def test_exit_1_lists_failures(self):
        data = list(LINEN_LIGHT_DATA["data"])
        data[3] = "#f0e9d8"
        r = self.run_cli(LINEN_LIGHT, with_data(data))
        self.assertEqual(r.returncode, 1)
        self.assertIn("#f0e9d8", r.stdout)

    def test_exit_0_on_pass(self):
        r = self.run_cli(LINEN_LIGHT, LINEN_LIGHT_DATA)
        self.assertEqual(r.returncode, 0, r.stdout + r.stderr)

    def test_light_dark_files(self):
        # Both files may hold {"light": ..., "dark": ...}; each mode is
        # checked against its own surfaces.
        r = self.run_cli({"light": LINEN_LIGHT, "dark": LINEN_DARK},
                         {"light": LINEN_LIGHT_DATA, "dark": LINEN_LIGHT_DATA})
        self.assertEqual(r.returncode, 1)
        self.assertIn("dark", r.stdout)
        self.assertNotIn("light:", r.stdout)


if __name__ == "__main__":
    unittest.main()
