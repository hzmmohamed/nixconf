# Grove pause, resume and quiet recording: implementation plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Pause and resume a diary recording (by tap, when another app takes the mic, or after a crash), and keep the phone completely silent while capturing.

**Architecture:** A recording keeps one `audio.pdy`. When the file is created, its AES key is also wrapped under a no-auth Android Keystore key into `<entry>/resume.key`, and stays there until stop or cancel. Resuming rebuilds a writable key whose next frame index is the count of whole frames on disk. Quiet mode is Grove's own `AutomaticZenRule` with `INTERRUPTION_FILTER_NONE`, decided by a pure policy and switched off by a failsafe on every Grove start.

**Tech Stack:** Kotlin + Compose (`apps/phone/grove`, `apps/phone/core`), Android Keystore, `NotificationManager` automatic zen rules, `AudioManager.AudioRecordingCallback`; Python (diary-brain).

**Spec:** `docs/superpowers/specs/2026-12-01-grove-pause-quiet-design.md`

## Global Constraints

- Work in a T3 worktree thread on its own branch. Commit per task, finish with `agent-push` and a PR whose body has an `Affects:` line (`nix run .#fleet -- affects`).
- **Never reuse a GCM nonce.** A resumed writer starts at exactly the number of whole frames on disk, and only one writer per entry exists at a time (`EntryStore.activeId`).
- The resume key is written when `audio.pdy` is created (so a crash is resumable) and deleted on stop and on cancel. It is never exported, uploaded or backed up.
- Quiet mode: `INTERRUPTION_FILTER_NONE` (no calls, no alarms, no notifications). If the user's own DND was already on at start, Grove doesn't touch it. The phone must never be left silent after a crash.
- One paused entry at a time. Pauses never expire.
- Meta stays `format: 1`; new fields have defaults.
- Tests: `nix run .#phone-app -- test` (full suite; `--tests` filters break lint). Brain: `nix build --no-link .#checks.x86_64-linux.diary-brain`.
- New UI follows the Grove design system and the mockup the user picks in Task 6. No UI code before that.

## Review Focus

1. **Resume after a crash that left a partial last frame**: the partial frame is cut, the new frames continue the index, and the whole file decrypts in order. Test in Task 1 (`resume_after_partial_frame_continues_index`).
2. **Two resumes in a row** (pause, resume, pause, resume, with the process killed between): no index is ever written twice. Test in Task 1 (`resume_twice_never_reuses_an_index`).
3. **Grove killed while quiet mode is on**: the next Grove start turns the rule off. Test in Task 5 (`failsafe_turns_off_owned_rule_when_nothing_records`).
4. **The user's own DND was on at start**: the stop must not turn it off. Test in Task 5 (`user_dnd_is_left_alone`).
5. **A paused entry reaching the brain**: it must not be transcribed until stopped. Test in Task 4 (`test_paused_entry_waits`).

---

### Task 1: Resumable audio (store + cipher)

**Files:**
- Modify: `apps/phone/grove/src/main/java/nixconf/grove/{EntryCipher.kt,EntryStore.kt,Entry.kt,Export.kt}`
- Create: `apps/phone/grove/src/main/java/nixconf/grove/ResumeKeys.kt`
- Test: `EntryCipherTest.kt`, `EntryStoreTest.kt`, `ExportTest.kt`, `BackupRulesTest.kt`

**Interfaces:**
- Produces:
  - `enum class State { Recording, Paused, Done, Interrupted }`; `Entry.pauses: List<Long> = emptyList()` (audio offsets in ms where a pause happened).
  - `interface ResumeKeys { fun save(entryId: String, secret: ByteArray, noncePrefix: ByteArray); fun load(entryId: String): Pair<ByteArray, ByteArray>?; fun delete(entryId: String) }`. `KeystoreResumeKeys(root: File)` wraps under AES-GCM Keystore alias `grove-resume-v1` (no user auth, non-exportable) into `<entry>/resume.key`. `InMemoryResumeKeys` is for tests.
  - `EntryKey.resumed(secret, noncePrefix, header: ByteArray, nextIndex: Long): EntryKey` (writable), and `FrameWriter(out, key, role, startIndex: Long = 0)`.
  - `EntryStore(..., resumeKeys: ResumeKeys)`. `OpenEntry.appendAudio` saves the resume key when it creates `audio.pdy`, and `finish` and `discard` delete it.
  - `EntryStore.resume(id: String): OpenEntry`: requires no live writer, truncates to `wholeFramesEnd`, counts frames, sets `activeId`, and sets meta state to `Recording`. It throws `NotResumable` when there's no resume key.
  - `EntryStore.list`: an entry stored `Recording` or `Paused` with no live writer reads as `Paused` if a resume key exists, else `Interrupted` (as today).
  - `Export`/backup: `resume.key` is never included.

- [ ] **Step 1: Write the failing tests**:
  - `resume_continues_frames` (write 3 frames, resume, write 2 → reading yields 5 in order).
  - `resume_after_partial_frame_continues_index`.
  - `resume_twice_never_reuses_an_index` (collect every frame index ever encrypted via a test seam → no duplicates).
  - `resume_key_saved_on_first_audio_and_deleted_on_finish_and_discard`.
  - `crashed_recording_lists_as_paused_with_key_else_interrupted`.
  - `resume_without_key_throws`.
  - `export_skips_resume_key`.
- [ ] **Step 2: Run, expect FAIL.** **Step 3: Implement.** **Step 4: Run, expect PASS.**
- [ ] **Step 5: Commit** `grove: resumable audio`.

### Task 2: Pause and resume in the recorder

**Files:**
- Modify: `DiaryRecording.kt`, `RecordStage.kt`, `DiaryService.kt` (actions only, no UI)
- Test: `DiaryRecordingTest.kt`, `RecordStageTest.kt`

**Interfaces:**
- Consumes: `EntryStore.resume`, `State.Paused`, `Entry.pauses` (Task 1).
- Produces:
  - `RecState.Paused(entryId: String, durationMs: Long)`
  - `DiaryRecording.pause(reason: PauseReason)`, with `enum class PauseReason { User, MicTaken, Crash }`. It flushes, stops the source, appends the offset to `pauses`, writes state `Paused`, clears `activeId`, and keeps the resume key.
  - `DiaryRecording.resume(entryId: String)`: reopens via `EntryStore.resume`, starts a fresh encoder (same codec config) and the source, state `Recording`. Time continues from `durationMs`.
  - `stop()` and `cancel()` work from `Paused`.
  - `begin()` returns false while an entry is `Paused` and exposes `pausedId: String?`, so the UI can ask "resume or save and start new".
  - `DiaryService.ACTION_PAUSE`, `ACTION_RESUME`. While paused the service drops the microphone foreground type and shows an ongoing "Diary paused · m:ss" notification with Resume / Stop.
  - On process start, `GroveServices` finds a `Paused`-listed entry and sets `pausedId` (Crash reason).

- [ ] **Step 1: Write the failing tests**: `pause_then_resume_continues_same_entry` (one entry id, durations add up, `pauses == [offset]`), `stop_from_paused_finishes`, `cancel_from_paused_discards`, `begin_refused_while_paused`, `crashed_entry_becomes_paused_on_start`.
- [ ] **Step 2: Run, expect FAIL.** **Step 3: Implement.** **Step 4: Run, expect PASS.**
- [ ] **Step 5: Commit** `grove: pause and resume`.

### Task 3: Pause when another app takes the microphone

**Files:**
- Modify: `apps/phone/core/src/main/java/nixconf/core/audio/Recorder.kt` (+ its `AudioSource` interface), `DiaryRecording.kt`
- Test: `DiaryRecordingTest.kt` (fake source), core recorder test if one exists

**Interfaces:**
- Produces: `AudioSource.onLost: (() -> Unit)?`. `Recorder` registers an `AudioManager.AudioRecordingCallback` and fires `onLost` when its own config reports `isClientSilenced`, or when `read()` returns an error code. `DiaryRecording` maps `onLost` to `pause(PauseReason.MicTaken)` instead of failing.

- [ ] **Step 1: Write the failing test**: `mic_lost_pauses_instead_of_failing`.
- [ ] **Step 2: Run, expect FAIL.** **Step 3: Implement.** **Step 4: Run, expect PASS.**
- [ ] **Step 5: Commit** `grove: pause when the mic is taken`.

### Task 4: Brain waits for paused entries

**Files:** Modify `modules/packages/diary-brain/diary_brain/service.py` (`_schedule`: ready only when `state not in ("Recording", "Paused")`), and protocol doc §5.3 ("Transcription waits for a meta whose state is neither Recording nor Paused"). Test: `tests/test_http.py`.

- [ ] **Step 1:** `test_paused_entry_waits` (a meta with `Paused` and audio → no job; then `Done` → a job). **Step 2:** FAIL. **Step 3:** Implement. **Step 4:** PASS (`nix build --no-link .#checks.x86_64-linux.diary-brain`). **Step 5:** Commit `diary-brain: paused entries wait`.

### Task 5: Quiet mode (policy, Android adapter, failsafe)

**Files:**
- Create: `apps/phone/grove/src/main/java/nixconf/grove/Quiet.kt`
- Modify: `GroveServices.kt`, `DiaryService.kt`, the boot receiver (whichever reschedules `Nudges`), `AndroidManifest.xml` (`ACCESS_NOTIFICATION_POLICY`), the settings store (`quietWhileCapturing: Boolean = true`)
- Test: `QuietTest.kt`, `ManifestTest.kt`

**Interfaces:**
- Produces:
  - `data class QuietState(val granted: Boolean, val enabled: Boolean, val userFilterActive: Boolean, val owned: Boolean)`
  - `enum class QuietAction { None, Activate, Deactivate }`
  - `object QuietPolicy { fun onCaptureStart(s: QuietState): QuietAction; fun onCaptureEnd(s: QuietState): QuietAction; fun onAppStart(s: QuietState, capturing: Boolean): QuietAction }`. "Owned" means Grove activated the rule, persisted in prefs.
  - `class QuietMode(context)`: `granted()`, `requestAccessIntent()` (`ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS`), `activate()` / `deactivate()` via one `AutomaticZenRule` named "Diary" (`INTERRUPTION_FILTER_NONE`, created once, id in prefs) and `setAutomaticZenRuleState`, `userFilterActive()` (current filter ≠ ALL while not owned), `setPaused(true|false)` for the mid-session chip.
  - Capture start and end hooks are called by spoken recording (start, pause, resume, stop, cancel), typed writing (Write opened, closed) and the paper loop (entered, left). The failsafe runs from `GroveServices` init and the boot receiver.

- [ ] **Step 1: Write the failing tests** (`QuietTest`):
  - `activates_on_start_when_granted_and_enabled`
  - `user_dnd_is_left_alone`: `userFilterActive` → start `None`, end `None`
  - `deactivates_only_what_it_owns`
  - `not_granted_does_nothing`
  - `failsafe_turns_off_owned_rule_when_nothing_records`
  - `failsafe_keeps_rule_while_capturing`
  - `ManifestTest`: `ACCESS_NOTIFICATION_POLICY` declared
- [ ] **Step 2: Run, expect FAIL.** **Step 3: Implement.** **Step 4: Run, expect PASS.**
- [ ] **Step 5: Commit** `grove: quiet mode`.

### Task 6: Mockups (gate)

- [ ] **Step 1:** Use the `ui-mockups` skill for:
  - the record screen with Pause/Resume beside Stop/Cancel/Mark, and the paused state;
  - the chip row (Quiet on/off, airplane, Wi-Fi) on the record, Write and paper screens;
  - the Home "paused" row;
  - the paused notification;
  - the "resume the paused entry, or save it and start new?" prompt;
  - the first-run Do Not Disturb access prompt and the "not silenced" chip;
  - pause markers on the entry's waveform.
- [ ] **Step 2:** Commit the mockups and **stop until the user picks**. Record the pick in `decision.md`.

### Task 7: UI (after the pick)

**Files:** `RecordActivity.kt`, `ui/HomeScreen.kt`, `ui/WriteScreen.kt`, `ui/PaperFlow.kt`, `ui/EntryScreen.kt` (pause markers on the waveform), `ui/SettingsScreen.kt` (Quiet switch), `DiaryService.kt` (notification), new `ui/CaptureChips.kt`. Test: pure state tests for the chip and prompt logic (`CaptureChipsTest.kt`).

**Interfaces:**
- Consumes: Tasks 2, 3 and 5.
- Produces: `@Composable fun CaptureChips(quiet: QuietChip, airplaneOn: Boolean, wifiOn: Boolean, onQuiet: () -> Unit, onAirplane: () -> Unit, onWifi: () -> Unit)`. Airplane opens `Settings.ACTION_AIRPLANE_MODE_SETTINGS`, Wi-Fi opens `Settings.Panel.ACTION_WIFI`. State is read from `Settings.Global.AIRPLANE_MODE_ON` and `WifiManager.isWifiEnabled`, refreshed on resume.

- [ ] **Step 1:** Write `CaptureChipsTest` (chip states: on, off by user, not granted, user's own DND) and run it (FAIL). **Step 2:** Build to the mockup. **Step 3:** Run the suite (PASS), then `nix run .#phone-app -- build --alpha grove`. **Step 4:** List the on-phone checks for the user, then commit, `just check`, `agent-push`, and open the PR with the `Affects:` line.
