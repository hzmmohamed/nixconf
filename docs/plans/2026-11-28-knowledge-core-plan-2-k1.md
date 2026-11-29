# Knowledge core, plan 2 (K1): encrypted on disk, synced through S3

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A kb replica on one desktop keeps its log on disk as signed,
age-encrypted segments, syncs them through S3 (or a local directory), only
accepts segments from devices the owner's vault key enrolled, and never
writes a byte of user text in plaintext; a `kb` CLI drives it.

**Architecture:** attn's frame-log format, ported into a `segment` package
with a kb frame kind, carries events on disk and in flight. One
`SegmentStore` port (memory, directory, S3) is both the local log's
storage and the remote; a replica's local store mirrors the remote's key
layout, so sync is copying keys one way or the other plus verifying what
comes in. The in-memory `EventLog` index from K0 stays as the fold's
input; a `SegmentLog` layer loads it from, and seals new events into, the
local store.

**Tech Stack:** Bun, TypeScript (strict), Effect 4.1.5 (`effect/crypto`
Digest and Signature, ES256 over WebCrypto), `age-encryption` 0.3.1
(X25519 only), Bun's built-in zstd, `@distilled.cloud/aws`
1.0.0-rc.20 (S3, as attn), `bun:test`.

**Spec:** `docs/plans/2026-11-28-knowledge-core-design.md` (nixconf), §5.2
(events on disk and in flight), §5.5 (storage and sync), §5.9 (testing:
port contracts, no-plaintext), §6 (keys, enrolment), milestone K1 (§7).
The segment format is attn's: `~/work/personal/attn/spec/FORMAT.md` and
`packages/model/src/{Frame,Seal,Sidecar}.ts` there. The event format is
kb's own `spec/FORMAT.md` §1–§5.

## Decisions in this plan (Claude's calls, flagged for the user)

1. **Segments are signed, events are not.** The design's per-event
   `signature` header field is replaced by attn's per-segment sidecar
   signature, plus a rule: every event in a segment must have
   `header.replica` equal to the segment's `device_id`. With S3 every
   replica reads every prefix, so nothing needs relaying, and an event is
   only ever accepted inside its author's signed segment. LAN sync later
   relays whole segments unchanged. Event ids are unaffected.
2. **No relay.** A replica uploads only segments it sealed itself (fixes
   K0's re-push growth).
3. **Copied from attn, not shared.** `Frame`/`Seal`/`Sidecar` and the
   directory/S3 store code are copied into kb with a comment naming their
   origin (attn has no published package; the design leaves this open).
4. **Field keys deferred.** §5.2's per-field sealing of private values is
   not built: a value's level is decided by the fold and can change after
   the write (a type made private later), so a writer cannot know at
   write time which values to seal. This needs a design answer before K2's
   second unlock; K1 encrypts whole segments under the epoch key only.
5. **One epoch, no revocation.** K1 has one enrolled desktop (plus test
   replicas). Revocation, quarantine and new epochs come with the second
   device in K2.
6. **Plaintext metadata kept minimal.** Sidecars carry `bucket_id: "kb"`
   and `tz: "UTC"` always, so S3 sees device id, seq and seal date only.
7. **A segment per command.** The writer seals after every command (a
   compound define is one command), so a command that returned is on disk.
8. **The service is the CLI.** `kb watch` is the long-running replica
   (polling); the NixOS module, system user and RPC API wait for K3, so K1
   runs as the owner's user on hazel only (not on an agent host, §6
   "Dependency").

## Global Constraints

- Repo `~/work/personal/kb`, branch `k1` from `k0` (or from `main` if the
  user merged `k0`); commit locally, no remote.
- Dependencies pinned exactly (`bunfig.toml` `exact = true`): `effect`
  4.1.5, `@effect/platform-bun` 4.1.5, `age-encryption` 0.3.1,
  `@distilled.cloud/aws` 1.0.0-rc.20. Nothing else at runtime.
- Tools run via `nix develop -c bun …` (`bun`, `tsc` are not on PATH);
  `bun test` and `bun run typecheck` pass at the end of every task.
- Services `class X extends Context.Service<X, Shape>()("kb/X") {}`;
  errors crossing a port are `Schema.TaggedError`.
- age recipients: native X25519 (`age1…`) only, as attn.
- Signatures: ES256 (ECDSA P-256, SHA-256), raw P1363 `r‖s` base64; public
  keys as uncompressed SEC1 lowercase hex; private keys PKCS#8 on disk.
- Key files are written mode `0600`, their directory `0700`.
- No real data, keys or hostnames in the repo; test strings are invented.
- Network may be metered: `bun install` adds the new dependencies (most
  are in the bun cache from attn); tests never touch the network
  (S3 tests use an in-process fake).

## Review Focus

1. A crash after a segment is linked into the local store but before its
   sidecar or the seq bookkeeping is written: on reopen nothing is lost,
   nothing is sealed twice, and no seq is reused → test in Task 5.
2. The wall clock jumps backwards (or reads 1970): seq still increases and
   new keys never collide with existing ones → test in Task 5.
3. A remote with more keys than one S3 list page: every segment is seen →
   test in Task 4 (fake S3 page size 2).
4. A segment signed by an enrolled device that carries an event whose
   `header.replica` is another device: that segment is rejected with a
   typed error, the rest of the sync continues → test in Task 7.
5. Two `kb` processes on the same data directory (the watcher and a
   one-shot `kb add`): the second waits or fails cleanly, never
   interleaves seqs → test in Task 8.

---

## File structure

```
kb/
  spec/FORMAT.md                 + §6 Segments, §7 Keys and enrolment, §8 Store layout
  spec/vectors/segment/          ok.seg, ok.seg.sig.json, badsig, badmeta, truncated, identity.txt, signing.pub
  spec/vectors/keys/             enrolment ok/bad, wrapped epoch key + identity
  packages/model/src/Event.ts    + HeaderSchema, decodeRawEvent, InvalidEvent (moved here)
  packages/segment/src/
    Frame.ts       kb_events frames: encode/decode/split (from attn Frame.ts)
    Sidecar.ts     sidecar schema (from attn)
    Seal.ts        sign/verify/objectKey (from attn)
  packages/keys/src/
    DeviceKeys.ts  device signing + age keys, generate/load/save
    Vault.ts       vault key: generate, sign enrolment, unwrap epoch keys
    Enrolment.ts   enrolment record, sign/verify
    Epoch.ts       epoch identity, wrap/unwrap to a recipient
    Trust.ts       service: which devices are enrolled, their keys, epoch identities
  packages/store/src/
    SegmentStore.ts  port + memory/dir/s3 layers
  packages/store/test/FakeS3.ts    Bun.serve S3 subset for tests
  packages/replica/src/
    EventLog.ts    + flush; memory layer flush = no-op
    SegmentLog.ts  EventLog layer over a local SegmentStore
    Sync.ts        upload own / download and ingest others
    Replica.ts     composes the above
  packages/cli/src/
    main.ts        `kb` commands
    Config.ts      data dir, config.json
    Lock.ts        single-writer lock
  nix/package.nix  bun2nix package `kb`
```

---

### Task 1: Decoding events from untrusted bytes

**Files:**
- Modify: `packages/model/src/Event.ts`, `packages/model/src/index.ts`,
  `packages/replica/src/EventLog.ts` (import `InvalidEvent` from model,
  re-export it from replica's index unchanged)
- Test: `packages/model/test/DecodeRawEvent.test.ts`

**Interfaces:**
- Produces: `HeaderSchema: Schema.Codec<Header>`; `class InvalidEvent`
  (`Schema.TaggedError`, fields `id: Schema.String`, `reason:
  Schema.Literals(["shape", "id", "author"])`, `detail: Schema.String`);
  `decodeRawEvent(input: unknown): Effect.Effect<RawEvent, InvalidEvent,
  Digest.Digest>`.

- [ ] **Step 1: Write the failing tests** `decodeRawEvent`:
  - accepts `JSON.parse(JSON.stringify(raw))` of a `makeRawEvent` result
    and returns an equal `RawEvent`;
  - `reason: "shape"` for: missing `body`; `hlc.c = 2 ** 31`;
    `hlc.ms = -1`; `parents` unsorted or duplicated; `hlc.r !==
    header.replica`; `header.v = 2`; a body containing a lone surrogate
    or a float (not canonicalizable, FORMAT §1);
  - `reason: "id"` when one character of `body` is changed;
  - an unknown body kind `{k: "FutureKind", x: 1}` with a correct id is
    accepted (FORMAT §2 "unknown kinds survive").
- [ ] **Step 2: Run** `nix develop -c bun test packages/model/test/DecodeRawEvent.test.ts`,
  expect FAIL (`decodeRawEvent` not exported).
- [ ] **Step 3: Implement** `HeaderSchema` (with the parents and
  `hlc.r === replica` checks) and `decodeRawEvent` in `Event.ts`: decode
  the shape, check `canonicalBytes(body)` succeeds, then `verifyId`. Move
  `InvalidEvent` here; `EventLog.append` raises it with `reason: "id"`.
  Add the header rules to FORMAT.md §2 "Header" as normative decode rules.
- [ ] **Step 4: Run** `nix develop -c bun test && nix develop -c bun run typecheck`, expect PASS.
- [ ] **Step 5: Commit** `model: decode events from untrusted JSON with typed errors`.

### Task 2: Segment format (kb frames on attn's layout)

**Files:**
- Create: `packages/segment/{package.json,tsconfig.json,tsconfig.test.json}`,
  `packages/segment/src/{Frame,Sidecar,Seal,index}.ts`
- Modify: `package.json` (deps, typecheck script), `scripts/vectors.ts`,
  `spec/FORMAT.md` (+ §6 Segments)
- Test: `packages/segment/test/{Frame,Seal,Vectors}.test.ts`

**Interfaces:**
- Consumes: `RawEvent`, `canonicalBytes`, `decodeRawEvent`, `InvalidEvent` (Task 1).
- Produces:
  - `class FrameError` (`Schema.TaggedError`, `reason: "Decrypt" | "Header" | "Decode"`);
  - `encodeEventFrame(events: ReadonlyArray<RawEvent>, recipients: ReadonlyArray<string>): Effect<Uint8Array, FrameError>`;
  - `decodeEventFrame(frame: Uint8Array, identities: ReadonlyArray<string>): Effect<ReadonlyArray<RawEvent>, FrameError | InvalidEvent, Digest.Digest>`;
  - `splitSegment(bytes): {frames, truncatedTail}` (attn's, unchanged);
  - `Sidecar` schema (attn's fields; `device_id` is a `ReplicaId`, not a UUID);
  - `class SealError` (`Schema.TaggedError`, `reason: "Hash" | "Signature" | "FrameCount"`);
  - `signSegment(segment, key: Signature.PrivateKey, meta: {device_id, seq, sealed_at}): Effect<Sidecar>` — sets `bucket_id: "kb"`, `tz: "UTC"`;
  - `verifySegment(segment, sidecar, key: Signature.PublicKey): Effect<void, SealError>`;
  - `segmentKey(sidecar): string` = `raw/<device_id>/<sealed_at[0..10]>/kb/<seq>.seg`;
    `sidecarKey(sidecar)` = that + `.sig.json`.

Frame plaintext (normative in §6): line 1 `{"format_version":1,"kind":"kb_events"}`,
then one line per event, the UTF-8 of `canonicalBytes({id, header, body})`,
every line `\n`-terminated (attn's "\n" rule). A frame whose header kind is
not `kb_events` fails with `reason: "Header"`.

- [ ] **Step 1: Write the failing tests:**
  - round trip: three events (one with the K0 "why" golden text from
    FORMAT §1: Arabic, emoji, CRLF, trailing space) encode to a frame and
    decode to equal `RawEvent`s with equal ids;
  - decode with the wrong identity → `FrameError` `"Decrypt"`;
  - a frame whose plaintext line has a tampered body → `InvalidEvent` `"id"`;
  - `encodeEventFrame` with an `age1pq1…` recipient or `[]` → `FrameError`;
  - `signSegment` then `verifySegment` passes; changing `seq` in the
    sidecar → `SealError` `"Signature"`; flipping a segment byte → `"Hash"`;
  - `segmentKey` of `{device_id: "d-1", seq: 7, sealed_at: "2026-11-28T10:00:00Z"}` is
    `raw/d-1/2026-11-28/kb/7.seg`;
  - vectors: `spec/vectors/segment/ok.seg` + `ok.seg.sig.json` verify with
    `signing.pub` and decode with `identity.txt` to the events in
    `expected.json`; `badsig`, `badmeta` fail with `"Signature"`;
    `truncated.seg` yields its complete frames and `truncatedTail: true`.
- [ ] **Step 2: Run** `nix develop -c bun test packages/segment`, expect FAIL.
- [ ] **Step 3: Implement** by copying attn's `Frame.ts`, `Sidecar.ts`,
  `Seal.ts` (header comment: "Ported from attn packages/model/src/…; the
  layout must stay byte-compatible with attn spec/FORMAT.md"), replacing
  NDJSON records with canonical `RawEvent` lines and `Data.TaggedError`
  with `Schema.TaggedError`. Extend `scripts/vectors.ts` to write
  `spec/vectors/segment/` from a fixed test signing key and age identity
  generated once and committed as vector files (test-only keys).
- [ ] **Step 4: Write FORMAT.md §6** (self-contained: layout, plaintext,
  sidecar fields and the 64-byte signed message, key names, the
  author rule from Decision 1, the vector files). Run
  `nix develop -c bun test && nix develop -c bun run typecheck && nix develop -c bun run vectors && git status --short spec/` (no diff after regenerating).
- [ ] **Step 5: Commit** `segment: kb event frames on attn's signed segment layout`.

### Task 3: Device keys, vault, enrolment and the epoch key

**Files:**
- Create: `packages/keys/…` (`DeviceKeys.ts`, `Vault.ts`, `Enrolment.ts`, `Epoch.ts`, `Trust.ts`, `index.ts`)
- Modify: `spec/FORMAT.md` (+ §7 Keys and enrolment), `scripts/vectors.ts`
- Test: `packages/keys/test/{Keys,Trust}.test.ts`

**Interfaces:**
- Produces:
  - `DeviceKeys = {device_id: ReplicaId, signing: CryptoKeyPair, age_identity: string, age_recipient: string}`;
    `DeviceKeys.generate(device_id)`, `DeviceKeys.save(dir)`, `DeviceKeys.load(dir): Effect<DeviceKeys, KeyError>`
    (files `signing.pkcs8`, `signing.pub` hex, `age.txt`; `0600`, dir `0700`);
  - `VaultKey` = same shape without `device_id`, saved as one JSON file `vault.json`
    (`{signing_pkcs8_b64, signing_pub, age_identity}`) the owner moves into KeePassXC;
    `VaultPublic = {signing_pub: string, age_recipient: string}`;
  - `Enrolment` schema `{format_version: 1, device_id, signing_pub, age_recipient, enrolled_at}` plus
    `alg: "ES256"`, `sig`; `signEnrolment(record, vault): Effect<Enrolment>`;
    `verifyEnrolment(e, vaultPub): Effect<void, KeyError>`. Signed message: `SHA-256(UTF-8(canonical JSON of the five fields))` handed to ES256, canonical as kb FORMAT §1;
  - `EpochKey = {epoch: number, identity: string, recipient: string}`; `Epoch.generate(epoch)`;
    `wrapEpoch(key, recipient): Effect<Uint8Array>` (age-encrypt the identity string);
    `unwrapEpoch(bytes, epoch, identity): Effect<EpochKey, KeyError>`;
  - `class KeyError` (`Schema.TaggedError`, `reason: "Missing" | "Invalid" | "Signature" | "Decrypt"`);
  - `class Trust extends Context.Service` with
    `enrolled(device: ReplicaId): Effect<Option<{signing: Signature.PublicKey}>>`,
    `epochIdentities: Effect<ReadonlyArray<string>>`,
    `epochRecipient: Effect<string>` (current epoch), and
    `addEnrolment(e: Enrolment): Effect<void, KeyError>` (verifies against the pinned vault public key first);
    `Trust.make(input: {vaultPub: VaultPublic, own: DeviceKeys, enrolments: ReadonlyArray<Enrolment>, wrappedEpochs: ReadonlyArray<Uint8Array>}): Effect<Trust["Service"], KeyError>`
    — pure over its input (Task 5 reads `enrol.json`/`keys/*.age` from the local
    store and passes them in); enrolments that fail verification are dropped,
    an own epoch copy that fails to unwrap is a `KeyError`;
  - `TestVault` (exported from `packages/keys/test-support.ts`, tests only):
    one vault and epoch 1 per layer, `enrolDevice(id): Effect<{keys: DeviceKeys, enrolment, wrapped: Uint8Array}>`.

- [ ] **Step 1: Write the failing tests:**
  - save/load round trip of `DeviceKeys`; files are `0600`, dir `0700`;
    loading a missing dir → `KeyError` `"Missing"`;
  - an enrolment signed by the vault verifies; signed by another key →
    `"Signature"`; with `age_recipient` changed after signing → `"Signature"`;
  - `wrapEpoch` to a device recipient unwraps with that device's identity and
    fails with `"Decrypt"` under another;
  - `Trust.addEnrolment` with a bad signature leaves `enrolled` `None`;
    with a good one, `enrolled` returns a key that verifies that device's segment (Task 2 `verifySegment`);
  - vectors in `spec/vectors/keys/` verify (`enrolment.ok.json`, `enrolment.bad.json`, `epoch.age` + `epoch-identity.txt`).
- [ ] **Step 2: Run** `nix develop -c bun test packages/keys`, expect FAIL.
- [ ] **Step 3: Implement.** ES256 via `effect/crypto` `Signature` as attn's
  `Seal.ts`; age via `age-encryption`. Write FORMAT.md §7: key files,
  enrolment record and its signed bytes, epoch wrapping, and that the vault
  public key is pinned in local config, never read from the store.
- [ ] **Step 4: Run** `nix develop -c bun test && nix develop -c bun run typecheck`, expect PASS; regenerate vectors, no diff.
- [ ] **Step 5: Commit** `keys: device keys, vault-signed enrolment, wrapped epoch key`.

### Task 4: `SegmentStore` port: memory, directory, S3

**Files:**
- Create: `packages/store/…` (`src/SegmentStore.ts`, `src/index.ts`, `test/FakeS3.ts`,
  `test/SegmentStoreContract.ts`, `test/SegmentStore.test.ts`)
- Modify: `package.json`

**Interfaces:**
- Produces: `class StoreError` (`Schema.TaggedError`, `reason: Schema.String`);
  `class SegmentStore extends Context.Service<SegmentStore, {
  put(key: string, body: Uint8Array): Effect<"created" | "exists", StoreError>;
  get(key: string): Effect<Option<Uint8Array>, StoreError>;
  list(prefix: string): Effect<ReadonlyArray<string>, StoreError>  // sorted, all pages
  }>()("kb/SegmentStore")` with
  `static memory(): {layer, objects: Map<string, Uint8Array>}`,
  `static dir(root: string): Layer`,
  `static s3(config: S3Config): Layer`, `static s3With(config, endpoint: string): Layer`,
  `S3Config = {bucket, region, credentials: {accessKeyId, secretAccessKey, sessionToken?}: Redacted}`.
  `FakeS3.start({pageSize}): Effect<{endpoint: string, objects: Map<…>}, never, Scope>`.

Rules: `put` is append-only — an existing key is never overwritten
(`"exists"`), as attn's `Sink` (`IfNoneMatch: "*"`, 412 → `"exists"`; dir:
tmp + fsync + `link`, `EEXIST` → `"exists"`). `dir` listing skips dot
files and `~syncthing~*` and returns regular files only, as attn's
`BatchSource.dir`. `s3With` points the client at `endpoint` via
`@distilled.cloud/aws` `Endpoint.of`; FakeS3 implements PutObject (with
`If-None-Match: *`), GetObject (404 → `None`), ListObjectsV2 (prefix,
`max-keys`, continuation token), path-style or virtual-host as the client
sends it, and does not check signatures.

- [ ] **Step 1: Write the contract** `segmentStoreContract(name, makeLayer)`:
  put then get returns the bytes; second put of the same key returns
  `"exists"` and keeps the first body; get of a missing key is `None`;
  list returns exactly the keys under the prefix, sorted; five keys are all
  listed. Run it for memory, dir (temp dir), and s3 against FakeS3 with
  `pageSize: 2`. Dir only: a leftover `.x.tmp` and a symlink are not listed.
- [ ] **Step 2: Run** `nix develop -c bun test packages/store`, expect FAIL.
- [ ] **Step 3: Implement** the three layers, copying attn's
  `Sink.ts`/`BatchSource.ts` code paths for dir and S3 (origin comment), and `FakeS3`.
- [ ] **Step 4: Run** all tests and typecheck, expect PASS.
- [ ] **Step 5: Commit** `store: append-only segment store over memory, directory and S3`.

### Task 5: `SegmentLog`: the event log on disk

**Files:**
- Create: `packages/replica/src/SegmentLog.ts`
- Modify: `packages/replica/src/EventLog.ts` (add `flush`), `packages/replica/src/Writer.ts`
  (call `log.flush` at the end of every public command, inside its lock),
  `packages/replica/test/EventLogContract.ts` (run against SegmentLog too)
- Test: `packages/replica/test/SegmentLog.test.ts`

**Interfaces:**
- Consumes: Tasks 1–4.
- Produces: `EventLogShape.flush: Effect<void, LogError>` (memory: no-op);
  `class LogError` (`Schema.TaggedError`, `reason: Schema.String`);
  `SegmentLog.layer(options: {seqFile?: string}): Layer<EventLog | Ingest | Trust, LogError, SegmentStore | OwnDevice | Digest>`
  (no `seqFile`: seq kept in memory, for tests and `Replica.make`)
  where `OwnDevice` is a `Context.Service` holding `{keys: DeviceKeys, vaultPub: VaultPublic}`;
  the layer builds `Trust` from the local store (`raw/*/enrol.json`, `raw/<own>/keys/*.age`);
  Writer commands' error types gain `LogError` (from `flush`);
  `SegmentLog.ingest(segment: Uint8Array, sidecar: Sidecar): Effect<"added" | "present", IngestError>`
  exposed on a `Ingest` service the layer also provides;
  `class IngestError` (`Schema.TaggedError`, `device: Schema.String`, `key: Schema.String`,
  `reason: Schema.Literals(["Unenrolled", "Seal", "Frame", "Event", "Author"])`).

Behaviour:
- `append` of an own event adds it to the in-memory index and a pending
  list; `flush` seals pending events into one frame, one segment, signs it
  with the device key, and `put`s the segment then the sidecar into the
  local store under `segmentKey`/`sidecarKey`, then clears pending.
  A failed flush fails the command; pending events stay and the next
  flush seals them.
- seq: `seqFile` (e.g. `<data>/state/seq.json`) `{next}`; reserve (write `next+1`, fsync) before
  sealing; when missing or behind, start at
  `max(floor(now_ms / 1000), 1 + highest own seq in the store)`.
- Opening loads every key in the local store (own and others'), in key
  order: verify via `ingest`, append each event to the index. An own
  segment whose sidecar is missing (crash between the two puts) is
  re-signed from the segment bytes and its sidecar written.
- `ingest`: the device must be `Trust.enrolled` (`"Unenrolled"`), the
  sidecar must verify (`"Seal"`), every frame decrypt with
  `Trust.epochIdentities` (`"Frame"`) and decode (`"Event"`), and every
  event's `header.replica` must equal `sidecar.device_id` (`"Author"`).
  All-or-nothing per segment. A verified remote segment is also `put`
  into the local store unchanged (same keys).

- [ ] **Step 1: Write the failing tests:**
  - the EventLog contract passes against `SegmentLog` over `SegmentStore.dir`;
  - write three commands, reopen the log from the same dir: the same events
    and heads; the store holds three `.seg` + three `.sig.json`;
  - crash simulation: delete the newest `.sig.json` and `seq.json`, reopen:
    sidecar restored, events intact, the next command's seq is greater
    than every seq in the store;
  - clock at `0` (TestClock) after segments sealed at a real seq: the next
    seq is still greater and the key does not exist yet;
  - `ingest` of a segment whose second event has another `header.replica`
    → `IngestError` `"Author"`, index unchanged;
  - a store directory scan after writes contains no event's `PROP_WHY` text
    (quick check; full check in Task 7).
- [ ] **Step 2: Run** `nix develop -c bun test packages/replica`, expect FAIL.
- [ ] **Step 3: Implement** `flush` on both layers, the writer's flush call,
  and `SegmentLog`.
- [ ] **Step 4: Run** all tests and typecheck, expect PASS (K0 tests unchanged).
- [ ] **Step 5: Commit** `replica: event log on disk as signed encrypted segments`.

### Task 6: Sync through a remote `SegmentStore`

**Files:**
- Create: `packages/replica/src/Sync.ts`
- Modify: `packages/replica/src/Replica.ts`, `packages/replica/src/Transport.ts`
  (replaced: `Transport` becomes `Remote`, a tagged `SegmentStore`; the memory
  layer keeps `MemoryTransport.partition/heal` by filtering `list` per group),
  `packages/replica/test/simulation.test.ts`, `scripts/demo.ts`
- Test: `packages/replica/test/Sync.test.ts`

**Interfaces:**
- Consumes: Task 5's `Ingest`, `SegmentStore`.
- Produces: `class Remote extends Context.Service<Remote, SegmentStore["Service"]>()("kb/Remote")`
  with `Remote.memory()`, `Remote.fromStore(layer)`;
  `Replica.sync: Effect<SyncReport, StoreError>` where
  `SyncReport = {uploaded: number, downloaded: number, rejected: ReadonlyArray<IngestError>}`;
  `Replica.make(id): Effect<Replica, never, Scope | Remote | TestVault | Digest>` (K0's
  call shape: `SegmentLog` over `SegmentStore.memory()`, device enrolled by
  `TestVault`, so the simulation exercises sealing and verification) and
  `Replica.open(options: {dataDir: string, local: Layer<SegmentStore>, remote: Layer<Remote>}): Effect<Replica, LogError | KeyError, Scope | Digest>`
  (keys from `<dataDir>/device/`, vault public key from `<dataDir>/config.json`, seq in `<dataDir>/state/seq.json`).

Sync, in order: upload every own key in the local store that the remote
lacks (`raw/<own>/` listed both sides; `put` `"exists"` counts as done),
including `enrol.json` and `keys/*`; list the remote `raw/`; for each
other device's prefix, fetch `enrol.json` into `Trust.addEnrolment` first;
then every `.seg` key not in the local store, with its `.sig.json`, goes
to `ingest`. An `IngestError` is collected into `rejected` and the
segment skipped (never retried in the same sync, retried next sync);
a `StoreError` fails the sync. No relay: own keys only are uploaded.

- [ ] **Step 1: Write the failing tests:**
  - the K0 simulation suite passes over `Replica.make` (partitions,
    heals, convergence) and now also asserts equal log id sets, and
    `shareableView` equal to `shareableView(referenceProject(union))`;
  - two dir-backed replicas through `Remote.fromStore(SegmentStore.dir(tmp))`
    converge; the remote holds keys under `raw/<a>/` and `raw/<b>/` only,
    each written by its owner (no key under `raw/a/` has a sidecar
    `device_id` of `b`);
  - a third, unenrolled device's segment in the remote is reported in
    `rejected` with `"Unenrolled"` and its events are absent;
  - a second sync with nothing new reports `{uploaded: 0, downloaded: 0}`.
- [ ] **Step 2: Run**, expect FAIL.
- [ ] **Step 3: Implement** `Sync.ts` and rewire `Replica`; update
  `scripts/demo.ts` to the new API (output unchanged).
- [ ] **Step 4: Run** all tests, typecheck, `nix develop -c bun run demo`, expect PASS and `converged: true`.
- [ ] **Step 5: Commit** `replica: sync segments through a remote store, no relay`.

### Task 7: System tests: no plaintext, tampering, S3

**Files:**
- Test: `packages/replica/test/system.test.ts`

**Interfaces:** consumes everything above; produces none.

- [ ] **Step 1: Write the tests:**
  - **No plaintext:** two replicas on temp dirs, remote `SegmentStore.s3With`
    FakeS3. Write objects whose names, "why" values, type names and a
    property name each contain a distinct marker (`MARK-<n>-kb`), sync both
    ways. Scan every byte of every file under both state dirs (excluding the
    `device/` key directory) and every FakeS3 object for every marker, as
    UTF-8 and as UTF-16LE: none found. Also assert sidecars carry `tz: "UTC"`
    and `bucket_id: "kb"`.
  - **Tampering:** flip one byte in a remote `.seg`; the next sync on the
    other replica reports one `"Seal"` rejection and still ingests the
    sender's other segments.
  - **Forgery (Review Focus 4):** device A signs a segment carrying an event
    authored as B; B's and C's sync report `"Author"`; graphs exclude it.
  - **Fail closed survives disk:** a segment holding an unknown-kind event
    syncs, and the receiver's shareable view is empty (FORMAT §4.7) until
    that event is removed from the test fixture.
- [ ] **Step 2: Run** `nix develop -c bun test packages/replica/test/system.test.ts`.
  These exercise finished code: expect PASS; a failure is a bug in Tasks 1–6,
  fixed in this task with its own commit.
- [ ] **Step 3: Commit** `replica: system tests for plaintext, tampering and forgery`.

### Task 8: The `kb` CLI

**Files:**
- Create: `packages/cli/…` (`src/main.ts`, `src/Config.ts`, `src/Lock.ts`, `src/commands/*.ts`)
- Modify: `package.json` (`"bin": {"kb": "packages/cli/src/main.ts"}`, script `kb`)
- Test: `packages/cli/test/cli.test.ts`

**Interfaces:**
- Consumes: `Replica.open`, keys, store layers.
- Produces: commands (argument parsing by hand or `effect/unstable/cli` if
  it is in effect 4.1.5; pick one and use it throughout):
  - `kb vault init <file>`: writes `vault.json` (`0600`), prints its public part;
  - `kb init [--data <dir>] --vault-pub <json>`: mints `device_id` (random UUID v4),
    generates device keys under `<data>/device/`, writes `<data>/config.json`
    `{device_id, vault_pub, remote}` and prints the enrolment request;
  - `kb enrol --vault <file> [--data <dir>]`: signs this device's enrolment,
    creates epoch 1 if `<data>`'s store has none (else unwraps the current one
    with the vault identity), writes `raw/<device>/enrol.json`,
    `raw/<device>/keys/<epoch>.age` and `raw/<device>/keys/<epoch>.vault.age`
    into the local store;
  - `kb remote set dir <path>` | `kb remote set s3 <bucket> <region>`
    (credentials from `AWS_ACCESS_KEY_ID`/`AWS_SECRET_ACCESS_KEY`/`AWS_SESSION_TOKEN`, never stored);
  - `kb add <type-name> <name> [--url <u>] [--why <text>]` (type by name;
    Bootstrap names `item`, `question`, `project`, `highlight`; an unknown
    name fails, `kb type add <name>` defines one);
  - `kb show [--shareable] [--json]`; `kb sync`; `kb watch` (sync every 5 s,
    doubling to 60 s while nothing changes, back to 5 s after a local
    command or a download; SIGTERM finishes the current sync and exits);
  - `kb policy <device-id> <bucket>`: prints the IAM policy JSON (put/get
    `raw/<device-id>/*`, get `raw/*`, list the bucket with prefix `raw/`).
- Data dir default `$XDG_DATA_HOME/kb` (else `~/.local/share/kb`);
  `<data>/lock`: created with `O_EXCL`, holding the pid; a lock whose pid is
  not alive is stale and taken over; a live one makes one-shot commands
  wait up to 10 s then fail with `kb: data directory in use by pid <n>`.
  `kb watch` releases the lock between syncs so one-shot commands run.

- [ ] **Step 1: Write the failing tests** (spawn `bun packages/cli/src/main.ts`
  with a temp `--data` and a `dir` remote):
  - vault init → init → enrol → `add item "Sample talk" --why "MARK-why"` →
    `show --json` lists the item with its why; `show --shareable --json` has no `MARK-why`;
  - two data dirs enrolled by the same vault, both `remote set dir` to one
    temp dir: `add` on one, `sync` on both, `show` on the other lists it;
  - **lock (Review Focus 5):** a held lock with a live pid makes `add` fail
    after the wait with the message above; a lock with a dead pid is taken over;
  - `policy` output parses as JSON and names only `raw/<id>/*` for writes.
- [ ] **Step 2: Run** `nix develop -c bun test packages/cli`, expect FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run** all tests and typecheck, expect PASS.
- [ ] **Step 5: Commit** `cli: kb vault/init/enrol/add/show/sync/watch`.

### Task 9: Nix package and the owner's setup

**Files:**
- Create: `nix/package.nix` (bun2nix, as attn's), `bun.nix` (generated), `docs/k1-setup.md`
- Modify: `flake.nix` (`packages.kb`, `packages.default`, devShell gains `age`, `awscli2`), `README.md`

- [ ] **Step 1:** Package `kb` as attn's `nix/package.nix` does (bun2nix
  from `bun.lock`), wrapping `packages/cli/src/main.ts`.
- [ ] **Step 2: Run** `nix build .#kb && ./result/bin/kb --help`, expect usage text.
- [ ] **Step 3: Write `docs/k1-setup.md`**: the owner's paste-ready steps
  (fish shell; bash script for multi-line logic): `kb vault init`, move
  `vault.json` into KeePassXC and delete the file, `kb init`, `kb enrol`,
  bucket creation and `kb policy` with the aws CLI (Object Lock not
  required), `kb remote set s3`, a first `kb sync`, and a `systemd --user`
  unit for `kb watch` (credentials from an env file the agent user cannot read).
- [ ] **Step 4: Run** `nix develop -c bun test && nix develop -c bun run typecheck && nix fmt -- --check .`, expect PASS.
- [ ] **Step 5: Commit** `nix: kb package and owner setup guide`.
