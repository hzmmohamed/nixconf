---
name: ui-mockups
description: Use before writing UI code for a new screen, flow or app, for a UI redesign, or when the user asks for mockups, layout options or "show me first". Produces self-contained HTML mockups in the repo that the user reviews (often from the T3 Code phone app) and picks from before any app code is written.
---

# UI mockups before UI code

The user wants to see and iterate on a design before an agent builds it.
A mockup is a plain HTML file in the repo: any agent can write it, git
versions it, and the T3 Code apps (desktop and phone) open it as a live
page. No design tool, no server.

## When

- New screen, flow or app; a redesign; "what could this look like".
- Skip it for small tweaks to an existing screen (a label, a colour, one
  control), unless the user asks.
- Until the user picks a direction, write no app code for that UI.

## Where

`design/<feature>/` at the project root, unless the project's AGENTS.md
names another place:

- `<feature>.html`: the mockup page (all variants and states).
- `decision.md`: written once the user picks (see "After the pick").

Commit both with the rest of your work. Edit the page in place between
rounds; git keeps the history. Keep a round's file (`<feature>-r1.html`)
only when the user wants to compare rounds side by side.

## The page

**Self-contained, one file.** Inline `<style>` and `<script>`. No relative
`src`/`href` (sibling CSS, JS, images or fonts don't load in the T3
viewers), no build step, no framework that needs one. Images: inline
SVG or `data:` URIs. Avoid CDNs; if you must, only for a small library.

**The project's tokens, not yours.** Read the app's theme first (RN/Expo
`theme/` or `colors.ts`, Tailwind/NativeWind config, Tamagui config,
Compose `Theme.kt`, CSS variables, a `DESIGN.md`) and copy its colours,
type scale, spacing and radii into a `:root` block at the top of the
page, with a comment naming the source file. If the project has no
design system yet, choose one, put it in that block, and say so: it
becomes the first draft of the app's tokens. Include light and dark if
the app has both.

**To scale.** Draw screens in a device frame at real size in dp/CSS px
(e.g. 360x800 or 393x852 phone; the app's real panel height for a
keyboard or sheet). Fixed pixel heights; no `vh`, no `height:100%` on
`html`/`body`. Real-looking content: realistic names, numbers, lengths
of text, and the user's languages (Arabic/RTL when the app supports it).

**Variants and states.**
- 3 to 5 directions that differ in structure, not just colour. Label them
  A, B, C… with a short name, and give each a one-line idea and a rough
  cost (hours or days) under its frame.
- Show each direction in the states that matter (empty, loading, active,
  error, long content, landscape…). Tabs to switch state, plus an
  **All** view that stacks every variant x state on one page, so a
  screenshot or a phone scroll covers everything.
- Mark your recommendation and why, but don't pre-decide: the user picks.
- Avoid the generic AI look (default sans, purple gradients, cards in
  cards); the `frontend-design` skill has the details, when you have it.

## Showing it

1. Link the file by its absolute path in your reply, e.g.
   `[pollen-layouts.html](/abs/path/design/pollen/pollen-layouts.html)`.
   In T3 Code (desktop and phone) the link opens the live page; it stays
   current as you edit. Outside T3, the path is enough to open it in a
   browser.
2. In T3 Code, also check it and show it inline when useful:
   `html_preview` (phone width ~390) to look at it yourself, then
   `html_render` to put a snapshot in the thread. Pass the page as
   `html`: only full-access threads may pass `path`. The inline frame is
   a frozen copy capped at 2000 px and cuts off content that grows after
   load, so for a long page render the All view at a fixed height or
   skip the inline render and rely on the link.
3. Don't start a dev server or tunnel just to show a mockup.

## Feedback

The user answers by label and state ("B, but with A's top row", "the
drafts state in C is too busy"), often from the phone. Restate what you
understood in one line, change the page, and show it again. Ask only
when a comment could mean two different things.

## After the pick

Write `design/<feature>/decision.md`: the chosen direction, what was
taken from other variants, rejected options with the reason in one line
each, and open questions. Then implement (or write the plan, if the
work is big) against the page: it is the reference for layout, spacing
and copy. Check the real app against it (Expo web, the T3 device panel,
or a build on the phone) before handing back.

## Per-project AGENTS.md snippet

When setting up a UI project, offer to add this to its AGENTS.md (edit
the theme path):

```markdown
## UI design
- New screens and redesigns start as mockups: see the `ui-mockups` skill.
  Pages live in `design/<feature>/`, one self-contained HTML file each.
- Tokens come from `src/theme/` (colours, type, spacing). Copy them into
  the mockup's `:root` block; don't invent new ones.
- No UI code for a feature until its `design/<feature>/decision.md` exists.
```
