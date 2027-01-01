"""The brain's behaviour, independent of HTTP: auth, uploads, the change feed,
transcripts, enrolment and the owner's admin commands (protocol 2026-11-29)."""

import hashlib
import json
import logging
import re
import threading
from datetime import date, datetime, timezone
from pathlib import Path

from . import analyse, auth, db, now_ms, sealed, search, textfold
from .llm import LlamaSwap, LlmError
from .metrics import Metrics
from .store import Store, valid_entry_id, valid_photo_id
from .transcribe import Transcriber

log = logging.getLogger("diary_brain")

API_VERSION = 1
MAX_NAME = 64
MAX_QUERY_CHARS = 512
SEARCH_MODES = ("fts", "semantic", "both")
DERIVE_KINDS = ("index", "analyse")
DERIVE_STATES = ("queued", "deferred", "running", "failed")
# What a run holds, by its kind (`runs`).
RUN_COUNTS = {"transcribe": "transcripts", "analyse": "analyses", "index": "index_entries"}
INDEX_PARAMS = {"chunking": 1}  # bump when search.chunks or what is embedded changes


class ApiError(Exception):
    def __init__(self, status: int, code: str, detail: str = "", **extra):
        super().__init__(code)
        self.status = status
        self.code = code
        self.detail = detail
        self.extra = extra


AUTH_STATUS = {"bad_signature": 401, "unknown_device": 401, "revoked": 401, "clock_skew": 401, "replay": 401}


def _auth_error(e: auth.AuthError) -> ApiError:
    return ApiError(AUTH_STATUS.get(e.code, 401), e.code, e.detail, **e.extra)


class Brain:
    def __init__(self, config, transcriber: Transcriber | None = None, clock=now_ms, llm=None):
        self.config = config
        self.clock = clock
        self.key = sealed.load_brain_key(Path(config.brain_key_file).read_bytes())
        self.public_key = self.key.public_key()
        self.recipient_id = sealed.brain_recipient_id(self.public_key)
        Path(config.state_dir).mkdir(mode=0o700, parents=True, exist_ok=True)
        self.db = db.Database(config.db_path, Path(config.db_key_file).read_text())
        self.store = Store(config.entries_dir)
        # Photos live only on disk (no DB rows), so their check-then-write, the prune after
        # a meta and purge serialise on this instead of a transaction.
        self.photo_lock = threading.Lock()
        self.metrics = Metrics()
        self.transcriber = transcriber or Transcriber(config.models, config.device, config.compute_type, config.idle_unload_s)
        if config.model not in config.models:
            raise ValueError(f"model {config.model!r} is not in models")
        now = self.clock()
        self.ingest_run = self.db.ensure_run(
            config.model, self.transcriber.model_id(config.model), self.transcriber.params(config.model), now
        )
        requeued = self.db.requeue_running(now)
        if requeued:
            log.info("requeued %d interrupted job(s)", requeued)
        self.wake = lambda: None  # the worker replaces this
        # Analysis and search. No llama-swap call here: identity() would load the models at boot.
        self.llm = llm or LlamaSwap(config.llm_url)
        self.wake_derive = lambda: None  # the derive worker replaces this
        self.derive_runs = {}  # kind -> the run derive_run() last resolved
        # Kinds whose backlog the derive worker still has to queue (design §5.5a): all of them at
        # start-up, and a kind again when its run changes.
        self.backlog_due = set(DERIVE_KINDS) if config.analysis_enabled else set()

    def close(self):
        self.db.close()

    # --- auth ---------------------------------------------------------------

    def authenticate(self, method: str, target: str, headers) -> auth.Signed:
        """An enrolled device's signed request (protocol §3), nonce recorded."""
        try:
            signed = auth.parse(headers)
            device = self.db.device(signed.device_id)
            if device is None:
                raise auth.AuthError("unknown_device", "not enrolled")
            if device["revoked_at"] is not None:
                raise auth.AuthError("revoked", "device revoked")
            self._check(signed, method, target, auth.load_device_key(device["public_key"]))
        except auth.AuthError as e:
            raise _auth_error(e) from e
        return signed

    def _check(self, signed, method, target, public_key):
        now = self.clock()
        auth.check_clock(signed, now)
        auth.verify(signed, method, target, public_key)
        if not self.db.use_nonce(signed.device_id, signed.nonce, now, auth.NONCE_TTL_MS):
            raise auth.AuthError("replay", "nonce already used")

    @staticmethod
    def check_body(signed: auth.Signed, body: bytes):
        if hashlib.sha256(body).hexdigest() != signed.content_sha256:
            raise ApiError(400, "hash_mismatch", "body does not match X-Diary-Content-SHA256")

    # --- unauthenticated + enrolment -------------------------------------------

    def brain_info(self) -> dict:
        fp = sealed.fingerprint(self.public_key)
        return {
            "api": API_VERSION,
            "recipient_id": self.recipient_id,
            "fingerprint": sealed.grouped(fp),
            "public_key_pem": sealed.public_pem(self.public_key),
            "max_meta_bytes": self.config.max_meta_bytes,
            "max_audio_bytes": self.config.max_audio_bytes,
            "max_photo_bytes": self.config.max_photo_bytes,
        }

    def enrol(self, method: str, target: str, headers, body: bytes) -> dict:
        """POST /v1/enrol: signed by the key it carries (proof of possession)."""
        try:
            signed = auth.parse(headers)
        except auth.AuthError as e:
            raise _auth_error(e) from e
        self.check_body(signed, body)
        try:
            req = json.loads(body)
            public_der = auth.b64url_decode(req["public_key"].replace("+", "-").replace("/", "_").rstrip("="))
            public_key = auth.load_device_key(public_der)
            name = req.get("name") or "device"
            app = req.get("app")
            app_version = req.get("app_version")
            if not isinstance(name, str) or len(name) > MAX_NAME or not all(isinstance(v, (str, type(None))) for v in (app, app_version)):
                raise ValueError("bad name/app")
        except (ValueError, KeyError, TypeError, AttributeError) as e:
            raise ApiError(400, "bad_request", "enrolment body") from e
        if auth.device_id_for(public_key) != signed.device_id:
            raise ApiError(401, "bad_signature", "device id is not the key's fingerprint")
        try:
            self._check(signed, method, target, public_key)
            row = self.db.request_enrolment(signed.device_id, public_der, name, app, app_version, self.clock(), auth.new_code)
        except auth.AuthError as e:
            raise _auth_error(e) from e
        except db.RateLimited as e:
            raise ApiError(429, "rate_limited", "too many pending enrolments") from e
        except db.Conflict as e:
            raise ApiError(409, e.code, "device already enrolled") from e
        log.info("enrolment requested by device %s", signed.device_id)
        return {
            "request_id": row["request_id"],
            "device_id": row["device_id"],
            "code": auth.show_code(row["code"]),
            "expires_at": row["expires_at"],
        }

    def enrol_status(self, method: str, target: str, headers) -> dict:
        """GET /v1/enrol/status: signed by the pending (or enrolled) key."""
        try:
            signed = auth.parse(headers)
            device = self.db.device(signed.device_id)
            der = device["public_key"] if device else self.db.pending_key(signed.device_id, self.clock())
            if der is None:
                return {"status": self.db.enrol_status(signed.device_id, self.clock())}
            self._check(signed, method, target, auth.load_device_key(der))
        except auth.AuthError as e:
            raise _auth_error(e) from e
        return {"status": self.db.enrol_status(signed.device_id, self.clock())}

    def device_info(self, device_id: str) -> dict:
        d = self.db.device(device_id)
        return {"device_id": d["device_id"], "name": d["name"], "enrolled_at": d["enrolled_at"]}

    # --- uploads --------------------------------------------------------------

    def _entry_id(self, entry_id: str):
        if not valid_entry_id(entry_id):
            raise ApiError(400, "bad_request", "entry id")
        if self.db.is_purged(entry_id):
            raise ApiError(410, "purged")

    def put_meta(self, device_id: str, entry_id: str, rev_text: str | None, data: bytes) -> dict:
        self._entry_id(entry_id)
        if not rev_text or not re.fullmatch(r"[1-9][0-9]{0,18}", rev_text):
            raise ApiError(400, "bad_request", "rev must be a positive integer")
        rev = int(rev_text)
        try:
            meta, _ = sealed.open_meta(data, self.key, self.recipient_id, entry_id)
        except sealed.BadFile as e:
            self.metrics.inc("diary_brain_uploads_total", file="meta", result="rejected")
            raise ApiError(422, e.code, str(e)) from e
        sha = sealed.sha256_hex(data)
        with self.photo_lock:
            try:
                result = self.db.put_meta(
                    entry_id, sha, rev, len(data), device_id, meta, self.clock(), lambda: self.store.write(entry_id, "meta", data)
                )
            except db.Conflict as e:
                self.metrics.inc("diary_brain_uploads_total", file="meta", result="conflict")
                raise ApiError(409, e.code, **e.extra) from e
            # `unchanged` too: a retry after a prune that failed (or a photo left since) still prunes.
            if result in ("stored", "unchanged"):
                self._prune_photos(entry_id, meta)
        self.metrics.inc("diary_brain_uploads_total", file="meta", result=result)
        if result == "stored":
            self._schedule(entry_id)
        return {"entry_id": entry_id, "file": "meta", "result": result, "sha256": sha, "rev": rev, "size": len(data)}

    def put_audio(self, device_id: str, entry_id: str, data: bytes) -> dict:
        self._entry_id(entry_id)
        try:
            new = sealed.open_sealed(data, self.key, self.recipient_id, sealed.ROLE_AUDIO)
        except sealed.BadFile as e:
            self.metrics.inc("diary_brain_uploads_total", file="audio", result="rejected")
            raise ApiError(422, e.code, str(e)) from e
        sha = sealed.sha256_hex(data)

        def extends():
            old = self.store.read(entry_id, "audio")
            if old is None:
                return True
            try:
                return sealed.extends(sealed.open_sealed(old, self.key, self.recipient_id, sealed.ROLE_AUDIO), new)
            except sealed.BadFile:
                return False

        try:
            result = self.db.put_audio(
                entry_id, sha, len(data), device_id, self.clock(), extends, lambda: self.store.write(entry_id, "audio", data)
            )
        except db.Conflict as e:
            self.metrics.inc("diary_brain_uploads_total", file="audio", result="conflict")
            raise ApiError(409, e.code) from e
        self.metrics.inc("diary_brain_uploads_total", file="audio", result=result)
        if result == "stored":
            self._schedule(entry_id)
        return {"entry_id": entry_id, "file": "audio", "result": result, "sha256": sha, "size": len(data)}

    def put_photo(self, device_id: str, entry_id: str, photo_id: str, data: bytes) -> dict:
        """Protocol §5.5: immutable once stored; a re-wrap (same key, nonce prefix, frames) replaces it.

        Files only, no DB row: like audio, accepted before the entry's meta arrives."""
        self._entry_id(entry_id)
        if not valid_photo_id(photo_id):
            raise ApiError(400, "bad_request", "photo id")
        try:
            new = sealed.open_photo(data, self.key, self.recipient_id)
        except sealed.BadFile as e:
            self.metrics.inc("diary_brain_uploads_total", file="photo", result="rejected")
            raise ApiError(422, e.code, str(e)) from e
        sha = sealed.sha256_hex(data)
        with self.photo_lock:
            if self.db.is_purged(entry_id):  # purged while this one was in flight
                raise ApiError(410, "purged")
            old = self.store.read_photo(entry_id, photo_id)
            if old is not None and sealed.sha256_hex(old) == sha:
                result = "unchanged"
            elif old is None or self._same_photo(old, new):
                self.store.write_photo(entry_id, photo_id, data)
                result = "stored"
            else:
                self.metrics.inc("diary_brain_uploads_total", file="photo", result="conflict")
                raise ApiError(409, "immutable", "a different photo is stored under this id")
        self.metrics.inc("diary_brain_uploads_total", file="photo", result=result)
        return {"entry_id": entry_id, "file": "photo", "photo_id": photo_id, "result": result, "sha256": sha, "size": len(data)}

    def _same_photo(self, old: bytes, new: sealed.Opened) -> bool:
        try:
            return sealed.same_frames(sealed.open_photo(old, self.key, self.recipient_id), new)
        except sealed.BadFile:
            return False

    def _prune_photos(self, entry_id: str, meta: dict):
        """After a stored or unchanged meta (under photo_lock): photos it doesn't list are deleted."""
        listed = meta.get("photos")
        keep = {p["id"] for p in listed if isinstance(p, dict) and isinstance(p.get("id"), str)} if isinstance(listed, list) else set()
        for pid in self.store.photo_ids(entry_id) - keep:
            self.store.delete_photo(entry_id, pid)

    def _schedule(self, entry_id: str):
        """After an upload: hide drops derived rows; a finished recording with audio is queued."""
        e = self.db.entry(entry_id)
        if e["hidden"]:
            self.db.drop_derived(entry_id, self.clock())
            return
        ready = e["meta_sha256"] and e["audio_sha256"] and e["codec"] and e["state"] not in ("Recording", "Paused")
        if ready and self.db.enqueue(entry_id, self.ingest_run, e["audio_sha256"], self.clock()):
            self.wake()

    # --- analysis and search (derive work) ---------------------------------------

    def derive_model(self, kind: str) -> str:
        return self.config.analysis_model if kind == "analyse" else self.config.embed_model

    @staticmethod
    def derive_params(kind: str) -> dict:
        return analyse.params() if kind == "analyse" else INDEX_PARAMS

    def derive_run(self, kind: str) -> str:
        """The run [kind] work goes to now: the model file llama-swap serves, with this build's
        params (design §5.5a). Calls llama-swap (and loads the model if needed)."""
        model = self.derive_model(kind)
        run_id = self.db.ensure_run(model, self.llm.identity(model), self.derive_params(kind), self.clock(), kind=kind)
        if self.derive_runs.get(kind) != run_id:
            self.derive_runs[kind] = run_id
            self.backlog_due.add(kind)  # a new run (or the first this process sees): queue what it lacks
        return run_id

    def known_derive_run(self, kind: str) -> str | None:
        """derive_run's last answer, else the active run, without calling llama-swap. A job queued
        there moves to the current run at claim time if the model has changed since."""
        return self.derive_runs.get(kind) or self.db.active_run(kind)

    def on_transcript_saved(self, entry_id: str):
        """After the worker stores the served transcript: queue its analysis and index."""
        if not self.config.analysis_enabled:
            return
        served = self.db.served_transcript(entry_id)
        if served is None:
            return
        now = self.clock()
        for kind in DERIVE_KINDS:
            run_id = self.known_derive_run(kind)
            if run_id is None:
                self.backlog_due.add(kind)  # no run yet: the derive worker's backlog pass picks it up
            else:
                self.db.enqueue_derive(entry_id, run_id, kind, db.transcript_etag(served), now)
        self.wake_derive()

    def queue_backlog(self, kind: str, run_id: str, deferred_since: int | None = None) -> int:
        """Queues [kind] work in [run_id] for every entry that lacks it; idempotent."""
        now = self.clock()
        return sum(
            self.db.enqueue_derive(eid, run_id, kind, etag, now, deferred_since) for eid, etag in self.db.derive_backlog(kind, run_id)
        )

    def may_analyse(self, deferred_since: int | None) -> bool:
        """Turn-taking (design §5.2). Transcription first, always: none pending, and Whisper
        unloaded (it and the analysis model are never loaded together). Then no other on-demand
        chat model loaded, unless the job has waited max_defer_hours already. Raises LlmError
        if llama-swap is down."""
        now = self.clock()
        if self.db.transcription_busy(now) or self.transcriber.loaded:
            return False
        if deferred_since is not None and now - deferred_since > self.config.max_defer_hours * 3_600_000:
            return True
        keep = {self.config.analysis_model, *self.config.resident_models}
        return not [m for m in self.llm.running() if m not in keep]

    def maybe_switch_index(self, run_id: str):
        """A new index run serves search once every transcribed entry is in it (design §5.5a)."""
        if run_id != self.db.active_run("index") and self.db.unindexed(run_id) == 0:
            self.db.activate(run_id, self.clock())
            log.info("index run %s active", run_id)

    # --- reading back ---------------------------------------------------------

    def _status(self, e) -> dict:
        served = self.db.served_transcript(e["entry_id"])
        job = self.db.job_for(e["entry_id"], self.ingest_run, e["audio_sha256"]) if e["audio_sha256"] else None
        if e["hidden"]:
            status = "hidden"
        elif e["meta_sha256"] and not e["codec"]:
            status = "none"
        elif job and job["state"] in ("queued", "running", "failed"):
            status = job["state"]
        elif served:
            status = "done"
        else:
            status = "waiting"
        out = {"status": status, "run_id": None, "model_id": None, "etag": None, "updated_at": None}
        if served and status != "hidden":
            out.update(run_id=served["run_id"], model_id=served["model_id"], etag=_etag(served), updated_at=served["created_at"])
        return out

    def _analysis_status(self, e) -> dict:
        """The feed's `analysis`: the state of the served transcript's analysis. The run and etag
        are those of the analysis served now, which may still be of an older transcript."""
        out = {"status": "hidden", "run_id": None, "model_id": None, "etag": None, "updated_at": None}
        if e["hidden"]:
            return out
        row, _, _ = self.db.served_analysis(e["entry_id"])
        if row is not None:
            out.update(run_id=row["run_id"], model_id=row["model_id"], etag=_etag(row), updated_at=row["created_at"])
        served = self.db.served_transcript(e["entry_id"])
        if served is None:
            out["status"] = "none"
        elif row is not None and row["source_etag"] == _etag(served):
            out["status"] = "done"
        else:
            job = self.db.analyse_job(e["entry_id"], _etag(served))
            if job is None:
                out["status"] = "waiting"
            elif job["state"] == "queued" and job["deferred_since"] is not None:
                out["status"] = "deferred"
            else:
                out["status"] = job["state"]
        return out

    def _entry_json(self, e) -> dict:
        return {
            "entry_id": e["entry_id"],
            "seq": e["seq"],
            "meta": {"sha256": e["meta_sha256"], "rev": e["meta_rev"], "size": e["meta_size"]} if e["meta_sha256"] else None,
            "audio": {"sha256": e["audio_sha256"], "size": e["audio_size"]} if e["audio_sha256"] else None,
            "hidden": bool(e["hidden"]),
            "purge_requested": e["purge_requested_at"] is not None,
            "purged": False,
            "transcript": self._status(e),
            "analysis": self._analysis_status(e),
        }

    @staticmethod
    def _purged_json(p) -> dict:
        return {
            "entry_id": p["entry_id"],
            "seq": p["seq"],
            "meta": None,
            "audio": None,
            "hidden": False,
            "purge_requested": False,
            "purged": True,
            "transcript": None,
            "analysis": None,
        }

    def entry_state(self, entry_id: str) -> dict:
        if not valid_entry_id(entry_id):
            raise ApiError(400, "bad_request", "entry id")
        e = self.db.entry(entry_id)
        if e is None:
            p = self.db.purged_row(entry_id)
            if p is not None:
                return self._purged_json(p)
            raise ApiError(404, "not_found")
        return self._entry_json(e)

    def changes(self, since_text: str | None, limit_text: str | None) -> dict:
        try:
            since = int(since_text or "0")
            limit = int(limit_text or "200")
        except ValueError as ex:
            raise ApiError(400, "bad_request", "since/limit") from ex
        if since < 0 or not 1 <= limit <= 500:
            raise ApiError(400, "bad_request", "since/limit out of range")
        rows, more = self.db.changes(since, limit)
        entries = [self._entry_json(r) if kind == "entry" else self._purged_json(r) for kind, r in rows]
        return {"entries": entries, "next": entries[-1]["seq"] if entries else since, "more": more}

    def _readable(self, entry_id: str):
        """Raises unless what is derived from the entry may be read."""
        if not valid_entry_id(entry_id):
            raise ApiError(400, "bad_request", "entry id")
        if self.db.is_purged(entry_id):
            raise ApiError(410, "purged")
        e = self.db.entry(entry_id)
        if e is None:
            raise ApiError(404, "not_found")
        if e["hidden"]:
            raise ApiError(404, "hidden")

    def transcript(self, entry_id: str, run_id: str | None) -> tuple[dict, str]:
        self._readable(entry_id)
        t = self.db.served_transcript(entry_id, run_id)
        if t is None:
            raise ApiError(404, "not_found", "no transcript yet")
        sentences = [
            {
                "index": s["idx"],
                "start_ms": s["start_ms"],
                "end_ms": s["end_ms"],
                "text": s["text"],
                "language": s["language"],
                "language_prob": s["language_prob"],
                "confidence": s["confidence"],
                "words": json.loads(s["words"]),
            }
            for s in self.db.sentences(entry_id, t["run_id"])
        ]
        body = {
            "entry_id": entry_id,
            "run_id": t["run_id"],
            "model_id": t["model_id"],
            "audio_sha256": t["audio_sha256"],
            "created_at": t["created_at"],
            "duration_ms": t["duration_ms"],
            "language": t["language"],
            "sentences": sentences,
        }
        return body, _etag(t)

    def analysis(self, entry_id: str, run_id: str | None = None) -> tuple[dict, str]:
        self._readable(entry_id)
        row, mood, mentions = self.db.served_analysis(entry_id, run_id)
        if row is None:
            raise ApiError(404, "not_found", "no analysis yet")
        guess = None
        if mood is not None:
            scale, words = mood["scale"], json.loads(mood["words"])
            if scale is not None or words:
                guess = {"scale": scale, "words": words}
        body = {
            "run_id": row["run_id"],
            "model_id": row["model_id"],
            "source_etag": row["source_etag"],
            "mood_guess": guess,
            "mentions": [
                {
                    "kind": m["kind"],
                    "name": m["name"],
                    "sentence_idx": m["sentence_idx"],
                    "want_to_return": None if m["want_to_return"] is None else bool(m["want_to_return"]),
                }
                for m in mentions
            ],
        }
        return body, _etag(row)

    def search(
        self, q: str | None, limit: int | str | None = None, mode: str | None = None,
        date_from: str | None = None, date_to: str | None = None, kind: str | None = None,
        person: str | None = None, place: str | None = None,
    ) -> dict:
        """Sentences matching [q]: by words (fts), by meaning (semantic: the first sentence of
        each nearest chunk), or both lists merged by reciprocal rank. The filters narrow the entries
        before either list is cut to [limit]; `semantic` says whether meaning search ran."""
        q, mode = q or "", mode or "both"
        try:
            limit = 20 if limit is None else int(limit)
        except ValueError as ex:
            raise ApiError(400, "bad_request", "limit") from ex
        if not 1 <= limit <= 50 or mode not in SEARCH_MODES or len(q) > MAX_QUERY_CHARS:
            raise ApiError(400, "bad_request", "q/limit/mode out of range")
        try:
            from_ms = _day_ms(date_from) if date_from else None
            to_ms = _day_ms(date_to) + 86_400_000 if date_to else None
        except ValueError as ex:
            raise ApiError(400, "bad_request", "from/to") from ex
        mentions = [(k, textfold.fold(name.strip())) for k, name in (("person", person), ("place", place)) if name]
        only = None  # every entry
        if date_from or date_to or kind or mentions:
            only = self.db.matching_entries(from_ms, to_ms, kind or None, mentions)
        served = {}  # entry_id -> its served transcript (None if gone)

        def serves(entry_id: str, source_etag: str | None) -> bool:
            """The hit was indexed from the transcript the entry serves now. After `runs activate`
            the index lags until the entry is re-indexed: its sentences may have moved, so none shows."""
            if entry_id not in served:
                served[entry_id] = self.db.served_transcript(entry_id)
            t = served[entry_id]
            return t is not None and db.transcript_etag(t) == source_etag

        found = {}  # via -> (entry_id, sentence idx), best first
        if mode != "semantic":
            found["fts"] = [(r["entry_id"], r["idx"]) for r in self.db.search_fts(q, limit, only) if serves(r["entry_id"], r["source_etag"])]
        semantic = False
        if mode != "fts":
            try:
                ranked = self._semantic(q, limit, serves, only)
                if ranked is not None:
                    found["semantic"], semantic = ranked, True
            except (LlmError, ValueError) as e:  # ValueError: vectors of another size
                log.warning("semantic search unavailable: %s", type(e).__name__)
                if mode == "semantic":
                    raise ApiError(503, "unavailable", "the embedder is not answering") from e
        scores = search.rrf_scores(list(found.values()))
        hits, sentences = [], {}
        for (entry_id, idx), score in sorted(scores.items(), key=lambda item: item[1], reverse=True):
            if entry_id not in sentences:
                t = served.get(entry_id)
                rows = self.db.sentences(entry_id, t["run_id"]) if t else []
                sentences[entry_id] = {s["idx"]: s for s in rows}
            s = sentences[entry_id].get(idx)
            if s is None:  # the index is behind a newer, shorter transcript (or the entry just went)
                continue
            via = [name for name, ranked in found.items() if (entry_id, idx) in ranked]
            hits.append(
                {
                    "entry_id": entry_id,
                    "sentence_idx": idx,
                    "start_ms": s["start_ms"],
                    "end_ms": s["end_ms"],
                    "text": s["text"],
                    "score": score,
                    "via": "both" if len(via) > 1 else via[0],
                }
            )
        return {"hits": hits[:limit], "semantic": semantic}

    def _semantic(self, q: str, limit: int, serves, only: list[str] | None) -> list[tuple[str, int]] | None:
        """None while there is no index to search."""
        run_id = self.db.active_run("index")
        if run_id is None:  # nothing indexed yet
            return None
        # The embedder that made the run's vectors, which after a model change is not yet the configured one.
        model = self.db.run(run_id)["model"]
        hits = search.semantic(self.db, self.llm, model, run_id, q, limit, timeout_s=self.config.search_embed_timeout_s, entry_ids=only)
        return [(entry_id, idx) for entry_id, idx, _ in hits if serves(entry_id, self.db.index_source(entry_id, run_id))]

    def purge_request(self, entry_id: str, requested: bool) -> dict:
        self._entry_id(entry_id)
        if not self.db.set_purge_request(entry_id, requested, self.clock()):
            raise ApiError(404, "not_found")
        return {"entry_id": entry_id, "purge_requested": requested}

    # --- admin (the owner, over the Unix socket) -----------------------------------

    def admin(self, cmd: str, args: dict):
        handler = getattr(self, "admin_" + cmd.replace("-", "_"), None)
        if handler is None:
            raise ValueError(f"unknown command {cmd!r}")
        return handler(**args)

    def admin_status(self):
        return {
            "recipient_id": self.recipient_id,
            "fingerprint": sealed.grouped(sealed.fingerprint(self.public_key)),
            "public_url": self.config.public_url,
            "ingest_run": self.ingest_run,
            "active_run": self.db.active_run(),
            "model_loaded": self.transcriber.loaded,
            "jobs": self.db.job_counts(),
            "derive": self._derive_counts(),
            "index_pending": self._pending_index(),
            **self.db.counts(),
        }

    def _derive_counts(self) -> dict:
        counts = self.db.derive_counts()
        return {kind: {state: counts.get((kind, state), 0) for state in DERIVE_STATES} for kind in DERIVE_KINDS}

    def _pending_index(self) -> dict | None:
        """The index run that isn't serving search yet, and how many entries it still lacks."""
        run_id = self.derive_runs.get("index") or self.db.newest_run("index")
        if run_id is None or run_id == self.db.active_run("index"):
            return None
        return {"run_id": run_id, "missing": self.db.unindexed(run_id)}

    def admin_enrol_list(self):
        return [_enrol_json(r) for r in self.db.pending_enrolments(self.clock())]

    def admin_enrol_show(self, code: str):
        r = self.db.enrolment_by_code(auth.normalize_code(code), self.clock())
        if r is None:
            raise ValueError("no pending enrolment with that code (expired?)")
        return {**_enrol_json(r), "brain_fingerprint": sealed.grouped(sealed.fingerprint(self.public_key))}

    def admin_enrol_approve(self, code: str):
        r = self.db.approve(auth.normalize_code(code), self.clock())
        if r is None:
            raise ValueError("no pending enrolment with that code (expired?)")
        log.info("device %s enrolled", r["device_id"])
        return {"device_id": r["device_id"], "name": r["name"]}

    def admin_enrol_reject(self, code: str):
        if not self.db.reject(auth.normalize_code(code), self.clock()):
            raise ValueError("no pending enrolment with that code")
        return {"rejected": True}

    def admin_devices(self):
        return [
            {k: d[k] for k in ("device_id", "name", "app", "app_version", "enrolled_at", "revoked_at")} for d in self.db.devices()
        ]

    def admin_revoke(self, device_id: str):
        if not self.db.revoke(device_id, self.clock()):
            raise ValueError("no such active device")
        log.info("device %s revoked", device_id)
        return {"revoked": device_id}

    def admin_runs(self):
        return [
            {
                "run_id": r["run_id"],
                "kind": r["kind"],
                "model": r["model"],
                "model_id": r["model_id"],
                "created_at": r["created_at"],
                "note": r["note"],
                "active": bool(r["active"]),
                "ingest": r["run_id"] == self.ingest_run,
                RUN_COUNTS[r["kind"]]: r["done"],
                "pending": r["pending"],
            }
            for r in self.db.runs()
        ]

    def admin_activate(self, run_id: str):
        if not self.db.activate(run_id, self.clock()):
            raise ValueError("no such run")
        if self.config.analysis_enabled and self.db.run(run_id)["kind"] == "transcribe":
            self.backlog_due.update(DERIVE_KINDS)  # every served transcript may have changed
            self.wake_derive()
        return {"active": run_id}

    def admin_rerun(
        self,
        model: str | None = None,
        kind: str = "transcribe",
        date_from: str | None = None,
        date_to: str | None = None,
        note: str | None = None,
    ):
        """A new [kind] run over every entry (or those recorded in [date_from, date_to], UTC days).
        [model] is for transcription; analysis and index runs take the known run's model file."""
        if kind not in db.KINDS:
            raise ValueError(f"unknown run kind {kind!r}")
        from_ms = _day_ms(date_from) if date_from else None
        to_ms = _day_ms(date_to) + 86_400_000 if date_to else None
        if kind != "transcribe":
            if model is not None:
                raise ValueError("a model is only for transcribe")
            return self._rerun_derive(kind, from_ms, to_ms, note)
        if model is None:
            raise ValueError("transcribe needs a model")
        if model not in self.config.models:
            raise ValueError(f"model {model!r} is not configured (have: {', '.join(sorted(self.config.models))})")
        now = self.clock()
        run_id = self.db.create_run(model, self.transcriber.model_id(model), self.transcriber.params(model), note, now)
        queued = sum(self.db.enqueue(r["entry_id"], run_id, r["audio_sha256"], now) for r in self.db.entries_for_run(from_ms, to_ms))
        self.wake()
        return {"run_id": run_id, "queued": queued}

    def _rerun_derive(self, kind: str, from_ms: int | None, to_ms: int | None, note: str | None) -> dict:
        """An index run serves search only once it holds every entry, so the backlog pass queues
        the ones outside the dates too."""
        if not self.config.analysis_enabled:
            raise ValueError("analysis is not enabled")
        # No llama-swap call: identity() would load the analysis model now, on the admin
        # thread, and could evict an agent's model (design §2). The new run takes the known
        # run's model file; if llama-swap serves another by the first job, the job moves to
        # that model's run at claim time (as any job does).
        known = self.known_derive_run(kind)
        if known is None:
            raise ValueError(f"no {kind} run yet: the first one starts by itself")
        now = self.clock()
        run_id = self.db.create_run(self.derive_model(kind), self.db.run(known)["model_id"], self.derive_params(kind), note, now, kind=kind)
        self.derive_runs[kind] = run_id
        queued = 0
        for r in self.db.entries_for_run(from_ms, to_ms):
            served = self.db.served_transcript(r["entry_id"])
            if served is None:
                continue
            self.db.supersede_derive(r["entry_id"], run_id, kind)
            queued += self.db.enqueue_derive(r["entry_id"], run_id, kind, db.transcript_etag(served), now)
        self.backlog_due.add(kind)
        self.wake_derive()
        return {"run_id": run_id, "queued": queued}

    def admin_jobs(self):
        return [dict(j) for j in self.db.jobs()]

    def admin_retry_failed(self):
        n = self.db.retry_failed(self.clock())
        self.wake()
        self.wake_derive()
        return {"requeued": n}

    def admin_purge_list(self):
        return [dict(r) for r in self.db.purge_requests()]

    def admin_purge(self, entry_id: str):
        if not valid_entry_id(entry_id):
            raise ValueError("not an entry id")
        with self.photo_lock:  # no photo upload lands between the tombstone and the unlink
            purged = self.db.purge(entry_id, self.clock(), lambda: self.store.delete(entry_id))
        if not purged:
            raise ValueError("already purged")
        log.info("an entry was purged")
        return {"purged": entry_id}

    # --- metrics ------------------------------------------------------------------

    def gauges(self) -> dict:
        counts = self.db.counts()
        jobs = {s: 0 for s in ("queued", "running", "failed")}
        jobs.update({k: v for k, v in self.db.job_counts().items() if k != "done"})
        return {
            "diary_brain_jobs": jobs,
            "diary_brain_derive_jobs": {
                (("kind", kind), ("state", state)): n for kind, states in self._derive_counts().items() for state, n in states.items()
            },
            "diary_brain_entries": counts["entries"],
            "diary_brain_transcripts": counts["transcripts"],
            "diary_brain_devices": counts["devices"],
            "diary_brain_model_loaded": 1 if self.transcriber.loaded else 0,
        }


def _etag(t) -> str:
    return db.transcript_etag(t)


def _enrol_json(r) -> dict:
    return {
        "code": auth.show_code(r["code"]),
        "device_id": r["device_id"],
        "name": r["name"],
        "app": r["app"],
        "app_version": r["app_version"],
        "created_at": r["created_at"],
        "expires_at": r["expires_at"],
    }


def _day_ms(text: str) -> int:
    """The start of the UTC day YYYY-MM-DD; ValueError for anything else."""
    if not re.fullmatch(r"\d{4}-\d\d-\d\d", text):
        raise ValueError("not YYYY-MM-DD")
    d = date.fromisoformat(text)
    return int(datetime(d.year, d.month, d.day, tzinfo=timezone.utc).timestamp() * 1000)
