# kb learning, round 3: the Learn page's look and canvas: implementation plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Make kb's Learn page calm and the canvas a real canvas: a quiet
outline tree (1A), a chat-like talk whose words fade in (2A), calm paper type
(3A), quiet motion tiers (4A); on the canvas, whiteboard zoom and pan that
never zoom the page (C1A), a map and a trail (C2A), three levels of detail
(C3A), a camera that follows new pieces gently (C4A), and a hue per question
branch (C5B).

**Architecture:** `@kb/learn` gains a piece `title` and `summary` (the gist
3A's middle level shows) and pure camera, level, hue and trail functions in
`Canvas.ts`. The page (`packages/web/src/learn`) keeps the camera in its
Model as today, adds a glide (a critically damped spring stepped by
`HtmlSubscription.onAnimationFrame`), and captures wheel and Safari gesture
events through a `Mount.makeStream` on the canvas ground, since Effect UI's
event vocabulary has no `wheel`. A reply in flight becomes a list of keyed
chunks, so a word's fade runs once. New styles are ported from the two
`/* NEW */` blocks of nixconf's `design/_kit/kb.css` into Pleat.

**Tech Stack:** Bun 1.3, TypeScript (strict), effect 4.2.1 (`effect/ui`,
`effect/ui/html`), Pleat (`vendor/pleat`), `bun:test`. No new dependency.

**Spec:** the owner's picks and the frames, in nixconf (merged to main):
- Look: `design/kb-learn-look/decision.md`, page `kb-learn-look.html` (built by
  `build.py`), kit block `/* NEW: kb-learn-look */` in `design/_kit/kb.css`.
  Picks `1A 2A 3A 4A`; below "L1A … L4A".
- Canvas: `design/kb-learn-canvas/decision.md`, page `kb-learn-canvas.html`
  (frames driven by `canvas.js`), kit block `/* NEW: kb-learn-canvas */`.
  Picks `1A 2A 3A 4A 5B`; below "C1A … C5B".
- Round 2 for what stays: `design/kb-learn/decision.md`,
  `docs/superpowers/plans/2026-12-09-kb-learning-canvas.md`, kb
  `docs/learn-rulings.md`.

Written against kb `main` at 8e1a164.

**Branch:** kb `ux3`, from `origin/main`, in its own worktree
(`~/work/personal/kb-ux3`); the owner's checkout stays on `main`.

## Global Constraints

- Colours only from the generated tokens (`packages/web/design/tokens.css`,
  a copy of nixconf `design/tokens/kb/tokens.css`; never hand-edit it). Tints
  are `color-mix` on tokens. Hues are `--data-3, --data-7, --data-5,
  --data-4, --data-2`, used as identity only, never for status, and text never
  takes them.
- Motion: kb's `--motion-fast/base/slow` (90/170/210 ms), plus NEW
  `--motion-camera` 320 ms and `--motion-exit` 120 ms. Only `opacity` and
  `transform` animate (plus the 1A outline's `background-color` on hover).
  Exits run one tier quicker than entrances. Nothing overshoots.
- Reduced motion (`prefers-reduced-motion: reduce`): fades stay; travel, the
  shimmer, the pulsing dots and the camera glide go (the camera cuts).
- The canvas captures every wheel, pinch and touch inside it
  (`preventDefault`); the browser page never scrolls or zooms from the
  canvas. Outside the canvas the page behaves as usual.
- effectcn has no licence: copy no code from it. Fluid Functionalism is MIT:
  patterns only, no dependency on the Effect UI port (`fff`).
- The core format is unchanged (`spec/FORMAT.md`, core packages). New
  properties are definitions under the learning block's fixed ids (L1-D2).
- Tests on `bun:test` with a fake model; never a real model or Claude
  session. Temp data dirs only, never `~/.local/share/kb` or `~/.config/kb`.
- `bunfig.toml` keeps `optional = false`; never pull the Agent SDK's
  platform binaries. Commands run in kb's dev shell (`nix develop -c …`).
- Network is metered: no large downloads.
- Code cites this plan's decisions as `L3-Dn` and the picks as `L1A` /
  `C1A` etc. in comments where a rule comes from them.

## Decisions in this plan (Claude's calls, flagged for the owner)

Each: what, why, cost if wrong.

1. **L3-D1 Title in `name`, gist in a new `summary`.** A Piece's title is the
   Bootstrap `name` property (as a Question's text); its one-line gist is a
   new shareable text property `summary`, id `0x1c` in the learning block.
   Both optional on the class: round 2's pieces lack them. Why: reuses a
   property every view already reads; install adds `summary` by itself.
   Cost: none; a later rename is a catalogue change.
2. **L3-D2 Fallback gist.** A piece without a title or summary reads one from
   its tree (`Components.gistOf`): Heading or KeyIdea text, Sequence or
   Timeline first step/event, Comparison "A vs B", Diagram first box, Figure
   first series label; the summary is the next text. Why: old pieces still
   show something mid-zoom. Cost: some old gists read oddly.
3. **L3-D3 Tool limits.** `piece_place` requires `title` (1–60 characters)
   and `summary` (1–140); `piece_revise` takes them optionally and keeps the
   old ones when absent. Why: C3A's middle level shows 16 px and 14 px lines
   in a 438 px sheet: 60 and 140 characters are two lines each. Cost: a
   refused call the model retries.
4. **L3-D4 Chunks, not a string.** The turn in flight keeps `chunks:
   Array<{ at: number; text: string }>` (at = the reply's length before the
   delta) next to `reply`. Each chunk renders as its own keyed span of word
   spans; a chip is keyed by its piece id and sits before the chunk whose
   `at` equals its offset (a Piece event always lands between deltas, so an
   anchor is always a chunk boundary). Saved turns render as plain text with
   no animation, so the switch from live to saved shows nothing. Why: the
   look's appendix: re-splicing the string restarts every fade. Cost: none.
5. **L3-D5 Word fade.** Words in a chunk fade in with a delay of
   `min(i, 8) × 60 ms` (`--lk-word`) over `--motion-base`; opacity only, so
   reduced motion keeps it. Why: L2A/L4A; the cap stops a long chunk lagging
   behind the stream. Cost: none.
6. **L3-D6 Wheel through a Mount.** Effect UI's delegated host skips `wheel`
   (document listeners are passive). The ground gets
   `onMount(CanvasInput(…))`, a `Mount.makeStream` that adds `wheel`
   (`{ passive: false }`), `gesturestart`/`gesturechange`/`gestureend`
   (Safari) and `keydown` for Space on the element, calls `preventDefault`,
   and emits `Wheeled { dx, dy, x, y, ctrl }` / `Pinched { scale, x, y }`
   messages, coalesced to one per animation frame. Why: the only way to
   cancel a wheel in this stack. Cost: one imperative module, tested with a
   fake element.
7. **L3-D7 The camera glides in the Model.** `model.glide: { from: Cam; to:
   Cam; t: number } | null`; while set, `onAnimationFrame(delta)` sends
   `Frame { delta }` and the update steps the spring
   (`Canvas.springAt`). Any owner input sets `glide: null` and keeps the cam
   where it is ("stops under your hand"). The CSS `transition: transform`
   on the world is removed. Why: an interruptible glide must know where it
   is; a CSS transition cannot be grabbed. Cost: a model update per frame
   while gliding (≤ 320 ms).
8. **L3-D8 Follow gently.** `model.inputAt` (ms, `Date.now()` at the last
   pan, zoom, map drag or key move) replaces `panned`. A new piece glides
   into view only if `now − inputAt ≥ 10 000`; else it gets a signpost and a
   map ping. A far trip (the target is more than one pane away) glides out
   to a view framing both ends first, then in: two glides, chained. Why:
   C4A. Cost: none.
9. **L3-D9 Levels from the scale.** `near` ≥ 0.85, `mid` 0.40–0.85, `far`
   < 0.40 (C3A); the ground carries `data-level` and `--inv = 1 / scale`.
   Zoom limits become 0.1–3.0 (C1A); fit stays clamped to them.
10. **L3-D10 Hue by top branch.** A top-level question's sub-tree (the
    inquiry root's direct children, each with everything under it) takes
    hue index `i mod 5` in the root's child order; the root's own pieces take
    none (`--fg-faint`). Why: C5B "each top question and its sub-questions".
    Cost: a sixth branch repeats the first hue (decision.md "Open").
11. **L3-D11 The outline dot.** The dot's fill says pieces (filled) or none
    (hollow) as L1A; its colour is the branch hue (C5B); "touched today" is
    a 2 px ring around the dot in the same hue (L1A drew it in the accent,
    which would clash with the hues). Why: both picks hold, and "today" is
    not colour alone. Cost: today is quieter than in the frame.
12. **L3-D12 Relations on the card, Relate on the chosen row's card.** The
    1A row drops its sub-line; relations show in a card on hover (300 ms)
    or at once on focus. The chosen row's "Related to…" select moves into
    that card, which stays open while the row is chosen and focused. Why:
    L1A keeps rows to one line; relating stays one click from the row.
    Cost: relating needs the row focused.
13. **L3-D13 Selection wash in Learn only.** 3A's selection (11 % accent
    wash, 2 px accent edge) applies to the Learn outline; kb-web keeps its
    plates (look decision.md "Open").
14. **L3-D14 Keys.** Canvas keys work only while the canvas has focus (C1A);
    page keys: `O` toggles the outline in a session, `M` toggles the map,
    `Esc` stops the tutor, `Ctrl/⌘+Enter` sends; none fires while typing in
    a field (`editable` on the key payload).
15. **L3-D15 No view transition into a session this round.** The look's
    appendix suggests a named view transition for the outline and talk
    column; the screens switch at once instead. Why: the switch is a place
    change in the Model, and the renderer's view-transition hook needs its
    own study. Cost: entering a session cuts rather than morphs.

## Review Focus

1. **Ctrl+wheel and pinch over the canvas zoom only the canvas**, also over a
   sheet's drawing, the map and the dock; the page's own zoom never moves.
   Over the talk column a wheel scrolls the talk. Pinned in Task 6.
2. **A long reply never restarts fades or jumps**: 300 deltas with two
   pieces in between keep every earlier chunk's DOM node. Pinned in Task 4.
3. **The owner's hand wins**: a press, wheel or key during a glide stops it
   where it is; a piece arriving within 10 s of input never moves the view.
   Pinned in Tasks 6 and 9.
4. **Reduced motion**: no glide, no shimmer, no pulse, no travel; fades only.
   Pinned in Tasks 3 and 9.
5. **Old data**: pieces with no title or summary show a gist from the tree at
   the middle level; an inquiry of six branches cycles hues. Pinned in
   Tasks 1 and 8.

## File structure

```
packages/learn/src/
  Ids.ts            + PROP_SUMMARY (0x1c)
  Install.ts        + catalogue entry "summary"
  Classes.ts        Piece: + title (PROP_NAME), summary (PROP_SUMMARY), optional
  Components.ts     + gistOf(tree)
  Pieces.ts         PieceDraft + title/summary; writePieces writes them; canvasView reads them
  View.ts           PieceRow + title/summary; TutorEvent.Piece + title/summary
  Canvas.ts         limits 0.1–3; zoomAt, panBy, levelOf, branchHues, trailAt, springAt, farTrip
packages/learn/server/
  Tools.ts, Tutor.ts piece_place/revise take title/summary; events carry them
packages/web/src/kit/
  Look.ts           NEW: L-round tokens, keyframes, reduced motion; outline and talk styles
  CanvasKit.ts      NEW: dock, map, trail, signposts, levels, hues (C-round block)
  Glyph.ts          + send, stop, minus, fit, map, keys, play, pause
packages/web/src/learn/
  Model.ts          Turn.chunks; glide, inputAt, reduced, map, signposts, zoomMenu, keysOpen
  Talk.ts           NEW: the talk column (2A), split out of Session.ts
  Session.ts        uses Talk.ts
  Outline.ts        1A quiet tree
  CanvasInput.ts    NEW: the wheel/gesture Mount (L3-D6)
  Canvas.ts         ground, dock, levels, hues, signposts
  Map.ts            NEW: the map and the trail (C2A)
  CanvasUpdate.ts   zoom-at, wheel, pinch, keys, glide, follow, map travel
scripts/learn-demo.ts  titles and summaries on the demo pieces
docs/learn-rulings.md  "Round 3" section
```

Each task's tests live next to its code (`*.test.ts`), as today.

---

### Task 1: Pieces carry a title and a one-line summary (C3A)

**Files:**
- Modify: `packages/learn/src/Ids.ts`, `Install.ts`, `Classes.ts`, `Components.ts`, `Pieces.ts`, `View.ts`, `server/Tools.ts`, `server/Tutor.ts`, `scripts/learn-demo.ts`, `packages/web/src/learn/testing.ts` (fixtures)
- Test: `packages/learn/test/{Components,Pieces,Tools,Tutor,Install}.test.ts`

**Interfaces:**
- Produces: `PROP_SUMMARY`; `Piece` fields `title?: string`, `summary?: string`; `PieceDraft { id, question, tree, revise, title?: string, summary?: string }`; `PieceRow.title: string | null`, `PieceRow.summary: string | null`; `TutorEvent.Piece { id, question, tree, offset, title: string, summary: string }`; `Components.gistOf(tree: Tree): { title: string; summary: string }`; `Components.TITLE_MAX = 60`, `SUMMARY_MAX = 140`.

- [ ] **Step 1: Failing tests**
  - `Components.test.ts` "gistOf reads a title and summary from each kind": KeyIdea `{text:"A noise budget"}` → `{title:"A noise budget", summary:""}`; Sequence with steps `[{title:"Encrypt",text:"Fresh ciphertext"},…]` → `{title:"Encrypt", summary:"Fresh ciphertext"}`; Comparison columns `["ReLU","Polynomial"]` → title `"ReLU vs Polynomial"`; a Stack takes its first child's; titles cut to 60 characters with "…".
  - `Install.test.ts`: a fresh install defines `summary` shareable; an install over round 2's catalogue adds only `summary` (`"current"` after).
  - `Pieces.test.ts`: `writePieces` with `{title:"Bootstrapping, step by step", summary:"Noise grows with each multiply; bootstrapping resets it."}` → `canvasView` row has both; a revise without them keeps them; a round-2 piece (no title) reads `title: null, summary: null`.
  - `Tools.test.ts`: `piece_place` without `title` is a schema failure; a 61-character title is refused with "title is at most 60 characters"; `piece_revise` without title passes.
  - `Tutor.test.ts`: the fake model's `piece_place` with a title emits `TutorEvent.Piece` carrying `title` and `summary`.
- [ ] **Step 2: Run** `nix develop -c bun test packages/learn` → the new tests fail.
- [ ] **Step 3: Implement.** `PROP_SUMMARY = id(0x1c)` in `Ids.ts`; catalogue `{ id: PROP_SUMMARY, name: "summary", kind: "text", level: "shareable" }`; Piece fields `title: Field.text(PROP_NAME)`, `summary: Field.text(PROP_SUMMARY)` (whatever `Field` constructor `Question` uses for `name`), both in `optional`; tool parameters `title: Schema.String.check(Schema.isBetweenLength(1, 60))`, `summary: …(1, 140)`, optional on revise; tool descriptions add "`title`: a few words naming the piece; `summary`: one sentence, its gist." `writePieces` writes them on create and, when given, on revise.
- [ ] **Step 4: Demo.** Every piece in `scripts/learn-demo.ts` gets a title and summary (use the canvas frames' text, e.g. "Bootstrapping, step by step" / "Noise grows with each multiply; bootstrapping resets it.").
- [ ] **Step 5: Run** `nix develop -c bun test && nix develop -c bun run typecheck` → green.
- [ ] **Step 6: Commit** `learn: pieces carry a title and a summary (C3A, L3-D1..D3)`.

### Task 2: Camera, levels, hues and trail as pure functions

**Files:**
- Modify: `packages/learn/src/Canvas.ts`
- Test: `packages/learn/test/Canvas.test.ts`

**Interfaces:**
- Produces (all exported from `Canvas`):
  - `MIN_SCALE = 0.1`, `MAX_SCALE = 3`; `fit` and `zoom` clamp to them.
  - `zoomAt(cam: Cam, factor: number, point: {x,y}, pane: {w,h}): Cam` — `point` in pane pixels from its top-left; keeps the world point under it.
  - `panBy(cam: Cam, dx: number, dy: number): Cam` — screen pixels; the world follows the pointer.
  - `type Level = "near" | "mid" | "far"`; `levelOf(scale: number): Level`.
  - `branchHues(view: CanvasView): ReadonlyMap<string, 1|2|3|4|5>` — question id → hue slot (slot 1..5 maps to `--data-3, -7, -5, -4, -2`); the root is absent.
  - `trailAt(view: CanvasView, world: World, point: {x,y}): ReadonlyArray<string>` — question ids from the root to the deepest region containing the world point.
  - `springAt(from: Cam, to: Cam, t: number): Cam` — critically damped, ω = 4.74 / 0.32 s, on x, y and `log(scale)`; `t` in ms; `t ≥ 900` returns `to` exactly.
  - `settled(from, to, t): boolean` — within 0.5 world px and 0.1 % scale.
  - `farTrip(cam: Cam, target: Rect, pane: {w,h}): Cam | null` — when the target's centre is more than one pane away (in screen px at the current scale), the view framing both the current view's centre and the target (fit of their union); else null.

- [ ] **Step 1: Failing tests** in `Canvas.test.ts`:
  - `zoomAt keeps the world point under the pointer`: cam `{x:500,y:400,scale:1}`, pane `{w:1000,h:800}`, point `{x:100,y:100}`, factor 2 → the world point `(100,100)` maps back to pane `(100,100)` (± 1e-9); scale 2.
  - `zoomAt clamps to 0.1 and 3`.
  - `panBy moves the world with the pointer`: scale 2, dx 100 → cam.x − 50.
  - `levelOf`: 0.85 → near, 0.84 → mid, 0.40 → mid, 0.39 → far.
  - `branchHues`: root R with children A, B; A has A1 → `{A:1, A1:1, B:2}`; seven children → the sixth gets 1 again.
  - `trailAt`: a point inside A1's region → `[R, A, A1]`; outside every region → `[R]`.
  - `springAt`: t 0 → from; t 320 → within 5 % of the distance from `to`; t 900 → to; never passes `to` (monotone on each axis for 0..900 in 16 ms steps).
  - `farTrip`: target 3 panes away → a cam whose fit contains both; target in view → null.
- [ ] **Step 2: Run** `nix develop -c bun test packages/learn/test/Canvas.test.ts` → fail.
- [ ] **Step 3: Implement.** Spring: `x(t) = to + (from − to)(1 + ωt)e^{−ωt}` per axis, scale through `exp`. The rest is direct.
- [ ] **Step 4: Run** → pass. **Commit** `learn: camera, levels, hues and trail (C1A–C5B math)`.

### Task 3: The kit: the look's tokens, motion tiers and reduced motion (L3A, L4A)

**Files:**
- Create: `packages/web/src/kit/Look.ts`
- Modify: `packages/web/src/kit/Learn.ts` (turn, who, tx, pref, caret move to Look or take its tokens), `packages/web/src/kit/Glyph.ts`
- Test: `packages/web/src/kit/Look.test.ts`

**Interfaces:**
- Produces: `Global.rule(":root", …)` with `--lk-ui: 14px; --lk-ui-lh: 20px; --lk-read: 15px; --lk-read-lh: 24px; --lk-meta: 12px; --lk-meta-lh: 16px; --lk-row: 32px; --lk-tpad: 6px; --lk-indent: 16px; --lk-gap: 12px; --lk-pad: 28px; --lk-msg-r: 14px; --lk-sel; --lk-hover; --lk-chip; --lk-mine; --lk-in; --lk-out; --lk-big; --lk-word: 60ms; --ease-out: cubic-bezier(.2,.7,.2,1); --ease-in: cubic-bezier(.4,0,1,1); --motion-camera: 320ms; --motion-exit: 120ms; --ease-spring: <the canvas block's linear()>` and the phone overrides under `S.phone` (`--lk-read 16px; --lk-ui 15px; --lk-ui-lh 22px; --lk-row 44px; --lk-tpad 11px; --lk-pad 16px; --lk-meta 13px; --lk-meta-lh 18px`), values copied verbatim from the two `/* NEW */` blocks of `design/_kit/kb.css`. `--ease-exit` is not added: use `--ease-in` (look decision.md: one token).
- Keyframes (Pleat `keyframes`): `lkWord` (opacity 0→), `lkPulse`, `lkShimmer`, `cvxIn` (opacity 0, translateY 12px scale .98 →), `cvxFade`, `cvxFlash`, `cvxPing`, `cvxBlink`.
- Styles used by later tasks: outline (`ol, olHead, inq, lab, tree, row, rowSel, rowHover, dot, dotNone, dotToday, rel, tip, fold, foldChev, act, olFoot`), talk (`talk, log, me, ai, chip, chipLive, chipHot, caret, think, sys, jump, comp, compFocus, send, sendIdle, word`), each a port of the same-named `.lk-*` rule.
- A `reduced` condition: `When.reducedMotion`; every animated style carries its reduced variant (`animation: none` for pulse/shimmer, `transform: none` for travel; `lkWord` and `cvxFade` stay).
- Glyphs: send, stop, seq, panel (look block), minus, fit, map, keys, arrow, play, pause (canvas block): the same SVG paths.

- [ ] **Step 1: Failing test** `Look.test.ts`: render the sheet (as `packages/web` tests read Pleat's output today, e.g. `Style.ts`'s tests or `Pleat`'s `sheet`): it contains `--lk-read:15px`, `--motion-camera:320ms`, a `@media (prefers-reduced-motion: reduce)` block that sets `animation:none` on the pulse and shimmer classes, and no hex colour literal (regex `#[0-9a-f]{3,8}\b` over the generated CSS outside tokens).
- [ ] **Step 2: Run** `nix develop -c bun test packages/web/src/kit` → fail.
- [ ] **Step 3: Port** the rules. Keep each rule's comment naming its `.lk-*`/`.cvx` source.
- [ ] **Step 4: Run** → pass; `bun run typecheck` → green. **Commit** `web: the look's tokens, motion tiers and reduced motion (L3A, L4A)`.

### Task 4: The talk as a chat, streamed as keyed chunks (L2A, L3-D4, L3-D5)

**Files:**
- Create: `packages/web/src/learn/Talk.ts`, `Talk.test.ts`
- Modify: `Model.ts` (Turn), `Learn.ts` (Tutor/Text, Piece, keys), `Session.ts` (uses `talk` from Talk.ts)

**Interfaces:**
- Consumes: Task 3's talk styles and `send`/`stop` glyphs; Task 1's `TutorEvent.Piece.title`.
- Produces: `Turn.chunks: Array<{ at: number; text: string }>`; `talk(h, model, session): Html` (the column); `chunksOf(reply: string): [{at:0,text:reply}]` for a saved turn; `Model.below: boolean` (the owner scrolled up during a reply).

Rendering rules (from the 2A frames, `log_2a`/`composer` in the look's `build.py`):
- Owner turn: `.lk-me` bubble at the trailing edge, `max-width: 86%`, radius `14 14 4 14`. Tutor turn: full-width prose, `max-width: 64ch`. No "You"/"Tutor" labels on screen; each turn has `aria-label` "You" / "Tutor".
- Before the first word: `.lk-think` with the spark glyph and "Thinking…", a shimmer (none under reduced motion), `role="status"`.
- Streaming: chunk spans keyed `c-${at}`, each holding word spans (`/\S+\s*/g`) with `--i` = index; then the caret (`.lk-caret`, pulsing dot) as the last sibling.
- Chips: `<button>` keyed `chip-${id}`, `.lk-pc` with the kind glyph and `${kind} · ${title ?? gist.title}`; live (piece still drawing): outlined with a pulsing dot. Hover or focus a chip → `M.HoveredChip({ id })` outlines its piece on the canvas (`data-hot`) and, when it is off screen, glides to it (Task 9's glide; until then `FocusedPiece`).
- Proposed questions: a `.lk-sys` pill "Proposed for later: **text**".
- Composer: a card (`.lk-comp`) with the textarea (placeholder "Reply, or say what you think…"; phone "Ask…"), a footer hint ("Ctrl ↵ sends" idle; "Writing… Esc stops" while sending; phone: none / "Writing…"), and one round button that cross-fades Send ↔ Stop (blur 4 px, scale .6, `--lk-out`).
- The log is `role="log"`, `aria-live="polite"`, `aria-busy="true"` while sending, so a reply is announced once, when it ends.
- Scrolled up while a reply streams: a "New reply ↓" pill (`.lk-jump`); click scrolls to the end. The log sticks to the bottom otherwise.

- [ ] **Step 1: Failing tests** in `Talk.test.ts` (HtmlScene, as `Learn.test.ts`):
  - "a reply streams as keyed chunks": send `Text("Each ")`, `Text("multiply ")`, `Piece{…offset:14}`, `Text("adds noise.")`; the DOM has chunk spans `c-0`, `c-5`, `c-14` and the chip between `c-5` and `c-14`; after a further 300 one-word deltas the node for `c-0` is the same object (capture it before, compare with `toBe`).
  - "a saved turn renders as plain text with no word spans".
  - "Thinking shows before the first word, then goes".
  - "Send becomes Stop while sending; Esc stops; Ctrl+Enter sends; neither fires from another field".
  - "the chip names the piece by its title" (`Sequence · Bootstrapping, step by step`).
  - "the log is a polite live region, busy while sending".
- [ ] **Step 2: Run** → fail.
- [ ] **Step 3: Implement** `Talk.ts`; Model `Text` handler appends `{at: reply.length, text: delta}` and the delta to `reply`; `chunks` resets with the turn.
- [ ] **Step 4: Run** `nix develop -c bun test packages/web` → pass (update `Learn.test.ts`'s talk assertions only where the markup changed; keep their intent). **Commit** `web: the talk as a chat, streamed as keyed chunks (L2A)`.

### Task 5: The outline as a quiet tree (L1A, L3A)

**Files:**
- Modify: `packages/web/src/learn/Outline.ts`, `Outline.test.ts`, `Model.ts`, `Learn.ts`, `Session.ts` (the `O` key)

**Interfaces:**
- Consumes: Task 2's `branchHues`; Task 3's outline styles.
- Produces: `Model.hovered: string | null` (the row whose relation card shows), `M.HoveredQuestion({ id: string | null })`, `M.KeyedTree({ key: string })`.

Layout (the 1A frames, `outline_1a`): head ("Learn", a "+" icon button "New question"); the inquiry title (500, 15 px) with "N questions · N sessions · N pieces" under it; label "Questions"; the tree; a quiet action "Suggest the next session" (spark glyph; it is today's Propose, and the pending proposal shows under it as today's Next does); folds "Understandings N" and "Reading N" (Resources renamed), collapsed by default, chevron rotating over `--lk-in`; footer: "Continue session N" (primary, when an unended session exists, else "Start a session") and a "+" icon button "New session". Inside a session the footer is not shown.

Hover glide (L4A): one highlight element per tree, moved by `transform: translateY` over `--lk-in` to the hovered row (opacity only under reduced motion).

Rows: `role="treeitem"`, `aria-level`, one line clamped to two, indent `16px × depth` with a hairline guide, the dot (L3-D11), the piece count (meta, muted; none when 0). Chosen: `--lk-sel` wash, 2 px accent inline-start edge, weight 500. Hover: `--lk-hover`. No sub-lines.

Relation card (L3-D12): `.lk-tip` on the inverse surface, 248 px: the question, "Follows from: …", "Related to: …", "N pieces · <kinds> · <day>", and on the chosen row the "Related to…" select. Opens after 300 ms hover (a `Command` sleep, switch mode), at once on focus, or on the phone after a 500 ms press without a move; Esc closes.

Keyboard (`role="tree"`): ↑/↓ move focus between rows, → / ← go to the first child / parent, Enter chooses (pans the canvas, as `FocusedQuestion`), Home/End.

Phone: the canvas card under the inquiry title (as today), the tree, the folds, a full-width "Continue session N" footer.

- [ ] **Step 1: Failing tests** in `Outline.test.ts`: the tree has `role="tree"` with one `treeitem` per question at its `aria-level`; no row shows "part of"; the dot is hollow for a question with no pieces and ringed for one touched today; hovering a row for 300 ms (`Story` advancing the sleep) opens a card with "Follows from: Why can't ReLU run under FHE?"; focus opens it at once; ArrowDown moves focus to the next row; Enter sends `FocusedQuestion`; "Suggest the next session" sends `ClickedPropose`; Understandings is folded with its count; in a session there is no "Continue" footer; `O` toggles `outlined` in a session and not while typing.
- [ ] **Step 2: Run** → fail. **Step 3: Implement.** **Step 4: Run** `nix develop -c bun test packages/web` → pass.
- [ ] **Step 5: Commit** `web: the outline as a quiet tree (L1A)`.

### Task 6: Canvas rules: wheel, pinch, touch, keys and the dock (C1A, L3-D6)

**Files:**
- Create: `packages/web/src/learn/CanvasInput.ts`, `CanvasInput.test.ts`
- Modify: `Canvas.ts` (ground, dock), `CanvasUpdate.ts`, `Model.ts`
- Create (kit): `packages/web/src/kit/CanvasKit.ts` (the dock, `.tip`, `.zmenu`, `.keys`, `.cvx` focus ring)

**Interfaces:**
- Consumes: Task 2's `zoomAt`, `panBy`, `MIN_SCALE`, `MAX_SCALE`.
- Produces: `CanvasInput = Mount.makeStream("learn/CanvasInput", { args: {} }, (el: HTMLElement) => Stream<CanvasInputEvent>)`; messages `Wheeled { dx, dy, x, y, ctrl }`, `Pinched { factor, x, y }`, `KeyedCanvas { key, shift }`, `ClickedZoomTo { scale: number | "fit" | "selection" }`, `ToggledZoomMenu`, `ToggledKeys`, `DoubleClickedRegion { id }`; `Model.inputAt: number`, `Model.zoomMenu: boolean`, `Model.keysOpen: boolean`; a second pointer in `Model.drag` for a two-finger pinch (`pinch: { a, b, d0, scale0 } | null`).

Behaviour (C1A, the canvas decision.md):
- `wheel` on the ground, `{ passive: false }`, always `preventDefault`. `ctrlKey` (a trackpad pinch in Chromium/Firefox, or Ctrl+wheel) → zoom at the pointer by `exp(−deltaY × 0.01)` (1:1, no easing); otherwise pan by `(deltaX, deltaY)` (Shift+wheel with only deltaY pans sideways). `deltaMode` 1 (lines) × 16, 2 (pages) × the pane height. Coalesce to one message per animation frame (sum the deltas).
- Safari `gesturestart/gesturechange/gestureend`: `preventDefault`, zoom by the ratio of successive `scale`s at the gesture's client point.
- Touch: one pointer pans (today's drag), two pointers pinch about their midpoint (`touch-action: none` on the ground only).
- Keys while the ground has focus (`tabindex="0"`, `aria-roledescription="canvas"`, `aria-keyshortcuts="ArrowUp ArrowDown ArrowLeft ArrowRight + - 0 1 2 M"`): arrows pan 80 px (Shift: 400), `+`/`=` and `-` zoom ×1.25 at the centre, `0` → 100 %, `1` → fit all, `2` → fit the selected question's region, Space+drag pans over pieces.
- Double-click a region's head → fit that region.
- Every input above sets `inputAt = Date.now()` and `glide: null` (Task 9 reads them).
- Dock (`.dock`, bottom start, 16 px in; 32 px buttons, 40 px on the phone; one tab stop, arrows between buttons): − · the zoom level (a button opening a menu: Fit all `1`, Fit selection `2`, 50 %, 100 % `0`, 200 %) · + · Fit · Map (`M`, `aria-pressed`) · Keys (opens the keys panel). Each tooltip names its key, appears after 350 ms over `--motion-fast`, leaves over `--motion-exit`. The lens bar loses its zoom segment and Fit.

- [ ] **Step 1: Failing tests**:
  - `CanvasInput.test.ts` with a fake `EventTarget` element: a `wheel` with `ctrlKey` is `defaultPrevented` and yields one `Wheeled{ctrl:true}`; two wheels in one frame yield one message with summed deltas; `deltaMode` 1 multiplies by 16; a `gesturechange` is prevented and yields `Pinched` with the ratio; the listener was added with `passive: false`; unmount removes all listeners.
  - `Canvas.test.ts` (web) Story: `Wheeled{ctrl:true, dy:-100, x:100, y:100}` zooms at that point (cam equals `Canvas.zoomAt(…)`); `Wheeled{ctrl:false, dx:0, dy:50}` pans 50 screen px; `KeyedCanvas{key:"0"}` → scale 1; `KeyedCanvas{key:"1"}` → fitted; the dock's menu "200%" → scale 2; scale never leaves 0.1–3; each sets `inputAt`.
  - HtmlScene: the ground has `tabindex="0"`, `aria-roledescription="canvas"` and the mount `learn/CanvasInput`; the dock is a `toolbar` with the six buttons named "Zoom out", "Zoom level", "Zoom in", "Fit all", "Map", "Keys".
- [ ] **Step 2: Run** → fail. **Step 3: Implement.** **Step 4: Run** `nix develop -c bun test packages/web` → pass.
- [ ] **Step 5: Commit** `web: canvas rules: wheel, pinch, keys and the dock (C1A)`.

### Task 7: The map and the trail (C2A)

**Files:**
- Create: `packages/web/src/learn/Map.ts`, `Map.test.ts`
- Modify: `Canvas.ts`, `CanvasUpdate.ts`, `Model.ts`, `kit/CanvasKit.ts` (`.mmap`, `.mm-*`, `.trail`)

**Interfaces:**
- Consumes: Task 2's `trailAt`, `branchHues`; Task 6's `inputAt`.
- Produces: `minimap(h, model, world, pane)`; `trail(h, model, view, world)`; messages `PressedMap { x, y }` / `MovedMap { x, y }` (map pixels), `ToggledMap`; `Model.map: boolean` (default true), `Model.pings: ReadonlyArray<string>` (piece ids pinging, cleared after 3.3 s by a Command).

Map: 216 px wide (132 px on the phone, no header), bottom end corner 16 px in (12 on the phone); header "Map" + × ("Hide the map", `M`); an SVG with `viewBox="0 0 world.w world.h"`: each region a rect (`.mm-rg`, branch hue fill 30 % on surface, hue stroke), open regions dashed, each sheet a block (`.mm-pc`, today's darker `.now`), the view as a framed rect (`.mm-vp`) with the rest dimmed by an even-odd path. Press on the map → glide there (Task 9; until then set cam); drag → move live (sets `inputAt`). Pings: a ring on the piece's block, `cvxPing` × 3 (reduced motion: `cvxBlink`).

Trail: top start of the canvas, 12 px in: the question under the view's centre with its parents (`trailAt` at the cam point), steps as buttons with the branch-hue dot and "›" between, each at most 300 px, the last in ink; a click travels to that question (`FocusedQuestion`).

- [ ] **Step 1: Failing tests**: the map's SVG viewBox equals the world size; the view rect equals the visible world rect for a given cam and pane (exact numbers from a fixture); `PressedMap` at the map's centre centres the cam on the world's centre; `ToggledMap` hides it and the dock's Map button shows `aria-pressed="false"`; the trail for a cam centred on A1's region reads root › A › A1 and clicking "A" sends `FocusedQuestion{id:"A"}`; a phone viewport draws the map 132 px wide with no header.
- [ ] **Step 2–4:** run (fail), implement, run (pass).
- [ ] **Step 5: Commit** `web: the map and the trail (C2A)`.

### Task 8: Three levels of detail and a hue per branch (C3A, C5B)

**Files:**
- Modify: `packages/web/src/learn/Canvas.ts`, `Pieces.ts` (sheet gets `.pc-sum` and `.pc-t`), `Outline.ts` (dot hue), `kit/CanvasKit.ts` (levels and hues), `kit/Learn.ts` (region tint)
- Test: `packages/web/src/learn/Canvas.test.ts`, `Pieces.test.ts`

**Interfaces:**
- Consumes: Task 1's `PieceRow.title/summary`, `Components.gistOf`; Task 2's `levelOf`, `branchHues`.
- Produces: the ground's `data-level` and `style="--inv:<1/scale>"`; each region and sheet a hue class `h-1 … h-5` (slot → `--data-3, -7, -5, -4, -2`); the sheet's `.pc-sum` (kind, title, gist) and the picture's `.pc-t` title strip.

Rules, ported from the canvas block's "levels of detail" and "question hues" rules (`data-lod="three"` is the only mode, so drop the `data-lod` selectors):
- near: today's sheets.
- mid: text sheets hide their drawing (`visibility: hidden`, keeping size) and show `.pc-sum`: kind 12 px, title 16 px/500, gist 14 px, all `× var(--inv)` so they keep their size on screen. Figures and diagrams stay drawn, with a title strip (14 px × inv) over them.
- far: sheets are blocks tinted 26 % of their hue; region heads become a centred plate (14 px × inv, up to three lines); sub-regions' heads hide; link labels hide.
- Region and inquiry titles keep their screen size at mid and far (`min(var(--size-read) × inv, 34px)`; the inquiry title `--size-h1 × min(inv, …)` as the canvas block's `--inv1`).
- Levels switch at once (no transition): the camera's movement is the transition.
- Hues: regions tint 9 % of their hue on `--surface` (nested 16 %, open 4 %), edge 45 % into `--hairline`; the region's question glyph, the trail dot, the map and the outline dot take the full hue. Text never takes a hue.

- [ ] **Step 1: Failing tests**: at scale 0.6 the ground has `data-level="mid"` and `--inv:1.667`; a text sheet shows "Bootstrapping, step by step" and its summary; a round-2 piece with no title shows `gistOf`'s; a Figure sheet's drawing stays visible at mid; at 0.3 `data-level="far"` and region heads are plates; region A and A1 carry `h-1`, B `h-2`; the root's pieces carry no hue class; the outline's dot for A1 has class `h-1`.
- [ ] **Step 2–4:** run (fail), implement, run (pass).
- [ ] **Step 5: Commit** `web: three levels of detail and a hue per branch (C3A, C5B)`.

### Task 9: Motion: the camera glides and follows gently (C4A, L4A)

**Files:**
- Modify: `packages/web/src/learn/Model.ts`, `CanvasUpdate.ts`, `Canvas.ts`, `Learn.ts` (subscriptions), `Pieces.ts` (arrival), `kit/CanvasKit.ts` (`.ech` signposts, `.rg.flash`)
- Test: `packages/web/src/learn/Motion.test.ts`

**Interfaces:**
- Consumes: Task 2's `springAt`, `settled`, `farTrip`; Tasks 6–7's `inputAt`, `pings`, map press.
- Produces: `Model.glide: { from: Cam; to: Cam; t: number; then: Cam | null } | null`; `Model.reduced: boolean` (from `HtmlSubscription.onMediaQuery("(prefers-reduced-motion: reduce)")`); `Model.signposts: ReadonlyArray<string>` (piece ids off screen, newest last); `Model.flash: string | null` (a region glowing once); `Frame { delta }`, `ReducedMotion { on }`, `ClickedSignpost { id }`; `glideTo(model, to: Cam): Pick<Model, "glide" | "cam">` — under `reduced`, `{ glide: null, cam: to }`.

Behaviour (C4A):
- Every camera move the app makes (FocusedQuestion, FocusedPiece, a chip, the trail, the map press, Fit, the dock's zoom buttons, signposts, replay steps off screen) goes through `glideTo`. Owner gestures (drag, wheel, pinch, keys, map drag) set the cam directly and `glide: null`.
- `Frame { delta }` (`onAnimationFrame` while `glide !== null`): `t += min(delta, 100)`; cam = `springAt(from, to, t)`; when `settled`, cam = to and `glide = then === null ? null : { from: to, to: then, t: 0, then: null }`.
- A far trip (`farTrip` non-null) glides to the framing view first, then on to the target (`then`).
- A tutor piece arrives (`arrive`): if `Date.now() − inputAt ≥ 10_000` and the piece is not in view, glide to it; otherwise, when it is off screen, add a signpost (and a map ping). Signposts are pills on the canvas edge in the piece's direction (`.ech.new`, an accent dot, the question's title, an arrow glyph rotated toward it); click → glide there and drop it; it also drops once the piece comes into view.
- A piece arriving fades up 12 px into place over `--motion-slow` with `--ease-spring` (`cvxIn`); its region turns from dashed to solid. Reduced motion: fade only.
- Going to a question: glide, then its region's edge glows once (`cvxFlash`, 1.4 s; reduced motion: the same, it is colour only).
- Replay: each step glides only when the piece is off screen.
- Reduced motion: `glideTo` cuts; no `cvxIn` travel; pings blink.
- The world's `transition: transform` is removed.

- [ ] **Step 1: Failing tests** (`Motion.test.ts`, Story with frames):
  - "FocusedQuestion glides over about 320 ms": after `Frame{16}`×20 the cam is within 5 % of the region's centre; after 60 frames it equals it.
  - "a press during a glide stops it where it is": glide, 5 frames, `PressedGround` → `glide` null, cam unchanged by the press.
  - "a piece follows only after 10 s of no input": `inputAt = Date.now() − 3_000`, Piece off screen → cam unchanged, a signpost and a ping; `inputAt = Date.now() − 11_000` → a glide toward it.
  - "a far trip zooms out first": a target four panes away → the first glide's `to.scale` < the start scale and `then` is the target.
  - "reduced motion cuts": `ReducedMotion{on:true}` then FocusedQuestion → cam is the target at once, `glide` null.
  - "clicking a signpost glides there and drops it".
- [ ] **Step 2–4:** run (fail), implement, run (pass).
- [ ] **Step 5: Commit** `web: the camera glides and follows gently (C4A)`.

### Task 10: Demo, screens against the frames, packaging, rulings

**Files:**
- Modify: `scripts/learn-demo.ts` (as needed), `docs/learn-rulings.md` ("Round 3"), `README.md` (Learn keys, if listed), `bun.nix` (only if the lockfile changed: it must not)

- [ ] **Step 1: Suite.** `nix develop -c bun test` and `nix develop -c bun run typecheck` → green; note the test count.
- [ ] **Step 2: Demo server.** `bun run scripts/learn-demo.ts <emptytmpdir>` then `KB_DATA=<dir> PORT=5183 bun packages/learn/server/main.ts`. In a browser at 1440×900 and 390×844, compare with the frames: the look page's 1A Inquiry/Hover/Keyboard/Phone, 2A Streaming/Before the first word/Hover a chip/Phone, 3A, 4A Reduced motion; the canvas page's 1A, 2A, 3A (near/mid/far), 4A (a new piece arrives, …while you read elsewhere, Go to, Replay, Reduce motion), 5B. Write each difference down.
- [ ] **Step 3: Ctrl+wheel check.** On the canvas: dispatch `new WheelEvent("wheel", { ctrlKey: true, deltaY: -100, cancelable: true, bubbles: true })` on the ground and on a sheet's drawing → `defaultPrevented === true`, the canvas scale changed, `window.visualViewport.scale === 1`; with real input (if the browser allows), Ctrl+scroll over the canvas leaves the page's zoom at 100 %. Over the talk column a plain wheel scrolls the talk.
- [ ] **Step 4: Nix.** `nix build .#kb .#kb-web .#kb-learn` → all succeed.
- [ ] **Step 5: Rulings.** Add "Round 3 (the look and the canvas)" to `docs/learn-rulings.md`: process rulings and rulings beyond `L3-Dn`, same form as round 2.
- [ ] **Step 6: Commit** `learn: round 3 demo, rulings`; push `ux3`; open the PR to `main` with the screen differences and the test count.
