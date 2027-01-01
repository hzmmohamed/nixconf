"""The derive worker: analysis (mood and mentions) and the search index, one job at a time,
in a thread of its own so transcription never waits behind it (design §5.1, §5.2, §5.5a).

Jobs come from `derive_jobs`, keyed by the served transcript's etag. Before an analysis job
the worker takes turns with transcription and with the chat models agents use; index jobs
use the resident embedder and never wait. No DB lock is held across a llama-swap call.
Logs name the job, the run, the kind and timings, never the entry or anything said in it.
"""

import logging
import threading
import time

from . import analyse, db, search
from .llm import LlmError
from .service import DERIVE_KINDS

log = logging.getLogger("diary_brain.derive")

POLL_S = 30
# The embedder's ubatch is 1024 tokens: a longer single sentence is cut for embedding only
# (full-text search still holds all of it).
EMBED_MAX_CHARS = 1500


class DeriveWorker:
    def __init__(self, brain):
        self.brain = brain
        self.event = threading.Event()
        self.stopping = threading.Event()
        self.thread = None
        # While analysis has to wait its turn, only index jobs are claimed until this time (ms).
        self.analyse_blocked_until = 0
        # Since when (ms) the first deploy's analysis backlog has been put off; None if it hasn't.
        self.backlog_waiting_since = None
        self.backlog_retry_at = 0  # after llama-swap failed the backlog pass (ms)
        self.revive_at = 0  # the next look for failed jobs of a pending index run (ms)
        brain.wake_derive = self.event.set

    def start(self):
        self.thread = threading.Thread(target=self.loop, name="diary-brain-derive", daemon=True)
        self.thread.start()

    def stop(self):
        self.stopping.set()
        self.event.set()
        if self.thread:
            self.thread.join(timeout=30)

    def loop(self):
        while not self.stopping.is_set():
            try:
                worked = self.run_once()
            except Exception as e:  # noqa: BLE001 - the loop must survive anything
                log.error("derive loop error: %s", type(e).__name__)
                worked = False
            if worked:
                continue
            self.event.wait(self._sleep_s())
            self.event.clear()

    def _kinds(self, now: int) -> tuple[str, ...]:
        return ("index",) if now < self.analyse_blocked_until else DERIVE_KINDS

    def _sleep_s(self) -> float:
        b = self.brain
        now = b.clock()
        wait = POLL_S
        next_at = b.db.next_derive_at(self._kinds(now))
        if now < self.analyse_blocked_until:
            next_at = min(next_at or self.analyse_blocked_until, self.analyse_blocked_until)
        if next_at is not None:
            wait = min(wait, max(0.1, (next_at - now) / 1000))
        return wait

    def _block_analysis(self, now: int):
        self.analyse_blocked_until = now + self.brain.config.defer_recheck_s * 1000

    def queue_backlogs(self):
        """Queues the work each due kind's run lacks (start-up, or a run that changed).

        The index run is resolved through llama-swap (the embedder is resident, so cheap). The
        analysis run is the known one; only when there is none yet (the first deploy) is it
        resolved, and then only when analysis may run, since that loads the analysis model."""
        b = self.brain
        for kind in [k for k in DERIVE_KINDS if k in b.backlog_due]:
            now = b.clock()
            if kind == "index":
                run_id = b.derive_run("index")
                if run_id != b.db.active_run("index"):
                    # A re-embed still pending: jobs that failed for good (an outage) go again,
                    # or the switch-over would never come.
                    revived = b.db.revive_failed_derive(run_id, now)
                    if revived:
                        # No cap: an outage that never ends shows in this counter and in `status`.
                        b.metrics.inc("diary_brain_derive_revived_total", revived, kind=kind)
                        log.info("run %s kind index: %d failed job(s) requeued", run_id, revived)
            else:
                run_id = b.known_derive_run("analyse")
                if run_id is None:
                    if now < self.analyse_blocked_until:
                        continue
                    if not b.may_analyse(self.backlog_waiting_since):
                        if self.backlog_waiting_since is None:
                            self.backlog_waiting_since = now
                        self._block_analysis(now)
                        continue
                    run_id = b.derive_run("analyse")
            # Discarded before reading the backlog: a transcript saved meanwhile flags it again.
            b.backlog_due.discard(kind)
            # Jobs of a backlog that already waited its turn don't wait max_defer_hours again.
            since = self.backlog_waiting_since if kind == "analyse" else None
            if kind == "analyse":
                self.backlog_waiting_since = None
            queued = b.queue_backlog(kind, run_id, since)
            if queued:
                log.info("run %s kind %s: %d backlog job(s) queued", run_id, kind, queued)
            if kind == "index":
                b.maybe_switch_index(run_id)

    def _check_pending_index(self, now: int):
        """When idle, every defer_recheck_s: a pending index run with failed jobs gets a backlog
        pass, which checks the embedder is back (identity) and requeues them."""
        pending = self.brain.derive_runs.get("index")
        if now < self.revive_at or pending is None or pending == self.brain.db.active_run("index"):
            return
        self.revive_at = now + self.brain.config.defer_recheck_s * 1000
        if self.brain.db.failed_derive_count(pending):
            self.brain.backlog_due.add("index")

    def run_once(self) -> bool:
        """Queues any due backlog, then claims and runs one job; False if none was due."""
        b = self.brain
        if b.backlog_due and b.clock() >= self.backlog_retry_at:
            try:
                self.queue_backlogs()
            except Exception as e:  # noqa: BLE001 - retried after defer_recheck_s; only the class is logged
                self.backlog_retry_at = b.clock() + b.config.defer_recheck_s * 1000
                log.warning("backlog not queued: %s", type(e).__name__)
        now = b.clock()
        job = b.db.claim_derive(now, self._kinds(now))
        if job is None:
            self._check_pending_index(now)
            return False
        job_id, kind = job["job_id"], job["kind"]
        entry = b.db.entry(job["entry_id"])
        served = b.db.served_transcript(job["entry_id"])
        if entry is None or entry["hidden"] or served is None or db.transcript_etag(served) != job["source_etag"]:
            b.db.drop_derive_job(job_id, now)
            b.metrics.inc("diary_brain_derive_total", kind=kind, result="superseded")
            log.info("job %d run %s kind %s dropped: superseded", job_id, job["run_id"], kind)
            return True
        started = time.monotonic()
        try:
            if kind == "analyse":
                try:
                    turn, why = b.may_analyse(job["deferred_since"]), "not analysis's turn"
                except LlmError as e:
                    # llama-swap down: not the job's fault, so not an attempt. Retrying at once
                    # would burn every queued job's attempts in a loop during an outage.
                    turn, why = False, f"llama-swap not answering ({e})"
                if not turn:
                    b.db.defer_derive(job_id, now + b.config.defer_recheck_s * 1000, now)
                    self._block_analysis(now)
                    b.metrics.inc("diary_brain_derive_total", kind=kind, result="deferred")
                    log.info("job %d run %s kind %s deferred: %s", job_id, job["run_id"], kind, why)
                    return True
            run_id = b.derive_run(kind)
            run = b.db.run(job["run_id"])
            current = b.db.run(run_id)
            if run is None or (run["model_id"], run["params"]) != (current["model_id"], current["params"]):
                # The model file (or this build's params) changed since the job was queued:
                # its work belongs to the current run, never mixed into the old one.
                b.db.enqueue_derive(job["entry_id"], run_id, kind, job["source_etag"], now)
                b.db.drop_derive_job(job_id, now)
                b.metrics.inc("diary_brain_derive_total", kind=kind, result="moved")
                log.info("job %d run %s kind %s moved to run %s", job_id, job["run_id"], kind, run_id)
                return True
            model = b.derive_model(kind)
            sentences = [(s["idx"], s["text"]) for s in b.db.sentences(job["entry_id"], served["run_id"])]
            if kind == "index":
                parts = search.chunks(sentences, max_chars=EMBED_MAX_CHARS)
                vectors = b.llm.embed(model, [text[:EMBED_MAX_CHARS] for _, _, text in parts]) if parts else []
                rows = [(first, last, search.to_blob(v)) for (first, last, _), v in zip(parts, vectors, strict=True)]
                stored = b.db.save_index(job, run["model_id"], sentences, rows, b.clock())
            else:
                result = analyse.analyse(b.llm, model, sentences)
                stored = b.db.save_analysis(job, run["model_id"], result, b.clock())
        except Exception as e:  # noqa: BLE001 - any failure is retried; only its class is logged
            b.db.fail_derive(job_id, type(e).__name__, b.clock())
            b.metrics.inc("diary_brain_derive_total", kind=kind, result="failed")
            log.warning("job %d run %s kind %s attempt %d failed: %s", job_id, job["run_id"], kind, job["attempts"], type(e).__name__)
            return True
        elapsed = time.monotonic() - started
        if stored:
            b.metrics.inc("diary_brain_derive_total", kind=kind, result="done")
            b.metrics.inc("diary_brain_derive_seconds_total", elapsed, kind=kind)
            log.info("job %d run %s kind %s done in %.1f s", job_id, job["run_id"], kind, elapsed)
            if kind == "index":
                b.maybe_switch_index(job["run_id"])
        else:
            b.metrics.inc("diary_brain_derive_total", kind=kind, result="superseded")
            log.info("job %d run %s kind %s discarded: entry changed while it ran", job_id, job["run_id"], kind)
        return True
