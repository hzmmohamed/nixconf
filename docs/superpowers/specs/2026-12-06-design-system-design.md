# One design system for the apps: Linen paper, sheets, named inks (2026-12-06)

Status: approved by the owner on 2026-12-06 as first written (Grove on
Linen). **Amended afterwards, same day, and the amendment has not been
re-read by the owner:** in a later message the owner reversed decision 7,
"I like the pastel on Grove specifically, it feels warm for a personal
intimate app". Grove therefore keeps its pastel paper; the sections below
are edited to match, and each edited place is marked *(amended)*.
Decisions taken in
`design/design-system/decision.md` (round 1, 2026-12-06); mockups in
`design/design-system/design-system.html`; gaps in
`docs/plans/2026-12-06-design-system-audit.md`.

## 1. Intent

The apps (Grove, Pollen, Prune on the phone; attn and kb on the web; the
small report pages in this repo) share one look today, "one ink on
paper", borrowed from the desktop's Catppuccin theme. On web pages it
reads as murky grey: blue-grey paper, slate text, and content on cards
that are darker than the page. The owner likes Grove's type, green ink
and layout and wants those kept.

This change gives the apps their own paper and a rule for colour, and
puts the values in one place, so the next apps start from it.

## 2. Goals, non-goals, anti-goals

Goals
- A second palette, **Linen**, next to Catppuccin: warm cream neutrals,
  near-black text, light and dark, meeting the existing contrast
  contract.
- **Sheets** layering: content sits on the brightest surface; the page
  ground is tinted.
- **One named ink per app**, with a rule for choosing the next one.
- **One source** for palette, inks and chart colours, generated into
  every app; **one chart palette**.
- *(amended)* The repo's web pages render with it. attn gets a ready
  token file and a short change list (its repo, its own PR). kb starts
  on it.
- *(amended)* **Grove does not change at all**: pastel Catppuccin paper,
  green ink `#297816` / `#a6e3a1`, type, layout. A paper is chosen per
  app; Linen is the default for new ones.
- *(amended)* Prune shares Grove's phone palette file, so it keeps the
  pastel paper and only gains its own plum ink. *(as built: confirmed by the owner,
  2026-12-06)*

Non-goals (each is a later round)
- The desktop (Sway, terminal, GTK, Qt) stays on Catppuccin.
- The web edition: shared type scale, components, state patterns, icon
  set, Arabic direction rule (audit gaps 6 to 11).
- Moving Pollen from `NixconfTheme` to the shared phone theme. Pollen's
  ink is defined here; Pollen itself does not change.
- Wallpaper-reactive palettes for apps.

Anti-goals
- Grove's type, layout, components or copy changing. Only colour values
  move.
- A white page, a grey page, shadows, blur, transparency or gradients.
- Any hex typed by hand in an app after this lands.

## 3. Constraints

- Flakes see only tracked files; the phone build and attn's CI are
  Nix-free, so generated files are checked in and a flake check compares
  them with a fresh render (the `phone-design` pattern).
- attn is a flake input of this repo, so attn cannot import this flake.
- Public repo. Mockups use invented data only.
- Contract: the minimums in `2026-11-17-design-system.md` §2.2 hold on
  every surface a role is used on, in both modes.
- Role names stay as they are, so consumers change values, not code.

## 4. Approaches considered

| | approach | trade-off | |
|---|---|---|---|
| A | Add Linen as a palette in `modules/theme.nix`, apps select it; desktop stays Catppuccin | two palettes to keep under the contract; apps and desktop differ for now | **chosen** (decisions 1, 5) |
| B | Replace Catppuccin with Linen everywhere | one palette, but 88 contrast pairs, terminal colours and every toolkit redone before the paper has been lived with | rejected by the owner |
| C | Each app owns a tuned copy | no shared work; the drift found in the audit continues | rejected (decision 6) |

## 5. Design

### 5.1 Layers (Sheets)

Roles keep their names and are defined by **function**, not lightness:

| role | function | light | dark |
|---|---|---|---|
| `surface` | page ground | `#efeadd` | `#121009` |
| `surfaceContainerLow` | sheet: cards, panels, top and bottom bars | `#fefbf4` | `#201d16` |
| `surfaceContainer` | controls on a sheet, input fill | `#f3ede1` | `#2d2a22` |
| `surfaceContainerHigh` | tracks, hover | `#e5dfd1` | `#3b3830` |
| `surfaceContainerHighest` | pressed | `#d9d2c2` (one step past High) | `#49463e` |
| `fg` | text, icons | `#2d2615` | `#ebe8df` |
| `fgMuted` | supporting text | `#5d584c` | `#b8b4aa` |
| `fgFaint`, `outline` | placeholders, input frames | `#7e7a71` | `#8d8980` |
| `outlineVariant` | decorative borders | `#d5cfc0` | `#3c372c` |
| `inverseSurface` / `onInverseSurface` | inversion plates | `fg` / sheet (light), `fg` / ground (dark) | |
| `error`, `warning`, `success`, `info` | unchanged hues; values as Catppuccin's stepped ones, re-stepped only if a pair fails (none did) | | |
| `mode` | a binding mode is active | `#ad3d92` (Catppuccin's `#b04095` one OKLCH step deeper: 4.36 → 4.5:1 against `onMode`, the ground) | Mocha pink, as Catppuccin |
| `hairline*`, `tint*` | opaque mixes of `fg` over the **sheet** | derived | |

Measured (`build.py`): `fg` 12.5:1 on ground and 14.5:1 on sheet
(light), 15.5 / 13.7 (dark); `fgMuted` ≥ 6.1 on controls.

Rule 1 of the signature becomes: *Paper, not glass. Content sits on
sheets, the brightest paper; the ground behind them is tinted. A sheet
has a 1 px hairline; nothing has a shadow.* In dark mode a sheet is
lighter than the ground.

The values come from `design/design-system/build.py` (`neutral(88,
.016, sheets=True)`): OKLCH hue 88, stepped to the contract. The
generator, not this table, is authoritative if they differ by a step.

### 5.2 Inks

| app | ink | light | dark |
|---|---|---|---|
| Grove *(amended)* | Leaf, on its pastel paper | `#297816` (as today) | `#a6e3a1` (as today) |
| Pollen | Pollen gold | `#796905` | `#dac559` |
| Prune | Plum | `#9a4485` | `#efabdb` |
| Prune *(on the phone's pastel paper)* | Plum, not stepped | `#9a4485`, onAccent `#eff1f5` | `#efabdb`, onAccent `#11111b` |
| attn | Iris | `#5259c8` | `#b4c0fe` |
| kb | Juniper | `#057488` | `#85d2e5` |

The repo's own tool pages (data-usage report, dictation lab) belong to no
app: they use `inks.system`, the same value as Iris (the heir of today's
lavender). *My call, not the owner's.*

Each is text grade: ≥ 4.5:1 on ground, sheet and control, both modes;
`onAccent` is the sheet colour in light and the ground in dark. `accent`,
`accentText`, `selection` and `focus` are the same value in Linen.

*(amended)* Grove's ink does not move. Prune's plum sits on the pastel
phone surfaces, so it is stepped for those (start from the values above;
the contract decides the final ones). *(as built: the plan values passed on
the pastel surfaces unstepped; only `onAccent` differs, the Catppuccin pole.)*

Rule for a new app: hue ≥ 40° from error (≈ 20°) and warning (≈ 50°) and
≥ 30° from every existing ink; lightness stepped until the contract
holds. An app whose ink is green draws "success" in ink (Grove's
existing rule); Prune must not use plum for errors.

### 5.3 Chart palette

One categorical set of 7, plus `dataNone` and `dataUnknown`, in
`theme.nix` for both palettes. Requirements: marks ≥ 3:1 on the sheet,
adjacent pairs separable under the common colour-vision deficiencies,
no slot within 30° of any app ink at similar lightness is used as slot 1.
Builder picks the values with the `dataviz` skill's validator, starting
from attn's seven and data-usage's four; attn's rule "hue says what,
shape says how" is unchanged.

*(as built)* The checker never compares `--data-none` with the seven marks
(it is a neutral): `--data-none` is only guaranteed apart from the page's
neutrals and readable on ground and sheet; under colour-vision deficiency it
can sit close to slots 3, 5 and 6, so a chart that shows `none` beside those
should separate them by position or a gap, not by colour alone. The
data-usage stacked bars use slots 1, 2, 3 and 7: any two series can touch in
a stack, and those four separate pairwise under colour-vision deficiency.

Chosen (2026-12-06; `theme.nix` `dataPalette`, checked by
`checks.design-contrast` through `modules/packages/design-data-check.py`:
marks and `none` ≥ 3:1 on surface and surfaceContainerLow, slots i/i+1 and
7/1 ≥ 0.08 apart in OKLab in full colour and under deuteranopia and
protanopia (Machado 2009, severity 1), `none`/`unknown` neutral and apart,
slot 1 ≥ 30° in hue from every ink). attn's seven rotated to start at
orange (blue, attn's first, is 14° from the Iris ink); the pairs that still
failed were stepped in OKLCH lightness only. The marks are the same on
Linen and Catppuccin.

| slot | hue | light | dark |
|---|---|---|---|
| 1 | orange | `#d05e20` (attn `#c2510b`, L +0.04) | `#e9a378` (Mocha peach, L −0.05) |
| 2 | green | `#236316` (attn `#2f7d1f`, L −0.08) | `#a6e3a1` (Mocha green) |
| 3 | magenta | `#b03c90` | `#f5c2e7` (Mocha pink) |
| 4 | yellow | `#94620f` | `#e2cb99` (Mocha yellow, L −0.07) |
| 5 | teal | `#0f7a80` | `#94e2d5` (Mocha teal) |
| 6 | red | `#c23848` | `#f38ba8` (Mocha red) |
| 7 | blue | `#1e66f5` | `#89b4fa` (Mocha blue) |
| none, Linen | | `#7e7a71` (fgFaint) | `#8d8980` (fgFaint) |
| unknown, Linen | | `#d9d2c2` (Highest) | `#49463e` (Highest) |
| none, Catppuccin | | `#7c7f93` (overlay2) | `#6c7086` (overlay0) |
| unknown, Catppuccin | | `#acb0be` (surface2) | `#45475a` (surface1) |

Slot 1's hue distance to the inks: light 45° vs grove 140° (95°), pollen
99° (54°), prune 338° (67°), attn 276° (129°), kb 215° (171°); dark 52° vs
grove 143° (91°), pollen 98° (46°), prune 338° (74°), attn 276° (137°), kb
215° (163°). `none` is the "other" bucket (a neutral mark), `unknown` the
no-data fill.

### 5.4 Source and generation

- `modules/theme.nix`: `palettes.linen.{light,dark}` with the same role
  keys as `palettes.catppuccin`; `inks.<app>.{light,dark}`;
  `dataPalette.{linen,catppuccin}`.
- `checks.design-contrast` covers Linen, every ink on its three
  surfaces, and the chart marks.
- *(as built)* A sibling package, `design-tokens` (`nix run .#design-tokens`,
  `just tokens`; `modules/packages/design-tokens.{nix,py}`), renders per
  target (`system`, `attn`, `kb`) into `design/tokens/<target>/`:
  - `tokens.css`: custom properties named in kebab case of the role keys
    (`--surface-container-low`), light and dark under
    `prefers-color-scheme` and `[data-theme]`, plus `--data-1…7`,
    `--data-none`, `--data-unknown`;
  - `tokens.json` with the same content.
- *(as built; supersedes "Android `values{,-night}/palette.xml` from Linen
  plus the app's ink")* The phone palette stays pastel (decision 7A). Only
  Prune's ink is generated, by the existing `phone-design`:
  `apps/phone/prune/src/main/res/values{,-night}/palette_ink.xml`, from
  `inks.prune.pastel`.
- Generated files are checked in; `checks.design-tokens` (and
  `checks.phone-design` for the phone files) fails when they differ from a
  fresh render.
- attn and kb vendor `tokens.css` by copy, with the source commit in the
  header. attn's own names (`--surface-low`, `--s-3`) are mapped in
  attn, in its PR.

### 5.5 What changes where

| target | change |
|---|---|
| Grove *(amended)* | nothing: core `palette.xml` stays byte-identical |
| Prune *(amended)* | its own plum ink, through a per-module override of the accent colours; paper unchanged |
| Pollen | nothing now; ink recorded for its theme pass |
| data-usage report, dictation lab page | read generated tokens instead of typed values; sheets layering. *(as built: the stacked bars use slots 1, 2, 3 and 7, because any two series can touch in a stack and those four separate pairwise under colour-vision deficiency)* |
| attn (other repo) | hand-over: `tokens.css`, the name map, and the list of rules that assume the old order; done as attn's own PR. *(as built: `docs/plans/2026-12-06-attn-linen-handover.md`)* |
| kb | starts from the generated tokens |
| desktop, `design/_kit/kit.css` | unchanged |
| docs | `2026-11-29-grove-design-system.md` §1.1 and §2, attn `DESIGN.md` §1 and §2: point to this document for paper, layers and inks. *(as built: Grove keeps its paper, so the Grove document only gained a status line (Grove keeps its palette by decision 7A; Prune's ink is plum); attn's `DESIGN.md` §1/§2 pointers are in the hand-over `docs/plans/2026-12-06-attn-linen-handover.md`)* |

Known from the repo:
- `palette.xml` lives once in `apps/phone/core`; Grove and Prune both read
  `@color/paper_accent`. Prune's own ink therefore needs a per-module
  override of the accent colours (builder's call how). Pollen references
  no `paper_*` colour and is unaffected.
- `GroveTheme.kt` maps `surfaceContainerLowest = surface`: the one place
  that assumes the old layer order.
- The two web pages read `config.preferences.theme.palette` today (the
  report at runtime through `preferences.theme.files."data-usage.json"`,
  the lab at build time), so they follow a wallpaper palette on hazel.
  After this change they are fixed Linen: that `theme.files` entry and
  the `series1..4` roles in `mkPalette` go. *My call.* *(as built: both gone;
the pages inline `design/tokens/system/tokens.css`.)*
- attn's source is only a private flake input; read it from the input's
  store path for the hand-over, build nothing.

Order: theme data and checks, generator, phone apps, repo pages, attn
hand-over. Each step leaves every app working.

## 6. Verification

- `nix build .#checks.x86_64-linux.design-contrast` and the generated-file
  check pass; `just check` passes.
- *(amended)* Phone: `nix run .#phone-app -- test`; `git diff` shows no
  change under `apps/phone/core` or `apps/phone/grove`; Prune shows plum.
- Web pages: opened in light and dark next to the page's `2B` tab.

## 7. Left to the builder

- *(as built)* Linen `surfaceContainerHighest` (one step past High, §5.1),
  `tint5/16` and `hairlineStrong` (derived mixes in `theme.nix`), status
  re-steps (none needed), ANSI roles (copied from Catppuccin; unused by
  apps): all in `palettes.linen`, `modules/theme.nix`.
- The seven chart colours (§5.3). *Chosen, §5.3; `dataPalette`.*
- Generator shape and file locations: the `design-tokens` package;
  `design/tokens/{system,attn,kb}/tokens.{css,json}` (§5.4).

## 8. Open

- The owner has not re-read this document since the amendment, but
  confirmed its two consequences on the question card (2026-12-06):
  Prune keeps the pastel paper with a plum ink, and the plan is built
  task by task with a reviewer per task.
- The `GroveTheme.kt` note in §5.5 no longer needs a change, since the
  phone keeps the old layer order.
