# Grove: paper entries and photos (design, 2026-12-01)

Status: draft for the user's review. Builds on
`docs/plans/2026-11-28-voice-diary-design.md` (§5.9 photos, §5.12 backfill),
the sync protocol `docs/plans/2026-11-29-diary-brain-protocol.md`, and the
Grove app in `apps/phone/grove/`.

## 1. Intent

The user's diary is scattered across loose papers and notebooks, and they will
keep writing on paper some of the time. They want all of it in Grove, in one
system. A paper entry comes in by **photographing it and reading it aloud**.
The photo is the original and the recording gives the transcript.

The user also corrected what an entry's date means:

- An everyday entry belongs to the day it was recorded. "Yesterday was rough"
  is part of the content, not metadata. The "About when?" choice Grove asks
  after every recording is not something they use.
- A paper entry belongs to the day it was **written**. The day it was read in
  is only when it was digitized. That date is often uncertain: "spring 2019",
  or just a year, sometimes guessed from what the page says.

Photos are wanted on any entry, not only paper ones. Camera or gallery is
enough now. Picking from Immich comes later.

## 2. Goals, non-goals, anti-goals

Goals
1. A "From paper" entry: photograph, read aloud, set when it was written.
   Done one entry at a time in a loop through a notebook.
2. A written-on date at day, month, season or year precision, each optionally
   marked as a guess, and editable later.
3. Paper entries appear in the journal at their written-on date. Entries with
   only a coarse date are grouped under their period.
4. "Add photo" (camera or gallery) on every entry.
5. Photos are encrypted like audio, backed up to diary-brain, included in
   export and recovery, and removed by hide/purge like the rest.
6. "About when?" goes away for everyday entries.

Non-goals (this round)
- Reading handwriting off the photo (OCR). Reading aloud is the transcript.
- Immich picking, "tell this one" from a photo, events/albums (later, §5.9 of
  the voice-diary design).
- One photo shared by several entries. If two entries share a page, the user
  takes two photos.
- Importing audio files or notes-app text (the rest of §5.12).
- Fetching photos back from the brain to a second phone.

Anti-goals (a failure even if it works)
- Page photos ever sitting unencrypted on the phone, or ending up in the
  phone's gallery or Immich. A diary page is diary content.
- A digitizing session reading as "you recorded 12 entries today" in the week
  strip, or the old entries cluttering today.
- A guessed date that looks the same as a known one.
- Losing the original: a photo that never leaves the phone.

## 3. Approaches (chosen: A)

- **A. Photos as extra sealed files in the entry's folder** *(chosen)*. Each
  photo is a PDY1 file next to `audio.pdy`, and the entry's meta lists them.
  Sync gets one new upload route and uses the existing queue, retries and
  keys. Smallest change. Fits "a photo belongs to exactly one entry". Later
  Immich links can go in the same list as a reference instead of a file.
- B. Photos as first-class objects with their own ids and storage, linked from
  entries. Ready for events and reuse, but about twice the work (new storage,
  new sync stream, orphan cleanup) for flexibility the user doesn't want.
- C. Phone-only photos first, sync later. Fastest, but the original exists
  only on the phone, which matters once old paper is thrown away.
- Rejected outright: photos embedded in meta. Every small edit would
  re-upload every image.

## 4. Data model (`Entry.kt`)

Meta stays `format: 1`. The new fields are additive, and readers already
ignore unknown keys (`DiaryJson`).

- `Kind.paper`: a spoken recording of reading a paper entry aloud. It has
  audio (Opus) like `Kind.spoken`, so transcription works unchanged. The
  brain stores `kind` as a free string (`db.py`), so no brain change is
  needed for this.
- `writtenOn: WrittenOn?`. Set on paper entries, absent on others. A paper
  entry abandoned before the written-on step has none and shows under
  "Needs a date" (§7) until the user sets one. The previous entry's date is
  never saved unconfirmed *(my call)*.
  ```
  WrittenOn { from: "YYYY-MM-DD", to: "YYYY-MM-DD",   // inclusive span
              precision: day | month | season | year,
              guess: Boolean }
  ```
  Storing a span makes sorting and grouping simple. `precision` only drives
  the label ("14 Mar 2019", "Mar 2019", "Spring 2019", "2019", with a "~"
  prefix when guessed). Seasons are northern-hemisphere meteorological
  seasons (spring Mar–May, summer Jun–Aug, autumn Sep–Nov, winter Dec–Feb).
  Winter spans the year boundary and is labelled "Winter 2019/20" *(builder's
  call on the exact labels)*.
- `photos: List<Photo>` (default empty), in the order shown:
  ```
  Photo { id: ULID, role: page | photo, takenAt: epoch ms?,
          width: Int, height: Int, source: camera | gallery }
  ```
  The file is `<entry dir>/photo-<id>.pdy`. `role: page` marks a photo of the
  paper itself. `photo` is anything else attached to an entry.
- `about`: no longer written by the UI. Existing values stay readable and
  keep their current row label. `About.Range` stays reserved for the future
  weekly review. `Entry.sortKey()` and `GroveFormat` keep handling it.

## 5. Photo files

- Sealed **PDY1 with a new role `ROLE_PHOTO = 4`** in the frame AAD (meta 1,
  audio 2, transcript 3). One frame per photo. A frame is capped at 4 MiB
  ciphertext (`MAX_FRAME_CT`), which a re-encoded page fits.
- Content: a JPEG re-encoded on the phone, long edge **3000 px**, quality
  ~85, so handwriting stays legible at roughly 1–2 MB. **All EXIF stripped**
  (GPS especially). Capture time goes into `Photo.takenAt` instead.
- **Camera: in-app capture (CameraX `ImageCapture` into memory)**, sealed
  straight from the bytes. Not the system camera intent: that writes a
  plaintext file and, on many phones, a copy into the gallery, which breaks
  the anti-goal.
- **Gallery: Android photo picker** (`PickVisualMedia`). Grove reads the
  stream, re-encodes, strips EXIF and seals. The original in the gallery is
  left untouched; the user chose to keep it there.
- Immutable once written. Removing a photo deletes it from `photos` and
  deletes its file.
- `Export.kt` includes `photo-*.pdy`. `diary_recover.py` (both copies: Grove
  tools and diary-brain) decodes role 4 and writes `photo-<id>.jpg`.

## 6. Sync (protocol v1, additive §5.5)

- `PUT /v1/entries/{id}/photos/{photo_id}`, body `photo-<id>.pdy` byte for
  byte, ≤ `max_photo_bytes` (new config, default 8 MiB). The brain checks
  PDY1, a `brain:` recipient, role 4, one authenticating frame to EOF, and
  that the bytes begin with a JPEG SOI marker after decryption.
  - nothing stored → `200 stored`
  - same SHA-256 → `200 unchanged`
  - same file key, nonce prefix and frame bytes, different header (a
    re-wrap, §5.1) → `200 stored`, the same rule as audio
  - anything else → `409 immutable`
- Queue order per entry: **audio, then photos (in list order), then meta**.
  The order is a preference, not a gate: **meta is never held back by a
  photo**. A photo that fails or is refused is retried by the normal §5.4
  rules on its own, and the brain accepts a meta listing photos it doesn't
  hold (shown as missing in Sync). Meta carries hide and edits, so holding
  it would let the brain keep transcribing an entry the user hid *(my
  call)*.
- When a stored meta no longer lists a photo, the brain deletes that photo's
  file. Purge deletes all of them. Hide keeps them, as it keeps audio.
- Re-wrap backfill (§5.1) covers photo files like audio.
- Deploy order: brain first. A Grove that gets `404` on the photo route keeps
  its photos queued, still uploads meta, and shows "brain needs an update"
  in Sync. It never drops them.
- The brain doesn't look inside photos yet (no OCR, no thumbnails served).

## 7. Grove flows and screens

UI code waits for mockups (`ui-mockups` skill). The user picks before
anything is built. What the mockups need to cover:

1. **From paper** entry point: a third capture choice on Home next to record
   and write. Also reachable from the record tile/widget? *(Builder: Home
   only unless the mockup suggests otherwise.)*
2. **Paper loop**: Photograph (one or more shots, retake, reorder) → Read
   aloud (the normal record screen: waveform, Mark, Stop) → **Written on**
   (precision chips day / month / season / year, a picker for each, and a
   "guess" toggle) → Save → **Next entry** or Done.
   - The next entry's written-on starts from the previous one's.
   - Writing on paper today uses the same loop. Written-on starts at today
     (day precision, not a guess).
   - No mood step in the paper loop *(my call: a mood for an old page is
     ambiguous)*. Mood stays settable from the entry's Edit.
   - Abandoning midway keeps whatever was captured as an entry, like an
     interrupted recording. Photos alone with no audio are a valid entry.
3. **Journal (Home)**: every entry has a **journal day**: its recorded day,
   or for a paper entry its written-on date. Everyday entries stay under
   their recorded day.
   Paper entries go under their written-on date. Day-precision entries go
   in that day's group. Month, season and year entries go in a period group
   ("Spring 2019 · 3 entries") placed at the period's **end**, so it sits
   above that period's dated days in a newest-first list *(my call)*. "~"
   marks guesses.
   - Today's group shows one compact row, "5 paper entries read in", linking
     to those read in today whose journal day isn't today, so a session can
     be checked without scrolling back to 2019 *(my call)*. Something written
     on paper today is an ordinary row in today's group, not in that count.
   - Paper entries without a written-on date sit in a "Needs a date" group
     at the top until dated.
4. **Week strip**: counts entries by journal day, not by the day they were
   read in. A digitizing session never fills today, and a page written today
   counts for today *(my call, refining what was agreed)*.
5. **Entry screen**: photos as a strip above the transcript, tap for full
   screen with pinch-zoom. A paper entry shows "Written ~Spring 2019" and,
   quietly, "read in 1 Dec 2026". "Change day" becomes "Change written-on"
   for paper entries and is removed for spoken/typed ones.
6. **Add photo** on every entry's screen and in the typed-entry wrap-up:
   camera or gallery.
7. **Wrap-up**: the "About when?" chips are removed from the record and
   typed wrap-ups and the Edit card.

## 8. Constraints

- No plaintext at rest on the phone (Grove's existing rule). Photo bytes
  exist in plaintext only in memory between capture/decode and sealing, and
  when displayed.
- Android builds and tests run on GitHub CI (`phone.yml`), not locally.
  Pure logic (written-on labels/spans, journal grouping, queue order) gets
  JVM tests. diary-brain changes get Python tests in
  `modules/packages/diary-brain/tests/` (`python3 -m unittest discover`).
- Shared code style and the Grove design system
  (`docs/plans/2026-11-29-grove-design-system.md`) apply to new screens.
- New permission: `CAMERA` (runtime prompt on first photo).

## 9. Left to the builder

- Phase split. Suggested: (1) data model + written-on + journal grouping +
  drop "About when?"; (2) photo files, camera/gallery, entry-screen strip,
  export/recover; (3) protocol + brain route + Grove queue; (4) paper loop
  UI after mockups. Phases 1–3 need no new screens beyond the photo strip.
- Exact labels and pickers, photo viewer details, CameraX setup.
- Whether `Photo` carries a small sealed thumbnail for fast list rendering.
