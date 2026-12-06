# Design system, round 1: decisions (2026-12-06)

Page: `design/design-system/design-system.html`. Audit:
`docs/plans/2026-12-06-design-system-audit.md`.

| # | decision | pick | rejected |
|---|---|---|---|
| 1 | Paper | **1A Linen**: warm cream neutrals, near-black text | 1B Sage (green ink loses contrast, tints charts), 1C Clay (heavy, shifts chart hues), today's Latte (the murk) |
| 2 | Layering | **2B Sheets**: content on the brightest layer, tinted page | 2A Sunk (a full dashboard reads grey) |
| 3 | Ink | Grove keeps its green ink, type and layout, and moves to Linen. Inks for the other apps: **open** (3A proposed) | |
| 4 | Type | **4A** Plex Sans / Sans Arabic only; the owner likes Grove's type as it is | 4B Serif (no Arabic serif in Plex) |
| 5 | Desktop | **Apps first**; Sway, terminal and GTK follow later | together, never |
| 6 | One source | **Yes**: one generated token file and one chart palette for every app | per-app copies |

Tokens marked NEW in `kit.css`, to add to `modules/theme.nix` as a second
palette next to `palettes.catppuccin`: the Linen neutrals in Sheets order
(`.t-sheets`), light and dark; the named inks once decision 3 closes.

Open: decision 3 for Pollen, Prune, attn and kb; Grove's Record and Entry
screens drawn on Linen; the web edition (audit gaps 6 to 11).
