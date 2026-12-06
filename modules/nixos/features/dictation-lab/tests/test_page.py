#!/usr/bin/env python3
"""Static checks on the game page (training lab, plan 4): palette only, no
external resources, and it uses the routes the server has.

Run: python3 -m unittest discover -s <this dir> -v
"""
import os
import re
import unittest
from pathlib import Path

PAGE = Path(__file__).parent.parent / "game.html"
# The system tokens the module serves in place of the PALETTE marker; the
# flake check passes the store copy (the tests run outside the repo there).
TOKENS = Path(os.environ.get("DICTATE_TEST_TOKENS_CSS")
              or Path(__file__).resolve().parents[5] / "design" / "tokens" / "system" / "tokens.css")


class Page(unittest.TestCase):
    def setUp(self):
        self.html = PAGE.read_text()

    def test_palette_marker(self):
        self.assertIn("/*PALETTE*/", self.html)

    def test_no_hex_colours_in_styles(self):
        for style in re.findall(r"<style>(.*?)</style>", self.html, re.S):
            self.assertIsNone(re.search(r"#[0-9a-fA-F]{3,8}\b", style))

    def test_page_uses_linen_ground(self):
        """Served with the system tokens: Linen ground, and every custom
        property the page reads is one the tokens define."""
        tokens = TOKENS.read_text()
        served = self.html.replace("/*PALETTE*/", tokens)
        self.assertIn("--surface:#efeadd", served)
        self.assertIn("--surface:#121009", served)
        self.assertIn("background: var(--surface)", self.html)
        defined = set(re.findall(r"(--[a-z0-9-]+):", tokens))
        used = set(re.findall(r"var\((--[A-Za-z0-9-]+)\)", self.html))
        self.assertTrue(used)
        self.assertEqual(used - defined, set())

    def test_no_external_resources(self):
        self.assertNotRegex(self.html, r"https?://")

    def test_uses_the_routes(self):
        for route in ("/api/round", "/api/answer", "/api/clip/", "/api/tier", "/api/delete", "/api/census",
                      "/api/stats", "/api/review"):
            self.assertIn(route, self.html)

    def test_shortcuts_and_copy(self):
        for text in ("It's right", "Skip", "Hint Whisper", "as a hint", "Always replace", "Only this time",
                     "Fix only", "Other fixes…", "Untick any that should stay", "and \" + (", "Closed for you",
                     "Review them", "Nothing to check right now", "Next round"):
            self.assertIn(text, self.html)

    def test_hint_wording(self):
        """Decision 1B: a vocabulary word is a Whisper hint, not something "learnt"."""
        self.assertNotIn("Learn the word", self.html)


if __name__ == "__main__":
    unittest.main()
