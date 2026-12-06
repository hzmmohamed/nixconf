# attn on the Linen design system: hand-over (2026-12-06)

Status: for attn's own PR; nothing here is applied in attn yet. Source
for paper, layers and inks: `docs/superpowers/specs/2026-12-06-design-system-design.md`
(§5.1 layers, §5.2 inks, §5.3 chart palette, §5.4 generation).

This repo is public and attn's is private, so this note lists only names:
files, line numbers, custom properties, selectors and section numbers.
Line numbers are of attn's source as read on 2026-12-06; if they have
drifted, search for the names. All paths are relative to attn's repo.

## 1. What to vendor

Copy `design/tokens/attn/tokens.css` from this repo whole and do not edit it.
In attn's copy, add this repo's source commit to the header comment. The
file is `palettes.linen` with `inks.attn` (Iris), light and dark under
`prefers-color-scheme` and `[data-theme]`, plus `--data-1…7`, `--data-none`
and `--data-unknown`. To update it, copy it again.

Replace the colour declarations in `packages/viewer/src/tokens.css` with it:
the three colour blocks at lines 7-43 (colours at 9-27), 44-56 and 57-71.
Keep everything that is not colour (see "Stays attn's own"). The same block
is copied between the `tokens:begin` and `tokens:end` markers into the
mockup pages under `design/viewer`; update those the same way.

## 2. Name map

| attn's name | generated name | note |
|---|---|---|
| `--surface` | `--surface` | same name, new role: page ground only |
| `--surface-low` | `--surface-container-low` | new role: the sheet |
| `--surface-container` | `--surface-container` | same name; controls and input fill. Tracks move, see §3 |
| `--surface-high` | `--surface-container-high` | hover; tracks |
| `--surface-highest` | `--surface-container-highest` | pressed |
| `--tint-10`, `--tint-16` | `--tint10`, `--tint16` | no hyphen; `--tint5` is new |
| `--font-sans` | `--font-ui` | `--font-mono` unchanged |
| `--fg`, `--fg-muted`, `--fg-faint`, `--outline`, `--outline-variant`, `--hairline-soft`, `--inverse-surface`, `--on-inverse-surface`, `--accent`, `--accent-text`, `--on-accent`, `--error`, `--warning`, `--success`, `--info` | same | values change |
| `--data-1…7`, `--data-none`, `--data-unknown` | same names | order changes, see §5 |

New in the generated file and free to use: `--fg-dim`, `--hairline`,
`--hairline-strong`, `--on-surface`, `--on-surface-variant`, `--primary`,
`--selection`, `--on-selection`, `--focus`, `--on-error`, `--on-warning`,
`--on-success`, `--on-info`.

### Stays attn's own

- Space `--s-1…8`, shape `--r-control`, `--r-mark`, `--r-panel`, `--r-pill`,
  `--b-hair`, `--b-focus`, motion `--m-fast`, `--m-base`, `--m-slow`,
  `--ease`. The generated `--space-*`, `--radius-*` and `--motion-*` are not
  adopted; do not rename attn's.
- The type scale `--t-*` (`--t-caption` to `--t-display`) and `--font-arabic`
  (DESIGN.md §2.4). Only `--font-sans` becomes `--font-ui`.
- The attention-shape tokens `--h-active`, `--h-watching`,
  `--h-supervising`, `--h-away` (DESIGN.md §2.3). Not colour; not in the
  generated file.

## 3. Layers: rules that assume the old order

Under Sheets the layers are: page ground `--surface`; content and chrome
(the sheet) `--surface-container-low`; controls `--surface-container`;
tracks and hover `--surface-container-high`; pressed
`--surface-container-highest`.

`packages/viewer/src/app.css` (line, selector, now, change to):

| line | selector | now | change to |
|---|---|---|---|
| 6 | `body` | `--surface` | keep |
| 11 | `.app` | `--surface` | keep |
| 20 | `.top` | `--surface-low` | `--surface-container-low` |
| 35 | `.cov .bar` | `--surface-container` | `--surface-container-high` |
| 41 | `.btn:hover:not(:disabled)` | `--surface-high` | `--surface-container-high` |
| 42 | `.btn:active:not(:disabled)` | `--surface-highest` | `--surface-container-highest` |
| 48 | `.btn:disabled` | `--surface-low` | `--surface-container` |
| 54 | `.field` | `--surface` | `--surface-container` |
| 71 | `.tbl th` | `--surface` | `--surface-container-low` |
| 78 | `.panel .tbl th` | `--surface-low` | `--surface-container-low` |
| 101 | `.panel` | `--surface-low` | `--surface-container-low` |
| 175 | `.json` | `--surface` | `--surface-container-low`; if it blends into its host, `--surface-container` |
| 190 | `.chips` | `--surface` | `--surface-container-low` |
| 200 | `.workbench` | `--surface-low` | `--surface-container-low` |
| 213 | `.labels .lab .tag` | `--surface` | same layer as its host, `--surface-container` |
| 221 | `.tbl.titles` | `--surface` | `--surface-container-low` |
| 222 | `.workbench .tbl th` | `--surface-low` | `--surface-container-low` |
| 226 | `.switch` | `--surface` | `--surface-container` |

Also in `app.css`: `--tint-10` at lines 32, 46, 75, 137, 195 and
`--font-sans` at lines 6, 40, 58, 61, 71 take the new names. Line 40
(`.btn`, `--surface-container`) stays.

`packages/viewer/src/index.html` has no surface, tint or data property: no
edit.

Components (check each on screen; they sit on different hosts):

| file:line | now | change to |
|---|---|---|
| `packages/viewer/src/components/Strip.tsx:100` | `--surface` | `--surface-container-low` |
| `packages/viewer/src/components/Strip.tsx:140` | `--surface-low` | `--surface-container-low` |
| `packages/viewer/src/components/Strip.tsx:174` | `--surface-container` | `--surface-container-high` |
| `packages/viewer/src/components/Icicle.tsx:48` | `--surface-container` | `--surface-container-high` |
| `packages/viewer/src/views/Summary.tsx:86` | `--surface-container` | `--surface-container-high` |
| `Strip.tsx:141`, `Icicle.tsx:56` | `--font-sans` | `--font-ui` |

## 4. DESIGN.md (`design/DESIGN.md`)

Rewrite so that this repo's spec is the source for paper, layers and inks,
and attn keeps only what is its own.

- Header status line and §1 (the list of rules, 24-39): the paper rule
  becomes the one in spec §5.1 ("Paper, not glass. Content sits on sheets,
  the brightest paper; the ground behind them is tinted; a sheet has a 1 px
  hairline; nothing has a shadow"). The ink rule names Iris (`inks.attn`,
  spec §5.2); remove sentences that name the old ink.
- §2 Tokens (41-96): replace the CSS block with a pointer to the vendored
  `design/tokens/attn/tokens.css` and its source commit; keep only attn's own
  families. No colour values in the document.
- §2.1 Colour roles (98-): new role table with the Sheets functions as in
  spec §5.1; the contrast column is checked by this repo's `design-contrast`.
- §2.2 Data-viz palette (120-): point to spec §5.3 and `--data-1…7`; fix
  every slot number and colour name per §5 below.
- §2.3 and §2.4: unchanged, except `--font-ui` in §2.4.
- §2.5: unchanged.
- §2.6 Elevation (184-): use the layer names of §3.
- §3 Components (190-): rows that name layers use the new names.
- §7 Mockup conventions (229-): the mockups copy the vendored block.

## 5. Chart palette

`--data-1…7` replace attn's own seven; keep no local copy. The generated
order differs: slot 1 starts elsewhere because it must be 30° in hue from
the ink. Generated slot for each current attn slot:

| attn slot now | generated slot |
|---|---|
| 1 | 7 |
| 2 | 1 |
| 3 | 2 |
| 4 | 3 |
| 5 | 4 |
| 6 | 5 |
| 7 | 6 |

So new slot = old slot − 1, and old 1 becomes 7. To keep each app's
colour, change the numbers, not the tokens:

- `packages/viewer/src/lib/colour.ts:21-28` (`APP_SLOT`): apply the table to
  each value. `slotFor` (`:17-18`) stays; its results change colour.
- `packages/viewer/src/lib/colour.ts:1-2` comment and DESIGN.md §2.2: fix
  slot numbers and colour names.
- `packages/viewer/test/colour.test.ts:42-43` use token names only; no change.
- `--data-none`, `--data-unknown`: same names; values from the generated
  file. Their uses (`lib/runs.ts:17`, `lib/colour.ts:16,46`,
  `components/Legend.tsx:17`, `components/Strip.tsx:97`) need no change.

`--data-none` is only guaranteed apart from the page's neutrals and readable on ground and sheet; under colour-vision deficiency it can sit close to slots 3, 5 and 6, so a chart that shows `none` beside those should separate them by position or a gap, not by colour alone.

## 6. Verify in attn's PR

- Search `packages/` and `design/` for `--surface-low`, `--surface-high`,
  `--surface-highest`, `--tint-10`, `--tint-16`, `--font-sans`: none left.
- Vendored `tokens.css` equals this repo's file apart from the added commit
  line in the header.
- The viewer builds; `packages/viewer/test` and `packages/viewer/e2e` pass.
- Look at every view in light and dark: sheets lighter than the ground in
  light and dark; table heads, chips, switch and fields read against their
  host; track fills are visible.
- Each app that has a fixed slot keeps its colour after the renumbering.
- DESIGN.md carries no colour values and points to this repo's spec for
  paper, layers, inks and the chart palette.
