"""The derive queue end to end, without sockets: a fake Whisper and a fake llama-swap, both
workers stepped by hand on a test clock. All text is synthetic."""

import json
import logging
import struct
import unittest

import helpers
from cryptography.hazmat.primitives.ciphers.aead import AESGCM

from diary_brain import db, sealed
from diary_brain.derive import DeriveWorker
from diary_brain.llm import LlmError
from diary_brain.service import Brain
from diary_brain.worker import Worker

# Failures are logged as warnings; keep them out of the test output (assertLogs still sees them).
logging.getLogger("diary_brain").addHandler(logging.NullHandler())

T0 = 1795000000000
EMBED = "qwen3-embedding:0.6b"
IDENTITIES = {"diary:9b": "diary:9b@analysis-9b.gguf:100", EMBED: f"{EMBED}@embed.gguf:10"}
ANSWER = {"mood": {"scale": 4, "words": ["calm"]}, "mentions": [{"kind": "place", "name": "النهر", "sentence": 1}]}


class Clock:
    def __init__(self):
        self.now = T0

    def __call__(self):
        return self.now


class FlakyLlm(helpers.FakeLlm):
    """embed() raises while [embed_down]."""

    embed_down = False

    def embed(self, model, texts, timeout_s=None):
        if self.embed_down:
            raise LlmError("URLError")
        return super().embed(model, texts, timeout_s)


class Harness:
    def __init__(self, llm=None, **cfg):
        self.env = helpers.make_env(**{"analysis_enabled": True, **cfg})
        self.clock = Clock()
        self.llm = llm or helpers.FakeLlm(answers=[ANSWER] * 20, identities=IDENTITIES)
        self.model = helpers.FakeModel()
        self.open()

    def open(self):
        c = self.env.config
        transcriber = helpers.IdleTranscriber(c.models, c.device, c.compute_type, c.idle_unload_s, loader=helpers.ScriptedLoader(self.model))
        self.brain = Brain(c, transcriber=transcriber, clock=self.clock, llm=self.llm)
        self.db = self.brain.db
        self.worker = Worker(self.brain)
        self.derive = DeriveWorker(self.brain)

    def reopen(self, **cfg):
        self.brain.close()
        for k, v in cfg.items():
            setattr(self.env.config, k, v)
        self.open()

    def upload(self, eid=None, rev=1, **meta):
        eid = eid or helpers.new_entry_id()
        self.brain.put_audio("dev", eid, helpers.seal_audio([b"\x00" * 3200]))
        self.brain.put_meta("dev", eid, str(rev), helpers.seal_meta(helpers.meta(eid, **meta)))
        return eid

    def grow(self, eid):
        """The recording goes on: one more audio frame, as the phone appends it."""
        old = self.brain.store.read(eid, "audio")
        opened = sealed.open_sealed(old, helpers.brain_key(), helpers.brain_id(), sealed.ROLE_AUDIO)
        index = len(opened.frames)
        aad = sealed.MAGIC + bytes([sealed.ROLE_AUDIO]) + struct.pack(">Q", index)
        ct = AESGCM(opened.secret).encrypt(opened.header.nonce_prefix + struct.pack(">Q", index), b"\x00" * 3200, aad)
        self.brain.put_audio("dev", eid, old + struct.pack(">I", len(ct)) + ct)

    def transcribed(self):
        eid = self.upload()
        assert self.worker.run_once()
        return eid

    def derive_all(self):
        n = 0
        while self.derive.run_once():
            n += 1
        return n

    def count(self, table, eid=None, where=""):
        q = f"SELECT count(*) FROM {table} WHERE 1 = 1" + (" AND entry_id = ?" if eid else "") + where
        return self.db.conn.execute(q, (eid,) if eid else ()).fetchone()[0]

    def jobs(self, kind=None):
        q = "SELECT * FROM derive_jobs" + (" WHERE kind = ?" if kind else "") + " ORDER BY job_id"
        return self.db.conn.execute(q, (kind,) if kind else ()).fetchall()

    def close(self):
        self.brain.close()
        self.env.cleanup()


class DeriveTest(unittest.TestCase):
    def setUp(self):
        self.h = Harness()

    def tearDown(self):
        self.h.close()

    def test_a_backlog_never_put_off_is_not_deferred(self):
        self.h.transcribed()  # no analysis run known yet: the backlog pass queues it
        self.h.derive.queue_backlogs()
        self.assertEqual([("queued", None)], [(j["state"], j["deferred_since"]) for j in self.h.jobs("analyse")])

    def test_transcript_then_analysis_and_index(self):
        with self.assertLogs("diary_brain", "INFO") as logs:
            eid = self.h.transcribed()
            self.assertTrue(self.h.derive.run_once())
            self.assertTrue(self.h.derive.run_once())
            self.assertFalse(self.h.derive.run_once())
        self.assertEqual(["done", "done"], [j["state"] for j in self.h.jobs()])
        row, mood, mentions = self.h.db.served_analysis(eid)
        self.assertEqual(IDENTITIES["diary:9b"], row["model_id"])
        self.assertEqual(db.transcript_etag(self.h.db.served_transcript(eid)), row["source_etag"])
        self.assertEqual((4, ["calm"]), (mood["scale"], json.loads(mood["words"])))
        self.assertEqual([("place", "النهر", 1)], [(m["kind"], m["name"], m["sentence_idx"]) for m in mentions])
        self.assertEqual(1, self.h.count("analyses", eid))
        self.assertEqual(1, self.h.count("index_entries", eid))
        self.assertEqual(2, self.h.count("sentences_fts", eid))
        self.assertEqual(1, self.h.count("embeddings", eid))  # two short sentences, one chunk
        self.assertEqual([eid], [r["entry_id"] for r in self.h.db.search_fts("تجريبية", 10)])
        self.assertEqual(1, len(self.h.llm.chats))
        self.assertEqual([None], self.h.llm.embed_timeouts)  # indexing keeps the client's long timeout
        out = "\n".join(logs.output)
        self.assertIn("kind analyse done in", out)
        for secret in (eid, "Synthetic", "نغمة", "النهر"):
            self.assertNotIn(secret, out)
        # a second pass, or a restart, queues nothing new
        self.h.reopen()
        self.assertFalse(self.h.derive.run_once())
        self.assertEqual(2, len(self.h.jobs()))

    def test_analysis_waits_for_transcription(self):
        first = self.h.transcribed()
        self.assertTrue(self.h.derive.run_once())  # the index job
        self.h.upload()  # a transcription is queued now
        self.assertTrue(self.h.derive.run_once())
        job = self.h.jobs("analyse")[0]
        self.assertEqual((first, "queued", 0, T0), (job["entry_id"], job["state"], job["attempts"], job["deferred_since"]))
        self.assertEqual(T0 + 300_000, job["next_at"])
        self.assertEqual([], self.h.llm.chats)
        self.assertFalse(self.h.derive.run_once())  # only index work until the recheck
        self.assertTrue(self.h.worker.run_once())  # transcription done
        self.h.clock.now += 300_000
        self.h.derive_all()
        self.assertEqual(2, len(self.h.llm.chats))
        self.assertEqual(T0, self.h.jobs("analyse")[0]["deferred_since"])  # kept once set

    def _analysed_once(self):
        """One entry through analysis, so an analysis run exists."""
        self.h.transcribed()
        self.h.derive_all()
        self.assertEqual(1, len(self.h.llm.chats))

    def test_defers_while_other_model_loaded(self):
        self.h.reopen(resident_models=[EMBED])
        self._analysed_once()
        eid = self.h.transcribed()
        self.h.llm.running_models = ["qwen3.6:35b-a3b", EMBED]
        self.assertTrue(self.h.derive.run_once())  # index: never waits
        self.assertTrue(self.h.derive.run_once())  # analysis: deferred
        self.assertEqual(("queued", T0), tuple(self.h.jobs("analyse")[-1][k] for k in ("state", "deferred_since")))
        self.assertEqual(1, len(self.h.llm.chats))
        self.h.llm.running_models = ["diary:9b", EMBED]  # the resident embedder doesn't count
        self.h.clock.now += 300_000
        self.assertTrue(self.h.derive.run_once())
        self.assertEqual("done", self.h.jobs("analyse")[-1]["state"])
        self.assertIsNotNone(self.h.db.served_analysis(eid)[0])

    def test_runs_after_max_defer(self):
        self._analysed_once()
        self.h.transcribed()
        self.h.llm.running_models = ["qwen3.6:35b-a3b"]
        self.h.derive_all()
        self.assertEqual("queued", self.h.jobs("analyse")[-1]["state"])
        self.h.clock.now += 24 * 3_600_000 + 1
        self.assertTrue(self.h.derive.run_once())
        self.assertEqual("done", self.h.jobs("analyse")[-1]["state"])
        self.assertEqual(2, len(self.h.llm.chats))

    def test_hidden_during_job_stores_nothing(self):
        eid = self.h.transcribed()
        self.assertTrue(self.h.derive.run_once())  # indexed
        self.assertEqual(1, self.h.count("index_entries", eid))
        h = self.h

        class HidingLlm(helpers.FakeLlm):
            def chat_json(self, model, messages, schema):
                h.brain.put_meta("dev", eid, "2", helpers.seal_meta(helpers.meta(eid, hidden=True)))  # hidden while the model answers
                return super().chat_json(model, messages, schema)

        self.h.brain.llm = HidingLlm(answers=[ANSWER], identities=IDENTITIES)
        self.assertTrue(self.h.derive.run_once())
        for table in db.DERIVED_TABLES:
            self.assertEqual(0, self.h.count(table, eid), table)
        self.assertEqual((None, None, []), self.h.db.served_analysis(eid))

    def test_rerecorded_during_job_stores_nothing(self):
        eid = self.h.transcribed()
        self.h.derive_all()
        old = self.h.db.served_analysis(eid)[0]
        self.h.grow(eid)
        self.assertTrue(self.h.worker.run_once())  # new transcript, new derive jobs
        h = self.h

        class RerecordingLlm(helpers.FakeLlm):
            def chat_json(self, model, messages, schema):
                if not self.chats:  # the first answer comes after a re-recording
                    h.grow(eid)
                    assert h.worker.run_once()  # and transcribed again
                return super().chat_json(model, messages, schema)

        self.h.brain.llm = RerecordingLlm(answers=[ANSWER, ANSWER], identities=IDENTITIES)
        self.assertTrue(self.h.derive.run_once())  # index of the second transcript
        self.assertTrue(self.h.derive.run_once())  # analysis of it: stale when it ends
        self.assertEqual(old["source_etag"], self.h.db.served_analysis(eid)[0]["source_etag"])  # old rows stay served
        self.h.derive_all()
        row = self.h.db.served_analysis(eid)[0]
        self.assertEqual(db.transcript_etag(self.h.db.served_transcript(eid)), row["source_etag"])
        self.assertEqual(1, self.h.count("analyses", eid))

    def test_llm_down_retries_and_transcription_continues(self):
        self.h.brain.llm = self.h.llm = helpers.FakeLlm(answers=[LlmError()] * 10, identities=IDENTITIES)
        first = self.h.transcribed()
        self.assertTrue(self.h.derive.run_once())  # index
        with self.assertLogs("diary_brain.derive", "WARNING") as logs:
            self.assertTrue(self.h.derive.run_once())  # attempt 1
        self.assertIn("LlmError", logs.output[0])
        self.assertNotIn(first, logs.output[0])
        second = self.h.upload()
        self.assertTrue(self.h.worker.run_once())  # transcription carries on
        self.assertIsNotNone(self.h.db.served_transcript(second))
        for delay in db.RETRY_DELAYS_S:
            self.h.clock.now += delay * 1000
            self.h.derive_all()
        job = next(j for j in self.h.jobs("analyse") if j["entry_id"] == first)
        self.assertEqual(("failed", 5, "LlmError"), (job["state"], job["attempts"], job["error"]))
        self.assertEqual(1, self.h.count("index_entries", second))
        self.h.clock.now += 86_400_000
        self.h.derive_all()
        self.assertEqual(5, self.h.db.derive_job(job["job_id"])["attempts"])  # stays failed

    def test_identity_failure_is_a_failed_attempt(self):
        self.h.transcribed()
        self.h.derive_all()
        eid = self.h.upload()
        self.h.worker.run_once()
        self.h.llm.identities = {}  # identity() raises KeyError, like llama-swap down
        self.assertTrue(self.h.derive.run_once())
        job = self.h.jobs("index")[-1]
        self.assertEqual((eid, "queued", 1, "KeyError"), (job["entry_id"], job["state"], job["attempts"], job["error"]))

    def test_embedder_change_reindexes_before_switching(self):
        a, b = self.h.transcribed(), self.h.transcribed()
        self.h.derive_all()
        old = self.h.db.active_run("index")
        self.h.llm.identities = {**IDENTITIES, EMBED: f"{EMBED}@embed-v2.gguf:11"}
        c = self.h.transcribed()  # queued in the old run, moved on claim
        self.assertTrue(self.h.derive.run_once())
        new = self.h.brain.derive_runs["index"]
        self.assertNotEqual(old, new)
        steps = 0
        while self.h.derive.run_once():
            steps += 1
            missing = self.h.db.unindexed(new)
            self.assertEqual(new if missing == 0 else old, self.h.db.active_run("index"), missing)
        self.assertGreaterEqual(steps, 3)
        self.assertEqual(new, self.h.db.active_run("index"))
        self.assertEqual({a, b, c}, {r["entry_id"] for r in self.h.db.embedding_rows(new)})
        self.assertEqual({a, b}, {r["entry_id"] for r in self.h.db.embedding_rows(old)})  # the old run is kept

    def test_backlog_on_first_start(self):
        self.h.reopen(analysis_enabled=False)
        a, b = self.h.transcribed(), self.h.transcribed()
        self.assertEqual([], self.h.jobs())
        self.h.llm = helpers.FakeLlm(answers=[ANSWER] * 4)  # no identities: any call at start-up raises
        self.h.reopen(analysis_enabled=True)
        self.assertEqual([], self.h.jobs())
        self.h.llm.identities = dict(IDENTITIES)
        self.h.derive.queue_backlogs()
        self.assertEqual(4, len(self.h.jobs()))
        self.assertEqual({(a, "analyse"), (a, "index"), (b, "analyse"), (b, "index")}, {(j["entry_id"], j["kind"]) for j in self.h.jobs()})
        self.h.reopen()
        self.h.derive.queue_backlogs()
        self.assertEqual(4, len(self.h.jobs()))  # idempotent
        self.h.derive_all()
        self.assertEqual(["done"] * 4, [j["state"] for j in self.h.jobs()])

    def test_first_analysis_run_waits_its_turn(self):
        self.h.reopen(analysis_enabled=False)
        self.h.transcribed()
        self.h.reopen(analysis_enabled=True)
        self.h.upload()  # transcription queued: the analysis model must not load for the backlog
        self.h.derive.queue_backlogs()
        self.assertEqual(["index"], [j["kind"] for j in self.h.jobs()])
        self.assertIsNone(self.h.db.active_run("analyse"))
        self.assertTrue(self.h.worker.run_once())
        self.h.llm.running_models = ["qwen3.6:35b-a3b"]  # then an agent's model is loaded
        self.h.clock.now += 300_000
        self.h.derive_all()
        self.assertEqual(["index", "index"], [j["kind"] for j in self.h.jobs()])
        self.h.clock.now += 24 * 3_600_000  # max_defer_hours since the backlog first waited
        self.h.derive_all()
        self.assertEqual(["done"] * 2, [j["state"] for j in self.h.jobs("analyse")])
        self.assertEqual(2, len(self.h.llm.chats))


    def test_analysis_model_change(self):
        a, b = self.h.transcribed(), self.h.transcribed()
        self.h.derive_all()
        old = self.h.db.active_run("analyse")
        self.h.llm.identities = {**IDENTITIES, "diary:9b": "diary:9b@analysis-9b-v2.gguf:101"}
        c = self.h.transcribed()  # a new transcript: analysed in a new run
        self.h.derive_all()
        new = self.h.db.served_analysis(c)[0]["run_id"]
        self.assertNotEqual(old, new)
        self.assertEqual(old, self.h.db.active_run("analyse"))  # not activated for old entries
        self.assertEqual(old, self.h.db.served_analysis(b)[0]["run_id"])  # old entries keep their rows
        self.assertEqual([], [j for j in self.h.jobs("analyse") if j["run_id"] == new and j["entry_id"] == b])
        # a re-recorded old entry: the new run's row matches the served transcript, so it is served
        self.h.grow(a)
        self.assertTrue(self.h.worker.run_once())
        self.h.derive_all()
        row = self.h.db.served_analysis(a)[0]
        self.assertEqual((new, db.transcript_etag(self.h.db.served_transcript(a))), (row["run_id"], row["source_etag"]))
        self.assertEqual(2, self.h.count("analyses", a))  # the old run's row is kept, not served

    def test_enqueue_refused_after_purge_or_hide(self):
        eid = self.h.transcribed()
        self.h.derive_all()
        run = self.h.db.active_run("index")
        etag = db.transcript_etag(self.h.db.served_transcript(eid))
        self.h.brain.put_meta("dev", eid, "2", helpers.seal_meta(helpers.meta(eid, hidden=True)))
        self.assertFalse(self.h.db.enqueue_derive(eid, run, "index", etag, T0))
        self.h.brain.admin_purge(eid)
        self.assertFalse(self.h.db.enqueue_derive(eid, run, "index", etag, T0))
        self.assertIsNone(self.h.db.entry(eid))  # not recreated
        self.assertEqual([], self.h.jobs())

    def test_retry_failed_requeues_derive_jobs(self):
        self.h.brain.llm = self.h.llm = helpers.FakeLlm(answers=[LlmError()] * 5 + [ANSWER], identities=IDENTITIES)
        eid = self.h.transcribed()
        for delay in (0, *db.RETRY_DELAYS_S):
            self.h.clock.now += delay * 1000
            self.h.derive_all()
        self.assertEqual("failed", self.h.jobs("analyse")[0]["state"])
        self.assertEqual({"requeued": 1}, self.h.brain.admin_retry_failed())
        job = self.h.jobs("analyse")[0]
        self.assertEqual(("queued", 0, None), (job["state"], job["attempts"], job["deferred_since"]))
        self.h.derive_all()
        self.assertIsNotNone(self.h.db.served_analysis(eid)[0])

    def _reembed_pending(self):
        """Two entries in the active index run, then a new embedder: its run is pending."""
        self.h.brain.llm = self.h.llm = FlakyLlm(answers=[ANSWER] * 20, identities=IDENTITIES)
        entries = [self.h.transcribed(), self.h.transcribed()]
        self.h.derive_all()
        old = self.h.db.active_run("index")
        self.h.llm.identities = {**IDENTITIES, EMBED: f"{EMBED}@embed-v2.gguf:11"}
        self.h.reopen()  # the start-up pass sees the new file
        return entries, old

    def test_reembed_outage_heals(self):
        entries, old = self._reembed_pending()
        self.h.llm.embed_down = True
        for delay in (0, *db.RETRY_DELAYS_S):
            self.h.clock.now += delay * 1000
            self.h.derive_all()
        new = self.h.brain.derive_runs["index"]
        self.assertEqual(["failed", "failed"], [j["state"] for j in self.h.jobs("index") if j["run_id"] == new])
        self.assertEqual(old, self.h.db.active_run("index"))
        self.assertEqual({"run_id": new, "missing": 2}, self.h.brain.admin_status()["index_pending"])
        self.h.llm.embed_down = False  # the embedder is back
        self.h.clock.now += 300_000
        self.h.derive_all()
        self.assertEqual(new, self.h.db.active_run("index"))
        self.assertEqual(set(entries), {r["entry_id"] for r in self.h.db.embedding_rows(new)})
        self.assertIn('diary_brain_derive_revived_total{kind="index"} 2', self.h.brain.metrics.render({}))

    def test_fts_finds_new_entry_during_reembed(self):
        entries, old = self._reembed_pending()
        self.h.llm.embed_down = True
        self.h.derive.run_once()  # the backlog pass; the first re-embed job fails
        self.h.llm.embed_down = False
        c = self.h.upload()
        self.h.model.script = [(0.0, 0.5, " Zanzibar"), (0.5, 1.0, " lighthouse.")]
        self.assertTrue(self.h.worker.run_once())
        job = next(j for j in self.h.jobs("index") if j["entry_id"] == c)
        while self.h.db.derive_job(job["job_id"])["state"] != "done":
            self.assertTrue(self.h.derive.run_once())
        self.assertEqual(old, self.h.db.active_run("index"))  # the re-embed is still pending
        self.assertEqual([c], [r["entry_id"] for r in self.h.db.search_fts("zanzibar", 10)])
        self.assertEqual(2, len(self.h.db.search_fts("synthetic", 10)))  # old entries still found

    def test_switching_back_to_an_earlier_run_rederives(self):
        eid = self.h.transcribed()
        self.h.derive_all()
        run_a = self.h.db.active_run()
        etag_a = db.transcript_etag(self.h.db.served_transcript(eid))
        self.h.model.script = [(0.0, 0.5, " Zanzibar"), (0.5, 1.0, " lighthouse"), (1.0, 1.4, " here."), (2.0, 2.6, " منارة"), (2.6, 3.4, " بعيدة")]
        run_b = self.h.brain.admin_rerun(model="fake-model-2")["run_id"]
        while self.h.worker.run_once():
            pass
        self.h.brain.admin_activate(run_b)
        self.h.derive_all()
        self.h.brain.admin_activate(run_a)
        # Until it is re-indexed, the entry's index holds run B's sentences: none may show as A's.
        for mode in ("fts", "semantic", "both"):
            self.assertEqual([], self.h.brain.search("Zanzibar lighthouse", mode=mode)["hits"], mode)
        self.assertEqual("waiting", self.h.brain._analysis_status(self.h.db.entry(eid))["status"])
        self.assertEqual(2, self.h.derive_all())  # the done jobs on A's transcript run again
        self.assertEqual(etag_a, self.h.db.served_analysis(eid)[0]["source_etag"])
        self.assertEqual("done", self.h.brain._analysis_status(self.h.db.entry(eid))["status"])
        hits = self.h.brain.search("تجريبية", mode="fts")["hits"]
        self.assertEqual([(eid, 1)], [(hit["entry_id"], hit["sentence_idx"]) for hit in hits])
        self.assertEqual([etag_a], [r[0] for r in self.h.db.conn.execute("SELECT source_etag FROM index_entries WHERE entry_id = ?", (eid,))])

    def test_only_analysis_jobs_move_the_feed(self):
        eid = self.h.transcribed()
        self.h.derive_all()
        seq = lambda: self.h.db.entry(eid)["seq"]  # noqa: E731
        before = seq()
        self.assertTrue(self.h.db.enqueue_derive(eid, self.h.db.active_run("index"), "index", '"other.1"', self.h.clock()))
        self.assertEqual(before, seq())  # the index is not in the feed
        self.assertTrue(self.h.db.enqueue_derive(eid, self.h.db.active_run("analyse"), "analyse", '"other.1"', self.h.clock()))
        self.assertGreater(seq(), before)  # the analysis status is

    def test_analysis_waits_for_whisper_to_unload(self):
        whisper = self.h.brain.transcriber
        whisper.transcribe("fake-model", b"")  # loads, then unloads (IdleTranscriber)
        whisper._get("fake-model")  # loaded again, as for idle_unload_s after a transcription
        self.assertFalse(self.h.brain.may_analyse(None))
        self.assertFalse(self.h.brain.may_analyse(self.h.clock() - 25 * 3_600_000))  # waiting long doesn't override it
        whisper.unload()
        self.assertTrue(self.h.brain.may_analyse(None))

    def test_max_defer_overrides_only_the_chat_models(self):
        self.h.llm.running_models = ["qwen3.6:35b-a3b"]
        long_ago = self.h.clock() - 25 * 3_600_000
        self.assertFalse(self.h.brain.may_analyse(None))
        self.assertTrue(self.h.brain.may_analyse(long_ago))
        self.h.upload()  # a transcription queued: it goes first, however long analysis waited
        self.assertFalse(self.h.brain.may_analyse(long_ago))

    def test_llama_swap_down_defers_analysis_without_using_attempts(self):
        self._analysed_once()
        self.h.transcribed()
        self.assertTrue(self.h.derive.run_once())  # index

        def down():
            raise LlmError("URLError")

        self.h.llm.running = down
        with self.assertLogs("diary_brain.derive", "INFO") as logs:
            for _ in range(10):
                self.assertTrue(self.h.derive.run_once())
                self.h.clock.now += 300_000
        job = self.h.jobs("analyse")[-1]
        self.assertEqual(("queued", 0, T0, None), (job["state"], job["attempts"], job["deferred_since"], job["error"]))
        self.assertIn("deferred: llama-swap not answering (URLError)", logs.output[0])
        del self.h.llm.running  # back
        self.assertTrue(self.h.derive.run_once())
        self.assertEqual(("done", 1), (self.h.jobs("analyse")[-1]["state"], self.h.jobs("analyse")[-1]["attempts"]))

    def test_backing_off_transcription_does_not_hold_analysis(self):
        self.h.model.fail = RuntimeError("synthetic failure")
        self.h.upload()
        self.assertTrue(self.h.worker.run_once())  # attempt 1 failed: backing off for 60 s
        self.assertTrue(self.h.brain.may_analyse(None))
        self.h.clock.now += 60_000  # due again
        self.assertFalse(self.h.brain.may_analyse(None))
        self.h.db.claim(self.h.clock())  # running
        self.assertFalse(self.h.brain.may_analyse(None))

if __name__ == "__main__":
    unittest.main()
