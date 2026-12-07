# attn phone collector (Pollen tracker) Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Pollen on wildflower writes `android.app`, `attention`,
`location` and `attn.health` records into attn's signed, age-encrypted frame
log. Sealed segments then reach butternut's `/var/lib/attn-sink` over
Syncthing, where attn-brain loads them.

**Architecture:**
- A new Android library `apps/phone/attnlog/` holds the format: frames,
  seal and verify, the journal, the `dir://` sink and deterministic ULIDs.
  Its logic is pure Kotlin, tested on the JVM against attn's `spec/vectors/`.
- Pollen (`apps/phone/app/`) gains the package `nixconf.phone.tracker`:
  - a pure `UsageFolder` (events → spans);
  - `TrackerWorker` (WorkManager, every 15 min);
  - a PendingIntent location receiver;
  - the Keystore signer;
  - a settings page.
- nixconf declares the phone as a Syncthing peer of butternut's `attn-sink`
  folder.

**Tech Stack:** Kotlin 2.2 and AGP 8.13 (`apps/phone/gradle/libs.versions.toml`),
minSdk 31, WorkManager 2.10, kotlinx-serialization, `kage` (age; fallback
BouncyCastle `bcprov-jdk18on`), `zstd-jni` (aar on the device, jar on the
JVM), JUnit 4, and the Nix glue in `modules/packages/phone-app.{nix,sh}`.

**Spec:** `docs/plans/2026-12-07-attn-phone-collector-design.md` (section
numbers below are its own). The format is attn's `spec/FORMAT.md` (private
repo, flake input `attn`). Read it there; never copy it here.

## Global Constraints

- **This repo is public.**
  - Fixtures are synthetic: packages `com.example.*`, coordinates in the
    open ocean (lat 0.0-1.0, lon −30.0), hostname `testhost`, device id
    `00000000-0000-4000-8000-000000000001`.
  - Commit no attn source text, no vectors, no real device ids, no keys and
    no Syncthing IDs other than the owner's own registry entry, which the
    owner pastes.
- **No plaintext tracking data at rest on the phone.**
  - Only age frames, sidecars, seq counters, the usage cursor (epoch ms)
    and the device id are written.
  - Package names, labels and coordinates exist in memory only until
    `FrameLog.append`.
- **Logs never carry tracking content.** Use `TrackerLog` (Task 7) with
  counts, tags and exception class names only. Never use `Log.*` directly in
  `tracker/`.
- **No network code** in `attnlog` or `tracker`. Data leaves only as files
  that Syncthing carries. **No path to any commercial model.**
- **Format** (FORMAT.md; the exact values here are binding):
  - frames `[u32 BE len][age file]`;
  - header `{"format_version":1,"kind":"ndjson"}`, and every line ends in
    `\n`;
  - X25519 `age1…` recipients only, and an empty list is rejected;
  - sidecar fields `format_version, device_id, bucket_id, seq, frame_count,
    sha256, alg:"ES256", sig, tz, sealed_at`;
  - message = `SHA-256(segment) ‖ SHA-256(canonical_metadata)`, with keys in
    the order `format_version, device_id, bucket_id, seq, frame_count, tz,
    sealed_at` and no whitespace;
  - `SHA256withECDSA` over those 64 bytes, never `NONEwithECDSA`;
  - `sig` = base64 P1363 `r‖s` (64 bytes);
  - public key = lowercase hex SEC1 uncompressed (65 bytes);
  - bucket id `^[A-Za-z0-9._-]{1,128}$`, and not `.` or `..`;
  - tz `^[A-Za-z0-9_+\-/]{1,64}$`;
  - `sealed_at` ends in `Z`;
  - key `raw/<device_id>/<sealed_at[0..10]>/<bucket_id>/<seq>.attn` plus
    `.sig.json`;
  - the first seq is `floor(epochMillis/1000)`.
- **Phone choices** (design §5.1):
  - seal at **60 min or 1 MiB**;
  - deterministic ULID = 48-bit `start_ms` ‖ the first 10 bytes of
    `SHA-256(device_id ‖ 0x00 ‖ bucket_id ‖ 0x00 ‖ start_ms as decimal ‖ 0x00 ‖ discriminator)`;
  - Crockford base32 as in the ULID spec.
- **Bucket ids**: `attn-android-app_<host>`, `attn-attention_<host>`,
  `attn-location_<host>`, `attn-health_<host>`. The default host is
  `wildflower`.
- **The vectors come from the flake input** as `-PattnVectors=<store path>`.
  Without it, vector tests are `Assume`-skipped with the message
  `attn vectors not provided (-PattnVectors)`.
- **No UI code before the owner picks a mockup** (Task 6).
- **Never run** `adb install` from an agent without the owner present,
  `nixos-rebuild`, `deploy`, or `git push` (use `agent-push`).

## Review Focus

1. **A record line with a non-ASCII app label** (an Arabic app name). The
   JSON must stay valid UTF-8, and the frame must decode in attn's verifier.
   Test: Task 3 `interopSegmentWithNonAsciiLabel`.
2. **A worker killed between writing the segment and the sidecar, or
   mid-rename.** The next run must neither lose the segment nor reuse its
   seq. Test: Task 3 `recoversSealedWithoutSidecar`, `tmpFilesAreRemovedOnOpen`.
3. **Events across midnight UTC or a timezone change.** The span is kept
   whole. `sealed_at` decides the date folder; the event's local day does
   not. Test: Task 5 `spanAcrossUtcMidnightIsOneSpan`; Task 3
   `dateFolderFromSealedAt`.
4. **Revoked usage access or location after enabling.** The worker still
   seals the health record with `usage_access:false` and doesn't crash.
   Test: Task 7 `missingUsageAccessWritesHealthOnly`.
5. **Two `RESUMED` events for the same package without a pause** (Android
   emits these on configuration change). There must be one span, not two
   overlapping ones. Test: Task 5 `repeatedResumeExtendsSameSpan`.

---

## Prerequisites in the private attn repo (not this plan)

Planned and built in attn's repo (design §9):

- **A1** `attn verify-segment` (Task 3's interop step uses it);
- **A2** prefix table and re-typing of `unknown` (before the tracker is
  enabled);
- **A3** derive (`android.app` minutes);
- **A4** places;
- **A5** coverage from health;
- **A6** `spec/` shapes;
- **A7** starter rules.

This plan only checks for A1 and A2 (Task 3, Task 9).

---

### Task 1: `:attnlog` module, age and zstd spike, frame codec

**Files:**
- Create: `apps/phone/attnlog/build.gradle.kts` (android library, namespace
  `nixconf.attnlog`; `testOptions.unitTests.all { it.systemProperty("attn.vectors", project.findProperty("attnVectors") ?: "") }`)
- Create: `apps/phone/attnlog/src/main/java/nixconf/attnlog/Frame.kt`
- Create: `apps/phone/attnlog/src/main/java/nixconf/attnlog/Age.kt`
- Create: `apps/phone/attnlog/src/test/java/nixconf/attnlog/Vectors.kt`
  (loads `System.getProperty("attn.vectors")`, `assumeTrue` with the
  message above)
- Create: `apps/phone/attnlog/src/test/java/nixconf/attnlog/FrameTest.kt`
- Modify: `apps/phone/settings.gradle.kts` (include `:attnlog`),
  `apps/phone/gradle/libs.versions.toml` (`kage`, `zstd-jni`; `bcprov` only
  if the fallback is taken)
- Modify: `modules/packages/phone-app.nix` (add `attnVectors = "${inputs.attn}/spec/vectors"`;
  the module header takes `inputs`) and `modules/packages/phone-app.sh:113-116`
  (pass `-PattnVectors=$attn_vectors`, the same way as `-PvadAssets`)

**Interfaces:**
- Produces:
  - `data class Recipient(val bech32: String)`, with
    `Recipient.parse(s: String): Recipient`. It throws
    `FormatException("Recipient")` unless `s` starts with `age1` and is not
    `age1pq1`, `age1tag1` or `age1tagpq1`.
  - `object Age { fun encrypt(plain: ByteArray, to: List<Recipient>): ByteArray; fun decrypt(cipher: ByteArray, identity: String): ByteArray }`.
    `decrypt` is test-only in spirit; the app never calls it.
  - `object Frame { fun encodeNdjson(lines: List<String>, to: List<Recipient>): ByteArray; fun split(segment: ByteArray): Split; fun decodeNdjson(frame: ByteArray, identity: String): List<String> }`
  - `data class Split(val frames: List<ByteArray>, val truncatedTail: Int)`
    (the number of bytes dropped).
  - `class FormatException(val reason: String) : Exception(reason)`

- [ ] **Step 1: Write failing tests** in `FrameTest`:
  - `decryptsOkVectorToExpected`: `Frame.split(ok.attn).frames`, then
    `decodeNdjson` of each with `identity.txt`, concatenated, equals the
    lines of `expected.ndjson`.
  - `truncatedVectorKeepsCompleteFrames`: `split(truncated.attn).frames.size == split(ok.attn).frames.size - 1`
    and `truncatedTail > 0`.
  - `roundTrip`: encode 3 synthetic lines to the vector's recipient (derived
    from `identity.txt`), then split and decode, gives the same lines.
  - `plaintextEndsWithNewline`: the decrypted plaintext ends with `'\n'`,
    and its first line is the header exactly.
  - `rejectsNonX25519AndEmpty`: `age1pq1…` and `emptyList()` throw
    `FormatException`.
- [ ] **Step 2: Run** `nix run .#phone-app -- test -- :attnlog:testDebugUnitTest`.
  Expected: FAIL (unresolved references).
- [ ] **Step 3: Spike `kage`.** Implement `Age` with kage and run the tests.
  If kage cannot decrypt `ok.attn` or does not resolve for minSdk 31,
  replace it: an encrypt-only X25519 stanza
  (`X25519`, `HKDF-SHA256` "age-encryption.org/v1/X25519", ChaCha20-Poly1305,
  the header HMAC, the 64 KiB STREAM payload) on BouncyCastle, with a
  test-scope decryptor. Record which one was used in the commit message.
- [ ] **Step 4: Implement `Frame`**: zstd via `com.github.luben.zstd.Zstd`
  (`zstd-jni` aar in `implementation`, the plain jar in
  `testImplementation`), u32 BE prefix, and the split rule in FORMAT.md.
- [ ] **Step 5: Run.** Expected: PASS. Also run it without the property
  (`-PattnVectors=`): the vector tests are SKIPPED, and `roundTrip` uses a
  freshly generated identity instead.
- [ ] **Step 6: Commit** `feat(attnlog): frame codec on age X25519 + zstd, passes attn vectors`.

### Task 2: Seal and verify (canonical metadata, ES256, P1363)

**Files:**
- Create: `apps/phone/attnlog/src/main/java/nixconf/attnlog/Seal.kt`,
  `Signer.kt`
- Test: `apps/phone/attnlog/src/test/java/nixconf/attnlog/SealTest.kt`

**Interfaces:**
- Consumes: `Frame.split`.
- Produces:
  - `data class Sidecar(formatVersion: Int = 1, deviceId: String, bucketId: String, seq: Long, frameCount: Int, sha256: String, alg: String = "ES256", sig: String, tz: String, sealedAt: String)`,
    with `toJson(): String` and `Sidecar.parse(json: String)`.
  - `fun canonicalMetadata(deviceId: String, bucketId: String, seq: Long, frameCount: Int, tz: String, sealedAt: String): String`,
    built by concatenation.
  - `fun signingMessage(segment: ByteArray, canonical: String): ByteArray` (64 bytes)
  - `interface Signer { val publicKeySec1: ByteArray; fun signDer(message: ByteArray): ByteArray }`
  - `class SoftwareSigner(keyPair: KeyPair) : Signer` (tests and interop)
  - `object Ecdsa { fun derToP1363(der: ByteArray): ByteArray; fun p1363ToDer(raw: ByteArray): ByteArray; fun sec1(pub: ECPublicKey): ByteArray; fun publicKeyFromSec1(hex: String): PublicKey }`
  - `fun sealSidecar(segment: ByteArray, deviceId: String, bucketId: String, seq: Long, tz: String, sealedAt: String, signer: Signer): Sidecar`
  - `fun verify(segment: ByteArray, sidecar: Sidecar, publicKeyHex: String): VerifyResult`,
    where `enum class VerifyResult { Ok, Hash, FrameCount, Signature }`
    (the checks run in FORMAT.md's order).
  - `fun objectKey(s: Sidecar): String`
  - `fun fingerprint(sec1: ByteArray): String` (the first 16 lowercase hex
    of SHA-256, grouped by 4 with spaces)

- [ ] **Step 1: Write failing tests:**
  - `messageMatchesVector`: `signingMessage(ok.attn, canonicalMetadata(fields of ok.sig.json))`,
    hex-encoded, equals `message.hex`. Its first 32 bytes equal
    `digest.hex`.
  - `okVerifies`: `verify(ok, ok.sig.json, signing.pub) == Ok`.
  - `badSigAndBadMetaFail`: both give `Signature`.
  - `tamperedSegmentFailsHash`: flipping one byte of the segment gives
    `Hash`.
  - `p1363RoundTrip`: 200 random signatures from `SoftwareSigner`, each
    `p1363ToDer(derToP1363(d))` verifies, and every `derToP1363` result is
    64 bytes, including r or s with a leading zero byte.
  - `sealThenVerify`: `sealSidecar` with a `SoftwareSigner` verifies against
    its own `sec1` hex.
  - `rejectsBadFields`: bucket id `..`, tz `Africa/Cai ro` and a `sealedAt`
    without `Z` throw `FormatException`.
  - `objectKeyLayout`: `raw/00000000-0000-4000-8000-000000000001/2026-12-07/attn-attention_testhost/1765000000.attn`.
- [ ] **Step 2: Run** `:attnlog:testDebugUnitTest --tests '*SealTest*'`.
  Expected: FAIL.
- [ ] **Step 3: Implement `Seal.kt` and `Signer.kt`** with
  `Signature.getInstance("SHA256withECDSA")` and `MessageDigest`. JSON for
  the sidecar uses kotlinx-serialization with the snake_case field names.
  The canonical string never goes through a JSON library.
- [ ] **Step 4: Run.** Expected: PASS.
- [ ] **Step 5: Commit** `feat(attnlog): ES256 seal and verify per attn spec`.

### Task 3: FrameLog journal, DirSink, deterministic ULIDs, interop

**Files:**
- Create: `apps/phone/attnlog/src/main/java/nixconf/attnlog/Ulid.kt`,
  `Record.kt`, `FrameLog.kt`, `DirSink.kt`
- Test: `UlidTest.kt`, `FrameLogTest.kt`, `InteropTest.kt` (same test dir)
- Modify: `modules/packages/phone-app.sh` (after the `test` Gradle run: if
  `apps/phone/attnlog/build/attn-interop/` exists, run
  `attn verify-segment <seg> <sidecar> <pubhex> --identity <id>` from
  `inputs.attn`'s package for each pair; any failure fails `phone-app test`.
  If the attn package has no `verify-segment` (A1 not landed), print
  `interop: attn verify-segment missing (attn A1), skipped` and continue)

**Interfaces:**
- Consumes: `Frame`, `Recipient`, `Signer`, `sealSidecar`, `objectKey`.
- Produces:
  - `object Ulid { fun deterministic(deviceId: String, bucketId: String, startMs: Long, discriminator: String): String }`
  - `data class Record(val id: String, val bucketId: String, val timestamp: Instant, val durationS: Double, val data: JsonObject, val open: Boolean)`,
    with `fun toLine(): String`. `timestamp` is ISO-8601 UTC with `Z`,
    millisecond precision.
  - `class FrameLog(stateDir: File, sink: DirSink, deviceId: String, recipients: List<Recipient>, signer: Signer, clock: Clock, zone: () -> String)`,
    with these methods:
    - `fun append(bucketId: String, records: List<Record>)`: one frame,
      fsynced, into `stateDir/open/<bucketId>.seg`; an empty list is a
      no-op;
    - `fun sealDue(now: Instant): List<Sidecar>`: 60 min since the first
      frame, or ≥ 1 MiB;
    - `fun sealAll(): List<Sidecar>`;
    - `fun openSegments(): Int`.
  - `stateDir/seq.json` holds the next seq per bucket, written atomically
    (tmp, fsync, rename) **before** the sidecar exists.
  - `class DirSink(root: File)`, with
    `fun put(key: String, body: ByteArray): PutResult`, where
    `enum class PutResult { Created, Exists }`. It writes
    `.<name>.<uuid>.tmp`, fsyncs, then renames if the target is absent.

- [ ] **Step 1: Write failing tests:**
  - `UlidTest.sameInputsSameId`, `differentDiscriminatorDifferentId`, and
    `timePrefixIsStart`: decoding the first 10 chars gives `startMs`. Also
    `validCrockford` (26 chars, alphabet `0123456789ABCDEFGHJKMNPQRSTVWXYZ`).
  - `FrameLogTest.appendThenSealWritesSegmentAndSidecar`: after `sealAll`,
    `root/raw/<dev>/<date>/<bucket>/<seq>.attn` and `.sig.json` exist and
    `verify == Ok`.
  - `firstSeqIsEpochSecondsThenIncrements`.
  - `dateFolderFromSealedAt`: clock at 23:59:30Z with zone `Africa/Cairo`
    gives the folder date as the UTC date.
  - `seqNeverReusedAfterCrash`: reserve a seq, simulate a crash before the
    sidecar (a fault-injecting sink throws after the segment), reopen, and
    the next seal uses seq+1. The orphaned segment is re-sealed under a new
    seq.
  - `recoversSealedWithoutSidecar`, `tmpFilesAreRemovedOnOpen`.
  - `existingTargetGoesToConflict`: a pre-existing key leaves the segment
    in `stateDir/conflict/`.
  - `sealDueAt60Minutes`: not at 59 min, yes at 60 min, yes at 1 MiB.
  - `InteropTest.writesInteropSegments`: a `SoftwareSigner`, the recipient
    of a freshly generated identity, 2 buckets, and records including the
    label `"تطبيق"`. It writes the segments, sidecars, `pub.hex` and
    `identity.txt` to `build/attn-interop/`, and self-verifies.
    `interopSegmentWithNonAsciiLabel` decodes the label back unchanged.
- [ ] **Step 2: Run.** Expected: FAIL.
- [ ] **Step 3: Implement.** On open, `FrameLog` scans `open/`: it
  truncates each file to its last complete frame (`Frame.split`) and
  deletes `*.tmp` under the sink root's `raw/<device>/` and `stateDir`.
  Every file write is fsynced, and so is its directory (`FileChannel.force`;
  directories through `Os.fsync` on Android, skipped on the JVM if
  unsupported).
- [ ] **Step 4: Run** `nix run .#phone-app -- test`. Expected: PASS, and
  the interop step prints `interop: N segments verified by attn` (or the
  A1-missing skip line).
- [ ] **Step 5: Commit** `feat(attnlog): journal, dir sink, deterministic ULIDs, attn interop check`.

### Task 4: Keystore signer and device identity

**Files:**
- Create: `apps/phone/app/src/main/java/nixconf/phone/tracker/Identity.kt`
- Test: `apps/phone/app/src/test/java/nixconf/phone/tracker/IdentityTest.kt`
  (the pure parts only)
- Modify: `apps/phone/app/build.gradle.kts`:
  - `implementation(project(":attnlog"))`;
  - BuildConfig `ATTN_RECIPIENTS` (a `String[]`) from `-PattnRecipients`
    (comma-separated; an empty array when absent);
  - `ATTN_HOST` default `"wildflower"`.
- Modify: `modules/packages/phone-app.nix` and `phone-app.sh`: pass
  `-PattnRecipients` = `lib.concatStringsSep "," self.nixosConfigurations.butternut.config.services.attn.device.recipients`.

**Interfaces:**
- Consumes: `Signer`, `Ecdsa.sec1`, `fingerprint`.
- Produces:
  - `class KeystoreSigner(alias: String = "attn-signing") : Signer`. It
    creates the key if absent: EC `secp256r1`, `PURPOSE_SIGN`,
    `DIGEST_SHA256`, `setIsStrongBoxBacked(true)` with a retry without
    StrongBox on `StrongBoxUnavailableException`, and no user
    authentication.
  - `class DeviceIdentity(prefs: SharedPreferences, signer: Signer)`, with
    `val deviceId: String` (UUID v4, created once),
    `val publicKeyHex: String`, `val fingerprint: String` and
    `fun enrolmentJson(name: String): String`
    (`{"name","device_id","signing_public_key"}`).
  - `fun Tracker.recipients(): List<Recipient>` parses BuildConfig. An empty
    list disables the tracker with the health flag `no_recipients`.

- [ ] **Step 1: Write failing tests:**
  - `deviceIdIsStableUuidV4` (in-memory prefs);
  - `enrolmentJsonHasExactlyThreeFields`;
  - `publicKeyHexIs130LowercaseHexStartingWith04` (with a `SoftwareSigner`).
- [ ] **Step 2: Run** `:app:testDebugUnitTest --tests '*IdentityTest*'`.
  Expected: FAIL.
- [ ] **Step 3: Implement.** `KeystoreSigner` is not JVM-testable; keep it
  under 40 lines, and verify it on the device in Task 10.
- [ ] **Step 4: Run.** Expected: PASS. Then `nix eval` with
  `phone-app.nix` to check the recipients string is non-empty:
  `nix eval --raw .#nixosConfigurations.butternut.config.services.attn.device.recipients --apply 'builtins.concatStringsSep ","'`.
- [ ] **Step 5: Commit** `feat(pollen): attn device identity (Keystore P-256, enrolment JSON)`.

### Task 5: UsageFolder (events → app and attention spans)

**Files:**
- Create: `apps/phone/app/src/main/java/nixconf/phone/tracker/UsageFolder.kt`
- Test: `apps/phone/app/src/test/java/nixconf/phone/tracker/UsageFolderTest.kt`

**Interfaces:**
- Produces:
  - `sealed interface UEvent { val t: Long }`, with the cases
    `Resumed(t, pkg)`, `Paused(t, pkg)` (STOPPED maps here too),
    `ScreenOn(t)`, `ScreenOff(t)`, `KeyguardShown(t)`, `KeyguardHidden(t)`,
    `Shutdown(t)` and `Startup(t)`. The worker maps
    `UsageEvents.Event` → `UEvent`; nothing Android-specific is in here.
  - `data class Span(val startMs: Long, val endMs: Long, val open: Boolean, val key: String)`.
    `key` is the package for apps, and `"active"`/`"locked:screen-off"`/`"locked:keyguard"`
    for attention.
  - `fun foldUsage(events: List<UEvent>, from: Long, to: Long): Folded`
  - `data class Folded(val apps: List<Span>, val attention: List<Span>)`
  - `fun appRecords(spans: List<Span>, labels: (String) -> AppInfo, deviceId: String, bucketId: String): List<Record>`
    and `fun attentionRecords(...)`. The ULID discriminator is the package
    for apps and the state for attention, and `data` is the shape in design
    §5.2.

- [ ] **Step 1: Write failing tests** (synthetic packages `com.example.a`
  and `com.example.b`):
  - `resumePauseMakesOneClosedSpan`;
  - `resumeOfOtherClosesPrevious`;
  - `screenOffClosesAppAndStartsLockedScreenOff`;
  - `keyguardShownWhileScreenOnIsLockedKeyguard`;
  - `keyguardHiddenIsActive`;
  - `screenOnWithoutKeyguardEventIsActive`;
  - `shutdownLeavesGapUntilStartup` (no span covers the gap);
  - `lastSpanIsOpenUntilTo`;
  - `subSecondSpansDropped`;
  - `repeatedResumeExtendsSameSpan`;
  - `spanAcrossUtcMidnightIsOneSpan`;
  - `rereadOfOverlapGivesSameIds`: fold `[from-2h, to]` twice, with
    different `to`, and the closed spans' `appRecords` ids are equal;
  - `attentionDataIsStateAndReasonOnly`: data keys are exactly
    `{state, reason}`, and the state is in `{active, locked}`.
- [ ] **Step 2: Run** `:app:testDebugUnitTest --tests '*UsageFolderTest*'`.
  Expected: FAIL.
- [ ] **Step 3: Implement** the fold as a single pass over the sorted
  events, with the state `(screenOn, keyguard, currentPkg)`. The
  initial state at `from` is unknown until the first screen event. Before
  it, assume screen on and unlocked if a `Resumed` arrives first, otherwise
  no attention span.
- [ ] **Step 4: Run.** Expected: PASS.
- [ ] **Step 5: Commit** `feat(pollen): fold usage events into app and attention spans`.

### Task 6: Tracker settings mockups (owner pick, blocks Task 9)

**Files:**
- Create: `design/pollen-tracker/` (via the `ui-mockups` skill: 2-3
  directions for the Tracker settings page in design §5.4, with Pollen's
  tokens)

- [ ] **Step 1:** Load the `ui-mockups` skill and build the review page.
  It covers the master switch, the usage and location switches, the grant
  rows with fix buttons, device id and fingerprint, "Write enrolment file",
  and last run, last seal and open segments. Synthetic values only.
- [ ] **Step 2:** Commit `design(pollen): tracker settings mockups`, and ask
  the owner to pick. **Stop Task 9 until he picks.** Tasks 7-8 don't depend
  on it.

### Task 7: TrackerWorker, health record, scheduling, logging

**Files:**
- Create: `apps/phone/app/src/main/java/nixconf/phone/tracker/{Tracker.kt,TrackerWorker.kt,TrackerLog.kt,Health.kt,Grants.kt,BootReceiver.kt}`
- Test: `apps/phone/app/src/test/java/nixconf/phone/tracker/{HealthTest.kt,TrackerRunTest.kt}`
- Modify: `apps/phone/app/src/main/AndroidManifest.xml`:
  - `PACKAGE_USAGE_STATS` (`tools:ignore="ProtectedPermissions"`);
  - `RECEIVE_BOOT_COMPLETED`;
  - the `BootReceiver`.
- Modify: the IME service's `onCreate` (find it under
  `app/src/main/java/nixconf/phone/ime/`): call
  `Tracker.ensureScheduled(context)`.

**Interfaces:**
- Consumes: `FrameLog`, `DeviceIdentity`, `KeystoreSigner`, `foldUsage`,
  `appRecords`, `attentionRecords`.
- Produces:
  - `object Tracker`:
    - `fun ensureScheduled(ctx: Context)`: `enqueueUniquePeriodicWork("attn-tracker", KEEP, 15 min)`;
      when location is on, it also re-registers the location request
      (Task 8);
    - `fun enabled(ctx): Boolean`;
    - `fun frameLog(ctx): FrameLog`: state in
      `noBackupFilesDir/attn`, sink root
      `getExternalMediaDirs()[0]/attn-sink`.
  - `class TrackerRun(source: UsageSource, log: FrameLog, grants: Grants, cursor: CursorStore, clock: Clock)`,
    with `fun run(): Health`. This is the JVM-testable core; `TrackerWorker`
    only wires it up.
  - `interface UsageSource { fun events(from: Long, to: Long): List<UEvent> }`
  - `data class Health(...)`, with exactly the fields in design §5.2, and
    `fun toRecord(deviceId, bucketId, now): Record`
  - `object TrackerLog { fun run(events: Int, sealed: Int, open: Int); fun error(tag: String, e: Throwable) }`:
    it logs `e.javaClass.simpleName` only.

- [ ] **Step 1: Write failing tests** (with fake `UsageSource`, `Grants` and
  `CursorStore`, and a real `FrameLog` in a temp dir with a
  `SoftwareSigner`):
  - `runAppendsAppAttentionAndHealth`;
  - `cursorAdvancesToLastEvent`;
  - `readsFromCursorMinusTwoHours`;
  - `firstRunReadsSevenDays`;
  - `missingUsageAccessWritesHealthOnly` (health `usage_access=false`, no
    exception);
  - `sealsWhenDue`;
  - `healthDataHasNoStrings`: every value is a Boolean or a Number;
  - `noRecipientsDisables`.
- [ ] **Step 2: Run** `:app:testDebugUnitTest --tests '*TrackerRunTest*' --tests '*HealthTest*'`.
  Expected: FAIL.
- [ ] **Step 3: Implement.**
  - `Grants` uses `AppOpsManager.unsafeCheckOpNoThrow(OPSTR_GET_USAGE_STATS, uid, pkg)`,
    `checkSelfPermission` for location and `PowerManager.isIgnoringBatteryOptimizations`.
  - The cursor lives in `SharedPreferences("attn-tracker")` as a Long.
  - Labels come from `PackageManager.getApplicationLabel` through a small
    in-memory cache. Unknown packages fall back to the package name.
  - Add `rg -n 'Log\.' apps/phone/app/src/main/java/nixconf/phone/tracker`
    as a unit test (`noDirectLogCalls`) that reads the source tree and
    allows `TrackerLog.kt` only.
- [ ] **Step 4: Run** `nix run .#phone-app -- test`. Expected: PASS.
- [ ] **Step 5: Commit** `feat(pollen): periodic tracker worker with health records`.

### Task 8: Location (fused provider, PendingIntent inbox)

**Files:**
- Create: `apps/phone/app/src/main/java/nixconf/phone/tracker/{Location.kt,LocationReceiver.kt}`
- Test: `apps/phone/app/src/test/java/nixconf/phone/tracker/LocationTest.kt`
- Modify: `AndroidManifest.xml`: `ACCESS_COARSE_LOCATION`,
  `ACCESS_FINE_LOCATION`, `ACCESS_BACKGROUND_LOCATION`, and the receiver
  (`exported=false`).

**Interfaces:**
- Consumes: `Tracker.frameLog`, `Ulid`, `Record`.
- Produces:
  - `data class Fix(val timeMs: Long, val lat: Double, val lon: Double, val acc: Float?, val alt: Double?, val vac: Float?, val speedMps: Float?, val bearing: Float?)`
  - `fun ownTracks(fix: Fix, batt: Int, charging: Boolean, conn: String, tid: String, trigger: Char): JsonObject`
    (`_type:"location"`, `tst` = seconds, `vel` = km/h rounded,
    `bs` = 2 charging / 1 unplugged, `conn` in `{"w","m","o"}`)
  - `fun locationRecords(fixes: List<Fix>, ..., deviceId: String, bucketId: String): List<Record>`
    (duration 0, discriminator `"fix"`)
  - `object Location { fun register(ctx: Context); fun unregister(ctx: Context) }`:
    `LocationManager.requestLocationUpdates(FUSED_PROVIDER, LocationRequest.Builder(5 min).setQuality(QUALITY_BALANCED_POWER_ACCURACY).setMinUpdateDistanceMeters(50f).setMaxUpdateDelayMillis(30 min).build(), pendingIntent)`
    (`FLAG_MUTABLE`, which the location extras need)
  - `LocationReceiver.onReceive` uses `goAsync()` and appends one frame
    with all fixes in the intent (`LocationManager.KEY_LOCATION_CHANGED`,
    or the batched list key on API 31+).

- [ ] **Step 1: Write failing tests:**
  - `ownTracksFieldsAndUnits` (5 m/s gives `vel` 18; `tst` is seconds);
  - `optionalFieldsOmittedWhenNull`;
  - `sameFixSameId`;
  - `locationDataKeysSubsetOfOwnTracks` (the allowed set from design §5.3).
- [ ] **Step 2: Run** `:app:testDebugUnitTest --tests '*LocationTest*'`.
  Expected: FAIL.
- [ ] **Step 3: Implement.**
  - `TrackerRun` gains an optional `lastKnown: () -> Fix?`: it appends a
    `trigger='u'` record when the fix is newer than the last written fix
    time, which is kept as a Long in prefs.
  - `Tracker.ensureScheduled` calls `Location.register` when location is
    enabled and both grants are held, and `unregister` otherwise.
- [ ] **Step 4: Run** `nix run .#phone-app -- test`. Expected: PASS.
- [ ] **Step 5: Commit** `feat(pollen): batched fused location into the attn frame log`.

### Task 9: Tracker settings page (after the owner's pick)

**Files:**
- Create: `apps/phone/app/src/main/java/nixconf/phone/tracker/ui/TrackerSettings.kt`
- Modify: Pollen's settings navigation (where the other settings pages are
  reached from `ui/MainActivity.kt`), with an entry "Tracker".

**Interfaces:**
- Consumes: `Tracker`, `Grants`, `DeviceIdentity`, `Location`, and the
  health counters (in memory, from the last `TrackerRun`).
- Produces:
  - Switch keys in prefs `attn-tracker`: `enabled`, `usage`, `location`.
  - "Write enrolment file" → `DirSink(root).put("enrol/<device_id>.json", …)`.
  - Grant buttons fire these intents: `Settings.ACTION_USAGE_ACCESS_SETTINGS`,
    the runtime location request, then
    `ACTION_APPLICATION_DETAILS_SETTINGS` for "Allow all the time", and
    `ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`.

- [ ] **Step 1:** Implement the picked mockup with Pollen's theme tokens
  (`core` `NixconfTheme`). No hex values. No data preview, coordinates or
  package names on screen.
- [ ] **Step 2:** `nix run .#phone-app -- test` (lint included). Expected:
  PASS.
- [ ] **Step 3:** Check the brain prerequisite: ask the owner whether attn
  A2 is deployed on butternut. Until it is, the master switch stays off by
  default and the page shows "brain not ready". This is a build flag
  `ATTN_BRAIN_READY`, default `false`, flipped in a one-line commit once A2
  is live.
- [ ] **Step 4: Commit** `feat(pollen): tracker settings page`.

### Task 10: nixconf transport and user actions

**Files:**
- Modify: `modules/hosts-registry.nix` (`phone` entry: a comment
  `syncthingId = null; # TODO(user): the phone's Syncthing-Fork device ID (attn phone collector)`.
  The owner fills it in; agents never invent one.)
- Modify: `modules/nixos/hosts/butternut/configuration.nix:~104`:
  `preferences.attn.sinkDevices = ["hazel" "butternut"] ++ lib.optional (self.hosts.phone.syncthingId or null != null) "phone";`
  (add `lib` and `self` to the module arguments if missing)
- Modify: `modules/checks.nix`, near the existing attn-sink assertions
  (~line 145): add the assertion
  `"phone shares attn-sink only when registered" = (lib.elem "phone" folder.devices) == (self.hosts.phone.syncthingId != null)`.
- Modify: `docs/plans/2026-11-17-user-actions.md`: a new section "attn
  phone collector (wildflower)" with:
  1. the Syncthing-Fork device ID → registry, then deploy butternut;
  2. the Syncthing-Fork folder (`attn-sink`, path
     `Android/media/nixconf.phone/attn-sink`, Send Only, butternut only,
     `.stignore` lines from design §8);
  3. Pollen → Tracker: grants, HyperOS "No restrictions" and Autostart,
     enable;
  4. "Write enrolment file", then on butternut compare the fingerprint and
     add the entry to `/var/lib/attn-brain/devices.json` (extend the
     `attn-devices.sh` block to merge `enrol/*.json`), then
     `doas systemctl restart attn-brain`;
  5. verify: `ls /var/lib/attn-sink/raw/` shows the phone's id, and
     `doas attn-brain-status` lists the phone with a `last_minute`.

- [ ] **Step 1:** Make the edits. Then `just eval butternut` and
  `just eval hazel`. Expected: OK, and the folder's devices are unchanged
  while `syncthingId` is null.
- [ ] **Step 2:** With a temporary dummy ID (local only, never committed),
  `nix eval .#nixosConfigurations.butternut.config.services.syncthing.settings.folders.attn-sink.devices`.
  Expected: it includes `"phone"`. Revert the dummy.
- [ ] **Step 3:** `just check`. Expected: fmt, lint and eval-all are OK.
- [ ] **Step 4: Commit** `feat(attn): phone as an attn-sink peer of butternut, user actions`.

### Task 11: On-device verification and battery (with the owner)

No code. The owner is present and installs with
`nix run .#phone-app -- install pollen`.

- [ ] **Step 1:** Enable the tracker with usage only. After 30 min, check
  that `Android/media/nixconf.phone/attn-sink/raw/<id>/` holds no files yet
  (60-min seal) and the open segments count is 3. After 60-75 min, sealed
  segments appear and reach butternut's `/var/lib/attn-sink/raw/<id>/`.
- [ ] **Step 2:** On butternut, `doas attn-brain-status` shows the phone
  under `devices` with `quarantined` unchanged. The viewer's Day shows
  phone minutes; after A3 they carry app names.
- [ ] **Step 3:** Force-stop Pollen from recents for 2 h, then open the
  keyboard. The next run back-fills the 2 h from the OS log; the brain shows
  no gap in `attention`.
- [ ] **Step 4:** Enable location for one ordinary day. Then
  `adb shell dumpsys batterystats --charged nixconf.phone`: Pollen's share
  must be under 1 %/day beyond its keyboard baseline. Record the number in
  design §11, replacing the estimate, and commit
  `docs(attn): measured phone collector battery cost`.
- [ ] **Step 5:** `adb logcat -d | rg -i 'com\.|lat|lon'` limited to
  Pollen's pid prints no package names or coordinates from `tracker`.

## Self-review notes

- Spec coverage:
  - §5.1 → Tasks 1-4; §5.2 → Tasks 5 and 7; §5.3 → Task 8; §5.4 → Tasks 6
    and 9; §8 → Task 10; §9 → prerequisites (A1 in Task 3, A2 in Task 9);
    §11 → Task 11.
  - §10 (T3 focus) is deliberately out of scope.
- Type names are used consistently across tasks: `Recipient`, `Frame`,
  `Sidecar`, `Signer`, `SoftwareSigner`, `KeystoreSigner`, `FrameLog`,
  `DirSink`, `Record`, `Ulid.deterministic`, `UEvent`, `Span`,
  `foldUsage`, `TrackerRun`, `Health`, `Fix`, `ownTracks`.
