# Design system across the apps: gap audit (2026-12-06)

Status: audit, with round 1 of the decisions drawn in
`design/design-system/design-system.html`. Nothing is implemented.

Scope: Grove, Pollen, Prune (`apps/phone/`), attn (its own repo: viewer
and `design/DESIGN.md`), kb (in design), and the small web pages in this
repo (data-usage report, dictation lab). The desktop chrome is covered
by `2026-11-17-design-system.md` and is only a neighbour here.

## What exists

There is one system, not two: "one ink on paper"
(`2026-11-17-design-system.md`), built for the desktop and then echoed.

| edition | source | paper | ink | type |
|---|---|---|---|---|
| desktop | `modules/theme.nix`, `modules/design-tokens.nix` | Catppuccin Latte / Mocha, stepped | lavender | Plex Sans 11/12/15 |
| phone (Grove, Prune, core) | generated `palette.xml` (`phone-design`) | same | green | Plex Sans Arabic, 12 to 48 sp |
| phone (Pollen) | `NixconfTheme`, not yet on the shared theme | same | lavender | same |
| attn viewer | hand copy in `design/DESIGN.md` and `tokens.css` | same | lavender | Plex Sans, 11 to 40 px |
| repo web pages | hand-written CSS per page | same | lavender | 13 px |

What reads as a second system is the green ink on the phone and the fact
that a phone screen is mostly content while a web page is mostly paper.

## Gaps, most consequential first

1. **The paper is a terminal theme's background.** Latte `#eff1f5` is a
   blue-grey chosen for a code editor. Cards are a step darker
   (`#e6e9ef`), controls darker again (`#ccd0da`), and text is slate
   `#4c4f69` at 7.1:1. On a full dashboard that is three greys under grey
   text: the murk. Fixing it needs both a new neutral family and near-black
   text; decisions 1 and 2.
2. **Content sits on the darker layer.** The rule "depth is a tonal step
   down" suits desktop chrome, where panels are small. On a data page the
   charts and tables end up on the dimmest surface. Decision 2.
3. **App identity is an accident.** Grove is green by decision; Prune is
   green because it shares Grove's code; Pollen, attn and kb are lavender
   because the desktop is. No rule says how a new app gets its colour,
   its icon or its name in the family. Decision 3.
4. **The tokens are copied by hand.** `theme.nix` is the source; the phone
   palette is generated from it; attn's `tokens.css`, the mockup kits and
   the data-usage template are typed copies. Names already differ
   (`surface-low` / `surface-container-low` / `surfaceContainerLow`,
   `--s-3` / `--space-md`). kb would be the fifth copy. Decision 6.
5. **Two chart palettes.** attn has seven categorical colours taken from
   Catppuccin; data-usage has four from the dataviz reference, because the
   first set failed colour-blind separation when stacked. Neither is in
   `theme.nix`. Decision 6.
6. **No web edition of the system.** The desktop scale stops at 15 px and
   the phone scale is in sp. attn invented its own (11 to 40 px, body 13);
   the repo pages use 13 px flat. Nothing defines page width, a reading
   measure, breakpoints, a navigation shell, table and form patterns, or
   density for a 21 inch screen versus a laptop.
7. **Shapes drift.** Radii are 6/8 on desktop and attn, 8/12 on the phone,
   and attn's cards are 12. Fine if deliberate (touch needs more), but it
   is not written down.
8. **Web has no component library.** The phone has `nixconf.core.ui`.
   Every web page rewrites button, card, tabs, table, banner and meter.
9. **States are specified on the phone only.** Empty, loading, locked,
   error, offline and "no data" have components in Grove (`StatusBlock`,
   `Banner`) and a rule in attn (gaps are drawn), nothing shared.
10. **Icons.** Nerd Font glyphs on the desktop, Material Symbols Rounded
    on the phone, none chosen for web.
11. **Arabic on the web.** The phone has per-paragraph direction as a
    rule. attn names an Arabic font but no direction rule; other pages
    have neither.
12. **Pollen is behind.** Still on `NixconfTheme`; the Grove spec says it
    moves "in its own pass".
13. **Wallpaper palettes stop at the desktop.** hazel's chrome follows the
    wallpaper; apps are fixed. Probably right, but undecided.
14. **Dark mode inherits Mocha's navy-violet.** The same question as gap 1,
    for the night side.

## Order proposed

Decisions 1 to 4 and 6 first (round 1 page). Then, as their own rounds:
the web edition (gaps 6 to 11) as a small shared CSS and component set,
Pollen's move to the shared theme, and last the desktop (decision 5).
