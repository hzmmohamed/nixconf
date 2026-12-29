"""What the panel says (dictate-overlay.py, without GTK)."""
import importlib.util
import sys
import unittest
from unittest import mock

from support import HERE

with mock.patch.dict(sys.modules, {m: mock.MagicMock() for m in ("gi", "gi.repository")}):
    spec = importlib.util.spec_from_file_location("overlay", HERE / "dictate-overlay.py")
    ov = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(ov)

MSG = {"mode": "batch", "state": "recording", "done": 0, "total": 0, "failed": 0, "warning": "",
       "stop_key": "Super+D", "cancel_key": "Super+Ctrl+D", "latched": True}


def view(**kw):
    return ov.describe(MSG | kw)


class Describe(unittest.TestCase):
    def test_latched_and_held_say_how_to_stop(self):
        self.assertEqual(view()["hint"], "Super+D stops · Super+Ctrl+D cancels")
        self.assertEqual(view(latched=False)["hint"], "Let go to stop · Super+Ctrl+D cancels")

    def test_waiting_says_how_long_and_how_to_leave(self):
        v = view(state="finishing", done=25, total=42, eta=95)
        self.assertEqual(v["status"], "Transcribing 26 of 42 · about 2 min left")
        self.assertEqual(v["hint"], "Super+Ctrl+D cancels, the recording is kept")
        self.assertIn("about 20 s left", view(state="finishing", done=1, total=9, eta=18)["status"])
        self.assertEqual(view(state="finishing", done=0, total=1, eta=2)["status"], "Transcribing 1 of 1")

    def test_a_warning_is_marked_and_failures_do_not_hide_the_status(self):
        self.assertEqual(view(warning="Earbuds sends silence")["warn"], "Earbuds sends silence")
        v = view(done=30, total=34, failed=2)
        self.assertEqual(v["status"], "Draft saved · 30 of 34 parts transcribed")
        self.assertEqual(v["warn"], "2 parts failed; the recording is kept")
        self.assertEqual(view()["warn"], "")


class Clock(unittest.TestCase):
    def test_the_timer_stands_still_while_waiting(self):
        self.assertEqual(ov.clock({"state": "finishing", "t": 277}, 30), 277)
        self.assertEqual(ov.clock({"state": "typing", "t": 277}, 30), 277)
        self.assertEqual(ov.clock({"state": "recording", "t": 10}, 2), 12)


if __name__ == "__main__":
    unittest.main()
