"""Tests for speak-selection's controls (toggle, pause, stop) without the
model or a desktop: SPEAK_MODEL=silence synthesizes zeros, and fake
wl-paste / notify-send / gdbus / pw-cat sit first on PATH.
"""
import os
import subprocess
import sys
import tempfile
import time
import unittest
from pathlib import Path

SCRIPT = Path(__file__).parent.parent / "speak-selection.py"

FAKES = {
    "wl-paste": '#!/bin/sh\ncase " $* " in *" --primary "*) printf %s "$FAKE_PRIMARY";; *) printf %s "$FAKE_CLIPBOARD";; esac\n',
    "notify-send": '#!/bin/sh\necho "notify $*" >> "$FAKE_LOG"\necho 7\n',
    "gdbus": '#!/bin/sh\necho "gdbus $*" >> "$FAKE_LOG"\n',
    # Reads everything, then holds like a player still draining its buffer.
    "pw-cat": '#!/bin/sh\ncat > "$FAKE_PLAYED"\nsleep "${FAKE_HOLD:-0}"\n',
}


class Control(unittest.TestCase):
    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp())
        bindir = self.tmp / "bin"
        bindir.mkdir()
        for name, body in FAKES.items():
            p = bindir / name
            p.write_text(body)
            p.chmod(0o755)
        (self.tmp / "run").mkdir(mode=0o700)
        self.env = {
            **os.environ,
            "PATH": f"{bindir}:{os.environ['PATH']}",
            "XDG_RUNTIME_DIR": str(self.tmp / "run"),
            "SPEAK_MODEL": "silence",
            "FAKE_LOG": str(self.tmp / "log"),
            "FAKE_PLAYED": str(self.tmp / "played"),
            "FAKE_PRIMARY": "Hello there. This is a test.",
            "FAKE_CLIPBOARD": "",
        }
        self.procs = []

    def tearDown(self):
        for p in self.procs:
            if p.poll() is None:
                p.kill()
                p.wait()

    def run_cmd(self, *args, **env):
        return subprocess.run([sys.executable, str(SCRIPT), *args],
                              env={**self.env, **env}, capture_output=True,
                              text=True, timeout=10)

    def start_speaker(self, **env):
        p = subprocess.Popen([sys.executable, str(SCRIPT)],
                             env={**self.env, "FAKE_HOLD": "30", **env})
        self.procs.append(p)
        played = self.tmp / "played"
        for _ in range(100):
            if played.exists() and (self.tmp / "run" / "speak-selection.pid").exists():
                return p
            time.sleep(0.05)
        self.fail("speaker never started playing")

    def log(self):
        f = self.tmp / "log"
        return f.read_text() if f.exists() else ""

    def state(self, pid):
        return Path(f"/proc/{pid}/stat").read_text().rsplit(")", 1)[1].split()[0]

    def test_speaks_primary_selection(self):
        r = self.run_cmd()
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertGreater((self.tmp / "played").stat().st_size, 0)
        self.assertIn("Speaking", self.log())
        self.assertIn("CloseNotification", self.log())

    def test_falls_back_to_clipboard(self):
        r = self.run_cmd(FAKE_PRIMARY="", FAKE_CLIPBOARD="From the clipboard.")
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertGreater((self.tmp / "played").stat().st_size, 0)

    def test_nothing_selected(self):
        r = self.run_cmd(FAKE_PRIMARY="  \n", FAKE_CLIPBOARD="")
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertFalse((self.tmp / "played").exists())
        self.assertIn("Nothing selected", self.log())

    def test_only_symbols_is_nothing_to_read(self):
        r = self.run_cmd(FAKE_PRIMARY="*** ---")
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertFalse((self.tmp / "played").exists())
        self.assertIn("Nothing to read", self.log())

    def test_second_toggle_stops(self):
        p = self.start_speaker()
        r = self.run_cmd()
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertEqual(p.wait(timeout=5), -15)
        # Stopping never starts a second voice.
        self.assertEqual(self.log().count("Speaking"), 1)

    def test_stale_pidfile_is_ignored(self):
        (self.tmp / "run" / "speak-selection.pid").write_text("999999\n")
        r = self.run_cmd()
        self.assertEqual(r.returncode, 0, r.stderr)
        self.assertGreater((self.tmp / "played").stat().st_size, 0)

    def test_pause_and_resume(self):
        p = self.start_speaker()
        self.assertEqual(self.run_cmd("pause").returncode, 0)
        self.assertEqual(self.state(p.pid), "T")
        self.assertIn("Paused", self.log())
        self.assertEqual(self.run_cmd("pause").returncode, 0)
        self.assertNotEqual(self.state(p.pid), "T")

    def test_stop_while_paused(self):
        p = self.start_speaker()
        self.run_cmd("pause")
        self.assertEqual(self.run_cmd("stop").returncode, 0)
        self.assertEqual(p.wait(timeout=5), -15)
        self.assertFalse((self.tmp / "run" / "speak-selection.paused").exists())

    def test_pause_and_stop_when_idle_do_nothing(self):
        self.assertEqual(self.run_cmd("pause").returncode, 0)
        self.assertEqual(self.run_cmd("stop").returncode, 0)
        self.assertFalse((self.tmp / "played").exists())


if __name__ == "__main__":
    unittest.main()
