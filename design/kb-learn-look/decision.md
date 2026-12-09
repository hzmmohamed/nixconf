# kb Learn, the look (round 3): decision (2026-12-09)

Reference page: `design/kb-learn-look/kb-learn-look.html` (built by `build.py`; climb log
`climb.md`). Picked by the owner on 2026-12-09: `1A 2A 3A 4A`, every recommended option.
Sibling round (the canvas itself): `design/kb-learn-canvas/decision.md`.

## Decisions

1. **1A Quiet tree.** The outline column shows one line per question (titles may wrap to
   two), with a dot that says whether the question has pieces (filled), none yet (hollow) or
   was touched today (accent). Relations (follows from, related to) leave the row and show in
   a card on hover (after 300 ms) or at once on keyboard focus; on the phone, a long-press.
   Notes and reading fold under counted folds; "Next" is a quiet action in the column's
   footer, not a card above the tree. Inside a session the outline does not offer "Continue
   session N". The outline is an ARIA tree: arrows move, Enter pans the canvas.
   - *Rejected:* 1B One list at a time (notes and reading hide behind tabs and get
     forgotten), 1C Today first (the Today card repeats the bar and the canvas: more words).
2. **2A Chat.** The owner's turns are bubbles at the trailing edge; the tutor's are full-width
   prose; pieces are inline accent chips at the sentence that placed them. Words fade in where
   they land and nothing already on screen moves. Before the first word, a one-line shimmer
   ("Thinking…"); while streaming, a pulsing dot after the last chunk; a live chip is outlined
   with a dot until its piece lands. Hovering or focusing a chip outlines its piece on the
   canvas and pans to it when off screen. Scrolled up during a reply: a "New reply ↓" pill
   instead of a jump. The composer is a card with Send inside; Send and Stop cross-fade.
   The log is an ARIA log; a turn is announced once, when it ends.
   - *Rejected:* 2B Transcript (margin glyphs are hard to tie to their sentence), 2C Turn cards
     (boxes in boxes; the tray repeats what the canvas shows).
3. **3A Calm paper.** Reading type 15/24 (16 on the phone), UI 14/20, meta 12/16, 32 px rows
   (44 on the phone), a 16 px indent. Few rules, one ink plus the accent, two text colours.
   Selection is an 11 % accent wash with a 2 px accent edge, not a black plate (buttons keep
   their plates).
   - *Rejected:* 3B Dense tool (13 px text and rules on every row: the complaint, smaller),
     3C Kind colours (seven hues compete with the canvas and break kb's one-ink rule).
4. **4A Quiet tiers.** kb's own `--motion-fast/base/slow` (90/170/210 ms); the bigger the
   thing, the slower; exits one tier quicker than entrances; only opacity and transform
   animate; ease-out in, ease-in out; nothing bounces. One hover highlight glides between
   rows. Reduced motion keeps fades and drops movement, the shimmer and the pulsing dots.
   - *Rejected:* 4B Still (a reply lands as jumps; nothing says where a piece went), 4C
     Expressive (320–420 ms springs feel slow by the tenth reply).

## For engineering (from the page's appendix)

- **Streaming as keyed chunks.** `packages/learn` `Session.ts` re-splices the whole reply
  string on every delta, which would restart a per-word fade. Keep a reply as a list of chunks
  keyed by offset; append each delta as a new span whose CSS animation runs once on insert.
  Chips are spliced in at their anchor and never re-created. The caret is a sibling after the
  last chunk.
- The relation card is the kit's Tooltip; folds are the kit's Collapsible; the hover glide is
  one absolutely placed element per list, moved by transform.
- Entering a session: a view transition named for the outline and the talk column (the
  renderer skips it under reduced motion).
- Keyboard: Ctrl+Enter sends, Esc stops, O toggles the outline; 2 px focus ring (`--focus`)
  with a 2 px offset on every control; the composer shows its ring on the card.
- effectcn has no licence: patterns only (Tooltip/Collapsible/Scroll Area anatomy,
  `data-starting-style`/`data-ending-style`, tooltip fade + scale 0.95 at 150 ms), no code.
  Fluid Functionalism (MIT): patterns only, no dependency on the Effect UI port.

## Tokens to add to kb (all NEW; no new colours)

From the `/* NEW: kb-learn-look */` block of `design/_kit/kb.css`, for
`packages/web/src/kit`:

- Type and density: `--lk-ui` 14/20, `--lk-read` 15/24, `--lk-meta` 12/16, `--lk-row` 32 px,
  `--lk-tpad` 6 px, `--lk-indent` 16 px, `--lk-gap` 12 px, `--lk-pad` 28 px, `--lk-msg-r` 14 px;
  phone: read 16, ui 15/22, meta 13/18, row 44, pad 16.
- Washes: `--lk-sel` (accent 11 % on `--surface-container-low`), `--lk-hover` (ink 6 %),
  `--lk-chip` (accent 10 % on `--surface-container-low`), `--lk-mine` (`--surface-container`).
- Motion: `--lk-in` = `--motion-base`, `--lk-out` = `--motion-fast`, `--lk-big` =
  `--motion-slow`, `--lk-word` 60 ms; `--ease-out` `cubic-bezier(.2,.7,.2,1)`, `--ease-in`
  `cubic-bezier(.4,0,1,1)`. (`--ease-spring` belonged to 4C: not added.)
- Components: outline `.lk-ol .lk-row .lk-dot .lk-tip .lk-fold .lk-act`; talk `.lk-talk .lk-log
  .lk-me .lk-ai .lk-pc .lk-caret .lk-think .lk-sys .lk-jump .lk-comp .lk-send`; keyframes
  `lk-word lk-pulse lk-shimmer`; a `prefers-reduced-motion` block.
- Glyphs: send, stop, sequence, panel.

## Open

- kb-web keeps its black selection plates until it follows 3A; whether it should is a later
  call (kb-web's own page).
- The fonts are not embedded in the mockups (IBM Plex Sans named first); the app loads Plex.
- The phone long-press for relations is drawn but not tested on a device.
