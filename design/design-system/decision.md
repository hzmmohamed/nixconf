# Design system, round 1: decisions (2026-12-06)

Page: `design/design-system/design-system.html`. Audit:
`docs/plans/2026-12-06-design-system-audit.md`.

| # | decision | pick | rejected |
|---|---|---|---|
| 1 | Paper | **1A Linen**: warm cream neutrals, near-black text, for every app except Grove (decision 7) | 1B Sage (green ink loses contrast, tints charts), 1C Clay (heavy, shifts chart hues), today's Latte (the murk) |
| 2 | Layering | **2B Sheets**: content on the brightest layer, tinted page | 2A Sunk (a full dashboard reads grey) |
| 3 | Ink | **3A** a named ink per app: Grove leaf green (kept, with its type and layout), Pollen gold, Prune plum, attn iris, kb juniper | 3B one green (apps indistinguishable), 3C as today (an accident of shared code) |
| 4 | Type | **4A** Plex Sans / Sans Arabic only; the owner likes Grove's type as it is | 4B Serif (no Arabic serif in Plex) |
| 5 | Desktop | **Apps first**; Sway, terminal and GTK follow later | together, never |
| 6 | One source | **Yes**: one generated token file and one chart palette for every app | per-app copies |

Tokens marked NEW in `kit.css`, to add to `modules/theme.nix` as a second
palette next to `palettes.catppuccin`: the Linen neutrals in Sheets order
(`.t-sheets`), light and dark; the five named inks.

| 7 | Grove's paper | **7A Grove keeps its pastel paper** (Catppuccin, as shipped), with its green ink, type and layout | 7B Grove on Linen |

History of decision 7: the owner first answered "Yes, as drawn" to 7B on
the question card, then reversed it in a message the same day: the pastel
on Grove "feels warm for a personal intimate app". 7A is the standing
answer.

Consequence: a paper is chosen per app. Linen is the default; Grove's is
the pastel one.

Agent's call, not the owner's, and not yet confirmed: Prune shares
Grove's phone palette file, so it keeps the pastel paper too and only
gains its plum ink.

Open: the Prune call above; the web edition (audit gaps 6 to 11).
