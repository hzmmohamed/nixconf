# Pollen keyboard layout B (+ draft peek) implementation plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Rebuild Pollen's keyboard panel as direction B (status row, centred mic with two flanking actions, settings strip or read-only summary, key row) with the newest pending draft offered in the status row (direction D's peek with `Not now`), without touching the dictation session.

**Architecture:** Every per-state decision (which two actions flank the mic, what the status row shows, what row 3 shows) becomes a pure function in a new `ime/PanelLayout.kt`, unit-tested on the JVM like `PanelText.kt`. `Panel.kt` becomes four row composables that render those decisions. `DictationIme` gains one piece of state, the set of dismissed draft ids. `PanelModel`/`PanelActions` grow by one field each; `DictationSession`, `DraftStore` and the app screen are unchanged.

**Tech Stack:** Kotlin, Jetpack Compose Material 3, JUnit 4 (`apps/phone/app/src/test`), Gradle through `nix run .#phone-app` (butternut) or the `pollen` GitHub workflow.

**Spec:** `docs/plans/2026-11-29-pollen-keyboard-ux-rethink.md` §3 B, §3 D (the peek and `Not now` only), §4, §5 items 1–5, 7, 8, 10.

**Deviations from the spec:** the draft peek lives in the **status row** (row 1), not in row 3: idle's "Tap to dictate" carries no information, while row 3 must keep the settings chips reachable whenever a draft is pending. Notices take the status row's second line instead of a slot of their own. `Discard` from the keyboard (§5.6) is not in this plan. No handedness setting; the mic is centred. The design doc §4 is amended to match.

## Global Constraints

- Panel height stays `PANEL_HEIGHT = 260.dp` (at most 55 % of the screen height); rows are 44 + weight + 40 + 48 dp with the existing 4 dp vertical and 12 dp horizontal padding. The mic's slot is the same in every state; only "drafts open" replaces rows 1–3 together.
- No new `SessionState`; `DictationSession.kt` is not modified.
- Every action is a real button with a `contentDescription` or visible text; the status row keeps `liveRegion = Polite` and never announces the timer (`announcement()` as is).
- Copy: `Auto` / `On phone` (where), `Galaxy Buds` / `Phone mic` / `Phone mic · kept` (mic, no emoji), `Keep on` / `✓ Keeps on`, `Insert`, `Transcribe`, `Not now`, `N drafts ›`, `Close`. Everything else as in `PanelText.kt` today.
- Row 3 settings chips: one style (`SettingChip`), 32 dp tall, `outlineVariant` 1 dp border; Work tier keeps its 2 dp `primary` border and Personal its lock glyph (2026-11-25 §5.8a). The row scrolls horizontally rather than wrapping or clipping.
- Password and diary fields (`FieldKind.noDictation` once `voice-diary-design` merges; `== PASSWORD` until then): no mic, no chips, no drafts, one wide `Switch keyboard` button in the mic slot.
- Sample text in tests is invented; never real drafts.
- Public repo; no personal data in fixtures.
- Tests run with `nix run .#phone-app -- test` on butternut, or by pushing (the `pollen` workflow runs them and publishes an alpha APK per branch). Not on hazel.

## Review Focus

- A Kept draft whose text is `null` (no server) must show `Retry` on the left and nothing on the right, never `Insert`; its row in the list shows `Transcribe`. (Task 2 tests `flanks`, Task 1 tests `draftRowAction`.)
- A draft dismissed with `Not now` must come back when it is the Kept result of a new session, and a new draft (new id) must always peek. (Task 2 `headline` tests.)
- While a background (Keep on) recording runs, the key row's `⌨` stays enabled and the summary still shows, as the top row's `⌨` does today (`enabled = state !is Recording || state.background`). (Task 4, step 3.)
- A notice ("Copied", an error) must never push the status text or the mic: it takes line 2 of the status row and is clamped to one line. (Task 4, step 2.)
- Arabic draft text in the peek and the list must render start-aligned with content direction (`TextDirection.Content`), as N12 asked. (Task 4, step 2 and 5.)

---

### Task 1: Copy changes (`PanelText.kt`)

**Files:**
- Modify: `apps/phone/app/src/main/java/nixconf/phone/ime/PanelText.kt`
- Test: `apps/phone/app/src/test/java/nixconf/phone/ime/PanelTextTest.kt`

**Interfaces:**
- Produces: `whereLabel`, `micLabel`, `keepOnLabel` (changed text); new `fun sessionSummary(language: String, engine: Engine?, micMode: MicMode, micInput: MicInput?, tier: String?): String`, `fun draftsLink(n: Int): String`, `fun draftRowAction(draft: Draft, busy: Boolean): String`, `fun peekAge(ms: Long): String`.

- [x] **Step 1: Change the existing tests** in `PanelTextTest.kt`: `where_label` expects `"On phone"` for `Where.PHONE`; `mic_label_names_the_headset_or_the_phone` expects `"Galaxy Buds"`, `"Wired headset"`, `"Phone mic"`, `"Phone mic"`, and `"Phone mic · kept"` for the pinned case; `keep_on_label` expects `"Keep on"` and `"✓ Keeps on"`.
- [x] **Step 2: Add tests**

```kotlin
@Test
fun session_summary_reads_the_four_settings() {
    val buds = MicInput(7, MicKind.BLUETOOTH, "Galaxy Buds")
    assertEquals("EN · butternut · Galaxy Buds · Personal", sessionSummary("en", butternut, MicMode.AUTO, buds, TIER_PERSONAL))
    assertEquals("AR · finding server… · Phone mic · kept · Work", sessionSummary("ar", null, MicMode.PHONE, buds, TIER_WORK))
    // No tier (incognito): three parts.
    assertEquals("EN · on phone · Phone mic", sessionSummary("en", Engine.Local, MicMode.AUTO, null, null))
}

@Test
fun drafts_link_and_row_action() {
    assertEquals("1 draft ›", draftsLink(1))
    assertEquals("2 drafts ›", draftsLink(2))
    val withText = draft(text = "Deploy butternut after the kernel update")
    assertEquals("Insert", draftRowAction(withText, busy = false))
    assertEquals("Transcribe", draftRowAction(withText.copy(text = null), busy = false))
    assertEquals("Transcribing…", draftRowAction(withText.copy(text = null), busy = true))
}

@Test
fun peek_age_is_short() {
    assertEquals("just now", peekAge(30_000))
    assertEquals("5 min", peekAge(5 * 60_000L))
    assertEquals("3 h", peekAge(3 * 3_600_000L))
    assertEquals("2 d", peekAge(49 * 3_600_000L))
}
```

`draft` is a test helper in a new `apps/phone/app/src/test/java/nixconf/phone/ime/Fixtures.kt`, reused by Task 2: `fun draft(id: String = "d1", text: String? = "invented text", createdMs: Long = 0, error: String? = null): Draft` with `dir = File("/tmp/$id")`, `status = DraftStatus.PENDING`, `language = "en"`, `engine = null`.

- [x] **Step 3: Run the tests to see them fail**: `nix run .#phone-app -- test` (butternut). Expected: compilation errors for the new functions, assertion failures for the changed labels.
- [x] **Step 4: Implement** in `PanelText.kt`: the three label changes; `sessionSummary` joins the non-null parts of `[language.uppercase(), engineLabel(engine), micLabel(micMode, micInput), tier?.let(::tierLabel)]` with `" · "`; `draftsLink(n) = "${draftsLabel(n)} ›"`; `draftRowAction` per the test; `peekAge` as `ageText` without " ago" (refactor `ageText` to call it).
- [x] **Step 5: Run the tests**: expected all `PanelTextTest` pass.
- [x] **Step 6: Commit** `Pollen: panel copy for layout B (On phone, mic names without emoji, Keep on, summary line)`.

### Task 2: Per-state layout decisions (`PanelLayout.kt`)

**Files:**
- Create: `apps/phone/app/src/main/java/nixconf/phone/ime/PanelLayout.kt`
- Test: `apps/phone/app/src/test/java/nixconf/phone/ime/PanelLayoutTest.kt`

**Interfaces:**
- Produces:

```kotlin
enum class Flank { NONE, CANCEL, KEEP_ON, STOP_WAITING, SWITCH_AFTER, UNDO, COPY, INSERT, RETRY }
/** The two actions beside the mic, left then right. */
fun flanks(state: SessionState, retrying: Boolean): Pair<Flank, Flank>

sealed interface Headline {
    data class Status(val line: String) : Headline                       // idle, recording, finishing (meter drawn by the caller)
    data class Typed(val text: String) : Headline                        // Done
    data class Kept(val line: String, val text: String?) : Headline      // Kept: reason + the draft's text
    data class Peek(val draft: Draft) : Headline                         // idle with a pending, not dismissed draft
    data object NoDictation : Headline                                   // password / diary
}
fun headline(state: SessionState, field: FieldKind, incognito: Boolean, offered: List<Draft>, dismissed: Set<String>): Headline

enum class ThirdRow { CHIPS, SUMMARY, EMPTY }
fun thirdRow(state: SessionState, noDictation: Boolean): ThirdRow

/** Pending drafts worth offering, newest first (the Panel's `offered` today, moved here). */
fun offered(pending: List<Draft>): List<Draft>
```

- [x] **Step 1: Write the tests** in `PanelLayoutTest.kt` (use `Fixtures.draft`):

```kotlin
@Test fun idle_has_no_flanks() = assertEquals(Flank.NONE to Flank.NONE, flanks(SessionState.Idle, false))
@Test fun recording_cancel_and_keep_on() = assertEquals(Flank.CANCEL to Flank.KEEP_ON, flanks(SessionState.Recording(null, 0), false))
@Test fun finishing_stop_waiting_and_switch_after() = assertEquals(Flank.STOP_WAITING to Flank.SWITCH_AFTER, flanks(SessionState.Finishing(null), false))
@Test fun done_undo_and_copy() = assertEquals(Flank.UNDO to Flank.COPY, flanks(SessionState.Done("x"), false))
@Test fun kept_with_text_insert_and_copy() = assertEquals(Flank.INSERT to Flank.COPY, flanks(SessionState.Kept(draft(text = "x"), DictationSession.FIELD_CHANGED), false))
@Test fun kept_without_text_retry_only() {
    assertEquals(Flank.RETRY to Flank.NONE, flanks(SessionState.Kept(draft(text = null), DictationSession.NO_SERVER), false))
    assertEquals(Flank.NONE to Flank.NONE, flanks(SessionState.Kept(draft(text = null), DictationSession.NO_SERVER), retrying = true))
}
@Test fun kept_no_speech_nothing_undone_copy_only() {
    assertEquals(Flank.NONE to Flank.NONE, flanks(SessionState.Kept(draft(text = null), DictationSession.NO_SPEECH), false))
    assertEquals(Flank.NONE to Flank.COPY, flanks(SessionState.Kept(draft(text = "x"), DictationSession.UNDONE), false))
}

@Test fun headline_idle_peeks_the_newest_draft_unless_dismissed() {
    val old = draft(id = "a", text = "older", createdMs = 1)
    val new = draft(id = "b", text = "newer", createdMs = 2)
    assertEquals(Headline.Peek(new), headline(SessionState.Idle, FieldKind.TEXT, false, listOf(old, new), emptySet()))
    assertEquals(Headline.Peek(old), headline(SessionState.Idle, FieldKind.TEXT, false, listOf(old, new), setOf("b")))
    assertEquals(Headline.Status("Tap to dictate"), headline(SessionState.Idle, FieldKind.TEXT, false, listOf(old, new), setOf("a", "b")))
}
@Test fun headline_untranscribed_draft_still_peeks() {
    val d = draft(id = "a", text = null)
    assertEquals(Headline.Peek(d), headline(SessionState.Idle, FieldKind.TEXT, false, listOf(d), emptySet()))
}
@Test fun headline_kept_ignores_dismissal() {
    val d = draft(id = "a", text = "x")
    assertEquals(Headline.Kept("Saved as draft (field changed)", "x"), headline(SessionState.Kept(d, DictationSession.FIELD_CHANGED), FieldKind.TEXT, false, listOf(d), setOf("a")))
}
@Test fun headline_active_and_done_and_password() {
    assertEquals(Headline.Status("Finishing 1 of 3 · butternut"), headline(SessionState.Finishing(butternut, 1, 3), FieldKind.TEXT, false, emptyList(), emptySet()))
    assertEquals(Headline.Typed("hi"), headline(SessionState.Done("hi"), FieldKind.TEXT, false, emptyList(), emptySet()))
    assertEquals(Headline.NoDictation, headline(SessionState.Idle, FieldKind.PASSWORD, false, listOf(draft()), emptySet()))
    // The incognito idle line still shows (no draft kept there).
    assertEquals(Headline.Status("Tap to dictate · incognito, no draft kept"), headline(SessionState.Idle, FieldKind.TEXT, true, emptyList(), emptySet()))
}
@Test fun third_row() {
    assertEquals(ThirdRow.CHIPS, thirdRow(SessionState.Idle, false))
    assertEquals(ThirdRow.CHIPS, thirdRow(SessionState.Done("x"), false))
    assertEquals(ThirdRow.SUMMARY, thirdRow(SessionState.Recording(null, 0), false))
    assertEquals(ThirdRow.SUMMARY, thirdRow(SessionState.Finishing(null), false))
    assertEquals(ThirdRow.EMPTY, thirdRow(SessionState.Idle, true))
}
@Test fun offered_hides_nothing_heard_and_sorts_newest_first() {
    val heard = draft(id = "a", createdMs = 1)
    val nothing = draft(id = "b", createdMs = 2, error = DictationSession.NOTHING_HEARD)
    val newer = draft(id = "c", createdMs = 3)
    assertEquals(listOf(newer, heard), offered(listOf(heard, nothing, newer)))
}
```

Recording's `Headline.Status` line is `recordingText(elapsedMs, state)`; since `headline` has no clock, Recording returns `Headline.Status(recordingText(0, state))`'s *shape* only: give `headline` an `elapsedMs: Long = 0` parameter and test `Headline.Status("0:05 · on phone")` with `elapsedMs = 5_000` and `SessionState.Recording(Engine.Local, 0)`.

- [x] **Step 2: Run the tests**: expected compilation failure (`PanelLayout.kt` missing).
- [x] **Step 3: Implement `PanelLayout.kt`** per the signatures. `headline` rules in order: `field == PASSWORD` (or `noDictation`) → `NoDictation`; Recording/Finishing → `Status(recordingText/finishingText)`; Done → `Typed`; Kept → `Kept(keptText(reason), draft.text)`; Idle with `offered.firstOrNull { it.id !in dismissed }` → `Peek`; else `Status(idleText(field, incognito))`. `thirdRow`: `noDictation` → `EMPTY`; active → `SUMMARY`; else `CHIPS`. `offered` is the filter and sort that `Panel()` does today. Move the `Kept` branch of `Status()` (`NO_SPEECH`, `UNDONE`) into `flanks`.
- [x] **Step 4: Run the tests**: expected `PanelLayoutTest` passes.
- [x] **Step 5: Commit** `Pollen: per-state panel layout decisions as pure functions (PanelLayout.kt)`.

### Task 3: Dismissed drafts and list closing (`DictationIme.kt`, `PanelModel`)

**Files:**
- Modify: `apps/phone/app/src/main/java/nixconf/phone/ime/Panel.kt` (`PanelModel`, `PanelActions` only)
- Modify: `apps/phone/app/src/main/java/nixconf/phone/ime/DictationIme.kt`

**Interfaces:**
- Produces: `PanelModel.dismissed: Set<String> = emptySet()`; `PanelActions.notNow: (Draft) -> Unit = {}`.
- Consumes: nothing new.

- [x] **Step 1: Add the fields** to `PanelModel` and `PanelActions` with the defaults above (existing call sites keep compiling).
- [x] **Step 2: In `DictationIme`**: `private var dismissed by mutableStateOf(emptySet<String>())`; `notNow = { dismissed = dismissed + it.id }`; pass `dismissed = dismissed` to the model. In `insert` and `retry`, nothing: a delivered draft leaves `pending` and the id is harmless. Nothing is persisted: a dismissed draft peeks again after the IME process restarts, which is acceptable (the set is a convenience, not state).
- [x] **Step 3: Build** (`nix run .#phone-app -- build --alpha` on butternut, or push and let CI build). Expected: success, behaviour unchanged.
- [x] **Step 4: Commit** `Pollen: drafts dismissed with Not now are kept out of the panel's offer`.

### Task 4: The four rows (`Panel.kt`, portrait)

**Files:**
- Modify: `apps/phone/app/src/main/java/nixconf/phone/ime/Panel.kt` (replace `Panel`, `Main`, `TopButton`, `Status`, `KeptActions`, `KeepOnToggle`, `MicChip`, `KeyRow`; keep `MicButton`, `TierChip`, `LockGlyph`, `LevelMeter`, `DeleteKey`, `PendingList` (edited), `elapsedMs`, `Haptics`)

**Interfaces:**
- Consumes: Task 1 labels, Task 2 `flanks`/`headline`/`thirdRow`/`offered`, Task 3 fields.
- Produces: composables `StatusRow`, `MicRow`, `SettingsStrip`, `SessionSummary`, `KeyRow`, `DraftsView`; Task 5 reuses them.

- [x] **Step 1: `Panel()` skeleton.** `Column(height = PANEL_HEIGHT …)`: if `showDrafts` → `DraftsView` (rows 1–3) else `StatusRow(44.dp)`, `MicRow(weight(1f))`, third row (40 dp, by `thirdRow()`), then `KeyRow(48.dp)`. `showDrafts` stays a `remember`, plus `LaunchedEffect(state) { if (state is Recording) showDrafts = false }`, and the `insert`/`retry` lambdas handed to `DraftsView` set it false first (N13).
- [x] **Step 2: `StatusRow(headline, level, notice, actions, elapsedMs)`.** A `Row` of fixed height 44 dp: a `Column(weight 1)` with line 1 (`bodyLarge`, `maxLines` 2 for `Typed`, else 1) and line 2 (`bodySmall`): the notice if any (error colour when `notice.error`), else `Peek`'s `"Draft · ${peekAge(age)}"` or `Kept`'s text; `LevelMeter` under line 1 while recording (it replaces line 2). Right side: for `Peek` a `TextButton("Insert")` + `TextButton(draftsLink(n))`; for `Status`/`Kept` with drafts a `TextButton(draftsLink(n))` that sets `showDrafts = true`. Semantics as today: `clearAndSetSemantics { liveRegion = Polite; contentDescription = announcement(...) }` on the text column, with `"Draft from ${ageText}: ${text}"` for `Peek`. Draft text: `textDirection = TextDirection.Content`, `textAlign = TextAlign.Start`.
- [x] **Step 3: `MicRow(state, password, flanks, actions)`.** `Row(fillMaxSize)`: left slot `Box(width 110.dp, Alignment.Center)`, `Spacer(weight 1)`, `MicButton`, `Spacer(weight 1)`, right slot. `FlankButton(flank)` maps each `Flank` to a `TextButton` with label and `contentDescription`: `CANCEL`→"Cancel", `KEEP_ON`→`keepOnLabel(state.background)` with the existing `stateDescription`, `STOP_WAITING`→"Stop waiting", `SWITCH_AFTER`→"⌨ After typing" (`switchQueued` toggles as today; enabled only while Finishing), `UNDO`/`COPY`/`INSERT`/`RETRY` as today's buttons. The slot is the hit area (`fillMaxSize` on the button's `Box`). Password: the mic slot shows `OutlinedButton("Switch keyboard", Modifier.fillMaxWidth(0.7f))` and no flanks.
- [x] **Step 4: `SettingsStrip` and `SessionSummary`.** Strip: `Row(Modifier.horizontalScroll(rememberScrollState()).height(40.dp))` of `SettingChip`s: language (if `languages.size > 1`), where (if `phoneModel`), mic (`micLabel`, `micInputDescription`), tier (`TierChip` restyled to `SettingChip` with the Work border; `tierAnnouncement`). Hidden entirely when `thirdRow == EMPTY`. Summary: `Text(sessionSummary(...), bodySmall, maxLines 1)` with `contentDescription = "Session: " + the same string`, not focusable as a button. The mic chip stays tappable while recording (it switches then), so in `SUMMARY` the mic part is still a button: render the summary as a `Row` of `Text`s where only the mic part is a `TextButton` while `state is Recording`.
- [x] **Step 5: `KeyRow(enabled, enterLabel, actions, switchEnabled, switchQueued)`.** `[⌨ TextButton] Spacer [DeleteKey] 8.dp [EnterKey]`. `⌨` enabled as today's rule (`state !is Recording || state.background`; while Finishing it toggles `switchQueued`). `EnterKey` is `DeleteKey`'s box (72 × 40, radius 8) with the label `enterLabel` (20 sp for `↵`, 14 sp for a word) and `contentDescription = "New line"` for `↵`.
- [x] **Step 6: `DraftsView(offered, retrying, dismissed, actions, close)`.** Header row 44 dp: `Text("Drafts · N")` … `TextButton("Not now")` (dismisses the newest shown; hidden if all are dismissed) and `TextButton("Close")`. Then `PendingList` with the trailing action button `draftRowAction(draft, busy)` (`Insert` or `Transcribe`, disabled while busy) and `Copy` when text exists; the row stays clickable as today. Draft text with `TextDirection.Content`.
- [x] **Step 7: Delete the dead code** (`TopButton`, `Main`, `Status`, `KeptActions`, `MicChip`, the old `KeepOnToggle`) and the `offered` computation now in `PanelLayout.kt`.
- [ ] **Step 8: Build and check on a device** (CI alpha APK, or `nix run .#phone-app -- build --alpha && -- install` on butternut): walk idle → recording → finishing → done → undo; a Kept draft; the peek with `Insert`, `Not now`, the list, `Close`; a password field; TalkBack through one recording (expected order: status, Cancel, mic, Keep on, summary, keys). Note anything off in the PR.
- [x] **Step 9: Run the JVM tests**: `nix run .#phone-app -- test`. Expected: all pass.
- [x] **Step 10: Commit** `Pollen: keyboard layout B: status row, centred mic with flanking actions, settings strip, key row; drafts peek`.

### Task 5: Landscape (`Panel.kt`)

**Files:**
- Modify: `apps/phone/app/src/main/java/nixconf/phone/ime/Panel.kt` (`Panel()` only)

**Interfaces:**
- Consumes: Task 4 composables.

- [ ] **Step 1: Branch on orientation** (`LocalConfiguration.current.orientation == ORIENTATION_LANDSCAPE`): row 1 = `StatusRow` (max width 440 dp) and, to its right, the third-row content (`SettingsStrip`/`SessionSummary`); row 2 = `MicRow` in a 440 dp box at the left and, at the right, the newest offered draft (text 2 lines + `Insert`) when idle and one exists, else empty; row 3 = `KeyRow`. Heights 40 + weight + 48 inside the 226 dp (55 % of 411).
- [ ] **Step 2: Check on the device in landscape** (idle, recording, drafts open). Expected: no overlap, the mic in the same place in every state, the list shows three rows.
- [ ] **Step 3: Commit** `Pollen: landscape panel: settings and the newest draft fill the right half`.

### Task 6: Docs and hand-back

**Files:**
- Modify: `docs/plans/2026-11-29-pollen-keyboard-ux-rethink.md` (status line: implemented, with the date and branch)
- Modify: `ARCHITECTURE.md` (the `apps/phone` paragraph: mention `ime/PanelLayout.kt`)

- [ ] **Step 1: Update both docs** in one commit `docs: Pollen keyboard layout B implemented`.
- [ ] **Step 2: `just check`** (raw commands in `justfile`; eval only, the phone app is not evaluated by Nix). Expected: fmt-check and lint pass.
- [ ] **Step 3: Push** (`agent-push`), confirm the `pollen` workflow is green and the alpha pre-release is updated, open the PR with `Affects: none (apps/phone only)` and the device-check notes from Task 4 step 8.
