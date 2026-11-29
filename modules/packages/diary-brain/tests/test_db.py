import os
import shutil
import tempfile
import unittest
from pathlib import Path

import helpers  # noqa: F401 - sys.path

from diary_brain import db

MARKER = "SYNTHETIC-MARKER-7f3a"


class DatabaseTest(unittest.TestCase):
    def setUp(self):
        self.dir = Path(tempfile.mkdtemp())
        self.path = str(self.dir / "brain.db")
        self.key = os.urandom(32).hex()
        self.db = db.Database(self.path, self.key)

    def tearDown(self):
        self.db.close()
        shutil.rmtree(self.dir, ignore_errors=True)

    def test_wrong_key_does_not_open(self):
        self.db.close()
        with self.assertRaises(db.WrongKey):
            db.Database(self.path, os.urandom(32).hex())
        self.db = db.Database(self.path, self.key)  # the right one still does

    def test_key_format(self):
        with self.assertRaises(ValueError):
            db.parse_key("not hex")
        self.assertEqual("ab" * 32, db.parse_key(" " + "AB" * 32 + "\n"))

    def test_no_plaintext_on_disk(self):
        run = self.db.ensure_run("m", "faster-whisper/m/int8", {}, 1)
        eid = helpers.new_entry_id()
        self.db.put_audio(eid, "a" * 64, 1, "dev", 1, lambda: True, lambda: None)
        self.db.put_meta(eid, "b" * 64, 1, 1, "dev", {"state": "Done", "codec": "opus"}, 1, lambda: None)
        self.db.enqueue(eid, run, "a" * 64, 1)
        job = self.db.claim(1)
        sentence = {"start_ms": 0, "end_ms": 1, "text": MARKER, "language": "en", "words": [{"text": MARKER}]}
        self.assertTrue(self.db.save_transcript(job, "faster-whisper/m/int8", 1, "en", [sentence], 2))
        self.db.close()
        raw = b"".join(p.read_bytes() for p in self.dir.iterdir())
        self.assertNotIn(MARKER.encode(), raw)
        self.assertNotIn(eid.encode(), raw)
        self.db = db.Database(self.path, self.key)
        self.assertEqual(MARKER, self.db.sentences(eid, run)[0]["text"])

    def test_jobs_survive_a_crash_and_back_off(self):
        run = self.db.ensure_run("m", "id", {}, 0)
        eid = helpers.new_entry_id()
        self.db.put_audio(eid, "a" * 64, 1, "dev", 0, lambda: True, lambda: None)
        self.assertTrue(self.db.enqueue(eid, run, "a" * 64, 0))
        self.assertFalse(self.db.enqueue(eid, run, "a" * 64, 0))  # deduplicated
        job = self.db.claim(0)
        self.assertEqual("running", job["state"])
        self.assertIsNone(self.db.claim(0))
        # crash: reopen, the running job is queued again
        self.db.close()
        self.db = db.Database(self.path, self.key)
        self.assertEqual(1, self.db.requeue_running(10))
        job = self.db.claim(10)
        self.assertEqual(2, job["attempts"])
        self.db.fail(job["job_id"], "OutOfMemoryError", 10)
        self.assertIsNone(self.db.claim(10))  # backing off
        self.assertIsNotNone(self.db.claim(10 + db.RETRY_DELAYS_S[1] * 1000))

    def test_failed_after_last_retry(self):
        run = self.db.ensure_run("m", "id", {}, 0)
        eid = helpers.new_entry_id()
        self.db.enqueue(eid, run, "a" * 64, 0)
        t = 0
        for _ in range(len(db.RETRY_DELAYS_S) + 1):
            t += 10_000_000
            job = self.db.claim(t)
            self.db.fail(job["job_id"], "RuntimeError", t)
        self.assertEqual({"failed": 1}, self.db.job_counts())
        self.assertEqual(1, self.db.retry_failed(t))
        self.assertIsNotNone(self.db.claim(t))

    def test_new_audio_supersedes_queued_job(self):
        run = self.db.ensure_run("m", "id", {}, 0)
        eid = helpers.new_entry_id()
        self.db.enqueue(eid, run, "a" * 64, 0)
        self.db.enqueue(eid, run, "b" * 64, 0)
        jobs = self.db.jobs()
        self.assertEqual(1, len(jobs))

    def test_runs(self):
        a = self.db.ensure_run("m", "id-a", {"x": 1}, 0)
        self.assertEqual(a, self.db.ensure_run("m", "id-a", {"x": 1}, 5))
        self.assertEqual(a, self.db.active_run())
        b = self.db.ensure_run("m2", "id-b", {}, 6)
        self.assertEqual(a, self.db.active_run())  # a new ingest run doesn't take over
        self.assertTrue(self.db.activate(b, 7))
        self.assertEqual(b, self.db.active_run())
        self.assertFalse(self.db.activate("nope", 8))

    def test_nonces(self):
        self.assertTrue(self.db.use_nonce("d", "n1", 0, 600))
        self.assertFalse(self.db.use_nonce("d", "n1", 1, 600))
        self.assertTrue(self.db.use_nonce("e", "n1", 1, 600))
        self.assertTrue(self.db.use_nonce("d", "n1", 1000, 600))  # outside the TTL: pruned


if __name__ == "__main__":
    unittest.main()
