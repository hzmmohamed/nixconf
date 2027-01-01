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
       "stop_key": "Super+D", "cancel_key": "Super+Ctrl+D", "mic_key": "Super+Alt+M", "latched": True,
       "lang": "en", "tier": "work", "lines": [], "t": 42}


def view(**kw):
    return ov.view(MSG | kw, long_sec=360)


class Recording(unittest.TestCase):
    def test_one_key_that_works_now(self):
        self.assertEqual((view()["key"], view()["verb"]), ("Super+D", "stops"))
        held = view(latched=False)
        self.assertEqual((held["key"], held["verb"]), ("", "Let go to stop"))

    def test_the_words_are_the_last_ones_recognised(self):
        self.assertEqual(view(lines=["One.", "Two."])["words"], "One. Two.")
        self.assertEqual(view(lines=["One.", "Two."])["tone"], "")
        first = view()
        self.assertIn("first pause", first["words"])
        self.assertEqual(first["tone"], "muted")

    def test_a_warning_takes_the_place_of_the_words(self):
        v = view(lines=["One."], warning="No speech: stops in 7 s.", more="What you said so far is pasted.")
        self.assertEqual((v["words"], v["more"], v["tone"]),
                         ("No speech: stops in 7 s.", "What you said so far is pasted.", "warn"))
        self.assertEqual(v["key"], "Super+D")

    def test_a_silent_mic_offers_the_next_one(self):
        v = view(warning="The headset sends only silence.", silent=True)
        self.assertEqual((v["key"], v["verb"], v["dot"]), ("Super+Alt+M", "next mic", "warnd"))
        self.assertEqual(view(warning="x", silent=True, mic_key="")["key"], "Super+D")

    def test_language_and_tier_in_plain_words(self):
        self.assertEqual(view()["left"], "English · work")
        self.assertEqual(view(lang="ar", tier="personal")["left"], "Arabic · personal")
        self.assertEqual(view(lang="auto")["left"], "Mixed · work")
        self.assertEqual(view(lang="fr")["left"], "French · work")
        self.assertEqual(view(lang="yue")["left"], "YUE · work")

    def test_a_long_session_and_lost_parts_are_told_below(self):
        self.assertEqual(view(t=400)["left"], "6 min: a good moment to stop")
        self.assertEqual(view(t=400, failed=2)["left"], "2 parts are missing so far")
        self.assertEqual(view(failed=1)["left"], "1 part is missing so far")
        self.assertTrue(view(failed=1)["left_warn"])
        self.assertFalse(view()["left_warn"])


class Waiting(unittest.TestCase):
    def test_how_long_and_how_to_leave(self):
        v = view(state="finishing", done=25, total=42, eta=95, lines=["One."])
        self.assertEqual((v["progress"], v["status"]), (25 / 42, "about 2 min left"))
        self.assertEqual((v["key"], v["verb"], v["dot"]), ("Super+Ctrl+D", "cancels", "wait"))
        self.assertEqual(v["words"], "One.")

    def test_no_guess_when_there_is_no_speed_yet(self):
        self.assertEqual(view(state="finishing", done=0, total=2, eta=None)["status"], "1 of 2")
        self.assertEqual(view(state="finishing", done=1, total=9, eta=18)["status"], "about 20 s left")
        self.assertEqual(view(state="finishing", done=1, total=2, eta=2)["status"], "2 of 2")

    def test_before_any_word_and_while_pasting(self):
        self.assertEqual(view(state="finishing", done=0, total=1)["words"], "Transcribing…")
        self.assertEqual(view(state="typing", done=1, total=1, lines=["One."])["status"], "pasting…")

    def test_a_warning_from_the_recording_is_over(self):
        self.assertEqual(view(state="finishing", warning="No speech", lines=["One."])["words"], "One.")

    def test_the_timer_stands_still(self):
        self.assertEqual(ov.clock({"state": "finishing", "t": 277}, 30), 277)
        self.assertEqual(ov.clock({"state": "typing", "t": 277}, 30), 277)
        self.assertEqual(ov.clock({"state": "recording", "t": 10}, 2), 12)


class TailWords(unittest.TestCase):
    def tail(self, text, room):
        return ov.tail_words(text, lambda t: len(t) <= room)

    def test_the_newest_words_are_kept(self):
        self.assertEqual(self.tail("short", 20), "short")
        self.assertEqual(self.tail("one two three four", 12), "…three four")
        self.assertEqual(self.tail("", 5), "")

    def test_a_word_longer_than_the_panel_is_kept_whole(self):
        self.assertEqual(self.tail("one incomprehensibilities", 5), "…incomprehensibilities")


class Wave(unittest.TestCase):
    def test_two_levels_make_a_bar_and_the_louder_one_counts(self):
        w = ov.Wave(3)
        w.add(0.2, False)
        self.assertEqual(w.bars[-1], (0.0, False))
        w.add(0.6, True)
        self.assertEqual(list(w.bars), [(0.0, False), (0.0, False), (0.6, True)])
        for _ in range(8):
            w.add(0.1, False)
        self.assertEqual(list(w.bars), [(0.1, False)] * 3)


class Ending(unittest.TestCase):
    """An ending outlives the session; anything else goes with it."""

    def test_when_the_panel_leaves(self):
        self.assertTrue(ov.leaves(None, busy=False))
        self.assertFalse(ov.leaves({"title": "x", "ms": 3000}, busy=False))
        self.assertFalse(ov.leaves({"title": "x", "busy": True}, busy=True))
        self.assertTrue(ov.leaves({"title": "x", "busy": True}, busy=False))  # its command died


if __name__ == "__main__":
    unittest.main()
