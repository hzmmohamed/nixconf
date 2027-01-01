# Diary analysis Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** After each transcript, diary-brain derives a mood guess, mentions
and a search index with the local models, stores them per run in
`brain.db`, and serves them to Grove through the feed, `/analysis` and
`/search`.

**Architecture:**
- A second queue, `derive_jobs`, holds work keyed by the active transcript's
  etag. A second worker thread runs it, so transcription never waits.
- The worker calls llama-swap on loopback: JSON-schema chat for the
  mood and mentions, `/v1/embeddings` for the search vectors.
- Runs gain a `kind` (`transcribe` | `analyse` | `index`), with one
  active run per kind. Results live in new SQLCipher tables (schema v2).
  Search is FTS5 plus brute-force cosine, fused by rank.

**Tech Stack:** Python 3 stdlib (`urllib`, `json`, `threading`), `sqlcipher3`
(FTS5 is compiled in: checked 2027-01-01), `numpy`, `unittest`; NixOS module
options; llama-swap 268 / llama.cpp 1.2.0.

**Spec:** `docs/plans/2027-01-01-diary-analysis-design.md` (approved
2027-01-01). Read it first; section numbers below (§) refer to it.

Package root: `modules/packages/diary-brain/` (paths below are relative to
it unless they start with `modules/` or `docs/`).

**Running tests:**
- While iterating, run one module:
  ```bash
  cd modules/packages/diary-brain
  nix shell --inputs-from ../../.. --impure --expr 'let p = import (builtins.getFlake (toString ../../..)).inputs.nixpkgs {system="x86_64-linux";}; in p.python3.withPackages (ps: with ps; [cryptography sqlcipher3 numpy av])' -c python3 -m unittest tests.test_NAME -v
  ```
- Whole package, once per task at the end: `heavy nix build -L .#checks.x86_64-linux.diary-brain` from the repo root.

## Global Constraints

- **No network beyond loopback.** The LLM base URL defaults to
  `http://127.0.0.1:9292`. Tests never open a socket to it: they use fakes.
- **Logs and metrics** carry job ids, run ids, counts and timings only.
  Never an entry id, a sentence, a name or a model answer.
- **Plaintext** lives only in `brain.db` and in memory. No temp files, and
  no Qdrant.
- **The v1 → v2 migration** runs in one transaction and must open the live
  v1 database unchanged.
- **Every new derived table** is covered by `purge()` and `drop_derived()`.
- **A mood guess never overwrites a user value.** Guesses live only in
  `mood_guesses`.
- **Synthetic test data only.** Made-up Arabic, English and mixed
  sentences. No real diary text in the repo.
- **Fixed values:**
  - embedder `qwen3-embedding:0.6b`, 1024 dims;
  - analysis alias `diary:9b`;
  - `maxDeferHours` default 24;
  - mentions kinds `person|place|event|theme`;
  - mood scale 1–5 or null, at most 3 words;
  - chat temperature 0;
  - windows of about 6000 tokens, estimated as `len(text) // 3`.

## Review Focus

1. **The live v1 database**, with transcripts, several runs and an active
   one, must migrate and keep every transcript served exactly as before,
   with the same etags. Test in Task 1.
2. **An entry hidden or re-recorded while its derive job runs** must store
   nothing, and the stale rows must go. Test in Task 6.
3. **An empty transcript** (zero sentences) or one sentence of a single
   character: analysis stores a null mood and no mentions, and never
   crashes the worker. Test in Task 5.
4. **A search query** that is empty, only punctuation, or contains FTS5
   syntax (`"`, `*`, `NEAR`, `-`) returns `[]` or matches literally, never a
   500. Test in Task 2.
5. **llama-swap unreachable or answering non-JSON** for hours: jobs retry
   with the existing backoff, transcription carries on, and
   `/v1/entries/{id}/analysis` reports `failed`. Test in Task 6.

---

### Task 1: Schema v2: runs by kind, derived tables, the first migration

**Files:**
- Modify: `diary_brain/db.py` (SCHEMA, `_migrate`, `ensure_run`,
  `create_run`, `runs`, `active_run`, `activate`, `served_transcript`,
  `purge`, `drop_derived`)
- Test: `tests/test_db.py`

**Interfaces:**
- Produces:
  - `SCHEMA_VERSION = 2`.
  - `V1_SCHEMA` (today's `SCHEMA` text, kept for the migration test) and
    `V2_SCHEMA` (the statements added on top).
  - `KINDS = ("transcribe", "analyse", "index")`.
  - `ensure_run(model, model_id, params, now, kind="transcribe") -> str`.
  - `create_run(model, model_id, params, note, now, kind="transcribe") -> str`.
  - `active_run(kind="transcribe") -> str | None`.
  - `activate(run_id, now) -> bool` activates within the run's own kind
    only.
  - `runs()` rows gain `kind`.
  - `DERIVED_TABLES`, a tuple of the new table names, which `purge` and
    `drop_derived` iterate.
- New tables (builder picks the types and indexes):
  - `derive_jobs(job_id PK, entry_id, run_id, kind, source_etag, state, attempts, next_at, deferred_since, error, created_at, updated_at, UNIQUE(entry_id, run_id, source_etag))`.
  - `mood_guesses(entry_id, run_id, source_etag, scale, words, created_at, rev, PK(entry_id, run_id))`.
  - `mentions(entry_id, run_id, idx, kind, name, sentence_idx, want_to_return, PK(entry_id, run_id, idx))`.
  - `analyses(entry_id, run_id, source_etag, model_id, created_at, rev, PK(entry_id, run_id))`: the served record and its etag.
  - `index_entries(entry_id, run_id, source_etag, model_id, created_at, PK(entry_id, run_id))`.
  - `embeddings(entry_id, run_id, first_idx, last_idx, vector BLOB, PK(entry_id, run_id, first_idx))`.
  - `sentences_fts`: an FTS5 virtual table with columns
    `(text, entry_id UNINDEXED, run_id UNINDEXED, idx UNINDEXED)` and
    `tokenize='unicode61 remove_diacritics 2'`.
- `runs` gains `kind TEXT NOT NULL DEFAULT 'transcribe'`. Every
  `INSERT INTO runs` names its columns.

- [ ] **Step 1: Write the failing tests** in `tests/test_db.py`:
  - `test_migrates_v1_database` builds a DB with `V1_SCHEMA` and
    `schema_version=1`. It holds 2 runs (one active), a transcript with 2
    sentences, and a queued job. It then opens it with `Database(...)` and
    asserts:
    - `schema_version == "2"`;
    - `served_transcript(e)["run_id"]` is unchanged, and so is its `rev`;
    - every old run has `kind == "transcribe"`;
    - `active_run("transcribe")` is the old active run;
    - the new tables exist and are empty.
  - `test_active_run_is_per_kind`: an `ensure_run(..., kind="analyse")`
    while a transcribe run is active. Both kinds then have an active run;
    activating another analyse run leaves the transcribe run active.
  - `test_unknown_version_still_refuses`: `schema_version=3` raises
    `RuntimeError`.
- [ ] **Step 2: Run** `python3 -m unittest tests.test_db -v`. Expected:
  the new tests FAIL (no `V1_SCHEMA`; `ensure_run` has no `kind`).
- [ ] **Step 3: Implement.**
  - `_migrate` creates v2 directly on a fresh DB.
  - On version 1, within one `tx()`, it runs
    `ALTER TABLE runs ADD COLUMN kind ...` and the `V2_SCHEMA` statements,
    then sets `schema_version=2`.
  - On any other version it raises as today.
  - `served_transcript` joins only runs of kind `transcribe`.
- [ ] **Step 4: Run** the `test_db` and `test_http` modules. Expected:
  PASS; the existing tests are unchanged.
- [ ] **Step 5: Commit** with the message
  `diary-brain: schema v2 (runs by kind, derived tables, first migration)`.

### Task 2: Arabic folding and full-text search

**Files:**
- Create: `diary_brain/textfold.py`
- Modify: `diary_brain/db.py` (index writes, FTS query)
- Test: `tests/test_search.py` (new)

**Interfaces:**
- Produces:
  - `textfold.fold(text: str) -> str`. It removes tashkeel
    (U+064B–U+0652, U+0670) and tatweel (U+0640), maps أ إ آ ٱ → ا,
    ى → ي and ة → ه, and casefolds Latin text.
  - `textfold.fts_query(text: str) -> str | None` builds a safe FTS5
    MATCH string. Each folded token with a letter or digit becomes a
    quoted phrase (`"tok"`, with `"` doubled), AND-joined. It returns
    `None` when no token is left.
  - `Database.save_index(job, model_id, sentences: list[tuple[int, str]], chunks: list[tuple[int, int, bytes]], now) -> bool`.
    It replaces that run's `sentences_fts`, `embeddings` and
    `index_entries` rows for the entry, in one transaction. It stores
    nothing (returns False) if the entry is hidden or purged, or the
    active transcript's etag is no longer `job["source_etag"]`.
  - `Database.search_fts(query: str, run_id: str, limit: int) -> list[Row]`
    returns `(entry_id, idx, rank)` and excludes hidden entries.

- [ ] **Step 1: Write the failing tests:**
  - `test_fold_arabic`: `fold("أَحْمَد") == "احمد"`, `fold("مدرسة") == "مدرسه"`,
    `fold("مستشفى") == "مستشفي"`, `fold("يـــوم") == "يوم"`, and
    `fold("Cairo") == "cairo"`.
  - `test_fts_query_is_literal`: `fts_query('a" OR *') == '"a"'`,
    `fts_query("NEAR -x") == '"near" AND "x"'`, and
    `fts_query("  ?! ") is None`.
  - `test_fts_finds_folded_arabic`: with synthetic sentences
    `["رحت المدرسة الصبح", "went to the Market"]` saved via `save_index`,
    `search_fts(fold("مدرسه"))` returns idx 0 and `"market"` returns idx 1.
  - `test_fts_skips_hidden`: hiding the entry (`drop_derived`) returns [].
- [ ] **Step 2: Run** `tests.test_search`. Expected: FAIL (no module).
- [ ] **Step 3: Implement** `textfold.py` and the two DB methods. Stored
  text is `fold(sentence)`. Callers pass `fts_query(q)` to MATCH, and when
  it returns None, `search_fts` returns [].
- [ ] **Step 4: Run** `tests.test_search`. Expected: PASS.
- [ ] **Step 5: Commit** with the message
  `diary-brain: Arabic folding and full-text index`.

### Task 3: The llama-swap client and its fake

**Files:**
- Create: `diary_brain/llm.py`
- Modify: `tests/helpers.py` (add `FakeLlm`)
- Test: `tests/test_llm.py` (new)

**Interfaces:**
- Produces:
  - `class LlmError(Exception)`, raised for transport errors, non-2xx,
    non-JSON, or a wrong shape. Its message is the error class only.
  - `class LlamaSwap(base_url: str, timeout_s: float = 900)`, with:
    - `chat_json(model: str, messages: list[dict], schema: dict) -> dict`:
      POST `/v1/chat/completions` with `temperature: 0`,
      `response_format: {"type": "json_schema", "json_schema": {"name": "analysis", "schema": schema, "strict": true}}`,
      returning the parsed JSON of `choices[0].message.content`;
    - `embed(model: str, texts: list[str]) -> list[list[float]]`: POST
      `/v1/embeddings`;
    - `running() -> list[str]`: GET `/running`, giving the model names whose
      state is not `stopped`;
    - `identity(model: str) -> str`: GET `/upstream/{model}/v1/models`,
      returning `f"{model}@{basename(data[0].id or meta path)}:{meta.size}"`.
      The builder confirms the field names against llama-server 1.2.0's
      `/v1/models` answer and documents them in a comment.
  - `helpers.FakeLlm` has the same four methods. Its constructor takes
    `answers` (a list of dict or Exception, popped per `chat_json`),
    `running_models` (a list), `identities` (a dict), and `dim=1024`.
    `embed` is deterministic: a hash of the text seeds the vector, then
    it is normalised.
- [ ] **Step 1: Write the failing tests.** Start a stdlib `http.server` on
  127.0.0.1:0 in the test, serving canned llama-swap answers:
  - `test_chat_json_sends_schema_and_temperature_zero` asserts on the
    recorded request body.
  - `test_chat_json_non_json_content_raises`.
  - `test_http_500_raises_llm_error`.
  - `test_running_filters_stopped`.
  - `test_identity_changes_with_file`.
- [ ] **Step 2: Run** `tests.test_llm`. Expected: FAIL.
- [ ] **Step 3: Implement** with `urllib.request` only.
- [ ] **Step 4: Run** `tests.test_llm`. Expected: PASS.
- [ ] **Step 5: Commit** with the message
  `diary-brain: llama-swap client (chat JSON, embeddings, running, identity)`.

### Task 4: Embedding chunks and semantic search with rank fusion

**Files:**
- Create: `diary_brain/search.py`
- Test: `tests/test_search.py` (extend)

**Interfaces:**
- Consumes: `Database.save_index` and `search_fts` (Task 2);
  `LlamaSwap.embed` and `FakeLlm.embed` (Task 3).
- Produces:
  - `search.chunks(sentences: list[tuple[int, str]], min_chars: int = 40, max_chars: int = 1500) -> list[tuple[int, int, str]]`.
    It joins consecutive short sentences into `(first_idx, last_idx, text)`
    and never splits one.
  - `search.to_blob(vec) -> bytes` and `from_blobs(blobs) -> np.ndarray`
    (float32, rows normalised).
  - `search.semantic(db, llm, model, run_id, query, limit) -> list[tuple[entry_id, first_idx, score]]`.
  - `search.rrf(lists: list[list[key]], k: int = 60) -> list[key]`.
  - `Database.embedding_rows(run_id) -> list[Row]` excludes hidden entries.
- [ ] **Step 1: Write the failing tests:**
  - `test_chunks_join_short`:
    `chunks([(0,"hi"),(1,"ok"),(2,"x"*50)])` gives
    `[(0,1,"hi ok"),(2,2,"x"*50)]`.
  - `test_semantic_ranks_exact_text_first`: with `FakeLlm`, querying a
    stored chunk's exact text ranks it first.
  - `test_rrf_merges`: `rrf([["a","b"],["b","c"]])[0] == "b"`.
- [ ] **Step 2: Run.** Expected: FAIL.
- [ ] **Step 3: Implement.** Cosine is `matrix @ q`; with no rows,
  return [].
- [ ] **Step 4: Run.** Expected: PASS.
- [ ] **Step 5: Commit** with the message
  `diary-brain: semantic search and rank fusion`.

### Task 5: The analysis prompt, schema and validation

**Files:**
- Create: `diary_brain/analyse.py`
- Test: `tests/test_analyse.py` (new)

**Interfaces:**
- Consumes: `FakeLlm.chat_json` (Task 3).
- Produces:
  - `PROMPT_VERSION = 1`.
  - `MOOD_WORDS = ("calm", "heavy", "restless", "light", "tired", "grateful")`:
    Grove's `DEFAULT_MOOD_WORDS`
    (`apps/phone/grove/src/main/java/nixconf/grove/MoodWords.kt:16`). Add a
    comment pointing there, and a test that reads that Kotlin line and
    asserts the two lists match, so they can't drift apart. The build sees
    only the package tree, so symlink `tests/MoodWords.kt` to the Kotlin
    file. `modules/packages/diary-brain.nix` `source` then replaces the
    symlink with a copy, as it does for the golden fixtures.
  - `SCHEMA`, a JSON schema:
    `{mood: {scale: 1..5|null, words: [enum MOOD_WORDS] maxItems 3}, mentions: [{kind: enum, name: string maxLength 80, sentence: int >= 0}] maxItems 40}`.
  - `params() -> dict`: `{"prompt_version": PROMPT_VERSION, "schema_sha256": ..., "window_tokens": 6000}`.
    It goes into the run's params, so a prompt change means a new run.
  - `@dataclass Analysis(scale: int | None, words: list[str], mentions: list[Mention])`
    and `@dataclass Mention(kind: str, name: str, sentence_idx: int)`.
  - `windows(sentences: list[tuple[int, str]], budget_tokens: int = 6000) -> list[list[tuple[int, str]]]`.
  - `analyse(llm, model: str, sentences: list[tuple[int, str]]) -> Analysis`:
    - one `chat_json` per window;
    - the mood comes from the last window, which is also sent the earlier
      windows' mood answers as a line of context;
    - mentions are de-duplicated on `(kind, fold(name))`, keeping the first
      sentence;
    - a `sentence` number outside the window raises `LlmError`;
    - no sentences means no call and `Analysis(None, [], [])`.
  - The system prompt is in code. It says, in English: leave the mood null
    when unsure, use only words from the list, copy names as spoken (do not
    translate), never invent a mention, and answer in JSON only.
- [ ] **Step 1: Write the failing tests:**
  - `test_empty_transcript_makes_no_call` (Review Focus 3).
  - `test_single_window_parses`: a scripted answer with scale 4, words
    `["calm"]` (an item of MOOD_WORDS), and a person "Mona" at sentence 1.
  - `test_out_of_range_sentence_raises`.
  - `test_long_entry_splits_and_merges`: 3 windows; the same mention in
    two windows is kept once; the mood comes from the last call.
  - `test_params_change_with_prompt_version`.
- [ ] **Step 2: Run.** Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run.** Expected: PASS.
- [ ] **Step 5: Commit** with the message
  `diary-brain: analysis prompt, schema and validation`.

### Task 6: Derive queue, worker, turn-taking and model identity

**Files:**
- Create: `diary_brain/derive.py` (the `DeriveWorker` thread)
- Modify: `diary_brain/db.py` (derive-job methods, `save_analysis`,
  `served_analysis`), `diary_brain/service.py` (runs, enqueue hooks,
  backlog), `diary_brain/config.py`
- Test: `tests/test_derive.py` (new)

**Interfaces:**
- Consumes: Tasks 1–5.
- Produces:
  - `Config` gains these fields:
    - `analysis_enabled: bool = False`;
    - `llm_url: str = "http://127.0.0.1:9292"`;
    - `analysis_model: str = "diary:9b"`;
    - `embed_model: str = "qwen3-embedding:0.6b"`;
    - `max_defer_hours: int = 24`;
    - `defer_recheck_s: int = 300`.
  - `Brain(config, transcriber=None, clock=now_ms, llm=None)`. It builds a
    `LlamaSwap(config.llm_url)` unless `llm` is given.
  - `Database.enqueue_derive(entry_id, run_id, kind, source_etag, now) -> bool`:
    - a no-op if that run already holds a result for this etag;
    - a queued or failed job for an older etag is replaced;
    - its `_touch` puts the entry in the feed.
  - `Database.claim_derive(now, kinds: tuple[str, ...]) -> Row | None`.
  - `Database.defer_derive(job_id, until_ms, now)` puts the job back to
    `queued` and keeps `deferred_since`.
  - `Database.fail_derive(job_id, error, now)`: the same retry rules as
    `fail`.
  - `Database.save_analysis(job, model_id, analysis: Analysis, now) -> bool`:
    the same staleness guard as `save_index`.
  - `Database.served_analysis(entry_id, run_id=None) -> (Row | None, mood Row | None, mentions list)`.
  - `Brain.on_transcript_saved(entry_id)` is called right after a stored
    `save_transcript`, in `worker.py`, and only if the saved run is the
    active transcribe run. It enqueues the index and analyse work for the
    served transcript's etag and wakes the derive worker.
  - `Brain.derive_run(kind) -> str` gets the current run for `kind` through
    `ensure_run(model, identity, params, now, kind)`:
    - the identity comes from `llm.identity(model)`;
    - params are `analyse.params()` or `{"chunking": 1}`;
    - it is cached for the job and re-read at each job.
  - `DeriveWorker(brain)` has `start()`, `stop()` and `run_once() -> bool`.
- Turn-taking (§5.2), checked in `run_once` before an analyse job:
  - If any transcription job is queued or running, defer by
    `defer_recheck_s`.
  - Otherwise, if `llm.running()` holds an on-demand model other than
    `analysis_model`, defer by `defer_recheck_s`. "On-demand" means not in
    llama-swap's resident list; the builder reads that list from a new
    `Config.resident_models: list = []`, which the module fills with
    ai-server's resident group.
  - A job whose `deferred_since` is more than `max_defer_hours` old runs
    anyway.
  - Index jobs never defer.
- Identity changes (§5.5a):
  - If `derive_run("index")` returns a new run id (a new embedder file),
    the brain activates it only once every transcribed, non-hidden entry
    has an `index_entries` row in it. It queues the whole backlog for it.
  - An analyse identity change makes a new run for new transcripts. It is
    not activated for old entries until `admin_rerun(kind="analyse")`.
    The builder makes the new run active for entries that have no row in
    any analyse run. The simplest rule: `served_analysis` falls back to the
    newest row when the active run has none, as `served_transcript` does.
- Backlog (§5.5a): at `Brain.__init__`, when `analysis_enabled` is on, the
  brain enqueues index and analyse jobs for every entry whose served
  transcript has no result in the current runs. This is idempotent because
  `enqueue_derive` is.
- Hide and purge: `drop_derived` and `purge` already iterate
  `DERIVED_TABLES` (Task 1). `derive.run_once` re-checks hidden status and
  the etag before calling the model, and calls `drop_derive_job` when stale.

- [ ] **Step 1: Write the failing tests.** Each uses `helpers.make_env`,
  `FakeModel` and `FakeLlm`, stepping both workers by hand:
  - `test_transcript_then_analysis_and_index`: upload, transcribe, then
    `DeriveWorker.run_once()` twice. This leaves one `analyses` row, the
    mentions, `index_entries`, and the FTS rows.
  - `test_analysis_waits_for_transcription`: with a transcription job
    queued, an analyse job is deferred and `FakeLlm.chat_json` is never
    called.
  - `test_defers_while_other_model_loaded`: with
    `running_models=["qwen3.6:35b-a3b"]` the job is deferred; with
    `["diary:9b"]` it runs.
  - `test_runs_after_max_defer`: with the clock moved past 24 h, the job
    runs despite `running_models=["qwen3.6:35b-a3b"]`.
  - `test_hidden_during_job_stores_nothing` (Review Focus 2).
  - `test_llm_down_retries_and_transcription_continues` (Review Focus 5):
    `FakeLlm(answers=[LlmError()]*6)`. It reaches `failed` after 5
    attempts, with the clock advanced by `RETRY_DELAYS_S`, while a second
    entry still gets transcribed.
  - `test_embedder_change_reindexes_before_switching`: change
    `FakeLlm.identities`, and the old index run stays active until all
    entries are re-embedded.
  - `test_backlog_on_first_start`: a brain opened on a DB with 2
    transcribed entries and `analysis_enabled=True` queues 4 derive jobs.
- [ ] **Step 2: Run** `tests.test_derive`. Expected: FAIL.
- [ ] **Step 3: Implement** in `db.py`, `derive.py`, `service.py`,
  `worker.py` and `config.py` as in the Interfaces above. In `run_once`,
  read the served transcript's sentences as `(idx, text)`, then:
  - index: `chunks` → `llm.embed` → `save_index`;
  - analyse: `analyse.analyse` → `save_analysis`;
  - log `job %d run %s kind %s done in %.1f s`.
  Serve starts `DeriveWorker` next to `Worker`, but only when
  `analysis_enabled`.
- [ ] **Step 4: Run** `tests.test_derive`, `tests.test_db` and
  `tests.test_http`. Expected: PASS.
- [ ] **Step 5: Commit** with the message
  `diary-brain: derive queue and worker (analysis, index, turn-taking)`.

### Task 7: API: feed field, `/analysis`, `/search`; protocol doc

**Files:**
- Modify: `diary_brain/service.py` (`_entry_json`, `_purged_json`,
  `analysis()`, `search()`), `diary_brain/api.py` (routes)
- Modify: `docs/plans/2026-11-29-diary-brain-protocol.md` (new sections;
  reserve sealed role 5 for Grove's analysis cache)
- Test: `tests/test_http.py` (extend)

**Interfaces:**
- Consumes: Task 6's `served_analysis` and derive job states, and Task 4's
  `search`.
- Produces:
  - Each feed item gains an `analysis` object:
    `{status, run_id, model_id, etag, updated_at}`.
    - The status is one of `hidden|none|waiting|queued|deferred|running|failed|done`.
    - `deferred` means queued with `deferred_since` set.
    - The etag is `"<run_id>.<rev>"`.
    - Purged items carry `analysis: null`.
  - `Brain.analysis(entry_id, run_id=None) -> (dict, etag)`. The dict is
    `{run_id, model_id, source_etag, mood_guess: {scale, words}|null, mentions: [{kind, name, sentence_idx, want_to_return}]}`.
    It answers 404 `not_found` when there is none.
  - `Brain.search(q: str, limit: int, mode: str) -> dict`:
    - it returns `{hits: [{entry_id, sentence_idx, start_ms, end_ms, text, score, via}]}`;
    - `mode` is one of `fts|semantic|both` (default `both`);
    - `limit` is 1..50 (default 20);
    - `via` is `fts|semantic|both`;
    - `text` is the stored sentence, not the folded one;
    - a bad mode or limit answers 400.
  - Routes, both signed:
    - `GET /v1/entries/{id}/analysis` with `ETag`, and `304` on
      `If-None-Match` (same helper pattern as `_transcript`);
    - `GET /v1/search`.
- [ ] **Step 1: Write the failing tests** in `test_http.py`, with the
  Harness given a `FakeLlm` and stepping the derive worker:
  - `test_feed_reports_analysis_states`, going waiting → queued → done.
  - `test_analysis_route_and_304`.
  - `test_search_both_modes`, over a synthetic Arabic and an English entry.
  - `test_search_hostile_queries` (Review Focus 4): `q=""`, `q="\"*"` and
    `q="NEAR"` all answer 200 with a list, and `limit=0` answers 400.
  - `test_hidden_entry_vanishes_from_search_and_analysis`.
  - `test_unsigned_search_is_rejected`.
- [ ] **Step 2: Run** `tests.test_http`. Expected: FAIL.
- [ ] **Step 3: Implement.** Then add protocol sections to the doc: the
  feed field, both routes with an example JSON each, and the role 5
  reservation.
- [ ] **Step 4: Run** `tests.test_http`. Expected: PASS.
- [ ] **Step 5: Commit** with the message
  `diary-brain: analysis and search API (protocol v1 additions)`.

### Task 8: Admin, CLI, metrics, dev brain

**Files:**
- Modify: `diary_brain/service.py` (`admin_*`, `gauges`),
  `diary_brain/cli.py`, `diary_brain/metrics.py` if labels need it,
  `dev/dev_brain.py`
- Test: `tests/test_cli.py`, `tests/test_http.py` (admin calls)

**Interfaces:**
- Produces:
  - `admin_status` gains `derive: {kind: {queued, deferred, running, failed}}`.
  - `admin_runs` rows gain `kind`, with counts per kind: transcripts,
    analyses or index entries.
  - `admin_rerun(model=None, kind="transcribe", date_from=None, date_to=None, note=None)`:
    - for `analyse` or `index`, it creates a fresh run through
      `create_run(..., kind=)` with the current identity and queues every
      covered entry;
    - `model` is only for `transcribe`.
  - `admin_retry_failed` also requeues failed derive jobs.
  - The CLI: `diary-brain rerun --kind {transcribe,analyse,index} [--model NAME]`.
    `--model` is required when the kind is transcribe. The usage text at
    the top of `cli.py` is updated to match.
  - Gauges:
    - `diary_brain_derive_jobs{kind,state}`;
    - counter `diary_brain_derive_total{kind,result}`;
    - counter `diary_brain_derive_seconds_total{kind}`.
  - `dev_brain.py`: its fake transcriber path also returns a canned
    analysis (mood 3, words `[first MOOD_WORDS item]`, one person
    "Synthetic Person"), so Grove's later screens can be developed against
    it.
- [ ] **Step 1: Write the failing tests:**
  - `test_rerun_kind_analyse_queues_all`;
  - `test_status_shows_derive_counts`;
  - `test_cli_rerun_requires_model_for_transcribe`.
- [ ] **Step 2: Run.** Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** every test module. Expected: PASS.
- [ ] **Step 5: Commit** with the message
  `diary-brain: admin, CLI and metrics for derive runs`.

### Task 9: NixOS: module options, the hardened llama-swap, a guard check

**Files:**
- Modify: `modules/nixos/features/diary-brain.nix` (the
  `services.diary-brain.analysis.*` options, the config JSON)
- Modify: `modules/nixos/features/ai-server.nix`:
  - the `diary:9b` entry;
  - global `captureBuffer`, `logRequests` and any other body-keeping
    setting;
  - the governor `busyModels` in `modules/nixos/hosts/peacelily/agents.nix`.
- Modify: `modules/checks.nix` (a new `diary-llm-privacy` eval check)

**Interfaces:**
- Options under `services.diary-brain.analysis`:
  - `enable` defaults to `config.services.llama-swap.enable`;
  - `url` defaults to `"http://127.0.0.1:${toString config.services.llama-swap.port}"`;
  - `model` defaults to `"diary:9b"`;
  - `embedModel` defaults to `"qwen3-embedding:0.6b"`;
  - `maxDeferHours` defaults to 24;
  - `residentModels` defaults to the members of llama-swap's
    `groups.resident` when set, else `[]`.
  - They map to Config's `analysis_enabled`, `llm_url`, `analysis_model`,
    `embed_model`, `max_defer_hours` and `resident_models`.
- `diary:9b` in llama-swap:
  - the args of `qwen3.5:9b-nothinker`, plus `--no-mmproj`, `--parallel 1`
    and `--ctx-size 16384`;
  - the chat flags from `chatFlagsWith { spec = []; cacheRam = 0; checkpoints = 0; }`;
  - `unlisted = true`;
  - no `--slot-save-path`, `--cache-disk` or `--verbose`;
  - it is not added to LibreChat's or OpenCode's lists, and it is added to
    `busyModels`.
- Global llama-swap settings:
  - `captureBuffer = 0` and `logRequests = false`;
  - the builder reads llama-swap 268's shipped config example or docs for
    both keys' meaning and defaults. It also looks for any other setting
    that keeps request or response bodies (the activity view) and sets it
    off, citing the doc in a comment.
- The `checks.diary-llm-privacy` check is eval-only, like the `-eval`
  checks. It fails with a clear message unless:
  - peacelily's generated llama-swap settings have `captureBuffer == 0`
    and `logRequests == false`;
  - the `diary:9b` cmd contains `--cache-ram 0`;
  - no model cmd contains `--verbose`, `-lv`, `--slot-save-path` or
    `--cache-disk`;
  - `diary:9b` is `unlisted`.

- [ ] **Step 1: Write the check first.**
  `nix build .#checks.x86_64-linux.diary-llm-privacy` is expected to FAIL,
  because there is no `diary:9b` yet.
- [ ] **Step 2: Implement** the options, the JSON mapping, the llama-swap
  entry and the settings.
- [ ] **Step 3: Verify:**
  - `nix build .#checks.x86_64-linux.diary-llm-privacy` PASS;
  - `nix eval --raw .#nixosConfigurations.peacelily.config.system.build.toplevel.drvPath` succeeds;
  - `heavy nix build -L .#checks.x86_64-linux.diary-brain` PASS;
  - `nix fmt` and `deadnix` are clean.
- [ ] **Step 4: Commit** with the message
  `diary-brain: analysis options; llama-swap diary:9b without cache or capture`.
- [ ] **Step 5: Finish the branch:**
  - `nix run .#fleet -- affects`;
  - `agent-push`;
  - `gh pr create`, with the `Affects:` line. The deploy notes say that the
    first start migrates `brain.db` to v2 and queues the backlog at low
    priority.
