# Diary analysis on peacelily: design

Status: **draft for approval**, 2027-01-01. It extends the voice-diary design
(`2026-11-28-voice-diary-design.md`, "the diary design" below) and the sync
protocol (`2026-11-29-diary-brain-protocol.md`, "the protocol"). It adds the
server half of milestones D2 (model mood guesses, mentions) and the index
that D3's search needs. Code lives in `modules/packages/diary-brain/` and
`modules/nixos/features/diary-brain.nix`.

## 1. Intent

Grove records entries and peacelily transcribes them. Nothing reads the
transcripts yet. The user wants the local models on peacelily to analyse
them, along the lines the diary design already lays out:
- a mood guess where the user gave no tap, marked as a guess;
- mentions of people, places, events and themes, for the weekly review to
  confirm;
- search over everything said, in Arabic and English.

This project builds that analysis on the brain, behind the API. Grove's
Review, Search and Ask screens come next. They start as mockups for the user
to pick, as every new screen here does, and they read what this project
stores.

Decided with the user (2027-01-01):
- Follow the diary design's D2/D3 rather than invent new features.
- Diary text goes through the shared llama-swap, hardened (§5.4a). It does
  not get a server of its own.
- Analysis runs on peacelily first; the screens follow.
- Only made-up entries are used in development and tests. Real entries are
  only ever read by the open models on peacelily.

## 2. Goals, non-goals, anti-goals

**Goals**
1. After an entry's active transcript is saved, the brain derives, with no
   user action:
   - a mood guess: a scale of 1–5 or none, plus a few mood words;
   - mentions, each tied to the sentence it came from;
   - a search index over its sentences, both full-text and by meaning.
2. Every derived row records the run that made it: model, prompt version
   and source transcript. A better model can re-derive everything, and the
   user can switch back, as with transcription runs.
3. Grove can learn that analysis is ready, fetch it, and search. This is new
   API, with no screens yet.
4. Hiding or purging an entry removes its derived rows everywhere.

**Non-goals (this project)**
- Grove UI of any kind: the Review screen, the search box, chips, or mood
  drawn faint. These come after mockups.
- Ask (model answers with citations), themes (clustering over months), and
  "a year ago today". D3 builds them on this index.
- Storing the user's own confirmations of mentions or moods. The Review
  screen writes those later, as `source: user` records. The schema leaves
  room for them (§5.3).
- Better speech-to-text. Cohere Transcribe 2.0 and Sirocco-ASR are a
  separate rerun decision (`2027-01-01-local-ai-update.md`).

**Anti-goals (a failure even if it works)**
- A model guess shown or stored as if the user said it, or overwriting a
  user tap (diary design §5.7).
- Summaries or reviews written by a model. "The review is never generated in
  advance and never written by a model" (§5.6). Mentions are suggestions
  only.
- Diary text or anything derived from it leaving the brain's encrypted
  database or process memory. That includes Qdrant, files, logs and any
  network address beyond loopback.
- A commercial model anywhere in the path.
- Diary analysis evicting the model an agent or chat session is using in
  the middle of its work.

## 3. Constraints

From the diary design, the protocol and the code as it stands:
- **Storage.** Plaintext lives only in SQLCipher `brain.db` and in memory
  (§11.6). Derived data goes in new tables there. Embeddings count as
  content: they stay in `brain.db`, never in Qdrant.
- **Network.** The service may reach loopback only (`IPAddressAllow =
  localhost`). llama-swap is at `127.0.0.1:9292`, so no sandbox change is
  needed.
- **Shared model server.** llama-swap is shared with LibreChat, OpenCode
  and the agents on peacelily. It listens on 0.0.0.0:9292, and the firewall
  admits the port on tailscale0 only. Diary text may pass through it, but
  must never be kept there: no request capture or logging, and no prompt
  cache on disk or in RAM (§5.4a).
- **Base.** This stacks on PR #147, which moves llama.cpp to 1.2.0 and puts
  every resident model on the CPU. The GPU then holds only the swapped chat
  model and Whisper.
- **Logs.** Logs and metrics carry only job and run ids, counts and timings,
  never entry ids or text (plan, global constraints).
- **Rebuildable.** Derived layers can be rebuilt from raw data (§5.3).
  Nothing here is a source of truth.
- **Schema.** The schema is at version 1 and has no migration code. This
  project writes the first migration, 1 → 2, and it must be safe on the
  live database on peacelily. That database holds real entries and cannot
  be recreated.
- **Config.** `config.py` rejects unknown keys. Every new setting needs both
  a `Config` field and a module option.
- **Tests.** They run in the package build (`unittest`), on synthetic data,
  with fakes for the models (like `FakeModel`). No test may need llama-swap
  or the GPU.
- **Models.** Models come from llama-swap. The analysis model must handle
  Egyptian Arabic mixed with English. The resident embedder is
  `qwen3-embedding:0.6b` (1024 dimensions, one ubatch of 1024 tokens per
  input). It runs on the CPU and is always loaded.

## 4. Approaches

Considered with the user on 2027-01-01:
1. **Analysis on peacelily first, screens second (picked).** diary-brain
   gains a derive step after transcription: LLM mood guesses and mentions,
   plus embeddings and full-text search. Results are stored per run. Grove
   shows them once its screens are picked. This keeps text and models on
   one box, and the phone never waits on heavy work.
2. **Search and Ask first.** This is useful sooner for looking back, but it
   skips the weekly review, where the design starts.
3. **Analysis on the phone.** Rejected: the models are too big and
   battery-hungry, and it duplicates peacelily.

## 5. Design

### 5.1 Flow

```
transcript saved (active run)
  └─ enqueue derive jobs for the entry, keyed by the transcript's etag
       ├─ "mood+mentions"  → llama-swap chat (analysis model, JSON schema)
       └─ "index"          → FTS5 rows + llama-swap /v1/embeddings (resident)
  derive job done → _touch(entry) → change feed shows analysis.etag
Grove: feed → GET /v1/entries/{id}/analysis (ETag/304); GET /v1/search
```

- Derive jobs go in their own queue, so transcription, which needs the GPU,
  never waits behind analysis. A derive job's input is the entry's active
  transcript (its `run_id.rev` etag).
- If the transcript changes (new audio, a rerun, or `activate`), the old
  derive result goes stale. The job is queued again, and the stale rows stay
  served until the new ones land.
- Each kind of derive work has its own run: `runs` gains a `kind` column
  (`transcribe` | `analyse` | `index`). The existing rows become
  `transcribe`.
- Analysis and index runs are deduplicated by (kind, model_id, params). Their
  params include the prompt and schema version, so a prompt change means a
  new run, not silently different rows.
- One run per kind is active, as today. `diary-brain runs activate` works
  for every kind.

### 5.2 Taking turns with agents and chat (my call)

The 35B and Inkling are on-demand chat models, and the 9B analysis model
would swap them out. Agents on peacelily run for long stretches, so
unloading their model mid-task costs them minutes.

- **Transcription comes first.** Mood+mentions jobs wait while any
  transcription job is queued or running. Whisper (~1.5 GB) and the 9B are
  then never loaded by diary-brain at the same time. Otherwise `--fit` would
  size the 9B around an absent Whisper, and Whisper could run out of memory.
- Before each mood+mentions job, the worker reads llama-swap's `/running`.
  It proceeds only if no on-demand model other than the analysis model is
  loaded.
- Otherwise it defers the job, rechecking every few minutes. The resident
  models don't count: they are the embedder, reranker and title model.
- After `analysis.maxDeferHours` it runs anyway (default 24 h), so a week
  with a busy agent still gets its analysis.
- Index jobs use only the resident embedder, so they never defer.
- llama-swap's cold start can take up to 600 s (`healthCheckTimeout`).
  Calls use a long timeout, and a timeout counts as a retryable failure.

### 5.3 Data (schema v2)

New tables in `brain.db`. The builder owns the column details within these
rules:
- `derive_jobs`: entry_id, run_id, source_etag, state, attempts, next_at,
  error class. It is unique on (entry_id, run_id, source_etag) and follows
  `jobs`' retry rules.
- `mood_guesses`: entry_id, run_id, source_etag, scale (1–5 or null) and
  words (JSON, taken from the design's mood word list). A guess never lives
  in the same table as the user's taps. Those arrive later with
  `source: user` and always win (§5.7).
- `mentions`: entry_id, run_id, idx, kind (`person` | `place` | `event` |
  `theme`), name (as said, not translated), sentence_idx, and
  want_to_return (bool or null, §5.3). Model rows are suggestions. The later
  Review screen stores keeps and drops as separate user rows, keyed by
  (entry, kind, normalised name), so a re-run never undoes a decision.
- `sentences_fts`: an FTS5 table over the active transcript's sentences.
  Text is folded for Arabic (§5.4) and keyed back to (entry_id, run_id,
  idx).
- `embeddings`: entry_id, run_id (the index run), idx and vector (float32
  blob, 1024 dims), one row per sentence. Very short sentences are joined
  with a neighbour up to a token budget (the builder's call). The row keeps
  the first and last idx.

`purge()` and `drop_derived()` cover every new table. The 1 → 2 migration
runs inside one transaction. A test checks it against a v1 database built by
today's code.

### 5.4 Prompts and models (my calls; iterate on real use)

- **Model.** The analysis model is Qwen3.5-9B with thinking off, served
  under a diary-only alias (§5.4a). It is the local model with the best
  Arabic, and the resident 4B is weaker on Egyptian. Switching models is
  just a new run.
- **Always one call.** Every entry gets the mood+mentions call, whether or
  not the user tapped a mood: mentions need the call anyway, so the mood
  costs nothing extra. The brain never needs to read the tap from meta.
  Grove shows the guess only where there is no tap (§5.7). Neither value
  ever replaces the other.
- **Prompt.** One chat call per entry takes the numbered sentences of the
  active transcript. The answer is constrained by a JSON schema through
  `response_format`, with temperature 0. The schema asks for a mood (scale
  or null, plus at most 3 words from the design's list) and mentions (kind,
  name, sentence number). Anything that fails validation is a failed
  attempt, and nothing is stored.
- **Length.** Long entries are split into windows of about 6k tokens. The
  mood comes from the whole entry: the last window sees a running summary
  of mood cues, never saved, or the builder picks a simpler rule. Mentions
  are merged.
- **Prompt text.** The prompt lives in code, versioned. It tells the model
  to leave the mood null when unsure and never to invent names.
- **Folding.** The same folding runs on search queries and on stored text:
  remove tashkeel and tatweel, unify alef forms (أ إ آ → ا), ى → ي,
  ة → ه, and lowercase Latin text.

### 5.4a Hardening the shared llama-swap (decided with the user)

- **`diary:9b`, a diary-only alias in `ai-server.nix`.** It uses the same
  GGUF as `qwen3.5:9b-nothinker`, with thinking off and `--no-mmproj`.
  - It has no prompt cache: `--cache-ram 0`, and no `--slot-save-path` or
    disk cache. It gets no n-gram drafting and does no text reuse across
    requests. It still serves one slot, `--parallel 1`.
  - It sets `unlisted: true`, so it is not in `/v1/models` and no other
    client picks it by accident.
  - It is not on LibreChat's or OpenCode's lists.
  - It goes in the governor's `busyModels`.
- **No bodies kept, global llama-swap settings.**
  - Request capture (`captureBuffer`) is off, and `logRequests` is off.
  - The builder checks llama-swap 268's defaults and its activity and
    metrics views for anything that keeps request or response bodies, and
    turns that off too.
  - llama-server children run at the default log level, which never prints
    prompts. No `--verbose` or `-lv` on any entry.
  - This costs the llama-swap UI its request inspector for every model,
    which is accepted.
- **Embedder.** The embedder (`qwen3-embedding:0.6b`) is shared too. It is
  only called by the brain and by Qdrant users. It gets the same no-capture
  treatment from the global settings. It has no prompt cache (embedding
  servers keep none).
- **Check.** A NixOS test or eval check asserts these settings on the
  generated llama-swap config: capture and logging off, `diary:9b` without
  a cache, no `--verbose`. Then a later edit can't quietly undo them.

### 5.5 API (protocol v1 additions, no version bump)

- **Feed.** Each feed item gains `analysis: {status, run_id, model_id,
  etag, updated_at}`, with the same status values as `transcript`, plus
  `deferred`.
- **`GET /v1/entries/{id}/analysis[?run]`** returns `{run_id, model_id,
  source_etag, mood_guess: {scale, words} | null, mentions: [{kind, name,
  sentence_idx, want_to_return}]}`. It supports `ETag` and `304`.
  - Search results are not in the feed.
  - Grove will cache this payload sealed as a new role. The role number is
    reserved in the protocol now and used when the screens are built.
- **`GET /v1/search?q&limit&mode=fts|semantic|both`** returns hits
  `{entry_id, sentence_idx, start_ms, end_ms, text, score, via}`.
  - `both` merges the two with reciprocal-rank fusion.
  - Hidden and purged entries never appear.
  - The query is embedded with the same model as the index, and the search
    itself is brute-force cosine in numpy. That is fine for tens of
    thousands of sentences. An ANN index is a later concern.
- Both routes are signed, like the others. The protocol doc gets §s for
  them.

### 5.5a Model identity, model changes and the first deploy (my calls)

- **Identity.** A run's `model_id` is the llama-swap alias plus the file
  behind it: the GGUF name and size. It is read from llama-server's `/props`
  at the first job of a run, then checked on every job.
  - An alias that starts serving a different file is a different model.
    The brain then opens a new run rather than mixing rows.
- **Embedder change.**
  - Query and stored vectors must come from one model. If the identity
    changes, the brain creates a new index run and re-embeds every entry.
    This is CPU-only and cheap.
  - Semantic search answers from the old run until the new one is
    complete, and only then switches. Full-text search is unaffected.
- **Analysis model change.** New transcripts go to the new run. Existing
  entries keep their rows until the user runs `diary-brain rerun --kind
  analyse`, because that is hours of GPU time and the user's call.
- **First deploy.**
  - The migration queues index jobs for every transcribed entry.
  - It also queues mood+mentions jobs, subject to the turn-taking of §5.2,
    so the backlog runs when the GPU is free.
  - The first run of each kind becomes active, as `ensure_run` does today.

### 5.6 Admin and ops

- `diary-brain status` shows derive queue counts per kind, including
  deferred jobs.
- `diary-brain runs` lists runs of every kind.
- `diary-brain rerun` gains `--kind analyse|index` and keeps its
  `--from/--to`.
- The mood word list: the brain uses the design's default list in the
  prompt. The user can edit the list on the phone (`MoodWords.kt`), and the
  brain cannot see those edits. Grove maps guessed words that aren't in the
  user's list to "other". Sending the user's list to the brain is later
  work.
- `jobs --retry-failed` covers derive jobs too.
- Metrics add per-kind job counts and durations, with no ids.
- New module options under `services.diary-brain.analysis`:
  - `enable`, default on when llama-swap is enabled on the host;
  - `url`, default `http://127.0.0.1:9292/v1`;
  - `model` and `embedModel`;
  - `maxDeferHours`.

### 5.7 Tests

- A fake LLM returns scripted JSON, including invalid JSON and timeouts. A
  fake embedder returns deterministic vectors.
- A fake `/running` responder covers deferral.
- Synthetic Arabic, English and mixed sentences test folding and FTS.
- Cover the migration from a v1 database.
- Cover staleness: a rerun while analysis is queued.
- Cover hide and purge clearing every derived table.
- The HTTP harness covers the new feed field, the analysis route and its
  304, and search.
- `dev/dev_brain.py` gains canned analysis, so Grove's screens can be built
  against it later.

## 6. Left to the builder

- Exact column types and indexes.
- Sentence joining for embeddings.
- The mood words list's source. Its defaults are in the diary design §5.4,
  and it belongs in one place shared with Grove.
- The window split for long entries.
- Prompt wording.
- The recheck interval for deferred jobs.
- The ranking constants in reciprocal-rank fusion.
- Whether index and analysis share one worker thread or use two. Neither
  may block transcription.

## 7. Later

In order:
1. Grove mockups (Review, search, entry mentions), then the screens.
2. User confirmations as `source: user` rows.
3. Ask with citations, on this index and the reranker.
4. Themes.
5. An eval built from the user's own entries, run only on peacelily by the
   user, before any change of embedder or analysis model.
