# kb Learn, the look: climb log (2026-12-09)

Page: `design/kb-learn-look/kb-learn-look.html` (built by `build.py`). Each round rendered every
changed frame at real size (desktop 1440×900, phone 390×844, motion tiles 1440×640) in headless
Chromium on `file://`, then scored it against the rubric below. "Now" is the running app at
kb 8e1a164 on demo data (`scripts/learn-demo.ts`, port 5182, temp data dir).

## Rubric (fixed before round 1; 1–5 each, 30 max)

| | Criterion | 5 means |
|---|---|---|
| L | Legibility | reading text ≥ 15 px (16 on the phone), 45–75 characters a line, AA contrast on every pair, few words on screen for the job (outline words counted by `build.py`, `words.txt`) |
| S | Scannability and hierarchy | one focal point; the eye finds the next step and the chosen item without reading |
| A | Accessibility | keyboard path and focus ring drawn, reduced motion defined, AA contrast (`contrast.py`), no meaning by colour alone, live regions sane |
| E | Aesthetics | calm, one ink, rhythm in spacing, no boxes in boxes, works in dark |
| M | Motion quality | every change visible within 400 ms, tiers by size, nothing bounces or blocks, reduced motion keeps fades |
| C | Consistency with kb-web | the same kit, plates, type and glyphs as the rest of kb |

For variants of decisions 1–3, M scores the motion that variant's component would carry under 4A.

## Measurements

| | Now | 1A | 1B | 1C |
|---|---|---|---|---|
| Words in the outline column | 164 | 49 | 63 | 79 |
| Lines a question takes | 2–4 | 1–2 | 2–3 | 1–2 |

The talk's reading line is about 51 characters at 15 px in the 440 px column (48 at 16 px). The contrast table
covers 15 token pairs in light and dark mode (Appendix): 14 of 15 passed in round 1, and all 15 from round 2.

## Scores per round

| | Now | R1 | R2 | R3 | R4 | R5 | R6 |
|---|---|---|---|---|---|---|---|
| 1A Quiet tree | 16 | 22 | 24 | 24 | **25** | – | 25 (test reverted) |
| 1B One list | | 20 | 21 | 21 | 21 | | |
| 1C Today first | | 18 | 19 | 19 | 19 | | |
| 2A Chat | 16 | 21 | 23 | 24 | **25** | 25 (test reverted) | |
| 2B Transcript | | 20 | 20 | 21 | 21 | | |
| 2C Turn cards | | 19 | 19 | 20 | 20 | | |
| 3A Calm paper | 16 | 21 | 23 | **24** | 24 | | |
| 3B Dense tool | | 19 | 22 | 22 | 22 | | |
| 3C Kind colours | | 17 | 18 | 19 | 19 | | |
| 4A Quiet tiers | 14 | 24 | 24 | 24 | **26** | | |
| 4B Still | | 22 | 22 | 22 | 22 | | |
| 4C Expressive | | 21 | 21 | 21 | 22 | | |

Final scores by criterion (L S A E M C):

- 1A: 5 4 4 5 3 4
- 2A: 4 4 4 5 5 3
- 3A: 5 5 4 4 3 3
- 4A: 4 4 5 5 5 3
- Now, outline: 2 2 3 2 2 5
- Now, talk: 3 2 2 2 2 5

Now gets 5 on consistency because it *is* kb-web's kit. What drags it down is everything else.

## What changed each round

**R1, first draft.** The four decisions with three variants each, on the new kit block (`/* NEW: kb-learn-look */`).

Weakest points:
- 2A's Stop button showed no icon (A2).
- No frame showed a keyboard focus (A3 everywhere).
- 1A clipped questions to one line, so the key text was cut.
- 3B was barely different from 3A.
- The phone canvas crop was wrong, and the phone footer floated.
- 1C's relations were glyphs alone (A2).
- In 3C, colour carried meaning alone (A2).

**R2.**
- Fixed the Stop and Send icons and gave them titles.
- Added a Keyboard state to 1A: a focus ring and the relation card opened by focus.
- Titles may now take two lines (the dot and count align to the first line).
- The chip hover was 4.0:1 in light mode. It now keeps its wash and adds an ink edge.
- 3B now keeps rules on every row and labelled turns, as kb-web does.
- Fixed the phone canvas crop, pinned the phone footer, and hid the keyboard hint on the phone.
- Gains: 1A +2, 2A +2, 3A +2, 3B +3.

**R3.**
- The outline inside a session no longer offers "Continue session 2".
- The phone, 2B and 2C logs show real history.
- Added a Dark state to the look decision, checked in both modes.
- Gains: 2A, 3A, 2B, 2C, 3C +1 each.

**R4.**
- Found two bugs on the motion tiles:
  - The Send arrow took the kit's link colour, because of a class clash on `.a`.
  - The shimmer hid its own glyph, because a selector caught the glyph's span.
- Replaced 1A's vague "More" label with a quiet "Suggest the next session" action.
- A parallel screenshot run had collided on a debugging port and mixed two frames up. Ports are now unique and R4 was re-shot one frame at a time.
- Gains: 1A +1, 2A +1, 4A +2, 4C +1.

**R5, a test, no gain.** The talk at 16/26 instead of 15/24:
- the line goes from about 51 to about 48 characters, both inside 45–75;
- about one turn less of context fits on screen.

Reverted.

**R6, a test, no gain.** A relation sub-line on 1A's chosen row only:
- the column goes from 55 to 61 words;
- the row jumps in height each time the selection changes, which is layout shift (Fluid Functionalism's own rule).

Reverted. Two rounds without gain, so the climb stops.
