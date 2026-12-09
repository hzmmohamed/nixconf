# kb learning, the inquiry canvas: decision (2026-12-09)

Reference page: `design/kb-learn/kb-learn.html` (round 1, built by `build.py`).
Picked by the owner: `1A 2A 3A 4A 5A`. Design:
`docs/superpowers/specs/2026-12-09-kb-learning-canvas-design.md`.

## Decisions

1. **1A Areas.** Each question is a tinted area on the canvas; sub-questions
   nest as areas inside it, so which piece explains which question reads at any
   depth.
   - *Rejected:* 1B Lanes (one level of nesting; wide pieces squeezed), 1C
     Clusters (no frames; neighbouring questions' pieces run together).
2. **2A Session lens.** The latest session in full ink, older pieces faded;
   picking a session brings it forward, replay steps through it in place with
   later pieces as dashed outlines and the tutor line that made each step.
   - *Rejected:* 2B Scrubber (finding a moment by dragging), 2C Dates only
     (newest pieces found only by reading tags).
3. **3A Side talk.** Canvas on the left, the streamed reply in a column on the
   right; a chip at the sentence that made a piece, which draws into its area
   behind a dashed edge; at the end the talk column becomes the Understanding
   editor. Phone: drawn in the page.
   - *Rejected:* Now (slice 1's popping board), 3B Dock (replies cut to two
     lines), 3C On the canvas (talk piles up on the canvas).
4. **4A Sheets.** Each piece is a paper sheet with a head line naming its kind
   and session: something to grab, select and date, matching kb's sheets
   elsewhere. Covers the level-1 and level-2 component sheet.
   - *Rejected:* 4B Bare ink (a piece's edges show only on hover).
5. **5A Outline.** A column beside the canvas: the question tree (a click pans
   to its area), then Next, Plan, Resources and Understandings. Phone: drawn in
   the page.
   - *Rejected:* 5B Drawer (one list at a time over the canvas), 5C Below (lists
     out of sight while the canvas is in use).

## Tokens to add to the app

The "learn" section of `design/_kit/kb.css` (canvas and component styles, all
NEW, no new colours).

## Open

- `design/kb-web/kb-web.html` no longer matches the kit under `check.py`, since
  the kit gained the learn section; rebuild it at its next edit.
- Next: the build plan for round 2 (model changes, component trees on sheets,
  region layout, session lens, streamed side talk, outline column).
