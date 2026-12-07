# attn phone collector on wildflower: design

Status: **design for review**, 2026-12-07. Nothing is built. Plan:
`2026-12-07-attn-phone-collector-plan.md`. Parent design:
`2026-11-25-attention-tracker-design.md` §5.4 (Pollen), M1 (location), M3
(usage); review `2026-11-25-attention-tracker-review.md` (its M3: location
must not depend on the brain being up); research
`2026-11-25-attention-tracker-research.md` §3.2 (bucket shapes).

attn's repo is private. Like `2026-12-06-attn-linen-handover.md`, this note
names attn files and sections but copies none of their content. Paths
starting `spec/`, `packages/` or `docs/` below are attn's, relative to its
repo root.

## 1. Why

The owner now works mostly from hazel and from wildflower (the phone), often
driving T3 Code on butternut from the T3 mobile app. hazel and butternut
already feed attn. A day on the phone leaves a hole: nothing records which
apps were open, when the phone was locked or unlocked, or where the owner
was. Coverage drops exactly on the days that are hardest to remember.

## 2. Goal and non-goals

Goal: Pollen gains a tracker that writes three kinds of phone data into
attn's frame log, using the same format, signing and encryption as the
desktop daemons. The data reaches butternut's `dir://` sink over Syncthing,
and the brain loads it like any other device's:

- foreground app spans (`android.app`);
- locked/active state (`attention`), comparable with the desktops';
- location fixes (`location`, OwnTracks-shaped).

Non-goals (v1):

- **In-app detail.** Android does not tell an ordinary app which chat, URL,
  video or T3 thread is open (§5.4). No accessibility service is used to
  scrape it.
- Check-ins or audio. The voice diary (Grove) took those over on 2026-11-28.
- S3. The deployed attn uses `dir://` sinks and Syncthing. S3 can come back
  later behind the same `Sink` seam.
- Notification content, touches and keystrokes. Pollen is also the keyboard,
  and the tracker never reads anything the IME sees.
- Any route for this data to a commercial model. Collected data goes only
  to the frame log, which is age-encrypted to the brain and the offline vault
  key. The only model that ever reads it is the brain's open model.

## 3. What exists today (verified 2026-12-07)

- **attn's format** (`spec/FORMAT.md`, golden vectors in `spec/vectors/`):
  - Segments are `[u32 BE length][age file]` frames.
  - Each frame is age-encrypted to X25519 recipients only and holds a
    zstd-compressed plaintext: a JSON header line, then NDJSON `AttnRecord`s
    (an AW event plus a ULID `id`, `bucket_id` and `open`).
  - Each sealed segment has a sidecar signed with ES256 (P-256, an IEEE P1363
    `r‖s` signature) over a 64-byte message: the segment's SHA-256, then the
    SHA-256 of the canonical metadata. FORMAT.md spells out the JVM recipe:
    `SHA256withECDSA`, and never `NONEwithECDSA`.
  - `seq` is monotonic but has gaps. A writer with no state starts at the
    epoch second.
  - The vectors are an OK segment, a truncated one, a bad signature, bad
    metadata, the digest and message hex, an age identity, the expected
    NDJSON and a public key. No private signing key is shipped.
- **Daemon** (`packages/daemon`): it seals at 15 min or 1 MiB (`Journal.ts`).
  The `dir://` sink writes a dot-prefixed temp file, fsyncs it, then
  hard-links it into place, so an existing file is never overwritten
  (`Sink.ts`). The layout is `raw/<device_id>/<UTC date>/<bucket_id>/<seq>.attn`
  plus `.sig.json`. The device id is a UUID v4 that the host config sets.
- **Brain** (`packages/brain`):
  - It resolves a bucket's **type from its id prefix** (`BucketTypes.ts`).
    `attn-attention_` is there already. `android.app`, `location` and
    `attn.health` are not, and an unknown prefix loads as type `unknown`.
  - The type is stored with each record at load time.
  - Minutes come from `currentwindow`, `afkstatus` and `attention`
    (`Derive.ts`, `BASE_TYPES`). The primary device per minute is chosen by
    attention state, then by `afkstatus` input seconds.
  - It trusts only devices listed in `devices.json` on butternut, which is
    never in git.
- **nixconf** (`modules/nixos/features/attn.nix`):
  - The sink is `/var/lib/attn-sink`, a Syncthing folder `attn-sink`,
    send-receive on hazel and butternut, with ignore pattern `(?d).*`.
  - The brain runs on butternut for now, with `keysFromHostKey`.
  - The device recipients are two public age keys, listed in that file: the
    brain's and the owner's offline vault key.
  - `preferences.attn.sinkDevices` names the Syncthing peers.
- **wildflower and Syncthing**:
  - The phone already runs **Syncthing-Fork**: Moss reads its REST API for
    the "sync behind" hint, and the KeePassXC vault syncs to it.
  - The hosts registry's `phone` entry has **no `syncthingId`**, so no NixOS
    host declares the phone as a Syncthing device. With nixpkgs' default
    `overrideDevices`, a device added by hand in a NixOS host's GUI does not
    survive a restart.
  - So the phone needs a `syncthingId` in the registry (§8).
- **Pollen** (`apps/phone/app`, `nixconf.phone`, minSdk 31, targetSdk 36) is
  the keyboard and dictation app. It has no WorkManager jobs; Grove has
  (`sync/SyncWorker.kt`).
- **Reusable patterns.** Grove's diary sync (`2026-11-29-diary-brain-protocol.md`
  §2) already uses a **P-256 key in AndroidKeyStore, purpose SIGN,
  `SHA256withECDSA`, StrongBox when available, not user-auth-bound, so
  uploads run in the background**. The tracker uses the same key policy.
  Grove's `EntryCipher` is its own format (RSA-OAEP plus AES-GCM), not age,
  so only the frame-reader idea carries over: stop at the first bad frame and
  keep everything before it.
- **Build and CI**:
  - `phone-app.sh` already passes Nix store paths to Gradle as `-P`
    properties (`-PsherpaAar`, `-PvadAssets`, `-PprofileUrl`).
  - The phone CI (`.github/workflows/phone.yml`) already fetches the private
    `attn` input with `ATTN_DEPLOY_KEY`, so tests can read
    `${inputs.attn}/spec/vectors`.

## 4. Approach

### 4.1 Options considered

| | Option | Verdict |
|---|---|---|
| A | aw-android (ActivityWatch's app) on the phone, synced by its own API | no encryption at rest, no signatures, its own server; rejected |
| B | OwnTracks for location plus a usage app | plaintext queue; review M3 rejected it |
| C | **Pollen tracker: Kotlin frame-log writer + collectors, sealed segments into a Syncthing folder that reaches butternut's sink** | **chosen**: one format, the brain unchanged in its trust model, no new server |
| D | Pollen uploads to an HTTP endpoint on butternut (like Grove → diary-brain) | a new server and an auth protocol to run; Syncthing already carries the desktops' ciphertext; rejected for v1 |

### 4.2 Shape

```
wildflower (Pollen, nixconf.phone)                                    butternut
┌──────────────────────────────────────────────────────────┐
│ TrackerWorker (WorkManager, every 15 min)                 │
│   UsageStatsManager.queryEvents(cursor-Δ, now)            │
│     → UsageFolder → android.app spans, attention spans    │
│   LocationInbox (fixes the PendingIntent receiver queued) │
│     → location points                                     │
│   attn.health record                                      │
│ FrameLog (:attnlog)                                       │
│   append: zstd → age(X25519) → [u32][age] → fsync         │
│   open segments: noBackupFilesDir/attn/open/  (private)   │
│   seal ≥60 min or ≥1 MiB: sign (Keystore P-256) →        │   Syncthing    /var/lib/attn-sink/raw/<phone id>/…
│   DirSink: Android/media/nixconf.phone/attn-sink/raw/…   ─┼──────────────▶  attn-brain (verify → decrypt → DuckDB)
│ Syncthing-Fork: folder attn-sink, Send Only               │
└──────────────────────────────────────────────────────────┘
```

## 5. Components

### 5.1 `:attnlog`, the Kotlin frame-log writer (scope 1)

This is a new Android library module, `apps/phone/attnlog/`. Its pure
JVM/Kotlin logic is unit-tested on the JVM, apart from the Keystore signer.

- **Frames.** `encodeNdjsonFrame(records, recipients)`:
  - The plaintext is the header `{"format_version":1,"kind":"ndjson"}`, then
    one record per line, every line ending in `\n` (FORMAT.md's "\n" rule).
  - It is zstd-compressed, then age-encrypted to every recipient, then
    length-prefixed.
  - `splitSegment` and `decodeFrame` exist for tests and for crash recovery.
    They keep every complete frame and report a truncated tail without
    failing.
- **Recipients.** Only `age1…` X25519 recipients are accepted. Anything else,
  or an empty list, fails before encryption, as FORMAT.md requires.
  - The recipients are **compiled in**: `phone-app.sh` passes
    `-PattnRecipients` from `nixosConfigurations.butternut.config.services.attn.device.recipients`
    into BuildConfig. The phone then encrypts to exactly what the desktops
    use, with one source of truth.
  - The phone holds no identity, so it cannot read back what it wrote.
- **age library.** `kage` (Android Password Store's Kotlin age, X25519) is
  the first choice. A spike in Task 1 checks that it decrypts `ok.attn` with
  `identity.txt` and runs on API 31. The fallback is an encrypt-only X25519
  recipient stanza with a ChaCha20-Poly1305 STREAM, about 200 lines on
  BouncyCastle primitives. In the fallback, the test decryptor is test code
  only.
- **zstd.** `zstd-jni`, as an `@aar` in the app (native arm64) and as the
  plain jar for JVM tests.
- **Sealing.** `seal(bucketId)`:
  - The segment's SHA-256 and the canonical metadata are built **by string
    concatenation in the exact key order**, and FORMAT.md's 64-byte message
    is signed.
  - The Keystore returns a DER signature, which is converted to a 64-byte
    P1363 `r‖s`, each half left-padded to 32 bytes.
  - The public key is exported as uncompressed SEC1 hex (`04‖X‖Y`, 65 bytes).
- **Seq.** The next seq per bucket is persisted. The first seq is
  `floor(epochMillis/1000)`. The seq is reserved before the sidecar is
  written, so a crash leaves a gap, never a reuse.
- **tz.** `ZoneId.systemDefault().id` at seal time, checked against
  FORMAT.md's pattern, with `UTC` as the fallback. `sealed_at` is always a
  `Z` instant.
- **Seal thresholds.** 60 min or 1 MiB per bucket, checked on every worker
  run. This is not the daemon's 15 min. My call: freshness on butternut
  matters less than the file count. At about 3 buckets the phone makes about
  150 files a day, versus about 600 at 15 min. Crash loss does not depend on
  the threshold, because every frame is fsynced into the open segment.
- **Sink.** `DirSink(root)`:
  - It writes `.<name>.<uuid>.tmp`, fsyncs it, then renames it into place
    after checking that the target is absent. Android shared storage has no
    hard links. There is a single writer, so check-then-rename is enough. An
    existing target leaves the local segment in `conflict/`.
  - It writes the sidecar after the segment. The brain skips a segment until
    its sidecar arrives.
  - The root is `Context.getExternalMediaDirs()[0]/attn-sink`
    (`Android/media/nixconf.phone/`). It is the one app-owned path that needs
    no storage permission from Pollen and that Syncthing-Fork, with "All
    files access", can read. `Android/data/` is closed to other apps since
    Android 11.
  - The open (unsealed) segments stay in app-private `noBackupFilesDir`.
    Only sealed ciphertext and the plaintext bookkeeping sidecars reach shared
    storage. Other apps with all-files access can see the sidecars: device
    id, bucket, seq, zone and seal time. That is the same exposure as the S3
    key names, which design §5.2 accepted.
- **IDs.** Record ids are ULIDs. The phone mints them **deterministically**:
  - the 48-bit time is the span's start in milliseconds;
  - the 80 random bits are the first 10 bytes of
    `SHA-256(device_id ‖ bucket_id ‖ start_ms ‖ discriminator)`.
  - A re-read of an overlapping window therefore re-emits the same ids, and
    the brain keeps the last record per id (FORMAT.md "Checkpoint
    semantics"). So the tracker never stores an open span, and no plaintext
    tracking state sits on disk.
- **Device identity** (enrolment, like the desktops' `deviceId`): on first
  enable, Pollen creates
  - a random UUID v4 `device_id` (in preferences: an identifier, not a
    secret);
  - a Keystore P-256 key with alias `attn-signing`: purpose SIGN, digest
    SHA-256, StrongBox if present, not user-auth-bound.

  Settings shows the id, the public key's fingerprint (first 16 hex of
  SHA-256 of the SEC1 point, in groups of 4) and **"Write enrolment file"**.
  That button writes `enrol/<device_id>.json` (`{name, device_id,
  signing_public_key}`, public data only) into the synced folder. On
  butternut the owner's `devices.json` step reads it after comparing the
  fingerprint with the phone's screen.
  - Losing the key (reinstall, clearing data) means a new device id and a
    new enrolment. The old entry stays, so its segments still verify.
- **Conformance** (scope 1's acceptance), from the vectors passed in as
  `-PattnVectors=${inputs.attn}/spec/vectors`:
  1. Our message builder reproduces `message.hex` and `digest.hex` from
     `ok.attn` and `ok.sig.json`.
  2. Our verifier accepts `ok`, and rejects `badsig` and `badmeta` with
     `Signature`.
  3. Decrypting `ok.attn` with `identity.txt` gives `expected.ndjson`.
  4. `truncated.attn` yields the complete frames and a reported tail.
  5. **Interop:** a JVM test writes a segment with a software key, which
     `phone-app test` then checks with attn's own verifier and decoder
     (attn work item A1, §9). This proves that the Bun side reads what Kotlin
     wrote, not only the reverse.
  - Without `-PattnVectors` the vector tests are skipped with a message,
    never a silent pass. CI always passes it.

### 5.2 Usage: apps, screen and keyguard (scope 2)

- **Source.** `UsageStatsManager.queryEvents(from, to)`:
  - It runs in `TrackerWorker`, a `CoroutineWorker`, every 15 min (the
    WorkManager minimum), with no constraints.
  - The OS keeps the event log for several days. If HyperOS kills Pollen,
    no usage is lost. Only the delivery is delayed, until the next run.
  - The cursor is the last processed event time. Each run reads from
    `cursor − 2 h`, so it rebuilds the spans that were open, and the
    deterministic ids make the overlap harmless.
  - On the first run, or after a gap longer than the OS keeps, the window
    starts at `now − 7 d`, and a health flag records the gap.
- **Events used** (`UsageEvents.Event`): `ACTIVITY_RESUMED` and
  `ACTIVITY_PAUSED`/`ACTIVITY_STOPPED`, `SCREEN_INTERACTIVE`,
  `SCREEN_NON_INTERACTIVE`, `KEYGUARD_SHOWN`, `KEYGUARD_HIDDEN`,
  `DEVICE_SHUTDOWN` and `DEVICE_STARTUP`. Everything else is ignored.
- **`UsageFolder`** is a pure function over a sorted event list. It returns
  closed spans plus the at-most-one open span per bucket:
  - **App spans.** A span opens at `RESUMED(pkg)`. It closes at the
    package's PAUSE or STOP, at the next RESUMED of another package, at
    SCREEN_NON_INTERACTIVE or KEYGUARD_SHOWN, or at shutdown. The span still
    open at the end of the window is emitted with `open: true` and duration
    up to `to`.
  - Spans shorter than 1 s are dropped, which covers transient trampolines.
  - The launcher (Moss) and Pollen's own IME windows are ordinary packages:
    the launcher is kept, since it is real time on home. **The IME is never
    an activity, so it never appears.**
  - **Attention spans**, a state machine whose state matches the desktop
    sensor's `attention` vocabulary:

    | condition | `state` | `reason` |
    |---|---|---|
    | screen off | `locked` | `screen-off` |
    | screen on, keyguard shown | `locked` | `keyguard` |
    | screen on, keyguard hidden (or no keyguard event since screen on and no secure lock) | `active` | `unlocked` |
    | between shutdown and startup | no span (unknown) | |

    The phone emits only `active` and `locked`. It has **no `away`**: screen
    timeout turns an idle phone into `locked` within its timeout. It has
    **no `watching`**: usage stats don't say whether media plays. It has
    **no `supervising`**: that is T3's job (§10). Reasons stay generic words,
    as the desktop sensor's do.
- **Buckets** (hostname `wildflower` by default, editable in settings):
  - `attn-android-app_<host>`, type `android.app`. The data is
    `{app, package}`, plus `category` when the package declares
    `ApplicationInfo.category`. `app` is the launcher label at collection
    time; a label that cannot be resolved falls back to the package name.
    These are aw-android's field names where they overlap.
  - `attn-attention_<host>`, type `attention`, the same prefix as the
    desktops. The brain already reads it.
  - `attn-health_<host>`, type `attn.health`. One record per worker run:
    `{run, events_read, last_event_age_s, usage_access, location_access,
    notifications, battery_unrestricted, open_segments, sealed}`.
    Booleans and counts only, no package names. This is what lets coverage
    tell "phone off" from "collector dead".
- **The grant.** `PACKAGE_USAGE_STATS` is an app-op, not a runtime
  permission.
  - Settings checks it with `AppOpsManager.unsafeCheckOpNoThrow(OPSTR_GET_USAGE_STATS, …)`
    and opens `ACTION_USAGE_ACCESS_SETTINGS`. The fallback over adb is
    `adb shell appops set nixconf.phone GET_USAGE_STATS allow`.
  - When the grant is missing, the worker still writes a health record
    (`usage_access:false`). It never fails silently.
- **Xiaomi/HyperOS.**
  - The same user actions as Moss and Immich: Battery saver set to
    **No restrictions** and **Autostart** on.
  - On HyperOS, "Clear all" in recents force-stops the app, which cancels
    its WorkManager jobs and location requests until Pollen next starts.
    Mitigations: Pollen is the active IME, so it is started constantly
    anyway. A `BOOT_COMPLETED` receiver and the IME's `onCreate` both call
    `Tracker.ensureScheduled()`, which is idempotent: `KEEP` periodic work
    and re-registers the location request. A missed run loses nothing from
    usage (the OS log), only freshness.
- **What Android does not expose (say it plainly):**
  - which chat, URL, video, document or T3 thread is open inside an app;
  - window titles;
  - touches, scrolling or keyboard activity, so there is no input-idle
    measure;
  - whether audio or video is playing, without a notification listener
    (Prune has one; the tracker does not borrow it in v1);
  - split-screen and picture-in-picture: only the resumed activity counts.

  Getting more would take an accessibility service, which reads every
  screen. That is ruled out for a collector in an app that is also the
  keyboard. The T3 gap closes from the server side (§10).

### 5.3 Location (scope 3)

- **Provider.** The platform `LocationManager.FUSED_PROVIDER` (API 31+, so
  minSdk already allows it). It needs **no Play services library**; on a
  phone with Google Mobile Services the platform fused provider is backed by
  GMS anyway.
- **Request.** `LocationRequest.Builder(5 min)`:
  - `setQuality(QUALITY_BALANCED_POWER_ACCURACY)` (Wi-Fi/cell, about
    40-100 m; GPS only when another app has it running);
  - `setMinUpdateDistanceMeters(50)`;
  - `setMaxUpdateDelayMillis(30 min)` (hardware batching where supported);
  - delivered to a **PendingIntent** broadcast receiver, so it works with
    Pollen's process dead.
- **Inbox.** The receiver encrypts the fixes it gets as one frame in the
  open `location` segment, at once. It does not queue them in plaintext.
- **Background limits.** Android delivers background location to an app
  without a foreground service only "a few times an hour". My call is to
  accept that: about 3-6 fixes an hour, more whenever Pollen is in the
  foreground (it is the keyboard). That is enough for "where was the day
  spent" (places), not for routes.
  - A foreground service with a permanent notification would give
    full-rate tracks. That is listed under Open.
  - Each worker run also records `getLastKnownLocation(FUSED_PROVIDER)` when
    it is newer than the last fix written, which costs no battery.
- **Battery.** Balanced power with 5-min requests that the OS throttles to a
  few per hour: expected well under 1 %/day. The `attn.health` record makes
  any regression visible. Task 7 measures it on the phone (`dumpsys
  batterystats` for `nixconf.phone`, one day) before enabling it by default.
- **Bucket.** `attn-location_<host>`, type `location`. One point event per
  fix (duration 0, `timestamp` = fix time). `data` is OwnTracks' `location`
  message shape, as design §5.2 decided:
  `{_type:"location", lat, lon, acc, alt?, vac?, vel?, cog?, tst, batt, bs, conn, tid, t}`.
  - `tst` is in epoch seconds; `vel` in km/h, as OwnTracks has it.
  - `t` is `p` for a ping or `u` for one Pollen fetched itself.
  - `tid` is a two-letter tag from settings.
  - Coordinates are kept at full precision. They exist only inside the
    encrypted frames.
- **Permissions.** `ACCESS_FINE_LOCATION` (with COARSE), then
  `ACCESS_BACKGROUND_LOCATION`:
  - The background grant is a separate trip to settings: "Allow all the
    time".
  - Settings walks through both. Location stays off until both are granted
    and the owner turns it on.
  - Usage and location are separate switches.
  - The settings screen never shows a map or coordinates. Places belong to
    the brain's viewer.

### 5.4 Tracker settings in Pollen

A "Tracker" page in Pollen's settings, with:

- the master switch (off by default);
- the usage and location switches;
- each grant's state with a button to fix it (usage access, location,
  background location, battery unrestricted, notifications not needed);
- device id and fingerprint, and "Write enrolment file";
- the last run, last seal and open segments, from in-memory and health
  counters.

There is no data preview. That is the brain's job, and it keeps decrypted
data off the phone. Following the repo rule, the layout starts as a
`ui-mockups` page for the owner to pick before any UI code (plan Task 6).

## 6. Data and buckets summary

| Bucket id | Type | Producer | Brain today |
|---|---|---|---|
| `attn-attention_<host>` | `attention` | UsageFolder | loads and derives (base type) |
| `attn-android-app_<host>` | `android.app` | UsageFolder | loads as `unknown` → **A2** |
| `attn-location_<host>` | `location` | LocationInbox, TrackerWorker | loads as `unknown` → **A2, A4** |
| `attn-health_<host>` | `attn.health` | TrackerWorker | loads as `unknown` → **A2, A5** |

## 7. Security and privacy

- **At rest on the phone:**
  - open segments are age ciphertext in app-private storage;
  - sealed segments and sidecars are in `Android/media`, ciphertext and
    bookkeeping only;
  - the cursor and seq counters are timestamps and integers;
  - the signing key is non-exportable in the Keystore.

  **No plaintext tracking data is written.** Fixes and usage events exist
  in memory only between read and `append`.
- **Logs:** counts, tags and exception class names only. No package names,
  coordinates or labels in logcat. This is enforced by keeping log calls in
  one small `TrackerLog` with typed arguments.
- **Who can forge:** any app holding the sink's folder. A forged segment
  fails signature verification at the brain (quarantine). A Syncthing peer
  can delete or withhold segments, not alter them undetected.
- **Commercial models:** the design has no path from the data to one. The
  phone sends nothing but files to Syncthing, and the brain's model gateway
  is open-model-only (attn design §5.9). The tracker has no network code at
  all.
- **Public repo:** fixtures are synthetic (invented packages, made-up
  coordinates in the ocean). The tests pull vectors from the attn input at
  build time and never check them in.

## 8. Transport to butternut (scope 4)

nixconf (this repo):

1. **Registry.** `modules/hosts-registry.nix` `phone.syncthingId = "<the
   phone's Syncthing-Fork device ID>"`. The owner pastes it; Syncthing IDs
   already sit in the registry for the NixOS hosts. Every NixOS host then
   knows the phone as a device, addressed `phone` (from `/etc/hosts`, which
   resolves to the tailnet IP) or found by discovery. A side effect: any
   hand-made phone pairing (the vault) becomes declarative too.
2. **butternut** `preferences.attn.sinkDevices = ["hazel" "butternut" "phone"]`.
   hazel does not list the phone. It gets the phone's segments from
   butternut, as Syncthing's cluster relays them.
3. **Safety: nobody deletes.** v1 Pollen never deletes anything under the
   synced root. The raw archive is forever by design. At the projected rate
   (§11, under 100 MB a year) the phone can keep everything for years. The
   checks gain one assertion: the `attn-sink` folder on butternut includes
   `phone` only when the registry has a `syncthingId`.

On the phone (user actions; Syncthing-Fork is configured by hand):

4. Add the folder: ID `attn-sink`, path
   `Android/media/nixconf.phone/attn-sink`, type **Send Only**, shared with
   butternut only.
   - `.stignore`: `(?d).*`, `!/raw/<phone device id>`, `!/enrol`, `*`.
   - Send Only: the phone never applies remote changes, so the desktops'
     segments are never downloaded.
   - The ignores stop the phone from listing hazel's and butternut's trees
     as "out of sync". Without them Moss's sync hint would never clear.
5. Syncthing-Fork's run conditions:
   - Wi-Fi only, if the owner wants mobile data spared. The tracker does not
     care: segments wait on disk.
   - Battery restrictions off, as for Moss.

On butternut (user actions):

6. Accept the folder from `phone`; with nixconf declaring it, this happens
   on its own.
7. Add the phone to `/var/lib/attn-brain/devices.json` from
   `enrol/<id>.json`, after comparing fingerprints (the user-actions
   `attn-devices.sh` gains this step). Restart the brain.

attn (private; listed as work, details in attn's own plan): §9.

## 9. Work in the private attn repo

Named here; designed and planned in attn's own repo. Nothing private is
copied here.

- **A1. `attn verify-segment`.** A CLI subcommand,
  `attn verify-segment <segment> <sidecar> <pubkey-hex> [--identity <file>]`.
  It runs `verifySegment` and, given an identity, decodes the frames and
  prints the records as NDJSON. `phone-app test` runs it on the
  Kotlin-written interop segment. It is also useful for desktop debugging.
- **A2. Prefix table.** `BucketTypes.ts` gains `attn-android-app_` →
  `android.app`, `attn-location_` → `location` and `attn-health_` →
  `attn.health`.
  - Records already loaded as `unknown` are re-typed on start when their
    prefix now resolves (an UPDATE, then a rebuild), so the phone can ship
    before the brain without a database reset.
  - Even so, the recommended order is A2 first.
- **A3. Derive: the phone as a device.**
  - `android.app` joins `MINUTE_TYPES`, and fills the minute's `app` when
    there is no `currentwindow`. Rules then match phone apps by label, and
    by `package` where a rule needs it.
  - `DERIVE_VERSION` goes up.
  - The primary-device tie-break: the phone reports no input seconds, so in
    a minute where both laptop and phone are `active`, the laptop wins on
    input. Accept that for v1, and document it in `spec/` (FORMAT.md's
    tie-break section). A phone input proxy is Open.
- **A4. Places.** The `location` type goes into its own table: points, then
  stays (dwell clustering), then places that the owner names in the viewer.
  It is not cut into attention minutes.
- **A5. Coverage from `attn.health`.** "Last frame seen" and collector-dead
  detection per device, using the phone's health records.
- **A6. `spec/` additions.**
  - the `android.app`, `location` (OwnTracks subset), `attn.health` and
    phone `attention` shapes;
  - the deterministic-ULID rule as an allowed writer behaviour;
  - the phone's 60-min seal threshold as within bounds.
- **A7. Rules.** Starter rules for phone apps (the owner enters them in the
  viewer; data, not code).

## 10. Separate small idea: T3 focus on butternut's server (M2)

The phone collector can only say "T3 Code was in the foreground for 40 min".
Which thread, and whether an agent was running, lives on butternut. Its T3
server serves both the desktop and the mobile app.

A **T3 focus sensor on butternut** would read T3's own store or event stream
(thread opened or focused, by which client, run active) and emit `t3.focus`
records:

- `{environment, thread_id, project_id, run_active, client: desktop|mobile}`;
- in a bucket such as `attn-t3-focus_<host>`, through butternut's attn
  daemon like any watcher.

This covers phone-driven T3 sessions with no phone code. It is attn's M2
item, and the backlog's "T3 focus sensing" entry. It needs its own design
once the agent-isolation work says how the sensor may read T3's store. It is
not part of this plan.

## 11. Sizes and costs (estimates)

- **Usage:** about 150-400 app spans plus about 100 attention spans a day,
  around 150 B each before compression, about 15 KB/day compressed.
- **Location:** at most about 150 fixes/day at 250 B, about 10 KB/day.
- **Health:** 96 records/day, about 3 KB.
- **Total:** under 50 KB/day including age overhead (about 200 B per frame
  and recipient). Roughly 20 MB a year, and about 150 files a day.
- **Battery:**
  - usage worker: negligible (a log read every 15 min);
  - location: §5.3;
  - Syncthing-Fork: already running for the vault.

## 12. My calls (correct me)

1. **The writer lives in nixconf**, as `apps/phone/attnlog/`, next to the
   other phone modules. It does not live in attn's `android/tracker-lib/`,
   as the layout in attn design §5.12 had it. Reasons: one Gradle project, the
   Android toolchain is here, and attn has no Android build. Conformance
   stays enforced by attn's vectors through the flake input, plus the A1
   interop check. The Kotlin code describes a format, not personal data, so
   it can live in a public repo. The format becomes visible before attn's M5;
   say if that matters.
2. **In Pollen, not a separate app**, as the parent design said. Pollen is
   always alive as the IME, which is the best defence against HyperOS. The
   cost: the keyboard app now also holds usage access and background
   location. The tracker shares no code path with the IME and is off by
   default.
3. **Syncthing, Send Only, into the existing `attn-sink` folder**, with
   ignores. No new folder, no nested folder, no HTTP endpoint.
4. **Deterministic ULIDs** (hash of device, bucket and start), so no
   plaintext open-span state is persisted and re-reads are idempotent.
5. **Seal at 60 min or 1 MiB**, not 15 min: fewer files on the phone and in
   Syncthing.
6. **Platform fused provider, no foreground service, no Play services
   dependency**: a few fixes an hour in the background.
7. **The phone emits only `active` and `locked`**. No `away` or `watching`
   heuristics in v1.
8. **Recipients compiled in** from butternut's attn config at build time,
   not entered on the phone.
9. **Enrolment by a public-data file in the synced folder** plus an on-screen
   fingerprint check, rather than typing a 130-character key.
10. **Never delete on the phone in v1.**
11. **Hostname `wildflower`** (its tailnet name) as the bucket suffix,
    editable.
12. Only the **release** Pollen should run the tracker. The alpha build can
    enable it, but it would enrol as a separate device.

## 13. Open (only the owner can decide)

1. **Location fidelity.** Is "places" (a few fixes an hour) enough, or does
   he want routes? Routes need a foreground service with a permanent
   notification and cost more battery.
2. **Writer location.** nixconf (my call) or attn's `android/tracker-lib/`
   (the original layout, which keeps the format private until M5)?
3. **Mobile data.** Should Syncthing-Fork sync the folder on mobile data,
   or Wi-Fi only? The tracker works either way; this only changes how fresh
   butternut's view is.
4. **Phone vs laptop in the same minute.** Accept "laptop wins on input"
   (A3), or invest in a phone input proxy? The only candidates are app
   switches per minute, which are weak, or a notification-listener or
   accessibility signal, which is invasive.
5. **Retention on the phone.** Keep everything (about 20 MB a year), or
   prune after butternut confirms? Pruning safely needs a Syncthing design
   (`ignoreDelete` on butternut, or a separate receive-only folder), so it is
   deferred unless he wants it.
6. **The IME / tracker split.** If he would rather keep the keyboard free of
   location and usage grants, the same modules can ship as a small separate
   app (`nixconf.attn`). The cost is one more app to keep alive on HyperOS.
