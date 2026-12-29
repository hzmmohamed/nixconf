"""`dictate recover` / `dictate last`: what was copied is what is reported."""
import argparse
import contextlib
import io
import os
import subprocess
import tempfile
import time
import unittest
from pathlib import Path

from support import HERE, load, script


def draft(ds, text, status="done", age=0, **meta):
    d = ds.Draft.create("en", "batch", "mic", journal=False, t0=time.time() - age)
    d.write_audio(b"\1\0" * ds.RATE)
    d.close_audio()
    if text is not None:
        d.set_commits([ds.commit_entry(0, 0, ds.RATE, True, text, status == "done", None)])
    d.save(status=status, complete=status == "done", **meta)
    return d


def run(fn, **args):
    """(exit code, stderr) of a command."""
    err = io.StringIO()
    args = {"id": None, "latest": False, "type": False, "copy": False, "all": False, "fresh": False,
            "delay": 0.0} | args
    try:
        with contextlib.redirect_stdout(io.StringIO()), contextlib.redirect_stderr(err):
            fn(argparse.Namespace(**args))
    except SystemExit as e:
        return e.code or 0, err.getvalue()
    return 0, err.getvalue()


class Running(unittest.TestCase):
    def setUp(self):
        self.ds = load()
        # A live process whose command line names dictate-stream.
        p = subprocess.Popen(["bash", "-c", "read -r _", "dictate-stream"], stdin=subprocess.PIPE)
        self.addCleanup(p.wait)
        self.addCleanup(p.stdin.close)
        self.pid = p.pid

    def test_copy_takes_what_is_ready_and_does_not_claim_the_draft(self):
        d = draft(self.ds, "ready so far", "transcribing", pid=self.pid)
        code, err = run(self.ds.cmd_recover, id=d.id, copy=True)
        self.assertEqual(code, self.ds.EXIT_RUNNING)
        self.assertIn("wl-copy -- ready so far", self.ds.calls())
        self.assertIn("so far", err)
        self.assertEqual(self.ds.Draft.load(d.path).status, "transcribing")

    def test_nothing_ready_copies_nothing(self):
        d = draft(self.ds, None, "transcribing", pid=self.pid)
        self.assertEqual(run(self.ds.cmd_recover, id=d.id, copy=True)[0], self.ds.EXIT_RUNNING)
        self.assertEqual(self.ds.calls(), [])


class Finished(unittest.TestCase):
    def setUp(self):
        self.ds = load()

    def test_an_empty_draft_is_not_reported_as_copied(self):
        d = draft(self.ds, "")
        self.assertEqual(run(self.ds.cmd_recover, id=d.id, copy=True)[0], 1)

    def test_last_pastes_the_whole_newest_text_again(self):
        draft(self.ds, "older", age=60)
        draft(self.ds, "newest", age=30)
        draft(self.ds, "thrown away", "cancelled")
        self.assertEqual(run(self.ds.cmd_last)[0], 0)
        calls = self.ds.calls()
        self.assertTrue(any(c.startswith("wl-copy") and c.endswith("-- newest") for c in calls), calls)
        self.assertTrue(any(c.startswith("wtype") for c in calls))

    def test_last_without_a_draft_fails(self):
        code, err = run(self.ds.cmd_last)
        self.assertEqual(code, 1)
        self.assertIn("no dictation", err)


class Shell(unittest.TestCase):
    """What the launcher actions tell the user (dictate.sh, a fake engine)."""

    def dictate(self, *args, code=0, err=""):
        tmp = Path(tempfile.mkdtemp())
        script(tmp / "notify-send", f'echo "$*" >> {tmp}/log')
        script(tmp / "stream", f"""echo "$*" >> {tmp}/args
case $1 in
drafts) echo '[{{"id":"2026-01-02_030405-abcd","status":"transcribing","duration":3,"words":"hi"}}]' ;;
input) echo '{{"preferred":null,"current":{{"label":"mic"}}}}' ;;
*) echo "dictate: {err}" >&2; exit {code} ;;
esac""")
        # The list: the draft, below the settings; then its action.
        script(tmp / "pick", f"tee -a {tmp}/menu | grep -m1 -E '#abcd|^Copy text'")
        env = dict(os.environ, XDG_RUNTIME_DIR=str(tmp), HOME=str(tmp), DICTATE_LANG="en",
                   DICTATE_LAUNCHER=str(tmp / "pick"), PATH=f"{tmp}:{os.environ['PATH']}")
        preamble = (f"set -euo pipefail; cfg_servers= cfg_local_socket= cfg_stream={tmp}/stream "
                    f"cfg_mode=batch cfg_mode_file={tmp}/mode cfg_lang_file={tmp}/lang cfg_waybar_signal=8 cfg_overlay=1; . \"$0\"")
        r = subprocess.run(["bash", "-c", preamble, str(HERE / "dictate.sh"), *args], env=env,
                           capture_output=True, text=True, timeout=20)
        log = tmp / "log"
        return r, log.read_text() if log.exists() else "", (tmp / "args").read_text() + (
            (tmp / "menu").read_text() if (tmp / "menu").exists() else "")

    def test_copy_done(self):
        self.assertIn("Copied the draft's text", self.dictate("menu")[1])

    def test_copy_of_a_running_draft_says_what_happened(self):
        _, said, _ = self.dictate("menu", code=3, err="Still transcribing: copied the text so far")
        self.assertIn("Still transcribing: copied the text so far", said)
        self.assertNotIn("Copied the draft's text", said)
        self.assertNotIn("critical", said)

    def test_copy_failure_is_an_error(self):
        self.assertIn("critical", self.dictate("menu", code=1, err="boom")[1])

    def test_the_menu_starts_with_what_does_not_scroll_away(self):
        lines = self.dictate("menu")[2].splitlines()
        at = {k: next(i for i, x in enumerate(lines) if x.startswith(k)) for k in (
            "Paste last dictation", "Microphone", "Language", "Mode", "Next dictation: work", "Transcribing")}
        self.assertEqual(sorted(at, key=at.get), list(at))

    def test_last_pastes_after_the_launcher_closed(self):
        r, said, args = self.dictate("last")
        self.assertEqual((r.returncode, said), (0, ""))
        self.assertIn("last --delay 0.5", args)

    def test_last_failure_is_shown(self):
        self.assertIn("no dictation", self.dictate("last", code=1, err="no dictation to paste")[1])


if __name__ == "__main__":
    os.environ.setdefault("LC_ALL", "C.UTF-8")
    unittest.main()
