# Knowledge core, plan 4 (K2b): a second device

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A second device can join kb's log and be put out of it again,
with the vault file used on one desktop only: the vault states which
epochs exist, an epoch's keys reach each device as wrapped copies in the
store, a device is enrolled by another one, and what a revoked device
writes afterwards is set aside by every replica alike.

**Architecture:** Three vault-signed records (the enrolment as built, an
epoch manifest, a revocation) and one pure module that says what stands
among them. Everything else asks it two questions: may this device adopt
this key (only the one its epoch's manifest names), and does this
segment count (not past its device's revocation). Keys travel as age
files under the publisher's own prefix and become a device's own by
being copied into its `keys/`, so opening a store stays what it was in
K2a. The operations (first device, enrol another, join, revoke) are
functions over two stores in `@kb/replica`; the CLI parses, locks and
prints.

**Tech Stack:** Bun 1.3, TypeScript (strict), Effect 4.1.5,
`age-encryption` 0.3.1, `bun:test`. No new dependency.

**Spec:** `docs/plans/2026-12-06-knowledge-core-k2-revision.md` (nixconf;
"the revision" below): §0 item 5, §4.4, §5.3, §5.4, §5.6, §6 (the rows
"Vault file on every device" and "Device-signed vault copies"), §7
(K2b), §8. `docs/plans/2026-11-28-knowledge-core-design.md`: §6 "For
K2", §7. `docs/plans/2026-12-07-knowledge-core-plan-3-k2a.md`: "What K2a
leaves ready" and correction 4. In kb: `spec/FORMAT.md` (normative; this
plan revises §7 and §8), `docs/k0-rulings.md`, `docs/k1-rulings.md`,
`docs/k2a-rulings.md` (its Deferred list). Written against kb main
e01f0c1 (379 tests pass there).

## Decisions in this plan (Claude's calls, flagged for the user)

Cited in code as `K2b-Dn`. The revision's own D1–D5 are the user's and
are not repeated; none is changed here. Each: what, why, what it costs
if wrong.

Records
1. **One construction for everything the vault signs, and the two new
   records carry `kind`.** ES256 over SHA-256 of the canonical JSON of
   the record's fields, as the enrolment already is. One key now signs
   three kinds of statement; with `kind` in the signed bytes, telling
   them apart never depends on no two having the same field names. The
   enrolment's five fields are K1's and stay as they are. Cost: one
   field per record.
2. **A manifest states an epoch's two recipients and nothing else**: no
   member list, no pointer to the previous one, no time. One manifest
   stands per epoch number; of two with one number, the one whose
   `segment_recipient` is the smaller string. Two can exist only if the
   vault file created one number on two desktops that had not synced; a
   device then keeps the keys it adopted first, the two camps cannot
   read each other's segments of that epoch, and the next epoch heals
   everything written after it. `kb revoke` refuses when the remote
   holds an epoch this device lacks, which is the guard. Cost: that
   fork, if the guard is raced.
3. **A revocation is `{device_id, last_seq}`, and the highest `last_seq`
   stands.** `-1` means nothing of the device counts. Signing a higher
   one is how quarantined segments are accepted (design §6, "accept or
   discard"); nothing lowers it, and no clock is involved. Cost: a cut
   chosen too late cannot be moved earlier; what it let in is undone by
   ordinary writes.
4. **Records are store files under the prefix of the device where the
   vault signed them** (`epochs/<n>.json`, `revoked/<device>/<last_seq>.json`),
   mirrored into each reader's local store under the same key once they
   verify. Where a record lies only helps to find it; a record must
   still say what its key says.

Keys
5. **A wrap is `raw/<publisher>/wraps/<device>/<n>[.private].age`, and
   adopting it is copying it into the device's own `keys/`.** A device
   adopts both tiers of an epoch or neither, and only when each unwraps
   to the recipient the epoch's standing manifest names. So the check
   runs once, at the one place a key comes in from outside, and open
   reads own copies exactly as in K2a.
6. **Own copies are not checked again at open.** They are this device's
   own writing, a K2a store has no manifest to check against, and the
   losing side of a fork (decision 2) must still open.
7. **Vault copies stay, without their sidecar; K1-R20 is retired.** The
   archive must outlive every device, so each epoch is still wrapped to
   the vault; the manifest authenticates that copy as it does any wrap,
   and no code reads or writes a `.sig.json` beside one any more. Epoch
   1 of a K2a log gets its manifest from an enrolled device's own copies
   the first time the vault file is used there. Cost: until that is
   done, a K2a log whose only device is lost is rebuilt from the vault
   with the K2a `kb`, not this one (correction 3).
8. **A device writes under the highest epoch whose segment key it
   holds, and seals to that epoch's private key, never an older one.**
   `PrivateKeys` takes one entry per held epoch; an entry may hold only
   the private recipient, from the manifest, and then seals without
   being able to open (what plan 3 left ready, and the locked phone's
   write path). K2a-D16 narrows: a write that must seal fails only on a
   device that knows no private recipient for its epoch.
9. **What a sync pass learns takes effect in that pass, with one
   exception.** `Trust` and `PrivateKeys` grow while open, so a rotation
   reaches a device in one pass. Events already indexed from a segment
   that a newly learned revocation quarantines stay in that open replica
   until it is next opened: the index is append-only, and every `kb`
   command opens afresh (`kb watch`: every pass). Cost: a long-lived
   replica (K3's service, the phone) must reload when a pass stores a
   revocation; K2b gives it the pure rule to reload by.

Enrolment
10. **`kb enrol --vault` means "the vault file is here", with a source
    and a target.** `--new-epoch`: the first device of an empty log.
    Bare: this device, every epoch taken from the vault copies (the path
    that rebuilds a log when no device is left, and a second desktop's
    if the owner prefers). `--request <json>`: another device, from this
    device's own copies; it prints the bundle. On an enrolled device the
    bare form only signs missing manifests.
11. **The bundle is `{enrolment, vault_pub, remote}`, `kb join` pins
    from it, and `kb init` no longer takes `--vault-pub`.** A device is
    pinned to a vault when it is enrolled: by the vault file on the
    device that holds it, by the bundle everywhere else. Otherwise a
    joining desktop would pin twice and the phone once. Cost: K1's
    guide and the fresh-log guide change one line each; a pinned data
    directory is unaffected.
12. **Keys travel through the store, never in the bundle.** A rotation
    has to reach a device that way in any case, so there is one path.
    Cost: `kb join` needs the remote, and the enrolling device must have
    synced first.
13. **The enrolling device keeps the enrolment it signed in its own
    store**, at the key the new device will publish it under, so its own
    next epoch is wrapped for the new device even before that device has
    ever synced (correction 1).
14. **`kb enrol` and `kb join` refuse while the newest epoch's keys for
    the device are not there**; older epochs are adopted as found. A
    device never starts life writing under a superseded epoch.
15. **Running `kb enrol --request` again is the repair** for a device
    that missed an epoch, and for a lost bundle: wraps already published
    are left, missing ones added, a fresh bundle printed.

Revocation
16. **`kb revoke <device> --vault <file> [--last-seq <n>]`.** The cut
    defaults to the device's newest segment in this device's store. The
    first revocation of a device creates the next epoch for the
    remaining devices; raising one writes the record only. Puts go in
    the order manifest, vault copies, wraps, own copies, revocation, so
    a crash leaves a state the same command completes (a manifest nobody
    holds keys for is inert).
17. **Quarantine is decided from a segment's key (device, seq), before
    anything is fetched.** A quarantined segment is never downloaded;
    one already stored is skipped at open; `SyncReport.quarantined`
    lists what the remote holds.
18. **A device that has learned of its own revocation refuses to seal a
    segment that would not count**, and says so. It still opens, reads
    and syncs.

Gaps and surface
19. **The seal policy's meta shortcut holds only on a property
    definition** (K2a's Deferred item).
20. **Tiers are given by wraps, writing by enrolment.** An enrolled
    device is a writer and gets both tiers. A segment-tier replica
    (revision §5.2, plan 3 correction 4) is a wrap recipient that is
    never enrolled, so nothing it signs is accepted: read-only by
    construction. K2b builds none; naming such a recipient is a
    vault-signed record of its own, added when an agent host wants one.
21. **The first device needs an empty log**: `--new-epoch` refuses when
    the remote or the local store holds any key under `raw/`. Simpler
    than K1-R19's search for an authenticated epoch, and stricter.
22. **The operations are functions over stores in `@kb/replica`; the
    CLI parses, locks, reads config and prints.** That is what lets the
    revision's tests run in one process.
23. **Not built:** a `kb devices` listing (the guide reads the store's
    directory names), a rotation without a revocation, a way to look
    inside quarantined segments, restoring a device's own segments from
    the remote. Say so if one is wanted now.

## Corrections to the revision

Found while planning. None changes a decision the user took.

1. **§5.4, a device enrolled just before an epoch it is not known to.**
   The creator wraps for the devices it knows; a device enrolled by
   proxy is unknown to everyone until it has joined and synced. Decision
   13 covers the usual case (one desktop holds the vault file), decision
   14 turns the rest into a refusal at `kb join`, decision 15 repairs
   it. Two desktops using the vault file within one sync window can
   still leave a joined device without an epoch; it then rejects the
   others' new segments (`Frame`) until decision 15 is run.
2. **§5.4, §7: "quarantined alike everywhere" needs events to leave a
   fold.** A replica that ingested a device's segments and then learns a
   cut below them must stop counting them. The rule is applied wherever
   a segment enters (open, ingest, sync); decision 9 says what an open
   replica does meanwhile.
3. **§6, "superseded for new epochs".** Epoch 1 of a K2a log has no
   manifest, and a second device can check nothing without one. It is
   issued from an enrolled device's own copies, which retires K1-R20
   outright (decision 7) at the cost stated there. If D4's fresh log has
   not been started yet, starting it with K2b's `kb` avoids the question:
   its first epoch has a manifest.
4. **§5.4 says nothing of two manifests with one number, or of several
   revocations of one device.** Decisions 2 and 3.
5. **§5.4, "the pinned vault public key ... over a local channel".**
   Then `--vault-pub` at `kb init` is a second, earlier pin on desktops
   only. Decision 11.
6. **§5.2 and plan 3 correction 4 reach further than agent hosts.** A
   stolen, locked phone holds the segment key and can sign (its device
   key needs no unlock, §5.5). Until it is revoked it can lift a level,
   and what the owner then writes to those registers on other devices is
   planned in the clear and readable with the key the thief holds. The
   revocation ends it: the new epoch takes the key away, the cut drops
   the lifting writes, `reseal` seals what was written meanwhile.
   Nothing in K2b; for K2d, the phone's gate should ask for the second
   unlock before a write that lifts a level.
7. **§5.6, the purge list grows.** An epoch's private identity is now
   wrapped once per device by its creator, again by each enrolling
   device, to the vault, and copied into every holder's own `keys/`.
   Erasure must remove all of those. A note for when erasure is built.
8. **§5.4, "revocation ... a new epoch for the rest" does not make the
   past unreadable.** A revoked device keeps every key it held, so
   everything written before the new epoch, sealed values included.
   That is §5.6's erasure, not revocation; the guide says so.

## What K2b leaves ready

- **K2c.** The trust decisions are one file of pure functions over
  decoded records (`TrustState.ts`: what stands, `counts`, `members`,
  `adoptable`), with no crypto and no I/O; a signature check is a
  separate effect over a record's fields. The quarantine rule reads a
  segment's device and seq, never its events. Manifest, revocation,
  request and bundle are laid out by TypeScript only. Sync is three
  phases of calls on two stores and the two key ports.
- **K2d.** The request and the bundle are final; the carrier (a QR code
  or a file) is the shell's. `spec/vectors/keys/` gains a manifest and a
  revocation that verify against `vault.pub`, and the manifest names the
  recipients of the committed `epoch.age` and `sealed/identity.txt`, so
  the Kotlin shell can run the adoption check end to end. A wrap is the
  age file `epoch.age` already pins. `PrivateKeys` seals from a
  recipient alone, and `add` is where an unlock hands over an identity.
  Adoption needs the device's age identity (one unlock per new epoch,
  revision §5.5) and is retried every pass, so the phone can leave it
  to the next unlock. Correction 6 is input to the gate's design.
- **Later.** A reader record for segment-tier replicas (decision 20).
  Erasure: `reseal` moves values to the current epoch (K2a); correction
  7 lists what to destroy.

## Global Constraints

- Repo `~/work/personal/kb` (private, origin on GitHub), branch `k2b`
  from `main`. Commit per task; finish with `agent-push` and
  `gh pr create --base main` (the user merges).
- Tools run via `nix develop -c bun …`. `nix develop -c bun test` and
  `nix develop -c bun run typecheck` pass at the end of every task; so
  does `nix develop -c bun run vectors && git diff --exit-code spec/` in
  every task that touches `scripts/vectors.ts`.
- **FORMAT.md first.** In every task that adds or changes a rule: edit
  the section, then the tests, then the code.
- **The event format does not change.** FORMAT §1–§6 are untouched: no
  event kind, no value variant, header `v: 1`, frames and segment
  sidecars as they are. `git diff main -- spec/vectors/*.json
  spec/vectors/segment spec/vectors/sealed` stays empty.
- **An enrolment's signed bytes do not change**:
  `spec/vectors/keys/{enrolment.ok.json,enrolment.bad.json,epoch.age}`
  stay byte-identical and still pass their tests unedited.
- **A K2a store stays a valid store.** Tests that seed one the K2a way
  (`TestVault.enrolDevice`, `makeInitDataDir`, `putDevice`,
  `TestReplica.make`: an enrolment and own copies, no manifest) pass
  with no edit beyond the ones a task names.
- **`packages/keys/src/TrustState.ts` is pure**: it imports types and
  nothing that computes (no `effect/crypto`, no `age-encryption`, no
  `node:`), and its functions take records already verified.
- `@kb/model` and `@kb/fold` never import `@kb/keys` or `age-encryption`.
- A wrap is one age encryption of an identity string to one X25519
  recipient: no zstd, no armor (FORMAT §7 "Wrapping").
- No dependency is added: `bun.lock` and `bun.nix` do not change.
- Decisions made while building go into `docs/k2b-rulings.md` as
  `K2b-Rn` (what, why, cost if wrong); code cites `K2b-Dn` / `K2b-Rn`.
- No real data, keys or hostnames in the repo; test strings are
  invented; test keys live only under `spec/vectors/`.
- Never run against the owner's data directory, bucket or vault file.
  Tests use temp directories, memory stores and FakeS3. The owner's
  steps are written (Task 14), never run.
- Tasks 1, 3, 4 and 7–11 decide what is trusted or sealed: their
  reviews check the diff against FORMAT §7 and §8 line by line.

## Review Focus

1. **The upgrade.** A K2a data directory (an enrolment, epoch 1's own
   copies, K1-R20 vault copies, no manifest) reads, writes and syncs
   with K2b unchanged; the first use of the vault file there signs epoch
   1's manifest and changes nothing else; a second device then joins →
   tests in Tasks 7, 9, 10 and 12.
2. **Enrol, then rotate, then join.** A device enrolled by proxy that
   has not joined yet, a revocation on the same desktop in between: it
   joins afterwards, holds both epochs and reads what was written under
   the new one → test in Task 11.
3. **A revocation that arrives late.** A replica ingested a device's
   segments and then learns a cut below them: after it is reopened its
   view equals that of a replica that learned the cut first; the
   segments are still in its store and listed as quarantined; raising
   the cut brings their events back on both → tests in Tasks 7, 11, 13.
4. **Files in any order.** A remote that shows a new epoch's manifest
   without its wraps, or the wraps without the manifest (an interrupted
   upload, a Syncthing folder): every device keeps working under the
   epoch it holds and adopts once both are there → tests in Task 8.
5. **The revoked device, back online.** Its `kb add` fails with one
   line saying it was revoked and writes nothing; `kb show` works; its
   `kb sync` does not crash → tests in Tasks 7 and 12.

---

## File structure

```
kb/
  spec/FORMAT.md             §7: vault-signed records · the epoch manifest · what stands · wraps,
                             creating an epoch, adopting · enrolment by proxy · revocation · Trust ·
                             PrivateKeys · the policy's meta rule · "Vault copies are signed" retired
                             §8: store keys, sync, the data directory
  spec/vectors/keys/         + manifest.ok.json, revocation.ok.json
  docs/k2b-rulings.md        K2b-Dn (this plan's decisions), K2b-Rn (while building)         (new)
  docs/k2b-devices.md        the owner's guide: after upgrading, a second device, revoking   (new)
  packages/keys/src/
    Signed.ts        the one vault signature                                               (new)
    Manifest.ts      EpochManifest                                                         (new)
    Revocation.ts    Revocation                                                            (new)
    TrustState.ts    what stands; counts, members, adoptable (pure)                        (new)
    Wraps.ts         wrapsFor, createEpoch, adoptWrap                                      (new)
    Bundle.ts        EnrolRequest, Bundle, RemoteSettings                                  (new)
    Enrolment.ts     over Signed; encode, decode
    Epoch.ts         wrapKey, vaultCopyKey
    PrivateKeys.ts   one entry per epoch; a recipient is enough to seal; add
    Trust.ts         over TrustState; addManifest, addRevocation, adopt, state
    VaultCopy.ts     removed (K1-R20 retired)
  packages/replica/src/
    TrustStore.ts    trust records as store files                                          (new)
    Adopt.ts         adoptEpochs                                                           (new)
    Devices.ts       enrolFirst, signMissingManifests, enrolSelf, enrolOther, join, revoke (new)
    SegmentLogOpen.ts, SegmentLog.ts   records at open; quarantine; a revoked device
    Sync.ts          records, own wraps, segments; SyncReport.quarantined
    SealPolicy.ts    the meta shortcut narrowed
    Replica.ts, testing.ts, index.ts
  packages/cli/src/
    commands/{init,enrol}.ts, commands/{join,revoke}.ts (new),
    Config.ts, Session.ts, CliError.ts, main.ts
  scripts/vectors.ts
```

---

### Task 1: The seal policy's meta shortcut, on a property definition only

**Files:**
- Create: `docs/k2b-rulings.md` (a header in `docs/k2a-rulings.md`'s
  form, then this plan's twenty-three decisions as `K2b-D1`…`K2b-D23`,
  one line each: what, why, cost)
- Modify: `spec/FORMAT.md` (§7 "Sealed values", the writer-policy
  paragraph), `packages/replica/src/SealPolicy.ts`,
  `docs/k2a-rulings.md` (Deferred: the meta-shortcut item is done,
  citing `K2b-D19`)
- Test: `packages/replica/test/SealPolicy.test.ts`, `packages/replica/test/Writer.test.ts`

**Interfaces:**
- Produces: `mustSeal(state: State, candidate: RawEvent): boolean`, same
  signature. It answers `false` without reading the level only when the
  candidate's raw `property` is `PROP_VALUE_KIND` or
  `PROP_DEFAULT_SENSITIVITY` **and** its subject, in the projection of
  the state with the candidate added, is an object whose type is
  `TYPE_PROPERTY`; otherwise it is `privateAfter`. `privateAfter` does
  not change.

- [ ] **Step 1: FORMAT.** In the policy paragraph, replace "The two meta
  properties the fold reads, `PROP_VALUE_KIND` and
  `PROP_DEFAULT_SENSITIVITY`, are never sealed." by: "A value of
  `PROP_VALUE_KIND` or `PROP_DEFAULT_SENSITIVITY` written on a property
  definition (an object of type `TYPE_PROPERTY`) is never sealed: the
  fold and the writer read those two there and nowhere else. On any
  other subject they are judged like any property (K2b-D19)."
- [ ] **Step 2: Write the failing tests**
  - `SealPolicy.test.ts` `"a meta property off a definition is judged
    like any other"`, with `kind = {t:"select", v:"text"}` and
    `shareable = {t:"select", v:"shareable"}`:
    `judge(set(OF_USER_TYPE, PROP_VALUE_KIND, kind))` → `true`;
    `judge(set(OF_USER_TYPE, PROP_DEFAULT_SENSITIVITY, shareable))` →
    `true`; `judge(set(USER_TYPE, PROP_VALUE_KIND, kind))` → `true` (a
    type definition is not a property definition);
    `judge(set(ITEM, PROP_VALUE_KIND, kind))` → `false` (a shareable
    register); and with the undecodable event of the file's third test
    in the state, `judge(set(ITEM, PROP_VALUE_KIND, kind), unknown)` →
    `true`. The three existing meta tests stay as they are.
  - `Writer.test.ts` `"a meta property on a private object is written
    sealed"`: `defineType("Venue")`, `create` an object of it,
    `set(object, PROP_VALUE_KIND, {t:"select", v:"text"})` → that
    object's logged `PropertySet` has `value.t` `"sealed"`. The existing
    `"define"` test passes unedited.
- [ ] **Step 3: Run** `nix develop -c bun test packages/replica/test/SealPolicy.test.ts packages/replica/test/Writer.test.ts`
  → FAIL (four `true`s are `false`; the value is logged in the clear).
- [ ] **Step 4: Implement.** One projection serves both answers.
- [ ] **Step 5: Run** `nix develop -c bun test && nix develop -c bun run typecheck` → PASS.
- [ ] **Step 6: Commit** `replica: the meta shortcut holds only on a property definition (K2b-D19)`.

### Task 2: What the vault signs: one construction, the manifest, the revocation

**Files:**
- Create: `packages/keys/src/{Signed,Manifest,Revocation}.ts`,
  `packages/keys/test/Records.test.ts`,
  `spec/vectors/keys/{manifest.ok.json,revocation.ok.json}` (generated)
- Modify: `spec/FORMAT.md` (§7: a new "Vault-signed records" after "The
  vault key"; "Enrolment" points to it; new "Epoch manifest" and
  "Revocation" with the record shapes only; "Vector files"; §8 key
  table: two rows), `packages/keys/src/{Enrolment,index}.ts`,
  `scripts/vectors.ts`
- Test: also `packages/keys/test/Vectors.test.ts`

**Interfaces:**
- Produces, in `@kb/keys`:
  - `signFields(fields: Json, vault: VaultKey): Effect<string>`: the
    base64 P1363 signature over `SHA-256(canonicalBytes(fields))`.
    `verifyFields(fields: Json, sig: string, vaultPub: VaultPublic):
    Effect<void, KeyError>`: `"Signature"` for anything that does not
    verify. `signEnrolment` / `verifyEnrolment` keep their signatures
    and are built on these.
  - `EpochManifest`: `Schema.Struct` of `format_version: 1`, `kind:
    "epoch"`, `epoch` (integer ≥ 1), `segment_recipient`,
    `private_recipient` (the enrolment's age-recipient pattern), `alg:
    "ES256"`, `sig`; it does not decode when the two recipients are
    equal. `type ManifestRecord = Omit<EpochManifest, "alg" | "sig">`.
    `signManifest(record: ManifestRecord, vault: VaultKey):
    Effect<EpochManifest>`; `verifyManifest(m: EpochManifest, vaultPub:
    VaultPublic): Effect<void, KeyError>`;
    `manifestKey(device: ReplicaId, epoch: number): string` =
    `raw/<device>/epochs/<epoch>.json`.
  - `Revocation`: `format_version: 1`, `kind: "revocation"`,
    `device_id: ReplicaId`, `last_seq` (integer ≥ −1), `alg`, `sig`.
    `type RevocationRecord`, `signRevocation`, `verifyRevocation` alike;
    `revocationKey(device: ReplicaId, revoked: ReplicaId, lastSeq:
    number): string` = `raw/<device>/revoked/<revoked>/<lastSeq>.json`.
  - For each of the three records, `encodeX(record): Uint8Array` (the
    bytes kb stores: `JSON.stringify` of the fields in schema order, no
    whitespace, no trailing newline) and `decodeX(bytes: Uint8Array):
    Option<X>` (strict UTF-8, JSON, the schema; `None` otherwise):
    `encodeEnrolment`, `decodeEnrolment`, `encodeManifest`,
    `decodeManifest`, `encodeRevocation`, `decodeRevocation`.

Rules (normative in §7):
- A vault-signed record is a JSON object: its fields, then `alg:
  "ES256"` and `sig`. `message = SHA-256(UTF-8(canonical JSON of the
  fields))`, signed and verified by §6's ES256 rules. Verifying rebuilds
  the message from the record's own fields.
- The signed fields of a manifest are `epoch, format_version, kind,
  private_recipient, segment_recipient`; of a revocation `device_id,
  format_version, kind, last_seq`. For device `d-1` cut after segment 7
  the canonical JSON is exactly
  `{"device_id":"d-1","format_version":1,"kind":"revocation","last_seq":7}`.
- The enrolment's five signed fields do not change.

- [ ] **Step 1: FORMAT** as above; what a manifest and a revocation
  *mean* is Tasks 3 and 7.
- [ ] **Step 2: Write the failing tests**
  - `Records.test.ts`:
    - `"a manifest the vault signed verifies; a changed field does
      not"`: epoch 2 with two generated recipients verifies against the
      vault's public key; with `epoch: 3`, with the two recipients
      swapped, and against another vault's key it fails `KeyError`
      `"Signature"`.
    - `"the signed message is the canonical fields"`:
      `verifyFields({segment_recipient, private_recipient, kind:
      "epoch", format_version: 1, epoch: 2}, manifest.sig, vaultPub)`
      succeeds (keys given out of order on purpose); the same without
      `kind` fails.
    - `"a record never verifies as another kind"`: an enrolment's `sig`
      over a revocation's fields for the same device fails, and the
      reverse.
    - `"the two tiers are never one key"`: a manifest JSON whose
      recipients are equal does not decode.
    - `"revocation"`: signs and verifies; `last_seq: -1` decodes, `-2`
      and `1.5` do not; a changed `last_seq` fails `"Signature"`.
    - `"keys"`: `manifestKey("d-1", 2)` is `raw/d-1/epochs/2.json`;
      `revocationKey("d-1", "d-2", -1)` is `raw/d-1/revoked/d-2/-1.json`.
    - `"stored bytes"`: `decodeManifest(encodeManifest(m))` is `m`; the
      encoded text starts `{"format_version":1,"kind":"epoch","epoch":2,`
      and ends `"alg":"ES256","sig":"…"}`; `decodeManifest` is `None`
      for `not json`, for `[0xff]` and for an enrolment's bytes; the
      same round trip for a revocation and an enrolment.
  - `Vectors.test.ts`:
    - `"manifest.ok.json names the vectors' own keys"`: it decodes with
      `epoch` 1, verifies against `vault.pub`, its `segment_recipient`
      is the recipient of `epoch.age` unwrapped with
      `epoch-identity.txt`, its `private_recipient` the recipient of
      `sealed/identity.txt`.
    - `"revocation.ok.json"`: `device_id` `"d-1"`, `last_seq` `7` (the
      seq of `segment/ok.seg`), verifies against `vault.pub`.
    - The existing enrolment and epoch vector tests pass unedited.
- [ ] **Step 3: Run** `nix develop -c bun test packages/keys` → FAIL.
- [ ] **Step 4: Implement.** In `scripts/vectors.ts` the two new files
  are kept verify-and-keep on their own (rewritten only when missing or
  no longer verifying with the fields above), after the K1 set, which
  must not be regenerated because of them; the manifest needs
  `sealed/identity.txt`, so its load-or-create moves above `keysMain`.
- [ ] **Step 5: Run** all tests, typecheck, `nix develop -c bun run
  vectors` twice (the second leaves `spec/` untouched), `git diff main
  --stat -- spec/vectors` shows the two new files only → PASS.
- [ ] **Step 6: Commit** `keys: one vault signature; the epoch manifest and the revocation record`.

### Task 3: `TrustState`: what stands

**Files:**
- Create: `packages/keys/src/TrustState.ts`, `packages/keys/test/TrustState.test.ts`
- Modify: `spec/FORMAT.md` (§7: a new "What stands" after "Revocation"),
  `packages/keys/src/index.ts`

**Interfaces:**
- Consumes: `Enrolment`, `EpochManifest`, `Revocation`, `Tier`.
- Produces:
  ```ts
  export interface TrustState {
    readonly enrolments: ReadonlyMap<ReplicaId, Enrolment>;
    readonly manifests: ReadonlyMap<number, EpochManifest>;
    readonly revocations: ReadonlyMap<ReplicaId, Revocation>;
  }
  export const TrustState: {
    readonly empty: TrustState;
    readonly addEnrolment: (state: TrustState, e: Enrolment) => TrustState;
    readonly addManifest: (state: TrustState, m: EpochManifest) => TrustState;
    readonly addRevocation: (state: TrustState, r: Revocation) => TrustState;
    readonly counts: (state: TrustState, device: ReplicaId, seq: number) => boolean;
    readonly members: (state: TrustState) => ReadonlyArray<Enrolment>;
    readonly currentEpoch: (state: TrustState) => number | undefined;
    readonly adoptable: (state: TrustState, epoch: number, tier: Tier, recipient: string) => boolean;
  };
  ```

Rules (normative in §7 "What stands"; every input is a record that
verified against the pinned vault key):
- **Enrolment**: per device, the one with the latest `enrolled_at`; an
  equal or earlier one changes nothing (K1-R8, unchanged).
- **Manifest**: one per epoch number; of two with one number, the one
  whose `segment_recipient` is the smaller string (by UTF-16 code unit,
  §1's order). The current epoch is the highest number.
- **Revocation**: per device, the one with the highest `last_seq`.
- **`counts(device, seq)`**: true when the device has no revocation, or
  `seq <= last_seq`. A revoked device stays enrolled: its signing key
  still verifies the segments that count.
- **`members`**: the devices with an enrolment and no revocation, by
  `device_id` ascending.
- **`adoptable(epoch, tier, recipient)`**: the standing manifest of
  `epoch` exists and names `recipient` for `tier`.

- [ ] **Step 1: FORMAT** "What stands" as above, with decision 2's
  sentence on two manifests of one number and its guard.
- [ ] **Step 2: Write the failing tests** (records built as plain typed
  objects with `sig: ""`: nothing here verifies)
  - `"a later enrolment replaces an earlier one, never the reverse"`.
  - `"one manifest per number"`: two for epoch 2 with segment recipients
    `"age1aaa"` and `"age1bbb"`: the first stands, added in either
    order; one for epoch 3 leaves epoch 2's alone.
  - `"the highest last_seq stands"`: 10 then 14, and 14 then 10, give
    14; `-1` then 3 gives 3.
  - `"counts"`: no revocation → `true` for seq 0 and
    `Number.MAX_SAFE_INTEGER`; `last_seq: 10` → 10 `true`, 11 `false`;
    `last_seq: -1` → 0 `false`; another device is unaffected.
  - `"members"`: enrolments of `d-3`, `d-1`, `d-2` and a revocation of
    `d-2` → `d-1`, `d-3`, in that order.
  - `"currentEpoch"`: `undefined` when empty; `10` among 1, 10, 9.
  - `"adoptable"`: with epoch 2's manifest: `(2, "segment",
    segment_recipient)` and `(2, "private", private_recipient)` are
    `true`; `(2, "private", segment_recipient)`, `(3, "segment",
    segment_recipient)` and anything on `TrustState.empty` are `false`.
  - `"the order of adding does not matter"`: three manifests (two share
    a number) and three revocations (two share a device), added in all
    six orders each, give equal maps.
- [ ] **Step 3: Run** `nix develop -c bun test packages/keys/test/TrustState.test.ts` → FAIL (no module).
- [ ] **Step 4: Implement.** Check the file's imports against the
  Global Constraint.
- [ ] **Step 5: Run** all tests and typecheck → PASS.
- [ ] **Step 6: Commit** `keys: TrustState, the standing rules as pure functions`.

### Task 4: Wraps: an epoch's keys as files, and the adoption check

**Files:**
- Create: `packages/keys/src/Wraps.ts`, `packages/keys/test/Wraps.test.ts`
- Modify: `spec/FORMAT.md` (§7 "Epoch keys and wrapping": wraps for
  other devices, creating an epoch, adopting, who is given which tier;
  §8 key table: the `wraps/` rows),
  `packages/keys/src/{Epoch,VaultCopy,index}.ts` (`vaultCopyKey` moves
  to `Epoch.ts`; `VaultCopy.ts` imports it from there until Task 12
  removes that file)

**Interfaces:**
- Consumes: Tasks 2 and 3; `Epoch.generate`, `wrapEpoch`, `unwrapEpoch`,
  `ownCopyKey`, `vaultCopyKey`.
- Produces, in `@kb/keys`:
  - `wrapKey(publisher: ReplicaId, device: ReplicaId, epoch: number,
    tier: Tier): string` = `raw/<publisher>/wraps/<device>/<epoch>.age`
    or `…/<epoch>.private.age` (in `Epoch.ts`).
  - `interface EpochPair { readonly segment: EpochKey; readonly private:
    EpochKey }` (one epoch's two keys);
    `interface Holder { readonly device_id: ReplicaId; readonly
    age_recipient: string }` (an `Enrolment` and a `DeviceKeys` are
    both one); `type StoreFile = readonly [key: string, bytes: Uint8Array]`.
  - `wrapsFor(publisher: ReplicaId, to: Holder, pairs:
    ReadonlyArray<EpochPair>): Effect<ReadonlyArray<StoreFile>,
    KeyError>`: per pair, the private wrap then the segment wrap.
  - `createEpoch(input: { readonly epoch: number; readonly vault:
    VaultKey; readonly creator: Holder; readonly members:
    ReadonlyArray<Holder> }): Effect<{ readonly manifest: EpochManifest;
    readonly pair: EpochPair; readonly files: ReadonlyArray<StoreFile>
    }, KeyError>`.
  - `adoptWrap(state: TrustState, epoch: number, tier: Tier, bytes:
    Uint8Array, identity: string): Effect<Option<EpochKey>>`: `Some`
    when `identity` opens `bytes` to an identity whose recipient
    `TrustState.adoptable` accepts; `None` for anything else, never a
    failure.

Rules (normative in §7):
- **Creating an epoch** needs the vault key: two fresh X25519
  identities, never derived from each other; its manifest; then every
  copy. `createEpoch` returns them in put order:
  `raw/<c>/epochs/<n>.json`, `raw/<c>/keys/<n>.vault.age`,
  `raw/<c>/keys/<n>.private.vault.age`, then for each member other than
  the creator by `device_id` ascending
  `raw/<c>/wraps/<m>/<n>.private.age` and `raw/<c>/wraps/<m>/<n>.age`,
  then the creator's own `raw/<c>/keys/<n>.private.age` and, last,
  `raw/<c>/keys/<n>.age`. The manifest is first so that a number is
  spent before anything depends on it; the own segment copy is last
  because holding it is holding the epoch.
- **Wraps for other devices** are published by whoever holds an epoch's
  identities: its creator, for every member; a device enrolling another,
  for every epoch it holds.
- **Adopting.** A device takes an identity from outside only from a
  wrap that its own age identity opens to an identity whose recipient is
  the one the epoch's standing manifest names for that tier. It adopts
  an epoch's two tiers together or not at all, by storing the two wraps'
  bytes as its own copies, private first, then segment. A wrap that
  fails any step is ignored. A vault copy is checked the same way with
  the vault's identity.
- **An own copy is not checked again** (K2b-D6). A device holds an epoch
  when it has that epoch's own segment copy.
- **Tiers are given by wraps, writing by enrolment** (K2b-D20). An
  enrolled device is given both tiers of every epoch. A holder of the
  segment tier alone is never enrolled, so no segment it signs is
  accepted; kb creates no such holder yet.

- [ ] **Step 1: FORMAT** as above.
- [ ] **Step 2: Write the failing tests**
  - `"wrapKey"`: `("d-1", "d-2", 2, "segment")` is
    `raw/d-1/wraps/d-2/2.age`; `"private"` gives `…/2.private.age`.
  - `"createEpoch: the files, in put order"`: creator `d-1`, members
    `d-3`, `d-2`, `d-1`, epoch 2 → the keys are exactly
    `raw/d-1/epochs/2.json`, `raw/d-1/keys/2.vault.age`,
    `raw/d-1/keys/2.private.vault.age`,
    `raw/d-1/wraps/d-2/2.private.age`, `raw/d-1/wraps/d-2/2.age`,
    `raw/d-1/wraps/d-3/2.private.age`, `raw/d-1/wraps/d-3/2.age`,
    `raw/d-1/keys/2.private.age`, `raw/d-1/keys/2.age`.
  - `"createEpoch: every copy opens to the manifest's keys"`: the first
    file decodes to the returned manifest, which verifies against the
    vault's public key; under `TrustState.addManifest(empty, manifest)`
    each member's two wraps are `adoptWrap`ped with that member's
    identity, the two vault copies with the vault's, the creator's own
    copies with the creator's; `pair`'s recipients are the manifest's
    and differ from each other.
  - `"adoptWrap refuses what the manifest does not name"`: a wrap of a
    fresh identity under the genuine key name; the segment wrap offered
    as `"private"`; epoch 2's wrap offered as epoch 3 beside a manifest
    for 3; no manifest at all; the bytes of `hello`; another device's
    wrap: each is `None`, none fails.
  - `"wrapsFor"`: two pairs for `d-2` → four files,
    `raw/d-1/wraps/d-2/1.private.age`, `…/1.age`, `…/2.private.age`,
    `…/2.age`, each unwrapping with `d-2`'s identity to its pair's key.
- [ ] **Step 3: Run** `nix develop -c bun test packages/keys/test/Wraps.test.ts` → FAIL.
- [ ] **Step 4: Implement.**
- [ ] **Step 5: Run** all tests and typecheck → PASS.
- [ ] **Step 6: Commit** `keys: wraps for other devices, creating an epoch, the adoption check`.

### Task 5: `PrivateKeys` by epoch: a recipient is enough to seal

**Files:**
- Modify: `spec/FORMAT.md` (§7 "Sealed values": the `PrivateKeys`
  paragraph), `packages/keys/src/{PrivateKeys,index}.ts`,
  `packages/replica/src/SegmentLogOpen.ts` (the call site)
- Test: `packages/keys/test/PrivateKeys.test.ts`

**Interfaces:**
- Produces:
  - `interface PrivateEpoch { readonly epoch: number; readonly
    identity?: string; readonly recipient?: string }`.
  - `PrivateKeys.fromIdentities(epochs: ReadonlyArray<PrivateEpoch>):
    Effect<Shape, KeyError>` (an existing caller's `{epoch, identity}`
    entries still fit).
  - `PrivateKeys.make(input: { readonly own: DeviceKeys; readonly
    epochs: ReadonlyArray<{ readonly epoch: number; readonly wrapped?:
    Uint8Array; readonly recipient?: string }> }): Effect<Shape,
    KeyError>`: `wrapped` is the device's own `<n>.private.age`,
    `recipient` the standing manifest's `private_recipient`.
  - `PrivateKeysShape` gains `readonly add: (key: EpochKey) =>
    Effect<void, KeyError>`.

Rules (normative in the `PrivateKeys` paragraph):
- The caller lists one entry per epoch whose segment key the device
  holds. An entry with an identity takes its recipient from it; a
  `recipient` given beside it is ignored.
- `current` is `e<n>` for the highest epoch listed, and `Locked` when
  nothing is listed or that epoch has neither an identity nor a
  recipient: it never falls back to an older epoch (K2b-D8).
- `seal(key, …)` needs that key's recipient, `open(key, …)` its
  identity; each is `Locked` without it. `Corrupt` as before.
- `add(key)` adds or replaces the entry of `key.epoch`; `KeyError`
  `"Invalid"` for an identity that is not X25519 (K2a-R7).

- [ ] **Step 1: FORMAT** as above; K2a-D16's sentence becomes "a device
  that knows no private recipient for its epoch".
- [ ] **Step 2: Write the failing tests**
  - `"a recipient is enough to seal, not to open"`:
    `fromIdentities([{epoch: 2, recipient}])` → `current` `"e2"`; what
    `seal("e2", bytes)` returns opens to `bytes` with a `PrivateKeys`
    that holds the identity; `open("e2", …)` here fails `Locked`.
  - `"current never falls back to an older epoch"`: `[{epoch: 1,
    identity}, {epoch: 2}]` → `current` fails `Locked`; `seal("e2", …)`
    fails `Locked`; `open("e1", …)` still works.
  - `"an identity outranks a given recipient"`: `[{epoch: 1, identity:
    a, recipient: recipientOf(b)}]` → what `seal("e1", …)` returns opens
    with `a`.
  - `"add makes a new epoch current"`: after `add(epoch2)`, `current` is
    `"e2"` and `open("e2", …)` works; `add` of a non-X25519 identity
    fails `"Invalid"`.
  - `"make unwraps the private copies"` and its two neighbours pass
    `epochs: [{epoch, wrapped}]` in place of `wrapped: [...]`; their
    assertions do not change. The other existing tests pass unedited.
- [ ] **Step 3: Run** `nix develop -c bun test packages/keys/test/PrivateKeys.test.ts` → FAIL.
- [ ] **Step 4: Implement.** In `SegmentLogOpen.ts`, `loadKeys` passes
  one entry per own segment copy, with that epoch's private copy as
  `wrapped` when the store has it (Task 7 adds `recipient`); a private
  copy of an epoch with no segment copy is not passed.
- [ ] **Step 5: Run** all tests and typecheck → PASS.
- [ ] **Step 6: Commit** `keys: PrivateKeys by epoch; a recipient is enough to seal`.

### Task 6: `Trust` over `TrustState`

**Files:**
- Modify: `spec/FORMAT.md` (§7 `Trust`), `packages/keys/src/{Trust,index}.ts`,
  `packages/replica/src/{SegmentLogOpen,Sync}.ts` (call sites)
- Test: `packages/keys/test/Trust.test.ts`, `packages/replica/test/Sync.test.ts`
  (its stub `Trust`)

**Interfaces:**
- Consumes: Tasks 2 and 3.
- Produces:
  - `TrustInput` gains `readonly manifests: ReadonlyArray<EpochManifest>`
    and `readonly revocations: ReadonlyArray<Revocation>` (both
    required).
  - `TrustShape`: `enrolled`, `epochIdentities`, `epochRecipient` as in
    K1, now reading what the service holds at the time of the call;
    `addEnrolment(e): Effect<boolean, KeyError>`; `addManifest(m):
    Effect<boolean>`; `addRevocation(r): Effect<boolean>`; `state:
    Effect<TrustState>`; `adopt(key: EpochKey): Effect<void>`.

Rules:
- Each `add…` verifies its record against the pinned vault key and, if
  it verifies, folds it into the state by Task 3's rules. It answers
  whether the record verified, standing or not; one that does not is
  dropped as before. `addEnrolment` still fails with `KeyError` for a
  verified enrolment whose signing key does not import.
- `Trust.make` seeds the state from its three lists the same way, then
  unwraps the own copies as in K1 (an empty list is still `"Missing"`, a
  copy that does not unwrap still `"Decrypt"`).
- `adopt(key)` adds a segment key this device now holds. It checks
  nothing: `Adopt.ts` (Task 8) is its one caller and has checked.
  `epochRecipient` is the recipient of the highest epoch held.

- [ ] **Step 1: FORMAT** `Trust` as above.
- [ ] **Step 2: Write the failing tests** (`Trust.test.ts`; `setup()`'s
  input gains `manifests: []`, `revocations: []`, the only edit to the
  five existing tests)
  - `"records that do not verify are dropped"`: a manifest and a
    revocation signed by another vault → both `add…` answer `false`,
    `state` holds neither; signed by the pinned vault → `true`, and
    `state.manifests.get(2)` and `state.revocations.get(device)` are
    the records.
  - `"make seeds the state"`: an input with one enrolment, one manifest
    and one revocation → `state` holds the three.
  - `"addEnrolment answers whether it verified"`: `true` for the
    device's enrolment, also when given a second time; `false` for one
    signed by another vault.
  - `"adopt makes a new epoch the one written to"`: after
    `adopt(Epoch.generate(2))`, `epochRecipient` is its recipient and
    `epochIdentities` is epoch 1's then epoch 2's.
- [ ] **Step 3: Run** `nix develop -c bun test packages/keys/test/Trust.test.ts` → FAIL.
- [ ] **Step 4: Implement.** `SegmentLogOpen.ts` passes `manifests: []`
  and `revocations: []` (Task 7 replaces the two empty lists);
  `Sync.ts`'s `learnEnrolment` drops its own `verifyEnrolment` call and
  keeps the bytes when `addEnrolment` answers `true`; the stub `Trust`
  in `Sync.test.ts` gains the new members (`state:
  Effect.succeed(TrustState.empty)`, the rest dying).
- [ ] **Step 5: Run** all tests and typecheck → PASS.
- [ ] **Step 6: Commit** `keys: Trust holds the verified records and grows while open`.

### Task 7: Open and ingest: the records, quarantine, a revoked device

**Files:**
- Create: `packages/replica/src/TrustStore.ts`, `packages/replica/test/TrustStore.test.ts`
- Modify: `spec/FORMAT.md` (§7 "Revocation": what it does; `Trust`: what
  open reads; §8 "Author and prefix rules"),
  `packages/replica/src/{SegmentLogOpen,SegmentLog}.ts`
- Test: also `packages/replica/test/SegmentLog.test.ts`

**Interfaces:**
- Consumes: Tasks 2, 3, 5, 6.
- Produces:
  - In `TrustStore.ts`:
    ```ts
    export type StoredRecord =
      | { readonly kind: "enrolment"; readonly record: Enrolment }
      | { readonly kind: "epoch"; readonly record: EpochManifest }
      | { readonly kind: "revocation"; readonly record: Revocation };
    export const decodeRecord: (key: string, bytes: Uint8Array) => Option.Option<StoredRecord>;
    export const readRecords: (store: SegmentStoreShape, keys: ReadonlyArray<string>) =>
      Effect.Effect<ReadonlyArray<StoredRecord>, StoreError>;
    export const readTrustState: (store: SegmentStoreShape, vaultPub: VaultPublic) =>
      Effect.Effect<TrustState, StoreError>;
    ```
    `readRecords` returns what decodes among `keys`, unverified;
    `readTrustState` lists `raw/` itself and keeps what verifies.
  - `IngestError.reason` gains `"Revoked"`; `flush` may fail
    `LogError{reason: "revoked"}`.

Rules (normative):
- **A record must say what its key says** (§8): `raw/<d>/enrol.json` is
  an enrolment naming `<d>`; `raw/<d>/epochs/<n>.json` a manifest whose
  `epoch` is `<n>`; `raw/<d>/revoked/<x>/<s>.json` a revocation whose
  `device_id` is `<x>` and `last_seq` `<s>`. `<n>` is a plain decimal
  integer ≥ 1, `<s>` one ≥ −1, no leading zeros. Anything else at such a
  key is no record. `<d>` only says who published it.
- **Open** builds `Trust` from every record in the local store and the
  own segment copies, and `PrivateKeys` from one entry per own segment
  copy: its private copy if the store has one, and the standing
  manifest's `private_recipient` if there is one.
- **Quarantine** (§7 "Revocation"). A segment of device `d` with seq `s`
  counts iff `TrustState.counts(d, s)`. One that does not is
  quarantined by every replica: at open it is skipped (it stays in the
  store, and is not verified); `ingest` refuses it with `"Revoked"`. The
  decision reads the sidecar's `device_id` and `seq`, which the
  signature covers and the key repeats.
- **A device whose next segment would not count seals nothing**: `flush`
  fails `"revoked"` before reserving a seq, and the batch fails. It
  still opens and reads.
- A higher `last_seq` makes segments count again; a replica applies it
  when it next opens (K2b-D9).

- [ ] **Step 1: FORMAT** as above.
- [ ] **Step 2: Write the failing tests**
  - `TrustStore.test.ts`:
    - `"a record must say what its key says"`: `Some` for the three
      genuine keys; `None` for an enrolment of `d-2` at
      `raw/d-1/enrol.json`, a manifest of epoch 2 at
      `raw/d-1/epochs/3.json` and at `raw/d-1/epochs/02.json`, a
      revocation of `d-2` after 7 at `raw/d-1/revoked/d-2/8.json` and at
      `raw/d-1/revoked/d-3/7.json`, anything at
      `raw/d-1/revoked/d-2/-2.json`, the bytes of `not json`, and a
      segment key.
    - `"readTrustState keeps what verifies"`: a memory store holding an
      enrolment, a manifest and a revocation signed by the vault, and
      one of each signed by another vault → the state holds the first
      three only.
  - `SegmentLog.test.ts`:
    - `"open reads the manifests and revocations in the store"`: a
      manifest for epoch 1 naming the TestVault's two recipients under
      another device's prefix, and a revocation of `d-x` → `Trust.state`
      holds both.
    - `"a device without its private copy seals with the manifest's
      recipient"`: the store seeded with the segment copy only, plus
      that manifest → `PrivateKeys.current` is `"e1"`, `seal` works,
      `open` fails `Locked`. The existing `"a store without a private
      copy opens locked"` (no manifest) passes unedited.
    - `"a quarantined stored segment is skipped at open"` (Review Focus
      3): two segments of another device, seq 5 and 6, ingested; reopen
      with a revocation `last_seq: 5` in the store → the log holds seq
      5's events only and both `.seg` files are still there; reopen with
      a second revocation `last_seq: 6` beside it → both segments'
      events.
    - `"ingest refuses a segment that does not count"`: with that first
      revocation, `ingest` of seq 6 fails `IngestError` `"Revoked"`;
      nothing is stored or indexed.
    - `"a revoked device seals nothing more"` (Review Focus 5): the own
      device revoked at its newest seq → the open succeeds and the log
      holds what it held; `writer.create(TYPE_ITEM)` fails `LogError`
      `"revoked"`; no `.seg` is added and the seq file is unchanged;
      with `last_seq: Number.MAX_SAFE_INTEGER` the same write succeeds.
    - `"a revoked device's own late segments are skipped at open"`: own
      segments 5 and 6, a revocation `last_seq: 5` → the log holds seq
      5's events.
    - Review Focus 1: every existing test of this file, seeded the K2a
      way, passes unedited.
- [ ] **Step 3: Run** `nix develop -c bun test packages/replica/test/TrustStore.test.ts packages/replica/test/SegmentLog.test.ts` → FAIL.
- [ ] **Step 4: Implement.** `loadKeys` reads through `readRecords`
  (its own enrolment loop goes); `loadStore` skips by key before
  fetching a segment.
- [ ] **Step 5: Run** all tests and typecheck → PASS.
- [ ] **Step 6: Commit** `replica: open reads the trust records; quarantine at open and ingest; a revoked device stops writing`.

### Task 8: Sync: records, then this device's wraps, then segments

**Files:**
- Create: `packages/replica/src/Adopt.ts`, `packages/replica/test/Adopt.test.ts`
- Modify: `spec/FORMAT.md` (§8 "Sync"), `packages/replica/src/{Sync,Replica,index}.ts`
- Test: also `packages/replica/test/Sync.test.ts`

**Interfaces:**
- Consumes: Tasks 3, 4, 5, 6, 7.
- Produces:
  - `adoptEpochs(input: { readonly own: DeviceKeys; readonly state:
    TrustState; readonly held: ReadonlySet<number>; readonly local:
    SegmentStoreShape; readonly remote: SegmentStoreShape; readonly
    remoteKeys: ReadonlyArray<string> }):
    Effect<ReadonlyArray<EpochPair>, StoreError>`.
  - `SyncInput` is `{ keys: DeviceKeys; local; remote; log; ingest;
    trust; privateKeys: PrivateKeys["Service"] }` (`own` and `vaultPub`
    go: the id is `keys.device_id`, and `Trust` verifies).
  - `SyncReport` gains `readonly quarantined: ReadonlyArray<string>`.

Rules:
- **`adoptEpochs`**: for each standing manifest whose epoch is not in
  `held`, ascending: per tier, the first key in `remoteKeys` (key order)
  of the form `raw/<any>/wraps/<own>/<n>.age` or `…/<n>.private.age`
  whose bytes `adoptWrap` accepts with `own.age_identity`. With both
  tiers found it puts the private wrap's bytes at the own private copy's
  key, then the segment wrap's at the own segment copy's (a key already
  there is left), and returns the pair. An epoch missing either tier is
  left for a later pass.
- **One pass** (§8 "Sync"), in order:
  1. flush;
  2. upload what the remote lacks of the own prefix: `enrol.json`; then
     `epochs/`, `keys/`, `revoked/` and `wraps/` in key order; then the
     rest in key order;
  3. **records**: every key on the remote outside the own prefix that
     has a record's shape and is not in the local store is fetched,
     decoded (`decodeRecord`) and given to `Trust`; its bytes are kept
     in the local store, under the same key, iff it verified. An
     enrolment that verifies and `Trust` still refuses is reported as
     before;
  4. **own wraps**: `adoptEpochs`, `held` being the epochs with an own
     segment copy in the local store; each pair goes to
     `trust.adopt(pair.segment)` and `privateKeys.add(pair.private)`;
  5. **segments**: for each other device's segment on the remote that
     has its sidecar there: one that does not count is added to
     `quarantined` and not fetched; one complete in the local store is
     skipped; any other is fetched and ingested as before.
- Nothing is relayed, and other devices' `keys/` are still never read.

- [ ] **Step 1: FORMAT** §8 "Sync" as above.
- [ ] **Step 2: Write the failing tests**
  - `Adopt.test.ts` (memory stores; the remote filled from
    `createEpoch({epoch: 2, creator: d-1, members: [d-2]})`):
    - `"both tiers become own copies"`: for `d-2` with the manifest in
      `state` → one pair whose recipients are the manifest's; the local
      store holds `raw/d-2/keys/2.private.age` and `raw/d-2/keys/2.age`,
      byte-equal to the two wraps.
    - `"a planted wrap is passed over"`: `raw/aaa/wraps/d-2/2.age`
      wrapping a fresh identity sorts first → the adopted segment key is
      still the manifest's.
    - `"nothing without the manifest, nothing with one tier"` (Review
      Focus 4): the wraps with `TrustState.empty` → `[]`, the local
      store untouched; the manifest with the segment wrap only → `[]`.
    - `"an epoch already held is left alone"`.
  - `Sync.test.ts` (every existing report expectation gains
    `quarantined: []`; no other edit):
    - `"a new epoch reaches a device in one pass"`: A and B as
      `TestReplica.make`, synced; the files of `createEpoch({epoch: 2,
      vault, creator: A, members: [B]})` (B's recipient read from its
      `enrol.json` on the remote) put on the remote; B syncs once, then
      writes an Item with a why and syncs → B's new segment decodes with
      epoch 2's segment identity and with no other; the why's sealed
      `key` is `"e2"`.
    - `"a manifest without its wraps changes nothing; the wraps come
      later"` (Review Focus 4): first only `epochs/2.json` → B's pass
      reports nothing rejected and B's next segment still decodes with
      epoch 1's identity; then the wraps → the next pass adopts, as
      above. The same with the wraps first and the manifest second.
    - `"records before segments, whatever the device order"`: a
      revocation of C with `last_seq: -1` published under A's prefix,
      C's two segments on the remote; a fresh B syncs once →
      `downloaded` counts none of C's, `quarantined` is C's two segment
      keys, and B's local store holds of C only its `enrol.json`.
    - `"a record already stored is not fetched again"`: on a second
      pass a counting remote sees no `get` of any `enrol.json`,
      `epochs/` or `revoked/` key.
    - `"what does not verify is not kept"`: junk bytes at
      `raw/x/epochs/9.json`, a manifest signed by another vault at
      `raw/x/epochs/8.json`, a genuine manifest of epoch 2 at
      `raw/x/epochs/3.json` → after a pass none is in B's local store.
- [ ] **Step 3: Run** `nix develop -c bun test packages/replica/test/Adopt.test.ts packages/replica/test/Sync.test.ts` → FAIL.
- [ ] **Step 4: Implement.** `Replica.assemble` passes the keys and the
  two key ports.
- [ ] **Step 5: Run** all tests (the simulation included), typecheck,
  `nix develop -c bun run demo` (prints `laptop and phone converged:
  true`) → PASS.
- [ ] **Step 6: Commit** `replica: sync learns records, adopts this device's wraps, then reads segments`.

### Task 9: The vault file on this device: the first device, a K2a log's manifest, enrolling itself

**Files:**
- Create: `packages/replica/src/Devices.ts`, `packages/replica/test/Devices.test.ts`
- Modify: `spec/FORMAT.md` (§7: "The first device", "A log from before
  K2b", "This device, from the vault copies"),
  `packages/replica/src/{testing,index}.ts`

**Interfaces:**
- Consumes: Tasks 2–8.
- Produces:
  - ```ts
    export class DeviceError extends Schema.TaggedError<DeviceError>()("DeviceError", {
      reason: Schema.Literals([
        "AlreadyEnrolled", "NotEmpty", "NoEpoch", "NoManifest", "MissingKey", "EpochMismatch",
        "NotEnrolled", "Self", "Revoked", "Conflict", "Bundle", "UnknownDevice", "Behind", "NotRaised",
      ]),
      epoch: Schema.optional(Schema.Number),
      tier: Schema.optional(Schema.Literals(["segment", "private"])),
      device: Schema.optional(Schema.String),
      key: Schema.optional(Schema.String),
    }) {}
    type Failure = DeviceError | StoreError | KeyError;
    export const enrolFirst: (input: {
      readonly vault: VaultKey; readonly keys: DeviceKeys;
      readonly local: SegmentStoreShape; readonly remote?: SegmentStoreShape;
    }) => Effect.Effect<{ readonly epoch: number }, Failure>;
    export const signMissingManifests: (input: {
      readonly vault: VaultKey; readonly keys: DeviceKeys; readonly local: SegmentStoreShape;
    }) => Effect.Effect<ReadonlyArray<number>, Failure>;
    export const enrolSelf: (input: {
      readonly vault: VaultKey; readonly keys: DeviceKeys;
      readonly local: SegmentStoreShape; readonly remote: SegmentStoreShape;
    }) => Effect.Effect<{ readonly epoch: number }, Failure>;
    ```
    Records are verified against the public half of `vault`. An
    enrolment's `enrolled_at` is the `Clock`'s time, ISO with `Z`.
  - In `@kb/replica/testing`:
    ```ts
    export interface TestDevice {
      readonly keys: DeviceKeys;
      readonly local: SegmentStoreShape;
      readonly objects: Map<string, Uint8Array>;
      readonly open: Effect.Effect<Replica, LogError, Scope.Scope | Remote | Digest.Digest>;
    }
    ```
    `TestReplica.device(id)`: fresh keys and an empty store, pinned to
    the `TestVault`. `TestReplica.seeded(id)`: a store as `make` seeds
    it today (a K2a store). `TestReplica.make(id)` is `seeded(id)`
    opened, unchanged for its callers.

Rules (normative in §7):
- **`enrolFirst`**. `AlreadyEnrolled {key}` when the local store has a
  key under `raw/<own>/`; `NotEmpty {key}` when the local store, or the
  remote if given, has any key under `raw/` (K2b-D21). Then it puts the
  files of `createEpoch({epoch: 1, creator: own, members: []})` in
  order and `raw/<own>/enrol.json` last. Returns `{epoch: 1}`.
- **`signMissingManifests`** (K2b-D7). `NotEnrolled` without
  `raw/<own>/enrol.json`. For each epoch the device holds, ascending:
  a standing manifest that names the recipients of its two own copies is
  fine; one that names others is `EpochMismatch {epoch}`; with none, both
  own copies must be there (`MissingKey {epoch, tier}`), and it signs a
  manifest naming their recipients and puts it at `manifestKey(own, n)`.
  Returns the numbers it signed.
- **`enrolSelf`**. On an enrolled device: `signMissingManifests`, and
  the highest epoch held. Otherwise, from the remote: no key under
  `raw/` is `NoEpoch`; no manifest that verifies is `NoManifest`; this
  device's id revoked is `Revoked`. Then, for each standing manifest
  ascending and each tier, the first key `raw/<any>/keys/<n>.vault.age`
  or `…/<n>.private.vault.age` (key order) that `adoptWrap` accepts
  with the vault's age identity. The newest manifest lacking a tier is
  `MissingKey {epoch, tier}` (K2b-D14); an older one lacking either is
  skipped. It wraps each adopted pair to its own recipient and puts, per
  epoch ascending, the own private copy then the own segment copy, and
  `raw/<own>/enrol.json` last. Returns the newest epoch.
- Every put of `enrolFirst` and `signMissingManifests` must create its
  key (`Conflict {key}` otherwise). `enrolSelf` leaves a key that is
  already there, so a run that was cut short is completed by running it
  again.

- [ ] **Step 1: FORMAT** as above.
- [ ] **Step 2: Write the failing tests** (`Devices.test.ts`, run under
  `Remote.memory()`, `TestVault.layer`, `Digest.layerWebCrypto`; A, B, N
  are device ids)
  - `"the first device"`: after `enrolFirst` on `device(A)` the store's
    keys are exactly `raw/<A>/enrol.json`, `raw/<A>/epochs/1.json`,
    `raw/<A>/keys/1.age`, `raw/<A>/keys/1.private.age`,
    `raw/<A>/keys/1.private.vault.age`, `raw/<A>/keys/1.vault.age`; the
    replica opens; a why it writes is logged sealed with key `"e1"` and
    its `view` shows it opened.
  - `"the first device needs an empty log"`: again on A →
    `AlreadyEnrolled`; `device(B)` with a remote holding A's synced
    files → `NotEmpty`; with a remote holding only `raw/x/junk` →
    `NotEmpty`; B's store is empty after each.
  - `"a K2a log gets its manifest from the device's own copies"`
    (Review Focus 1): on `seeded(A)`, `signMissingManifests` → `[1]`;
    the store gained exactly `raw/<A>/epochs/1.json`, which verifies and
    names `vault.epoch.recipient` and `vault.privateEpoch.recipient`;
    again → `[]` and no new key; before and after, the replica opens
    and reads a why it wrote.
  - `"half an epoch gets no manifest"`: `seeded(A)` without
    `keys/1.private.age` → `MissingKey {epoch: 1, tier: "private"}`,
    nothing written.
  - `"a manifest that names other keys"`: a vault-signed manifest of
    epoch 1 with two fresh recipients in the store → `EpochMismatch`.
  - `"enrolSelf on an enrolled device only signs what is missing"`: on
    `seeded(A)` → `{epoch: 1}`, `epochs/1.json` appears and every other
    key's bytes are unchanged; on a K2b first device → `{epoch: 1}` and
    no new key.
  - `"the vault file on a new device: every epoch from the vault
    copies"`: A first, an Item with a why; then the files of
    `createEpoch({epoch: 2, creator: A, members: []})` put into A's
    store, A reopened, a second Item with a why, A syncs.
    `enrolSelf` on `device(N)` → `{epoch: 2}`; N's store holds exactly
    `enrol.json`, `keys/1.age`, `keys/1.private.age`, `keys/2.age`,
    `keys/2.private.age`; N opens, syncs, and its `view` shows both
    whys opened; A syncs and reads an Item N wrote.
  - `"planted vault copies and manifests are passed over"`: under a
    prefix that sorts before A's, the remote also holds `keys/1.vault.age`
    wrapping a fresh identity to the vault's recipient, A's genuine
    `keys/1.vault.age` bytes at `keys/1.private.vault.age`, and
    `epochs/2.json` signed by another vault → `{epoch: 1}`, and N's own
    copies unwrap to the recipients `raw/<A>/epochs/1.json` names.
  - `"the newest epoch's vault copy is missing"`: the remote without
    A's `keys/1.private.vault.age` → `MissingKey {epoch: 1, tier:
    "private"}`; N's store is empty.
  - `"nothing to enrol into"`: an empty remote → `NoEpoch`; a remote
    holding a `seeded` device's synced files → `NoManifest`; a remote
    with a vault-signed revocation of N → `Revoked`.
- [ ] **Step 3: Run** `nix develop -c bun test packages/replica/test/Devices.test.ts` → FAIL.
- [ ] **Step 4: Implement.**
- [ ] **Step 5: Run** all tests and typecheck → PASS.
- [ ] **Step 6: Commit** `replica: the vault file on this device: the first device, a K2a log's manifest, enrolling itself`.

### Task 10: Enrolment by proxy: the request, the bundle, joining

**Files:**
- Create: `packages/keys/src/Bundle.ts`, `packages/keys/test/Bundle.test.ts`
- Modify: `spec/FORMAT.md` (§7 "Enrolment by proxy"),
  `packages/keys/src/index.ts`, `packages/replica/src/{Devices,index}.ts`
- Test: also `packages/replica/test/Devices.test.ts`

**Interfaces:**
- Consumes: Tasks 4, 8, 9.
- Produces, in `@kb/keys`:
  - `EnrolRequest`: `Schema.Struct` of `device_id: ReplicaId`,
    `signing_pub`, `age_recipient` (the enrolment's patterns): what `kb
    init` prints.
  - `RemoteSettings`: `{kind: "dir", path}` | `{kind: "s3", bucket,
    region}`.
  - `Bundle`: `format_version: 1`, `enrolment: Enrolment`, `vault_pub:
    {signing_pub, age_recipient}`, `remote: Schema.optional(RemoteSettings)`.
  - `requestOf(keys: DeviceKeys): Effect<EnrolRequest>`;
    `bundleIsFor(bundle: Bundle, own: EnrolRequest): boolean` (pure: the
    enrolment names `own`'s id, signing key and age recipient).
- Produces, in `@kb/replica`:
  ```ts
  export const enrolOther: (input: {
    readonly vault: VaultKey; readonly keys: DeviceKeys; readonly local: SegmentStoreShape;
    readonly request: EnrolRequest; readonly remote?: RemoteSettings;
  }) => Effect.Effect<Bundle, Failure>;
  export const join: (input: {
    readonly keys: DeviceKeys; readonly bundle: Bundle;
    readonly local: SegmentStoreShape; readonly remote: SegmentStoreShape;
  }) => Effect.Effect<{ readonly epoch: number }, Failure>;
  ```

Rules (normative in §7 "Enrolment by proxy"):
- The **request** is the new device's id and its two public keys. The
  **bundle** is the answer: its enrolment, the vault public key to pin,
  and the remote to use. Neither holds a secret; both travel over a
  channel the owner trusts (a file, later a QR code). The vault key
  never reaches the new device.
- **`enrolOther`**, on the device that holds the vault file:
  1. `NotEnrolled` unless this device's enrolment is in its store and it
     is not revoked; `Self` when the request names this device;
     `Revoked {device}` when the request's id is revoked; `Conflict
     {device}` when that id is enrolled with another signing key or age
     recipient.
  2. `signMissingManifests`; then every epoch it holds, both own copies
     unwrapped.
  3. It signs the enrolment of the request's three fields.
  4. It puts, leaving a key that is already there as it is: the files of
     `wrapsFor(own, request, pairs)`, then the enrolment at
     `raw/<request id>/enrol.json` in its own local store (K2b-D13).
  5. The bundle: that enrolment, the vault's public half, `remote`.
- **`join`**, on the new device (it takes no vault key):
  1. `Bundle` unless `bundleIsFor` and the enrolment verifies against
     `bundle.vault_pub`.
  2. `AlreadyEnrolled {key}` when its store has `raw/<own>/enrol.json`.
  3. From the remote, the records that verify against
     `bundle.vault_pub`: no manifest is `NoEpoch`; this device revoked
     is `Revoked`.
  4. `adoptEpochs` with nothing held; the newest standing manifest's
     epoch not adopted is `MissingKey {epoch}` (K2b-D14).
  5. It puts the bundle's enrolment at `raw/<own>/enrol.json`, last.
     Returns the newest epoch.
- Enrolling one device again is allowed and is the repair (K2b-D15).

- [ ] **Step 1: FORMAT** as above, with the two JSON shapes.
- [ ] **Step 2: Write the failing tests**
  - `Bundle.test.ts`: `"requestOf"` (the three fields of a device's
    keys; an `Enrolment`'s JSON also decodes as an `EnrolRequest`);
    `"bundleIsFor"` (`true` for its own; `false` when the enrolment
    names another id, another signing key, another recipient); `"a
    bundle decodes"` (with and without `remote`; `format_version: 2`
    does not).
  - `Devices.test.ts`:
    - `"a device joins without ever holding the vault key"`: A first,
      an Item with a why; `bundle = enrolOther` on A for
      `requestOf(b.keys)`; A syncs; `join` on `device(B)` → `{epoch:
      1}`; B opens and syncs: its `view` shows A's why opened; B writes
      an Item with a why; A syncs and reads it. B's store holds
      `raw/<B>/enrol.json`, `keys/1.age`, `keys/1.private.age` and no
      key ending `.vault.age`. A comment says that `join`'s input has no
      vault key: that is the proof.
    - `"join before the keys are there, then after"`: before A has
      synced → `NoEpoch`; with A's manifest on the remote and its wraps
      for B withheld → `MissingKey {epoch: 1}`; B's store has no
      `enrol.json` after either; once the wraps are there the same call
      succeeds.
    - `"the bundle is checked"`: a bundle made for C's request →
      `Bundle`; the genuine bundle with its enrolment signed again by
      another vault → `Bundle`; a second `join` after a good one →
      `AlreadyEnrolled`.
    - `"enrolling one device twice"`: the second `enrolOther` returns a
      bundle whose enrolment verifies; A's wraps for B are byte-equal
      to the first run's; `join` with the second bundle works.
    - `"the enrolling device refuses"`: from a device that is not
      enrolled → `NotEnrolled`; its own request → `Self`; B's id with
      other keys once B is known → `Conflict`.
    - `"the enrolling device knows whom it enrolled"`: after
      `enrolOther`, `readTrustState` of A's store has B's enrolment,
      before B exists anywhere else.
    - `"a planted wrap is passed over at join"`: a wrap of a fresh
      identity for B, under a prefix that sorts before A's → B's
      `keys/1.age` still unwraps to the manifest's segment recipient.
    - `"from a K2a log"` (Review Focus 1): `seeded(A)` with a sealed why;
      `enrolOther` leaves `raw/<A>/epochs/1.json` in A's store; A syncs;
      B joins and its `view` opens A's why.
- [ ] **Step 3: Run** `nix develop -c bun test packages/keys/test/Bundle.test.ts packages/replica/test/Devices.test.ts` → FAIL.
- [ ] **Step 4: Implement.**
- [ ] **Step 5: Run** all tests and typecheck → PASS.
- [ ] **Step 6: Commit** `keys, replica: enrolment by proxy: the request, the bundle, joining`.

### Task 11: Revocation and the next epoch

**Files:**
- Modify: `spec/FORMAT.md` (§7 "Revocation": how one is made),
  `packages/replica/src/{Devices,index}.ts`
- Test: `packages/replica/test/Devices.test.ts`

**Interfaces:**
- Consumes: Tasks 3, 4, 7–10.
- Produces:
  ```ts
  export const revoke: (input: {
    readonly vault: VaultKey; readonly keys: DeviceKeys;
    readonly local: SegmentStoreShape; readonly remote: SegmentStoreShape;
    readonly device: ReplicaId; readonly lastSeq?: number;
  }) => Effect.Effect<{ readonly last_seq: number; readonly epoch?: number }, Failure>;
  ```

Rules (normative in §7 "Revocation"):
1. `NotEnrolled` unless this device is enrolled and not revoked; `Self`
   when `device` is this device; `UnknownDevice {device}` when its
   store has no enrolment of it.
2. `signMissingManifests`.
3. `Behind {epoch}` when the remote holds a manifest, verifying against
   the vault's public half, numbered above the highest epoch this
   device holds: an epoch is only ever created on top of all the others
   (K2b-D2).
4. The cut is `lastSeq` when given (an integer ≥ −1), else the highest
   seq among the device's segments that the local store holds with
   their sidecars, `-1` when it holds none.
5. A device already revoked: `NotRaised {device}` unless the cut is
   higher than the standing one; then the new record alone is put, at
   `revocationKey(own, device, cut)`. Returns `{last_seq}`.
6. Otherwise: `createEpoch` with `epoch` one above the highest manifest
   in its store and `members` = `TrustState.members` without `device`;
   its files are put in order, then the revocation (K2b-D16). Returns
   `{last_seq, epoch}`.
Every put must create its key (`Conflict {key}`).

- [ ] **Step 1: FORMAT** as above, and what revocation does not do
  (correction 8).
- [ ] **Step 2: Write the failing tests** (A first; B and C by proxy;
  everyone synced and holding data; "reopened" is a new `open` of the
  same `TestDevice`)
  - `"a rotation reaches every remaining device; the revoked one reads
    nothing written after"`: `revoke({device: C})` on A → `{last_seq:
    <C's newest seq>, epoch: 2}`; A reopened and synced, B synced: B's
    store holds `keys/2.age` and `keys/2.private.age`; B writes an Item
    with a why and syncs; A syncs and its `view` shows it opened. C
    syncs: its store has no key `keys/2…`, its report rejects B's new
    segment (`Frame`), its view lacks the Item. B's new segment decodes
    with epoch 2's segment identity and with neither identity of epoch
    1; the why's sealed `key` is `"e2"`.
  - `"late segments are quarantined alike everywhere"` (Review Focus
    3): after the revocation is signed on A but before B has synced it,
    C writes two more segments and syncs, and B syncs (B's view shows
    C's late Item). Then A syncs, B syncs, both are reopened: their
    `View.toJson` are equal and lack the late Item; both reports'
    `quarantined` are the same two keys; B's store still holds the two
    segments.
  - `"raising the cut accepts them, with no new epoch"`:
    `revoke({device: C, lastSeq: <C's newest seq now>})` → `{last_seq}`
    and no `epoch`; no manifest for epoch 3 appears; after syncs and
    reopens both views show the late Item and `quarantined` is empty.
  - `"revoke refuses"`: an id nobody enrolled → `UnknownDevice`; its
    own id → `Self`; the same or a lower `lastSeq` again → `NotRaised`;
    with a vault-signed manifest of epoch 3 on the remote that A has not
    adopted → `Behind {epoch: 3}`; from a device that is not enrolled →
    `NotEnrolled`.
  - `"the puts of a revocation, in order"`: a recording store sees the
    manifest, the two vault copies, the remaining devices' wraps, the
    own private then segment copy, and the revocation last; C gets no
    wrap.
  - `"enrol, then rotate, then join"` (Review Focus 2): A enrols D by
    proxy; before D joins, A revokes C; A syncs; D joins → `{epoch: 2}`,
    its store holds own copies of epochs 1 and 2, and its `view` shows
    an Item A wrote after the rotation.
  - `"a device that missed an epoch is repaired by enrolling it
    again"`: B's wraps of epoch 2 removed from A's store and the remote
    before B syncs → B's pass rejects A's new segment (`Frame`);
    `enrolOther` for B again on A, A syncs, B syncs → B holds epoch 2
    and reads the Item.
  - `"from a K2a log"`: `seeded(A)` and `seeded(C)`, synced; `revoke`
    on A → A's store has `epochs/1.json` and `epochs/2.json`; `{epoch:
    2}`.
- [ ] **Step 3: Run** `nix develop -c bun test packages/replica/test/Devices.test.ts` → FAIL.
- [ ] **Step 4: Implement.**
- [ ] **Step 5: Run** all tests and typecheck → PASS.
- [ ] **Step 6: Commit** `replica: revocation, the next epoch for the remaining devices`.

### Task 12: The CLI: `init`, `enrol`, `join`, `revoke`

**Files:**
- Create: `packages/cli/src/commands/{join,revoke}.ts`
- Modify: `spec/FORMAT.md` (§7 "Vault copies are signed" becomes a short
  note on what K1 and K2a left in a store; §8 "The desktop data
  directory": `vault_pub` is absent until the device is enrolled),
  `packages/cli/src/commands/{init,enrol}.ts`,
  `packages/cli/src/{Config,Session,CliError,main}.ts`,
  `packages/keys/src/index.ts`, `README.md` (the command list)
- Delete: `packages/keys/src/VaultCopy.ts`,
  `packages/keys/test/VaultCopy.test.ts` (its `"signingPublicKey rejects
  a point that is not on P-256"` moves to `Keys.test.ts`)
- Test: `packages/cli/test/cli.test.ts`

**Interfaces:**
- Consumes: Tasks 9–11.
- Produces:
  ```
  kb init [--data <dir>]
  kb enrol --vault <file> --new-epoch [--data <dir>]
  kb enrol --vault <file> [--data <dir>]
  kb enrol --vault <file> --request <json> [--data <dir>]
  kb join --bundle <json> [--data <dir>]
  kb revoke <device-id> --vault <file> [--last-seq <n>] [--data <dir>]
  ```

Behaviour:
- **`init`** takes no `--vault-pub`; `config.json` holds `device_id`
  only; it prints the request, as before.
- **`Config`**: `vault_pub` is optional; `remote` is `@kb/keys`'
  `RemoteSettings`. **`Session.open`** fails on a config without
  `vault_pub`: `this device is not enrolled yet — run "kb enrol --vault
  <file> --new-epoch" on the first device, or "kb join --bundle <json>"
  with a bundle from an enrolled one`.
- **`enrol`** loads the vault file. A pinned config must name that
  vault (the existing line); an unpinned one is pinned to it before
  anything is put in the store. `--new-epoch` with `--request` is a
  usage error. `--new-epoch` runs `enrolFirst` (with the remote if one
  is configured) and keeps K1-R16's stderr line. Bare runs `enrolSelf`;
  on a device that is not enrolled it needs a configured remote (the
  existing line). Both print `{"device_id":…,"epoch":…}`. `--request`
  runs `enrolOther` with the config's remote and prints the bundle as
  one line of JSON, and on stderr `kb: enrolled <id>; run "kb sync"
  here, then "kb join --bundle …" on that device`.
- **`join`** decodes the bundle. A pinned config must name the bundle's
  vault (`this data directory pins another vault than the bundle's`).
  The remote is the configured one, else the bundle's (a `dir` path
  equal to or inside the data directory is refused as `kb remote set`
  refuses it), else `no remote: the bundle names none — run "kb remote
  set" first`. It writes the config (pin and remote), then runs `join`,
  and prints `{"device_id":…,"epoch":…}`.
- **`revoke`** needs a config pinned to the vault file's vault and a
  configured remote. It prints `{"device_id":<revoked>,"last_seq":…}`,
  with `"epoch":…` when one was created, and on stderr `kb: revoked
  <id> after its segment <n>; created epoch <m>. Run "kb sync" now, and
  delete that device's remote credentials`, or, when raised, `kb:
  <id>'s segments up to <n> count again; run "kb sync"`.
- **`describeError`**: a `LogError` whose reason is `"revoked"` is `this
  device has been revoked: nothing it writes counts any more
  (docs/k2b-devices.md)`; a `DeviceError` by this table.

| `reason` | line after `kb: ` |
|---|---|
| `AlreadyEnrolled` | `this device is already enrolled (<key> exists in the local store)` |
| `NotEmpty` | `a log already exists (<key>); enrol without --new-epoch to join it` |
| `NoEpoch` | `no epoch key on the remote yet — run "kb sync" on an enrolled device first, or pass --new-epoch for the very first device of this vault` |
| `NoManifest` | `this log has no epoch manifest yet (it was last written before K2b) — run "kb enrol --vault <file>" and "kb sync" on a device that holds its keys (docs/k2b-devices.md)` |
| `MissingKey` with a tier | `epoch <n> has no <tier> key on the remote that checks out against its manifest — it may not have arrived yet` |
| `MissingKey` without | `epoch <n>'s keys for this device are not on the remote yet — run "kb sync" on the device that enrolled it, then try again` |
| `EpochMismatch` | `this device's keys for epoch <n> are not the ones its manifest names` |
| `NotEnrolled` | `this device is not enrolled, or has been revoked` |
| `Self` | `<device> is this device` |
| `Revoked` | `<device> has been revoked; enrol it again as a new device (kb init in a fresh data directory)` |
| `Conflict` | `<key or device> already exists with different content` |
| `Bundle` | `this bundle is not for this device, or its enrolment does not verify` |
| `UnknownDevice` | `no enrolled device <device> in this device's store — run "kb sync" first` |
| `Behind` | `the remote holds epoch <n>, which this device has not adopted — run "kb sync" first` |
| `NotRaised` | `<device> is already revoked at this segment or a later one; a revocation can only be raised` |

- [ ] **Step 1: FORMAT** as above. The retired section says what the
  `.vault.age.sig.json` files in a store written by K1 or K2a are, and
  that nothing reads or writes them (K2b-D7).
- [ ] **Step 2: Write the failing tests** (`cli.test.ts`; the helper
  `init(dataDir)` loses its second argument at every call)
  - `"init pins nothing; enrol pins the vault"`: after `init`,
    `config.json` has no `vault_pub` and `kb show` exits 1 with `not
    enrolled yet`; after `enrol --new-epoch` its `vault_pub` is the line
    `kb vault init` printed; `kb enrol --vault <another vault file>`
    exits 1 with `is not the vault this data directory pins`; `kb init
    --vault-pub x` exits 1 with `unknown flag --vault-pub`.
  - `"--new-epoch writes both tiers"`: the files are exactly
    `enrol.json`, `epochs/1.json`, `keys/1.age`, `keys/1.private.age`,
    `keys/1.private.vault.age`, `keys/1.vault.age`.
  - `"a second data directory joins by bundle; the vault file never
    goes near it"`: A: `init`, `remote set`, `enrol --new-epoch`, `add
    item 'From A' --why MARK-from-A`, `sync`. B: `init` (its stdout is
    the request). A: `enrol --vault F --request <request>` (stdout is
    the bundle), `sync`. B: `join --bundle <bundle>` with no remote
    configured → `{"device_id": <B>, "epoch": 1}`; `sync`; `show --json`
    contains `MARK-from-A`. B: `add item 'From B'`, `sync`; A: `sync`,
    `show --json` contains `From B`. No file under B's data directory
    ends in `.vault.age`, and no `kb` call of the test names both B's
    data directory and `--vault`.
  - `"join before the enrolling device has synced"`: exit 1, `no epoch
    key on the remote yet`; after A's `sync` the same call exits 0.
  - `"enrol --request twice"`: both exit 0; B joins with the second
    bundle.
  - `"revoke: the others move on, the revoked device is told"` (Review
    Focus 5): A and B as above. `kb revoke <B> --vault F --data A` →
    stdout `{"device_id":<B>,"last_seq":…,"epoch":2}`, stderr contains
    `kb sync`; A: `sync`, `add item 'After' --why MARK-after`, `sync`.
    B: `sync` exits 0 and its JSON has a non-empty `rejected`; `show
    --json` exits 0 without `After`; `add item X` exits 1 with `kb: this
    device has been revoked: nothing it writes counts any more
    (docs/k2b-devices.md)` and adds no `.seg` to B's store.
  - `"revoke --last-seq, then raising it"`: B writes `Late` and syncs
    after A revoked it with `--last-seq` set to B's earlier seq → A's
    `sync` JSON lists one key in `quarantined` and `show` lacks `Late`;
    after `kb revoke <B> --vault F --last-seq <the late seq>` (no
    `epoch` in its stdout) A's next `sync` has `quarantined: []` and
    `show` has `Late`.
  - `"revoke refuses"`: an unknown id → `no enrolled device`; its own
    id → `is this device`; without a remote → the `no remote
    configured` line.
  - `"a K2a data directory"` (Review Focus 1): built by hand in the
    test (device keys saved, `config.json` with `device_id` and
    `vault_pub`, a store holding `enrol.json`, `keys/1.age`,
    `keys/1.private.age`; the vault saved with `VaultKey.save`): `kb add
    item X --why MARK-k2a` and `kb show` work; `kb enrol --vault F`
    exits 0 with `{"device_id":…,"epoch":1}` and `epochs/1.json` is the
    only new file under `store/`; a second directory then joins by
    bundle and its `show --json` contains `MARK-k2a`.
  - `"two data dirs enrolled by the same vault…"` (the vault file on
    both): unchanged but for `init`.
  - `"a directory without a private key"`: with `keys/1.private.age`
    removed, `kb add item Y --why z` now exits 0 and `kb show` prints
    `why: [locked]`; with `epochs/1.json` removed too (a directory from
    before K2a) it exits non-zero with K2a's line and adds nothing, and
    `kb add item Y` succeeds.
  - `kb enrol`'s describe block: `"joining a log whose private key has
    not arrived"` expects `epoch 1 has no private key` (no pointer to
    the fresh-log guide); the three K1-R20 tests (`"planted vault
    copies…"`, `"a genuine segment copy planted under the private
    names…"`, `"a private vault copy holding the segment key…"`) become
    one, `"planted vault copies and manifests are passed over"`: a
    vault copy of a fresh identity and a manifest signed by another
    vault on the remote → B enrols into epoch 1 and reads what A
    writes; A's segment vault copy copied over the removed private one →
    `epoch 1 has no private key`. `"enrolling the same device again…"`
    (with `--new-epoch`) passes unedited; a new `"enrol on an enrolled
    device changes nothing"`: bare, exit 0, every store file
    byte-equal.
  - `"help"`: the usage text lists `kb join` and `kb revoke`.
- [ ] **Step 3: Run** `nix develop -c bun test packages/cli` → FAIL.
- [ ] **Step 4: Implement.** The three library calls are the only place
  `enrol.ts` touches a store; `findEpoch`, the sidecar code and
  `VaultCopy.ts` go.
- [ ] **Step 5: Run** all tests, typecheck, `rg -n "VaultCopySig|signVaultCopy|verifyVaultCopy|vaultCopySigKey" packages scripts`
  (no match) → PASS.
- [ ] **Step 6: Commit** `cli: init pins nothing; enrol by vault file or by request; join; revoke (K1-R20 retired)`.

### Task 13: System tests

**Files:**
- Modify: `packages/replica/test/support.ts` (`makeEmptyDataDir(tmpDir)`:
  device keys saved, `config.json` pinning the vault, an empty store),
  `packages/replica/test/system.test.ts`

**Interfaces:** consumes everything above; produces none.

- [ ] **Step 1: Write the tests** (data directories on disk, opened
  with `Replica.open`; the operations of Tasks 9–11 run over
  `SegmentStore.dir`)
  - `"the vault key never reaches a joined device"`: A first, B by
    proxy over a `dir` remote, both write and sync. No file of B's data
    directory (`device/` included) and no file of the remote contains
    `vault.vault.age_identity`, as UTF-8 or UTF-16LE. Control: the same
    scan finds B's own `age_identity` in B's `device/`.
  - `"a revoked device cannot read what is written after, on disk or
    in S3"`: FakeS3 remote; A, B, C; C revoked on A; A and B sync; B
    adds an Item named `MARK-after-kb` with the why `MARK-why-after-kb`;
    all sync. With every identity C holds (its own copies, unwrapped
    with its age identity) each segment A or B sealed after the
    revocation fails `decodeEventFrame`; control: one sealed before it
    decodes. With epoch 2's identities, read from A's own copies, they
    decode and their JSON contains `MARK-after-kb` and not
    `MARK-why-after-kb`. No file of C's data directory contains either
    marker.
  - `"quarantine is the same on every device, from disk"` (Review Focus
    3): Task 11's late-segments case through data directories: after
    each is opened again, A's and B's `View.toJson` are equal and both
    `sync` reports list the same `quarantined` keys; after the cut is
    raised and both are opened again, both show the late Item.
  - The four existing tests pass unedited.
- [ ] **Step 2: Run** `nix develop -c bun test packages/replica/test/system.test.ts`.
  These exercise finished code: expect PASS; a failure is a bug in
  Tasks 2–11, fixed here with its own commit.
- [ ] **Step 3: Commit** `replica: system tests, a second device and a revocation on disk`.

### Task 14: One revision: FORMAT read-through, rulings, the owner's guide

**Files:**
- Modify: `spec/FORMAT.md`, `docs/k2b-rulings.md`, `docs/k1-rulings.md`,
  `docs/k2a-rulings.md`, `docs/k1-setup.md`, `docs/k2a-fresh-log.md`,
  `README.md`
- Create: `docs/k2b-devices.md`

- [ ] **Step 1: Read FORMAT §7 and §8 top to bottom against the code**
  as one text: every rule this plan added matches `TrustState.ts`,
  `Wraps.ts`, `Devices.ts` and the tests; no sentence still says a
  device unwraps a vault copy to join by itself without the manifest,
  that a vault copy is signed, or that there is one epoch and no
  revocation; §8's key table lists `epochs/`, `revoked/` and `wraps/`
  and marks the `.sig.json` rows as written by K1 and K2a only. Add
  **K2b** to "Revisions": what changed in §7 and §8, that §1–§6 did
  not, and that a K2a replica reading a K2b store ignores the new files
  and cannot join a log by proxy.
- [ ] **Step 2: Write `docs/k2b-devices.md`**, the owner's guide, in
  `docs/k1-setup.md`'s form (fish; multi-line steps as bash scripts
  saved to a named file). Sections, in this order:
  1. What changed: the vault file is used on one desktop, to enrol a
     device and to revoke one; `kb init` takes no vault key.
  2. After upgrading, once, on a device you already use: export the
     vault file, `kb enrol --vault /tmp/kb-vault.json`, `shred -u`, `kb
     sync`; check that `store/raw/<device-id>/epochs/1.json` exists.
     Why: without it no second device can join, and a lost device can
     only be replaced with the K2a `kb`. If the fresh log of
     `k2a-fresh-log.md` has not been started yet, do that guide with
     this `kb` instead and skip this step.
  3. Enrol a second device. On the new one: `kb init`, keep the line it
     prints and its `device_id`. S3 only: its own IAM user and key with
     `k1-setup.md` §4a's script, the credentials file ending up on the
     new device. On the first: `kb enrol --vault … --request '<line>' >
     /tmp/kb-bundle.json`, `shred -u` the vault file, `kb sync`. Move
     the bundle (it holds no secret). On the new one: `kb join --bundle
     (cat /tmp/kb-bundle.json)`, `kb sync`, `kb show`. On the first: `kb
     sync`. With a `dir` remote whose path differs on the new device:
     `kb remote set dir <path>` there before `kb join`.
  4. A device where the vault file is at hand, and replacing a lost
     device: `kb init`, `kb remote set …`, `kb enrol --vault …`, `kb
     sync`; then revoke the lost one.
  5. Revoke a device. `kb sync`; its id (`ls <data>/store/raw/`; your
     own is in `device/device_id`); its segments by date (`ls
     <data>/store/raw/<id>/*/kb/`); `kb revoke <id> --vault …` or with
     `--last-seq <n>`; `shred -u`; `kb sync`; every other device: `kb
     sync`, nothing else. Then its remote credentials: a bash script
     with the IAM calls `k2a-fresh-log.md` §9 already uses (access
     keys, inline policies, the user; it refuses when a managed policy
     is attached), and for a `dir` remote, stop sharing the folder with
     it. What `quarantined` in `kb sync`'s output means, and accepting
     with a higher `--last-seq`.
  6. A device that rejects everything new (`Frame`) after a revocation
     has missed an epoch: on the device that enrolled it, `kb enrol
     --vault … --request (cat <data>/store/raw/<id>/enrol.json)`, `kb
     sync`; then `kb sync` on it.
  7. Things to know: revocation is not erasure (the revoked device
     keeps what it had, sealed values included); revoke from one
     desktop, after `kb sync`; a revoked device is enrolled again as a
     new device; the vault file is the only way back when every device
     is lost.
- [ ] **Step 3: The other documents.** `docs/k1-setup.md`: step 3 is
  `kb init`; step 5's "every later device" points to `k2b-devices.md`;
  the troubleshooting list gains the not-enrolled line.
  `docs/k2a-fresh-log.md`: step 5's `kb init` takes no flag, step 10's
  new vault key is given to `kb enrol`, and a note that a log started
  with K2b's `kb` has its manifest from the first epoch. `README.md`:
  the command list and the links. `docs/k1-rulings.md` "Deferred to K2":
  the manifest and "revocation, quarantine and new epochs" are done
  (K2b); "versioned enrolments" closes (a device whose keys change
  enrols under a new id; a stored record is not fetched again); the
  rest stay. `docs/k2a-rulings.md` "Deferred": the manifest and wraps
  are done; the segment-tier line cites `K2b-D20`. `docs/k2b-rulings.md`:
  every `K2b-Rn` made while building, and a "Deferred" list: reloading
  a long-lived replica when a revocation arrives (K2b-D9); a reader
  record for segment-tier replicas (K2b-D20); the gate asking for the
  second unlock before a write that lifts a level (correction 6, K2d);
  a `kb devices` listing, a look inside quarantined segments, a
  rotation without a revocation and erasure (K2b-D23, correction 7);
  restoring a device's own segments (K1); rebuilding a K2a log that
  never got its manifest (the K2a `kb`).
- [ ] **Step 4: Verify the whole branch.**
  `nix develop -c bun test` → all pass;
  `nix develop -c bun run typecheck` → clean;
  `nix develop -c bun run vectors && git diff --exit-code spec/` → no diff;
  `git diff main --stat -- spec/vectors` → `keys/manifest.ok.json` and `keys/revocation.ok.json` only;
  `nix develop -c bun run demo` → `laptop and phone converged: true`;
  `nix build .#kb && ./result/bin/kb help` → the usage text, with `kb join` and `kb revoke`;
  `git diff main -- bun.lock bun.nix` → empty.
- [ ] **Step 5: Commit** `docs: K2b rulings, FORMAT revision note, the devices guide`,
  then `agent-push` and `gh pr create --base main` with the task list,
  the rulings and the owner's steps in the body. Do not merge. Nothing
  in the guide is run by an agent.
