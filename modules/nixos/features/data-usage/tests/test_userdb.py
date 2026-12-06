import json
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

import userdb  # noqa: E402
from userdb import UserDB  # noqa: E402

FIX = Path(__file__).resolve().parent / "fixtures"


def proc(stdout, code=0):
    return subprocess.CompletedProcess([], code, stdout=stdout, stderr="")


class Tokens(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.root = Path(self.tmp.name) / ".claude"
        (self.root / "projects" / "-home-u-x").mkdir(parents=True)
        self.file = self.root / "projects" / "-home-u-x" / "s1.jsonl"
        self.file.write_text((FIX / "session.jsonl").read_text())
        self.db = UserDB(Path(self.tmp.name) / "user.sqlite")

    def tearDown(self):
        self.db.close()
        self.tmp.cleanup()

    def totals(self):
        return self.db.db.execute(
            "SELECT day, input, cache_read, cache_write, output FROM tokens WHERE session_id='s1' ORDER BY day").fetchall()

    def test_scan_sums_usage(self):
        userdb.scan_transcripts(self.db, [self.root])
        # msg a (two content-block lines, counted once) + msg b on Dec 2; msg c on Dec 3 (local time, Cairo test TZ irrelevant: UTC noon)
        self.assertEqual(self.totals(), [("2026-12-02", 15, 300, 30, 12), ("2026-12-03", 7, 70, 0, 3)])

    def test_scan_incremental(self):
        userdb.scan_transcripts(self.db, [self.root])
        with self.file.open("a") as f:
            f.write(json.dumps({"type": "assistant", "sessionId": "s1", "timestamp": "2026-12-03T12:30:00Z",
                                "message": {"id": "d", "usage": {"input_tokens": 1, "output_tokens": 1}}}) + "\n")
        userdb.scan_transcripts(self.db, [self.root])
        self.assertEqual(self.totals()[-1], ("2026-12-03", 8, 70, 0, 4))

    def test_poisoned_lines_skipped(self):
        with self.file.open("a") as f:
            for bad in ([], {"type": "assistant", "sessionId": {}, "timestamp": "2026-12-03T12:00:00Z",
                         "message": {"id": "x", "usage": {"output_tokens": 1}}},
                        {"type": "assistant", "sessionId": "s1", "cwd": [1], "timestamp": "2026-12-03T12:00:00Z",
                         "message": {"id": "y", "usage": {"output_tokens": "lots"}}}):
                f.write(json.dumps(bad) + "\n")
            f.write(json.dumps({"type": "assistant", "sessionId": "s1", "timestamp": "2026-12-03T12:30:00Z",
                                "message": {"id": "z", "usage": {"output_tokens": 2}}}) + "\n")
        userdb.scan_transcripts(self.db, [self.root])
        # 3 + 1 (bad sessionId: filed under the transcript name) + 0 ("lots") + 2; the [] line ignored
        self.assertEqual(self.totals()[-1][4], 6)
        self.assertFalse(self.db.db.in_transaction)

    def test_symlink_and_fifo_ignored(self):
        import os
        proj = self.root / "projects" / "-home-u-x"
        (proj / "link.jsonl").symlink_to(self.file)
        os.mkfifo(proj / "pipe.jsonl")
        userdb.scan_transcripts(self.db, [self.root])  # must not hang on the FIFO
        self.assertEqual(self.db.db.execute("SELECT count(*) FROM offsets").fetchone(), (1,))

    def test_read_capped_per_pass(self):
        import tokens
        recs, pos, _ = tokens.iter_usage(self.file, 0, None, cap=200)
        self.assertLessEqual(pos, 200)

    def test_partial_line_waits(self):
        with self.file.open("a") as f:
            f.write('{"type": "assistant", "sessionId": "s1"')  # no newline yet
        userdb.scan_transcripts(self.db, [self.root])
        self.assertEqual(len(self.totals()), 2)


class Threads(unittest.TestCase):
    def tearDown(self):
        self.db.close()
        self.tmp.cleanup()

    SHOWN = {
        # `t3 thread show <id> --json`: nested or flat, both accepted
        "t2": {"thread": {"threadId": "t2", "title": "mockups", "parentThreadId": "t1", "projectId": "p1"}},
        "t1": {"threadId": "t1", "title": "Data usage", "parentThreadId": None, "projectId": "p1",
               "branch": "data-usage"},
    }

    def fake_run(self, args, **kw):
        self.calls.append(args)
        tid = args[3] if args[1:3] == ["thread", "show"] else None
        if tid in self.SHOWN:
            return proc(json.dumps(self.SHOWN[tid]))
        return proc("", 1)

    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.db = UserDB(Path(self.tmp.name) / "user.sqlite")
        self.calls = []

    def test_sync_threads_follows_parents(self):
        userdb.sync_threads(self.db, ["t2"], run=self.fake_run, now=1000)
        rows = self.db.db.execute("SELECT thread_id, title, parent_id, project, branch FROM threads ORDER BY thread_id").fetchall()
        self.assertEqual(rows, [("t1", "Data usage", None, "p1", "data-usage"), ("t2", "mockups", "t1", "p1", None)])
        self.assertEqual(self.db.root_of("t2"), "t1")
        self.assertEqual(self.db.root_of("unknown"), "unknown")

    def test_sync_threads_uses_owner_cli(self):
        userdb.sync_threads(self.db, ["t1"], run=self.fake_run, now=1000, base_dir="/home/u/.t3")
        self.assertEqual(self.calls[0], ["t3", "thread", "show", "t1", "--json", "--messages", "0", "--base-dir", "/home/u/.t3"])

    def test_sync_threads_cached(self):
        userdb.sync_threads(self.db, ["t2"], run=self.fake_run, now=1000)
        n = len(self.calls)
        userdb.sync_threads(self.db, ["t2"], run=self.fake_run, now=1000 + 600)  # fresh: no new calls
        self.assertEqual(len(self.calls), n)
        userdb.sync_threads(self.db, ["t2"], run=self.fake_run, now=1000 + 7200, refresh=["t2"])  # active, stale: once more
        self.assertEqual(len(self.calls), n + 1)

    def test_sync_threads_failure_keeps_rows(self):
        userdb.sync_threads(self.db, ["t2"], run=self.fake_run, now=1000)
        userdb.sync_threads(self.db, ["t2", "t9"], run=lambda *a, **k: proc("", 1), now=9000, refresh=["t2"])
        userdb.sync_threads(self.db, ["t2"], run=lambda *a, **k: (_ for _ in ()).throw(OSError("no t3")), now=9999,
                            refresh=["t2"])
        self.assertEqual(self.db.thread("t2")["title"], "mockups")

    def test_unknown_thread_not_retried_every_run(self):
        userdb.sync_threads(self.db, ["t9"], run=self.fake_run, now=1000)
        userdb.sync_threads(self.db, ["t9"], run=self.fake_run, now=1060)
        self.assertEqual(len(self.calls), 1)  # a failed lookup waits for the next hour

    def test_root_of_cycle_safe(self):
        self.db.db.execute("INSERT INTO threads (thread_id, parent_id) VALUES ('a','b'), ('b','a')")
        self.assertIn(self.db.root_of("a"), {"a", "b"})


if __name__ == "__main__":
    unittest.main()
