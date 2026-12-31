"""Cancel and press while a dictation is being transcribed."""
import json
import os
import subprocess
import tempfile
import threading
import time
import unittest
from pathlib import Path

from support import Engine, HERE, load, script, session, speak

PREAMBLE = """set -euo pipefail
cfg_servers="" cfg_local_socket="" cfg_stream="$FAKE_STREAM" cfg_mode=batch
cfg_mode_file="$HOME/mode" cfg_long_sec=600 cfg_waybar_signal=8 cfg_overlay=1
cfg_tap_ms=300 cfg_caption_px=11 cfg_cancel_key="Super+Ctrl+D"
layout_lang() { echo en; }
"""


class CancelSession(unittest.TestCase):
    def test_cancel_ends_the_wait_and_keeps_the_draft(self):
        ds = load()
        server = Engine("late", delay=6)
        self.addCleanup(server.close)
        ds.CFG["servers"] = [server.url]
        sess = session(ds)
        speak(ds, sess)
        timer = threading.Timer(0.5, sess.request_cancel)
        timer.start()
        t = time.monotonic()
        self.assertEqual(ds.finish(sess), "cancelled")
        self.assertLess(time.monotonic() - t, 2)
        self.assertEqual(ds.Draft.load(sess.draft.path).status, "cancelled")
        self.assertFalse([c for c in ds.calls() if c.startswith(("wtype", "wl-copy"))])


class Keys(unittest.TestCase):
    """dictate.sh against a stand-in session process in the transcribing state."""

    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp())
        self.log = self.tmp / "log"
        self.log.write_text("")
        self.state = self.tmp / "dictate"
        self.state.mkdir()
        # `dictate` runs with notify-send from PATH here.
        script(self.tmp / "notify-send", f'echo "notify $*" >> {self.log}')
        ready = self.tmp / "ready"
        self.sess = subprocess.Popen(["bash", "-c", f"""
            trap 'echo cancelled >> {self.log}; exit 0' USR2
            : > {ready}; while :; do read -rt 0.1 <> <(:) || true; done"""])
        self.addCleanup(self.sess.wait)
        self.addCleanup(self.sess.kill)
        while not ready.exists():
            time.sleep(0.02)
        (self.state / "pid").write_text(str(self.sess.pid))
        (self.state / "state").write_text("transcribing")

    def dictate(self, *args):
        env = dict(os.environ, XDG_RUNTIME_DIR=str(self.tmp), HOME=str(self.tmp), DICTATE_LANG="en",
                   FAKE_STREAM="false", PATH=f"{self.tmp}:{os.environ['PATH']}")
        return subprocess.run(["bash", "-c", PREAMBLE + '. "$0"', str(HERE / "dictate.sh"), *args],
                              env=env, capture_output=True, text=True, timeout=20)

    def test_cancel_reaches_a_transcribing_session(self):
        self.assertEqual(self.dictate("cancel").returncode, 0)
        self.sess.wait(5)
        self.assertIn("cancelled", self.log.read_text())
        self.assertEqual((self.state / "state").read_text(), "idle")

    def test_press_says_why_nothing_starts(self):
        self.assertEqual(self.dictate("press").returncode, 0)
        self.assertIn("Super+Ctrl+D", self.log.read_text())
        self.assertIsNone(self.sess.poll())

    def test_bar_tooltip_tells_how_to_cancel(self):
        self.assertIn("cancel", json.loads(self.dictate("status").stdout)["tooltip"])


if __name__ == "__main__":
    unittest.main()
