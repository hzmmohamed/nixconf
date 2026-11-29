# Grove UI: implementation plan (2026-11-29)

Builds the agreed redesign: spec `2026-11-29-grove-design-system.md`,
reference page `design/grove/grove.html`, picks `design/grove/decision.md`.
Background: `2026-11-29-pollen-ui-ux-audit.md` (findings U1–U23; its line
refs are pre-split, the diary now lives in `apps/phone/grove/`).

Each phase is one PR, shippable alone, tested on GitHub CI (phone.yml) as
today; Android builds don't run locally. Pollen (`:app`) is untouched
except where noted: it keeps `NixconfTheme` until its own pass.

## Starting point (verified 2026-11-29)

- Gradle modules `:app` (Pollen), `:core`, `:grove`; Compose BOM
  2025.12.01, material3, activity-compose; no navigation or icon artifacts.
- `:core` has `ui/Theme.kt` (`NixconfTheme`: dynamic colour only) and an
  empty `ui/Tokens.kt`, and **no resources** ("No resources of its own").
- Grove UI: `ui/DiaryActivity.kt` (Home, Entry, Settings, Hidden, Typed,
  one `Screen` sealed state), `RecordActivity.kt` (record + mood + about
  stages), `ui/MoodPicker.kt`, `ui/WeekStrip.kt`, `RecordTile.kt`,
  `RecordWidget.kt` + `res/layout/record_widget.xml`, `DiaryService.kt`
  (recording notification), `Nudges.kt`.
- Manifest: dark `Theme.Material.NoActionBar` window theme, no
  `supportsRtl`, no edge-to-edge handling anywhere.
- `OpusPlayer` has play/pause/release, **no seek**. `EntryStore` has
  create/list/open/setHidden/update, **no delete**. `Entry` has no marks
  field (JSON is forward-compatible: `ignoreUnknownKeys`).

## Phase 1 — Foundations: tokens, fonts, theme, insets (≈ 2 days)

1. `modules/packages/phone-design.nix` + script: render
   `apps/phone/core/src/main/res/values{,-night}/palette.xml` from
   `self.palettes.catppuccin` (role names per spec §2, prefix `paper_`)
   plus the Grove ink (`#297816` / Mocha green); copy Plex Sans Arabic
   Regular/Medium/SemiBold and Plex Mono Regular TTFs + `OFL.txt` from
   nixpkgs `ibm-plex` into `core/src/main/res/font/`. `checks.phone-design`
   (in `modules/checks.nix`): fresh render equals the checked-in files;
   contrast pairs of the ink hold (≥ 3 on surfaces, ≥ 4.5 onAccent).
2. `:core` `ui/`: `GroveTheme` (M3 mapping, typography with
   `TextDirection.Content`, shapes), `GroveColors`, `Space`, `Motion`
   (reads `ANIMATOR_DURATION_SCALE`), `Tokens.kt` filled. Update the
   `core/build.gradle.kts` comment (it now has resources).
3. Vendored icon vectors (spec §5) into `core/src/main/res/drawable/`.
4. Grove: `enableEdgeToEdge()` in both activities; window theme
   `Theme.Material.Light.NoActionBar` + `values-night` override, with
   `windowBackground` = `paper_surface` (no dark flash);
   `android:supportsRtl="true"`; swap `NixconfTheme` → `GroveTheme`.
5. Grove launcher icon → Three trees (spec §7), colours from
   `palette.xml` (drop the hand-synced `colors.xml`); render the vector
   back to PNG at 36/48/112 px for a check.
6. Compose `@Preview`s for theme + every component as they land.

Exit: Grove looks like the palette and Plex everywhere, nothing under the
status or gesture bar. `nix flake check` covers the generated files.

## Phase 2 — Component kit (≈ 2 days)

`:core` `ui/` components of spec §5 with previews (light, dark, RTL, 200 %
font): `Screen`, `TopBar`, buttons, `RecordButton`, `ChoiceChip`/`AddChip`,
`MoodScale`, `MoodMark`, `WeekStrip` (replaces `WeekStripRow`; keep the
pure `weekStrip()` and its test), `EntryRow`, `DayHeader`, `Waveform`,
`PlayerBar`, `TranscriptLine`, `Banner`, `InlineConfirm`, `StatusBlock`,
`Snackbar` host, `SettingsRow`, `Switch` styling, `DiaryTextField`.
A `GroveFormat` helper (Grove side): relative day headers, year only when
not this year, `DateFormat.getTimeFormat`, durations/timers with
`Locale.ROOT` digits, `DayOfWeek.getDisplayName`. JVM tests for
`GroveFormat` and `MoodScale`'s step heights/semantics strings.

## Phase 3 — Capture: record + wrap-up + surfaces (≈ 3 days)

1. Record screen B Tape: timer, waveform history from the level the
   recorder already reports (`AudioSource` StateFlow; keep ~44 buckets),
   route chip from `MicRoute`, lock caption, Stop 96, starting / needs mic
   / error as `StatusBlock`s; messages to `strings.xml`.
2. **Mark**: `Entry.marks: List<Long>` (ms offsets, default empty);
   `OpenEntry.update` appends; haptic tick. Test: JSON round-trip and an
   old reader ignoring it.
3. Wrap-up A: one stage replacing mood + about; Today preselected = `about
   null`; nothing chosen = nothing stored (as Skip + Now today); Back/Home
   = Done; save failure banner. Mood words from a user list (step 6).
4. **Discard (D4)**: `EntryStore.discard(id)` deletes the entry directory
   (fsync parent) only when duration < 5 s and the entry was never
   uploaded (always true until D0b; leave a `synced` guard for later).
   Tests in `EntryStoreTest`.
5. Tile subtitle states and tap-to-stop; recording notification content
   intent → `RecordActivity`, `setUsesChronometer`, `setColor(ink)`, stop
   icon; nudge small icon = Grove glyph.
6. Mood words storage: ordered list in Grove's settings store (default six
   English words), used by wrap-up and Entry edit.
7. Widget: one resizable provider (1×1 → 2×1 Record + Diary, D5), system
   corner radius, paper + ink, `previewLayout`, description, label
   "Record", recording state pushed by `DiaryService`.
8. Permission asks move out of the capture path into first-run (Home
   empty state: Add the tile via `StatusBarManager.requestAddTileService`,
   Add the widget via `requestPinAppWidget`); `RecordActivity` keeps only
   the mic fallback.

## Phase 4 — Reading: Home, Entry, Write (≈ 3 days)

1. A small saveable screen stack in `DiaryActivity` (Back pops one level
   everywhere; replaces the single `Screen` state); `AnimatedContent`
   fade-through with `Motion.base`.
2. Home A Journal: week strip + caption, day-grouped `LazyColumn`, one-line
   excerpts for typed entries (D7), bottom Record/Write bar, empty / locked
   / failed `StatusBlock`s, unreadable-entries `Banner`, Hide snackbar with
   Undo (`setHidden(false)`).
3. Entry B: meta chips, waveform body (no transcripts yet), docked
   `PlayerBar`; `OpusPlayer.seekTo(ms)` (restart decoding at the nearest
   packet; check the encoder's real frame size first: `OpusEncoder`'s
   `frameMs` parameter is unused) and ±10 s; position ticker; marks shown as
   ticks on the scrubber; overflow: Change day (M3 `DatePicker` dialog),
   Share audio (later, hide until export of one entry exists), Hide; Edit
   = inline wrap-up card. Typed entry view.
4. Write: full-screen editor, Save in the top bar, inline discard confirm,
   `imePadding`, then the wrap-up (typed variant). Tests for the
   save/discard state machine.

## Phase 5 — Settings (≈ 1.5 days)

Grouped `SettingsRow` list; M3 `TimePicker` in a dialog for reminders
(replaces the platform `TimePickerDialog`); weekday picker; Recovery key
screen (fingerprint grouped in fours, Plex Mono; Paste from clipboard then
clear it; Remove → `InlineConfirm`); Mood words screen (reorder by drag,
remove, add); Hidden entries; Sync row "Not set up"; Export row with
progress in place; version caption. Copy changes of spec §8.

## Later, with the milestones (layout already placed)

- D0b/D1 sync: Settings → Sync screen; top-bar cloud glyph with a warning
  dot only when entries wait or peacelily is unreachable.
- D1 transcripts: `TranscriptLine` list in Entry B, playing sentence
  follows the player, tap to seek; "No transcript yet" until then.
- D2 weekly review: info banner on Home on review day → "How was your
  week?" record-first screen; mood guesses as dashed marks.
- D3: Search/Ask behind the top-bar search icon, answers with playable
  sources; "A year ago today" card above the list.
- "Follow wallpaper" (D1 opt-in) and Pollen's move to the shared theme
  (lavender ink) as separate small PRs.

## Verification per phase

- `nix run .#phone-app -- test` (JVM tests) via CI; `just check` for the
  Nix side (`checks.phone-design` from phase 1).
- Previews at 360 dp, light/dark, RTL, font scale 2.0.
- On the phone (α APK from CI): compare each screen with the mockup page
  side by side; screen-off recording, lock-screen tile, widget resize,
  TalkBack pass on Record, wrap-up and Home.

Rough total: ≈ 11–12 days of agent work, phases 1–5.
