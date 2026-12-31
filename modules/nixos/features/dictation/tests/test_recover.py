"""`dictate recover`: what was copied is what is reported."""
import argparse
import contextlib
import io
import os
import subprocess
import time
import unittest

from support import load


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


if __name__ == "__main__":
    os.environ.setdefault("LC_ALL", "C.UTF-8")
    unittest.main()
