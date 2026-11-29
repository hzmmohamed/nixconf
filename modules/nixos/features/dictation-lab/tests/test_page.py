#!/usr/bin/env python3
"""Static checks on the game page (training lab, plan 4): palette only, no
external resources, and it uses the routes the server has.

Run: python3 -m unittest discover -s <this dir> -v
"""
import re
import unittest
from pathlib import Path

PAGE = Path(__file__).parent.parent / "game.html"


class Page(unittest.TestCase):
    def setUp(self):
        self.html = PAGE.read_text()

    def test_palette_marker(self):
        self.assertIn("/*PALETTE*/", self.html)

    def test_no_hex_colours_in_styles(self):
        for style in re.findall(r"<style>(.*?)</style>", self.html, re.S):
            self.assertIsNone(re.search(r"#[0-9a-fA-F]{3,8}\b", style))

    def test_no_external_resources(self):
        self.assertNotRegex(self.html, r"https?://")

    def test_uses_the_routes(self):
        for route in ("/api/round", "/api/answer", "/api/clip/", "/api/tier", "/api/delete", "/api/census",
                      "/api/stats"):
            self.assertIn(route, self.html)

    def test_shortcuts_and_copy(self):
        for text in ("It's right", "Skip", "Learn the word", "Make a rule", "Just this once",
                     "Nothing to check right now", "Next round"):
            self.assertIn(text, self.html)


if __name__ == "__main__":
    unittest.main()
