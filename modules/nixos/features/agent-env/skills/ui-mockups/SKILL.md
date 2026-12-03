---
name: ui-mockups
description: Use before writing UI code for a new screen, flow or app, for a UI redesign, or when the user asks for mockups, layout options, design directions or "show me first". Also use when revising an existing design/<feature> review page or presenting design options for a decision.
metadata:
  version: 2.0.0
---

# UI mockups before UI code

The user decides a design by looking at it. A review page is a **decision
tool**: it exists so the owner can take each open decision in minutes,
often from a phone. It is drawn with the app's real design system, opens
on the decisions, and keeps everything else one tap away.

Until the user picks, write no app code for that UI. Skip the skill for
small tweaks (a label, a colour, one control) unless asked.

## Files

`design/` at the project root, unless the project's AGENTS.md names
another place:

- `design/_kit/kit.css`: the app's design system for mockups (step 1).
- `design/<feature>/<feature>.html`: the review page, one self-contained
  file, started from this skill's `template.html`.
- `design/<feature>/decision.md`: written after the pick.

Commit them with your work. Edit the page in place between rounds.
Audits, experiments and domain specs are separate documents the page
links to by name, never sections of it.

## 1. The design system: find it, mirror it, reuse it

A mockup that redraws the app from memory answers the wrong question. Do
this before drawing anything.

**Find.** Search, in this order, and read what you find: a `DESIGN.md` or
design section in AGENTS.md; the global stylesheet (`styles.css`,
`globals.css`, `app.css`, Tailwind `@theme`/config); a tokens or brand
package (`tokens.css`, `tokens.ts`, `theme/`, `colors.ts`, Tamagui or
NativeWind config, Compose `Theme.kt`); the component library
(`components/ui/`, a `ui` package): read the real Button, Badge, Tabs,
Input, Card and the app shell (sidebar, header) sources for height, font
size, weight, radius, border and states; the fonts the app loads.

**Mirror.** If `design/_kit/kit.css` exists, use it; update it when the
app has moved. Otherwise write it:

- A header comment listing every source file and the date.
- Tokens under `.app`, with the app's **own names and values** (a
  Tailwind palette reference becomes the value the build resolves it to).
  Light and dark if the app has both. Values the app keeps in code (a map
  palette in TypeScript, chart colours) are tokens too: mirror them under
  the app's name for them, source noted. `NEW` is only for a value that
  exists nowhere in the app.
- Component classes that match the real components' measurements:
  `.btn` (+ variants and sizes), `.badge`, `.tabs`, `.input`, `.card`,
  the shell chrome, and what the feature needs. Name the source component
  in a comment on each.
- The app's UI font as an `@font-face` with a `data:` URI (woff2; Latin
  plus any script the frames show), when the file is in the repo or
  `node_modules`. Otherwise the real family first in the stack, and say
  so. Keep the kit under 150 KB.
- No design system in the project: choose one, write the kit, and say so
  in the page's Appendix. It becomes the first draft of the app's tokens.

**Reuse.** Paste the kit between the page's `kit:start`/`kit:end`
markers, unedited. Build every frame from kit classes and tokens. Outside
the kit, a colour, font or radius literal is an error: if the design
needs a value the app lacks, add it to the kit as a token marked `NEW`
and list it in the Appendix as a proposed addition. Tints come from
tokens (`color-mix(in srgb, var(--warning) 12%, transparent)`).

## 2. The page

Copy `template.html` and keep its structure. Its views, in order:

| View | Holds | Limits |
|---|---|---|
| **Decide** (opens first) | Every open decision: question, options, the recommended one, why | Per decision: question ≤ 15 words, why ≤ 25 words. Everything else in `<details>` |
| **Compare** | Per decision: each variant's key screen side by side, then a criteria matrix | 3–6 rows, biggest difference first, ≤ 8 words a cell, best and worst marked |
| **One view per variant** | The screen at real size, state switcher, notes collapsed | Only states where variants differ; "Same as 1A" otherwise |
| **Appendix** | Design system used, limits per region, engineering notes | All collapsed |

**Decisions and labels.** Number the decisions; a variant is its decision
number plus a letter (`1A`, `1B`, `2A`). Labels never change or get
reused between rounds; the current app is `Now`, with its own view,
first in Compare. A yes/no or wording
question is a decision too: put it in Decide, not in a caption. A section
with one variant is a confirmation: say "confirm" and give it yes/no.
Later rounds: mark each decision decided or open, fold the decided ones,
and redraw only what changed.

**Variants.** 2–4 per decision, different in structure, not just colour.
Give each a name, a ≤ 15-word idea and a rough cost. Mark what differs
from `Now` on the frame (`.rv-diff`).

**The recommendation.** Recommend one option per decision and argue it:

- *Why*: one sentence about what the user of the screen gains, then one
  or two named principles. Use the established name: recognition over
  recall, visibility of system status, Hick's law (fewer choices, faster),
  Fitts's law (big and near targets), progressive disclosure, consistency
  with the rest of the app (Jakob's law), error prevention and recovery,
  one focal point per screen, proximity and common region, direct
  manipulation, information scent, chunking, feedback within 400 ms.
- *What it gives up*: the recommended option's real cost, one line.
- *Not the others*: one line each, the specific failure.

A principle is named only when it decides between the options. The user
picks; every option stays easy to choose.

**Frames.** Real size in CSS px (`data-w`/`data-h`; phone 390x844,
desktop 1440x900 unless the project names its target), scaled to fit by
the template. No `vh`, no
`height:100%` on `html`/`body`. Realistic content: names, numbers, long
strings, the user's languages (RTL when the app supports it). One
self-contained file: inline style and script, no relative `src`/`href`,
images as inline SVG or `data:` URIs.

**Words.** Plain language for the owner. No audit codes, file names,
event names or route params outside the Appendix. Anything said once is
not repeated per state or per variant.

## 3. Check

Run `python3 <this skill's directory>/check.py design/<feature>/<feature>.html design/_kit/kit.css`
and fix every FAIL (fix the page, never the checker). Then look at
Decide, Compare and each variant yourself, at phone width (390) and
desktop width: `chromium --headless --screenshot=out.png
--window-size=390,1400 "file:///abs/page.html#compare"` when a Chromium
is on PATH, else `html_preview` in T3 Code (pass the page as `html`).

## 4. Showing it

The reply is the same decision, smaller. In order:

1. **In T3 Code:** fill `decision-card.html` with the open decisions
   (same numbers, labels, order and recommendation as Decide; at most
   five; one principle each, the one that decides). Give each drawn
   decision its thumbnails: mark the region that differs on every key
   frame with `data-crop="x,y,w,h"` (the same region on each variant),
   run `python3 <skill dir>/thumbs.py <page>` and put its `<img>` tags
   in the card. Without `data-crop` the whole frame is shot, which is
   fine for a phone screen. No Chromium, or no time for crops: send the
   card without images; the card always goes out. Show it with
   `html_preview`, then `html_render`, passing it as `html`. The card
   replaces the text summary.
2. **The link**, by absolute path:
   `[<feature>.html](/abs/path/design/<feature>/<feature>.html)`.
3. **At most three lines of text:** what the round covers, and anything
   the user must know that is on neither card nor page. No list of
   variants, no recap of the recommendation.
4. **The answer format**, with this page's real ids:
   ``Reply like `1A 2:yes`.``
5. **Then ask**, when the user is attended: call the question tool with
   the open decisions (the card's numbers, labels and order, the
   recommended option first), so the thread shows as waiting for input
   instead of done. More than four open decisions: ask the four that
   block the most work. Labels are the variant ids and names (`1A
   Band`), descriptions say what changes for the user. T3 has no
   "Other" or notes and sends on click, so end each question with how
   to answer otherwise: "Or type a mix below, like `1B with 1A's
   header`." A request for changes to an existing build is free text,
   not a pick: ask for the changes themselves, with options only for
   "ship as is" / "show me first" outcomes.

Outside T3 Code (no `html_render`): steps 2–4, plus one line per
decision: `1. question: 1A (rec) / 1B. Why in ten words`.

Don't start a server or tunnel to show a mockup.

## 5. Feedback and the pick

The user answers by label (`1A 2:no`, "1B with 1A's header"). Restate it
in one line, change the page, run the check, show the card again with
only the decisions still open. Ask only when a comment could mean two
things.

When every decision is taken, write `decision.md`: each decision with
the pick, what was taken from other variants, the rejected options with
one line each, open questions, and tokens marked `NEW` to add to the
app. Then implement (or plan) against the page, using the real
components the kit mirrors, and check the running app against the page
before handing back.

## When the user is away

The user said they are away or hands-off (the `away` skill, or their own
words). Their instruction outranks the "no app code until the user
picks" gate. Do everything above, then pick for them:

- Take your recommended option for every decision. In Decide, set the
  decision's `data-status="agent"` and add `checked` to the picked input.
- Write `decision.md` now, headed "Picked by the agent on <date>, not
  yet confirmed", then implement against the page.
- Order the work so a different pick stays cheap: shared parts first,
  the variant-specific part last and in its own commit.
- The final message carries the card with the picks pre-selected
  (`dc-picked`): the user changes one by replying `1B`.

## Per-project AGENTS.md snippet

Offer this when setting up a UI project (edit the paths):

```markdown
## UI design
- New screens and redesigns start as mockups: the `ui-mockups` skill.
  Pages live in `design/<feature>/`; the design system for mockups is
  `design/_kit/kit.css`, mirrored from `src/styles.css` and
  `src/components/ui/`.
- No UI code for a feature until its `design/<feature>/decision.md` exists.
```
