"""Silence: thinking first is fine, a forgotten session is not; an early stop
is never lost."""
import json
import os
import subprocess
import sys
import tempfile
import time
import unittest
from pathlib import Path

from support import HERE, load, script


class QuietCheck(unittest.TestCase):
    def setUp(self):
        self.ds = load(first_word_sec=20, quiet_notice_sec=60, quiet_stop_sec=180)

    def check(self, seen, sec):
        return self.ds.quiet_check(seen, sec)

    def test_before_the_first_word(self):
        self.assertIsNone(self.check(False, 12))
        self.assertEqual(self.check(False, 15.5), ("countdown", 5))
        self.assertEqual(self.check(False, 19.2), ("countdown", 1))
        self.assertEqual(self.check(False, 20), ("stop", None))

    def test_after_speech(self):
        self.assertIsNone(self.check(True, 59))
        self.assertEqual(self.check(True, 60), ("notice", None))
        self.assertEqual(self.check(True, 172), ("countdown", 8))
        self.assertEqual(self.check(True, 180), ("stop", None))

    def test_zero_disables(self):
        for k in ("first_word_sec", "quiet_notice_sec", "quiet_stop_sec"):
            self.ds.CFG[k] = 0
        self.assertIsNone(self.check(False, 9999))
        self.assertIsNone(self.check(True, 9999))


class EarlyStop(unittest.TestCase):
    """A stop or cancel sent before the session could listen for signals."""

    def state(self, ds, state, pid=None):
        os.makedirs(ds.STATE_DIR, exist_ok=True)
        Path(ds.STATE_DIR, "state").write_text(state)
        Path(ds.STATE_DIR, "pid").write_text(str(pid or os.getpid()))

    def test_missed_request(self):
        ds = load()
        self.assertIsNone(ds.missed_request())  # started by hand
        for state, pid, want in (("recording", None, None), ("transcribing", None, "stop"),
                                 ("idle", None, "cancel"), ("recording", 1, "cancel")):
            self.state(ds, state, pid)
            self.assertEqual(ds.missed_request(), want, (state, pid))


class Shell(unittest.TestCase):
    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp())
        self.state = self.tmp / "dictate"
        script(self.tmp / "notify-send", f'echo "$*" >> {self.tmp}/log')
        # Slow to start, like Python loading its models.
        script(self.tmp / "stream", f"""case $1 in
record) exec {sys.executable} {self.tmp}/engine.py ;;
input) echo "Other mic" ;;
esac""")

        # Python, as the real one: bash can't trap a signal ignored at entry.
        (self.tmp / "engine.py").write_text(f"""import signal, sys, time
time.sleep(0.6)
def say(x):
    with open("{self.tmp}/out", "a") as f:
        f.write(x)
def stop(*a):
    say("stopped")
    sys.exit()
signal.signal(signal.SIGUSR1, stop)
say("survived")
time.sleep(5)
""")

    def dictate(self, *args):
        pre = (f"set -euo pipefail; cfg_servers= cfg_local_socket= cfg_stream={self.tmp}/stream cfg_long_sec=600 "
               f"cfg_mode=batch cfg_mode_file={self.tmp}/mode cfg_lang_file={self.tmp}/lang cfg_waybar_signal=8 "
               "cfg_overlay=1 cfg_tap_ms=300 cfg_caption_px=11 cfg_key=Super+D cfg_cancel_key=Super+Ctrl+D; "
               'layout_lang() { echo en; }; . "$0"')
        env = dict(os.environ, XDG_RUNTIME_DIR=str(self.tmp), HOME=str(self.tmp),
                   PATH=f"{self.tmp}:{os.environ['PATH']}")
        env.pop("DICTATE_LANG", None)
        return subprocess.run(["bash", "-c", pre, str(HERE / "dictate.sh"), *args], env=env,
                              capture_output=True, text=True, timeout=20)

    def wait_out(self, text):
        end = time.monotonic() + 4
        out = self.tmp / "out"
        while time.monotonic() < end:
            if out.exists() and text in out.read_text():
                return True
            time.sleep(0.05)
        return False

    def test_a_stop_during_startup_does_not_kill_the_session(self):
        self.dictate("toggle")
        self.dictate("toggle")
        self.assertTrue(self.wait_out("survived"))
        self.assertEqual((self.state / "state").read_text(), "transcribing")

    def test_toggle_is_latched_and_press_is_held(self):
        self.dictate("toggle")
        self.assertTrue((self.state / "latched").exists())
        self.dictate("cancel")
        self.dictate("press")
        self.assertFalse((self.state / "latched").exists())

    def test_the_mic_key_during_a_hold_latches(self):
        # Sway forgets the release of a key held while another is pressed.
        self.dictate("press")
        self.dictate("input", "next")
        self.assertTrue((self.state / "latched").exists())

    def test_bar_left_click_stops_and_never_starts(self):
        self.dictate("press")
        self.assertTrue(self.wait_out("survived"))
        tip = json.loads(self.dictate("status").stdout)["tooltip"]
        self.assertIn("Click to stop", tip)
        self.assertIn("right-click to cancel", tip)
        self.dictate("stop")
        self.assertTrue(self.wait_out("stopped"))
        (self.state / "state").write_text("idle")
        (self.tmp / "out").unlink()
        self.dictate("stop")
        self.assertEqual((self.state / "state").read_text(), "idle")

    def test_language_choice_beats_the_layout_until_auto(self):
        self.assertIn("follows the keyboard", self.dictate("lang").stdout)
        self.dictate("lang", "ar")
        self.dictate("toggle")
        self.assertEqual((self.state / "lang").read_text(), "ar")
        self.dictate("lang", "mixed")
        self.dictate("toggle")
        self.dictate("cancel")
        self.dictate("toggle")
        self.assertEqual((self.state / "lang").read_text(), "auto")
        self.dictate("lang", "keyboard")
        self.assertIn("follows the keyboard", self.dictate("lang").stdout)
        self.assertEqual(self.dictate("lang", "Klingon!").returncode, 2)


if __name__ == "__main__":
    unittest.main()
