# Grove design system: spec (2026-11-29)

Status: agreed (round 1 of `design/grove/grove.html`, picks in
`design/grove/decision.md`). Not implemented yet; plan:
`2026-11-29-grove-ui-plan.md`.

Grove keeps this palette by decision 7A of the 2026-12-06 round (`docs/superpowers/specs/2026-12-06-design-system-design.md`); Prune's ink is plum.

Grove's phone edition of the desktop's "one ink on paper" system
(`2026-11-17-design-system.md`), as proposed in the UI/UX audit
(`2026-11-29-pollen-ui-ux-audit.md` §4) and settled by the mockups. The
mockup page is the visual reference; where this text and the page disagree,
the page wins on layout and this text wins on rules.

## 1. Rules

1. **Paper, not glass.** Opaque surfaces; depth by tonal step or a 1 dp
   hairline. No shadows, blur or translucent scrims in Grove's own UI.
   Confirmations happen inline (a card with a status rule), not in dimmed
   dialogs. System dialogs (biometric, permission) are the platform's.
2. **One ink.** Grove's ink is **green** (D8). It marks only where input
   goes or what is live: Record (idle), the caret and focus ring, an on
   switch, today's mood mark, mood marks, the played part of the scrubber
   and waveform, the playing sentence's time, the "Saved" check. Everything
   else is achromatic.
3. **Emphasis by inversion.** A selected chip, mood cell, nav item or
   today's weekday is an `inverseSurface` plate with `onInverseSurface`
   text and a check icon (chips).
4. **Status is hue-fixed text.** `error` (also: recording, the Stop button,
   destructive actions), `warning` (Interrupted, sync waiting,
   notifications off, no recovery key), `info` (weekly review banner).
   **No `success` colour in Grove**: in light mode it is the ink's green,
   so "Saved" is drawn in ink.
5. **Mood is ink height, never red→green.** Five steps, bar height only.
6. **One family.** IBM Plex Sans Arabic for all text (its Latin is Plex
   Sans, same metrics), IBM Plex Mono for literal data (fingerprint, file
   names). Latin digits for every time and duration (`Locale.ROOT`), which
   are tabular in Plex.
7. **Content direction per paragraph.** Every text style uses
   `TextDirection.Content` and `TextAlign.Start`: an Arabic sentence aligns
   right and an English one left in the same list, whatever the UI locale.
   Layouts use start/end, never left/right; back and chevron icons are
   auto-mirrored. `android:supportsRtl="true"`.

## 2. Colour

Source of truth: `palettes.catppuccin.{light,dark}` in `modules/theme.nix`
(D1). A generator renders the roles to Android colour resources (§6); no
hex in Kotlin.

| role | light | dark | used for |
|---|---|---|---|
| `surface` | `#eff1f5` | `#1e1e2e` | screen background |
| `surfaceContainerLow` | `#e6e9ef` | `#181825` | cards, paper buttons, widget |
| `surfaceContainer` | `#ccd0da` | `#313244` | disabled fills |
| `surfaceContainerHigh` | `#bcc0cc` | `#45475a` | tracks (level, scrubber, switch off), keyboard-like panels |
| `fg` | `#4c4f69` | `#cdd6f4` | text, icons |
| `fgMuted` | `#56586d` | `#a6adc8` | supporting text, section headers, leading icons |
| `fgFaint` | `#7c7f93` | `#9399b2` | placeholders, "no mood" dot, old waveform bars; never body text |
| `hairline` (26 % fg) | mixed | mixed | card and chip borders, separators |
| `hairlineStrong` (42 %) | mixed | mixed | unplayed waveform bars, menu border |
| `tint10` | mixed | mixed | playing sentence plate, pressed state |
| `inverseSurface` / `onInverseSurface` | `#4c4f69` / `#eff1f5` | `#cdd6f4` / `#1e1e2e` | selection plates, snackbar |
| **ink** `accent` = `selection` = `accentText` | **`#297816`** | **`#a6e3a1`** | §1.2 |
| `onAccent` | `#eff1f5` | `#11111b` | text/icons on ink (4.9:1 / 12.6:1) |
| `error` / `onError` | `#ce0436` / `#eff1f5` | `#f38ba8` / `#11111b` | recording, Stop, destructive |
| `warning` | `#af4816` | `#fab387` | |
| `info` | `#135cea` | `#89b4fa` | |

Grove's light ink is Latte green stepped to text grade (`#297816`: 4.9:1 on
`surface`, 3.6:1 on `surfaceContainer`), the same value as the palette's
light `success`; dark is Mocha green. Grove declares it as its own accent
override (`accentName = "green"` plus the stepped light value) next to the
palette, so Pollen keeps lavender. Launcher icon colours come from the same
generated file (the light icon ink moves from `#3b9628` to `#297816`; check
it at 36 px).

M3 mapping (`GroveTheme`): `primary`/`onPrimary` = ink/onAccent;
`primaryContainer` = `surfaceContainerHigh`/`fg`; `secondaryContainer` =
`inverseSurface`/`onInverseSurface`; `surface*`, `outline`,
`outlineVariant`, `error`, `inverse*` = same-name roles; `surfaceTint` =
`surface` (no tonal tint). Extras not in M3 go in a `GroveColors`
CompositionLocal: `fgFaint`, `hairline`, `hairlineStrong`, `tint10`,
`warning`, `info`.

"Follow wallpaper" (later, opt-in): Material You's dynamic scheme mapped
onto the same roles; the mockup's Colours switch shows a sample.

## 3. Type

Fonts bundled in `apps/phone/core/src/main/res/font/`: Plex Sans Arabic
400/500/600, Plex Mono 400, copied from nixpkgs `ibm-plex` by the
generator (§6), OFL text alongside. Weights 400/500/600 only.

| token | M3 slot | sp size / line | weight | use |
|---|---|---|---|---|
| `display` | `displayMedium` | 48 / 56 | 400 | record timer |
| `headline` | `headlineSmall` | 24 / 32 | 500 | Home title, "Saved · 3:24", review prompt |
| `title` | `titleLarge` | 20 / 28 | 500 | top-bar titles, status-block titles |
| `titleSmall` | `titleMedium` | 16 / 24 | 500 | "How do you feel?", wrap-up sections |
| `body` | `bodyLarge` | 16 / 24 | 400 | list primary line, transcript, settings rows |
| `reading` | — | 17 / 28 | 400 | typed entry text, Write editor |
| `bodySmall` | `bodyMedium` | 14 / 20 | 400 | supporting text, excerpts |
| `label` | `labelLarge` | 14 / 20 | 500 | buttons, chips, section headers |
| `caption` | `labelMedium` | 12 / 16 | 400 | times, durations, week-strip weekdays, top-bar subtitles |
| `mono` | — | 14 / 20 (17 / 28 for the fingerprint) | 400 | fingerprint grouped in fours, PEM, file names |

## 4. Space, size, shape, motion

```
space      2 · 4 · 8 · 12 · 16 · 24 · 32 · 48 dp; gutter 16; section header 20 above / 6 below
touch      48 min; 56 primary (Record/Write bar, Done, play); 96 Stop (record, review)
top bar    64 high; 48 icon buttons; title start-aligned
row        min 56; padding 10–12 / 16; leading icon 24 (20 in entry rows) in fgMuted
radius     control 8 (buttons, chips, mood cells, inputs, snackbar) · panel 12 (cards,
           banners, menus) · pill (record/play circles, switches, nav indicator); widget = system radius
border     hairline 1 · focus/active input 2 in ink · status rule 3 on the start edge (banners,
           inline confirmations)
elevation  none: card = surfaceContainerLow + hairline; paper button the same; pressed = tint10
motion     fast 90 ms (press, select) · base 170 (screen fade-through, expand) · slow 210
           (wrap-up reveal); 0 when the system animator scale is 0
haptics    start LONG_PRESS · stop CLOCK_TICK · saved CONFIRM · mark CLOCK_TICK
```

## 5. Components (in `nixconf.core.ui`, shared with Pollen later)

| component | spec |
|---|---|
| `GroveTheme` | colours §2, type §3, shapes; `GroveColors`, `Space`, `Motion` locals. Pollen keeps `NixconfTheme` until its own pass, then gets the same theme with lavender ink. |
| `Screen` | edge-to-edge `Scaffold`: `safeDrawing` insets, top-bar slot, optional bottom bar, `imePadding`, vertical scroll by default |
| `TopBar` | nav icon (back/close), title (+ optional caption subtitle), ≤ 2 actions + overflow; an action may carry a 8 dp `warning` dot (sync glyph) |
| `InkButton` / `PaperButton` / `QuietButton` / `DangerButton` | ink fill (one per screen) / low + hairline / text only (in `error` for destructive) / `error` fill, only inside a confirmation |
| `RecordButton` | circle 56 or 96: idle ink + mic, starting `surfaceContainer` + spinner (disabled), recording `error` + stop square |
| `ChoiceChip` | 36 high, hairline; selected = inversion plate + check; `Role.Checkbox` (words) or `RadioButton` (day) |
| `AddChip` | dashed hairline, `fgMuted`, "+ Add" |
| `MoodScale` | 5 cells (≈ 56 × 52) in a `selectableGroup`, each an ink bar of height 4 + (n−1)·4.5 dp; selected = inversion plate with an `onInverse` bar; captions "low" / "good"; semantics "Mood 4 of 5" (D2) |
| `MoodMark` | inline bar (4 × 4–20 dp) in ink; a `fgFaint` dot for "entry without mood"; dashed outline for a model guess (later) |
| `WeekStrip` | 7 columns: mark (≤ 24 dp) over the weekday initial; today on a 28 × 24 inversion plate; one semantics node per day ("Thursday, 2 entries, mood 3 of 5") |
| `EntryRow` | kind icon · time (tabular) · duration / Interrupted (`warning`) / words / "about …" / "Imported" in `bodySmall fgMuted` · trailing `MoodMark`; second line: one-line excerpt (D7), content direction |
| `DayHeader` | "Today", "Yesterday", "Thu 26 Nov", "12 Mar 2025" (year only when not this year), `label fgMuted` |
| `Waveform` | bars 2 dp apart, radius ≤ 2; record screen: last ~14 bars ink, older `hairlineStrong`; entry: played ink, rest `hairlineStrong`; decorative semantics |
| `PlayerBar` | docked: hairline top, scrubber (4 dp track `surfaceContainerHigh`, played ink, 16 dp ink thumb), elapsed/total caption, row: speed · −10 s · play/pause 56 ink · +10 s · overflow |
| `TranscriptLine` | time caption (30 dp column, `fgFaint`; ink + 500 when playing) + sentence `body`; playing sentence on a `tint10` plate, radius 8; tap = play from there |
| `Banner` | low + hairline, radius 12, 3 dp status rule on the start edge, icon, one line, underlined action |
| `InlineConfirm` | `Banner` shape with title, body, Quiet/Paper + Ink/Danger buttons end-aligned (discard text, remove key) |
| `StatusBlock` | centred 48 dp icon (stroke 1.4), title, body, ≤ 2 actions: empty / locked / needs mic / error |
| `Snackbar` | inversion plate, radius 8, 48 high, one underlined action (Undo), 5 s, above the bottom bar |
| `SettingsRow` | leading icon, title, supporting line, trailing chevron / switch / value; whole row is the target |
| `Switch` | 52 × 32 pill; on = ink track, `onAccent` thumb 24; off = high track, 2 dp outline ring, 16 dp outline thumb |
| `DiaryTextField` | existing `EditText` styled from tokens: Plex typeface, `reading` size, no underline, `textDirection = FIRST_STRONG`, ink caret/selection |

Icons: Material Symbols Rounded vectors (weight 400, 24 dp, fill 0; fill 1
only for live/selected), vendored into `core/src/main/res/drawable/`:
mic, mic_off, stop, play_arrow, pause, replay_10, forward_10, arrow_back,
close, edit, more_vert, tune, search, check, chevron_right, expand_more,
calendar_today, schedule, key, lock, visibility_off, notifications,
notifications_off, ios_share, headphones, smartphone, cloud, cloud_off,
image, add, graphic_eq, chat, delete, warning, info, history,
calendar_view_week, drag_indicator, list, and for photos photo_camera,
photo_library, flash_on, flash_off, flash_auto, refresh, no_photography,
broken_image, and for paper entries description (a page) and stacks (the
"read in" row). Plus Grove's own glyph (the
icon's three trees, one colour) for nudge notifications: `ic_stat_grove`,
in `:grove` next to the launcher layers (it is Grove's, not shared).

## 6. Palette and font generation

A flake app `phone-design` renders, from `self.palettes.catppuccin` and the
Grove accent override, `apps/phone/core/src/main/res/values{,-night}/palette.xml`
(`<color name="paper_surface">…`, one per role in §2, header "generated,
don't edit") and copies the four font files and `OFL.txt` from nixpkgs
`ibm-plex`. A check `checks.phone-design` fails when the checked-in files
differ from a fresh render (the `design-contrast` pattern) and runs the
contrast contract on the Grove ink pairs. Gradle and CI stay Nix-free.

## 7. Screens (pointers to the mockup)

- **Record (B Tape)**: route chip top-end ("Earbuds" / "Phone mic", from
  `MicRoute`), lock caption when keyguarded, timer `display`, date caption,
  waveform 328 × 120, Stop 96 centred in the bottom third with "Stop"
  label, Mark 56 paper circle to its end. States: starting, recording,
  over lock screen, long, needs mic, error.
- **Wrap-up (A)**: check in an ink circle + "Saved · m:ss" + caption
  "Sun 29 Nov · 21:12 · on this phone"; "How do you feel?" + "Optional";
  `MoodScale`; word chips + Add; "About when?" Today (preselected) /
  Yesterday / Pick a date; bottom: Discard (quiet error, only when
  duration < 5 s and not yet synced, D4) and Done (ink, 56). Back/Home =
  Done. Save failure = error `Banner` under the header.
- **Home (A Journal)**: top bar "Grove" (`headline`) + Search + Settings
  (+ cloud glyph with warning dot when sync waits); week strip + caption
  "This week · N entries"; day-grouped `EntryRow`s; bottom bar Record (ink,
  fills) + Write (paper). Empty, locked, failed = `StatusBlock` with the
  bottom bar still usable. Hide → `Snackbar` "Entry hidden · Undo". Later:
  weekly-review info `Banner` at the top on review day; "A year ago today"
  card above the list.
- **Entry (B Docked)**: top bar back + weekday date + caption "21:12 · 3:24"
  + overflow (Change day, Share audio, Hide); meta chips (mood mark +
  words, mic route, Edit); body = transcript lines, or before transcripts
  the whole-entry waveform + "No transcript yet…" caption; `PlayerBar`
  docked. Edit opens the wrap-up panel inline as a card with Done. Typed
  entries: meta chips + text in `reading`, no player.
- **Write**: close · "New entry" · Save (ink text, `fgFaint` when empty);
  hairline; editor; close with text → `InlineConfirm` "Discard this
  entry?" (Discard / Keep writing); Save → wrap-up with "Saved" + caption
  "… · 38 words".
- **Settings**: sections Reminders (daily, weekly with switches; row tap
  opens the M3 time picker), Capture (Mood words, Microphone), Privacy
  (Recovery key with fingerprint preview, Hidden entries with count), Sync
  ("Not set up · Entries stay on this phone" until D0b), Data (Export
  encrypted backup); version caption. Sub-screens: Recovery key (set /
  none / remove confirm), Mood words (reorder, remove, add field), Hidden
  entries (Unhide), Sync (later).
- **Surfaces**: tile label "Grove", subtitle "Tap to record" /
  "Recording · tap to stop" (a tap while recording stops); recording
  notification: Grove ink small icon on `error`, chronometer, content
  intent → record screen, Stop; nudges with the Grove glyph, Record /
  Later; widget 1×1 Record (paper, ink mic circle, label) resizing to 2×1
  Record + Diary; recording state shows a stop square on `error` and the
  elapsed time at the last update.
- **Icon (A Three trees)**: 108 dp canvas, ground line `fg` 48 × 4 at
  y 75; outlined `fg` trees (r 7 at 40,55 and r 6 at 68,57.5, stroke 3,
  trunks 3 wide); centre trunk 3 × 30 and ink canopy r 11 at (54,42).
  Monochrome layer: the same shapes in one colour.

## 8. Copy

As on the mockup page; changes from today's strings: "How are you?" →
"How do you feel?"; "Now/Today" → "Today" (default); "Write instead" →
"Write"; "Export sealed entries" → "Export encrypted backup"; "Paste
recovery key (PEM)" → "Paste from clipboard"; "Fingerprint: …" →
"Fingerprint" card; "Got it" → "Dismiss"; "Open your diary" → "Unlock to
see your entries"; "Change time" → row tap; "Diary" (tile, widget) →
"Grove" (tile) / "Record" (widget); "About: recorded day" → nothing;
"Mood: 3 (heavy)" → mood mark + "heavy". Notification and tile copy stays
content-free.
