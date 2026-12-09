# kb-learn-canvas: the climb (2026-12-09)

How the canvas mockups in `kb-learn-canvas.html` were iterated. Each round: render every
changed frame at 1440 × 900 and 390 × 844 (headless Chromium on file://), run the
interaction checks, score, fix the weakest, repeat. Stop after two rounds with no gain.

## Rubric (1–5 each, 30 max)

| Key | Criterion | 5 means |
|---|---|---|
| L | Legibility | Text that shows is ≥ 12 px on screen at every zoom; AA contrast; no overlaps |
| W | Where am I | Position in the whole inquiry and what is off screen, at a glance, at rest |
| D | Direct manipulation | Pinch, scroll, drag and the map move the view 1:1, captured by the canvas, never the page |
| A | Accessibility | Keyboard zoom, move and fit; visible focus; Tab follows pieces; reduced motion; AA |
| Ae | Aesthetics | Calm, coherent with kb's paper and ink; colour helps, never shouts |
| M | Motion | Springs, interruptible, sized to the mover; arrivals legible; reduced motion honoured |

Each variant is drawn on the recommended answers to the other decisions, so a variant's
score differs from the recommended set (1A 2A 3A 4A 5B) only in what its decision changes.

## Scores per round (total /30)

| Variant | R1 | R2 | R3 | R4 | R5 | R6 |
|---|---|---|---|---|---|---|
| Now (today) | 8 | 8 | 8 | 8 | 8 | 8 |
| **Recommended set (1A 2A 3A 4A 5B)** | 18 | 22 | 24 | 25 | 25 | 25 |
| 1B Map rules | 17 | 21 | 23 | 23 | 23 | 23 |
| 1C Zoom stops | 17 | 21 | 23 | 23 | 23 | 23 |
| 2B Map on the move | 17 | 21 | 23 | 24 | 24 | 24 |
| 2C Signposts | 16 | 20 | 22 | 23 | 23 | 23 |
| 3B Readable labels | 17 | 19 | 21 | 22 | 22 | 22 |
| 3C Cards at a distance | 18 | 21 | 23 | 24 | 24 | 24 |
| 4B View stays put | 18 | 21 | 23 | 24 | 24 | 24 |
| 4C Always follow | 17 | 20 | 22 | 23 | 23 | 23 |
| 5A Paper only | 17 | 21 | 22 | 23 | 23 | 23 |
| 5C Hue marks only | 18 | 21 | 23 | 24 | 24 | 24 |

Recommended set by criterion:

| Round | L | W | D | A | Ae | M |
|---|---|---|---|---|---|---|
| Now | 1 | 1 | 1 | 1 | 2 | 2 |
| R1 | 2 | 4 | 4 | 3 | 2 | 3 |
| R2 | 4 | 4 | 4 | 3 | 3 | 4 |
| R3 | 4 | 4 | 4 | 4 | 4 | 4 |
| R4 | 4 | 4 | 5 | 4 | 4 | 4 |
| R5 | 4 | 4 | 5 | 4 | 4 | 4 |
| R6 | 4 | 4 | 5 | 4 | 4 | 4 |

## What each round found and changed

**R1, first draft.** Canvas engine, dock, map, trail, signposts, three levels, motion, hues.
Found: the canvas had no height (blank frames); at the fitted 51% the question titles,
scaled 2×, wrapped into the sheets below them and the inquiry's title ran into the first
sheet; picture labels floated over area heads; the phone's whole-inquiry view was a pile of
clipped words. Weakest: L 2, Ae 2.

**R2, levels of detail rewritten.** Midway, an area's title is one line in its head band
(ellipsis, count hidden); far out, a centred plate. Pictures keep their drawing under a
title strip instead of a floating label. The inquiry's title grows upward from its baseline.
Old sheets fade to 80% instead of 50% once zoomed out (the gists must stay readable). The
phone opens on the latest session's question at 70%, not the whole inquiry at 17%.
Interaction checks written (17: wheel with and without Ctrl, keys, map, arrivals, replay,
stops, signposts, follow, levels). Under headless virtual time the glide stalled: the spring
was integrated per frame, so it was rewritten in closed form (it now keeps time whatever the
frame rate). L 2 → 4, Ae 2 → 3, M 3 → 4.

**R3, the weak variants made honest, phone far view fixed.** 3B's sheet heads, counter-scaled
above each sheet, collided with area heads: 3B now keeps only the titles' size (its real
proposal, cheaper and visibly weaker midway). Far-out plates sit above the blocks (z-order),
clamp to 2 lines at 12 px on the phone and to the area's height. Signposts stay clear of the
trail, dock and map. The map's sheets are lighter so areas read first. Contrast computed for
every new surface in both themes: text on tinted areas ≥ 4.66:1, glyphs on areas ≥ 3.64:1,
text on far-out blocks ≥ 6.97:1 (AA). The demo bar moved out of each state (once per view).
A 3 → 4, Ae 3 → 4.

**R4, manipulation detail.** A mouse wheel notch with Ctrl now zooms one 20% step instead of
×1.8; trackpad pinch still follows its deltas. The map names each question on hover. The
keys panel and the zoom menu checked rendered. D 4 → 5.

**R5, sweep of the remaining frames** (phone 1C, 2A, Now; 5C; 2B at rest). Only polish: the
phone's trail no longer repeats the inquiry's title that its top bar shows. No score change.

**R6, Compare and Decide at 390 and 1440.** Strips, matrices and the answer line render; no
defects. No score change. Two rounds without gain: stop.

## Left as known limits

- W stays 4: the map has no labels at 216 px; a question is named by hover, the trail and the
  outline. Labels on the map were tried mentally and rejected (8 px text).
- L stays 4: picture-only sheets (figures, diagrams) are tiny midway by design; their title
  strip carries the meaning.
- The fitted view leaves bands above and below: the example inquiry is twice as wide as tall.
- Not run: the real app (bun and the demo data would be a download on a metered link); "Now"
  is drawn from today's code (packages/web/src/learn/Canvas.ts, CanvasUpdate.ts and
  packages/learn/src/Canvas.ts at kb main 8e1a164). The repo's design-contrast check covers
  the theme palettes, which this round does not change; the new surfaces' contrast was
  computed directly from design/tokens/kb/tokens.json.
