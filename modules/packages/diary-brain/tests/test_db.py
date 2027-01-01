import os
import shutil
import tempfile
import unittest
from pathlib import Path
from unittest import mock

import helpers  # noqa: F401 - sys.path

from sqlcipher3 import dbapi2 as sqlcipher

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

    def _build_v1(self, version="1"):
        """Replaces the fresh database with one as schema 1 wrote it. Returns (entry, active run, other run)."""
        self.db.close()
        for p in self.dir.iterdir():
            p.unlink()
        eid = helpers.new_entry_id()
        c = sqlcipher.connect(self.path, isolation_level=None)
        c.execute(f"PRAGMA key = \"x'{self.key}'\"")
        for statement in db.V1_SCHEMA.split(";"):
            if statement.strip():
                c.execute(statement)
        c.execute("INSERT INTO kv VALUES ('schema_version', ?), ('seq', '7')", (version,))
        c.execute("INSERT INTO runs VALUES ('run-old', 'm', 'id-old', '{}', 1, 'ingest', 0)")
        c.execute("INSERT INTO runs VALUES ('run-live', 'm', 'id-live', '{}', 2, 'ingest', 1)")
        c.execute("INSERT INTO entries (entry_id, seq, audio_sha256, updated_at) VALUES (?, 7, ?, 3)", (eid, "a" * 64))
        c.execute("INSERT INTO transcripts VALUES (?, 'run-live', ?, 'id-live', 3, 2000, 'en', 6)", (eid, "a" * 64))
        for idx, text in enumerate(["We walked to the river.", "\u0627\u0644\u062c\u0648 \u062c\u0645\u064a\u0644 today."]):
            c.execute("INSERT INTO sentences VALUES (?, 'run-live', ?, 0, 1, ?, 'en', 0.9, 0.9, '[]')", (eid, idx, text))
        c.execute(
            "INSERT INTO jobs (entry_id, run_id, audio_sha256, state, next_at, created_at, updated_at) VALUES (?, 'run-old', ?, 'queued', 4, 4, 4)",
            (eid, "a" * 64),
        )
        c.close()
        return eid

    def test_migrates_v1_database(self):
        eid = self._build_v1()
        self.db = db.Database(self.path, self.key)
        self.assertEqual("2", self.db._kv("schema_version"))
        served = self.db.served_transcript(eid)
        self.assertEqual(("run-live", 6), (served["run_id"], served["rev"]))
        self.assertEqual(2, len(self.db.sentences(eid, "run-live")))
        self.assertEqual({"queued": 1}, self.db.job_counts())
        self.assertEqual(7, self.db.entry(eid)["seq"])
        self.assertEqual(["transcribe", "transcribe"], [r["kind"] for r in self.db.runs()])
        self.assertEqual("run-live", self.db.active_run("transcribe"))
        for table in db.DERIVED_TABLES:
            self.assertEqual(0, self.db.conn.execute(f"SELECT count(*) FROM {table}").fetchone()[0], table)
        self.assertEqual(1, self.db.conn.execute("SELECT v FROM sentences_fts_config WHERE k = 'secure-delete'").fetchone()[0])
        # a second open of the migrated database changes nothing
        self.db.close()
        self.db = db.Database(self.path, self.key)
        self.assertEqual("run-live", self.db.active_run())

    def test_failed_migration_leaves_v1_untouched(self):
        self._build_v1()
        with mock.patch.object(db, "V2_SCHEMA", db.V2_SCHEMA + "; CREATE TABLE kv (x)"):
            with self.assertRaises(sqlcipher.OperationalError):
                db.Database(self.path, self.key)
        self.db = db.Database(self.path, self.key)  # fails if anything of the first try stayed
        self.assertEqual("2", self.db._kv("schema_version"))

    def test_unknown_version_still_refuses(self):
        self._build_v1(version="3")
        with self.assertRaises(RuntimeError):
            db.Database(self.path, self.key)

    def test_active_run_is_per_kind(self):
        t = self.db.ensure_run("m", "id", {}, 0)
        a = self.db.ensure_run("m", "id", {}, 1, kind="analyse")  # same model and params, another kind
        self.assertNotEqual(t, a)
        self.assertEqual(t, self.db.active_run())
        self.assertEqual(a, self.db.active_run("analyse"))
        self.assertIsNone(self.db.active_run("index"))
        b = self.db.create_run("m2", "id-b", {}, None, 2, kind="analyse")
        self.assertTrue(self.db.activate(b, 3))
        self.assertEqual(b, self.db.active_run("analyse"))
        self.assertEqual(t, self.db.active_run("transcribe"))
        self.assertEqual("analyse", self.db.run(b)["kind"])

    def _derive(self, eid, state):
        """One synthetic row for [eid] in every derived table."""
        with self.db.tx() as c:
            c.execute(
                "INSERT INTO derive_jobs (entry_id, run_id, kind, source_etag, state, next_at, created_at, updated_at) VALUES (?, 'r', 'analyse', 'r.1', ?, 0, 0, 0)",
                (eid, state),
            )
            c.execute("INSERT INTO mood_guesses VALUES (?, 'r', 'r.1', 3, '[]', 0, 1)", (eid,))
            c.execute("INSERT INTO mentions VALUES (?, 'r', 0, 'place', 'river', 0, NULL)", (eid,))
            c.execute("INSERT INTO analyses VALUES (?, 'r', 'r.1', 'id', 0, 1)", (eid,))
            c.execute("INSERT INTO index_entries VALUES (?, 'r', 'r.1', 'id', 0)", (eid,))
            c.execute("INSERT INTO embeddings VALUES (?, 'r', 0, 0, x'00000000')", (eid,))
            c.execute("INSERT INTO sentences_fts (text, entry_id, run_id, idx) VALUES ('river', ?, 'r', 0)", (eid,))

    def _derived_counts(self, eid):
        return {t: self.db.conn.execute(f"SELECT count(*) FROM {t} WHERE entry_id = ?", (eid,)).fetchone()[0] for t in db.DERIVED_TABLES}

    def test_purge_and_hide_clear_derived_tables(self):
        gone, hidden, busy, kept = (helpers.new_entry_id() for _ in range(4))
        run = self.db.ensure_run("m", "id", {}, 0, kind="analyse")
        for eid, state in ((gone, "running"), (hidden, "queued"), (busy, "running"), (kept, "queued")):
            self.db.put_audio(eid, "a" * 64, 1, "dev", 0, lambda: True, lambda: None)
            self._derive(eid, state)
        self.db.purge(gone, 1, lambda: None)
        self.db.drop_derived(hidden, 1)
        self.db.drop_derived(busy, 1)
        none = dict.fromkeys(db.DERIVED_TABLES, 0)
        self.assertEqual(none, self._derived_counts(gone))
        self.assertEqual(none, self._derived_counts(hidden))
        self.assertEqual({**none, "derive_jobs": 1}, self._derived_counts(busy))  # a running job stays, as in `jobs`
        self.assertEqual(dict.fromkeys(db.DERIVED_TABLES, 1), self._derived_counts(kept))
        self.assertEqual(run, self.db.active_run("analyse"))  # runs are never dropped

    def test_nonces(self):
        self.assertTrue(self.db.use_nonce("d", "n1", 0, 600))
        self.assertFalse(self.db.use_nonce("d", "n1", 1, 600))
        self.assertTrue(self.db.use_nonce("e", "n1", 1, 600))
        self.assertTrue(self.db.use_nonce("d", "n1", 1000, 600))  # outside the TTL: pruned


if __name__ == "__main__":
    unittest.main()
