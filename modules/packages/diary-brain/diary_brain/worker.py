"""The transcription worker: one thread, one job at a time (design §11.7).

Jobs come from the database, so they survive restarts. Each one decrypts the
entry in memory, decodes the audio, runs Whisper and stores the transcript;
a failure is retried with backoff (db.RETRY_DELAYS_S). Logs name the job, the
run and timings, never the entry or anything said in it.
"""

import logging
import threading
import time

from . import audio, sealed

log = logging.getLogger("diary_brain.worker")

POLL_S = 30


class Worker:
    def __init__(self, brain):
        self.brain = brain
        self.event = threading.Event()
        self.stopping = threading.Event()
        self.thread = None
        brain.wake = self.event.set

    def start(self):
        self.thread = threading.Thread(target=self.loop, name="diary-brain-worker", daemon=True)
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
                log.error("worker loop error: %s", type(e).__name__)
                worked = False
            if worked:
                continue
            self.brain.transcriber.maybe_unload()
            self.event.wait(self._sleep_s())
            self.event.clear()

    def _sleep_s(self) -> float:
        wait = POLL_S
        next_at = self.brain.db.next_job_at()
        if next_at is not None:
            wait = min(wait, max(0.1, (next_at - self.brain.clock()) / 1000))
        if self.brain.transcriber.loaded:
            wait = min(wait, max(1.0, self.brain.transcriber.idle_unload_s / 4))
        return wait

    def run_once(self) -> bool:
        """Claims and runs one job; False if none was due."""
        b = self.brain
        job = b.db.claim(b.clock())
        if job is None:
            return False
        job_id = job["job_id"]
        entry = b.db.entry(job["entry_id"])
        run = b.db.run(job["run_id"])
        if entry is None or entry["hidden"] or entry["audio_sha256"] != job["audio_sha256"] or run is None:
            b.db.drop_job(job_id, b.clock())
            log.info("job %d dropped: superseded", job_id)
            return True
        started = time.monotonic()
        try:
            meta_bytes = b.store.read(job["entry_id"], "meta")
            audio_bytes = b.store.read(job["entry_id"], "audio")
            if meta_bytes is None or audio_bytes is None:
                raise FileNotFoundError("sealed file missing")
            meta, _ = sealed.open_meta(meta_bytes, b.key, b.recipient_id, job["entry_id"])
            opened = sealed.open_sealed(audio_bytes, b.key, b.recipient_id, sealed.ROLE_AUDIO)
            if sealed.sha256_hex(audio_bytes) != job["audio_sha256"]:
                raise ValueError("audio changed on disk")
            samples = audio.samples(meta, opened.frames)
            del opened, audio_bytes, meta_bytes
            result = b.transcriber.transcribe(run["model"], samples)
            stored = b.db.save_transcript(job, run["model_id"], result.duration_ms, result.language, result.sentences, b.clock())
        except Exception as e:  # noqa: BLE001 - any failure is retried; only its class is logged
            b.db.fail(job_id, type(e).__name__, b.clock())
            b.metrics.inc("diary_brain_jobs_total", result="failed")
            log.warning("job %d run %s attempt %d failed: %s", job_id, job["run_id"], job["attempts"], type(e).__name__)
            return True
        elapsed = time.monotonic() - started
        if stored:
            b.metrics.inc("diary_brain_jobs_total", result="done")
            b.metrics.inc("diary_brain_audio_seconds_total", result.duration_ms / 1000)
            b.metrics.inc("diary_brain_transcribe_seconds_total", elapsed)
            log.info("job %d run %s done: %.0f s of audio in %.1f s", job_id, job["run_id"], result.duration_ms / 1000, elapsed)
            served = b.db.served_transcript(job["entry_id"])
            if served is not None and served["run_id"] == job["run_id"]:
                b.on_transcript_saved(job["entry_id"])
        else:
            b.metrics.inc("diary_brain_jobs_total", result="superseded")
            log.info("job %d discarded: entry changed while it ran", job_id)
        return True
