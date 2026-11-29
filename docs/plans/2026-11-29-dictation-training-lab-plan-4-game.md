# Dictation training lab, plan 4: the correction game — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A web page served by the lab hub on butternut that plays rounds of
suspect cards (Accept / Edit / It's right / Skip, then what a fix teaches),
plays each segment's audio, shows a census view, and records answers in
`corrections.jsonl`; plus `GET /api/stats` for Pollen's lab card.

**Architecture:** Everything stays in `dictate-lab.py` (stdlib HTTP server)
plus one static `game.html` (no build step, vanilla JS) passed to `serve`
with a palette stylesheet generated in Nix from both fleet palettes (the
page follows the viewer's `prefers-color-scheme`, not butternut's mode).
Answers are append-only JSONL; the last answer per suspect wins.

**Tech Stack:** Python 3 stdlib, opus-tools (`opusdec`), HTML/CSS/JS,
home-manager.

**Spec:** `docs/plans/2026-11-25-dictation-training-lab-design.md` §5.4,
§5.5 (corrections), §5.7 (delete), §5.8 (UX decisions a–h, card anatomy).
Pollen's consumer of `/api/stats`: `docs/plans/2026-11-29-pollen-lab-status-design.md`
(branch `pollen-lab-status`).

## Global Constraints

- Public repo: tests use invented text only; never log transcript text (log ids and counts).
- All `/api/*` and `/` go through `PeerCheck` (403 otherwise); `/health` stays open.
- Personal cards say "checked on your machines only"; no model is called in this plan.
- No notifications; entry points are the page itself, a desktop launcher entry "Dictation lab", and Pollen's card.
- Rounds of 10 cards, then a summary (fixed / were right / skipped / new rules and words).
- Card order: agent-diff first, then repeats (same text→suggestion seen ≥2 times), then score descending.
- New words default to private; suggest public for technical-looking words (inner capital, digit, `-_./`).
- Repeated edits ("you changed this N times") pre-select *Make a rule*.
- Audio plays on tap only. Shortcuts `a` `e` `r` `s` on the laptop; thumb-sized buttons on the phone.
- Colours only from `config.preferences.theme.palette.{light,dark}`; no hex in the page.
- Offsets: segment `start`/`end` are samples at 16 kHz (`RATE`); suspect `start`/`end` are char offsets into the segment text (or `meta.text` when `segment` is null).

## Review Focus

1. A suspect whose draft was deleted, pruned of audio, or re-uploaded with fewer segments → card omitted or shown without a play button; no 500.
2. A suspect whose span no longer matches the stored text (re-upload changed it) → card omitted.
3. Answering the same suspect twice (double tap, two devices) → one effective answer, the later; counts don't double.
4. A malformed POST body (non-JSON, wrong types, unknown answer, unknown suspect) → 400, nothing written.
5. Empty lab (no drafts / no suspects) → page shows "Nothing to check" and `/api/stats` returns zeros, not errors.

---

### Task 1: Answers and card selection

**Files:**
- Modify: `modules/nixos/features/dictation-lab/dictate-lab.py` (new section `# --- game` after census)
- Test: `modules/nixos/features/dictation-lab/tests/test_game.py`

**Interfaces:**
- Produces:
  - `ANSWERS = ("accept", "edit", "right", "skip")`, `TEACHES = ("word-public", "word-private", "rule", "once", "none")`
  - `answers(data_dir) -> dict[str, dict]`: last row per `suspect` id from `corrections.jsonl`.
  - `record_answer(data_dir, body: dict, now_ms) -> dict`: validates `{suspect, answer, to?, teaches?}`; looks the suspect up in `suspects.jsonl` (ValueError if unknown); writes `{suspect, draft, segment, from, to, kind, teaches, source, answer, ts}` (`from` = suspect text; `to` = suggestion for accept, body `to` for edit (non-empty string ≤ 200 chars), `from` for right/skip; `teaches` defaults `"none"` for right/skip, `"once"` for fixes; must be in TEACHES). Appends with a plain locked append (not `append_unique`: later rows supersede). Returns the row.
  - `cards(data_dir, n=10, now_ms=None) -> list[dict]`: open suspects (no answer, or last answer `skip` older than 12 h), in the spec order, skipped ones after never-seen ones; each `{id, draft, segment, start, end, text, suggestion, kind, source, score, before, after, tier, app, lang, created_ms, audio: bool, repeats: int, why, teach: "rule"|"word-private"|"word-public"|"once"}`. `before`/`after` = up to 80 chars of the segment text around the span (cut at a word boundary). Omit a suspect whose draft is missing or whose `text[start:end]` no longer equals the suspect `text`.
  - `why(s) -> str`: one line by source/kind: agent-diff → "You changed this before sending it"; term with suggestion → "Close to a vocabulary word"; term/other without → "Not in the dictionary, or low confidence"; hallucination → "Possibly text over silence or a repeat"; language → "Unexpected script for the language"; punct → "Case or punctuation changed when sent". Personal tier appends " · checked on your machines only".
  - `teach` default: repeats ≥2 → "rule"; technical-looking `suggestion or text` → "word-public"; kind term → "word-private"; else "once".

- [ ] **Step 1: Write the failing tests** (`test_game.py`, fixture helpers like `test_census.py`: `store()` writes a draft with segments; `suspects()` writes rows with real offsets)
  - `test_cards_order`: one agent-diff (score 0.6), one heuristic repeated pair ×2 (0.5), one heuristic 0.9 → ids in order agent-diff, repeats, 0.9.
  - `test_answered_cards_drop_and_skip_returns_later`: accept one → not in `cards`; skip another at `now` → absent at `now+1h`, present at `now+13h`, after never-seen ones.
  - `test_stale_span_and_missing_draft_omitted`: suspect text "hormonia" but stored segment now says "harmonia" → omitted; draft dir deleted → omitted.
  - `test_record_answer_validation`: unknown suspect, answer "maybe", edit with empty `to`, teaches "x" → `ValueError`; nothing written.
  - `test_last_answer_wins`: skip then accept → `answers()[id]["answer"] == "accept"`; `corrections.jsonl` has 2 lines.
  - `test_card_fields`: `before`/`after` are slices of the segment text; `why` ends with "checked on your machines only" for personal; `teach == "rule"` for the repeat, `"word-public"` for suggestion "NixOS".
- [ ] **Step 2: Run** `python3 -m unittest discover -s modules/nixos/features/dictation-lab/tests -p test_game.py -v` → FAIL (no `cards`).
- [ ] **Step 3: Implement** the functions above.
- [ ] **Step 4: Run** the same command → PASS; then the whole suite (inside `nix shell --inputs-from . nixpkgs#opus-tools -c …`) → OK.
- [ ] **Step 5: Commit** `dictation lab: game answers and card selection`.

### Task 2: Audio clips, tier flip, delete, stats

**Files:**
- Modify: `dictate-lab.py` (game section)
- Test: `tests/test_game.py`

**Interfaces:**
- Produces:
  - `clip_wav(data_dir, draft: str, segment: int, pad_s=0.3) -> bytes`: decodes `audio.opus` with `opusdec --quiet --rate 16000 <in> <tmp.wav>` (timeout 60), cuts `[start/RATE - pad, end/RATE + pad]` with `wave`, returns a mono 16 kHz WAV. `ValueError` when the draft, segment or audio is missing.
  - `set_tier(data_dir, draft, tier) -> None`: tier in ("work", "personal"); rewrites `meta.json` atomically (tmp + `os.replace`) under `_draft_lock`.
  - `delete_draft(data_dir, draft) -> None`: removes the draft dir (`shutil.rmtree`) under `_draft_lock`; its suspects then drop out of `cards` (Task 1 omits missing drafts) and of `stats`.
  - `stats(data_dir, now_ms) -> dict`: exactly the Pollen contract: `{"drafts": {"total", "by_origin": {...}, "by_tier": {"personal", "work"}}, "last_received_ms": {origin: ms}, "suspects": int (of existing drafts), "cards": len of all open cards (same rule as `cards`, no limit), "fixed_week": accept/edit answers with ts in the last 7 days (last answer per suspect), "streak_days": consecutive local days with ≥1 answer ending today or yesterday, "game_path": "/"}`.
- [ ] **Step 1: Failing tests**
  - `test_clip_wav` (skip unless `opusdec` on PATH): store a 3 s 16 kHz tone as `audio.opus` via `opusenc` (as `test_inbox.py` does), segment `start=16000,end=32000` → returned WAV is 16 kHz mono, duration 1.6 s ±0.05.
  - `test_clip_missing`: no audio → `ValueError`; segment 9 → `ValueError`.
  - `test_set_tier_and_delete`: flip to work → `meta.json` tier "work"; bad tier → `ValueError`; delete → dir gone, `stats()["drafts"]["total"]` drops by 1.
  - `test_stats_contract`: 2 phone + 1 butternut drafts, 3 suspects, one accepted today and one yesterday → keys exactly as the contract; `by_origin == {"phone": 2, "butternut": 1}`, `fixed_week == 1`, `streak_days == 2`, `cards == 2`; empty dir → all zeros and `{}`.
- [ ] **Step 2: Run** → FAIL. **Step 3: Implement.** **Step 4: Run** suite → OK.
- [ ] **Step 5: Commit** `dictation lab: clips, tier flip, delete, stats`.

### Task 3: Routes

**Files:**
- Modify: `dictate-lab.py` `make_server(data_dir, port, peers, host="0.0.0.0", page=None, css=None)` and the `serve` subcommand (`--page PATH`, `--css PATH`, both optional)
- Test: `tests/test_inbox.py` `Api` class (reuse its `start`/`req` helpers)

**Interfaces:**
- Consumes: Task 1–2 functions.
- Produces (all behind `PeerCheck`):
  - `GET /` → `game.html` bytes, `text/html; charset=utf-8`, with the literal `/*PALETTE*/` in the page replaced by the css file's contents (empty when `--css` is absent); 404 when `--page` is absent.
  - `GET /api/round?n=<1..50>` (default 10) → `{"cards": [...]}`.
  - `GET /api/clip/<origin>/<id>/<segment>` → `audio/wav`; 404 on `ValueError`.
  - `GET /api/stats` → `stats()`.
  - `GET /api/census?weeks=&origin=&tier=&lang=` → `census()` plus `"confirmed": {kind: n}` (accept/edit answers, last per suspect, within the census's drafts).
  - `POST /api/answer` (body ≤ 64 KiB) → 200 `{"ok": true}`; `/api/tier` `{draft, tier}`; `/api/delete` `{draft}`; 400 on any `ValueError`/bad JSON; existing `/api/mined` unchanged.
  - Log lines: `answer <suspect-id> <answer>`, `tier <draft> <tier>`, `deleted <draft>`; never text.
- [ ] **Step 1: Failing tests** in `Api`: `test_round_and_answer` (store draft + suspect, GET round → 1 card; POST accept → 200; GET round → 0), `test_bad_answer_400` (non-JSON, unknown suspect), `test_stats_route` (keys), `test_page_served_with_palette` (start with a tmp page `<style>/*PALETTE*/</style>` and css `:root{--x:1}` → body contains `--x:1`), `test_page_404_without_page`, `test_clip_404`, `test_peer_check_on_new_routes` (a `PeerCheck` that rejects → 403 on `/`, `/api/round`, POST `/api/answer`).
- [ ] **Step 2: Run** → FAIL. **Step 3: Implement** (dispatch on `urllib.parse.urlsplit(self.path).path`; keep `do_GET` readable with a small route table). **Step 4: Run** suite → OK.
- [ ] **Step 5: Commit** `dictation lab: game and stats API`.

### Task 4: The page

**Files:**
- Create: `modules/nixos/features/dictation-lab/game.html`
- Test: `tests/test_page.py` (static checks)

**Interfaces:**
- Consumes: the routes of Task 3; CSS custom properties `--surface --surface-container --fg --fg-muted --accent --on-accent --outline-variant --error --success --warning --font` (Task 5 generates them).

Layout (§5.4 sketch, §5.8 anatomy): header with "Round k/10", a "Census" toggle and the stats line (`streak N days · M fixed this week`). Card: meta row (tier tag as a button that flips via `/api/tier`, app, relative time, kind, "found by" source), the sentence `before` + `<mark>`span`</mark>` + `after`, ▶ play (an `<audio>` element loaded on tap from `/api/clip/...`; hidden when `audio` is false), the `why` line, the suggestion, then buttons Accept (a) / Edit… (e, inline input prefilled with the suggestion or text, Enter submits) / It's right (r) / Skip (s). After Accept/Edit: the teach row *Learn the word* (then Private / Public, the default outlined) / *Make a rule* / *Just this once*, with `card.teach` outlined; choosing one POSTs the answer and advances (`Enter` takes the outlined one). A small "Delete this draft" link asks `confirm()` then POSTs `/api/delete`. After the last card: summary (fixed / were right / skipped / new rules / new words) and "Next round". Empty round: "Nothing to check right now". Census view: weekly table (drafts, words, suspects/100 words by source), then confirmed mistakes by kind as bars (largest in `--accent`), filters for origin, tier, language (selects that refetch `/api/census`). Buttons ≥ 44 px tall; one column below 600 px. No external resources; vanilla JS; `fetch` errors show one line "Lab unreachable — try again".

- [ ] **Step 1: Failing test** `test_page.py`: the file exists; contains `/*PALETTE*/`; contains no `#` followed by 3–8 hex digits inside the `<style>` block (palette only); contains no `http://`/`https://` (no external resources); mentions every route it uses (`/api/round`, `/api/answer`, `/api/clip/`, `/api/tier`, `/api/delete`, `/api/census`, `/api/stats`).
- [ ] **Step 2: Run** → FAIL. **Step 3: Write the page.** **Step 4: Run** → PASS.
- [ ] **Step 5: Manual check** on butternut against a copy of the real store (`cp -r ~/.local/state/dictation/lab <scratch>/lab`): `dictate-lab serve --data-dir <scratch>/lab --port 8199 --page game.html --css <generated css>` and drive it with a headless browser (webapp-testing / Playwright): a card renders, play loads a clip, Accept → teach row → next card, census toggles; screenshot light and dark. Answers land in the scratch copy only. Don't print transcript text.
- [ ] **Step 6: Commit** `dictation lab: the correction game page`.

### Task 5: Nix wiring and launcher

**Files:**
- Modify: `modules/nixos/features/dictation-lab.nix`, `modules/nixos/features/dictation.nix`

- `labCss = pkgs.writeText "dictation-lab.css" (…)`: `:root { --surface: ${light.surface}; … }` and `@media (prefers-color-scheme: dark) { :root { … dark … } }` from `config.preferences.theme.palette.{light,dark}`, font from `self.design.type.family.ui` (as `dictation.nix` does). Mapping: surface→surface, surfaceContainer→surface-container, fg→fg, fgMuted→fg-muted, accent, onAccent→on-accent, outlineVariant→outline-variant, error, success, warning.
- `serve` ExecStart gains `--page ${./dictation-lab/game.html} --css ${labCss}`; `path` gains nothing new (`opus-tools` has `opusdec`).
- `dictation.nix`, when `labUrl != null` and `preferences.desktop.enable`: `xdg.desktopEntries.dictation-lab = { name = "Dictation lab"; exec = "xdg-open ${cfg.labUrl}/"; icon = "accessories-text-editor"; categories = ["Utility"]; }`.
- The `dictation-lab` check copies `game.html` next to the script so `test_page.py` finds it.
- [ ] **Step 1:** Edit; `nix build --no-link .#checks.x86_64-linux.dictation-lab` → OK.
- [ ] **Step 2:** `just check` (or `nix run .#fleet -- …` raw equivalents) → OK except known skips; `nix build --no-link .#nixosConfigurations.butternut.config.system.build.toplevel` → builds.
- [ ] **Step 3: Commit** `dictation lab: serve the game page, palette css, launcher entry`.

### Finish

- Whole-branch review by a fresh reviewer; fix findings test-first.
- `nix run .#fleet -- affects`, `agent-push`, `gh pr create` against `main`, link the PR.
- User: merge, `just deploy butternut`, open "Dictation lab" from the launcher (or `http://butternut.<tailnet>:8181/` on the phone).
