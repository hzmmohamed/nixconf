# kb Learn, the canvas (round 3): decision (2026-12-09)

Reference page: `design/kb-learn-canvas/kb-learn-canvas.html` (built by `build.py`; the
frames' interactions are `canvas.js`; climb log `climb.md`). Picked by the owner on
2026-12-09: `1A 2A 3A 4A 5B`, every recommended option. Sibling round (outline, talk, look,
motion): `design/kb-learn-look/decision.md`.

## Decisions

1. **1A Canvas rules.** As in Figma and whiteboards. Trackpad: two-finger scroll moves, pinch
   zooms at the fingers. Mouse: the wheel moves, Ctrl+wheel zooms at the pointer. Touch: one
   finger moves, two pinch. Every wheel, pinch and touch inside the canvas is captured
   (`preventDefault`): the page never scrolls or zooms from it; outside the canvas the page
   behaves as usual. Zoom 10–300 %, pinch 1:1 with no easing. A dock at the bottom start
   corner: −, the zoom level (menu: Fit all, Fit selection, 50, 100, 200 %), +, Fit, the map,
   keys; each tooltip names its key. Keys once the canvas has focus: arrows move (Shift:
   further), + and − zoom, 0 = 100 %, 1 = fit all, 2 = fit the selection, Space+drag moves
   over pieces, Tab walks the pieces and the view follows. Double-click an area to fit it.
   - *Rejected:* 1B Map rules (on a trackpad two-finger scroll zooms; moving sideways needs
     Shift or a drag), 1C Zoom stops (a scroll jumps a whole level; nothing in between).
2. **2A Map and trail.** A 216 × 140 map in the bottom end corner (132 px on the phone, no
   header): each question's area in its hue, each sheet a block, today's darker; the view a
   framed part, the rest dimmed. Click to glide there, drag to move live; M or its × hides it,
   the dock's map button brings it back. A trail at the top names the question under the
   view's centre with its parents; each step travels there. A new piece off screen pings on
   the map.
   - *Rejected:* 2B Map on the move (nothing to glance at while at rest), 2C Signposts (names
     directions, not distance or shape; crowds as an inquiry grows).
3. **3A Three levels.** Near (≥ 85 %): whole sheets. Mid (40–85 %): a text sheet shows its
   kind, title and one-line gist at 16 and 14 px on screen; figures and diagrams stay as
   pictures under a title strip. Far (< 40 %): sheets become blocks in their branch's hue,
   only questions written, in large type on a plate. Question titles and the inquiry title keep
   their size on screen at every zoom. Levels switch at once; the camera's movement is the
   transition. **Needs a model change:** every tutor piece carries a `title` and a one-line
   `summary` (gist).
   - *Rejected:* 3B Readable labels (sheets are grey texture between 40 and 85 %), 3C Cards at
     a distance (pictures turn into text; one abrupt switch at 60 %).
4. **4A Follow gently.** The camera is one critically damped spring (320 ms, `--motion-camera`)
   on centre and log scale, interrupted by any input; far trips zoom out, travel, zoom in. A new
   piece fades up 12 px into place (210 ms); its area turns from dashed to solid. If the owner
   moved the canvas in the last 10 s, the view stays put and a signpost on the edge plus a map
   ping say where the piece landed (click to go). Going to a question (outline or trail):
   glide, then its area's edge glows once. Replay: pieces fill in, the view gliding only when
   a piece is off screen. Reduced motion: the view cuts instead of gliding; pieces and glows
   only fade.
   - *Rejected:* 4B View stays put (you chase each piece by hand), 4C Always follow (pulls the
     view away mid-read).
5. **5B A hue per branch.** Each top-level question and its sub-questions share one chart hue
   (`--data-3, -7, -5, -4, -2` in that order, cycling). Areas tint 9 % (nested 16 %, open 4 %)
   with a 45 % edge; the question glyph, the map, the trail dot and the outline's glyph carry
   the full hue. Hues never mean status and text never takes them: all text stays ink on paper.
   - *Rejected:* 5A Paper only (map and far view are grey blocks told apart only by
     position), 5C Hue marks only (too small to find an area by colour on the canvas).

## For engineering (from the page's appendix)

- Wheel: `addEventListener("wheel", …, { passive: false })` and `preventDefault` inside the
  canvas. Chromium and Firefox send a trackpad pinch as wheel with `ctrlKey`; Safari sends
  `gesturestart/gesturechange` (prevent and handle both). `deltaMode` lines → px (× 16).
- Zoom at a point keeps that world point under the pointer: new centre = point − (point −
  centre) × old ÷ new scale.
- Touch: pointer events with capture; two pointers pinch about their midpoint;
  `touch-action: none` on the canvas only.
- Camera: centre and scale in the model (as today); the glide is a critically damped spring
  per axis on centre and log scale, ω = 4.74 ÷ 0.32 s.
- Levels: a `data-level` attribute from the scale, and `--inv = 1 ÷ scale` for text that keeps
  its screen size.
- Map: an SVG in world coordinates (viewBox = world); the view frame and dim path redrawn per
  camera change.
- Accessibility: the canvas is a focusable region (`aria-roledescription="canvas"`,
  `aria-keyshortcuts`); pieces are focusable in reading order and focusing one brings it into
  view; zoom changes and arrivals go to a polite live region; the dock is a kit Toolbar.
- effectcn has no licence: behaviour of the kit's Toolbar/Tooltip/Menu/Toggle only, no code.
  Fluid Functionalism (MIT): patterns only, no dependency on the Effect UI port.

## Tokens to add to kb (all NEW; no new colours)

From the `/* NEW: kb-learn-canvas */` block of `design/_kit/kb.css`, for
`packages/web/src/kit`:

- Motion: `--motion-camera` 320 ms, `--motion-exit` 120 ms; `--ease-spring` (a critically
  damped spring as a CSS `linear()` curve, no overshoot); `--ease-exit`
  `cubic-bezier(.4,0,1,1)` (the same curve as the look round's `--ease-in`: one token in kb).
- Sizes: `--map-w` 216 px (132 on the phone); dock buttons 32 px (40 on the phone).
- Components: `.cvx` (the capturing canvas), `.dock .db .tip .zmenu`, `.mmap .mm-*`, `.trail`,
  `.ech` (signposts), `.rcap` (replay caption), `.keys`, `.pc-sum .pc-t` (a sheet's gist), the
  level-of-detail rules (`data-lod` × `data-level`, `--inv`), question hues `.h-a … .h-e`;
  keyframes `cvx-in cvx-fade cvx-flash cvx-ping cvx-blink`.
- Glyphs: minus, fit, map, keys, arrow, play, pause.

## Open

- The look round's rejected 4C also named a `--ease-spring` (with overshoot) under `.app.lk`;
  kb takes only this round's critically damped one.
- Safari's `gesture*` events are drawn from the spec, not tested on a Mac.
- Hue order past five top-level questions cycles; whether a sixth branch should repeat a hue
  or go grey is left to the build (cycling chosen for now).
