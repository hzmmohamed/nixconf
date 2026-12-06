# Moss UX audit (2026-12-06)

Scope: `apps/phone/moss/src/main` at `55a5911`, read against the spec
(`docs/superpowers/specs/2026-12-06-moss-launcher-design.md`), the picked mockups
(`design/moss/`) and the paper system. Code reading only: nothing here was run on
the phone, so findings marked *verify* are predicted from the code and need one
check on the device. Paths are relative to `apps/phone/moss/src/main/java/nixconf/moss/`.

Severity: **P0** blocks use, **P1** hurts daily use, **P2** polish. No P0 found.

## 1. Biggest payoff (do these first)

1. **Stop side-effect commands winning a tie on Go** (F1). Today `ca` + Go can
   send "Caffeine off" instead of opening Calculator.
2. **Leave search when the keyboard is dismissed** (F2). Back on the keyboard
   leaves home in a state where gestures are dead until a second Back.
3. **Make silence trustworthy** (F3, F4): show "tailnet off" at once, and say so
   when butternut itself cannot be reached. Today the worst failure shows nothing.
4. **An "Apps" screen for home / hidden, plus a fixed long-press menu** (§4).
5. **Make the device sheet reachable with the thumb** (F6) and give remote
   actions a real result instead of "Sent" (F5).

## 2. Findings

### P1

**F1. Remote actions fire on a partial query.** `model/Rank.kt:87-91`,
`model/Commands.kt:85-95`, `HomeModel.kt:173-174`.
A command's *label* is matched like an app's, and ties break by frecency, then
alphabetically. With no launch history "Caffeine off on butternut" sorts above
Calculator, Calendar and Camera for `ca`; "Server mode on butternut: toggle"
sorts above Settings for `se`; "Stop fern" tops `sto`. Go sends it at once, in
the background, with only a toast.
Fix: (a) in `rank`, a background Termux command matches at the PREFIX tier only
through its alias; a label match drops one tier (WORD). (b) In results, show
what it does in the kind slot: "runs on butternut" instead of "command".
(c) For `server b`, `fern up`, `fern down`: first Go arms the row (label becomes
"Go again: Stop fern"), second Go sends; any other key disarms.

**F2. Keyboard closed, search still on.** `ui/Home.kt:114-118, 281-288, 303`;
`HomeActivity.kt:75-86`.
Back (or the IME's down key) hides the keyboard, but `searching` stays true: the
ring stays teal, the middle is a `Spacer`, not the gesture canvas, so drawing
does nothing. A second Back fixes it; nothing tells the user.
Fix: watch `WindowInsets.isImeVisible`; when it turns false while `searching`
and the query is blank, call `onSearch(false)`. With a non-blank query keep the
results and let Back clear them.

**F3. "tailnet off" arrives last.** `data/StatusRepo.kt:35-55`.
`vpn()` is local and instant, but the snapshot is published only after all four
fetches return; with the tailnet off they all time out (3 s or more), so the
one hint that explains everything appears last.
Fix: publish `old.copy(now = t, vpnUp = vpn())` before the `async` block; when
`vpnUp == false` skip the three tailnet fetches (keep Syncthing's localhost one).
Then publish each fetch as it lands rather than all together.

**F4. butternut down is silent.** `model/Hints.kt:26-30`.
"down" hints need a fresh `/routes` answer, and `/routes` is on butternut. When
butternut is off or unreachable, after ten minutes every hint drops and home
looks exactly like "all fine". Decision 3A's own rationale was "hints alone
never say all fine".
Fix: add `routesFailedAt: Long?` to `Snapshot` (set when the last attempt
returned null). Rule: `vpnUp == true` and the last attempt failed and no fresh
routes ⇒ `Hint(DOWN, "butternut", " unreachable", WARNING)`. Off the tailnet
nothing changes (the tailnet hint already says why).

**F5. "Sent: …" is not a result.** `HomeModel.kt:174`, `launch/Launch.kt:50-58`.
The toast shows when the intent was handed to Termux, not when ssh succeeded.
Off the tailnet, or with `allow-external-apps` unset, the user reads "Sent" and
nothing happened.
Fix: pass `com.termux.RUN_COMMAND_PENDING_INTENT` (Termux returns exit code and
stderr for background commands) and show the outcome in the plate: "Caffeine on,
1 h" or, in error colour, "butternut: no answer". Before sending, if
`vpnUp == false`: plate "Tailnet off: not sent", send nothing.

**F6. The device sheet's pull is out of thumb reach and has no cue.**
`ui/Home.kt:103-111, 147`.
The mockup said "pull down from the middle"; the build takes it only from the
72 dp band at the very top, on a tall phone, right under the system shade's own
pull zone. Outside clock hours with no hints the band is blank, so there is
nothing to pull. The sheet then rises from the bottom, opposite to the pull.
Fix: (a) a single tap on any hint, or on the clock, opens the sheet
(`ui/Home.kt:164` has `onClick = {}`: a ripple that does nothing); keep
long-press for the per-hint target. (b) Add commands `devices` (alias `dev`) and
`notifications` (alias `n`, `StatusBarManager.expandNotificationsPanel`, normal
permission `EXPAND_STATUS_BAR`), so either can be typed or bound to a drawn
shape. (c) A swipe *down* that starts on the favourites or the type box opens
the sheet (extend `swipeUp`, `ui/Home.kt:135-142`). Keep the top-band pull.

**F7. The selected row can scroll out of view.** *verify.* `ui/Home.kt:224-226`.
`LazyColumn` with keys keeps the first visible item anchored. Type `sp`
(Spotify selected), backspace to `s`: the new best hit is inserted before
Spotify and may sit below the fold while Go opens it.
Fix: `val state = rememberLazyListState()`; `LaunchedEffect(hits.firstOrNull()?.entry?.id) { state.scrollToItem(0) }`.

**F8. Reordering favourites takes up to fifteen taps.** `ui/Home.kt:187`.
Only "Move up"; it is offered on the first row, where it does nothing; a full
home answers "Add to home" with a toast and a dead end (`HomeModel.kt:213`).
Fix: see §4 (C is the minimum).

**F9. No "App info" anywhere.** `ui/Home.kt:266-269`.
Uninstalling or force-stopping an app means leaving the launcher for system
settings. Every launcher in the comparison set has it on long-press.
Fix: add "App info" for `Kind.APP` (`LauncherApps.startAppDetailsActivity`).

**F10. Gestures need non-visual feedback before the trail is made discreet.**
`ui/GestureCanvas.kt:98-112`, `HomeModel.kt:199-208`.
A stroke that matches nothing ends in silence; the long press into settings has
no haptic either. With a faint trail a miss and a dead screen look the same.
Fix: `HapticFeedbackType.LongPress` on the long press; a confirm tick on a
match; a reject tick (`HapticFeedbackConstants.REJECT`) on a stroke over 48 dp
with no match. No new visuals.

**F11. Favourites can squeeze the type box.** *verify at font scale 1.3 with
Gboard's suggestion row.* `ui/Home.kt:114-118, 173-190`.
With the keyboard open and an empty query, six 48 dp rows + band + box share
roughly 450 dp in a non-scrolling `Column`; labels have no `maxLines`, so a long
name wraps to two 28 sp lines. The last child (the type box) is the one that
loses height.
Fix: `maxLines = 1, overflow = Ellipsis` on favourite labels; wrap `Favourites`
in `Modifier.weight(1f, fill = false)` with bottom alignment and
`verticalScroll(reverseScrolling = true)` in the searching branch. Also lock
`android:screenOrientation="portrait"` in the manifest: landscape (360 dp tall)
cannot hold the layout and a launcher has no use for it.

### P2

**Onboarding and empty states**

- **F12. Blank first run.** No favourites, no gestures, no hints: an empty page
  and a placeholder. Fix: while favourites are empty, show two faint lines in
  their place: "Type to find an app." / "Long-press a result to keep it here."
  While Moss is not the home app (`RoleManager.isRoleHeld(ROLE_HOME)`), a
  warning hint "not the home app"; tap runs `createRequestRoleIntent(ROLE_HOME)`
  (one dialog, instead of the settings page at `ui/Settings.kt:75-77`).
- **F13. Setup rows don't report state.** `ui/Settings.kt:75-84`. "Home app"
  reads the same before and after. Fix: supporting "Moss is the home app" /
  "Another app is home" (warning). For Termux, call
  `ActivityResultContracts.RequestPermission` first (it is a runtime
  permission) and fall back to app details; add the line "Installed after Moss?
  Reinstall Moss once" (the permission is undefined if Termux came second).
- **F14. Nothing teaches long-press, the sheet, drawing or `moss`.** Fix: a
  `?` / `help` command whose result is a static paper screen, six lines: tap
  box or swipe up to type · Go opens the bottom row · long-press a row for home,
  hide, info · draw in the middle · tap a hint for devices · long-press the
  empty middle for settings. Link it from Settings as "How Moss works".
- **F15. Promised gesture defaults are missing.** Spec §5.5 offers Y, S, G, M;
  `GesturesScreen` (`ui/Settings.kt:163-186`) with no bindings shows one
  sentence. Fix: when empty, four rows "Suggested: S for ssh butternut" that
  open the recorder with the target pre-chosen.
- **F16. No result state.** A query with no hits is a blank screen and Go does
  nothing (`ui/Home.kt:299`). Fix: one faint row "Nothing called "xyz"", and a
  selected row "Search the web for "xyz"" as the Go target.
- **F17. No way to browse.** Type-only fails for "the app I installed yesterday".
  Fix: a `.` query (or the `apps` command of §4) lists every app A–Z.

**Search and typing**

- **F18. Shortcuts are noise and can show contacts.** `data/Apps.kt:52-58`.
  `FLAG_MATCH_DYNAMIC` pulls conversation shortcuts (people's names) into search
  on the home screen, and labels like "New chat" repeat with no app name. Fix:
  drop `FLAG_MATCH_DYNAMIC` (keep manifest and pinned); carry the app label on
  `ShortcutEntry` and show it in the kind slot; at equal tier and zero frecency,
  apps sort before shortcuts.
- **F19. No aliases for apps.** `AppEntry.alias` is always null
  (`model/Entry.kt:15`), yet exact alias is the fastest tier. Fix: long-press →
  "Alias…" (one short field, stored per id); Olauncher's rename and KISS's tags
  cover the same need.
- **F20. Keyboard learns the queries.** `ui/Home.kt:298`. Fix: add
  `KeyboardCapitalization.None` and
  `PlatformImeOptions("flagNoPersonalizedLearning")`.
- **F21. Ranking work on every recomposition.** `HomeModel.kt:110-112`. `hits`,
  `byId` and `favouriteEntries` are plain getters: each read re-folds every
  label (NFD per character) and rebuilds the id map. Fix: fold once per
  `entries` change (store `Folded` beside the entry); make `hits` and `byId`
  `derivedStateOf`.
- **F22. App list refresh on the main thread, in the background too.**
  `data/Apps.kt:25-32, 41-64`. Every `onShortcutsChanged` (chat apps fire it
  constantly) re-queries all activities and shortcuts synchronously, even while
  home is hidden, and the same runs in `onCreate` before the first frame. Fix:
  run on `Dispatchers.Default`, debounce 500 ms; while not resumed just mark
  dirty and refresh in `onShown()`.

**Feedback and state**

- **F23. Toasts are off-system.** `HomeModel.kt:273` and callers. The paper
  system has `PaperSnackbar` (inversion plate, one underlined action, 5 s). Fix:
  one snackbar host above the type box; "Hidden: Maps · Undo", "Removed from
  home · Undo", launch errors. Hide currently has no confirmation and no undo
  (`HomeModel.kt:227-231`).
- **F24. Stale sheet menu.** `HomeModel.kt:151-156`: `reset()` leaves `hostMenu`
  set, so the next sheet opens with an old host's menu. Fix: `hostMenu = null`.
  Also the phone's own row opens an empty menu (`ui/Sheet.kt:78, 97`): skip
  `onRow` when `actions(name)` is empty.
- **F25. The sheet shows old news.** `HomeModel.kt:134-138`. Opening the sheet
  inside the 30 s floor shows the last answer and no sign of a refresh. Fix:
  opening the sheet calls `refresh(force = true)`; footer reads "Checking…"
  until it lands.
- **F26. State after leaving by Back.** Returning to Moss with Back (not Home)
  shows the old query. Fix: clear `query`, `searching`, `sheet` in `onStop`;
  keep `page` (the user may be coming back from system settings).
- **F27. Theme switch rebuilds everything.** `HomeActivity.kt:37`,
  `AndroidManifest.xml:55`. `uiMode` is not in `configChanges` and `HomeModel`
  is not retained: at the evening dark switch the hints vanish and refetch, and
  a half-recorded gesture is lost. Fix: hold `HomeModel` in a `ViewModel`
  (or `lastCustomNonConfigurationInstance`); cache the last snapshot in prefs so
  a cold start shows hints at once (the ten-minute rule still applies).
- **F28. Recording a gesture.** `ui/Settings.kt:191-236`. The target field has
  no focus, no placeholder and an empty list (rank of "" is empty); the second
  sample is never compared with the first; a new shape is never checked against
  existing ones; the hint says "Long-press a gesture to remove it" but a tap
  opens the menu (`:167` vs `:181`); the field is 56 dp with 16 dp padding, so
  text clips above font scale 1.1 (`:222-225`). Fix: request focus, placeholder
  "Type an app or command", favourites as the default list; reject sample two
  under 0.80 against sample one ("Those two differ. Draw it again."); warn when
  the recogniser already matches another binding ("Too close to the shape for
  Maps"); copy "Tap a gesture to remove it"; `heightIn(min = 56.dp)`.

**Accessibility**

- **F29. Hint targets are 18 dp tall.** `ui/Home.kt:154-166`. Fix:
  `heightIn(min = 32.dp)` per line with the text centred and drop the 4 dp gap
  (same rhythm), or make the whole stack one 48 dp-min target once F6(a) lands.
- **F30. No semantics on the custom parts.** Canvas: no label, long-press
  unreachable by TalkBack (`ui/GestureCanvas.kt:67-68`). Results: selection is
  colour only (`ui/Home.kt:226-236`). Sheet: the full-screen close layer is an
  unlabelled clickable (`ui/Sheet.kt:52`). Fix: canvas
  `semantics { contentDescription = "Gesture area"; onLongClick("Moss settings") }`;
  selected row `semantics { selected = true }`; `onLongClickLabel` "More
  actions" on rows and favourites; sheet `paneTitle = "Devices"`, close layer
  `onClickLabel = "Close devices"`; hints get the tone in words
  (`stateDescription = "warning"`).
- **F31. `fgFaint` carries information.** `ui/Sheet.kt:83, 85-91, 100-103`,
  `ui/Text.kt:29`. The system says "never body text"; in light mode it is about
  3.5:1 on paper. "off", "unknown", "models cold" and "Checked 09:41" are facts.
  Fix: `onSurfaceVariant` for those; keep `fgFaint` for separators and the
  placeholder.
- **F32. Day chips.** `ui/Settings.kt:95-113`: 40 dp targets; narrow names give
  "T T S S"; fixed top padding clips at larger fonts. Fix: `weight(1f)` ×
  48 dp, two-letter names ("Mo"), `contentAlignment = Center`,
  `Role.Checkbox` with the full day name.

**Language**

- **F33. Arabic.** `model/Rank.kt:9-21` strips marks (so أ/إ/آ fold to ا: good)
  but not ى/ي, ة/ه or tatweel; add those three folds. `HomeModel.kt:143-144`
  mixes a ROOT-locale time with a default-locale date (Latin and Arabic-Indic
  digits side by side): use one locale for both. All UI strings are literals;
  fine for one user, note it before anyone else installs it.

**Privacy**

- **F34.** The Syncthing API key is shown in clear in Settings
  (`ui/Settings.kt:120-133`): show `••••` + last four, reveal on tap. Hints
  (host names, GB today, "2 waiting") are low-sensitivity and fine. F18 is the
  real leak (contact names in search). F1 doubles as the "someone else holds the
  phone" guard for remote actions.

**Smaller**

- **F35.** Tap on the clock does nothing: time → `AlarmClock.ACTION_SHOW_ALARMS`,
  date → calendar (Olauncher does this), unless F6(a) claims the tap; then
  long-press.
- **F36.** Hidden apps list reads prefs through a `tick` hack and prints raw ids
  for uninstalled apps (`ui/Settings.kt:136-141`): read `m.hidden`, drop ids
  with no entry. Folded into §4.
- **F37.** Wallpaper (researched elsewhere): home is opaque paper by design, but
  HyperOS shows the system wallpaper in recents and transitions. Offer one
  Settings row "Match the wallpaper to the paper" (`WallpaperManager`, flat
  `paper_surface`, light and dark) before anything decorative.

## 3. Don't change

- Typing first, the box at the bottom, results drawn bottom-up, Go opens the
  bottom row, selection by inversion. This is the reason it beats Olauncher.
- Alias chips and the exact-alias tier; frecency tie-breaks; accent folding.
- The hint stack: fixed order, hue-fixed tones, absent when nothing matters,
  stale values dropped rather than turned into errors.
- No background work, no accessibility service, no icons, no widgets.
- Favourites as 24 sp text with full-width 48 dp targets, bottom start.
- The canvas rules: 48 dp minimum stroke, long-press timed from first touch,
  no rotation invariance, recognised name on an inverse plate.
- Home key = reset to the quiet page; Back peels sheet, then search.
- Motion read from `GroveTheme.motion` (zero under "remove animations").
- A host in search opens its sheet row; uninstalled favourites never hold a slot.

## 4. Adding and hiding apps on home

Today: long-press a result (Add / Hide), long-press a favourite (Move up /
Remove), Settings lists hidden apps to un-hide one at a time. Costs: no overview,
no bulk, reordering is slow, a full home is a dead end, hide has no undo.

**Option A: edit mode on home.** Long-press a favourite → home enters "Edit
home": each favourite gets a drag handle and a remove mark, a last row "Add…"
puts the type box in pick mode, "Done" leaves. Direct and visible, as Niagara
does. But it puts a mode on the quiet page, and vertical drags there already
mean "open typing" and "draw"; hiding still lives elsewhere.

**Option B: one "Apps" screen.** Reached from Settings, from a typed `apps`, and
from "Manage apps…" at the end of both long-press menus.
- Top: section "On home · 4 of 6": the favourites in order, each with a 48 dp
  drag handle at the end (drag to reorder); tap removes.
- Then every app, command and shortcut A–Z, 56 dp rows, a filter field at the
  bottom (same box as home).
- Two `ChoiceChip`s above the list set what a tap does: **Home** (tap toggles
  membership; members carry an inverse "home" tag; at six, the others' tags read
  "full" and the snackbar says "Home holds six. Remove one above.") and
  **Hidden** (tap toggles; hidden rows are muted with a "hidden" tag, in place,
  so un-hiding is the same tap).
- Replaces Settings' "Hidden apps" section. One tap per app, any number in a row.

**Option C: repair the menus only.** Favourite: Move up · Move down · Remove
(no "Move up" on the first, no "Move down" on the last). Result: Add to home ·
Alias… · App info · Hide. When home is full, "Add to home" becomes "Replace on
home…" and lists the six. Hide and Remove answer with an Undo snackbar.

**Recommendation: B, with C's menu fixes.** C keeps the in-the-moment path (you
just found the app, keep it) and costs a few lines; B gives the overview and the
bulk pass that the menus can't, with no new mode on the home page. Skip A:
drag on home fights the gestures that already own that area.

## 5. Suggested order

F1, F2, F3, F4, F7, F24 first (a few lines each); then §4 C with F9, F10, F23;
then F6, F5, F25; then §4 B and F12 to F17.
