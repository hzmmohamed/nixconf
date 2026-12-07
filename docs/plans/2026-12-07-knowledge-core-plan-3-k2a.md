# Knowledge core, plan 3 (K2a): the format revision

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** One revision of kb's format, built and tested on the one
desktop: links carry properties (first use: the Bootstrap property
`valid`), a private value is sealed under a second per-epoch key the fold
never needs, three unused parts of the K0 format are cut, and a writer
batch is one atomic segment.

**Architecture:** A value becomes content only: everything the fold needs
to place and level a write is an id in the event's clear fields, and the
fold gains exactly two rules (a register's subject may be a link; a
register with a sealed live write is private). Sealing is the writer's
choice, made per write by a pure function of the state and the candidate
event, and carried out behind one port (`PrivateKeys`: seal, open) whose
identities are a second tier of K1's key files. The writer plans a batch
against a working state and commits it whole.

**Tech Stack:** Bun 1.3, TypeScript (strict), Effect 4.1.5,
`age-encryption` 0.3.1, `bun:test`. No new dependency.

**Spec:** `docs/plans/2026-12-06-knowledge-core-k2-revision.md` (nixconf;
"the revision" below): §0, §2.4–§2.6, §3, §5.1–§5.3, §5.6, §6 (the rows
marked K2a), §7 (K2a), §8 (D2, D3, D4).
`docs/plans/2026-11-28-knowledge-core-design.md`: §5.2–§5.4, §5.11, §6
"For K2", §7. In kb: `spec/FORMAT.md` (normative; this plan revises it),
`docs/k0-rulings.md`, `docs/k1-rulings.md`. Written against kb main
925af00 (291 tests pass there).

## Decisions in this plan (Claude's calls, flagged for the user)

Cited in code as `K2a-Dn`. The revision's own D1–D5 are the user's and are
not repeated. Each: what, why, what it costs if wrong.

Format
1. **`sealed` is a top-level value only.** A `list` holds plain values;
   sealing a list seals it whole. Otherwise "any sealed live write" has to
   look inside values, which is what cutting `ref` removed. Cost: a list
   cannot mix sealed and clear items.
2. **The fold checks a sealed value's shape, not its contents.** `key` and
   `ct` are any strings. A key nobody holds, or a `ct` that is not base64
   or not an age file, is a value nobody can open; it is never an
   undecoded event. A sealed value is private whatever it holds, so
   nothing in it can narrow sharing unseen, and one bad ciphertext should
   not empty the shareable view. Cost: junk can sit in a private register.
3. **The sealed plaintext is the value alone**, as the revision defines
   it, not bound to its object and property. Moving a ciphertext to
   another register cannot widen sharing (sealed is always private), its
   author is the segment's signer, and the only way out of a seal is
   `unseal` (decision 8). Cost: an enrolled device can make the owner's
   screen show one private text under another field.
4. **Lengths are not hidden.** age adds exactly 200 bytes below 64 KiB
   (measured) and does not pad, so a holder of the segment key sees how
   long each sealed value is, beside who wrote it, when, and what it
   replaced. Padding can come later without a format change: an opener
   parses JSON, and JSON ignores trailing whitespace.
5. **`inherit` stays a level.** It is how an override is withdrawn: a live
   `inherit` that covers the earlier writes means "none".
6. **`valid` is `…0026`, kind `date`, values shareable, and K2a checks no
   grammar** (correction 6).
7. **Vector id blocks become explicit numbers**, so retiring a vector
   moves no other vector's ids (FORMAT §5 says so already; the generator
   keys blocks by list position). New: `derived-link-confirmed`,
   `link-property`, `link-property-private`, `object-and-link-id`,
   `sealed-sibling-private`, `sealed-default-not-unanimous`.

Writer
8. **Two guarded rewrites, and only one of them opens a seal.** `reseal`
   only goes clear to sealed (or to the current key). `unseal` (the
   revision's share-by-rewrite) only goes sealed to clear, on one
   register, and only when the fold would then call that register
   shareable; it writes no override (the owner sets the level first with
   `setLevel`). Nothing else ever turns a sealed value into a clear one
   (correction 3).
9. **The seal decision is taken per write, by projecting the state with
   the candidate clear event added.** Exact by construction ("the fold it
   already runs") and no new fold surface. Cost: one more `project` per
   `set`; the levers are the revision's §4.5.
10. **An outdated replica seals everything.** With any undecoded event in
    its state a writer seals every value except the two meta properties:
    the fail-closed rule (R27) applied where a level decides something
    that cannot be taken back.
11. **A batch is atomic.** Its events are planned against a working state
    and appended only if every command succeeds. A capture that cannot be
    sealed must leave no nameless object behind.
12. **`reseal` and `unseal` refuse a conflicted register.** Either would
    pick a winner and drop the rest.
13. **`set` and `clear` report a missing subject as `UnknownObject`**
    (its `object` field holds the subject id). No new error class.

Keys
14. **The private tier rides K1's key files, with the tier in the signed
    bytes**: `keys/<n>.private.age`, `keys/<n>.private.vault.age` and its
    `.sig.json` (correction 5). K2b's manifest replaces both tiers'
    vault copies at once.
15. **`PrivateKeys` is its own port**, not part of `Trust`: `current`,
    `seal`, `open`. It is the seam the phone's second unlock closes.
16. **A device without a private key still opens.** It reads, shows
    sealed values as locked and writes clear values; a write that must
    seal fails. `kb enrol` refuses to join a log whose epoch has no
    private key. That state is a pre-K2a data directory today and a
    locked or segment-tier device later.

Surface and order
17. **No new CLI commands.** The CLI cannot change a level, link, or set
    `valid` today, so `reseal`, `unseal` and link properties are Writer
    commands with tests; their UI is sub-project 2's. `kb show` prints
    the owner's view (sealed values opened); `--shareable` the fold's.
18. **After D4, re-adding is by hand** (`kb show` on the old directory
    beside `kb add`). Say so if a script is wanted.
19. **The batch comes before the writer's sealing** (correction 1).
20. **Only `State.addAll` is made linear** (correction 7).

## Corrections to the revision

Found while planning. None changes a decision the user took.

1. **§7, order.** The revision lists the batch last. Sealing's failure
   mode (a device that cannot seal) is what makes a batch need to be
   atomic, and the seal step sits inside a batch's planning; done in the
   listed order the seal site is written twice. The fold-side order
   (cuts, link properties, sealed rule) is the revision's.
2. **§3 item 4, §5.3: a sealed value inside a list is not ruled out.** It
   has to be, or the sealed rule recurses into values the way R14 did
   (decision 1).
3. **§5.2: the policy is underspecified in three places.** (a) Direction:
   if anything rewrote sealed to clear automatically whenever the fold
   says shareable, any device able to write an override would hold a
   decryption oracle, fired by the owner's next bulk `reseal`. So only an
   explicit `unseal` opens a seal. (b) Undecoded events (decision 10).
   (c) The judgement is per write, so a compound command must write what
   decides a level before what depends on it: `defineProperty` writes its
   default before its name, or a shareable property gets a sealed name.
4. **§5.2, last bullet ("comes free") is overstated.** A replica with the
   segment key alone cannot open what is already sealed. But a
   compromised device that can *write* can lift levels (an override, a
   property's default), and the owner's later writes to those registers
   are then planned in the clear. A segment-tier replica must be
   read-only, or its level-affecting writes not honoured. Not K2 work
   and nothing in the format; recorded so nobody relies on "free".
5. **§3 item 6, §5.3: K1-R20's vault-copy signature covers the device and
   the epoch, not which key was wrapped.** With a second tier under the
   same mechanism, a segment copy replayed under the private name (any
   writer of a `dir` remote can) makes a joining device seal to the
   segment key. The tier goes into the signed bytes (decision 14).
6. **§1 and §3 item 3 ("the writer checks its grammar") against §9 (the
   grammar is decided with K3).** K2a cannot check a grammar that does
   not exist. It reserves the id and stores any `date` string; nothing in
   K2a writes `valid` outside tests. K3 adds the check with its parser.
7. **§6: the log index has the same defect as `State.add`.**
   `EventLog.makeMemory.append` copies its array per event. Measured on
   butternut, Bun, at 10,000 / 40,000 events: `State.addAll` 90 ms /
   1,130 ms; the index 378 ms / 3,371 ms, roughly half of the last
   figure being copies. §7 names only `State.add`, so the index is left
   out of the tasks. It is a three-line change that could join Task 7,
   or ride with the deferred "`kb watch` keeps the replica open".
8. **D4 keeps the vault key.** Then the old device is still enrolled in
   the new log's eyes: if its data directory is ever synced to the new
   bucket, the unsealed log merges in. The runbook destroys the old
   directory and bucket; a new vault key would make a merge impossible
   rather than avoided. The user's call; the plan follows D4 as taken.

## What K2a leaves ready

- **K2b.** `PrivateKeys` already answers `Locked` for a key it lacks;
  the manifest becomes a second source of the private *recipient*, so a
  device without the identity still seals, with no interface change.
  Wraps are named per tier. `reseal` already moves a value sealed to
  another key onto the current one, so rotation and §5.6's purge are a
  loop over registers. Epoch 1 of the fresh log has both tiers wrapped
  to the vault, so a manifest can be issued for it. Sealed key ids are
  `e<n>`; nothing else in the format knows about epochs.
- **K2c.** The seal decision is a pure function of `(State, candidate
  event)`. A write's only effects are the clock, the id hash and
  `PrivateKeys.seal`, each at one call site. A batch already has the
  plan and commit halves the core needs. `Writer.set` takes plain values
  only. The sealed-plaintext codec is pure, in `@kb/model`. The fold
  vectors hold fixed ciphertext strings, so the `qjs` run needs no age.
- **K2d.** `spec/vectors/sealed/` pins the construction for the Kotlin
  age library. The fold's view is the same locked or unlocked; opening
  is a separate pass the shell replaces. Input to the gate: every `set`
  costs two projections, one to validate and one to judge the seal.

## Global Constraints

- Repo `~/work/personal/kb` (private, origin on GitHub), branch `k2a`
  from `main`. Commit per task; finish with `agent-push` and
  `gh pr create` (the user merges).
- Tools run via `nix develop -c bun …`. `bun test` and `bun run
  typecheck` pass at the end of every task; so does `nix develop -c bun
  run vectors && git diff --exit-code spec/` in every task that touches
  the fold or `scripts/vectors.ts`.
- **FORMAT.md first.** In every task that changes a rule: edit the
  section, then the tests, then the code, then regenerate the vectors
  and read the named ones against the section by eye (FORMAT §5).
- **One revision.** The branch merges as one revision of FORMAT.md and
  one new set of vectors. The vectors are regenerated inside each fold
  task only so that every commit is green; Task 12 reads the whole.
- **The reference fold is written from FORMAT §4**, never from
  `Project.ts` or `Sensitivity.ts`.
- The event header stays `v: 1`; no new event kind; the frame, sidecar,
  enrolment and segment-tier bytes of §6–§8 do not change.
- `@kb/model` and `@kb/fold` never import `@kb/keys` or `age-encryption`:
  the fold never decrypts.
- No dependency is added: `bun.lock` and `bun.nix` do not change.
- age recipients X25519 only; no armor, no zstd, inside a sealed value.
- Decisions made while building go into `docs/k2a-rulings.md` as
  `K2a-Rn` (what, why, cost if wrong); code cites `K2a-Dn` / `K2a-Rn`.
- No real data, keys or hostnames in the repo; test strings are
  invented; test keys live only under `spec/vectors/`.
- Never run against the owner's data directory, bucket or vault file.
  Tests use temp directories and FakeS3. The D4 switch is the owner's
  (Task 12 writes the guide and runs none of it).
- Tasks 1–4 and 10 change privacy rules: their reviews check the diff
  against FORMAT §4.6 and §7 line by line.

## Review Focus

1. A "why" with Arabic, emoji, a combining mark, CRLF and a trailing
   space, sealed and opened again, is byte-identical → tests in Tasks 4,
   5 and 10.
2. `kb add --why` on a device that cannot seal (a pre-K2a data directory
   today): nothing is written, not even the object and its name; the
   next command works → tests in Tasks 8 and 10.
3. A sealed value this device cannot open (a key it does not hold, a
   `ct` that is not base64 or not an age file, a plaintext that is not a
   value): `kb show` lists everything else, marks that one value locked
   and exits 0 → tests in Tasks 9 and 10.
4. A type or object made private after values were written under it in
   the clear (the K1-D4 case): the fold calls them private at once;
   `reseal` writes sealed copies; a second `reseal` changes nothing; the
   old plaintext is still in the log → test in Task 10, said in Task 12's
   guide.
5. Two devices edit one private field offline: both sealed writes
   survive as a conflict; `reseal` and `unseal` refuse the register
   until an ordinary `set` resolves it → test in Task 10.

---

## File structure

```
kb/
  spec/FORMAT.md             §2 values, targets, subject · §3 PROP_VALID · §4.1, §4.4–§4.7
                             · §5 table · §6 batch wording · §7 tiers, sealed values · §8 key files
  spec/vectors/*.json        23 named (was 18) + random-1…20, regenerated
  spec/vectors/sealed/       identity.txt, value.json, sealed.json                     (new)
  docs/k2a-rulings.md        K2a-Dn (this plan's decisions), K2a-Rn (while building)   (new)
  docs/k2a-fresh-log.md      the owner's D4 guide                                      (new)
  packages/model/src/
    Value.ts        − ref, − type target; PlainValue, SealedValue
    Sealed.ts       plain value ⇄ bytes, ct ⇄ bytes                                    (new)
    Bootstrap.ts    + PROP_VALID
  packages/fold/src/
    State.ts        linear addAll
    View.ts         LinkView.properties
    Project.ts, Sensitivity.ts, Reference.ts     §4 as revised
  packages/keys/src/
    Epoch.ts        Tier, ownCopyKey
    VaultCopy.ts    tier in key names and signed bytes
    PrivateKeys.ts  the seal/open port                                                 (new)
    testing.ts      TestVault with both tiers
  packages/replica/src/
    Writer.ts       batch, subject, seal step, reseal, unseal
    SealPolicy.ts   mustSeal(state, candidate)                                         (new)
    OwnerView.ts    openView                                                           (new)
    SegmentLogOpen.ts, SegmentLog.ts, Replica.ts, testing.ts
                    load and provide PrivateKeys; Replica.view
  packages/cli/src/commands/{enrol,add,show}.ts, packages/cli/src/CliError.ts
  scripts/vectors.ts, scripts/demo.ts
```

---

### Task 1: Values without `ref`

**Files:**
- Create: `docs/k2a-rulings.md` (a header in `docs/k1-rulings.md`'s form,
  then this plan's twenty decisions as `K2a-D1`…`K2a-D20`, one line each)
- Modify: `spec/FORMAT.md` (§2 `Value` table and "Decoding a body"; §4.6
  "Property values"; §5 table), `packages/model/src/Value.ts`,
  `packages/fold/src/{Sensitivity,Project,Reference}.ts`, `scripts/vectors.ts`
- Test: `packages/model/test/Event.test.ts`,
  `packages/fold/test/{sensitivity,laws}.test.ts`, `packages/fold/test/arbitrary.ts`,
  `packages/replica/test/Writer.test.ts`

**Interfaces:**
- Produces: `ValueKind = "text"|"number"|"date"|"url"|"select"|"list"`;
  `Value` without the `ref` case (a `list` holds `Value`s).

- [ ] **Step 1: FORMAT.** §2: drop the `ref` row; "Decoding a body": a
  value whose `t` is `ref`, at any depth, fails the body. §4.6 "Property
  values": delete condition 3 and the sentence on refs. §5: drop the
  `sibling-private-ref` row (seventeen named).
- [ ] **Step 2: Write the failing tests**
  - `Event.test.ts` `"a ref value no longer decodes"`: `decodeBody` is
    `None` for a `PropertySet` whose `value` is `{t:"ref", v:<object id>}`,
    and for `{t:"list", v:[{t:"text",v:"a"},{t:"ref",v:<id>}]}`.
  - `sensitivity.test.ts`: delete the two `R14: a ref value…` / `R14: a
    list value…` tests and `R20: a ref to a missing object…`; add `"a
    list is plain content"`: an Item whose `PROP_NAME` is `{t:"list",
    v:[{t:"text",v:"a"},{t:"list",v:[]}]}` has that property shareable
    and in the shareable view.
  - `Writer.test.ts`: `"text into a ref property fails"` becomes `"text
    into a number property fails"` (`defineProperty("count", "number",
    "shareable")`; `expected` `"number"`, `actual` `"text"`).
  - `laws.test.ts`: the closure law loses its ref branch; `wanted` loses
    `"shareable ref"` and `"sibling ref (R20)"`, gains `"shareable list"`.
  - `arbitrary.ts`: `valueArb` loses both ref cases and gains
    `{t:"list", v:[{t:"text", v}, {t:"list", v:[{t:"text", v:"b"}]}]}`.
- [ ] **Step 3: Run** `nix develop -c bun test packages/model packages/fold packages/replica/test/Writer.test.ts`
  → FAIL (the ref value still decodes; `"ref"` is still a `ValueKind`).
- [ ] **Step 4: Implement.** `Value.ts`; remove the ref check and its
  helpers from `Sensitivity.ts` and its arguments from `Project.ts`;
  `Reference.ts` from §4.6 as edited. In `scripts/vectors.ts`:
  `NAMED_BUILDERS` becomes a list of `[block, builder]` pairs with each
  vector's present block written out (`0x100` `objects-add-wins` …
  `0x1200` `malformed-known-kind`); `0xf00` is noted as retired
  (`sibling-private-ref`) and never reused; `malformedKnownKind` gains
  `refValue`, a `PropertySet` holding `{t:"ref", v:o}` (`undecoded` 5).
- [ ] **Step 5: Regenerate and run.** `nix develop -c bun run vectors`;
  `git status --short spec/vectors` shows `sibling-private-ref.json`
  deleted, `malformed-known-kind.json` and the `random-*` files modified,
  nothing else. Then `nix develop -c bun test && nix develop -c bun run
  typecheck && nix develop -c bun run vectors && git diff --exit-code spec/` → PASS, no diff.
- [ ] **Step 6: Commit** `spec: values without ref (revision D3)`.

### Task 2: Overrides: no `type` target, and `inherit` means none

**Files:**
- Modify: `spec/FORMAT.md` (§2 `Target` table, `Level`; §4.6 "Overrides",
  "Schema objects", "Ordinary objects", "Links"; §5 table),
  `packages/model/src/Value.ts`, `packages/fold/src/{Sensitivity,Project,Reference}.ts`,
  `packages/replica/src/Writer.ts`, `scripts/vectors.ts`
- Test: `packages/model/test/Event.test.ts`,
  `packages/fold/test/{sensitivity,alias,laws}.test.ts`, `packages/fold/test/arbitrary.ts`,
  `packages/replica/test/{Writer,simulation}.test.ts`

**Interfaces:**
- Produces: `Target` = `{t:"value",object,property}` | `{t:"object",object}`
  | `{t:"link",link}`; `Level` unchanged (three literals).

- [ ] **Step 1: FORMAT.** §2: three `Target` rows; under `Level`:
  "`inherit` withdraws an override: on every target it counts as none."
  §4.6 "Overrides": groups by `value`, `object`, `link`; the result is
  private if any live write says private, else shareable if any says
  shareable, else none (drop the separate *inherit* outcome and the
  sentence excepting links). "Schema objects": `ownOverrides(S)` is the
  live writes of `{t:"object", S}`. `typeLevel(T)`: from the live writes
  of `{t:"object", T}`. "Links": private → private; shareable →
  shareable; none → by provenance. §5: `schema-object-level` reads
  "`{t:"object"}` override"; add `derived-link-confirmed`.
- [ ] **Step 2: Write the failing tests**
  - `Event.test.ts` `"a type target no longer decodes"`: a
    `SensitivitySet` with `{t:"type", type:<id>}` is `None`; one with
    `level: "inherit"` on an object target still decodes.
  - `sensitivity.test.ts`:
    - `"derived link private until confirmed"`: the `inherit` override
      leaves the link private; a `shareable` override superseding it
      makes it shareable; an `inherit` superseding that makes it private
      again.
    - delete `"review #1 (R11): a type's object-override cannot outvote
      its type-override…"` (the two registers it compares are one now).
    - `"an explicit {t: type} override lifts a bootstrap type…"` becomes
      `"an object override on a Bootstrap type id reaches its objects"`:
      `{t:"object", object: TYPE_ITEM}` private → an Item is private.
    - `R22…`: `shareType` targets `{t:"object", object: type}`;
      `R25…`: the link is confirmed with `shareable`. Expectations
      unchanged.
  - `alias.test.ts`: the four `{t:"type", type: X}` targets become
    `{t:"object", object: X}`, titles with them. **Every expectation
    stays as it is**: that is the check that the two targets were one.
  - `laws.test.ts`: `wanted` loses `"override on type"`; `shared()` reads
    object targets only.
  - `arbitrary.ts`: the `type` case of `target` becomes `{t:"object",
    object}` over the same ids; `PRELUDE`'s type override likewise.
  - `Writer.test.ts` `"setLevel accepts a Bootstrap id as an object
    target"`: `setLevel({t:"object", object: TYPE_ITEM}, "private")`
    succeeds and an Item created after it is private; a never-created id
    still fails `UnknownTarget`.
  - `simulation.test.ts`: `setLevel` loses the `"type"` target; `"object"`
    candidates become `[...objects, TYPE_ITEM, TYPE_QUESTION]`.
- [ ] **Step 3: Run** `nix develop -c bun test packages/model packages/fold packages/replica` → FAIL.
- [ ] **Step 4: Implement.** `Target`; `Overrides` loses `type` and never
  yields `"inherit"`; `Reference.ts` from §4.6; `Writer.setLevel` accepts
  an `object` target that is an existing object or a Bootstrap id.
  Vectors: `schema-object-level` uses `{t:"object", object: t}`;
  `derived-provenance-stripped` confirms with `shareable`; new
  `derived-link-confirmed` (block `0x1300`): two derived links between
  shareable Items through a shareable relation, one with a live
  `inherit` override (private), one with `shareable` (shareable);
  `malformedKnownKind` gains `typeTarget` (`undecoded` 6).
- [ ] **Step 5: Regenerate and run** (commands of Task 1 Step 5). Changed:
  `schema-object-level`, `derived-provenance-stripped`,
  `malformed-known-kind`, `random-*`; added: `derived-link-confirmed`.
- [ ] **Step 6: Commit** `spec: overrides without the type target; inherit is none`.

### Task 3: Link properties and `valid`

**Files:**
- Modify: `spec/FORMAT.md` (§2 body table; §3; §4.1; §4.4; §4.5; §4.6
  "Property values"; §4.7; §5 table), `packages/model/src/{Bootstrap,index}.ts`,
  `packages/fold/src/{View,Project,Sensitivity,Reference}.ts`,
  `packages/replica/src/Writer.ts`, `scripts/vectors.ts`
- Create: `packages/fold/test/links.test.ts`
- Test: also `packages/fold/test/laws.test.ts`, `packages/fold/test/arbitrary.ts`,
  `packages/replica/test/Writer.test.ts`

**Interfaces:**
- Produces: `PROP_VALID = "00000000-0000-7000-8000-000000000026"` in
  `Bootstrap.properties` as `{valueKind: "date", defaultSensitivity:
  "shareable"}`; `LinkView.properties: ReadonlyMap<ObjectId, PropertyView>`;
  `Writer.set` / `Writer.clear` take `subject: ObjectId | LinkId` (the
  body's `object` field keeps its type; the writer casts the brand at the
  one place it builds the body).

- [ ] **Step 1: FORMAT.**
  - §2: `PropertySet.object` / `PropertyCleared.object`, and a `value`
    target's `object`, name the write's **subject**: an object id or a
    link id (one pattern).
  - §3: the `PROP_VALID` row: "date, shareable; when a statement holds.
    An interval string whose grammar is pinned with K3; any string until
    then."
  - §4.1: the view's link shape gains `"properties"`, as on objects, in
    the key order `id, from, relation, to, provenance, hidden,
    properties, level`. Replace the "Live" paragraph by the one
    definition the revision asks for (§2.1): every rule of §4 is writes
    that may be covered; an object's writes are its creates and a link's
    its adds, covered by the ids in `observed` of its removes; a
    register's and an override group's are covered by the ids in
    `supersedes` of a write of the same group; a write is live iff
    nothing covers it; an id naming an event outside the group has no
    effect. Wording only.
  - §4.4: the register `(x, resolve(property))` shows in the
    `properties` of the object `x` and of the link `x`, whichever exist.
    An honest writer never mints one id for both.
  - §4.5: a link has `properties` by §4.4.
  - §4.6 "Property values": condition 1 becomes "its subject is
    shareable: the object, or the link by 'Links' below". Add: a link's
    level never reads a property, so link levels are computed before
    link properties.
  - §4.7: a kept link keeps only its shareable properties.
- [ ] **Step 2: Write the failing tests** (`links.test.ts`; two shareable
  Items, a relation lifted by `{t:"object"}` shareable, an owner link `l`)
  - `"a property written on a link shows on the link"`: `PropertySet
    {object: l, property: PROP_VALID, value: {t:"date", v:"2019-06/2023"}}`
    → `links.get(l).properties.get(PROP_VALID)` holds that value,
    `conflicted: false`, `level: "shareable"`; no object carries it; the
    shareable view keeps it.
  - `"concurrent writes on a link register are siblings"`.
  - `"a private link's properties are private"`: the same on a derived
    link → private; after a `shareable` link override → shareable.
  - `"a hidden link keeps its properties, private"`: remove `to` →
    `hidden: true`, `level: "private"`, the property still listed, private.
  - `"a value override on a link subject"`: `{t:"value", object: l,
    property: PROP_VALID}` private → the property private, the link
    shareable; the shareable view has the link with no properties.
  - `"why on a link is private"`.
  - `"one id as object and link"`: `ObjectCreated {object: x}` of a
    private user type, `LinkAdded {link: x}` shareable, `PROP_NAME` on
    `x` → private on the object, shareable on the link; the shareable
    view has link `x` with its name and no object `x`.
  - `laws.test.ts`: `wanted` gains `"property on a link"`, `"shareable
    link property"`, `"conflicted link property"`; the closure law also
    checks the property keys of shareable links.
  - `arbitrary.ts`: `WRITTEN` and the `value` targets gain `LINKS[0]`
    and `LINKS[1]`; `PROPERTIES` gains `PROP_VALID`; `valueArb` gains
    `{t:"date", v}` over `"2019-06/2023"`, `"2023-03-14/.."`.
  - `Writer.test.ts`: `"set and clear on a link"` (`set(link, PROP_VALID,
    {t:"date", v:"2019-06/2023"})` shows on the link; `clear` leaves
    `value: null`); `"set on an id that is neither fails"` →
    `UnknownObject`; `"text into valid fails"` → `ValueKindMismatch`,
    `expected` `"date"`; `"setLevel on a link's value"` succeeds.
- [ ] **Step 3: Run** `nix develop -c bun test packages/fold packages/replica/test/Writer.test.ts` → FAIL.
- [ ] **Step 4: Implement.** `Bootstrap.ts`; `View.ts` (`toJson` uses the
  objects' property encoder); `Project.ts` computes each link's
  properties after its level, through the function objects use;
  `Reference.ts` from §4; the writer accepts a subject that exists as an
  object or a link in `set`, `clear` and a `value` target. Vectors:
  `link-property` (`0x1400`: `valid` on a shareable owner link),
  `link-property-private` (`0x1500`: the same on an unconfirmed derived
  link), `object-and-link-id` (`0x1600`: the last `links.test.ts` case).
- [ ] **Step 5: Regenerate and run** (Task 1 Step 5). Every vector that
  holds a link changes (`"properties"`); three are added.
- [ ] **Step 6: Commit** `spec: properties on links by the subject rule; Bootstrap valid`.

### Task 4: Sealed values in the format and the fold

**Files:**
- Create: `packages/model/src/Sealed.ts`, `packages/model/test/Sealed.test.ts`,
  `packages/fold/test/sealed.test.ts`
- Modify: `spec/FORMAT.md` (§2 `Value` table, "Decoding a body"; §4.6
  "The values default register", "Property values"; §4.7; §5 table),
  `packages/model/src/{Value,index}.ts`,
  `packages/fold/src/{Project,Sensitivity,Reference}.ts`,
  `packages/replica/src/Writer.ts` (one type), `scripts/vectors.ts`
- Test: also `packages/model/test/Event.test.ts`,
  `packages/fold/test/laws.test.ts`, `packages/fold/test/arbitrary.ts`

**Interfaces:**
- Produces, in `@kb/model`:
  - `PlainValue` (text, number, date, url, select, `list` of
    `PlainValue`), `SealedValue = {t:"sealed", key: string, ct: string}`,
    `Value = PlainValue | SealedValue`, each with its `Schema.Codec`.
  - `plainBytes(value: PlainValue): Uint8Array` = `canonicalBytes` of the
    value's JSON form.
  - `plainFromBytes(bytes: Uint8Array): Option<PlainValue>`: strict
    UTF-8, `JSON.parse`, the `PlainValue` decode (unknown keys ignored);
    `None` otherwise.
  - `sealedValue(key: string, ageFile: Uint8Array): SealedValue`: `ct` is
    standard padded base64 (RFC 4648 §4).
  - `sealedBytes(value: SealedValue): Option<Uint8Array>`: `None` unless
    re-encoding the decoded bytes gives `ct` back.
- `Writer.set` takes `value: PlainValue` (so `ValueKindMismatch.actual`
  stays a `ValueKind`; the seal step is Task 10).

- [ ] **Step 1: FORMAT.** §2: a `sealed` row, fields `key: string`, `ct:
  string`, no `v`; `list` holds plain values, a `sealed` element fails
  the body; decoding checks the two fields are strings and nothing more
  (decision 2). §4.6: condition 3 of "Property values" is "no sibling's
  value is sealed. Every sibling counts, not only the shown one, and no
  override lifts this: a sealed value is shared by writing it again in
  the clear." Under `unanimous`: a sealed value is not that value. §4.7:
  the shareable view therefore never carries a sealed value.
- [ ] **Step 2: Write the failing tests**
  - `Sealed.test.ts`:
    - `"plain bytes are canonical JSON"`: SHA-256 of
      `plainBytes({t:"text", v:"ليه؟ 🙂 é\r\nend "})` is FORMAT §1's
      golden `bdf05bce…9a94de8`.
    - `"plain values round-trip"` (Review Focus 1): `plainFromBytes(
      plainBytes(v))` equals `v` for that golden text with its `é`
      written as `e` followed by U+0301 (a combining mark: it must stay
      two code points), for a nested list, and for the number `"-0.50"`.
    - `"plainFromBytes"`: `None` for the bytes of
      `{"t":"sealed","key":"e1","ct":"AA=="}`, of `not json`, of `[0xff]`,
      of `{"t":"text"}`; `{t:"text", v:"x"}` for the bytes of
      `{"t":"text","v":"x","lang":"ar"}` and for canonical bytes followed
      by `"  \n"` (decision 4).
    - `"ct is standard padded base64"`: `sealedValue("e1", bytes
      1,2,3,4)` is `{t:"sealed", key:"e1", ct:"AQIDBA=="}`; `sealedBytes`
      gives the bytes back; `None` for `ct` `"AQIDBA"`, `"AQIDBB=="`,
      `"AQID BA=="`.
  - `Event.test.ts` `"a sealed value decodes by shape"`: `Some` for
    `{t:"sealed", key:"e1", ct:"AQIDBA=="}` and for `{t:"sealed", key:"",
    ct:"not base64"}`; `None` without `ct`, with `key: 1`, and for a
    `list` holding a sealed value.
  - `sealed.test.ts`:
    - `"a sealed value makes its register private"`: an Item whose
      `PROP_NAME` is sealed: the property private, its value the sealed
      value untouched in the full view, absent from the shareable view;
      the object still shareable.
    - `"no override lifts a sealed register"`: add `{t:"value"}`
      shareable → still private.
    - `"any live sealed sibling counts"`: a sealed write (ms 1001) and a
      concurrent clear one (ms 1002): the shown value is the text, the
      level private; a clear write superseding both → shareable.
    - `"a sealed default is not unanimous"`: a property definition whose
      `PROP_DEFAULT_SENSITIVITY` is sealed is private and so are values
      under it, also with a concurrent clear `{t:"select",
      v:"shareable"}` beside it.
    - `"a sealed value on a link"` → private.
  - `laws.test.ts`: a new law `"the shareable view carries no sealed
    value"`: its JSON never contains `"t":"sealed"`; `wanted` gains
    `"sealed sibling"`, `"sealed register with a shareable override"`.
  - `arbitrary.ts`: `valueArb` gains `{t:"sealed", key:"e1", ct}` over
    `"AQIDBA=="`, `"BQYHCA=="`; `defaultSensitivityValue` one sealed case.
- [ ] **Step 3: Run** `nix develop -c bun test packages/model packages/fold` → FAIL.
- [ ] **Step 4: Implement.** `Value.ts`, `Sealed.ts` (`effect/encoding`
  `Base64`), the index; the rule in `Project.ts` / `Sensitivity.ts` reads
  only each sibling's `t`; `Reference.ts` from §4.6. Vectors:
  `sealed-sibling-private` (`0x1700`: the third `sealed.test.ts` case),
  `sealed-default-not-unanimous` (`0x1800`); `malformedKnownKind` gains
  `sealedInList` (`undecoded` 7).
- [ ] **Step 5: Regenerate and run** (Task 1 Step 5). Changed:
  `malformed-known-kind`, `random-*`; added: the two.
- [ ] **Step 6: Commit** `spec: sealed values; a sealed live write makes a register private`.

### Task 5: The private tier in `@kb/keys`: seal, open, the construction vectors

**Files:**
- Create: `packages/keys/src/PrivateKeys.ts`, `packages/keys/test/PrivateKeys.test.ts`,
  `spec/vectors/sealed/{identity.txt,value.json,sealed.json}` (generated)
- Modify: `spec/FORMAT.md` (§7 "Epoch keys and wrapping", "Vault copies
  are signed", a new "Sealed values", "Vector files"; §8 key table),
  `packages/keys/src/{Epoch,VaultCopy,index,testing}.ts`,
  `packages/cli/src/commands/enrol.ts` (passes `tier: "segment"`; no
  behaviour change yet), `scripts/vectors.ts`
- Test: also `packages/keys/test/{VaultCopy,Vectors}.test.ts`

**Interfaces:**
- Consumes: `plainBytes`, `plainFromBytes`, `sealedBytes` (Task 4).
- Produces, in `@kb/keys`:
  - `type Tier = "segment" | "private"`;
    `ownCopyKey(device, epoch, tier)`: `raw/<d>/keys/<n>.age` |
    `raw/<d>/keys/<n>.private.age`;
    `vaultCopyKey(device, epoch, tier)`: `…/<n>.vault.age` |
    `…/<n>.private.vault.age`; `vaultCopySigKey` = that + `.sig.json`.
  - `VaultCopyMeta = {device_id, epoch, tier: Tier}`; `VaultCopySig`
    gains `tier: Schema.optional(Schema.Literal("private"))`.
  - `class SealedValueError` (`Schema.TaggedError`, `reason: "Locked" |
    "Corrupt"`, `key: Schema.optional(Schema.String)`).
  - `class PrivateKeys extends Context.Service<PrivateKeys, {
    current: Effect<string, SealedValueError>;
    seal: (key: string, plaintext: Uint8Array) => Effect<Uint8Array, SealedValueError>;
    open: (key: string, ageFile: Uint8Array) => Effect<Uint8Array, SealedValueError>
    }>()("kb/PrivateKeys")` with
    `static fromIdentities(ids: ReadonlyArray<{epoch: number; identity: string}>): Effect<Shape, KeyError>`
    and `static make(input: {own: DeviceKeys; wrapped: ReadonlyArray<{epoch: number; bytes: Uint8Array}>}): Effect<Shape, KeyError>`
    (`wrapped` is this device's own `<n>.private.age` copies).
  - `TestVaultShape.privateEpoch: EpochKey`;
    `EnrolledTestDevice.wrappedPrivate: {epoch, bytes}`.

Rules (normative in §7 "Sealed values"):
- An epoch has two age identities, **segment** (frames, §6) and
  **private** (sealed values), generated together, never derived from
  each other, each wrapped separately to a device and to the vault.
- Key id `e<n>`: epoch n's private identity, n in plain decimal.
- Sealing: `ct = base64(age_encrypt(canonicalBytes(value), [e<n>'s
  recipient]))`: one X25519 recipient, no zstd, no armor.
- Opening: base64-decode, age-decrypt with the identity `key` names,
  parse as JSON, decode as a plain value. Any step failing means the
  value cannot be opened; it is never an error of the fold.
- With the segment identity alone a reader learns that the register was
  written, by whom, when, what it covers, the key id and the value's
  length: never the value.
- The signed message of a private vault copy uses the canonical JSON of
  `{device_id, epoch, format_version: 1, tier: "private"}`; a segment
  copy's is unchanged. A reader requires the sidecar's `tier` to be the
  one its file name says.
- `current` is `e<n>` for the highest epoch this device knows a private
  recipient for; `Locked` when it knows none. `seal` to a key it lacks:
  `Locked`. `open` with a key it lacks: `Locked`; with one it holds, on
  bytes that do not open: `Corrupt`.

- [ ] **Step 1: FORMAT** §7 and §8 as above; the writer's policy is
  described in §7 as the current policy, not part of the format.
- [ ] **Step 2: Write the failing tests**
  - `PrivateKeys.test.ts`:
    - `"seal then open returns the bytes"`, with `plainBytes` of the
      Review Focus 1 text.
    - `"a sealed value under 64 KiB is 200 bytes longer than its
      plaintext"` (catches armor or compression slipping in).
    - `"current is the highest epoch's key id"`: epochs 1, 10, 9 → `"e10"`.
    - `"a key this device lacks is Locked"`: `seal("e2", …)`, `open("e2",
      …)`, `open("garbage", …)`.
    - `"no identities"`: `current`, `seal`, `open` are all `Locked`.
    - `"bytes that do not open are Corrupt"`: a flipped last byte; the
      bytes of `hello`; a file sealed to another identity.
    - `"make unwraps the private copies"`; a copy that does not unwrap →
      `KeyError` `"Decrypt"`; no copies → a locked service, not an error.
  - `VaultCopy.test.ts` `"the private tier's signature binds the tier"`:
    a copy signed with `tier: "private"` carries it and verifies; the
    same sidecar without `tier`, and a segment sidecar with `tier:
    "private"` added, fail with `"Signature"`. `"key names"`: the four
    strings above for `("d-1", 1)`.
  - `Vectors.test.ts` `"spec/vectors/sealed opens to its value"`:
    `sealed.json` is a sealed value with `key` `"e1"`; opening its `ct`
    with `identity.txt` gives exactly `plainBytes` of `value.json`, which
    is `{"t":"text","v":"ليه؟ 🙂 é\r\nend "}`.
- [ ] **Step 3: Run** `nix develop -c bun test packages/keys` → FAIL.
- [ ] **Step 4: Implement.** `scripts/vectors.ts` gains a `sealedMain`
  with §6's verify-and-keep strategy (age is randomized): the identity
  is generated once; the vector is rewritten only when missing or no
  longer opening to `value.json`.
- [ ] **Step 5: Run** all tests, typecheck, `bun run vectors` twice (the
  second leaves `spec/` untouched) → PASS.
- [ ] **Step 6: Commit** `keys: the private tier, the seal/open port, sealed-value vectors`.

### Task 6: The private tier in the store: `kb enrol` and open

**Files:**
- Modify: `packages/replica/src/{SegmentLogOpen,SegmentLog,Replica,testing}.ts`,
  `packages/replica/test/support.ts`, `packages/cli/src/commands/enrol.ts`,
  `spec/FORMAT.md` (§7 `Trust`: one paragraph on `PrivateKeys`)
- Test: `packages/replica/test/SegmentLog.test.ts`, `packages/cli/test/cli.test.ts`

**Interfaces:**
- Consumes: Task 5.
- Produces: `SegmentLog.layer(options): Layer<EventLog | Ingest | Trust |
  PrivateKeys, LogError, …>`; a private copy that fails to unwrap is
  `LogError{reason: "private keys"}`; `kb enrol` writes and joins both
  tiers.

- [ ] **Step 1: Write the failing tests**
  - `SegmentLog.test.ts`: `"open builds PrivateKeys from the own private
    copy"` (`current` is `"e1"`; bytes sealed to
    `TestVault.privateEpoch.recipient` open); `"a store without a private
    copy opens locked"` (`current` fails `Locked`; the segments still
    load); `"a private copy that does not unwrap fails the open"`.
  - `cli.test.ts`, `kb enrol`:
    - `"--new-epoch writes both tiers"`: the keys under `raw/<id>/` are
      exactly `enrol.json`, `keys/1.age`, `keys/1.private.age`,
      `keys/1.private.vault.age`, `keys/1.private.vault.age.sig.json`,
      `keys/1.vault.age`, `keys/1.vault.age.sig.json`.
    - the two-data-dirs test also expects `keys/1.private.age` in B's
      store after B enrols.
    - the planted-copies test gains a case: A's `1.vault.age` and its
      sidecar copied to the private names, on a remote without the real
      private copy → B's enrol fails.
    - `"joining a log without a private key"`: the remote holds only
      segment-tier copies → exit non-zero, stderr holds `epoch 1 has no
      private key` and `docs/k2a-fresh-log.md`.
- [ ] **Step 2: Run** `nix develop -c bun test packages/replica packages/cli` → FAIL.
- [ ] **Step 3: Implement.** Open reads `raw/<own>/keys/<n>.private.age`
  beside `<n>.age`. `--new-epoch` generates two identities for epoch 1;
  a join authenticates and unwraps the private vault copy of the epoch
  number it found for the segment tier, and refuses a private recipient
  equal to the segment one. Put order: segment own copy, segment vault
  copy and sidecar, private own copy, private vault copy and sidecar,
  `enrol.json` last. `TestReplica.make`, `makeInitDataDir` and
  `SegmentLog.test.ts`'s `putDevice` seed the private copy.
- [ ] **Step 4: Run** all tests and typecheck → PASS.
- [ ] **Step 5: Commit** `replica, cli: the private tier in the store and at enrolment`.

### Task 7: Linear `State.addAll`

**Files:**
- Modify: `packages/fold/src/State.ts`, `packages/replica/src/Writer.ts`
- Create: `packages/fold/test/state.test.ts`

**Interfaces:** `State`'s shape and functions are unchanged.

- [ ] **Step 1: Write the failing tests**
  - `"addAll is linear in the events added"`: 40,000 fabricated
    `ObjectCreated` events (ids `i.toString(16).padStart(64, "0")`; State
    never checks an id); the best of three timings of adding the first
    10,000 and of adding all; expect `t40 < 8 * t10`. (Main: 134 ms and
    1,965 ms, a ratio of 14.7; a single pass is 4.3.)
  - `"addAll leaves the state it was given untouched"`: after `b =
    addAll(a, more)`, `State.size(a)` and `a.byKind.ObjectCreated.length`
    are what they were.
  - `"addAll drops duplicates"`, within the call and against the state.
- [ ] **Step 2: Run** `nix develop -c bun test packages/fold/test/state.test.ts` → the first FAILS.
- [ ] **Step 3: Implement.** `addAll` copies each bucket it touches once
  per call and returns the state it was given when nothing is new; `add`
  is `addAll` of one. `Writer`'s `sync` observes each event's clock and
  folds the chunk with one `addAll`.
- [ ] **Step 4: Run** all tests and typecheck → PASS.
- [ ] **Step 5: Commit** `fold: State.addAll is linear`.

### Task 8: Batches: atomic, one segment each

**Files:**
- Modify: `packages/replica/src/{Writer,index}.ts`,
  `packages/cli/src/commands/add.ts`, `spec/FORMAT.md` (§6, the `seq`
  paragraph: "one segment per command batch, so a batch that returned is
  on disk")
- Test: `packages/replica/test/{Writer,SegmentLog}.test.ts`, `packages/cli/test/cli.test.ts`

**Interfaces:**
- Produces:
  - `interface WriterCommands`: `create`, `remove`, `set`, `clear`,
    `link`, `unlink`, `setLevel`, `alias`, `defineType`, `defineProperty`,
    `defineRelation`, with today's parameters and errors minus `LogError`.
  - `Writer.batch: <A, E>(body: (tx: WriterCommands) => Effect<A, E>) =>
    Effect<A, E | LogError>`. Each public command keeps its signature and
    is `batch((tx) => tx.<command>(…))`.

Behaviour: `batch` takes the writer's semaphore, folds the log once,
then runs `body(tx)`. `tx`'s commands validate against, and emit into, a
working state: an emitted event ticks the clock, takes `parents` from
the working heads (the log's heads for the batch's first event, then the
previous event's id) and is not yet in the log. If `body` succeeds the
events are appended in order and `log.flush` runs once; if it fails they
are dropped. The writer's own state is still advanced only from the log.

- [ ] **Step 1: Write the failing tests**
  - `Writer.test.ts`:
    - `"a batch commits whole"`: create an Item, set `PROP_NAME` and
      `PROP_URL` in one batch → the view has both; the log holds three
      events; the second's `parents` is `[first.id]`, the third's
      `[second.id]`.
    - `"a batch that fails writes nothing"` (Review Focus 2): create, set
      the name, then `set(o, TYPE_ITEM, …)` → `UnknownProperty`;
      `log.size` and `log.heads` are what they were; a following
      `writer.create(TYPE_ITEM)` adds exactly one event.
    - `"commands in a batch see each other"`: `tx.defineType("Venue")`
      then `tx.create(thatType)`.
  - `SegmentLog.test.ts` `"a batch is one segment"`: that batch adds one
    `.seg` and one `.sig.json`; a failed batch adds none, and the next
    segment's seq is the previous one plus 1.
  - `cli.test.ts` `"kb add writes one segment"`: after `kb add item X
    --url https://example.org --why y`, `<data>/store` holds one `.seg`.
- [ ] **Step 2: Run** `nix develop -c bun test packages/replica packages/cli` → FAIL.
- [ ] **Step 3: Implement.** `kb add` resolves the type, then runs its
  create and sets in one `batch`.
- [ ] **Step 4: Run** all tests and typecheck → PASS (the existing
  `"compound define commands are atomic"` and `"an append racing a
  command is still folded"` unchanged).
- [ ] **Step 5: Commit** `replica: atomic writer batches, one segment each (supersedes K1-D7)`.

### Task 9: The owner's view

**Files:**
- Create: `packages/replica/src/OwnerView.ts`, `packages/replica/test/OwnerView.test.ts`
- Modify: `packages/replica/src/{Replica,index}.ts`,
  `packages/cli/src/commands/{show,add}.ts`, `scripts/demo.ts`
- Test: also `packages/cli/test/cli.test.ts`

**Interfaces:**
- Consumes: `PrivateKeys` (Tasks 5, 6), `sealedBytes`, `plainFromBytes`.
- Produces: `openView(view: GraphView): Effect<GraphView, never,
  PrivateKeys>`: the view with every sealed value this device can open
  replaced by its plain value, in `value` and in `siblings`, on objects
  and links; a value it cannot open stays the sealed value; nothing else
  changes. `Replica.view: Effect<GraphView>` is `openView` of the
  writer's view.

- [ ] **Step 1: Write the failing tests** (sealed events built by hand
  with `PrivateKeys.seal`: no writer seals yet)
  - `OwnerView.test.ts`:
    - `"sealed values open in place"`: a sealed why and a conflicted pair
      of sealed writes → plain values in `value` and in each sibling;
      `level`, `conflicted` and the siblings' `event` ids untouched;
      clear values, `null` and a link's properties handled alike.
    - `"what cannot be opened stays sealed"` (Review Focus 3): key
      `"e9"`; `ct` `"not base64"`; `ct` the base64 of `hello`; a sealed
      value whose plaintext is itself `{"t":"sealed",…}`: each stays the
      sealed value it was, every other value in the view opens, the
      effect does not fail.
    - `"a locked device sees the fold's view"`: with no identities,
      `openView(view)` equals `view`.
  - `cli.test.ts` `"show marks what it cannot open"`: after `kb add item
    X`, the test opens the same data directory with `Replica.open` and
    appends and flushes a `PropertySet` of `PROP_WHY` on that item
    holding `{t:"sealed", key:"e9", ct:"AQIDBA=="}`. Then `kb show`
    exits 0 and prints the name and `why: [locked]`; `kb show --json`
    contains `"t":"sealed"`.
- [ ] **Step 2: Run** `nix develop -c bun test packages/replica/test/OwnerView.test.ts packages/cli` → FAIL.
- [ ] **Step 3: Implement.** `kb show` prints `replica.view` (human and
  `--json`), `shareableView(writer.view)` with `--shareable`; a value
  still sealed prints as `[locked]`; a link's properties print under its
  line, indented as an object's. `kb add` resolves a type name in
  `replica.view`. `scripts/demo.ts` shows `replica.view`.
- [ ] **Step 4: Run** all tests, typecheck, `nix develop -c bun run demo`
  (prints `laptop and phone converged: true`) → PASS.
- [ ] **Step 5: Commit** `replica, cli: the owner's view opens sealed values`.

### Task 10: The writer seals: policy, `reseal`, `unseal`

**Files:**
- Create: `packages/replica/src/SealPolicy.ts`, `packages/replica/test/SealPolicy.test.ts`
- Modify: `packages/replica/src/{Writer,Replica,index}.ts`,
  `packages/cli/src/CliError.ts`, `spec/FORMAT.md` (§7 "Sealed values":
  the policy paragraph, final wording)
- Test: `packages/replica/test/{Writer,simulation}.test.ts`, `packages/cli/test/cli.test.ts`

**Interfaces:**
- Consumes: `PrivateKeys`, `plainBytes`, `sealedValue`, `sealedBytes`,
  `plainFromBytes`, `Writer.batch`, `openView`.
- Produces:
  - `mustSeal(state: State, candidate: RawEvent): boolean`, pure:
    `candidate` is a clear `PropertySet`. `false` when its property is
    `PROP_VALUE_KIND` or `PROP_DEFAULT_SENSITIVITY`. Otherwise project
    `State.add(state, candidate)`: `true` if `undecoded > 0`; `true` if
    the register `(subject, resolve(property))` is private on the object
    or on the link with that id, or shows on neither; else `false`.
  - `WriterCommands.set` may fail with `SealedValueError`; so may the
    three `define…` commands.
  - `WriterCommands.reseal(subject, property): Effect<"sealed" |
    "unchanged", UnknownObject | UnknownProperty | RegisterConflicted |
    SealedValueError>`.
  - `WriterCommands.unseal(subject, property): Effect<"unsealed" |
    "unchanged", UnknownObject | UnknownProperty | RegisterConflicted |
    StillPrivate | SealedValueError>`.
  - `class RegisterConflicted`, `class StillPrivate` (`Schema.TaggedError`,
    fields `subject`, `property`).
  - `Writer.layer` requires `PrivateKeys`. It is built in three places:
    `Replica.ts`, `Writer.test.ts`, `SegmentLog.test.ts`.

`set`: validate; build the clear candidate (`supersedes` = the
register's live writes, one clock tick); if `mustSeal` is false emit it;
else emit the same header with `sealedValue(key, seal(key,
plainBytes(value)))`, `key` from `PrivateKeys.current`.
`defineProperty` writes `PROP_VALUE_KIND`, `PROP_DEFAULT_SENSITIVITY`,
then `PROP_NAME`.

`reseal` and `unseal`, where the candidate is a clear `PropertySet` of
the plain value under the given `property`, superseding the live write:

| The register's live writes | `reseal` | `unseal` |
|---|---|---|
| none, or one clear (`null`) | unchanged | unchanged |
| more than one | `RegisterConflicted` | `RegisterConflicted` |
| one, plain | a sealed copy if `mustSeal(candidate)`, else unchanged | unchanged |
| one, sealed to the current key | unchanged | open; `StillPrivate` if `mustSeal(candidate)`, else emit the candidate |
| one, sealed to another key | open, seal to the current key | as the row above |

- [ ] **Step 1: Write the failing tests**
  - `SealPolicy.test.ts` (`ev` fixtures; `mustSeal` → expected):
    `PROP_WHY` on an Item → true; `PROP_NAME`, `PROP_URL` → false;
    `PROP_NAME` on an object of a user type → true; `PROP_VALUE_KIND`
    and `PROP_DEFAULT_SENSITIVITY` on a private property definition →
    false; with one undecodable event in the state, `PROP_NAME` on an
    Item → true and `PROP_VALUE_KIND` → false; `PROP_WHY` under a live
    shareable `{t:"value"}` override → false; `PROP_VALID` on an
    unconfirmed derived link → true, on a shareable owner link → false;
    `PROP_NAME` on an Item whose one live write is sealed → false when
    the candidate supersedes it, true when it does not; a subject that
    does not exist → true.
  - `Writer.test.ts` (the layer gains `PrivateKeys.fromIdentities` with
    one identity; a second layer has none; tests that read a private
    value back do it through `openView`):
    - `"a private value is written sealed"`: after `set(item, PROP_WHY,
      text("MARK"))` the logged `PropertySet` has `value.t` `"sealed"`,
      `value.key` `"e1"`, its JSON does not contain `MARK`, and its `ct`
      opens to `plainBytes(text("MARK"))`.
    - `"a shareable value is written in the clear"`.
    - `"verbatim through sealing"` (Review Focus 1), the Task 4 text.
    - `"define"`: a property defined shareable has a clear name, one
      defined private a sealed name, a new type a sealed name.
    - `"reseal seals what became private"` (Review Focus 4): an Item's
      clear name; `setLevel({t:"object", object: item}, "private")`;
      `reseal(item, PROP_NAME)` → `"sealed"`; the one live value is
      sealed and opens to the name; `reseal` again → `"unchanged"`; the
      first event is still in the log.
    - `"reseal never unseals"`: a sealed why, then a shareable value
      override → `reseal` is `"unchanged"`, the register still private.
    - `"unseal rewrites in the clear once the level allows"`: then
      `unseal(item, PROP_WHY)` → `"unsealed"`; the value plain, the level
      shareable, in the shareable view.
    - `"unseal refuses while the register would stay private"`: no
      override → `StillPrivate`; `log.size` unchanged.
    - `"a conflicted register"` (Review Focus 5): a second sealed write
      from another replica appended with no `supersedes` → `reseal` and
      `unseal` fail `RegisterConflicted`; an ordinary `set` resolves it.
    - `"reseal moves a value to the current key"`: identities for epochs
      1 and 2, a value sealed to `e1` appended by hand → `"sealed"`, the
      live value's `key` is `"e2"`, the same bytes.
    - `"without a private key"` (Review Focus 2): a batch of create, name
      and why fails `SealedValueError` `"Locked"` with `log.size`
      unchanged; a batch of create and name succeeds; `unseal` → `Locked`.
    - `"an outdated replica seals everything but meta"`.
  - `cli.test.ts`: the first test also expects no `"sealed"` in `show
    --shareable --json`; the two-data-dirs test adds a why on A and
    expects it in `show --json` on B after both sync; `"a directory
    without a private key"`: with `keys/1.private.age` removed, `kb add
    item Y --why z` exits non-zero with `kb: this device holds no
    private key, so it cannot write a private field
    (docs/k2a-fresh-log.md)` and adds nothing, and `kb add item Y`
    succeeds.
  - `simulation.test.ts`: a command that sets `PROP_VALID` on a link;
    coverage gains `"sealed value"`, `"clear value"`, `"link property"`;
    after convergence no replica's shareable view contains `"t":"sealed"`.
- [ ] **Step 2: Run** `nix develop -c bun test packages/replica packages/cli` → FAIL.
- [ ] **Step 3: Implement.** `CliError.describeHead` gives the message
  above for a `SealedValueError` whose reason is `"Locked"`. A test
  anywhere that read a private value from `writer.view` now reads it
  through `openView` or `replica.view`; none weakens an assertion. If
  the simulation's slowest check now passes 40% of its timeout on
  butternut, lower `runs` as K1-R14 did and record it as a ruling.
- [ ] **Step 4: Run** all tests, typecheck, `bun run demo` → PASS.
- [ ] **Step 5: Commit** `replica: the writer seals private values; reseal and unseal`.

### Task 11: System tests

**Files:**
- Test: `packages/replica/test/system.test.ts`

**Interfaces:** consumes everything above; produces none.

- [ ] **Step 1: Write the tests**
  - `"a sealed value is unreadable with the segment key alone"`: a
    replica writes an Item named `MARK-name-kb` with the why
    `MARK-why-kb`, a type named `MARK-type-kb` and a private property
    named `MARK-prop-kb`. Decode every frame of every segment in its
    store with `vault.epoch.identity` only (`splitSegment`,
    `decodeEventFrame`). The decoded events' JSON contains
    `MARK-name-kb` (the control: without it the scan proves nothing) and
    none of the other three, as UTF-8 or UTF-16LE. Opening the why's
    `ct` with `vault.privateEpoch.identity` gives `MARK-why-kb`.
  - `"no plaintext on disk or in S3"`: unchanged, still passing.
  - `"fail closed survives disk"`: unchanged, still passing.
- [ ] **Step 2: Run** `nix develop -c bun test packages/replica/test/system.test.ts`.
  These exercise finished code: expect PASS; a failure is a bug in
  Tasks 4–10, fixed here with its own commit.
- [ ] **Step 3: Commit** `replica: system test, sealed values against the segment key`.

### Task 12: One revision: FORMAT read-through, rulings, the owner's guides

**Files:**
- Modify: `spec/FORMAT.md`, `docs/k2a-rulings.md`, `docs/k1-rulings.md`
  ("Deferred to K2": mark "compound `kb add`" and "per-field sealing"
  done, citing `K2a-D11` and D2), `docs/k1-setup.md` (step 5: enrol
  writes both tiers; "Things to know": what is sealed and what a holder
  of the segment key still sees), `README.md` (links to both new docs)
- Create: `docs/k2a-fresh-log.md`

- [ ] **Step 1: Read FORMAT.md top to bottom against the code** as one
  revision: every rule of §2, §4 and §7 this plan changed matches
  `Reference.ts` and the tests; §5's table names twenty-three vectors,
  each present; no sentence still speaks of `ref`, the `type` target, or
  `inherit` as confirmation. Add a short "Revisions" note under the
  title: what K2a changed at `v: 1`, and that a pre-K2a replica reading
  a K2a log counts sealed-bearing events undecoded and serves agents
  nothing.
- [ ] **Step 2: Write `docs/k2a-fresh-log.md`**, the owner's guide for
  D4, in `docs/k1-setup.md`'s form (fish; multi-line steps as bash
  scripts saved to a named file). Sections, in this order:
  1. Why: every why written before K2a lies unsealed under the segment
     key in the old log's history, and K2a cannot seal the past.
  2. Stop the watcher (`systemctl --user stop kb-watch.service`).
  3. Upgrade `kb`; read the old log once more with `kb show`, to the
     terminal only, never redirected to a file.
  4. Set the old log aside: the data directory to `…/kb-k1`, the
     credentials file to `aws-credentials.k1.env`.
  5. A new device, bucket and epoch: `kb init --vault-pub` with
     `vault_pub` from `…/kb-k1/config.json`; `docs/k1-setup.md` §4a's two
     scripts with a new bucket name and the new device id; `kb remote
     set s3`; `kb enrol --vault … --new-epoch`; `kb sync`.
  6. Re-add by hand what is worth keeping: `kb show --data …/kb-k1`
     beside ` kb add … --why -`.
  7. Check: `kb show`; `kb show --shareable`; the store's key list
     holds `keys/1.private.age`.
  8. Start the watcher.
  9. Only then destroy the old log: the old data directory; the old
     credentials file; the old bucket with every object version and
     delete marker (the K1 guide turned versioning on); the old device's
     IAM user and key. The bucket script prints what it will delete and
     asks for the bucket name to be typed again. Look its `aws s3api`
     calls up in the CLI's own help; do not write them from memory.
  10. Never point `kb-k1` at the new bucket: the same vault enrolled it,
      so its unsealed log would merge in. Optional: a new vault key
      (`kb vault init`, a new KeePassXC entry), which makes that
      impossible.
  The guide also says what stays true after it: a value written in the
  clear and made private later is sealed by `reseal`, and its old
  plaintext stays in the log's history.
- [ ] **Step 3: Complete `docs/k2a-rulings.md`**: every `K2a-Rn` made
  while building; a "Deferred" list: the log index's per-event copy
  (correction 7), a CLI for levels, links, `valid`, `reseal` and
  `unseal`, the `valid` grammar check (K3), the epoch manifest and
  per-device wraps (K2b).
- [ ] **Step 4: Verify the whole branch.**
  `nix develop -c bun test` → all pass;
  `nix develop -c bun run typecheck` → clean;
  `nix develop -c bun run vectors && git diff --exit-code spec/` → no diff;
  `nix develop -c bun run demo` → `laptop and phone converged: true`;
  `nix build .#kb && ./result/bin/kb help` → usage text;
  `git diff main -- bun.lock bun.nix` → empty.
- [ ] **Step 5: Commit** `docs: K2a rulings, FORMAT revision note, the fresh-log guide`,
  then `agent-push` and `gh pr create` with the task list and the
  rulings in the body. Do not merge. Nothing in the guide is run by an
  agent.
