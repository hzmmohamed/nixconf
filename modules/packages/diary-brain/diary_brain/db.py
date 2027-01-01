"""The brain's database: SQLCipher (design §11.6), one connection behind one lock.

Everything that isn't a sealed file lives here, encrypted page by page with a
raw 256-bit key: the device registry, enrolment requests, seen nonces, the
entry index (fields decoded from meta), runs, the job queue, transcripts and
what is derived from them (analysis and search).
Every change to an entry takes a new value of the global `seq` counter, which
is what the change feed (protocol §6.1) pages through.
"""

import json
import re
import secrets
import threading
from contextlib import contextmanager

from sqlcipher3 import dbapi2 as sqlcipher

from . import new_ulid
from .textfold import fold, fts_query

SCHEMA_VERSION = 2
# Each kind of work has its own runs, with one active run per kind.
KINDS = ("transcribe", "analyse", "index")
# Rows derived from a transcript, keyed by entry_id: purge and hide clear them all.
DERIVED_TABLES = ("derive_jobs", "mood_guesses", "mentions", "analyses", "index_entries", "embeddings", "sentences_fts")
# Where a derive job's result lives, by kind.
_RESULT_TABLE = {"analyse": "analyses", "index": "index_entries"}
ENROL_TTL_MS = 10 * 60_000
MAX_PENDING_ENROLMENTS = 4
# Seconds before attempt 2, 3, 4, 5; after the 5th failure a job stays `failed`.
RETRY_DELAYS_S = (60, 300, 1800, 7200)

V1_SCHEMA = """
CREATE TABLE kv (key TEXT PRIMARY KEY, value TEXT NOT NULL);
CREATE TABLE devices (
  device_id TEXT PRIMARY KEY, public_key BLOB NOT NULL, name TEXT NOT NULL,
  app TEXT, app_version TEXT, enrolled_at INTEGER NOT NULL, revoked_at INTEGER);
CREATE TABLE enrol_requests (
  request_id TEXT PRIMARY KEY, code TEXT NOT NULL UNIQUE, device_id TEXT NOT NULL,
  public_key BLOB NOT NULL, name TEXT NOT NULL, app TEXT, app_version TEXT,
  created_at INTEGER NOT NULL, expires_at INTEGER NOT NULL,
  status TEXT NOT NULL);  -- pending | approved | rejected
CREATE TABLE nonces (
  device_id TEXT NOT NULL, nonce TEXT NOT NULL, seen_at INTEGER NOT NULL,
  PRIMARY KEY (device_id, nonce));
CREATE INDEX nonces_seen ON nonces (seen_at);
CREATE TABLE entries (
  entry_id TEXT PRIMARY KEY, seq INTEGER NOT NULL,
  meta_sha256 TEXT, meta_rev INTEGER, meta_size INTEGER, meta_device TEXT,
  audio_sha256 TEXT, audio_size INTEGER, audio_device TEXT,
  recorded_at INTEGER, zone TEXT, kind TEXT, codec TEXT, state TEXT,
  hidden INTEGER NOT NULL DEFAULT 0, duration_ms INTEGER,
  purge_requested_at INTEGER, updated_at INTEGER NOT NULL);
CREATE INDEX entries_seq ON entries (seq);
CREATE TABLE purged (entry_id TEXT PRIMARY KEY, seq INTEGER NOT NULL, purged_at INTEGER NOT NULL);
CREATE INDEX purged_seq ON purged (seq);
CREATE TABLE runs (
  run_id TEXT PRIMARY KEY, model TEXT NOT NULL, model_id TEXT NOT NULL, params TEXT NOT NULL,
  created_at INTEGER NOT NULL, note TEXT, active INTEGER NOT NULL DEFAULT 0);
CREATE TABLE jobs (
  job_id INTEGER PRIMARY KEY, entry_id TEXT NOT NULL, run_id TEXT NOT NULL,
  audio_sha256 TEXT NOT NULL, state TEXT NOT NULL,  -- queued | running | done | failed
  attempts INTEGER NOT NULL DEFAULT 0, next_at INTEGER NOT NULL, error TEXT,
  created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL,
  UNIQUE (entry_id, run_id, audio_sha256));
CREATE INDEX jobs_queue ON jobs (state, next_at, job_id);
CREATE TABLE transcripts (
  entry_id TEXT NOT NULL, run_id TEXT NOT NULL, audio_sha256 TEXT NOT NULL,
  model_id TEXT NOT NULL, created_at INTEGER NOT NULL, duration_ms INTEGER,
  language TEXT, rev INTEGER NOT NULL,
  PRIMARY KEY (entry_id, run_id));
CREATE TABLE sentences (
  entry_id TEXT NOT NULL, run_id TEXT NOT NULL, idx INTEGER NOT NULL,
  start_ms INTEGER NOT NULL, end_ms INTEGER NOT NULL, text TEXT NOT NULL,
  language TEXT, language_prob REAL, confidence REAL, words TEXT NOT NULL,
  PRIMARY KEY (entry_id, run_id, idx));
"""

# What schema 2 adds on top of 1. A fresh database runs both, so it can't drift from a migrated one.
V2_SCHEMA = """
ALTER TABLE runs ADD COLUMN kind TEXT NOT NULL DEFAULT 'transcribe';
CREATE TABLE derive_jobs (
  job_id INTEGER PRIMARY KEY, entry_id TEXT NOT NULL, run_id TEXT NOT NULL, kind TEXT NOT NULL,
  source_etag TEXT NOT NULL, state TEXT NOT NULL,  -- queued | running | done | failed
  attempts INTEGER NOT NULL DEFAULT 0, next_at INTEGER NOT NULL, deferred_since INTEGER, error TEXT,
  created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL,
  UNIQUE (entry_id, run_id, source_etag));
CREATE INDEX derive_jobs_queue ON derive_jobs (state, next_at, job_id);
CREATE TABLE mood_guesses (
  entry_id TEXT NOT NULL, run_id TEXT NOT NULL, source_etag TEXT NOT NULL,
  scale INTEGER, words TEXT NOT NULL, created_at INTEGER NOT NULL, rev INTEGER NOT NULL,
  PRIMARY KEY (entry_id, run_id));
CREATE TABLE mentions (
  entry_id TEXT NOT NULL, run_id TEXT NOT NULL, idx INTEGER NOT NULL,
  kind TEXT NOT NULL, name TEXT NOT NULL, sentence_idx INTEGER, want_to_return INTEGER,
  PRIMARY KEY (entry_id, run_id, idx));
CREATE TABLE analyses (
  entry_id TEXT NOT NULL, run_id TEXT NOT NULL, source_etag TEXT NOT NULL,
  model_id TEXT NOT NULL, created_at INTEGER NOT NULL, rev INTEGER NOT NULL,
  PRIMARY KEY (entry_id, run_id));
CREATE TABLE index_entries (
  entry_id TEXT NOT NULL, run_id TEXT NOT NULL, source_etag TEXT NOT NULL,
  model_id TEXT NOT NULL, created_at INTEGER NOT NULL,
  PRIMARY KEY (entry_id, run_id));
CREATE TABLE embeddings (
  entry_id TEXT NOT NULL, run_id TEXT NOT NULL, first_idx INTEGER NOT NULL,
  last_idx INTEGER NOT NULL, vector BLOB NOT NULL,
  PRIMARY KEY (entry_id, run_id, first_idx));
CREATE VIRTUAL TABLE sentences_fts USING fts5 (
  text, entry_id UNINDEXED, run_id UNINDEXED, idx UNINDEXED,
  tokenize='unicode61 remove_diacritics 2');
-- Deleted text leaves the index segments at once, not at some later merge (purge means gone).
INSERT INTO sentences_fts (sentences_fts, rank) VALUES ('secure-delete', 1)
"""


class WrongKey(Exception):
    """The database doesn't open with this key (or isn't a SQLCipher database)."""


class RateLimited(Exception):
    pass


class Conflict(Exception):
    def __init__(self, code: str, **extra):
        super().__init__(code)
        self.code = code
        self.extra = extra


def parse_key(text: str) -> str:
    """The database key file: 64 hex chars (32 random bytes), surrounding whitespace ignored."""
    key = text.strip().lower()
    if not re.fullmatch(r"[0-9a-f]{64}", key):
        raise ValueError("database key must be 64 hex characters")
    return key


def transcript_etag(t) -> str:
    """The etag of a transcript row (protocol §6.2); derived rows record it as their source."""
    return f'"{t["run_id"]}.{t["rev"]}"'


class Database:
    def __init__(self, path: str, hex_key: str):
        self.lock = threading.RLock()
        self.conn = sqlcipher.connect(path, check_same_thread=False, isolation_level=None)
        self.conn.row_factory = sqlcipher.Row
        # Raw key: no KDF, the key is already 256 random bits.
        self.conn.execute(f"PRAGMA key = \"x'{parse_key(hex_key)}'\"")
        try:
            self.conn.execute("SELECT count(*) FROM sqlite_master").fetchone()
        except sqlcipher.DatabaseError as e:
            self.conn.close()
            raise WrongKey("database does not open with this key") from e
        self.conn.execute("PRAGMA journal_mode = WAL")  # the WAL is encrypted too
        self.conn.execute("PRAGMA synchronous = FULL")
        self.conn.execute("PRAGMA temp_store = MEMORY")  # no plaintext temp files
        self.conn.execute("PRAGMA secure_delete = ON")
        self._migrate()

    def close(self):
        with self.lock:
            self.conn.close()

    @contextmanager
    def tx(self):
        with self.lock:
            self.conn.execute("BEGIN IMMEDIATE")
            try:
                yield self.conn
            except BaseException:
                self.conn.execute("ROLLBACK")
                raise
            self.conn.execute("COMMIT")

    def _migrate(self):
        """Creates the schema, or brings a version 1 database up to it, in one transaction."""
        with self.tx() as c:
            if c.execute("SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = 'kv'").fetchone():
                version = int(self._kv("schema_version"))
                if version == SCHEMA_VERSION:
                    return
                if version != 1:
                    raise RuntimeError(f"database schema {version}, this build knows {SCHEMA_VERSION}")
                script = V2_SCHEMA
            else:
                script = V1_SCHEMA + V2_SCHEMA
            for statement in script.split(";"):
                if statement.strip():
                    c.execute(statement)
            c.execute("INSERT OR IGNORE INTO kv VALUES ('seq', '0')")
            c.execute("INSERT OR REPLACE INTO kv VALUES ('schema_version', ?)", (str(SCHEMA_VERSION),))

    def _kv(self, key):
        row = self.conn.execute("SELECT value FROM kv WHERE key = ?", (key,)).fetchone()
        return row[0] if row else None

    def _next_seq(self, c) -> int:
        return int(c.execute("UPDATE kv SET value = CAST(value AS INTEGER) + 1 WHERE key = 'seq' RETURNING value").fetchone()[0])

    # --- devices and enrolment ---------------------------------------------

    def device(self, device_id: str):
        with self.lock:
            return self.conn.execute("SELECT * FROM devices WHERE device_id = ?", (device_id,)).fetchone()

    def devices(self):
        with self.lock:
            return self.conn.execute("SELECT * FROM devices ORDER BY enrolled_at").fetchall()

    def revoke(self, device_id: str, now: int) -> bool:
        with self.tx() as c:
            return c.execute("UPDATE devices SET revoked_at = ? WHERE device_id = ? AND revoked_at IS NULL", (now, device_id)).rowcount == 1

    def request_enrolment(self, device_id, public_key, name, app, app_version, now, new_code):
        """A pending request for this key (the same one if it is already pending)."""
        with self.tx() as c:
            if c.execute("SELECT 1 FROM devices WHERE device_id = ?", (device_id,)).fetchone():
                raise Conflict("already_enrolled")
            row = c.execute(
                "SELECT * FROM enrol_requests WHERE device_id = ? AND status = 'pending' AND expires_at > ?", (device_id, now)
            ).fetchone()
            if row:
                return row
            pending = c.execute("SELECT count(*) FROM enrol_requests WHERE status = 'pending' AND expires_at > ?", (now,)).fetchone()[0]
            if pending >= MAX_PENDING_ENROLMENTS:
                raise RateLimited()
            c.execute("DELETE FROM enrol_requests WHERE status = 'pending' AND expires_at <= ?", (now,))
            while True:
                code = new_code()
                if not c.execute("SELECT 1 FROM enrol_requests WHERE code = ?", (code,)).fetchone():
                    break
            request_id = secrets.token_hex(8)
            c.execute(
                "INSERT INTO enrol_requests VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'pending')",
                (request_id, code, device_id, public_key, name, app, app_version, now, now + ENROL_TTL_MS),
            )
            return c.execute("SELECT * FROM enrol_requests WHERE request_id = ?", (request_id,)).fetchone()

    def pending_key(self, device_id: str, now: int):
        """The public key of a pending (unexpired) request from [device_id], if any."""
        with self.lock:
            row = self.conn.execute(
                "SELECT public_key FROM enrol_requests WHERE device_id = ? AND status = 'pending' AND expires_at > ?", (device_id, now)
            ).fetchone()
            return row[0] if row else None

    def enrol_status(self, device_id: str, now: int) -> str:
        with self.lock:
            dev = self.conn.execute("SELECT revoked_at FROM devices WHERE device_id = ?", (device_id,)).fetchone()
            if dev:
                return "revoked" if dev[0] is not None else "approved"
            row = self.conn.execute(
                "SELECT status, expires_at FROM enrol_requests WHERE device_id = ? ORDER BY created_at DESC LIMIT 1", (device_id,)
            ).fetchone()
            if not row:
                return "unknown"
            if row["status"] == "pending" and row["expires_at"] <= now:
                return "expired"
            return row["status"]

    def pending_enrolments(self, now: int):
        with self.lock:
            return self.conn.execute(
                "SELECT * FROM enrol_requests WHERE status = 'pending' AND expires_at > ? ORDER BY created_at", (now,)
            ).fetchall()

    def enrolment_by_code(self, code: str, now: int):
        with self.lock:
            return self.conn.execute(
                "SELECT * FROM enrol_requests WHERE code = ? AND status = 'pending' AND expires_at > ?", (code, now)
            ).fetchone()

    def approve(self, code: str, now: int):
        with self.tx() as c:
            req = c.execute("SELECT * FROM enrol_requests WHERE code = ? AND status = 'pending' AND expires_at > ?", (code, now)).fetchone()
            if not req:
                return None
            c.execute(
                "INSERT INTO devices VALUES (?, ?, ?, ?, ?, ?, NULL)",
                (req["device_id"], req["public_key"], req["name"], req["app"], req["app_version"], now),
            )
            c.execute("UPDATE enrol_requests SET status = 'approved' WHERE request_id = ?", (req["request_id"],))
            return req

    def reject(self, code: str, now: int) -> bool:
        with self.tx() as c:
            return (
                c.execute(
                    "UPDATE enrol_requests SET status = 'rejected' WHERE code = ? AND status = 'pending' AND expires_at > ?", (code, now)
                ).rowcount
                == 1
            )

    def use_nonce(self, device_id: str, nonce: str, now: int, ttl_ms: int) -> bool:
        """Records a nonce; False if this device already used it within the TTL."""
        with self.tx() as c:
            c.execute("DELETE FROM nonces WHERE seen_at < ?", (now - ttl_ms,))
            try:
                c.execute("INSERT INTO nonces VALUES (?, ?, ?)", (device_id, nonce, now))
            except sqlcipher.IntegrityError:
                return False
            return True

    # --- entries ------------------------------------------------------------

    def entry(self, entry_id: str):
        with self.lock:
            return self.conn.execute("SELECT * FROM entries WHERE entry_id = ?", (entry_id,)).fetchone()

    def is_purged(self, entry_id: str) -> bool:
        with self.lock:
            return self.conn.execute("SELECT 1 FROM purged WHERE entry_id = ?", (entry_id,)).fetchone() is not None

    def purged_row(self, entry_id: str):
        with self.lock:
            return self.conn.execute("SELECT * FROM purged WHERE entry_id = ?", (entry_id,)).fetchone()

    def _touch(self, c, entry_id: str, now: int) -> int:
        seq = self._next_seq(c)
        if not c.execute("UPDATE entries SET seq = ?, updated_at = ? WHERE entry_id = ?", (seq, now, entry_id)).rowcount:
            c.execute("INSERT INTO entries (entry_id, seq, updated_at) VALUES (?, ?, ?)", (entry_id, seq, now))
        return seq

    def put_meta(self, entry_id, sha256, rev, size, device_id, meta: dict, now, write_file):
        """Applies the meta rules of protocol §5.2; [write_file]() stores the bytes inside the
        transaction, so the index never points at a file that isn't there. Returns "stored" or
        "unchanged"; raises Conflict(rev_conflict | stale_rev)."""
        with self.tx() as c:
            row = c.execute("SELECT meta_sha256, meta_rev FROM entries WHERE entry_id = ?", (entry_id,)).fetchone()
            if row and row["meta_rev"] is not None:
                if rev < row["meta_rev"]:
                    raise Conflict("stale_rev", stored_rev=row["meta_rev"])
                if rev == row["meta_rev"]:
                    if sha256 == row["meta_sha256"]:
                        return "unchanged"
                    raise Conflict("rev_conflict", stored_rev=row["meta_rev"])
            write_file()
            self._touch(c, entry_id, now)
            c.execute(
                """UPDATE entries SET meta_sha256 = ?, meta_rev = ?, meta_size = ?, meta_device = ?,
                   recorded_at = ?, zone = ?, kind = ?, codec = ?, state = ?, hidden = ?, duration_ms = ?
                   WHERE entry_id = ?""",
                (
                    sha256,
                    rev,
                    size,
                    device_id,
                    _int(meta.get("recordedAt")),
                    _str(meta.get("zone")),
                    _str(meta.get("kind")),
                    _str(meta.get("codec")),
                    _str(meta.get("state")),
                    1 if meta.get("hidden") is True else 0,
                    _int(meta.get("durationMs")),
                    entry_id,
                ),
            )
            return "stored"

    def put_audio(self, entry_id, sha256, size, device_id, now, check_extends, write_file):
        """Protocol §5.3. [check_extends]() is called (inside the transaction) only when a
        different audio is already stored, and decides growth vs not_prefix."""
        with self.tx() as c:
            row = c.execute("SELECT audio_sha256 FROM entries WHERE entry_id = ?", (entry_id,)).fetchone()
            if row and row["audio_sha256"] is not None:
                if row["audio_sha256"] == sha256:
                    return "unchanged"
                if not check_extends():
                    raise Conflict("not_prefix")
            write_file()
            self._touch(c, entry_id, now)
            c.execute(
                "UPDATE entries SET audio_sha256 = ?, audio_size = ?, audio_device = ? WHERE entry_id = ?", (sha256, size, device_id, entry_id)
            )
            return "stored"

    def set_purge_request(self, entry_id: str, requested: bool, now: int) -> bool:
        with self.tx() as c:
            if not c.execute("SELECT 1 FROM entries WHERE entry_id = ?", (entry_id,)).fetchone():
                return False
            c.execute("UPDATE entries SET purge_requested_at = ? WHERE entry_id = ?", (now if requested else None, entry_id))
            self._touch(c, entry_id, now)
            return True

    def purge_requests(self):
        with self.lock:
            return self.conn.execute(
                "SELECT entry_id, purge_requested_at, recorded_at FROM entries WHERE purge_requested_at IS NOT NULL ORDER BY purge_requested_at"
            ).fetchall()

    def purge(self, entry_id: str, now: int, delete_files) -> bool:
        """Drops everything the brain holds about the entry and keeps a tombstone."""
        with self.tx() as c:
            known = c.execute("SELECT 1 FROM entries WHERE entry_id = ?", (entry_id,)).fetchone()
            if not known and c.execute("SELECT 1 FROM purged WHERE entry_id = ?", (entry_id,)).fetchone():
                return False
            for table in (*DERIVED_TABLES, "sentences", "transcripts", "jobs", "entries"):
                c.execute(f"DELETE FROM {table} WHERE entry_id = ?", (entry_id,))
            c.execute("INSERT OR REPLACE INTO purged VALUES (?, ?, ?)", (entry_id, self._next_seq(c), now))
            delete_files()
            return True

    def drop_derived(self, entry_id: str, now: int):
        """Hide: transcripts, what derives from them and pending jobs go (rebuildable); sealed files stay."""
        with self.tx() as c:
            c.execute("DELETE FROM sentences WHERE entry_id = ?", (entry_id,))
            c.execute("DELETE FROM transcripts WHERE entry_id = ?", (entry_id,))
            c.execute("DELETE FROM jobs WHERE entry_id = ? AND state != 'running'", (entry_id,))
            for table in DERIVED_TABLES:
                running = " AND state != 'running'" if table == "derive_jobs" else ""
                c.execute(f"DELETE FROM {table} WHERE entry_id = ?{running}", (entry_id,))
            self._touch(c, entry_id, now)

    def changes(self, since: int, limit: int):
        """(rows, purged rows) with seq > since, merged by seq, at most [limit] in total."""
        with self.lock:
            entries = self.conn.execute("SELECT * FROM entries WHERE seq > ? ORDER BY seq LIMIT ?", (since, limit + 1)).fetchall()
            purged = self.conn.execute("SELECT * FROM purged WHERE seq > ? ORDER BY seq LIMIT ?", (since, limit + 1)).fetchall()
        merged = sorted([("entry", r) for r in entries] + [("purged", r) for r in purged], key=lambda x: x[1]["seq"])
        return merged[:limit], len(merged) > limit

    def entries_for_run(self, from_ms: int | None, to_ms: int | None):
        """Entries a re-run covers: audio present, not hidden, not still recording or paused."""
        q = "SELECT entry_id, audio_sha256 FROM entries WHERE audio_sha256 IS NOT NULL AND hidden = 0 AND (state IS NULL OR state NOT IN ('Recording', 'Paused')) AND meta_sha256 IS NOT NULL"
        args = []
        if from_ms is not None:
            q += " AND recorded_at >= ?"
            args.append(from_ms)
        if to_ms is not None:
            q += " AND recorded_at < ?"
            args.append(to_ms)
        with self.lock:
            return self.conn.execute(q + " ORDER BY recorded_at", args).fetchall()

    # --- runs ---------------------------------------------------------------

    def ensure_run(self, model: str, model_id: str, params: dict, now: int, kind: str = "transcribe") -> str:
        """The [kind] run for this model and parameters (created if new); activated if no run of the kind is active.
        Of several (after `rerun`), derive work goes to the newest; transcription keeps its first."""
        order = "ASC" if kind == "transcribe" else "DESC"
        params_json = json.dumps(params, sort_keys=True)
        with self.tx() as c:
            row = c.execute(
                f"SELECT run_id FROM runs WHERE kind = ? AND model_id = ? AND params = ? ORDER BY rowid {order} LIMIT 1",
                (kind, model_id, params_json),
            ).fetchone()
            run_id = row[0] if row else self._insert_run(c, model, model_id, params_json, "ingest", now, kind)
            if not c.execute("SELECT 1 FROM runs WHERE kind = ? AND active = 1", (kind,)).fetchone():
                c.execute("UPDATE runs SET active = 1 WHERE run_id = ?", (run_id,))
            return run_id

    def create_run(self, model: str, model_id: str, params: dict, note: str | None, now: int, kind: str = "transcribe") -> str:
        with self.tx() as c:
            return self._insert_run(c, model, model_id, json.dumps(params, sort_keys=True), note, now, kind)

    def _insert_run(self, c, model: str, model_id: str, params_json: str, note: str | None, now: int, kind: str) -> str:
        if kind not in KINDS:
            raise ValueError(f"unknown run kind {kind!r}")
        run_id = new_ulid(now)
        c.execute(
            "INSERT INTO runs (run_id, model, model_id, params, created_at, note, active, kind) VALUES (?, ?, ?, ?, ?, ?, 0, ?)",
            (run_id, model, model_id, params_json, now, note, kind),
        )
        return run_id

    def run(self, run_id: str):
        with self.lock:
            return self.conn.execute("SELECT * FROM runs WHERE run_id = ?", (run_id,)).fetchone()

    def runs(self):
        """Every run, with `done` (the results it holds: transcripts, analyses or index entries, by
        its kind) and `pending` (its jobs still to run)."""
        with self.lock:
            # A run has rows in its own kind's tables only, so the sums pick that kind's count.
            return self.conn.execute(
                """SELECT r.*,
                          (SELECT count(*) FROM transcripts t WHERE t.run_id = r.run_id)
                          + (SELECT count(*) FROM analyses a WHERE a.run_id = r.run_id)
                          + (SELECT count(*) FROM index_entries i WHERE i.run_id = r.run_id) AS done,
                          (SELECT count(*) FROM jobs j WHERE j.run_id = r.run_id AND j.state IN ('queued', 'running'))
                          + (SELECT count(*) FROM derive_jobs d WHERE d.run_id = r.run_id AND d.state IN ('queued', 'running')) AS pending
                   FROM runs r ORDER BY created_at"""
            ).fetchall()

    def newest_run(self, kind: str):
        with self.lock:
            row = self.conn.execute("SELECT run_id FROM runs WHERE kind = ? ORDER BY rowid DESC LIMIT 1", (kind,)).fetchone()
            return row[0] if row else None

    def active_run(self, kind: str = "transcribe"):
        with self.lock:
            row = self.conn.execute("SELECT run_id FROM runs WHERE kind = ? AND active = 1", (kind,)).fetchone()
            return row[0] if row else None

    def activate(self, run_id: str, now: int) -> bool:
        """Makes [run_id] the active run of its kind; the other kinds keep theirs."""
        with self.tx() as c:
            row = c.execute("SELECT kind FROM runs WHERE run_id = ?", (run_id,)).fetchone()
            if not row:
                return False
            c.execute("UPDATE runs SET active = (run_id = ?) WHERE kind = ?", (run_id, row[0]))
            # What every entry serves may have changed: put them all back in the feed.
            for (entry_id,) in c.execute("SELECT DISTINCT entry_id FROM transcripts").fetchall():
                self._touch(c, entry_id, now)
            return True

    # --- jobs ---------------------------------------------------------------

    def enqueue(self, entry_id: str, run_id: str, audio_sha256: str, now: int) -> bool:
        """Queues a transcription unless this run already has it (or a job for it). A queued
        job for older audio of the same entry is superseded."""
        with self.tx() as c:
            done = c.execute(
                "SELECT 1 FROM transcripts WHERE entry_id = ? AND run_id = ? AND audio_sha256 = ?", (entry_id, run_id, audio_sha256)
            ).fetchone()
            if done:
                return False
            c.execute(
                "DELETE FROM jobs WHERE entry_id = ? AND run_id = ? AND audio_sha256 != ? AND state IN ('queued', 'failed')",
                (entry_id, run_id, audio_sha256),
            )
            inserted = c.execute(
                "INSERT OR IGNORE INTO jobs (entry_id, run_id, audio_sha256, state, next_at, created_at, updated_at) VALUES (?, ?, ?, 'queued', ?, ?, ?)",
                (entry_id, run_id, audio_sha256, now, now, now),
            ).rowcount
            if inserted:
                self._touch(c, entry_id, now)
            return bool(inserted)

    def claim(self, now: int):
        with self.tx() as c:
            job = c.execute("SELECT * FROM jobs WHERE state = 'queued' AND next_at <= ? ORDER BY next_at, job_id LIMIT 1", (now,)).fetchone()
            if not job:
                return None
            c.execute("UPDATE jobs SET state = 'running', attempts = attempts + 1, updated_at = ? WHERE job_id = ?", (now, job["job_id"]))
            self._touch(c, job["entry_id"], now)
            return c.execute("SELECT * FROM jobs WHERE job_id = ?", (job["job_id"],)).fetchone()

    def next_job_at(self):
        with self.lock:
            row = self.conn.execute("SELECT min(next_at) FROM jobs WHERE state = 'queued'").fetchone()
            return row[0]

    def drop_job(self, job_id: int, now: int):
        with self.tx() as c:
            job = c.execute("SELECT entry_id FROM jobs WHERE job_id = ?", (job_id,)).fetchone()
            c.execute("DELETE FROM jobs WHERE job_id = ?", (job_id,))
            if job and c.execute("SELECT 1 FROM entries WHERE entry_id = ?", (job[0],)).fetchone():
                self._touch(c, job[0], now)

    def fail(self, job_id: int, error: str, now: int):
        with self.tx() as c:
            job = c.execute("SELECT * FROM jobs WHERE job_id = ?", (job_id,)).fetchone()
            if not job:
                return
            if job["attempts"] > len(RETRY_DELAYS_S):
                c.execute("UPDATE jobs SET state = 'failed', error = ?, updated_at = ? WHERE job_id = ?", (error, now, job_id))
            else:
                delay = RETRY_DELAYS_S[job["attempts"] - 1] * 1000
                c.execute(
                    "UPDATE jobs SET state = 'queued', error = ?, next_at = ?, updated_at = ? WHERE job_id = ?", (error, now + delay, now, job_id)
                )
            self._touch(c, job["entry_id"], now)

    def requeue_running(self, now: int) -> int:
        """At start-up: a job (transcription or derive) left `running` by a crash goes back to the queue."""
        with self.tx() as c:
            return sum(
                c.execute(f"UPDATE {table} SET state = 'queued', next_at = ?, updated_at = ? WHERE state = 'running'", (now, now)).rowcount
                for table in ("jobs", "derive_jobs")
            )

    def retry_failed(self, now: int) -> int:
        """Every failed job, transcription or derive, back to the queue with its attempts reset."""
        with self.tx() as c:
            n = c.execute("UPDATE jobs SET state = 'queued', attempts = 0, next_at = ?, updated_at = ? WHERE state = 'failed'", (now, now)).rowcount
            return n + c.execute(
                """UPDATE derive_jobs SET state = 'queued', attempts = 0, deferred_since = NULL, next_at = ?, updated_at = ?
                   WHERE state = 'failed'""",
                (now, now),
            ).rowcount

    def revive_failed_derive(self, run_id: str, now: int) -> int:
        """[run_id]'s failed derive jobs back to the queue, attempts reset (a pending index run
        must not stay incomplete after an outage)."""
        with self.tx() as c:
            return c.execute(
                """UPDATE derive_jobs SET state = 'queued', attempts = 0, deferred_since = NULL, next_at = ?, updated_at = ?
                   WHERE run_id = ? AND state = 'failed'""",
                (now, now, run_id),
            ).rowcount

    def failed_derive_count(self, run_id: str) -> int:
        with self.lock:
            return self.conn.execute("SELECT count(*) FROM derive_jobs WHERE run_id = ? AND state = 'failed'", (run_id,)).fetchone()[0]

    def job_counts(self) -> dict:
        with self.lock:
            return {r[0]: r[1] for r in self.conn.execute("SELECT state, count(*) FROM jobs GROUP BY state").fetchall()}

    def jobs(self, limit: int = 50):
        with self.lock:
            return self.conn.execute(
                "SELECT job_id, run_id, state, attempts, next_at, error, updated_at FROM jobs WHERE state != 'done' ORDER BY job_id LIMIT ?",
                (limit,),
            ).fetchall()

    def job_for(self, entry_id: str, run_id: str, audio_sha256: str):
        with self.lock:
            return self.conn.execute(
                "SELECT * FROM jobs WHERE entry_id = ? AND run_id = ? AND audio_sha256 = ?", (entry_id, run_id, audio_sha256)
            ).fetchone()

    def transcription_busy(self, now: int) -> bool:
        """A transcription job is running, or queued and due. One backing off after a failure
        doesn't count: a failing Whisper must not hold analysis back."""
        with self.lock:
            return (
                self.conn.execute(
                    "SELECT 1 FROM jobs WHERE state = 'running' OR (state = 'queued' AND next_at <= ?) LIMIT 1", (now,)
                ).fetchone()
                is not None
            )

    # --- derive jobs (analysis and index) ----------------------------------------

    def enqueue_derive(self, entry_id: str, run_id: str, kind: str, source_etag: str, now: int, deferred_since: int | None = None) -> bool:
        """Queues [kind] work on the transcript [source_etag] unless [run_id] already holds its
        result (or a job for it). A queued or failed job for an older etag of the entry goes.
        [deferred_since]: the job has already waited its turn since then."""
        table = _RESULT_TABLE[kind]
        with self.tx() as c:
            # Callers read then enqueue: the entry may have been purged (or hidden) meanwhile, and
            # _touch would recreate a purged one.
            if not c.execute("SELECT 1 FROM entries WHERE entry_id = ? AND hidden = 0", (entry_id,)).fetchone():
                return False
            done = c.execute(
                f"SELECT 1 FROM {table} WHERE entry_id = ? AND run_id = ? AND source_etag = ?", (entry_id, run_id, source_etag)
            ).fetchone()
            if done:
                return False
            c.execute(
                "DELETE FROM derive_jobs WHERE entry_id = ? AND run_id = ? AND source_etag != ? AND state IN ('queued', 'failed')",
                (entry_id, run_id, source_etag),
            )
            # A `done` job whose result has gone (checked above: the entry served another
            # transcript meanwhile, e.g. `runs activate` back to an earlier run) is queued again.
            inserted = c.execute(
                """INSERT INTO derive_jobs (entry_id, run_id, kind, source_etag, state, next_at, deferred_since, created_at, updated_at)
                   VALUES (?, ?, ?, ?, 'queued', ?, ?, ?, ?)
                   ON CONFLICT (entry_id, run_id, source_etag) DO UPDATE SET state = 'queued', attempts = 0, error = NULL,
                     next_at = excluded.next_at, deferred_since = excluded.deferred_since, updated_at = excluded.updated_at
                   WHERE state = 'done'""",
                (entry_id, run_id, kind, source_etag, now, deferred_since, now, now),
            ).rowcount
            if inserted and kind == "analyse":  # the analysis status is in the feed; the index is not
                self._touch(c, entry_id, now)
            return bool(inserted)

    def supersede_derive(self, entry_id: str, run_id: str, kind: str):
        """Drops the entry's [kind] jobs not yet running in runs other than [run_id] (a rerun)."""
        with self.tx() as c:
            c.execute(
                "DELETE FROM derive_jobs WHERE entry_id = ? AND kind = ? AND run_id != ? AND state IN ('queued', 'failed')",
                (entry_id, kind, run_id),
            )

    def derive_counts(self) -> dict:
        """{(kind, state): n} of the unfinished derive jobs; `deferred` is a queued job that has been put off."""
        with self.lock:
            rows = self.conn.execute(
                """SELECT kind, CASE WHEN state = 'queued' AND deferred_since IS NOT NULL THEN 'deferred' ELSE state END AS shown, count(*)
                   FROM derive_jobs WHERE state != 'done' GROUP BY kind, shown"""
            ).fetchall()
        return {(r[0], r[1]): r[2] for r in rows}

    def claim_derive(self, now: int, kinds: tuple[str, ...]):
        """The next due derive job of one of [kinds], now `running`. The entry is not touched:
        a job can be claimed and deferred every few minutes, and the feed needn't see that."""
        marks = ", ".join("?" * len(kinds))
        with self.tx() as c:
            job = c.execute(
                f"SELECT * FROM derive_jobs WHERE state = 'queued' AND next_at <= ? AND kind IN ({marks}) ORDER BY next_at, job_id LIMIT 1",
                (now, *kinds),
            ).fetchone()
            if not job:
                return None
            c.execute("UPDATE derive_jobs SET state = 'running', attempts = attempts + 1, updated_at = ? WHERE job_id = ?", (now, job["job_id"]))
            return c.execute("SELECT * FROM derive_jobs WHERE job_id = ?", (job["job_id"],)).fetchone()

    def next_derive_at(self, kinds: tuple[str, ...]):
        marks = ", ".join("?" * len(kinds))
        with self.lock:
            return self.conn.execute(f"SELECT min(next_at) FROM derive_jobs WHERE state = 'queued' AND kind IN ({marks})", kinds).fetchone()[0]

    def defer_derive(self, job_id: int, until_ms: int, now: int):
        """Back to `queued` until [until_ms]; not an attempt. deferred_since keeps the first deferral."""
        with self.tx() as c:
            c.execute(
                """UPDATE derive_jobs SET state = 'queued', attempts = attempts - 1, next_at = ?,
                   deferred_since = coalesce(deferred_since, ?), updated_at = ? WHERE job_id = ?""",
                (until_ms, now, now, job_id),
            )

    def fail_derive(self, job_id: int, error: str, now: int):
        """As `fail`: retried after RETRY_DELAYS_S, `failed` after the last attempt."""
        with self.tx() as c:
            job = c.execute("SELECT * FROM derive_jobs WHERE job_id = ?", (job_id,)).fetchone()
            if not job:
                return
            if job["attempts"] > len(RETRY_DELAYS_S):
                c.execute("UPDATE derive_jobs SET state = 'failed', error = ?, updated_at = ? WHERE job_id = ?", (error, now, job_id))
            else:
                delay = RETRY_DELAYS_S[job["attempts"] - 1] * 1000
                c.execute(
                    "UPDATE derive_jobs SET state = 'queued', error = ?, next_at = ?, updated_at = ? WHERE job_id = ?",
                    (error, now + delay, now, job_id),
                )
            self._touch(c, job["entry_id"], now)

    def drop_derive_job(self, job_id: int, now: int):
        with self.tx() as c:
            job = c.execute("SELECT entry_id FROM derive_jobs WHERE job_id = ?", (job_id,)).fetchone()
            c.execute("DELETE FROM derive_jobs WHERE job_id = ?", (job_id,))
            if job and c.execute("SELECT 1 FROM entries WHERE entry_id = ?", (job[0],)).fetchone():
                self._touch(c, job[0], now)

    def derive_job(self, job_id: int):
        with self.lock:
            return self.conn.execute("SELECT * FROM derive_jobs WHERE job_id = ?", (job_id,)).fetchone()

    def analyse_job(self, entry_id: str, source_etag: str):
        """The newest unfinished analysis job on the transcript [source_etag], in any run."""
        with self.lock:
            return self.conn.execute(
                """SELECT * FROM derive_jobs WHERE entry_id = ? AND source_etag = ? AND kind = 'analyse' AND state != 'done'
                   ORDER BY job_id DESC LIMIT 1""",
                (entry_id, source_etag),
            ).fetchone()

    def derive_backlog(self, kind: str, run_id: str) -> list[tuple[str, str]]:
        """(entry_id, etag) of the transcribed, non-hidden entries whose served transcript has no
        [kind] result: index in [run_id]; analysis in any analyse run (a new analysis model
        re-derives old entries only when the owner asks, design §5.5a)."""
        with self.lock:
            ids = [r[0] for r in self.conn.execute("SELECT DISTINCT entry_id FROM transcripts JOIN entries USING (entry_id) WHERE hidden = 0")]
        out = []
        for entry_id in ids:  # the lock per entry, so uploads and the workers interleave
            with self.lock:
                served = self.served_transcript(entry_id)
                if served is None:  # hidden or purged since
                    continue
                etag = transcript_etag(served)
                if kind == "index":
                    q, args = "SELECT 1 FROM index_entries WHERE entry_id = ? AND source_etag = ? AND run_id = ?", (entry_id, etag, run_id)
                else:
                    q, args = "SELECT 1 FROM analyses WHERE entry_id = ? AND source_etag = ?", (entry_id, etag)
                if not self.conn.execute(q, args).fetchone():
                    out.append((entry_id, etag))
        return out

    def unindexed(self, run_id: str) -> int:
        """Transcribed, non-hidden entries without an index row in [run_id]."""
        with self.lock:
            return self.conn.execute(
                """SELECT count(DISTINCT t.entry_id) FROM transcripts t JOIN entries e USING (entry_id)
                   WHERE e.hidden = 0 AND NOT EXISTS (SELECT 1 FROM index_entries i WHERE i.entry_id = t.entry_id AND i.run_id = ?)""",
                (run_id,),
            ).fetchone()[0]

    # --- transcripts ----------------------------------------------------------

    def save_transcript(self, job, model_id: str, duration_ms: int, language: str | None, sentences: list, now: int) -> bool:
        """Stores a finished job's transcript, replacing the run's older one for the entry.
        False (and nothing stored) if the entry changed under the job: hidden, purged or new audio."""
        with self.tx() as c:
            entry = c.execute("SELECT hidden, audio_sha256 FROM entries WHERE entry_id = ?", (job["entry_id"],)).fetchone()
            current = c.execute("SELECT 1 FROM jobs WHERE job_id = ?", (job["job_id"],)).fetchone()
            if not entry or entry["hidden"] or entry["audio_sha256"] != job["audio_sha256"] or not current:
                c.execute("DELETE FROM jobs WHERE job_id = ?", (job["job_id"],))
                return False
            key = (job["entry_id"], job["run_id"])
            c.execute("DELETE FROM sentences WHERE entry_id = ? AND run_id = ?", key)
            seq = self._touch(c, job["entry_id"], now)
            c.execute(
                "INSERT OR REPLACE INTO transcripts VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                (*key, job["audio_sha256"], model_id, now, duration_ms, language, seq),
            )
            c.executemany(
                "INSERT INTO sentences VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                [
                    (*key, i, s["start_ms"], s["end_ms"], s["text"], s.get("language"), s.get("language_prob"), s.get("confidence"), json.dumps(s.get("words", []), ensure_ascii=False))
                    for i, s in enumerate(sentences)
                ],
            )
            c.execute("UPDATE jobs SET state = 'done', error = NULL, updated_at = ? WHERE job_id = ?", (now, job["job_id"]))
            return True

    def served_transcript(self, entry_id: str, run_id: str | None = None):
        """The transcript row protocol §6.2 serves: [run_id]'s, else the active run's, else the newest."""
        with self.lock:
            if run_id:
                return self.conn.execute("SELECT * FROM transcripts WHERE entry_id = ? AND run_id = ?", (entry_id, run_id)).fetchone()
            row = self.conn.execute(
                "SELECT t.* FROM transcripts t JOIN runs r USING (run_id) WHERE t.entry_id = ? AND r.kind = 'transcribe' AND r.active = 1",
                (entry_id,),
            ).fetchone()
            if row:
                return row
            return self.conn.execute("SELECT * FROM transcripts WHERE entry_id = ? ORDER BY created_at DESC LIMIT 1", (entry_id,)).fetchone()

    def sentences(self, entry_id: str, run_id: str):
        with self.lock:
            return self.conn.execute("SELECT * FROM sentences WHERE entry_id = ? AND run_id = ? ORDER BY idx", (entry_id, run_id)).fetchall()

    # --- search index ---------------------------------------------------------

    def save_index(self, job, model_id: str, sentences: list[tuple[int, str]], chunks: list[tuple[int, int, bytes]], now: int) -> bool:
        """Replaces the entry's full-text rows and the run's vectors of it: [sentences] as (idx, text), [chunks] as
        (first_idx, last_idx, vector), and marks the job done. False (and nothing stored, the
        job dropped) if the entry changed under the job: hidden, purged or another served transcript."""
        with self.tx() as c:
            if not self._source_current(c, job):
                return False
            key = (job["entry_id"], job["run_id"])
            # Full-text rows are per entry, whichever index run writes them (ruling R12): an
            # embedder change leaves full-text search alone.
            c.execute("DELETE FROM sentences_fts WHERE entry_id = ?", (job["entry_id"],))
            for table in ("embeddings", "index_entries"):
                c.execute(f"DELETE FROM {table} WHERE entry_id = ? AND run_id = ?", key)
            c.executemany(
                "INSERT INTO sentences_fts (text, entry_id, run_id, idx) VALUES (?, ?, ?, ?)", [(fold(text), *key, idx) for idx, text in sentences]
            )
            c.executemany("INSERT INTO embeddings VALUES (?, ?, ?, ?, ?)", [(*key, *chunk) for chunk in chunks])
            c.execute("INSERT INTO index_entries VALUES (?, ?, ?, ?, ?)", (*key, job["source_etag"], model_id, now))
            c.execute("UPDATE derive_jobs SET state = 'done', error = NULL, updated_at = ? WHERE job_id = ?", (now, job["job_id"]))
            return True

    def _source_current(self, c, job) -> bool:
        """Inside a save's transaction: the entry is there, not hidden, and still serves the
        transcript the job read. If not, the job goes and nothing may be stored."""
        entry = c.execute("SELECT hidden FROM entries WHERE entry_id = ?", (job["entry_id"],)).fetchone()
        served = self.served_transcript(job["entry_id"])
        if not entry or entry["hidden"] or not served or transcript_etag(served) != job["source_etag"]:
            c.execute("DELETE FROM derive_jobs WHERE job_id = ?", (job["job_id"],))
            return False
        return True

    # --- analysis ---------------------------------------------------------------

    def save_analysis(self, job, model_id: str, analysis, now: int) -> bool:
        """Replaces the run's mood guess and mentions of one entry (an analyse.Analysis).
        False (and nothing stored) if the entry changed under the job, as for save_index."""
        with self.tx() as c:
            if not self._source_current(c, job):
                return False
            key = (job["entry_id"], job["run_id"])
            for table in ("analyses", "mood_guesses", "mentions"):
                c.execute(f"DELETE FROM {table} WHERE entry_id = ? AND run_id = ?", key)
            seq = self._touch(c, job["entry_id"], now)
            c.execute("INSERT INTO analyses VALUES (?, ?, ?, ?, ?, ?)", (*key, job["source_etag"], model_id, now, seq))
            c.execute(
                "INSERT INTO mood_guesses VALUES (?, ?, ?, ?, ?, ?, ?)",
                (*key, job["source_etag"], analysis.scale, json.dumps(analysis.words), now, seq),
            )
            c.executemany(
                "INSERT INTO mentions VALUES (?, ?, ?, ?, ?, ?, NULL)",
                [(*key, i, m.kind, m.name, m.sentence_idx) for i, m in enumerate(analysis.mentions)],
            )
            c.execute("UPDATE derive_jobs SET state = 'done', error = NULL, updated_at = ? WHERE job_id = ?", (now, job["job_id"]))
            return True

    def served_analysis(self, entry_id: str, run_id: str | None = None):
        """(analyses row, mood guess, mentions) of [run_id]; else of the served transcript (the
        active analyse run's row first, then the newest); else, while none matches it, the
        active run's, else the newest. (None, None, []) if there is none."""
        with self.lock:
            if run_id:
                row = self.conn.execute("SELECT * FROM analyses WHERE entry_id = ? AND run_id = ?", (entry_id, run_id)).fetchone()
            else:
                row = None
                served = self.served_transcript(entry_id)
                if served is not None:
                    row = self.conn.execute(
                        """SELECT a.* FROM analyses a JOIN runs r USING (run_id) WHERE a.entry_id = ? AND a.source_etag = ?
                           ORDER BY r.active DESC, a.created_at DESC, a.run_id DESC LIMIT 1""",
                        (entry_id, transcript_etag(served)),
                    ).fetchone()
                row = row or self.conn.execute(
                    "SELECT a.* FROM analyses a JOIN runs r USING (run_id) WHERE a.entry_id = ? AND r.active = 1", (entry_id,)
                ).fetchone() or self.conn.execute(
                    "SELECT * FROM analyses WHERE entry_id = ? ORDER BY created_at DESC, run_id DESC LIMIT 1", (entry_id,)
                ).fetchone()
            if row is None:
                return None, None, []
            key = (entry_id, row["run_id"])
            mood = self.conn.execute("SELECT * FROM mood_guesses WHERE entry_id = ? AND run_id = ?", key).fetchone()
            mentions = self.conn.execute("SELECT * FROM mentions WHERE entry_id = ? AND run_id = ? ORDER BY idx", key).fetchall()
            return row, mood, mentions

    def matching_entries(self, from_ms: int | None, to_ms: int | None, kind: str | None, mentions: list[tuple[str, str]]) -> list[str]:
        """The ids of the entries a search may answer from: recorded in [from_ms, to_ms), of
        [kind], and whose served analysis has every (mention kind, folded name) of [mentions]."""
        with self.lock:
            rows = self.conn.execute(
                """SELECT entry_id FROM entries WHERE (?1 IS NULL OR recorded_at >= ?1)
                   AND (?2 IS NULL OR recorded_at < ?2) AND (?3 IS NULL OR kind = ?3)""",
                (from_ms, to_ms, kind),
            ).fetchall()
            ids = [r["entry_id"] for r in rows]
            for mention_kind, name in mentions:  # names are folded in Python, not in SQL
                def named(m):
                    return m["kind"] == mention_kind and fold(m["name"]) == name

                rows = self.conn.execute("SELECT entry_id, kind, name FROM mentions WHERE kind = ?", (mention_kind,))
                candidates = {r["entry_id"] for r in rows if named(r)}  # in any run; the served one decides
                ids = [i for i in ids if i in candidates and any(map(named, self.served_analysis(i)[2]))]
            return ids

    def search_fts(self, query: str, limit: int, entry_ids: list[str] | None = None):
        """(entry_id, idx, rank, source_etag) of the sentences holding every word of [query], best
        first, of [entry_ids] only if given. One set of rows per entry (its latest indexed transcript), whatever the index run;
        source_etag is the transcript they were taken from."""
        match = fts_query(query)
        if match is None:
            return []
        only = None if entry_ids is None else json.dumps(entry_ids)
        with self.lock:
            return self.conn.execute(
                """SELECT sentences_fts.entry_id, sentences_fts.idx, sentences_fts.rank, index_entries.source_etag FROM sentences_fts
                   JOIN entries ON entries.entry_id = sentences_fts.entry_id
                   JOIN index_entries ON index_entries.entry_id = sentences_fts.entry_id AND index_entries.run_id = sentences_fts.run_id
                   WHERE sentences_fts MATCH ?1 AND entries.hidden = 0
                   AND (?2 IS NULL OR sentences_fts.entry_id IN (SELECT value FROM json_each(?2)))
                   ORDER BY sentences_fts.rank LIMIT ?3""",
                (match, only, limit),
            ).fetchall()

    def index_source(self, entry_id: str, run_id: str) -> str | None:
        """The etag of the transcript [run_id] indexed the entry from, None if it hasn't."""
        with self.lock:
            row = self.conn.execute("SELECT source_etag FROM index_entries WHERE entry_id = ? AND run_id = ?", (entry_id, run_id)).fetchone()
            return row[0] if row else None

    def embedding_rows(self, run_id: str, entry_ids: list[str] | None = None):
        """(entry_id, first_idx, vector) of the run's chunks, hidden entries left out, of
        [entry_ids] only if given."""
        only = None if entry_ids is None else json.dumps(entry_ids)
        with self.lock:
            return self.conn.execute(
                """SELECT embeddings.entry_id, embeddings.first_idx, embeddings.vector FROM embeddings
                   JOIN entries ON entries.entry_id = embeddings.entry_id
                   WHERE embeddings.run_id = ?1 AND entries.hidden = 0
                   AND (?2 IS NULL OR embeddings.entry_id IN (SELECT value FROM json_each(?2)))
                   ORDER BY embeddings.entry_id, embeddings.first_idx""",
                (run_id, only),
            ).fetchall()

    def counts(self) -> dict:
        with self.lock:
            one = lambda q: self.conn.execute(q).fetchone()[0]  # noqa: E731
            return {
                "entries": one("SELECT count(*) FROM entries"),
                "hidden": one("SELECT count(*) FROM entries WHERE hidden = 1"),
                "purged": one("SELECT count(*) FROM purged"),
                "transcripts": one("SELECT count(*) FROM transcripts"),
                "devices": one("SELECT count(*) FROM devices WHERE revoked_at IS NULL"),
                "purge_requests": one("SELECT count(*) FROM entries WHERE purge_requested_at IS NOT NULL"),
            }


def _int(v):
    return v if isinstance(v, int) and not isinstance(v, bool) else None


def _str(v):
    return v if isinstance(v, str) else None

