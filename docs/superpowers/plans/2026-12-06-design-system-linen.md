# Linen Design System Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Give the apps their own palette (Linen paper, sheets layering, one named ink per app, one chart palette), generated from `modules/theme.nix` into the phone apps and the repo's web pages, with a token file ready for attn and kb.

**Architecture:** `modules/theme.nix` gains `palettes.linen`, `inks` and `dataPalette` beside `palettes.catppuccin`, under the same role names. The existing contrast check covers them. `phone-design` renders Linen plus a per-app ink; a new `design-tokens` package renders `tokens.css` / `tokens.json` per web target into `design/tokens/`, checked in and compared by a flake check. The desktop keeps Catppuccin.

**Tech Stack:** Nix (flake-parts), Python 3 stdlib (generators, `unittest`), Android resources + Compose (`apps/phone`), plain CSS.

**Spec:** `docs/superpowers/specs/2026-12-06-design-system-design.md` (decisions: `design/design-system/decision.md`; reference mockups: `design/design-system/design-system.html`, values from `design/design-system/build.py`).

## Global Constraints

- Role names are unchanged and defined by function: `surface` = page ground, `surfaceContainerLow` = sheet (cards, panels, bars), `surfaceContainer` = controls, `surfaceContainerHigh` = tracks.
- Linen light / dark: `surface` `#efeadd` / `#121009`; `surfaceContainerLow` `#fefbf4` / `#201d16`; `surfaceContainer` `#f3ede1` / `#2d2a22`; `surfaceContainerHigh` `#e5dfd1` / `#3b3830`; `fg` `#2d2615` / `#ebe8df`; `fgMuted` `#5d584c` / `#b8b4aa`; `fgFaint` = `outline` `#7e7a71` / `#8d8980`; `outlineVariant` `#d5cfc0` / `#3c372c`.
- Inks light / dark: grove `#207a20` / `#8bdb87` (keep `#297816` in light if it passes on all three Linen surfaces); pollen `#796905` / `#dac559`; prune `#9a4485` / `#efabdb`; attn `#5259c8` / `#b4c0fe`; kb `#057488` / `#85d2e5`; system = attn.
- Contract minimums are those of `modules/nixos/extra/theme-palette.py` `CONTRACT`; every ink ≥ 4.5:1 on `surface`, `surfaceContainerLow`, `surfaceContainer` in both modes.
- No hex outside `modules/theme.nix` in `modules/`; generated files carry a "generated, don't edit" header and are checked in.
- The desktop (`palettes.catppuccin`, every Sway/GTK/Qt/terminal module, `design/_kit/kit.css`) does not change. Grove's type, layout, components and copy do not change.
- Work on a thread branch in its own worktree; `git add -N` new files before any `nix` command; never `nix flake update`; run `just check` before the PR and put `nix run .#fleet -- affects` in its body.
- Mockup and test data are invented; no personal data.

## Review Focus

- A Linen role that passes on `surface` but fails on the sheet (now the brighter layer): every contract pair must be checked on both. Pinned in Task 1.
- Dark mode: sheet lighter than ground. Code that assumed "Low is darker" (`GroveTheme.kt` `surfaceContainerLowest`) shows a wrong tone. Pinned in Task 4.
- hazel with `theme.source = "wallpaper"`: the web pages must render Linen, not the wallpaper palette, and must not break when the old `data-usage.json` theme file is gone. Pinned in Task 5.
- A checked-in generated file edited by hand, or stale after a `theme.nix` change: the flake check must fail and say how to regenerate. Pinned in Tasks 3 and 4.
- Two chart colours that collapse for a red-green colour-blind reader when stacked side by side. Pinned in Task 2.

---

### Task 1: Linen palette and inks in the theme data

**Files:**
- Modify: `modules/theme.nix` (after `palettes.catppuccin`, ~line 277; the `inherit … palettes` export, ~line 312)
- Modify: `modules/checks.nix` (`design-contrast`, ~line 158)
- Modify: `modules/nixos/extra/theme-palette.py` (`--check` gains ink pairs)

**Interfaces:**
- Produces: `self.palettes.linen.{light,dark}` (same keys as `palettes.catppuccin.<mode>`, built with `mkPalette`); `self.inks.<app>.{light,dark}` for `grove pollen prune attn kb system`, each `{ accent; onAccent; }`; a Nix helper `self.withInk : palette -> ink -> palette` that sets `accent`, `accentText`, `selection`, `focus`, `onAccent`, `onSelection`.
- Produces: `theme-palette.py --check PALETTE.json` unchanged in interface; it now also runs for Linen and for Linen with each ink applied.

- [ ] **Step 1: Make the check fail first.** In `design-contrast`, add a block `echo "== Linen"` that runs `python3 ${generator} --check` on `paletteJson`-style JSON of `self.palettes.linen.{light,dark}` and of `self.withInk` applied for each of the six inks. Run `nix build --no-link .#checks.x86_64-linux.design-contrast`. Expected: eval error, `attribute 'linen' missing`.
- [ ] **Step 2: Add `palettes.linen`.** Call `mkPalette` with a Linen slot set and `roles` overrides carrying the Global Constraints values. Derive `surfaceContainerHighest` one OKLCH step past High (`#d9d2c2` light, `#49463e` dark as starting values), `hairline*` and `tint*` as `mkPalette` already does but mixed over `surfaceContainerLow`; status and ANSI roles start from Catppuccin's stepped values; `inverseSurface` = `fg`, `onInverseSurface` = `surfaceContainerLow` (light) / `surface` (dark). Default ink = `inks.system`.
- [ ] **Step 3: Add `inks` and `withInk`,** export all three from the flake-level attrset next to `palettes`.
- [ ] **Step 4: Run the check.** `nix build --no-link -L .#checks.x86_64-linux.design-contrast`. Expected: PASS. If a pair fails, step that role's lightness in OKLCH (use `theme-palette.py`'s `step`) and record the new value in the spec's §5.1/§5.2 table.
- [ ] **Step 5: `just check`, then commit** `theme: Linen palette and per-app inks under the contrast contract`.

### Task 2: One chart palette

**Files:**
- Modify: `modules/theme.nix` (remove `series1..4`, `seriesOther` from `mkPalette`, ~lines 216–235; add `dataPalette`)
- Create: `modules/packages/design-data-check.py`, `modules/packages/tests/test_design_data_check.py`
- Modify: `modules/checks.nix` (`design-contrast`)

**Interfaces:**
- Produces: `self.dataPalette.{linen,catppuccin}.{light,dark}` = `{ data = [7 hex]; none; unknown; }`.
- Produces: `design-data-check.py PALETTE.json DATA.json` → exit 1 listing failures. Rules: each mark ≥ 3.0:1 on `surface` and `surfaceContainerLow`; each adjacent pair (i, i+1) and (0, 6) has OKLab ΔE ≥ 0.08 both as-is and under simulated deuteranopia and protanopia (Machado 2009 matrices, severity 1.0).

- [ ] **Step 1: Write failing tests** in `test_design_data_check.py`: `test_low_contrast_mark_fails` (a `#f0e9d8` mark on `#fefbf4`), `test_red_green_pair_fails` (`#c0392b` beside `#27ae60` at equal lightness is rejected under deuteranopia), `test_valid_set_passes` (the seven values chosen in Step 3). Run `python3 -m unittest discover -s modules/packages/tests`; expected: import error.
- [ ] **Step 2: Implement `check(palette: dict, data: dict) -> list[str]` and `main(argv)`.**
- [ ] **Step 3: Choose the values.** Start from attn's seven (`#1e66f5 #c2510b #2f7d1f #b03c90 #94620f #0f7a80 #c23848` light; Mocha pastels dark) and data-usage's four; reorder or re-step with the `dataviz` skill's validator until the checker passes on Linen and on Catppuccin. Slot 1 must be ≥ 30° in hue from every ink in Global Constraints.
- [ ] **Step 4: Wire into `design-contrast`** for both palettes and modes; `nix build --no-link -L .#checks.x86_64-linux.design-contrast` → PASS. `just eval-all` still passes only after Task 5 removes the `series*` consumers, so in this task keep `series1..4` as aliases of `dataPalette.catppuccin` slots 1–4 (comment: removed in Task 5).
- [ ] **Step 5: Commit** `theme: one chart palette, checked for contrast and colour-blind separation`.

### Task 3: Web tokens generator

**Files:**
- Create: `modules/packages/design-tokens.nix`, `modules/packages/design-tokens.py`, `modules/packages/tests/test_design_tokens.py`
- Create (generated): `design/tokens/{system,attn,kb}/tokens.css`, `design/tokens/{system,attn,kb}/tokens.json`
- Modify: `modules/checks.nix` (new `design-tokens` check), `justfile` (recipe `tokens`), `CLAUDE.md` golden commands (one line)

**Interfaces:**
- Consumes: `self.palettes.linen`, `self.withInk`, `self.inks`, `self.dataPalette.linen`, `self.design` (space, radius, motion, type family).
- Produces: `nix run .#design-tokens` writes the six files; `packages.design-tokens.passthru.render` (a store directory with the same tree), as `phone-design` does.
- `tokens.css` shape: header comment (generated, source commit placeholder `theme.nix@<rev>` left out: no rev in the file, so the check stays deterministic); `:root{color-scheme:light; …}`; `:root[data-theme="dark"]{…}`; `@media (prefers-color-scheme:dark){:root:not([data-theme="light"]){…}}`. Property names: kebab case of the role key (`--surface-container-low`, `--fg-muted`, `--on-accent`), `--data-1` … `--data-7`, `--data-none`, `--data-unknown`, `--font-ui`, `--font-mono`, `--space-*`, `--radius-control`, `--radius-panel`, `--motion-fast|base|slow`.
- `tokens.json`: `{ "light": {role: hex…}, "dark": {…}, "data": {"light": […], "dark": […]} }`.

- [ ] **Step 1: Failing tests:** `test_css_has_three_blocks` (light, `[data-theme="dark"]`, media query), `test_kebab_names` (`surfaceContainerLow` → `--surface-container-low`), `test_ink_applied` (attn target's `--accent` is `#5259c8`, kb's `#057488`), `test_json_roundtrip` (JSON roles equal the input). Run the unittest command; expected: import error.
- [ ] **Step 2: Implement `render(roles: dict, out: pathlib.Path) -> None` and `main`.**
- [ ] **Step 3: Package and check.** `design-tokens.nix` mirrors `phone-design.nix`; the `design-tokens` check `cmp`s `design/tokens/**` against `render` and prints `regenerate: nix run .#design-tokens`.
- [ ] **Step 4: Generate, `git add design/tokens`, run** `nix build --no-link -L .#checks.x86_64-linux.design-tokens` → PASS. Then change one byte in `design/tokens/kb/tokens.css`, rerun → FAIL naming that file; restore.
- [ ] **Step 5: Commit** `design-tokens: generated CSS and JSON tokens for web targets`.

### Task 4: Phone apps on Linen

**Files:**
- Modify: `modules/packages/phone-design.nix` (the `grove` function and `roles`, ~lines 46–56), `modules/packages/phone-design.py` (`CONTRACT`, `render`)
- Modify (generated): `apps/phone/core/src/main/res/values{,-night}/palette.xml`
- Create (generated): `apps/phone/prune/src/main/res/values{,-night}/palette_ink.xml`
- Modify: `apps/phone/core/src/main/java/nixconf/core/ui/GroveTheme.kt:192`, `modules/checks.nix` (`phoneDesigned` fileset, ~line 60)

**Interfaces:**
- Consumes: `self.palettes.linen`, `self.withInk`, `self.inks.{grove,prune}`.
- Produces: core `palette.xml` = Linen + Grove ink (names `paper_*` unchanged). `palette_ink.xml` in `:prune` redefines only `paper_accent` and `paper_on_accent` (an app module's resource overrides the library's).

- [ ] **Step 1: Extend the check first.** In `phone-design.py` `CONTRACT`, add the ink pairs on `surfaceContainerLow` and `surfaceContainer`, and `fg`/`fgMuted` on `surfaceContainerLow`; add the Prune files to `phoneDesigned` and to the render tree. Run `nix build --no-link -L .#checks.x86_64-linux.phone-design`; expected: FAIL, "differs or missing".
- [ ] **Step 2: Switch `roles` to Linen** with `withInk`; render Prune's two-colour file from `inks.prune`.
- [ ] **Step 3: `nix run .#phone-design`**, `git add` the new files; the check passes.
- [ ] **Step 4: `GroveTheme.kt`:** `surfaceContainerLowest = low` (the sheet is now the brightest surface in light mode). Search `apps/phone` for other uses that pair `surface` with content and `surfaceContainerLow` with chrome; fix only where a screen differs from tab 7B.
- [ ] **Step 5: Tests and look.** `nix run .#phone-app -- test` → PASS (butternut). Render the previews in `GroveThemePreviews.kt` (or a debug build on a device via the device tools) for Home, Record, Entry in light and dark and compare with `design/design-system/design-system.html#7B`; note any difference in the PR.
- [ ] **Step 6: Commit** `phone: Grove and Prune on Linen; Prune gets its plum ink`.

### Task 5: Repo web pages on Linen

**Files:**
- Modify: `modules/nixos/features/data-usage.nix` (~line 190: drop `preferences.theme.files."data-usage.json"`), `modules/nixos/features/data-usage/report.html.tmpl`, `modules/nixos/features/data-usage/report.py` (wherever the theme JSON is read)
- Modify: `modules/nixos/features/dictation-lab.nix` (~lines 35–53), `modules/nixos/features/dictation-lab/game.html`
- Modify: `modules/theme.nix` (remove the `series*` aliases left in Task 2)
- Tests: `modules/nixos/features/data-usage/tests/`, `modules/nixos/features/dictation-lab/tests/test_page.py`

**Interfaces:**
- Consumes: `design/tokens/system/tokens.css` (inlined at build time into each page's `<style>`), `self.dataPalette.linen`.

- [ ] **Step 1: Failing tests.** data-usage: `test_report_inlines_linen_tokens` (rendered HTML contains `--surface-container-low:#fefbf4` and no `series1`), `test_report_renders_without_theme_file` (no `data-usage.json` present → the page still renders, exit 0). dictation-lab `test_page.py`: `test_page_uses_linen_ground` (`--surface:#efeadd`). Run `python3 -m unittest discover -s <dir>/tests` for both; expected: FAIL.
- [ ] **Step 2: data-usage.** Inline the system tokens; chart series use `--data-1..4`, unattributed `--data-none`; cards and the tooltip sit on `--surface-container-low`, the page on `--surface`; remove the runtime theme file and its reader.
- [ ] **Step 3: dictation-lab.** Replace the `vars palette.*` block with the inlined system tokens; cards on the sheet.
- [ ] **Step 4: Remove the `series*` aliases;** `rg -n 'series[1-4O]' modules` returns nothing.
- [ ] **Step 5: Verify.** Both unittest suites pass; `just check` passes (hazel, with the wallpaper source, evaluates); open each page with Chromium headless in light and dark (`--force-dark-mode` off/on) and compare with the mockup's 2B tab.
- [ ] **Step 6: Commit** `data-usage, dictation-lab: Linen tokens, sheets layering, shared chart palette`.

### Task 6: Documents and the attn hand-over

**Files:**
- Create: `docs/plans/2026-12-06-attn-linen-handover.md`
- Modify: `docs/plans/2026-11-29-grove-design-system.md` (§1 rule 1, §2 table: point to the spec), `docs/plans/2026-11-17-design-system.md` (one paragraph under the status line: apps use Linen, this document now covers the desktop only), `ARCHITECTURE.md` (theme section), `CLAUDE.md` Invariants "Colours" (apps: `palettes.linen` and `inks.<app>`; desktop: `preferences.theme.palette`), `docs/superpowers/specs/2026-12-06-design-system-design.md` (final values where Tasks 1–2 re-stepped any)

- [ ] **Step 1: Read attn's source** from the flake input's store path (`nix eval --raw --impure --expr '(builtins.getFlake (toString ./.)).inputs.attn.outPath'`); build nothing.
- [ ] **Step 2: Write the hand-over:** the file to vendor (`design/tokens/attn/tokens.css`), a map from attn's names to the generated ones (`--surface-low` → `--surface-container-low`, `--surface-high` → `--surface-container-high`, `--s-1…8`, `--r-*`, `--m-*`, `--t-*` stay attn's own), every rule in `packages/viewer/src/app.css` and `index.html` that puts content on `--surface` or chrome on `--surface-low` (file and line), the `DESIGN.md` sections to rewrite, and the two things that stay attn's: the type scale and the attention-shape tokens.
- [ ] **Step 3: Update the four documents;** `just fmt` and `just check`.
- [ ] **Step 4: Commit** `docs: Linen design system pointers and the attn hand-over`; then `agent-push`, `gh pr create` with the `Affects:` line, link the PR.
