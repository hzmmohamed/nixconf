# Pollen: Lab status card (design, 2026-11-29)

## Intent

Pollen uploads delivered dictation drafts to the training lab hub on
butternut (`lab/LabUploader.kt`), and until now that was invisible: no way
to tell whether syncing works, how many dictations happened, or how they
split between personal and work. The app screen gets a **Lab** card with
feedback and stats.

## Approach

**Phone ledger + hub stats** (chosen). The phone keeps a small ledger of its
own dictations and upload attempts, so its counts survive draft pruning;
the hub's side comes from `GET <lab>/api/stats`, built in parallel on
another branch.

Rejected: **phone-only** (count from the drafts dir). Drafts are pruned
after `keepDays` (7, or `unsentDays` 30 when unsent), so the drafts dir
holds no history, and the phone cannot know what the hub did with a draft
(suspects, the game).

## What was built

- `lab/LabLedger.kt`, in `<filesDir>/lab/`:
  - `ledger.jsonl`: one row per finished draft (`id`, `createdMs`, `tier`,
    `status` delivered/cancelled, `uploadedMs`). Never the text. A row is
    appended when new or changed (last line per id wins); the file is
    rewritten when stale lines outnumber live ones (plus some slack).
  - `last-upload.json`: the last attempt: time, outcome (`sent`, `metered`,
    `unreachable`, `rejected`) and its counts.
  - Rows come from `DraftStore.finished()` (meta.json only: no text, no WAV
    repair), synced at every upload run, which runs after each finished
    session and on app/keyboard open. That catches every path a draft is
    finished by (session, Undo, Discard on the app screen, the uploader)
    without hooks in each.
- `LabUploader.uploadAll` returns `UploadResult(sent, rejected,
  unreachable)` instead of a bare count; `UploadAttempt.of` turns it into
  the recorded outcome.
- `lab/HubStats.kt`: `HubStatsClient.fetch` (5 s call timeout, IO
  dispatcher), lenient parse: unknown keys ignored, missing or mistyped
  ones null, a `game_path` not starting with `/` falls back to `/`.
- `AppServices.lab: StateFlow<LabStatus>` replaces `unsent`; the upload run
  also refreshes the counts and fetches the hub stats at its end (so: on
  open and after each upload). No polling.
- The card (`MainActivity.LabSection`), shown when `profile.lab != null`:
  - On this phone: dictations today / this week / total, personal · work,
    uploaded · waiting, last upload in words ("Sent 3 · 10 min ago",
    "Waiting for Wi-Fi (2 drafts)", "Hub unreachable · 2 h ago").
  - **Send now** when drafts wait and the network is unmetered, else
    "Waiting for Wi-Fi". No mobile-data override.
  - On the hub (when `/api/stats` answers): drafts from phones and from all
    devices, suspects found, and a "Lab · N cards" button opening the game
    page (`<lab><game_path>`) in the browser. Otherwise one muted line,
    "Hub stats unavailable" (expected until the endpoint merges).

## Decisions left to the implementer

- **Counted as a dictation**: a delivered draft. Cancelled ones are kept in
  the ledger (and counted apart) but not shown; a delivered draft undone
  later stops counting.
- **Incognito drafts** are deleted on delivery, before any sync sees them:
  never in the ledger, never counted. That matches what incognito promises.
- **History** starts at the first sync of this version, and includes the
  finished drafts still on disk then (up to 7–30 days back).
- **"This week"** runs from Monday, local time.
- **"From this phone"** is shown as "from phones": every phone uploads
  under the origin `phone` (`inbox/phone/<id>`), so the hub cannot tell two
  phones apart.
- **Attempts recorded**: only runs that did something (sent, rejected, hub
  away), and metered runs with settled drafts waiting. A run with nothing
  to send keeps the previous outcome, so "Sent 3 · 10 min ago" is not
  overwritten by every app open.
- **Ledger write failures** (full disk) are ignored and retried at the next
  sync: the card must never stop a dictation.
- **Hub stats fetch** runs on metered networks too (a few hundred bytes).

## Open

- The hub's `/api/stats` (other branch): until it merges the card shows
  "Hub stats unavailable".
- `fixed_week`, `streak_days` and `last_received_ms` are in the contract
  but not read yet; they belong to the native game screen, later.
- The card's look follows the current Section cards; the UI audit (#26)
  restyles it with the rest.
