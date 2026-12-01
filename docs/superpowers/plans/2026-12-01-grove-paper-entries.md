# Grove paper entries and photos: implementation plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Paper diary entries (photograph, read aloud, written-on date at day/month/season/year precision, optionally guessed) and photos on any entry, encrypted and synced to diary-brain.

**Architecture:** Photos are extra PDY1 files (`photo-<id>.pdy`, new role 4) in the entry's folder, listed in meta. diary-brain gets one immutable upload route, and Grove's upload queue sends photos between audio and meta, never holding meta back. The journal places each entry on its "journal day": recorded day for everyday entries, written-on for paper.

**Tech Stack:** Kotlin + Compose (Grove, `apps/phone/grove`), kotlinx.serialization, CameraX, Android photo picker; Python 3 stdlib + cryptography/SQLCipher (diary-brain, `modules/packages/diary-brain`).

**Spec:** `docs/superpowers/specs/2026-12-01-grove-paper-entries-design.md`

## Global Constraints

- Work in a T3 worktree thread on its own branch. Commit per task, finish with `agent-push` + `gh pr create`, `Affects:` line from `nix run .#fleet -- affects`.
- Meta stays `format: 1`. New fields have defaults, so old readers ignore them (`DiaryJson` has `ignoreUnknownKeys`).
- No plaintext at rest on the phone: photo bytes are plaintext only in memory, between capture/decode and sealing, and when displayed.
- Photo JPEG: long edge ≤ 3000 px, quality 85, no EXIF. One PDY1 frame, so ciphertext must be ≤ `MAX_FRAME_CT` (4 MiB). If a photo is over that, re-encode at quality 75, then 65.
- `ROLE_PHOTO = 4` (meta 1, audio 2, transcript 3), on the phone, in `diary_recover.py` and in the brain.
- Seasons: northern meteorological (spring Mar–May, summer Jun–Aug, autumn Sep–Nov, winter Dec–Feb, labelled across the year boundary: "Winter 2019/20"). A "~" prefix on every guessed label.
- Brain `max_photo_bytes` default `8 << 20`.
- Grove tests: `nix run .#phone-app -- test` (butternut only; CI `phone.yml` runs the same). Brain tests: `nix build --no-link .#checks.x86_64-linux.diary-brain`. Recover tool: `python3 -m unittest discover -s apps/phone/grove/tools/tests`.
- New UI follows `docs/plans/2026-11-29-grove-design-system.md` and the mockup the user picks in Task 8. No UI code before that pick (Tasks 9–10).

## Review Focus

1. **A page photo over 4 MiB after encoding** (a dense, high-detail page): it must be re-encoded smaller, not crash or be dropped. Test in Task 5 (`encodeUnderCap_steps_quality_down`).
2. **An entry hidden while one of its photos is rejected**: hide must still reach the brain. Test in Task 7 (`rejected_photo_does_not_hold_meta`).
3. **Re-pairing / re-wrap after photos were uploaded**: the re-wrapped photo is `stored`, not `409`. Tests in Task 4 (`addRecipients_rewraps_photos`) and Task 6 (`test_photo_rewrap_is_stored`).
4. **A photo removed from an entry**: its file is gone from the phone and, after the next meta, from the brain. Tests in Task 4 (`removePhoto_deletes_file`) and Task 6 (`test_meta_drops_unlisted_photos`).
5. **A paper entry with no written-on date, or one whose span crosses a year (winter)**: it shows under "Needs a date" / its winter group and sorts without crashing. Tests in Task 1 (`winter_label_spans_years`) and Task 2 (`undated_paper_goes_to_needs_a_date`).

---

### Task 1: Written-on date model and labels

**Files:**
- Create: `apps/phone/grove/src/main/java/nixconf/grove/WrittenOn.kt`
- Modify: `apps/phone/grove/src/main/java/nixconf/grove/Entry.kt` (`Kind`, `Entry` fields)
- Modify: `apps/phone/grove/src/main/java/nixconf/grove/ui/GroveFormat.kt` (add `writtenOn`)
- Test: `apps/phone/grove/src/test/java/nixconf/grove/WrittenOnTest.kt`, `EntryTest.kt`

**Interfaces:**
- Produces:
  - `enum class Kind { spoken, typed, paper }`
  - `enum class Precision { day, month, season, year }`, `enum class Season { spring, summer, autumn, winter }`
  - `@Serializable data class WrittenOn(val from: String, val to: String, val precision: Precision, val guess: Boolean = false)`
  - `object WrittenOns { fun day(d: LocalDate, guess: Boolean = false): WrittenOn; fun month(y: Int, m: Int, guess: Boolean = false): WrittenOn; fun season(year: Int, s: Season, guess: Boolean = false): WrittenOn; fun year(y: Int, guess: Boolean = false): WrittenOn }`. For winter, `year` is the year its December falls in.
  - `val WrittenOn.fromDate: LocalDate`, `val WrittenOn.toDate: LocalDate`
  - `Entry.writtenOn: WrittenOn? = null`, `Entry.photos: List<Photo> = emptyList()` (`Photo` from Task 4. Declare it here as `@Serializable data class Photo(val id: String, val role: PhotoRole, val takenAt: Long? = null, val width: Int, val height: Int, val source: PhotoSource)` with `enum class PhotoRole { page, photo }`, `enum class PhotoSource { camera, gallery }`)
  - `GroveFormat.writtenOn(w: WrittenOn, today: LocalDate, locale: Locale): String`

- [ ] **Step 1: Write the failing tests** in `WrittenOnTest`:
  - `day_span_is_one_day`: `WrittenOns.day(2019-03-14)` → `from == to == "2019-03-14"`, precision `day`.
  - `month_span`: `month(2019, 2)` → `"2019-02-01".."2019-02-28"`.
  - `season_spans`: spring 2019 → `"2019-03-01".."2019-05-31"`; winter 2019 → `"2019-12-01".."2020-02-29"`.
  - `year_span`: `"2019-01-01".."2019-12-31"`.
  - `labels` (Locale.UK, today 2026-12-01): `"14 Mar 2019"`, `"Mar 2019"`, `"Spring 2019"`, `"2019"`, guess → `"~Spring 2019"`.
  - `winter_label_spans_years`: winter 2019 → `"Winter 2019/20"`.
  - In `EntryTest`: `paper_entry_round_trips` (an `Entry` with `kind = paper`, `writtenOn`, two `photos` encodes and decodes equal), and `old_meta_without_new_fields_decodes` (JSON without `writtenOn`/`photos` → null / empty).
- [ ] **Step 2: Run, expect FAIL** (`nix run .#phone-app -- test -- --tests 'nixconf.grove.WrittenOnTest' --tests 'nixconf.grove.EntryTest'`): unresolved `WrittenOn`.
- [ ] **Step 3: Implement** `WrittenOn.kt`, the `Entry`/`Kind` additions and `GroveFormat.writtenOn`. Month/day labels go through the existing `GroveFormat` formatter helpers, and the season names go in `strings.xml`-backed lookups only at the composable layer. `GroveFormat.writtenOn` takes English season names via a `seasonName: (Season) -> String` parameter with a default for tests, matching how `dayDescription` takes its words.
- [ ] **Step 4: Run, expect PASS.**
- [ ] **Step 5: Commit** `grove: written-on date and paper kind`.

### Task 2: Journal day, grouping, week strip

**Files:**
- Modify: `apps/phone/grove/src/main/java/nixconf/grove/ui/JournalDays.kt`, `ui/WeekStrip.kt`, `Entry.kt` (`sortKey`)
- Test: `JournalDaysTest.kt`, `WeekStripTest.kt`

**Interfaces:**
- Consumes: `WrittenOn`, `Kind.paper` (Task 1).
- Produces:
  - `fun Entry.journalDay(): LocalDate?`: `recordedOn()` unless `kind == paper`. For paper it is `writtenOn.fromDate` when precision is `day`, else null (period), and also null when `writtenOn == null`.
  - `sealed interface JournalGroup { data class Day(val date: LocalDate, val entries: List<Entry>, val readInToday: List<Entry> = emptyList()); data class Period(val writtenOn: WrittenOn, val entries: List<Entry>); data class NeedsDate(val entries: List<Entry>) }`
  - `fun journalGroups(entries: List<Entry>, today: LocalDate): List<JournalGroup>` replaces `journalDays`. Update its caller in `HomeScreen.kt` to render `Day` as today (plus a placeholder text row for `readInToday` and `Period`/`NeedsDate` headers using existing `DayHeader`/`EntryRow`). Final visuals come in Task 10.

- [ ] **Step 1: Write the failing tests** in `JournalDaysTest`:
  - `paper_entry_sits_on_written_day`: paper written 2019-03-14, recorded today → in a `Day(2019-03-14)` group, not today's.
  - `period_group_sorts_at_period_end`: groups for Day 2019-06-02, Period spring 2019 (ends 05-31), Day 2019-05-30 come out in that order (newest first, period placed by its `toDate`, before a day on that same date).
  - `undated_paper_goes_to_needs_a_date`: `NeedsDate` is first, ahead of today.
  - `read_in_today_row`: two old paper entries recorded today → today's `Day.readInToday` has both. A paper entry written today (day precision, today) is in `Day(today).entries` and not in `readInToday`.
  - Keep `groups_by_recorded_day_newest_first` and the hidden-entry test passing against `journalGroups`.
  - In `WeekStripTest`: `paper_counts_on_written_day` (a paper entry written yesterday, recorded today, counts for yesterday) and `digitizing_does_not_fill_today` (three paper entries written in 2019, recorded today → today's count 0).
- [ ] **Step 2: Run, expect FAIL.**
- [ ] **Step 3: Implement.** `weekStrip` groups by `journalDay()` and skips nulls. Update the `weekStrip` doc comment, which currently says "never by about": now it's the journal day. `Entry.sortKey()` uses `writtenOn.fromDate` for paper.
- [ ] **Step 4: Run, expect PASS** (whole suite, since `journalDays` callers moved).
- [ ] **Step 5: Commit** `grove: journal day groups paper entries by written-on`.

### Task 3: Drop "About when?" for everyday entries

**Files:**
- Modify: `WrapUp.kt`, `ui/WrapUpPanel.kt`, `ui/WriteScreen.kt`, `ui/EntryScreen.kt`, `RecordActivity.kt` (whatever renders `AboutWhen` and Change day)
- Test: `WrapUpTest.kt`

**Interfaces:**
- Produces: `WrapUp(scale, words)` without `about`. `WrapUp.applyTo(entry)` sets mood only and **leaves `entry.about` untouched** (old values stay). `AboutChoice`, `Entry.withDay`, the `AboutWhen` composable and the Entry screen's "Change day" are removed. `GroveFormat.about` and the row label stay, for old entries.

- [ ] **Step 1: Update tests**: delete about-choice tests in `WrapUpTest` and add `applyTo_keeps_existing_about` (an entry with `About.Day("2026-11-25")` keeps it after `applyTo`) and `changed_ignores_about`.
- [ ] **Step 2: Run, expect FAIL** (old signature).
- [ ] **Step 3: Implement**: remove the about plumbing and its strings (`rg -n "about_when|AboutWhen|withDay" apps/phone/grove` must come back empty, apart from `GroveFormat.about`).
- [ ] **Step 4: Run, expect PASS.**
- [ ] **Step 5: Commit** `grove: drop About when? from wrap-ups`.

### Task 4: Sealed photo files in the entry store, export and recovery

**Files:**
- Modify: `EntryCipher.kt` (`ROLE_PHOTO`), `EntryStore.kt`, `Export.kt`, `apps/phone/grove/tools/diary_recover.py`
- Test: `EntryStoreTest.kt`, `RewrapTest.kt`, `ExportTest.kt`, `apps/phone/grove/tools/tests/test_diary_recover.py`

**Interfaces:**
- Consumes: `Photo`, `PhotoRole`, `PhotoSource` (Task 1).
- Produces:
  - `const val ROLE_PHOTO: Byte = 4`; `fun photoFileName(photoId: String) = "photo-$photoId.pdy"`
  - `EntryStore.addPhoto(entryId: String, jpeg: ByteArray, role: PhotoRole, source: PhotoSource, width: Int, height: Int, takenAt: Long?): Photo`: seals one frame to `recipients()` (`.tmp`, fsync, rename, fsync dir), then appends the `Photo` (new ULID) to meta under `metaLock`. If the meta write fails, delete the file. Public keys only. Works for an `OpenEntry` too: `OpenEntry.addPhoto(...)` delegates, updating its in-memory entry.
  - `EntryStore.removePhoto(entryId: String, photoId: String)`: meta first, then the file.
  - `ReadEntry.readPhoto(photoId: String): ByteArray` (needs the private key).
  - `addRecipients` returns rewraps for meta, audio and each photo file.
  - `exportSealed` includes `photo-*.pdy` (name matches `^photo-[0-9A-HJKMNP-TV-Z]{26}\.pdy$`).
  - `diary_recover.py`: `ROLE_PHOTO = 4`; writes `DIR/<id>/photo-<photoId>.jpg` (0600) for each `photo-*.pdy`.

- [ ] **Step 1: Write the failing tests**:
  - `addPhoto_seals_and_lists` (bytes on disk don't contain the JPEG; `readPhoto` returns them; meta lists the photo).
  - `addPhoto_rolls_back_on_meta_failure` (inject failure via the recipients seam → no `photo-*.pdy` left).
  - `removePhoto_deletes_file`.
  - `addRecipients_rewraps_photos` (frames byte-identical, header gains the recipient).
  - `export_includes_photos`.
  - `recover_writes_photo_jpg`: build a fixture with the Kotlin-compatible `seal` in the Python test helpers.
- [ ] **Step 2: Run, expect FAIL.**
- [ ] **Step 3: Implement.** Photo frames go through `FrameWriter(out, key, ROLE_PHOTO)` and are read with `FrameReader(..., ROLE_PHOTO)`, requiring exactly one frame.
- [ ] **Step 4: Run, expect PASS** (Grove suite and the recover tool tests).
- [ ] **Step 5: Commit** `grove: sealed photo files`.

### Task 5: Photo preparation (orient, scale, re-encode, EXIF-free)

**Files:**
- Create: `apps/phone/grove/src/main/java/nixconf/grove/PhotoPrep.kt`
- Test: `PhotoPrepTest.kt`

**Interfaces:**
- Produces:
  - `fun targetSize(width: Int, height: Int, maxEdge: Int = 3000): Pair<Int, Int>` (keeps aspect, never upscales)
  - `fun encodeUnderCap(encode: (quality: Int) -> ByteArray, cap: Int = MAX_FRAME_CT - 16): ByteArray?`: tries 85, 75, 65 and returns null if all are over the cap.
  - `fun isJpeg(bytes: ByteArray): Boolean` (`FF D8 FF`)
  - Android-only (no JVM test): `fun prepareFromUri(resolver: ContentResolver, uri: Uri): Prepared?` (decode with `ImageDecoder`, which applies EXIF orientation, scale to `targetSize`, `Bitmap.compress(JPEG)`, giving EXIF-free output, takenAt from `ExifInterface` `DateTimeOriginal` read before decoding) and `fun prepareFromCapture(image: ImageProxy): Prepared` (rotate by `imageInfo.rotationDegrees`). `data class Prepared(val jpeg: ByteArray, val width: Int, val height: Int, val takenAt: Long?)`.

- [ ] **Step 1: Write the failing tests**: `targetSize_scales_long_edge` (4000×3000 → 3000×2250; 1000×800 unchanged), `encodeUnderCap_steps_quality_down` (fake encoder over cap at 85, under at 75 → called with 85 then 75 and returns the 75 bytes; all over → null), `isJpeg`.
- [ ] **Step 2: Run, expect FAIL.** **Step 3: Implement.** **Step 4: Run, expect PASS.**
- [ ] **Step 5: Commit** `grove: photo preparation`.

### Task 6: diary-brain photo route

**Files:**
- Modify: `modules/packages/diary-brain/diary_brain/{api.py,service.py,store.py,sealed.py,config.py,metrics.py}`, `docs/plans/2026-11-29-diary-brain-protocol.md` (new §5.5, error code row, `brain_info` field)
- Test: `modules/packages/diary-brain/tests/test_http.py` (photo fixtures via `tests/helpers.py`)

**Interfaces:**
- Produces:
  - Route `PUT /v1/entries/{ID}/photos/{PHOTO_ID}` (`PHOTO_ID` = ULID regex), limit `cfg.max_photo_bytes`, handler `brain.put_photo(device_id, entry_id, photo_id, body)` → `{"entry_id", "file": "photo", "photo_id", "result", "sha256", "size"}`.
  - `sealed.ROLE_PHOTO = 4`. Validation: `open_sealed(..., ROLE_PHOTO)`, exactly one frame, plaintext starts with `FF D8 FF`, else `422 bad_file`.
  - Comparison against the stored file: same SHA-256 → `unchanged`; same secret, nonce prefix and body → `stored` (re-wrap); else `409 immutable`.
  - `Store.photo_path(entry_id, photo_id)`, `read_photo`, `write_photo`, `photo_ids(entry_id)`, `delete_photo`. Files only, **no DB schema change** (`SCHEMA_VERSION` unchanged). Purge already unlinks every file.
  - After `put_meta` stores: delete stored photos whose id isn't in `meta["photos"][*]["id"]` (a missing or non-list `photos` counts as empty).
  - `brain_info()` adds `"max_photo_bytes"`, which Grove reads as "photos supported".
  - Metric: `diary_brain_uploads_total{file="photo"}`.

- [ ] **Step 1: Write the failing tests**: `test_photo_upload` (stored, then unchanged), `test_photo_is_immutable` (different photo, same id → 409 `immutable`), `test_photo_rewrap_is_stored`, `test_photo_not_jpeg_rejected` (422), `test_photo_too_large` (413), `test_meta_drops_unlisted_photos`, `test_purge_removes_photos`, `test_brain_info_has_max_photo_bytes`.
- [ ] **Step 2: Run, expect FAIL** (`nix build --no-link .#checks.x86_64-linux.diary-brain`).
- [ ] **Step 3: Implement**, and write protocol §5.5 matching spec §6, including the queue rule that photos never hold meta.
- [ ] **Step 4: Run, expect PASS.**
- [ ] **Step 5: Commit** `diary-brain: photo uploads`.

### Task 7: Grove uploads photos

**Files:**
- Modify: `sync/UploadQueue.kt`, `sync/SyncEngine.kt` (`LocalScan`, `perform`, `outcomeOf`, pass start), `sync/BrainClient.kt`, `sync/SyncText.kt`/`ui/SyncScreen.kt` (one count line)
- Test: `sync/UploadQueueTest.kt`, `sync/SyncEngineTest.kt` (with `FakeBrain` gaining the route)

**Interfaces:**
- Consumes: `photoFileName` (Task 4), the brain route and `max_photo_bytes` (Task 6).
- Produces:
  - `LocalEntry(id, meta, audio, photos: Map<String, FileStamp> = emptyMap())`
  - `EntrySync.brainPhotos: Map<String, FileRef> = emptyMap()`, `EntrySync.photoStamps: Map<String, FileStamp> = emptyMap()`
  - `SyncState.photosSupported: Boolean? = null` (null = unknown)
  - `UploadTask.Photo(id: String, photoId: String, stamp: FileStamp)`; the rejection file key is `"photo-$photoId"`
  - `BrainClient.putPhoto(entryId: String, photoId: String, body: Body): UploadResult`; `BrainInfo.maxPhotoBytes: Long? = null`
  - `SyncSummary.photosWaiting: Int`, `SyncSummary.brainNeedsUpdate: Boolean`
- Rules: `next()` per entry is audio → photos (sorted by id) → meta. A photo is skipped when it's on the brain with that sha, rejected for that sha, lacks the brain recipient, or `photosSupported != true`, and **meta never waits on photos**. At pass start, when `photosSupported != true`, fetch `brainInfo()` and set it from `maxPhotoBytes != null`. A `404` on the photo route sets `photosSupported = false`, not a `Rejected`. A purge clears `brainPhotos`. `withFeed` leaves `brainPhotos` alone (the feed doesn't carry them).

- [ ] **Step 1: Write the failing tests**: `photos_go_between_audio_and_meta`, `rejected_photo_does_not_hold_meta`, `unsupported_brain_skips_photos_but_sends_meta`, `photo_404_marks_unsupported`, `photo_retry_after_rewrap` (new sha → task again), `purge_clears_photos`, and in `SyncEngineTest` `uploads_entry_with_photos_end_to_end` against `FakeBrain`.
- [ ] **Step 2: Run, expect FAIL.** **Step 3: Implement.** **Step 4: Run, expect PASS.**
- [ ] **Step 5: Commit** `grove: sync photos`.

### Task 8: Mockups (gate)

- [ ] **Step 1:** Invoke the `ui-mockups` skill for: the camera capture screen (multi-shot, retake, reorder), the paper loop (photograph → read aloud → written-on → next/done), the written-on picker (precision chips, pickers, guess toggle), the Entry screen photo strip + viewer + "Add photo", and the Home groups (period header, "Needs a date", "N paper entries read in").
- [ ] **Step 2:** Commit the mockups and **stop until the user picks**. Record the picks in the mockups' `decision.md`.

### Task 9: Photos UI (after Task 8's pick)

**Files:**
- Create: `ui/CameraScreen.kt`, `ui/PhotoStrip.kt`, `ui/PhotoViewer.kt`
- Modify: `ui/EntryScreen.kt`, `ui/WriteScreen.kt` (wrap-up "Add photo"), `ui/DiaryActivity.kt` (`Screen` states), `AndroidManifest.xml` (`CAMERA`), `grove/build.gradle.kts` + `gradle/libs.versions.toml` (CameraX `camera-camera2`, `camera-lifecycle`, `camera-view`, latest stable)
- Test: `ManifestTest.kt` (CAMERA declared; no `READ_MEDIA_IMAGES`, since the photo picker needs none)

**Interfaces:**
- Consumes: `EntryStore.addPhoto/removePhoto/readPhoto` (Task 4), `prepareFromCapture`/`prepareFromUri` (Task 5).
- Produces: `@Composable fun CameraScreen(onShots: (List<Prepared>) -> Unit, onCancel: () -> Unit)`, which captures with `ImageCapture.takePicture(executor, OnImageCapturedCallback)` only (never to a file), and `@Composable fun PhotoStrip(entry: Entry, load: (String) -> ImageBitmap?, onAdd: () -> Unit, onOpen: (String) -> Unit)`.

- [ ] **Step 1:** Write `ManifestTest` assertions and run (FAIL). **Step 2:** Build the screens to the picked mockup. Gallery goes through `rememberLauncherForActivityResult(PickVisualMedia())`. Decoded bitmaps are held in memory only. **Step 3:** Run the suite (PASS) and an alpha build (`nix run .#phone-app -- build --alpha grove`), then check on the phone: take two photos, one gallery photo, remove one, then sync. **Step 4:** Commit `grove: photos on entries`.

### Task 10: Paper loop and Home groups UI (after Task 8's pick)

**Files:**
- Create: `ui/PaperFlow.kt` (state + screen), `ui/WrittenOnPicker.kt`
- Modify: `ui/HomeScreen.kt` (third capture action, `JournalGroup` rendering), `ui/EntryScreen.kt` ("Written ~Spring 2019 · read in 1 Dec 2026", "Change written-on" for paper), `DiaryRecording.kt` (start a recording with `Kind.paper`)
- Test: `PaperFlowTest.kt` (pure state)

**Interfaces:**
- Consumes: Tasks 1, 2, 4, 9.
- Produces: `data class PaperFlowState(val step: PaperStep, val entryId: String?, val writtenOn: WrittenOn?, val previous: WrittenOn?)` with `enum class PaperStep { Photos, Read, WrittenOn, Saved }` and pure transitions `next(state, event): PaperFlowState`.
- Rules (from spec §7): the entry is created on the first photo or on record start, whichever comes first (`Kind.paper`, codec opus, audio optional). Written-on is **pre-filled** from `previous` (or today/day/not guessed for the first entry of a session) but only saved on confirm, so abandoning leaves `writtenOn = null`. No mood step. "Next entry" resets to `Photos` with `previous` = what was just saved.

- [ ] **Step 1: Write the failing tests**: `next_entry_prefills_previous_written_on`, `abandon_before_confirm_leaves_null`, `first_entry_defaults_to_today`, `photos_only_entry_is_kept`.
- [ ] **Step 2: Run, expect FAIL.** **Step 3: Implement** the state and screens to the mockup. **Step 4: Run, expect PASS**, then do an alpha build and an on-phone pass through three entries of an old notebook.
- [ ] **Step 5: Commit** `grove: paper entries`, then run `just check`, `agent-push`, open the PR with the `Affects:` line, and link it.
