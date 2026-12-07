# Knowledge core: K2 revision (critique and revised design)

2026-12-06. A critical pass over how K2 is proposed to happen
(`2026-11-28-knowledge-core-design.md` §5.3, §5.11, §6, §7, §9, §10, as
amended earlier the same day from
`2026-12-06-temporal-knowledge-graph-research.md`) and over what K0 and
K1 built, made while one implementation and one device exist. Read for it: the design, both research rounds and both
plans; kb at main (925af00): `spec/FORMAT.md`, the K0 and K1 rulings, the
setup guide, and the model, fold, segment, keys, store, replica and cli
packages; `apps/phone/` (Pollen, Grove). "Decided" is the user's;
"proposed" is this revision's; §8 states the decisions once. The user
took D1–D5 as recommended on 2026-12-06. This is not the K2 implementation plan: that follows the
decisions.

## 0. Outcome

**The five changes that matter.**

1. **One core and two shells, not two folds (D1).** The "Kotlin fold" is
   in fact a second copy of everything that carries meaning: decoding,
   ids, the fold, the levels, the writer, then K3's queries and every
   later sub-project's logic, for the life of the project. Proposed: the
   TypeScript core stays the only implementation of meaning and runs on
   the phone in an embedded JavaScript engine; Kotlin does bytes, keys,
   storage, network and UI. kb's fold as built runs unchanged under
   QuickJS and passes all 38 vectors (§4.3).
2. **Private fields are sealed values (D2).** K1-D4's objection (a
   writer cannot know what the fold will call private) is answered by
   separating two things: *sealed* is the writer's static choice, *level*
   stays the fold's dynamic rule, and one rule joins them: a sealed value
   is always private. Sealing is asymmetric, so a locked phone still
   writes private fields as ordinary events; the "queue of encrypted
   private writes" disappears.
3. **Values are content; structure lives only in ids (D3).** That is
   what makes sealing sound, and it shows `ref` values to be a second,
   weaker edge mechanism next to links. Cut `ref`, the `type` override
   target and the link-only meaning of `inherit`. No event that can exist
   today uses any of them.
4. **Time adds one rule to the fold, not four.** Link properties and
   `valid` stay (decided). The one-at-a-time flag and overlap detection
   become one K3 query; "as known at heads H" is dropped until something
   asks; a model's proposals never write into a register the owner
   writes.
5. **K1's key distribution does not survive a second device.** In K1
   every device unwraps the vault's copy of the epoch key, so the vault
   file must visit every device at every epoch. K2 builds what design §6
   described (wraps published per device, enrolment by proxy) plus the
   vault-signed epoch manifest K1 deferred, desktop-side and tested
   before the phone exists.

**Decisions** (options and reasons in §8; user, 2026-12-06: all as recommended):

| | Decision | Recommended |
|---|---|---|
| D1 | What runs the fold on the phone | the TS core in an embedded engine, behind a measured gate; the Kotlin fold stays the fallback |
| D2 | How private fields get their own seal | sealed values under a per-epoch private key |
| D3 | Trim the K0 format while nothing uses the parts | cut `ref`, the `type` target, link-only `inherit` |
| D4 | The existing K1 log | start a fresh log after K2a if it holds trial data only |
| D5 | The phone's second factor | a biometric-bound key with no screen-lock fallback |

## 1. Verdict per idea

| Idea (where) | Verdict | Why |
|---|---|---|
| Links carry properties, before the phone work (§5.3, §5.11; decided) | **keep**, made precise | A property write's `object` names its *subject*: an object or a link (§3). The cost argument for "before" weakens under D1 (§2.6) |
| Bootstrap property `valid`, an interval string (§5.11) | **keep** | Data: the writer checks its grammar, K3's queries read it, the fold stores it |
| End vs retract (§5.11) | **keep** | A convention for the tray and CLI, not a rule |
| Relations marked one-at-a-time; "the projection flags overlapping intervals" (§5.11) | **reshape**: a K3 query, nothing before it | A flag the view must honour makes the fold parse intervals, against the bullet above it in §5.11. Cardinality over time is one check in K3's `conflicts` query |
| Transaction time is the log: `asOf` by HLC, `history` (§5.11) | **keep** (K3) | No data |
| "As known at heads H" (§5.11) | **cut** until something asks | The only reader of `parents`; agents get no history; "as written by T" serves the owner |
| Extraction: "interval closures as derived, private writes with provenance" (§5.11) | **reshape** | Not expressible: `PropertySet` has no provenance, and a register write would replace the owner's interval. A model never writes into a register the owner writes; it proposes derived links or ordinary objects, and the owner's confirmation is an ordinary write. Sub-project 4's to shape; the core adds nothing |
| Kotlin fold; a generator both test runners consume; Kotlin types from JSON Schema (§5.6, §7) | **cut** (D1) | §4 |
| Pollen replica syncing through S3 (§5.5, §7) | **keep**, in smaller steps | Directory store first, S3 after; incremental listing; an authenticated event cache instead of a mirrored store (§6, §7) |
| Per-field key indirection (§5.2, §6) | **reshape** (D2) | A `sealed` value variant; §5 |
| Second unlock "queues private writes encrypted" (§5.6) | **cut the queue** | Sealing needs only a public key: a private write made while locked is an ordinary event, synced at once |
| Revocation, quarantine, new epochs (§6, K1-D5) | **keep**, built desktop-side first | With the epoch manifest; §5.4 |
| Erasure by destroying per-object field keys (§9) | **reshape** | The unit of destruction is an epoch's private key; per-object keys stay possible behind the same field (§5.6) |

## 2. The primitive set

### 2.1 What the fold already is

Eight event kinds, five ideas: objects, properties, links, sensitivity
overrides, aliases. Under four of them lies one algebra: a group of
writes in which a write may cover earlier ones, and what is not covered
is live. `observed` on a separate remove event (objects, links) and
`supersedes` on the write itself (properties, overrides) are two
spellings of it; `liveWrites` and `observedIds` are its two
implementations. Aliases are the only other mechanism (last writer per
source, a cycle break). So the merge layer is already minimal in
mechanism. FORMAT §4.1 can say so in one definition (a wording change,
nothing on the wire). The questions are about what sits on top.

### 2.2 Links as objects?

Two forms, both rejected.

- **Full reification**: a link is an object of a relation type with
  `from` and `to` as ref properties. Creating a link becomes three
  events, so the fold needs an "incomplete link" state; the ends become
  registers that can conflict and be rewritten; `ref` values become
  load-bearing structure that could never be sealed; and the rules that
  make a link a link (hidden when an end is gone, private when an end
  is, provenance) stay special anyway.
- **One id space**: keep `LinkAdded` as the atomic constructor but make
  what it creates an object. This removes `LinkRemoved` and the `link`
  target and gives link properties for nothing. It adds: "an id is an
  object or a link according to its highest live create", and the
  question whether a link may be an end of a link (forbid it: a special
  case; allow it: levels and `hidden` recurse over a structure that can
  be cyclic). Two wire variants fewer, one or two fold rules more, and
  every link and sensitivity rule (R14, R25, §4.5, §4.6) re-reviewed.

Objects and links differ in kind: an object has identity and a type; a
link is a statement whose visibility and level derive from its ends. With
a property bag on each, kb is the labelled property graph (nodes and
edges, both typed, both with properties, edges never endpoints): the
model of the graph projection the design already chose (codemix/graph's)
and of ISO GQL (from memory). That is the stable minimum; anything
"purer" trades structural special cases for semantic ones.

### 2.3 One statement primitive?

A single `(id, subject, predicate, value)` statement, with qualifiers,
would unify property values and links (Datomic's datoms, Wikidata's
statements, whose unit is claim plus qualifiers plus references plus
rank). It would buy provenance and qualifiers on property values, and one
set algebra. It costs the proven fold: the rulings R4 to R27 with their
re-reviews, and all 38 vectors; and it moves a judgement into the fold
that does not belong there, since whether two live statements on one
predicate are a conflict depends on the predicate's cardinality, which is
schema. The research round reached the same verdict (its option d). No.

What each choice costs:

| Choice | The fold | The vectors | A second implementation |
|---|---|---|---|
| Link properties by the subject rule (§3) | one sentence in FORMAT §4.4, one in §4.6; a few dozen lines | all regenerate (links gain a field); three new | the same rule again |
| Links as objects, full | §4.3 and §4.5 merge; new rules for incomplete links and rewritten ends; every link rule in §4.6 restated | every link vector rewritten | a larger port and a second privacy review of new rules |
| One id space | one kind and one target fewer; one or two rules more | every link vector rewritten | about the same size as now |
| One statement primitive | rewritten whole | all rewritten | a port of a fold not yet proven |
| Cutting `ref` (§2.4) | R14, R20 and the recursion over values go | one named vector retired | less to port |

What the exercise does show is where the built model overlaps itself:

### 2.4 What is actually redundant

- **`ref` values next to links.** A ref-valued property is an edge with
  no id, no provenance and no level of its own, merged as a register;
  a link is an edge with all three, merged as a set. The fold carries two
  rulings and a vector only to keep refs from leaking (R14, R20,
  `sibling-private-ref`), the graph projection would have to treat refs
  as edges or leave them invisible to traversal, and no Bootstrap
  property, CLI command or planned sub-project uses one. Every use found
  (a Highlight's source, the parties of an n-ary fact) is a link.
- **The `type` target.** FORMAT §4.6 pools `{t:"type", T}` with
  `{t:"object", T}` in every rule that reads either, so they mean the
  same; but being two registers, a write on one cannot supersede a write
  on the other, which is a trap (a type made private through one cannot
  be lifted through the other).
- **`inherit`'s second meaning.** On a link it counts as shareable (the
  owner's confirmation); everywhere else it means "no override". A link
  confirmed with `shareable` behaves identically, since the ends and the
  relation are checked first.

### 2.5 The principle

**Values are content; structure lives only in ids.** Everything the fold
needs to place, order and level a write (subject, property, relation,
ends, covered ids, targets) is an id in the event's clear fields; a value
is a leaf the fold stores and never reads. Two exceptions exist and are
named: the two meta properties (`value_kind`, `default_sensitivity`),
which the fold and the writer read, and `ref`, which smuggles structure
into a value. Removing `ref` leaves only the first, and makes value-level
sealing (§5) sound: a sealed value can hide nothing the fold needs.
`list` stays; without `ref` it is plain content.

### 2.6 Resulting set

| Primitive | Events | Change |
|---|---|---|
| Objects (add-wins) | `ObjectCreated`, `ObjectRemoved` | none |
| Links (add-wins), with provenance | `LinkAdded`, `LinkRemoved` | gain a property bag |
| Properties (registers) on a subject | `PropertySet`, `PropertyCleared` | subject may be a link; values: `text`, `number`, `date`, `url`, `select`, `list`, `sealed` (new); `ref` cut |
| Sensitivity overrides | `SensitivitySet` | targets `value`, `object`, `link`; `type` cut; `inherit` means "none" everywhere |
| Aliases | `Aliased` | none |

Eight kinds before and after; one value variant and one target fewer,
one value variant more.

**Is `valid` a primitive?** No. It is a reserved property id so that
every replica's writer and query layer agree which property means
validity. The fold gives it no rule.

**On timing.** "Before K2" was decided because a fold change is cheapest
while one fold exists. Under D1 there is only ever one fold, so that
deadline goes away. Link properties still belong in K2a, for a different
reason: they touch the same sensitivity rules as sealing, and one
revision means one privacy review and one regeneration of the vectors.
Deferring them to K3 would cost nothing either.

**Provenance** stays on links. Several sources for one fact need no
format change if ever wanted: they are several live adds of one link id.
Property values have no provenance and need none in the core.

## 3. Format changes (K2a)

All to `spec/FORMAT.md` at header `v: 1`.

1. **Subject.** A property write's `object` names its subject: an object
   or a link. The register `(x, p)` shows on the object `x` and on the
   link `x`, whichever exist (honest writers never mint one id for both;
   the rule only has to be total). Links gain `properties` in the view,
   in the objects' shape.
2. **Levels on a link's register.** As for an object's, with "the link
   is shareable" in place of "the object is shareable". Link levels are
   computed before their properties'; nothing cycles.
3. **`valid`.** A new Bootstrap property (kind `date`, values default
   shareable) holding an interval string. The fold stores it.
4. **`sealed`.** `{t:"sealed", key, ct}`: `key` an opaque key id (today
   `e<n>`, epoch n's private key), `ct` the base64 of an age file whose
   plaintext is the canonical JSON of a non-sealed value. A register
   with any sealed live sibling is private. The fold never decrypts.
5. **Cuts.** `ref` from `Value`; `type` from `Target` (a type is
   addressed as `{t:"object"}`, and the writer accepts Bootstrap ids
   there); `inherit` is "no override" on every target.
6. **Keys** (§5.3): an epoch has two identities; store layout gains the
   private tier's wrapped copies.

**Old events.** A K1 log can hold only what `kb add` and `kb type add`
write: `ObjectCreated`, and `PropertySet` with `text` or `url` values.
None of the above touches their shape, their ids or how they fold.

**Old replicas.** `sealed` is a new value variant: an older replica
cannot decode the body, counts it undecoded and serves agents nothing
(R27), as intended. A link property is invisible to an older replica; it
shows less and leaks nothing, since no property narrows a link's level.
One item is misread rather than refused: `inherit` on a link, which a
pre-K2a build takes as shareable. Only one replica exists and it
upgrades with K2a; and a K2a log holds a sealed value from its first
"why", which such a build refuses whole.

**Vectors.** All regenerate (every link gains `properties`). New named
cases: a link property; one on a private link; an id that is both an
object and a link; a sealed sibling making a register private; a sealed
`default_sensitivity` not counting as unanimous; a derived link confirmed
with `shareable`. Retired: `sibling-private-ref`. One more directory
pins the sealing construction itself (identity, ciphertext, inner value).

## 4. One core or two

### 4.1 What the dual fold duplicates

"The Kotlin fold passing the conformance suite" names the smallest part.
A full replica in Kotlin is a second copy of the model, the fold and the
writer (about 2,400 lines of reviewed TypeScript today), then of K3's
queries (`asOf`, `history`, the interval grammar, `conflicts`), then of
whatever sub-projects 2 to 5 put behind "an RPC group mirrored in Pollen
in-process". Three things make that worse than its line count:

- **The levels are privacy rules.** K0 needed 27 rulings and several
  re-reviews to close leaks in one implementation. A second transcription
  has to reproduce each.
- **The vectors pin the fold, not the reader.** FORMAT §6 defines an
  event line's acceptance as "a reader just `JSON.parse`s the line": the
  TS reader accepts any line whose parse canonicalises to its id, so
  `1.0`, `1e3` and duplicate keys pass, by JavaScript's rules. A Kotlin
  reader that differs at such an edge holds a different event set, which
  is divergence before the fold runs. (If D1 goes to the dual fold,
  require lines to be byte-equal to their own canonical form.)
- **The writer has no vectors at all**: validation, `supersedes` over
  alias pools (R26) and, with §5, the sealing policy.

### 4.2 Options

| | Option | For | Against |
|---|---|---|---|
| a | **The TS core in an embedded JS engine; Kotlin shell** | one implementation of meaning, for K2, K3 and sub-projects 2 to 5; Effect stays the house style; convergence by construction; the vectors become a cheap regression run through the real engine | an engine in Pollen (about 1 MB of native code); an interpreter is 5 to 10 times slower than Bun (measured, §4.3); two runtimes to debug |
| b | Kotlin fold held by the vectors (current plan) | native speed and memory; nothing foreign in the app; a second implementation tests the spec | §4.1, permanently; every fold or query change lands twice |
| c | Kotlin Multiplatform as the one implementation | one source | the heart of the system leaves Effect and TypeScript; K0's fold is rewritten; JS and JVM number and string semantics under one source is the class of bug to avoid |
| d | A Rust (or Zig) core, wasm for TS, JNI for Kotlin | what CRDT libraries do | discards K0's fold and the house style; needs the NDK and a third toolchain in a build that has neither |
| e | A thin phone that syncs a projection | no fold on the phone | the phone's own captures would not appear in its own graph until a desktop folds them, or the phone overlays them, which is a second fold again. Fails "sort the tray on the phone, offline" |

Prior art is one-sided. Automerge was pure JavaScript and was rewritten
in Rust with per-platform wrappers for 2.0, so that "the core CRDT logic
is identical across all platforms"
([Automerge 2.0, 2023-01](https://automerge.org/blog/automerge-2/)).
Matrix moved its clients onto one Rust implementation because "each
client SDK ended up implementing its own independent state machine and
glue for E2EE, leading to a needlessly large attack & bug surface"
([matrix.org, 2022-05-16](https://matrix.org/blog/2022/05/16/independent-public-audit-of-vodozemac-a-native-rust-reference-implementation-of-matrix-end-to-end-encryption/)).
Mozilla built UniFFI for "consolidating business logic in a single Rust
library while targeting multiple platforms"
([uniffi-rs](https://mozilla.github.io/uniffi-rs/latest/)). Joplin's
desktop, CLI and mobile apps share one TypeScript back end, the mobile
one on Hermes
([architecture](https://joplinapp.org/help/dev/spec/architecture/));
Anytype's Android app embeds its Go core (research round 1, §1). Two
implementations are normal for a *format* (age, Git); nobody who can
avoid it keeps two of the *merge semantics*. Closest to home: routelab's
mobile app already runs graph-eventstore on Effect 4 on phones, over
MMKV.

### 4.3 Evidence

A probe, not a benchmark: `packages/fold` and `packages/model` from kb
main, bundled with `bun build --target=browser` and a driver that folds
the committed vectors and synthetic logs (items with a name, a rename, a
url, a why and a link each), run under nixpkgs' `qjs` on butternut
(i7-12700H, one thread). The only addition was a 35-line `TextEncoder`
and `TextDecoder` shim, which Effect touches at load.

- **All 38 vectors pass under QuickJS**, in both event orders, full and
  shareable view, with the fold's source unchanged.
- The core bundle (fold, model and what they use of Effect 4.1.5) is
  0.41 MB minified.

| 50,005 events (8,334 items, 8,333 links) | Bun 1.3 | QuickJS 2026-06-04 | quickjs-ng 0.18 |
|---|---|---|---|
| decode every body (Effect Schema) | 87 ms | 957 ms (19 µs/event) | 1,080 ms |
| `project` | 59 ms | 324 ms | 401 ms |
| `shareableView` | 4 ms | 16 ms | 19 ms |
| view to JSON text (11.3 MB) | 37 ms | 186 ms | 158 ms |

Every row is linear in events (10,003 and 25,003 were measured too).
Peak memory of the whole QuickJS run, which holds raw events, decoded
bodies, the view, its JSON text and a parsed copy at once, was 170 MB.

Reading: at the design's own scale ("a few thousand items", so 10 to 25
thousand events) a full re-projection is 70 to 180 ms on this desktop
under an interpreter. A phone core is perhaps two to three times slower,
which is unmeasured and is why the first step on the phone is a gate
(§7). The numbers also show two things to fix regardless of D1:
`State.add` copies its bucket on every event (quadratic: under
quickjs-ng 10,000 events took 1.1 s through `addAll` against 0.2 s
decoded directly), and `project` runs whole on every writer command.

### 4.4 The cut: meaning once, bytes per platform

- **Core** (TypeScript, one implementation, pure and synchronous at its
  boundary): event lines in, accepted events or a reason out (shape,
  canonical form, id, author rule); the fold and the views; the writer's
  planning (validation, `supersedes` and `observed`, the sealing policy,
  the clock) as a function from state and command to events; every
  trust *decision* (which enrolment stands, which epoch is current,
  which segment is quarantined: these decide what enters the fold, so
  they must agree everywhere); every JSON byte layout, including the
  bytes a signature covers; later, K3's queries.
- **Shell** (Effect services on Bun as built; Kotlin on Android): files,
  the remote, the binary frame layout, zstd, age, hashing, signing and
  verifying, key custody, the clock and randomness, the local cache, the
  UI or API.

The interface between them is the frame plaintext: lines of canonical
JSON. **Kotlin decides nothing about kb's wire JSON and builds none of
it**: events, sidecars and trust records are parsed and laid out by the
core; the shell computes (hashes, signatures, age, zstd) and reads the
core's answers. That is the design's own layering ("each box behind a
port") applied to the phone, where today it stops at the language
border.

What stays dual, by necessity, is the byte envelope of FORMAT §6 to §8,
because keys on Android live in the Keystore. It is a format, it changes
rarely, and it has vectors already (`spec/vectors/segment`, `keys`). On
Android it needs two libraries: an age implementation
([kage](https://github.com/android-password-store/kage) 0.3.0: API 26,
Apache-2.0 or MIT) and
[zstd-jni](https://github.com/luben/zstd-jni) (an AAR on Maven Central,
BSD). The engine is a third: QuickJS through
[quickjs-kt](https://github.com/dokar3/quickjs-kt) (Apache-2.0, still
alpha; it documents an Android and a desktop-JVM artifact, so `phone-app
test` can run the vectors through the real engine on butternut) or
through [Zipline](https://github.com/cashapp/zipline)'s binding
(Apache-2.0, Cash App's; built around Kotlin/JS, its plain QuickJS class
from memory). All ship prebuilt; the build needs no NDK. The engine sits
behind one small Kotlin interface (load the bundle, call it, close it),
so the choice is the gate's.

Jetpack's JavaScriptEngine (the WebView's engine in a sandboxed process,
[stable 1.1.1](https://developer.android.com/jetpack/androidx/releases/javascriptengine))
would be faster and add no native code, but it depends on the device's
WebView, moves plaintext to another process, and cannot run in JVM
tests. It is the second choice; V8 in-process
([Javet](https://github.com/caoccao/Javet), tens of MB, from memory) the
third.

### 4.5 Risks, and what would change the recommendation

- **Speed or memory on the phone.** Gate at the first step of K2d; the
  levers are a persisted cache of the decoded state and view (needed on
  the phone anyway, §6), then per-entity re-projection (K3's live queries
  need it anyway), then a JIT engine. If all fail, the Kotlin fold: the
  spec, the vectors, K2a and K2b are exactly what that port needs, so
  only the gate step is lost.
- **What the probe did not cover.** Decoding and the fold ran; the
  writer did not. Its planning is pure only after K2c pulls it out from
  under the Effect services (clock, randomness and hashing become the
  host's), so that half is an assumption until K2c's tests run under
  `qjs`.
- **Private text in the engine.** With §5 the core never needs a private
  value's plaintext to fold; it sees it only while planning a write the
  owner has just typed. Unsealing for display happens in the shell.
- **Memory next to the keyboard.** The core is created by kb screens and
  the sync worker, never by the IME service.
- **Taste.** "No JavaScript in Pollen" is a legitimate answer. It buys
  §4.1.

### 4.6 What the conformance suite becomes

Still the contract, checked three ways: by `bun test` against both TS
folds (as now); by running the bundle under `qjs` in kb's own tests; by
running it through the phone's engine in `phone-app test`. A native port
remains possible later and would be held by the same files.

## 5. Private fields: sealing and the second unlock

### 5.1 What is required

The design (§5.6, agreed) wants: private fields behind a second unlock;
locked, the phone still captures, shows shareable fields and syncs; a
stolen phone exposes private fields only if that unlock is also broken.
The last clause makes the gate cryptographic. K1 encrypts whole segments
under one epoch key, which the locked phone must hold to sync, so
anything readable with that key is readable while locked. Private values
therefore need a key the locked phone does not have.

### 5.2 The answer to K1-D4

K1-D4: "a value's level is decided by the fold and can change after the
write, so a writer cannot know what to seal." True, and it stops
mattering once two questions are kept apart:

- **Level** (dynamic, computed): may this value reach a commercial agent?
- **Sealed** (static, chosen at write time): is this value's plaintext
  under a second key?

One rule joins them: **a sealed value is private, always.** It is one
more private-wins input, so it can only narrow. Consequences:

- *Private at write time* is something the writer can compute: the level
  the register would have if the value were written in the clear, by the
  fold it already runs. Policy (in the core, not the fold): seal iff
  that level is private, except the two meta properties the fold reads.
- *Shareable, later made private*: the old plaintext stays under the
  segment key in history. It was shareable when written. New writes
  seal; a `reseal` command rewrites the current value.
- *Private, later shared*: an override alone no longer shares a sealed
  value; sharing rewrites it in the clear, which needs the unlock. To
  publish a private note you must be able to read it.
- The agent surface never touches a private key. A replica holding only
  the segment key can serve the shareable view and cannot leak a sealed
  field even if its host is compromised. That is a future deployment
  option for agent hosts (design §3.3), not K2 work, but it comes free.

Sealing whole events instead was rejected: the fold would not know a
sealed write's subject or what it covers, so the graph would depend on
whether the device is unlocked.

### 5.3 Construction and keys

- A sealed value is an **age file to the epoch's private recipient**,
  inside the event (§3 item 4). No new primitive: age is already on both
  sides; about 200 bytes of overhead per value
  ([age spec](https://github.com/C2SP/C2SP/blob/main/age.md), derived).
  Sealing needs the recipient only, so it never needs an unlock.
- **An epoch has two identities**: *segment* (opens segments, as now) and
  *private* (opens sealed values). Each is wrapped separately per device
  and to the vault, so a device may be given the segment tier alone.
  Both rotate together on revocation.
- `key` names the private key a value was sealed to. A reader without it
  shows the value as locked.
- **Ports**: `seal(key, bytes)` and `open(key, ciphertext)`, the second
  answering "locked" when the identity is absent. The fold's view keeps
  sealed values as they are, so it is the same on every replica, locked
  or not; the owner's API opens them on the way out.

### 5.4 Trust for a second device (replaces K1's shortcut)

In K1 a device obtains the epoch key by unwrapping the *vault's* copy
with the vault identity, so the vault file must be on the device at
enrolment, and would have to visit every device again at every
rotation. For a phone that is the wrong direction. Proposed, and close to
what design §6 first described:

- **Epoch manifest**, vault-signed: `{epoch, segment_recipient,
  private_recipient}`. It states which epochs exist and to whom to
  encrypt. This is the item K1-R22 deferred, and it replaces K1-R20's
  device-signed vault copies as the way a planted key is refused: a
  device adopts an unwrapped identity only if its recipient is the
  manifest's.
- **Wraps published by the epoch's creator** under its own prefix, one
  per enrolled device per tier. Creating an epoch needs the vault once,
  on one desktop.
- **Enrolment by proxy**: a desktop holding the vault file signs the new
  device's enrolment and publishes its wraps of every epoch. The new
  device receives its enrolment, the pinned vault public key and its
  remote settings over a local channel (a QR code or a file), and stores
  the enrolment under its own prefix. The vault never touches the phone.
- **Revocation** as designed: a vault-signed record naming the device
  and its last sequence number, later segments quarantined, a new epoch
  for the rest.

All of it is testable desktop-side with the existing in-process replicas
before any Kotlin exists (K2b).

### 5.5 The phone's gate (local policy, no format)

Grove already does the essential move: it seals to a public key whose
private half the Keystore will use only after authentication, "so
recording never depends on unlock". For kb:

| Secret on the phone | Kept under |
|---|---|
| device signing key (P-256) | Keystore, no user authentication: background sync signs |
| device age identity | a Keystore AES key that requires authentication |
| segment identities, S3 credentials, the event cache | a Keystore AES key that does not |
| private identities, the private search index (K3) | the authenticated key |

The device age identity is software X25519 wrapped by a Keystore key:
Keystore key agreement on Curve25519 exists only from API 33
([KeyAgreement](https://developer.android.com/reference/javax/crypto/KeyAgreement)),
never in StrongBox
([Keystore](https://developer.android.com/privacy-and-security/keystore)),
and the apps' floor is API 31. So: enrolment and each new epoch need one
unlock (rare); a session unlock releases the private identities into
memory; locked, everything else works. If the authenticated key is
invalidated (a new fingerprint, the lock removed), the phone re-enrols as
a new device; nothing is lost, since the log is elsewhere. Which
authenticator counts is D5.

### 5.6 Erasure

Design §9 keeps erasure open and asks only that the format not close it.
With sealing, the unit that can be destroyed is **an epoch's private
identity**: write fresh sealed copies of what is to be kept under a new
epoch, then destroy the old private identity everywhere (devices, the
remote's wrapped copies, the vault's). Everything sealed to it, history
included, is then unreadable wherever the log was copied, as long as no
copy of that identity's wraps survives beside it: a handful of small
files, the vault's copy being the one to remember. It is a rare,
deliberate, owner-run procedure, like the diary's purge: the store port
never deletes and a device's S3 policy cannot, so the destroying is done
with the owner's own role. It needs nothing beyond K2 in the format.
Finer grain (a key per object, in a keyring that can forget) would only
make it cheaper, and fits behind `key` without a format change. What
this does not cover: values written unsealed. Erasing those means
rewriting the log (snapshots), as before.

**When.** Queryable history raises the stakes of leaving "why" texts
unsealed, and they are written unsealed today. So the format part lands
first, in K2a, before any phone work, and soon; the gate itself is the
last step of K2d. That is also the argument for D4.

### 5.7 Rejected

| Alternative | Why not |
|---|---|
| Symmetric field key, private writes queued until unlock (the design's sketch) | a queue is state outside the log: captures made while locked are not synced, and are lost with the phone |
| Gate the whole epoch key behind the unlock; no format change | locked, the phone ingests nothing from other devices; no erasure path, so the format change comes later anyway; no tiering |
| Hide private fields in the UI only | fails "only if that unlock is also broken" |
| Seal to each device's own recipient | a device enrolled later could not read older values |
| Per-object keys and a keyring now | a second, mutable, synced store with deletes, for a need the user has left open |
| HPKE instead of age | smaller values; a new primitive in two languages for bytes that do not matter at this scale |

## 6. K0 and K1 as built: what is heavier than needed

| As built | Verdict | Action |
|---|---|---|
| `ref` values, R14, R20 | redundant with links; cannot coexist with sealing | cut (D3) |
| `type` target pooled with `object` | redundant, and a trap | cut (D3) |
| `inherit` meaning shareable on links | a special case for nothing | make uniform (D3) |
| `parents` (the causal DAG) | hashed into every header, never read by the fold; `supersedes` and `observed` carry the causality | keep (existing events pin it); build nothing on it |
| `State.add` copies a bucket per event; `project` whole per writer command | quadratic load, linear write cost | fix `add` in K2a; keep `project` batch until measured |
| Reference fold beside the production fold | the spec's check on itself | keep |
| One segment per writer command (K1-D7) | 2 to 4 segments, each with its sidecar, per `kb add`; thousands of tiny files | one segment per command batch (K2a; already deferred to K2) |
| Opening verifies every stored segment (a signature and an X25519 per segment) | fine for a desktop service kept open; too slow for an app's cold start | phone: an authenticated local cache of accepted events and the view, not a mirror; desktop: `kb watch` keeps the replica open (deferred item) |
| Sync lists all of `raw/` on every pass | cost grows with the log, paid every few seconds | list incrementally per device (the date is in the key) |
| Vault file on every device, every epoch | does not scale to a phone | §5.4 |
| Device-signed vault copies (K1-R20) | a workaround for the missing manifest | superseded for new epochs by the manifest |
| "Byte-compatible with attn" | nominal: the frame kind, sidecar ids and key names already differ, and the code is a copy | stop treating it as a constraint; design §9's question on a shared library closes as "no" |
| zstd inside every age frame | no gain on frames of a few hundred bytes; costs Android a native library | keep: existing segments pin the reader |
| Linux-only lock, realpath checks, enrol recovery, CLI parsing | desktop polish | stay deferred; not K2 |

## 7. Work order

Each step ends in something that runs and is tested, and none is redone
by a later one. K2a and K2b are TypeScript only.

- **K2a, the format revision.** In order: the cuts (the fold gets
  smaller first); link properties and `valid`; sealed values with the
  private tier on the one desktop (ports, writer policy, `reseal` and
  share-by-rewrite); one segment per command batch and the `State.add`
  fix. One revision of FORMAT.md, one regeneration of the vectors, a
  rulings file. *Test*: laws, reference fold, vectors; the no-plaintext
  test extended: a sealed marker is absent even from a segment decrypted
  with the segment key alone.
- **K2b, a second device, desktop-side.** Epoch manifest, wraps per
  device, enrolment by proxy; then revocation, a new epoch, quarantine.
  Its decisions are written as pure functions over verified records, so
  K2c only has to move them. *Test*: in-process replicas: a device joins without ever holding the
  vault key; a rotation reaches every remaining device; a revoked device
  reads nothing written after, and its late segments are quarantined
  alike everywhere. Then a second real data directory.
- **K2c, the core as a library.** The pure core pulled out from under
  the Effect services (no behaviour change; the K0 and K1 suites pass
  untouched); the bundle with its JSON interface; the vectors run under
  `qjs`; a flake output. Independent of K2b.
- **K2d, the phone shell**, a Gradle module beside Pollen:
  1. *Engine and bridge, the gate.* Load the bundle, run every vector
     through it in `phone-app test`, measure on the phone. Proposed
     thresholds at 25,000 events: re-projection within 1 s, a full
     decode within 3 s, 150 MB peak. Miss them: try a JIT engine, then
     fall back to the Kotlin fold.
  2. *Read path*: frames, zstd, age, sidecar and enrolment checks, epoch
     unwrap, against the committed segment and key vectors and one
     store fixture written by the TS replica.
  3. *Keys and enrolment*: Keystore keys; the proxy's bundle.
  4. *Cache and sync, read-only*: a directory remote first. The phone
     shows the desktop's graph on a diagnostic screen.
  5. *Write path*: plan, seal a segment, sign, upload. Convergence both
     ways, with a store fixture in each direction.
  6. *S3 and background sync*: SigV4 over OkHttp, incremental listing,
     WorkManager.
  7. *Second unlock*: the gate of §5.5; sealed writes while locked;
     unsealing on display.

K2 delivers a replica and a diagnostic screen. Capture and the tray are
sub-project 2 and start as mockups.

**If D1 goes to the dual fold**: K2c becomes the Kotlin model, fold and
writer, written from FORMAT.md after K2a, checked against the vectors
plus a few thousand generated cases exported by the TS suite, with
canonical-form lines required (§4.1); K2d loses its step 1.

**K3** is unchanged in scope, with three notes: the cardinality and
overlap check and the interval grammar live there, once; the owner's API
opens sealed values and the agent's cannot; the phone's index of private
text sits behind the gate.

## 8. Decisions

All five taken as recommended by the user on 2026-12-06.

**D1. What runs the fold on the phone.**
(a) The TS core in an embedded engine, Kotlin shell: §4. (b) A Kotlin
fold held by the vectors: the current plan, listed in design §10 as
Claude's call and not yet reviewed. *Recommended: (a)*, with the gate in
K2d and (b) as the fallback. The fold is where both "two replicas, two
graphs" and "a private field shown" can go wrong, and it will keep
changing through K3 and four more sub-projects; one implementation
removes that class of failure, where two only test for it.

**D2. How private fields get their own seal.**
(a) Sealed values under a per-epoch private key: §5. (b) Gate the whole
epoch key: no format change, but the locked phone sees nothing new from
other devices, and erasure still needs the format change later. (c) UI
only: not what was agreed. *Recommended: (a)*, landing in K2a, because
every "why" written before it stays unsealed in history.

**D3. Trim the K0 format now.**
Cut `ref` values, the `type` target and the link-only `inherit`, or keep
them. *Recommended: cut all three.* No existing event can contain them;
each removes a rule from the privacy-critical part of the fold; `ref`
cannot coexist with sealing; any of them can return later as a new
variant, which older replicas refuse safely.

**D4. The existing K1 log.**
(a) After K2a, start a fresh log (a new data directory, device id,
epoch and bucket; the vault key can stay) and re-add what the old one
held: it can hold only objects with a name, a url and a why, and type
names. (b) Keep the log: its earlier "why" texts stay unsealed under the
segment key for good.
*Recommended: (a) if it holds trial data only.* Only the user knows.

**D5. The phone's second factor.**
(a) A Keystore key bound to strong biometrics, with no screen-lock
fallback; a changed fingerprint means re-enrolling the phone. (b)
Biometrics or the screen lock: more forgiving, but the screen-lock
secret then opens private fields, which is not "separate from the screen
lock". (c) An app passphrase: independent of the device, as strong as
the passphrase against someone holding the phone's storage.
*Recommended: (a)*, with a session of a few minutes as in Grove.

## 9. Still open, low stakes

- **The interval grammar**: a small pinned profile of EDTF (year, month
  or day precision; open end `..`; unknown end; approximate `~`) or
  plain ISO dates. Decided with K3's queries; one parser either way.
- **Seal policy at the edges**: by default a private type's names are
  sealed too, so a locked phone shows such objects as locked rows. The
  alternative, sealing only values of properties that default private,
  is a writer policy and can change without touching the format.
- **Where the phone shell lives**: proposed as a Gradle module in
  `apps/phone/` (public, like Grove's formats), with the core bundle
  passed in by `phone-app` from the kb flake input, as the sherpa AAR
  is, and the kb screens absent when it is not there.
- **Segment-tier replicas on agent hosts**, and per-object keys: enabled
  by §5, decided when wanted.

## Sources

- kb (private): `spec/FORMAT.md` §1 to §8, `docs/k0-rulings.md`,
  `docs/k1-rulings.md`, packages at main 925af00. nixconf:
  `apps/phone/grove` (`EntryCipher.kt`, `DeviceKeys.kt`),
  `2026-11-28-voice-diary-design.md` §5.15,
  `2026-11-28-knowledge-system-research.md`,
  `2026-12-06-temporal-knowledge-graph-research.md`.
- One core: [Automerge 2.0](https://automerge.org/blog/automerge-2/);
  [vodozemac audit post](https://matrix.org/blog/2022/05/16/independent-public-audit-of-vodozemac-a-native-rust-reference-implementation-of-matrix-end-to-end-encryption/);
  [UniFFI](https://mozilla.github.io/uniffi-rs/latest/);
  [Joplin architecture](https://joplinapp.org/help/dev/spec/architecture/).
- Engines: [QuickJS](https://bellard.org/quickjs/);
  [quickjs-kt](https://github.com/dokar3/quickjs-kt);
  [Zipline](https://github.com/cashapp/zipline);
  [JavaScriptEngine guide](https://developer.android.com/develop/ui/views/layout/webapps/jsengine)
  and [releases](https://developer.android.com/jetpack/androidx/releases/javascriptengine).
- Envelope on Android: [kage](https://github.com/android-password-store/kage);
  [jagged](https://github.com/exceptionfactory/jagged) (Java 21, so not
  for Android); [zstd-jni](https://github.com/luben/zstd-jni);
  [age v1](https://github.com/C2SP/C2SP/blob/main/age.md);
  [Android Keystore](https://developer.android.com/privacy-and-security/keystore);
  [KeyAgreement algorithms](https://developer.android.com/reference/javax/crypto/KeyAgreement).
- Statements: [Wikidata, Help:Statements](https://www.wikidata.org/wiki/Help:Statements);
  [EDTF](https://www.loc.gov/standards/datetime/).
