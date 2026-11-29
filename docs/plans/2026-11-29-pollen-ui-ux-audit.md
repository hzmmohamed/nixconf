# Pollen UI/UX audit: Diary + dictation keyboard, and a shared design system

2026-11-29. Read-only review of `apps/phone/` on `voice-diary-design` (PR #23)
at `40837a2`. **Audited from the code only**: nothing was built or run, so
on-device layout (insets, status-bar icon colours, font scaling) is inferred
from the code and the platform rules for `targetSdk 36` and marked *verify*
where it matters. No diary entries were read; there are none in the repo.

Paths are relative to `apps/phone/app/src/main/java/nixconf/phone/` unless
they start with `res/`, `AndroidManifest.xml` (both under
`apps/phone/app/src/main/`) or `docs/`/`modules/`.

Builds on, and does not repeat:
- `docs/plans/2026-11-23-phone-app-ux-audit.md` (keyboard round 1, F-numbers)
  and `2026-11-24-pollen-keyboard-audit-and-ideas.md` (round 2, N-numbers).
  Keyboard *behaviour* findings live there; this audit covers the keyboard's
  look and the parts it shares with the Diary.
- `docs/plans/2026-11-17-design-system.md`: the desktop's "one ink on
  paper" system (roles, contrast contract, IBM Plex, 4 px scale, motion). The
  proposal below is that system translated to a phone, not a new one.
- `docs/plans/2026-11-28-voice-diary-design.md` §5.4–5.7, 5.11, 5.16, 5.17
  (what the Diary is meant to become).

Structure: 1. what exists · 2. findings ranked by impact · 3. flow walk-throughs ·
4. proposed design system · 5. screen-by-screen redesign · 6. phased plan ·
7. open decisions.

## 1. Inventory

### 1.1 Surfaces and states

| Surface | Where | States in code |
|---|---|---|
| Record screen (over the lock screen) | `diary/RecordActivity.kt` | needs-mic · starting · recording (timer, level) · mood · about-when · error · "couldn't save" line |
| Diary home | `diary/ui/DiaryActivity.kt` `HomeScreen` | loading · locked · failed · loaded (empty / list) · key banner · unreadable-count line |
| Entry | `EntryScreen` | loading · locked · failed · loaded (spoken: play/pause + time; typed: text) · mood edit (inline picker) · about edit · hide · action-failed line |
| Write (typed entry) | `TypedEntryScreen` | editing · saving · save failed |
| Settings | `SettingsScreen`, `NudgeSettingsSection` | recovery key (paste / fingerprint) · notifications-off row · daily + weekly reminders · hidden entries · export (idle / exporting / failed) |
| Hidden entries | `HiddenScreen` | empty · list with Unhide · action-failed line |
| Mood picker | `diary/ui/MoodPicker.kt` | 1–5 chips · six word chips · Skip / Save |
| Week strip | `diary/ui/WeekStrip.kt` | 7 columns: weekday + mean mood digit, `·`, or blank |
| QS tile | `diary/RecordTile.kt` | inactive / active (recording) |
| Widget | `diary/RecordWidget.kt`, `res/layout/record_widget.xml` | one button, no states |
| Recording notification | `diary/DiaryService.kt:122` | fixed title + Stop |
| Nudge notifications | `diary/Nudges.kt:436` | daily (Record, Later), weekly (opens Diary, Later) |
| Pollen app screen (hub) | `ui/MainActivity.kt` | Diary card · Keyboard · Profile · Model · Update · drafts |
| Keyboard panel | `ime/Panel.kt`, copy in `ime/PanelText.kt` | idle · recording · finishing · done · kept · drafts list · password/diary field |

### 1.2 Tokens and theme today

- **Colour**: `ui/Theme.kt` uses `dynamicLight/DarkColorScheme` (wallpaper
  Material You) and nothing else, "no colours of our own". The launcher icon
  is the only thing that uses the repo palette (`res/values{,-night}/colors.xml`,
  Catppuccin Latte/Mocha by hand). So the icon is lavender ink on paper and
  the app is whatever the wallpaper says.
- **Type**: `MaterialTheme` default typography (Roboto / system font). No
  font resources. Explicit sizes only in the keyboard (`28.sp` mic glyph,
  `20.sp` ⌫ and ↵, `14.sp` enter label: `ime/Panel.kt:302,461,506`).
- **Shape**: M3 defaults, plus `CircleShape` mic, `RoundedCornerShape(50)`
  tier chip, `RoundedCornerShape(8.dp)` delete key, `RoundedCornerShape(2.dp)`
  level meter.
- **Spacing**: literal `dp` everywhere: 4, 8, 12, 16, 24 (on a 4 dp grid, but
  ad hoc per screen: Settings `spacedBy(16)`, Entry `spacedBy(12)`, About
  `spacedBy(8)`).
- **Elevation**: M3 `Card` (filled, no shadow), fine.
- **Motion**: none. Screen swaps are instant (`when (screen)`), no
  `AnimatedContent`, no predictive back.
- **Icons**: none. Unicode glyphs `⌨ ● ■ ⌫ ↵ ✓ ·` in the keyboard and week
  strip; the mic vector `res/drawable/ic_stat_mic.xml` (tile, widget,
  notifications) is the only icon.
- **Window theme**: `@android:style/Theme.Material.NoActionBar` (the dark
  platform theme) for the application, RecordActivity and DiaryActivity
  (`AndroidManifest.xml:25,70,90`).
- **Strings**: Diary copy is in `res/values/strings.xml` (good). The keyboard
  (`ime/PanelText.kt`), the hub (`ui/MainActivity.kt`) and the diary's own
  failure messages (`diary/DiaryRecording.kt:30-33`, `diary/DeviceKeys.kt:54`)
  are Kotlin string literals.
- **Insets**: no `WindowInsets`, `safeDrawing`, `systemBarsPadding`,
  `imePadding` or `enableEdgeToEdge()` anywhere in the app.
- **RTL**: no `android:supportsRtl`; no `textDirection` set on any style.
- **Dependencies**: Compose BOM 2025.12.01, material3, activity-compose. No
  navigation, no icons artifact, no screenshot testing.

What is good and should stay: Diary copy in resources; content-free
notification and tile copy; `FLAG_SECURE` on both diary activities; the
single unlock prompt owner; every action failure has a short fixed message;
the keyboard's semantics work (live region, state descriptions, mic
description, glyphs cleared from semantics); haptics; fixed panel height.

## 2. Findings, ranked by impact

Impact = how often it bites × how bad it is. **P1** breaks or hides
something on every use or loses trust; **P2** friction or confusion on
every use; **P3** polish and consistency.

| # | P | Area | Where | Finding | Recommendation |
|---|---|---|---|---|---|
| U1 | P1 | All screens | every `setContent`; `AndroidManifest.xml:25,70,90` | **No inset handling at `targetSdk 36`.** Android 15+ forces edge-to-edge for apps targeting 35+, and Android 16 removed the opt-out. Content starts at y = 0: the Diary title and the "Back" buttons sit under the status bar, the last list row and Export under the gesture bar. The window theme is the *dark* `Theme.Material`, so in light mode the status-bar icons are light on a light surface, and every launch flashes a dark window first. *Verify on device* (it is probably part of "the UI has a lot to be improved"). | `enableEdgeToEdge()` in every activity; a `Scaffold`/`PollenScreen` that applies `WindowInsets.safeDrawing`; `imePadding()` on Write and the recovery-key field; window theme `Theme.Material.Light.NoActionBar` with a `values-night` override (or `Theme.DeviceDefault.DayNight`), with `windowBackground` = `surface`. For the IME: pad the panel by the navigation-bar inset (*verify* on gesture navigation). |
| U2 | P1 | Settings, Entry | `DiaryActivity.kt:722`, `:627` | **Settings and Entry are plain `Column`s with no scroll.** Settings stacks about 13 controls with 16 dp gaps (≈ 800 dp), more than a phone's height once the status and nav bars are taken out; with the keyboard open to paste the recovery key, or a larger font, **Hidden entries and Export fall off the bottom and can't be reached**. A long typed entry overflows the Entry screen and pushes Mood/About/Hide off screen. | `verticalScroll` (or `LazyColumn`) on both, inside the inset-aware scaffold; the destructive or rare actions move into rows (§5.6). |
| U3 | P1 | Capture wrap-up | `RecordActivity.kt:203-221`, `MoodPicker.kt:55-75`, `:277-295` | **After Stop, two screens, and the user is never told the entry is safe.** Stop → "How are you?" (1–5 chips with no anchors: is 1 good or bad?) → Skip/Save → "About when?" with **Now** (filled) vs **Today** (outlined), which mean the same thing for nearly every entry (`null` = "the recorded day" vs `About.Day(today)`) → the activity just closes. Minimum 3 taps after Stop; no "Saved · 1:42"; the about step has no Skip, so "Now" is a disguised skip. | One wrap-up screen: "Saved · 1:42" first (the entry is already on disk), then mood (anchored scale + words) and "about" (chips, default selected) on the same screen, one **Done**. Stop → Done = 2 taps; nothing chosen = nothing stored, as today. §5.2. |
| U4 | P1 | Record screen | `RecordActivity.kt:257-274` | **The record screen is built like a form, not a capture tool.** Timer top-left in `displayMedium`, a `LinearProgressIndicator` as the level meter (TalkBack reads it as a progress percentage), and Stop as a default-size `Button` at the top, far from the thumb, on a screen used one-handed over the lock screen. No sign of which mic is in use although `diary/MicRoute.kt` knows (earbuds vs phone). | Centred timer (tabular), a drawn level line (decorative, as the keyboard's `LevelMeter`), a mic-route chip ("Earbuds" / "Phone mic"), and a 96 dp Stop in the bottom third. §5.1. |
| U5 | P1 | Destructive actions | `DiaryActivity.kt:667-674`, `:730-733` | **Hide is instant, and Remove recovery key is instant.** Hide pops back to Home with the entry gone and no undo (it is reachable again only via Settings → Hidden). Removing the recovery key silently means every later entry is readable *only* on this phone (lost phone = lost entries) — the most consequential tap in the app has no confirmation and the same weight as "Change time". | Hide → back to Home with a snackbar "Entry hidden · Undo" (5 s). Remove key → a confirmation that says what it means ("New entries will only open on this phone"), destructive styling. |
| U6 | P2 | Home list | `DiaryActivity.kt:482-516`, `:987-990` | **Entries can't be told apart.** A row is "Fri 27 Nov / 1:42 / Spoken / Mood: 3". No time of day (two entries the same evening look identical), no year (an entry backfilled from 2023 reads as this year's), no excerpt even for typed entries, a flat list with no day grouping, the word "Spoken" on every row. Hidden entries (`HiddenScreen`) show the date alone. | Day-grouped list ("Today", "Yesterday", "Thu 26 Nov", "12 Mar 2025") with rows: time · kind icon · duration · mood mark, plus a one-line excerpt for typed entries (transcripts later). §5.3. |
| U7 | P2 | Identity, colour | `ui/Theme.kt`, `res/values*/colors.xml` | **The app has no visual identity of its own.** Material You takes the wallpaper's hue, so the lavender launcher icon, the desktop (Catppuccin, "one ink on paper") and the app disagree; filled primary buttons, tinted cards and chip containers make every screen look like a stock M3 sample. Status colours (error) are the wallpaper scheme's, not the contract's hue-fixed roles. | Adopt the repo palette roles (generated from `modules/theme.nix`, §4.2), signature rules from the desktop system; dynamic colour becomes an opt-in later, mapped onto the same roles. |
| U8 | P2 | Type, Arabic | `ui/Theme.kt` (default typography) | **System font and default M3 type scale.** Content is mixed Egyptian Arabic and English; the system's Arabic fallback (Noto Naskh/Sans Arabic on most phones) has a different x-height, weight and rhythm from Roboto, so a mixed line looks like two fonts. No line-height allowance for Arabic marks in small sizes. | IBM Plex Sans Arabic (it carries Plex's Latin with identical metrics, see §4.3) as the app's single text family, the desktop's choice; a phone type scale with Arabic-safe line heights. |
| U9 | P2 | Formatting | `DiaryActivity.kt:799,808,817,821,980-985,992-995`; `RecordActivity.kt:316` | **Raw machine formats in the UI.** Weekly day shows `MONDAY` (enum `name`), times `21:00` via `LocalTime.toString()` (ignores the 12/24 h setting), the about label `About: 2026-11-28` (ISO), "About: recorded day" for the default. Durations use `String.format` with the default locale: in an Arabic locale that yields Arabic-Indic digits, which in Plex Sans Arabic are *proportional*, so a running timer jitters. | One `DiaryFormat` helper: `DayOfWeek.getDisplayName`, `DateFormat.getTimeFormat(context)`, relative day names, year only when not this year; timers and durations with `Locale.ROOT` digits (Latin digits are tabular in Plex, 600 units each). |
| U10 | P2 | Navigation | `DiaryActivity.kt:315-397` | **No back stack and no app bar.** Screens are a single state; system Back always goes Home (`BackHandler`, `:396`) while the on-screen Back on Hidden goes to Settings (`:389`): two different "back"s. Every screen starts with a `TextButton("Back")` rather than a top app bar with an icon; no transitions; no predictive back. | A small screen stack (list of `Screen`, saveable, no new dependency) so Back pops one level everywhere; a `PollenTopBar` (back icon, title, actions); `AnimatedContent` with the motion tokens; `PredictiveBackHandler` later. |
| U11 | P2 | Mood | `MoodPicker.kt:32,55-61`; `WeekStrip.kt:139-149` | **Mood is numbers.** The scale is five digit chips without meaning; the six words are English only (the design says the list is data and editable; the user speaks Egyptian Arabic); the week strip shows a mean digit or `·` under each weekday, with no "today" mark, and TalkBack reads "Mon 3". | Anchored scale (5 cells, end labels, §7 D2), words from a user-editable list that accepts Arabic, the strip drawn as ink marks of mood height (§5.3), each day one semantics node ("Monday, 2 entries, mood 3 of 5"). |
| U12 | P2 | Permissions at capture time | `RecordActivity.kt:113-116` | First tile/widget tap asks for the **microphone and the notification** permission back to back, over the lock screen (where the dialog may not show at all). The hub's Diary card is just an "Open" button: no setup. | A one-time Diary setup in the hub/Diary (mic, notifications, recovery key, add the tile, add the widget) with done states; RecordActivity keeps only the mic fallback. |
| U13 | P2 | Entry detail | `DiaryActivity.kt:627-675` | Playback is Play/Pause and "0:12 / 1:30": no seek bar, no ±10 s. The about edit offers Now/Today/Yesterday but not **Pick a date** (RecordActivity has it: two "about" UIs that differ). Mood edit swaps the summary for a full picker inline with its own Skip/Save. "Edit mood", "About", "Hide" are three different control types. | A player card (play/pause, slider, elapsed/total, ±10 s), one shared `MoodPanel` and `AboutChips` used by both capture and edit, Hide in the top bar overflow. §5.4. |
| U14 | P2 | Typed entries | `DiaryActivity.kt:904-942` | Write has no app bar or back affordance other than Cancel next to Save, no about/mood step (spoken entries get both), loses the text on Back without asking, and the saved text can't be edited. The field is a platform `EditText` (correct, for `IME_FLAG_NO_PERSONALIZED_LEARNING`) whose font, padding and underline don't match anything else. | Full-screen editor with top bar (close · Save), the shared wrap-up after Save, a discard confirmation when there is text, the `EditText` styled from tokens (Typeface from the Plex family, no underline, `textDirection = FIRST_STRONG`). Editing saved text: later, as a correction record. |
| U15 | P2 | Widget, tile, notification | `res/layout/record_widget.xml`, `res/xml/record_widget.xml`, `diary/RecordTile.kt:255-259`, `diary/DiaryService.kt:122-133` | The widget is a square `Button` on `colorBackground`: no system corner radius, no preview in the widget picker, no description, label "Diary" (not what it does). The tile has no subtitle (API 29+): it can't say "Recording". The recording notification has **no content intent** (tapping it does nothing; the only way back to the record screen is the tile/widget), no chronometer, no accent. | Widget: rounded (`system_app_widget_background_radius`), paper + ink mic, "Record" label, `previewLayout` + `description`, a "Recording" state. Tile: subtitle "Tap to record" / "Recording · tap to stop"; while recording, a tap stops. Notification: content intent → RecordActivity, `setUsesChronometer`, `setColor(accent)`. §5.7. |
| U16 | P2 | Launcher | `AndroidManifest.xml:86-95` | **Two identical icons in the launcher**: Pollen and Diary both show the Pollen grain. | A Diary icon of its own now (it is also the icon of a future split app): same "one ink on paper" construction, §5.8. |
| U17 | P3 | States | `DiaryActivity.kt:446-477,525-530` | Loading is a spinner at the top-left; Locked is a sentence + button; Failed a red sentence; Empty "No entries yet". Four ad-hoc layouts; empty Home doesn't say what to do. The key banner is plain red text in a `Row` with "Got it". | One `StatusBlock` (icon, title, body, action) for empty/locked/failed; a `Banner` component (paper card, status hairline, icon, action). |
| U18 | P3 | Hierarchy | `DiaryActivity.kt:765-779` | In Settings the most prominent control (filled primary button) is **Export sealed entries**, the rarest action; "Hidden entries" is an outlined button; reminders are titles + rows + separate "Change time" buttons. | Settings as grouped list rows (title, supporting text, trailing switch/chevron); tap the row to change the time. §5.6. |
| U19 | P3 | Copy | `res/values/strings.xml` | Jargon and vague labels: "Write instead", "Export sealed entries", "Paste recovery key (PEM)", "About: recorded day", "Got it", "How are you?" (generic), "Open your diary" vs "Unlock to see your diary", "Pick a date" vs "Change time". Recovery-key errors show the exception's message (`DiaryActivity.kt:748`). | Copy table in §5.9. |
| U20 | P3 | Accessibility | `RecordActivity.kt:271`, `WeekStrip.kt:139`, `MoodPicker.kt:56`, `ime/Panel.kt:147,453` | Level meter as a progress bar; week strip and mood chips without descriptions ("3" read as "3"); keyboard rows are fixed 48 dp `height` (not `heightIn`), so at 200 % font size labels clip, and the top row (Keyboard, language, Auto, tier, drafts) has no room at large sizes. No `Role`/state on the mood scale (it is a single-choice group). | `selectableGroup` + `Role.RadioButton` for the scale; per-day semantics; `heightIn(min = 48.dp)`; top-row overflow into a "more" menu at large font scales; test at 200 % (Android 14 non-linear scaling). |
| U21 | P3 | RTL | `AndroidManifest.xml` | No `supportsRtl`: if the UI is ever offered in Arabic, nothing mirrors. Mixed labels like `About: %1$s` and `Mood: %1$d (%2$s)` with an Arabic word inside can reorder visually. | `android:supportsRtl="true"` now (no visible change in English); `Text` styles with `TextDirection.Content`; wrap user words in `BidiFormatter.unicodeWrap` when embedded in a label; mirrored back/forward icons via `autoMirrored`. |
| U22 | P3 | Keyboard look | `ime/Panel.kt` | Covered as F24/F27 in earlier audits and still open: unicode glyphs (⌨ ● ■ ⌫), two live colours (primary level, error mic), text buttons of mixed weight in the top row. Strings as Kotlin literals (`ime/PanelText.kt`), so no translation and no shared copy with the Diary. | Same tokens and icon set as the Diary (§5.10); strings to resources (keep the pure functions, pass a `Strings` interface for JVM tests). |
| U23 | P3 | Hub | `ui/MainActivity.kt` | The hub is a settings dump: title without top padding (also under the status bar, U1), cards of mixed buttons, four `TextButton`s in a row per draft (F19), a blank `Text("")` as bottom spacer. The Diary card is the first thing but says nothing (no status, no setup). | Hub = setup checklist (with done states) + entry points (Diary, Keyboard) + status rows; drafts in their own screen. §5.11. |

Not findings, checked and fine: notification and tile text never contain
entry content; FLAG_SECURE on diary activities; dark mode follows the system
everywhere; M3 controls give 48 dp touch targets by default
(`minimumInteractiveComponentSize`); the keyboard's live region and haptics.

## 3. Flows walked from the code

Taps counted from the first touch; "→" is a screen change.

**Record from the lock screen (tile)** — today: pull down QS (1) → tile (2)
→ *first time*: mic dialog, notification dialog → recording → Stop (3) →
mood: Skip or chips + Save (4) → about: Now (5) → back to lock screen.
Friction: no confirmation that it saved (U3); Stop small and top-left (U4);
the notification can't bring you back (U15); two permission dialogs at the
worst moment (U12). Proposed: 1 · 2 · Stop (3) · Done (4), with "Saved"
shown at once.

**Record from the widget** — same, with the extra risk that the widget looks
like a plain grey square in the picker (no preview), so it is hard to find
when adding it (U15).

**Record from a nudge** — notification Record (1) → recording; body tap
does the same. Weekly nudge opens the Diary home, which has no review
screen yet (design §5.6): it lands on the list with nothing about "review".
Proposed: the weekly nudge opens Record with a "How was your week?" prompt
until the Review screen exists.

**Open the diary, list, play** — launcher Diary (1) → biometric (2, once per
300 s) → Home → row (3) → Entry → Play (4). Friction: rows indistinct (U6),
no seek (U13), no time of day anywhere.

**Edit mood / date** — Entry → Edit mood (1) → picker inline → Save (2..);
About → Now/Today/Yesterday (one tap each, no feedback but the label text
changes, no Pick date) (U13).

**Hide / unhide** — Entry → Hide (1) → gone, back on Home, no undo; unhide:
Home → Settings → Hidden entries → Unhide on a date-only row (U5, U6).

**Typed entry** — Home → Write instead → type → Save → Home. No about/mood,
Back loses the text (U14).

**Export** — Settings → Export sealed entries → share sheet with a zip.
Works locked (good). Status text "Exporting…" appears under the button,
possibly off-screen (U2).

**Recovery key paste** — Settings → paste a PEM into a growing text field →
Save → "Fingerprint: …" in body text. The fingerprint is a long hex string
in a proportional font, hard to compare with `diary-recovery-key.sh`'s
output; Remove has no confirmation (U5).

**Reminders** — Settings → switch + separate "Change time" button → platform
`TimePickerDialog` (not M3, doesn't follow the theme); weekly: switch, time
button, day button showing `MONDAY` (U9, U18).

**Keyboard dictation** — covered in the earlier audits; visually, the panel
and the Diary share nothing but Material defaults (U22).

## 4. Proposed design system: "one ink on paper", phone edition

### 4.1 Principles (the desktop's five rules, applied to touch)

1. **Paper, not glass.** Opaque surfaces; depth by tonal step
   (`surface` → `surfaceContainerLow` → `surfaceContainer`) or a 1 dp
   `outlineVariant` hairline. No shadows, no blur, no translucent scrims in
   our own UI: steps happen *inline or as full screens*, not bottom sheets
   over a dimmed page. (System dialogs and the biometric prompt are the
   platform's; leave them.)
2. **One ink, where input goes or what is live.** The accent marks: the
   primary capture action (Record), the level line while recording, the
   focus ring, the caret and selection, an active switch, today in the week
   strip, mood marks. Everything else is achromatic. Ink as a fill only via
   `selection`/`onSelection` (≥ 4.5:1 text).
3. **Emphasis by inversion.** A chosen chip or option (mood cell, about
   chip, selected word) is an `inverseSurface` plate with `onInverseSurface`
   text (≥ 7:1), not a tinted container.
4. **Status is text-grade and hue-fixed.** `error`, `warning`, `success`,
   `info` come from the contract and never from the wallpaper; recording is
   `error` (as the desktop dictation overlay's dot). Mood is **never**
   coloured red→green: it is ink intensity/height, not status.
5. **One family, one rhythm.** IBM Plex (Sans Arabic for text, Mono for
   literal data), the 4 dp scale, two radii, motion ≤ 210 ms and only for
   reveals and state changes.

### 4.2 Colour: roles from `modules/theme.nix`, generated, not hand-copied

Source of truth: `self.palettes.catppuccin.{light,dark}` (already the
contract-checked roles; `checks.design-contrast` guarantees the pairs).

- **Generator**: a small flake app `phone-palette` renders the roles to
  `apps/phone/design/src/main/res/values/palette.xml` and
  `values-night/palette.xml` (`<color name="pollen_surface">…`), checked in,
  with a header saying "generated, don't edit". A flake check
  `checks.phone-palette` fails when the checked-in files differ from a
  fresh render (same pattern as `design-contrast`). Gradle stays Nix-free;
  CI needs nothing new; the launcher icon's `icon_*` colours come from the
  same file instead of the hand-synced `colors.xml`.
- **Mapping into Compose** (`PollenTheme`): M3 `ColorScheme` filled from the
  roles so stock components look right, plus `PollenColors` (a
  `CompositionLocal`) for roles M3 lacks.

| M3 slot | role | why |
|---|---|---|
| `primary` / `onPrimary` | `selection` / `onSelection` | filled ink buttons need the ≥ 4.5 text pair, not `accent` |
| `primaryContainer` / `onPrimaryContainer` | `surfaceContainerHigh` / `fg` | no tinted containers |
| `secondaryContainer` / `onSecondaryContainer` | `inverseSurface` / `onInverseSurface` | selected `FilterChip`, nav indicator = inversion |
| `surface*`, `onSurface`, `onSurfaceVariant` | same-name roles (`onSurfaceVariant` = `fgMuted`) | |
| `outline` / `outlineVariant` | `outline` / `outlineVariant` | |
| `error` / `onError` | `error` / `onError` | hue-fixed |
| `inverseSurface` / `inverseOnSurface` | same roles | |
| `surfaceTint` | `surface` | turns off M3 tonal elevation tint |
| `PollenColors` extras | `accent` (ink as a rule/glyph), `accentText`, `fgFaint`, `warning`, `success`, `info` (+ `on*`), `hairline`, `tint10`/`tint16` | |

- **Dynamic colour** becomes a later opt-in ("Follow wallpaper"): the Material
  You scheme mapped onto the *same roles* and stepped for contrast, like the
  desktop's wallpaper source. Default: the palette, so the phone matches the
  desktop and the icon.
- **Never hex in Kotlin**: components read roles; the only hex lives in the
  generated XML.

### 4.3 Typography

**Choice: IBM Plex Sans Arabic as the single text face, IBM Plex Mono for
literal data.** Checked on `ibm-plex` 1.1.0 from nixpkgs (the desktop's font
package):

- Plex Sans Arabic carries the Plex Latin set (U+0020–007E, U+00A0–00FF and
  more) with the **same metrics as Plex Sans** (x-height 516, cap height 698
  per 1000 em). One family therefore renders a mixed "ابني flake جديد" line
  in one voice, with no per-script fallback chain, which Compose's
  `FontFamily` can't express anyway. (Fallback for Latin Extended
  characters goes to the system font; acceptable. If it ever matters,
  `Typeface.CustomFallbackBuilder` (API 29+) chains Plex Sans → Plex Sans
  Arabic, wrapped with `FontFamily(Typeface)`.)
- Latin digits are tabular by default (all 600 units) in both faces, so
  timers don't jitter without `tnum` (neither face has the feature).
  Arabic-Indic digits are proportional: hence `Locale.ROOT` digits for
  timers (U9).
- Same family as the desktop (`2026-11-17-design-system.md` §2.3), so a
  future shared look between phone, desktop overlay and a web/Diary app is
  free.
- Alternatives considered: **Noto Sans + Noto Sans Arabic** (system on most
  phones, zero APK cost, but two designs, the Roboto/Noto mismatch is what
  makes mixed lines look patched); **Vazirmatn** (excellent Arabic+Latin,
  but Persian-first shapes and not the desktop's); **Readex Pro** (Arabic+Latin
  variable, rounded, friendlier but louder, not in the desktop); **Cairo /
  Rubik** (display-ish, weaker at body sizes).
- Bundle: `res/font/` in the design module, Regular 400, Medium 500,
  SemiBold 600 of Plex Sans Arabic (TTF ≈ 235 KB each) + Plex Mono Regular
  (fingerprints, PEM, file names). ≈ 0.9 MB. OFL 1.1: ship the licence text
  in the module. Copied from the nixpkgs package by the same generator
  script, not downloaded.

**Type scale** (sp; line heights set for Arabic marks: ≥ 1.4 at body,
≥ 1.33 at small sizes; weights 400 / 500 / 600, bold never):

| token | M3 slot | size / line | weight | use |
|---|---|---|---|---|
| `display` | `displayMedium` | 48 / 56 | 400 | record timer |
| `headline` | `headlineSmall` | 24 / 32 | 500 | screen title on Home/Record |
| `title` | `titleLarge` | 20 / 28 | 500 | top bar titles, entry date |
| `titleSmall` | `titleMedium`/`titleSmall` | 16 / 24 | 500 | section headers, day headers |
| `body` | `bodyLarge` | 16 / 24 | 400 | entry text, transcripts, list primary line |
| `bodySmall` | `bodyMedium` | 14 / 20 | 400 | supporting text, settings descriptions |
| `label` | `labelLarge` | 14 / 20 | 500 | buttons, chips |
| `caption` | `labelMedium`/`bodySmall` | 12 / 16 | 400 | timestamps, week-strip weekdays, durations |
| `mono` | — | 14 / 20 | 400 | fingerprint, PEM |

Every style sets `textDirection = TextDirection.Content` (each paragraph
takes its own direction) and `textAlign = TextAlign.Start`.

### 4.4 Spacing, size, shape, elevation, motion

```
space    xs 2 · sm 4 · md 8 · lg 12 · xl 16 · xxl 24 · xxxl 32 · huge 48   (dp; desktop scale + 48)
gutter   16 (screen side padding) · section gap 24 · row padding 12/16
touch    48 min (every interactive element) · 56 player/primary · 96 record stop
radius   control 8 (buttons, rows, chips' plates, inputs) · panel 12 (cards, banners,
         player; the widget follows the system radius) · pill full (record button,
         switches) → desktop 6/8 scaled for touch; still "two radii"
border   hairline 1 (cards, separators) · focus 2 (ink ring)
elevation none; a card = surfaceContainerLow + hairline; a control = surfaceContainer;
         pressed surfaceContainerHigh; no shadows anywhere
motion   fast 90 (pressed/selected tints) · base 170 (screen change: fade-through;
         expand/collapse) · slow 210 (wrap-up reveal after Stop)
         all through one `PollenMotion` that returns 0 when the system animator scale is 0
haptics  start recording LONG_PRESS · stop CLOCK_TICK · saved CONFIRM (as the keyboard)
```

### 4.5 Icons

Vendored **Material Symbols Rounded** vectors (Apache-2.0) as
`res/drawable/ic_*.xml` in the design module: mic, stop, play, pause,
replay_10, forward_10, settings, arrow_back (auto-mirrored), close, edit,
visibility_off, visibility, lock, calendar, schedule, keyboard, backspace,
keyboard_return, check, more_vert, ios_share, key, notifications, earbuds,
smartphone. Weight 400, grade 0, 24 dp, fill 0 (fill 1 for the live/selected
state only). Not `material-icons-extended` (large, deprecated, and outlined
Material Icons not Symbols). The Diary's own glyph (grain + line, §5.8) also
lives here.

### 4.6 Components (the shared kit)

A Gradle module `apps/phone/design` (`nixconf.pollen.design`), depending only
on Compose; app modules depend on it. Each is small and token-only.

| component | rule |
|---|---|
| `PollenTheme` | colour mapping, typography, shapes; `PollenColors`, `PollenSpace`, `PollenMotion` locals |
| `PollenScreen` | `Scaffold` with `safeDrawing` insets, top bar slot, optional bottom action bar, scroll by default |
| `PollenTopBar` | back/close icon (48 dp), title (`title`), up to 2 action icons + overflow; `surface`, a hairline appears on scroll |
| `InkButton` / `PaperButton` / `QuietButton` | filled `selection` (one per screen, the main action) / `surfaceContainer` with hairline / text-only. Destructive = `QuietButton` in `error`, always behind a confirm or with undo |
| `RecordButton` | pill/circle, 56 (inline) or 96 (record screen); idle = ink fill + mic; recording = `error` fill + stop square; spinner state for starting |
| `ChoiceChip` | `surfaceContainer` + hairline; selected = inversion plate + check icon; `Role.RadioButton`/`Checkbox` semantics |
| `ListRow` | 56–72 dp; leading icon, headline (`body`), supporting (`bodySmall`, `fgMuted`), trailing (switch, value, chevron); whole row is the target |
| `SectionHeader` | `titleSmall` in `fgMuted`, 24 dp above, 8 below |
| `PaperCard` | `surfaceContainerLow` + hairline, radius panel, padding 16 |
| `Banner` | `PaperCard` with a 2 dp status-coloured leading rule, icon, one line + action; for key status, notifications off, unreadable entries |
| `StatusBlock` | centred icon (48), title, body, one action: empty / locked / failed |
| `LevelLine` | 4 dp line, `accent` on `surfaceContainerHigh`, decorative (cleared semantics) |
| `MoodScale` | 5 cells in a `selectableGroup`, end labels, selected = inversion; description "Mood 3 of 5" |
| `MoodMarks` (week strip) | 7 columns: weekday caption, a 4–20 dp ink bar for the day's mean, a `fgFaint` dot for entries without mood, nothing for none; today's weekday on an inversion plate; one semantics node per day |
| `PlayerCard` | play/pause 56, slider (ink track), elapsed/total `caption` with Latin digits, ±10 s |
| `Snackbar` | `inverseSurface` plate, one action (Undo), 5 s, top of the bottom bar |
| `DiaryTextField` | the existing `EditText` styled from tokens (Plex Typeface, no underline, `FIRST_STRONG` text direction, `fg`/`fgMuted` colours, padding 16) |

Copy lives with the component that shows it (`design/res/values/strings.xml`
for "Back", "Undo", "Done"; feature strings in the feature module), so a
split app takes both.

## 5. Screen-by-screen redesign

Sketches are 360 dp wide; `▓` = ink, `█` = inversion plate, `─` = hairline;
emoji stand for the vendored icons (§4.5), not for emoji in the UI.

### 5.1 Record (over the lock screen)

```
┌──────────────────────────────────┐
│                         Earbuds ▾│  mic-route chip (phone mic / earbuds)
│                                  │
│                                  │
│              1:42                │  display, centred, Latin digits
│      ▓▓▓▓▓▓▓▓▓▓▓────────────     │  LevelLine
│         Recording · Diary        │  caption, fgMuted
│                                  │
│                                  │
│               ╭───╮              │
│               │ ■ │              │  RecordButton 96 dp, error fill
│               ╰───╯              │  "Stop" label under it
│                Stop              │
└──────────────────────────────────┘
```

- Starting: the button shows a spinner and is disabled; the timer reads
  "Starting…" in `title`.
- Error: `StatusBlock` (mic-off icon, the fixed message, **Try again** +
  Close). Messages move to resources.
- Needs mic: `StatusBlock` ("Pollen needs the microphone to record",
  **Allow**), plus "Unlock your phone first" when `isKeyguardLocked`.

### 5.2 Wrap-up (one screen after Stop)

```
┌──────────────────────────────────┐
│ ✓ Saved · 1:42                   │  success icon + title; entry is already on disk
│ ──────────────────────────────── │
│ How do you feel?                 │  titleSmall
│  ┌──┐┌──┐┌──┐┌──┐┌──┐           │
│  │1 ││2 ││█3││4 ││5 │           │  MoodScale, selected by inversion
│  └──┘└──┘└──┘└──┘└──┘           │
│  low                      good   │  anchors (D2)
│ [calm] [light] [█heavy] [tired]  │  ChoiceChips, user's word list (Arabic ok)
│ [grateful] [restless]  + Edit    │
│ ──────────────────────────────── │
│ About when?                      │
│ [█Today] [Yesterday] [📅 Pick…]  │  Today preselected = about null
│                                  │
│                    ┌───────────┐ │
│                    │   Done    │ │  InkButton, bottom-right thumb zone
│                    └───────────┘ │
└──────────────────────────────────┘
```

- Done with nothing chosen = no mood, about = recorded day (today's
  behaviour of Skip + Now). No separate Skip.
- Leaving with Back/Home = Done (the entry is saved; the choices are
  optional), so nothing is lost by walking away.
- A save failure keeps the screen and shows a `Banner` ("Couldn't save the
  mood; the recording is kept" · Try again).
- The same `MoodPanel` + `AboutChips` are used by Entry and Write.

### 5.3 Home

```
┌──────────────────────────────────┐
│ Diary                        ⚙   │  PollenTopBar (headline), settings icon
│ ┌──────────────────────────────┐ │
│ │ ⚠ New entries open only on   │ │  Banner (key status), only when needed
│ │   this phone · Add key       │ │
│ └──────────────────────────────┘ │
│  Mon Tue Wed Thu Fri Sat █Sun█   │  MoodMarks, today on a plate
│   ▓   ·       ▓▓  ▓▓▓  ▓         │  bar height = mean mood, · = no mood
│ ──────────────────────────────── │
│ Today                            │  SectionHeader
│ 🎙 21:40 · 1:42            ▓▓▓   │  ListRow: kind icon, time, duration, mood mark
│ ✎ 08:15 · "ابني flake جديد…"     │  typed: one-line excerpt, content direction
│ Yesterday                        │
│ 🎙 22:05 · 4:10 · Interrupted    │  status in warning text, not error
│ Thu 26 Nov                       │
│ 🎙 …                             │
│                                  │
│ ┌──────────────────┐ ┌────────┐  │  bottom action bar (thumb zone)
│ │  🎙  Record      │ │ ✎ Write│  │  InkButton + PaperButton
│ └──────────────────┘ └────────┘  │
└──────────────────────────────────┘
```

- Empty: `StatusBlock` "Your first entry is one tap away" + the tile/widget
  hint; locked: `StatusBlock` lock icon, "Unlock to see your diary", Unlock;
  failed: `StatusBlock` with "Couldn't load your diary" and, as now,
  Record/Write/Settings still usable.
- Unreadable entries: a `Banner`, not red body text.
- "Interrupted" is a `warning`, not an `error`: the audio up to there is
  kept.
- Day headers: "Today", "Yesterday", weekday + date this year, date + year
  before; grouped by the *recorded* day (as the strip), about shown on the
  entry.

### 5.4 Entry

```
┌──────────────────────────────────┐
│ ←  Fri 27 Nov · 21:40        ⋮   │  overflow: Hide
│ About Thu 26 Nov            Edit │  only when about ≠ recorded day
│ ┌──────────────────────────────┐ │
│ │  ⟲10   ( ▶ )   10⟳           │ │  PlayerCard
│ │  ▓▓▓▓▓▓▓▓●──────────────     │ │
│ │  0:42                  1:42  │ │
│ └──────────────────────────────┘ │
│ Mood                        Edit │
│ ▓▓▓ 3 of 5 · heavy, tired        │
│ ──────────────────────────────── │
│ (transcript sentences later;     │
│  typed text here, body, scrolls) │
└──────────────────────────────────┘
```

- Edit (mood/about) opens the shared wrap-up panel as an expanding section
  (motion.base), with Done; no full picker swapping into the summary row.
- Hide → Home + snackbar "Entry hidden · Undo".
- Pending transcription (design §5.5): a caption "Transcript after
  peacelily sees it" with the audio playable.

### 5.5 Write

```
┌──────────────────────────────────┐
│ ✕  New entry               Save  │  Save = ink text button, disabled when blank
│ ──────────────────────────────── │
│ Write…                           │  DiaryTextField, fills the screen, imePadding
│                                  │
│                                  │
│ ┌────────── keyboard ──────────┐ │
```

After Save: the wrap-up (§5.2) without "Saved · duration" → "Saved". Close
with text → "Discard this entry?" (Discard / Keep writing).

### 5.6 Settings

```
┌──────────────────────────────────┐
│ ←  Settings                      │
│ ┌──────────────────────────────┐ │
│ │ 🔕 Notifications are off · On │ │  Banner, only when off
│ └──────────────────────────────┘ │
│ Reminders                        │  SectionHeader
│ Daily reminder           [ ●]    │  ListRow, switch
│ 21:00                            │  supporting; tap row text → M3 TimePicker
│ Weekly review            [● ]    │
│ Sunday · 19:00                   │
│ Privacy                          │
│ Recovery key                  ›  │  supporting: "Set · 3F2A…C91D" / "Not set"
│ Hidden entries                ›  │  supporting: "2 entries"
│ Data                             │
│ Export encrypted backup       ›  │  supporting: "A zip only your recovery key opens"
└──────────────────────────────────┘
```

Recovery key gets its own screen: what it is in one sentence, fingerprint
in `mono` grouped in 4s (`3F2A 91C0 …`) to compare with
`diary-recovery-key.sh`, Paste from clipboard (button, not a free text field
by default), Remove (destructive, confirm). Time pickers: M3
`TimePicker`/`DatePicker` inside a full-screen step or `AlertDialog` (the
platform dialogs don't follow the theme).

### 5.7 Widget, tile, notifications

```
 widget 1×1          widget 2×1 (optional)        tile
 ╭────────╮          ╭───────────────────╮        ╭──────────────────╮
 │   🎙   │          │ 🎙 Record   Diary │        │ 🎙 Diary         │
 │ Record │          ╰───────────────────╯        │ Tap to record    │  subtitle; while recording:
 ╰────────╯                                       ╰──────────────────╯  "Recording · tap to stop"
```

- Widget: paper (`surfaceContainerLow`) with ink mic, system radius, label
  "Record"; while recording (the service updates it): `error` dot +
  "Recording"; `previewLayout`, `description`, `minWidth/Height` per the
  2×1 option. Content-free, as now. (2×1 "Diary" opens the Diary.)
- Tile: subtitle states; a tap while recording **stops** (today a second tap
  opens RecordActivity again, which then shows the running recording: fine
  but one more tap).
- Recording notification: content intent → RecordActivity; `setUsesChronometer(true)`
  + `setWhen(startedAt)`; `setColor(accent)`; Stop action with the stop
  icon; channel stays low importance.
- Nudges: small icon = Diary glyph (not the mic, which means "recording
  now"); title stays content-free; weekly opens Record with the review
  prompt until the Review screen exists.

### 5.8 Diary launcher icon

Same construction as Pollen's (`2026-11-23-phone-pollen-identity.md`): flat
paper, `fg` lines, one ink element. Proposal: the ink grain resting on three
horizontal `fg` lines (a page), or the grain above a short waveform line.
Monochrome layer for themed icons. Render both at 36 px before choosing (as
the Pollen icon was). It becomes the split app's icon.

### 5.9 Copy changes

| now | proposed |
|---|---|
| Write instead | Write |
| How are you? | How do you feel? |
| Now / Today (about) | Today (one chip, default) |
| About: recorded day | *(nothing shown when about = the recorded day)* |
| About: 2026-11-28 | About Sat 28 Nov |
| Export sealed entries | Export encrypted backup |
| Paste recovery key (PEM) | Paste recovery key |
| Fingerprint: … | Key fingerprint (monospace, grouped) |
| Got it (key lost banner) | Dismiss |
| Open your diary / Unlock to see your diary | Unlock diary / Unlock to see your entries |
| Change time | *(row tap)* |
| MONDAY at 21:00 | Monday · 21:00 (locale time format) |
| Mood: 3 (heavy) | 3 of 5 · heavy |
| Could not start a diary entry (Kotlin literal) | resource string, same words |
| Open Pollen once to allow the microphone | Pollen needs the microphone to record |

### 5.10 Keyboard panel

Layout stays (fixed height, mic slot, key row: the earlier audits' work).
Visual changes only:

```
┌──────────────────────────────────────────┐
│ ⌨  EN  Auto  [🔒 Personal]        2 drafts│  icon buttons + ChoiceChips, label type
│                                          │
│  ╭────╮   0:12 · butternut               │
│  │ ■  │   ▓▓▓▓▓▓▓▓────────               │  RecordButton 80 (error when recording)
│  ╰────╯   Keep recording in background   │  LevelLine (accent)
│                                          │
│ [ ⌫ ]                               [ ↵ ]│  icon keys, surfaceContainerHigh plates
└──────────────────────────────────────────┘
```

- Icons from the shared set for ⌨ ● ■ ⌫ ↵ (F24).
- Mic at rest: ink fill (where input goes); recording: `error` fill; level
  line `accent` (F27 resolved by the rules: one ink + the recording status).
- Panel `surfaceContainerLow` + top hairline (paper, not a tinted slab).
- Rows `heightIn(min = 48.dp)`; top row collapses language/Auto/tier into a
  "⋯" menu above 1.3× font scale.
- Strings to resources; status texts with `TextDirection.Content` (N12).
- Bottom padding = navigation-bar inset (U1, *verify*).

### 5.11 Pollen hub

```
┌──────────────────────────────────┐
│ Pollen                           │
│ ┌──────────────────────────────┐ │
│ │ Set up · 3 of 5              │ │  PaperCard checklist, hidden when done
│ │ ✓ Microphone                 │ │
│ │ ✓ Keyboard enabled           │ │
│ │ ○ Notifications         Allow│ │
│ │ ○ Diary tile            Add  │ │  StatusBarManager.requestAddTileService (API 33)
│ │ ○ Recovery key          Add  │ │
│ └──────────────────────────────┘ │
│ Diary                         ›  │  ListRow: "2 entries today"
│ Keyboard                      ›  │  "Server butternut · model ready"
│ Drafts                        ›  │  "3 waiting" (own screen; F18–F20)
│ Updates                       ›  │  only when one is offered
└──────────────────────────────────┘
```

## 6. Phased implementation plan

Each phase is one PR (or a small stack), shippable alone, tested on CI as
today. Visual checks: add **Compose `@Preview`s for every component and
screen state** in phase 1, and screenshot tests (Roborazzi on the JVM) once
it is confirmed to run inside the Nix Gradle toolchain (*verify*: it needs
Robolectric's android-all jars from Maven).

**Phase 0 — Fix what's broken (no new look; small, high value).**
U1 edge-to-edge + insets + DayNight window theme · U2 scroll on Settings and
Entry · U5 Hide undo + Remove-key confirmation · U10 back stack (Back pops
one level) · U9 `DiaryFormat` (day names, locale time, about dates, Latin
digits) · U21 `supportsRtl` + `TextDirection.Content` · strings of
`DiaryRecording`/`DeviceKeys` messages to resources. Mostly
`DiaryActivity.kt`, `RecordActivity.kt`, `AndroidManifest.xml`.

**Phase 1 — The design module.**
`apps/phone/design` Gradle module: `phone-palette` generator + flake check
(roles → `palette.xml`, Plex fonts copied from nixpkgs, licence), the launcher
`icon_*` colours from it; `PollenTheme` (colour mapping §4.2, type §4.3,
shapes, spacing, motion locals); vendored icons; components of §4.6 with
previews. Swap `NixconfTheme` → `PollenTheme` in all three entry points
(Diary, Record, hub, IME). Screens keep their layouts; the look changes
everywhere at once (palette, Plex, inversion chips, no tinted containers).

**Phase 2 — Capture.**
Record screen (§5.1), the one-screen wrap-up (§5.2) with `MoodScale`,
`AboutChips`, user-editable mood words (stored as data, design §5.4),
notification content intent + chronometer, tile subtitle + tap-to-stop,
widget redesign with preview and recording state (§5.7). Permission asks
move out of RecordActivity into setup (U12). This is the most-used surface:
it goes first after the foundations.

**Phase 3 — Reading.**
Home (§5.3: day groups, rows, `MoodMarks`, bottom action bar, `StatusBlock`s,
`Banner`s), Entry (§5.4: `PlayerCard` with seek — needs a `seekTo` in
`diary/OpusPlayer.kt` — shared edit panel), Write (§5.5), Settings + Recovery
key + Hidden (§5.6), copy (§5.9). Screen transitions (fade-through 170 ms).

**Phase 4 — Keyboard and hub.**
Panel visuals (§5.10) and its strings to resources (keeping `PanelText`'s
pure functions JVM-testable), hub as setup checklist + entry rows (§5.11),
drafts screen (the earlier audits' F18–F20).

**Phase 5 — Ready to split.**
Move the diary into a `:diary` feature module (`nixconf.phone.diary` code,
its resources and strings) that depends on `:design`; the Pollen app depends
on both. A split app is then an `:diary-app` application module with its own
`applicationId`, the Diary icon (§5.8), and the same two library modules.
Things to decide before splitting, not now: whether the keyboard's
"no dictation in the diary field" rule (`ime/Fields.kt`) still holds across
two packages (it keys on Pollen's own package today), shared Keystore keys
vs. a fresh key pair per app, and data migration of `files/diary`.

Rough size: phase 0 ≈ 1 day of agent work; 1 ≈ 2 days; 2 ≈ 2 days; 3 ≈ 3
days; 4 ≈ 2 days; 5 ≈ 1–2 days.

## 7. Open decisions (user)

- **D1 Colour source**: repo palette by default with "Follow wallpaper" as a
  later opt-in (recommended, matches desktop + icon), or keep Material You
  as default?
- **D2 Mood anchors**: what do 1 and 5 mean? Proposal "low … good"; or
  "heavy … light" to match the words; or no numbers at all (5 unlabeled
  cells with end labels only).
- **D3 Mood words**: keep the six English defaults and allow adding your
  own (Arabic included), or start from an empty list you fill?
- **D4 Discard a recording**: a mis-tap from the lock screen currently
  makes an entry you can only hide. Offer "Discard" on the wrap-up for
  recordings under ~5 s? It conflicts with "raw is kept forever" (design §3.5)
  only if applied after upload; locally, before the first sync, it is a
  delete of a just-made entry.
- **D5 Widget size**: 1×1 Record only (as now), or also the 2×1 Record +
  Diary?
- **D6 Diary icon**: grain on a page, or grain over a waveform (render both
  first)?
- **D7 Excerpts on Home**: show a one-line excerpt of typed entries (and
  later transcripts) in the list? It is on screen only after unlock and
  under FLAG_SECURE; the alternative is time + duration + mood only.
