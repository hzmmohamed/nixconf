# Knowledge core, plan 1 (K0): converging replicas in one process

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** The kb event schema, canonical encoding, the fold (graph CRDT
merge rules) and in-memory log, writer, transport and replicas, proven to
converge by property tests, with conformance vectors for the later Kotlin
fold.

**Architecture:** The CRDT state is a grow-only set of content-addressed
events; every merge rule (add-wins objects and links, multi-value
properties via explicit `supersedes`, private-wins sensitivity, aliases)
is evaluated by a pure `project(state)` into a `GraphView`. Because the
state is a set union and `project` reads the set, order and duplication
cannot matter; tests check it anyway against a sort-then-apply reference.
Ports (`EventLog`, `Transport`) are Effect services with in-memory layers.

**Tech Stack:** Bun, TypeScript (strict), Effect 4.1.5 (`effect`,
`effect/crypto` Digest, `effect/Arbitrary` property checks), `bun:test`.

**Spec:** `docs/plans/2026-11-28-knowledge-core-design.md` (nixconf),
§5.2–5.4, §5.5 (log and transport ports only), §5.8 (command names),
§5.9, milestone K0 (§7).

## Global Constraints

- New private repository at `~/work/personal/kb`, laid out like attn
  (`~/work/personal/attn`): Bun workspaces `packages/*`, `bunfig.toml`
  with `[install] exact = true`, `tsconfig.base.json` copied from attn,
  `flake.nix` (flake-parts, nixos-26.05, devShell with `bun`,
  `typescript`, `jq`), `alejandra` formatter.
- `effect` pinned to exactly `4.1.5` (attn's version); no other runtime
  dependencies in K0.
- Tests use `bun:test` with `effect/Arbitrary.checkEffect` for property
  tests (attn's convention; the spec's `@effect/vitest` mention is
  replaced by this, since the stack is Bun).
- Services: `class X extends Context.Service<X, Shape>()("kb/X") {}`,
  implementations via `Layer.effect` / `Layer.succeed`; errors crossing a
  port are `Schema.TaggedError`.
- No real data, keys or hostnames in the repo; test strings are invented.
- The repo has no remote in K0; commit locally (the user adds a remote).
- Every package exports from `src/index.ts`; tests live in
  `packages/<pkg>/test/`.

## Review Focus

1. A "why" with Arabic, emoji, combining marks, CRLF and a trailing space
   must round-trip byte-for-byte and keep its id → test in Task 2.
2. A replica whose wall clock is hours behind, receiving an event from the
   future: its next HLC must still be greater → test in Task 1.
3. The same event delivered twice (sync retry) changes nothing, and
   `append` reports it as already present → tests in Tasks 6 and 8.
4. An object removed and re-created concurrently, with a link to it:
   object exists, link visible; remove that observed only the first
   create hides it again only for that create → test in Task 4.
5. An event from a newer replica (unknown kind, or a known kind with an
   extra field) is kept, synced, keeps its id, and is skipped by the
   fold → tests in Tasks 3 and 9.

---

## File structure

```
kb/
  flake.nix  package.json  bunfig.toml  tsconfig.base.json  tsconfig.json
  spec/FORMAT.md                      canonical encoding + event format, normative
  spec/vectors/*.json                 golden ids and golden event sets → expected views
  packages/model/src/
    Ids.ts          ObjectId (UUIDv7), EventId (sha256 hex), ReplicaId, LinkId
    Hlc.ts          Hlc schema, order, HybridClock service
    Canonical.ts    canonical JSON encoding of a JSON value
    Value.ts        tagged property values
    Event.ts        header, body kinds, RawEvent, eventId, decodeBody
    Bootstrap.ts    fixed meta-schema ids and starting types/properties
  packages/fold/src/
    State.ts        grow-only event set, indexes
    Project.ts      project(state) → GraphView (objects, links, properties)
    Sensitivity.ts  effective levels, shareableView
    Alias.ts        alias resolution
    View.ts         GraphView types + canonical toJson
    Reference.ts    sort-then-apply reference fold (tests only export)
  packages/replica/src/
    EventLog.ts     port + memory layer
    Writer.ts       commands → events
    Transport.ts    port + memory layer
    Replica.ts      replica = log + writer + sync
  packages/*/test/*.test.ts
  scripts/vectors.ts                  regenerates spec/vectors
```

---

### Task 1: Repository, ids and the hybrid logical clock

**Files:**
- Create: `flake.nix`, `package.json`, `bunfig.toml`, `tsconfig.base.json`, `tsconfig.json`, `.gitignore`, `README.md`
- Create: `packages/model/package.json`, `packages/model/tsconfig.json`, `packages/model/src/{Ids,Hlc,index}.ts`
- Test: `packages/model/test/Ids.test.ts`, `packages/model/test/Hlc.test.ts`

**Interfaces:**
- Produces:
  - `ObjectId`, `LinkId`: branded `Schema.String` matching UUIDv7 (`/^[0-9a-f]{8}-[0-9a-f]{4}-7[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/`).
  - `ReplicaId`: branded string `/^[a-z0-9-]{1,64}$/`.
  - `EventId`: branded string `/^[0-9a-f]{64}$/`.
  - `makeUuid7: Effect<string, never, never>` using `Clock` and `Random` (deterministic under a seeded `Random` and `TestClock`).
  - `Hlc = Schema.Struct({ ms: Schema.Int (0 ≤ ms ≤ 2^53-1), c: Schema.Int (0 ≤ c ≤ 2^31-1), r: ReplicaId })`; `Hlc.order: Order<Hlc>` by `ms`, then `c`, then `r` (string compare).
  - `class HybridClock extends Context.Service<HybridClock, { tick: Effect<Hlc>; observe: (remote: Hlc) => Effect<void> }>()("kb/HybridClock")`; `HybridClock.layer(replica: ReplicaId)`.

- [ ] **Step 1: Scaffold the repo** (`git init`, files above, `bun install`), mirroring attn's root files; devShell from attn's minus `age` and `awscli2`.
- [ ] **Step 2: Write failing tests**
  - `Ids.test.ts`: `"uuid7 is well-formed and time-ordered"`: two ids minted at `TestClock` 1000 and 2000 ms both decode as `ObjectId` and sort `a < b`.
  - `Hlc.test.ts`:
    - `"tick is strictly increasing at a frozen clock"`: 3 ticks at ms 5 → `c` = 0, 1, 2.
    - `"tick follows the wall clock"`: tick at 5, advance to 9, tick → `{ms: 9, c: 0}`.
    - `"observe a remote from the future"` (Review Focus 2): local wall 1_000, observe `{ms: 3_600_000_000, c: 4, r: "b"}`, tick → `ms` 3_600_000_000, `c` 5; and `Hlc.order` puts it after the remote.
    - `"order breaks ties by replica"`: `{1,0,"a"} < {1,0,"b"}`.
- [ ] **Step 3: Run** `bun test packages/model` → FAIL (modules missing).
- [ ] **Step 4: Implement** `Ids.ts`, `Hlc.ts` (standard HLC: `ms' = max(wall, last.ms, remote.ms)`; `c` increments when `ms'` equals the previous maximum, else 0).
- [ ] **Step 5: Run** `bun test packages/model && bun run typecheck` → PASS.
- [ ] **Step 6: Commit** `feat(model): repo scaffold, ids, hybrid logical clock`.

### Task 2: Canonical encoding and event ids

**Files:**
- Create: `packages/model/src/Canonical.ts`, `spec/FORMAT.md`
- Test: `packages/model/test/Canonical.test.ts`

**Interfaces:**
- Produces:
  - `type Json = null | boolean | number | string | ReadonlyArray<Json> | { readonly [k: string]: Json }`
  - `canonicalize(value: Json): string`: object keys sorted by UTF-16 code units (`Array.prototype.sort` default), no whitespace, strings via `JSON.stringify` (no normalisation: text is kept verbatim), numbers only as safe integers; throws `CanonicalError` (`Data.TaggedError`) on non-integers, non-safe integers, `undefined`, or non-ASCII object keys.
  - `canonicalBytes(value: Json): Uint8Array` (UTF-8 of the above).

- [ ] **Step 1: Write failing tests**
  - `"keys are sorted, no whitespace"`: `{b:1,a:[true,null,"x"]}` → `{"a":[true,null,"x"],"b":1}`.
  - `"text is verbatim"` (Review Focus 1): the string `"ليه؟ 🙂 é\r\nend "` round-trips through `JSON.parse(canonicalize(...))` unchanged, and `canonicalBytes` of `{t:"text",v:<that>}` has SHA-256 hex equal to the value pinned in the test (compute once, then pin).
  - `"floats are rejected"`: `canonicalize(1.5)` throws `CanonicalError`.
  - `"non-ascii keys are rejected"`: `{"é":1}` throws.
- [ ] **Step 2: Run** → FAIL.
- [ ] **Step 3: Implement** `Canonical.ts`; write `spec/FORMAT.md` §1 "Canonical JSON" stating exactly these rules (it is the Kotlin implementer's contract).
- [ ] **Step 4: Run** → PASS.
- [ ] **Step 5: Commit** `feat(model): canonical JSON encoding`.

### Task 3: Values, events and unknown kinds

**Files:**
- Create: `packages/model/src/Value.ts`, `packages/model/src/Event.ts`
- Test: `packages/model/test/Event.test.ts`

**Interfaces:**
- Consumes: Task 1 ids and `Hlc`; Task 2 `canonicalBytes`.
- Produces:
  - `Value` = tagged union on `t`: `{t:"text",v:string}`, `{t:"number",v:string}` (decimal string `/^-?\d+(\.\d+)?$/`, never a JSON float), `{t:"date",v:string}` (ISO 8601 date or UTC date-time), `{t:"url",v:string}`, `{t:"select",v:string}`, `{t:"ref",v:ObjectId}`, `{t:"list",v:ReadonlyArray<Value>}`.
  - `ValueKind = "text"|"number"|"date"|"url"|"select"|"ref"|"list"`.
  - `Level = "private"|"shareable"|"inherit"`.
  - `Target` = `{t:"value",object,property}` | `{t:"object",object}` | `{t:"link",link}` | `{t:"type",type}`.
  - `Provenance` = `{t:"owner"}` | `{t:"derived",from:EventId}`.
  - `Body` = tagged union on `k`:
    - `ObjectCreated {object, type}`
    - `ObjectRemoved {object, observed: EventId[]}`
    - `PropertySet {object, property, value: Value, supersedes: EventId[]}`
    - `PropertyCleared {object, property, supersedes: EventId[]}`
    - `LinkAdded {link, from, relation, to, provenance}`
    - `LinkRemoved {link, observed: EventId[]}`
    - `SensitivitySet {target, level, supersedes: EventId[]}`
    - `Aliased {from, to}` (ids of Type, Property or Relation objects)

    (`object`, `type`, `property`, `relation`, `from`, `to` are `ObjectId`s.)
  - `Header = {v: 1, parents: EventId[] (sorted, unique), replica: ReplicaId, hlc: Hlc}`.
  - `RawEvent = {id: EventId, header: Header, body: Json}`: what logs store and sync. The body stays raw JSON so unknown kinds and unknown fields survive.
  - `eventId(header: Header, body: Json): Effect<EventId, never, Digest.Digest>` = SHA-256 hex of `canonicalBytes({header, body})`.
  - `makeRawEvent(header, body: Body): Effect<RawEvent, never, Digest.Digest>`.
  - `decodeBody(raw: RawEvent): Option<Body>`: `None` for an unknown `k`; known kinds decode with extra fields ignored (`onExcessProperty: "ignore"`).
  - `verifyId(raw): Effect<boolean, never, Digest.Digest>`.
  - No `signature` field in K0: the id excludes it by construction, and K1
    adds a device signature over the id outside the hashed content.

- [ ] **Step 1: Write failing tests**
  - `"id is stable"`: a fixed `ObjectCreated` with fixed header → id equals the pinned hex.
  - `"parents order does not matter to callers"`: `makeRawEvent` sorts and dedups `parents`; two inputs with permuted parents → same id.
  - `"unknown kind survives"` (Review Focus 5): `{k:"Pinned", object:…}` → `decodeBody` is `None`; `verifyId` true; JSON round-trip of the `RawEvent` keeps the body equal.
  - `"extra field is kept and ignored"`: `PropertySet` with `extra: 1` → decodes as `PropertySet`; the raw body still holds `extra`; id unchanged across round-trip.
  - `"number value rejects floats in JSON form"`: `{t:"number",v:1.5}` fails to decode; `{t:"number",v:"1.5"}` decodes.
- [ ] **Step 2: Run** → FAIL.
- [ ] **Step 3: Implement** `Value.ts`, `Event.ts`; add `spec/FORMAT.md` §2 "Events" (header, body kinds, id rule, unknown-kind rule).
- [ ] **Step 4: Run** → PASS.
- [ ] **Step 5: Commit** `feat(model): event format with unknown-kind preservation`.

### Task 4: Bootstrap schema, state, objects and links

**Files:**
- Create: `packages/model/src/Bootstrap.ts`
- Create: `packages/fold/package.json`, `packages/fold/src/{State,Project,View,index}.ts`
- Test: `packages/fold/test/objects.test.ts`, `packages/fold/test/fixtures.ts`

**Interfaces:**
- Consumes: Task 3 `RawEvent`, `Body`, `decodeBody`.
- Produces:
  - `Bootstrap` constants (fixed UUIDv7-shaped ids, pinned in FORMAT.md §3):
    - meta types: `TYPE_TYPE = "00000000-0000-7000-8000-000000000001"`, `TYPE_PROPERTY = …0002`, `TYPE_RELATION = …0003`
    - starting types: `TYPE_ITEM = …0010`, `TYPE_QUESTION = …0011`, `TYPE_PROJECT = …0012`, `TYPE_HIGHLIGHT = …0013`
    - properties: `PROP_NAME = …0020` (text, shareable), `PROP_WHY = …0021` (text, private), `PROP_KIND = …0022` (select, shareable), `PROP_URL = …0023` (url, shareable), `PROP_VALUE_KIND = …0024` (select), `PROP_DEFAULT_SENSITIVITY = …0025` (select)
  - `Bootstrap.types: ReadonlyMap<ObjectId, {defaultVisibility: "shareable"|"private"}>` (the four starting types shareable; meta types shareable); `Bootstrap.properties: ReadonlyMap<ObjectId, {valueKind: ValueKind, defaultSensitivity: "shareable"|"private"}>`.
  - `State` (immutable): `State.empty`, `State.add(state, raw: RawEvent): State` (idempotent by `id`), `State.addAll`, `State.size`, `State.has(state, id)`, `State.events(state): Iterable<RawEvent>`.
  - `GraphView = { objects: ReadonlyMap<ObjectId, ObjectView>, links: ReadonlyMap<LinkId, LinkView> }`;
    `ObjectView = { id, type: ObjectId, properties: ReadonlyMap<ObjectId, PropertyView>, level: "private"|"shareable" }`;
    `LinkView = { id, from, relation, to, provenance, hidden: boolean, level: "private"|"shareable" }`;
    `PropertyView` (Task 5).
  - `project(state: State): GraphView`.
  - `View.toJson(view: GraphView): Json` (maps as sorted arrays) for equality in tests and vectors.
  - Test helper `fixtures.ts`: `ev(replica, ms, body, parents?)` building `RawEvent`s synchronously with `Effect.runSync` + `Digest.layerWebCrypto`.

  Rules implemented here (spec §5.4): an object exists iff some `ObjectCreated` id for it is not in the union of `observed` of its `ObjectRemoved`s; its `type` is from the create with the highest `(hlc, id)` (concurrent creates of one id with different types: deterministic winner). A link exists iff some `LinkAdded` id is not observed by a `LinkRemoved`; `hidden` iff either end does not exist. Hidden links stay in `GraphView.links`.

- [ ] **Step 1: Write failing tests** (`objects.test.ts`)
  - `"created object appears with its type"`.
  - `"remove hides only the creates it observed"` (Review Focus 4): create c1 (replica a), remove observing c1, concurrent re-create c2 (replica b) → exists; a second remove observing c2 → gone.
  - `"link to a removed object is hidden, then returns"`: link x→y, remove y → `hidden: true`; re-create y → `hidden: false`.
  - `"adding the same event twice changes nothing"` (Review Focus 3): `State.add` twice → same `size`, equal `View.toJson`.
- [ ] **Step 2: Run** `bun test packages/fold` → FAIL.
- [ ] **Step 3: Implement** `Bootstrap.ts`, `State.ts` (an `effect` `HashMap<EventId, RawEvent>` plus per-kind indexes), `Project.ts`, `View.ts`. Skip events whose `decodeBody` is `None`.
- [ ] **Step 4: Run** → PASS.
- [ ] **Step 5: Commit** `feat(fold): add-wins objects and links, bootstrap schema`.

### Task 5: Properties as multi-value registers

**Files:**
- Modify: `packages/fold/src/Project.ts`, `packages/fold/src/View.ts`
- Test: `packages/fold/test/properties.test.ts`

**Interfaces:**
- Produces: `PropertyView = { value: Value | null, siblings: ReadonlyArray<{ event: EventId, value: Value | null }>, conflicted: boolean, level: "private"|"shareable" }` (`level` filled in Task 6; default `"private"` here).

  Rule: for `(object, property)` (after alias resolution, Task 7), the live writes are the `PropertySet`/`PropertyCleared` events not listed in any other such event's `supersedes`. `siblings` = live writes sorted by `(hlc, id)` ascending (cleared = `null`); `value` = last sibling's; `conflicted` = `siblings.length > 1`. A property with no live write is absent from `properties`. Writes to a non-existent object are kept and show again if it is restored.

- [ ] **Step 1: Write failing tests**
  - `"later write supersedes"`: set "a", then set "b" superseding it → value "b", not conflicted.
  - `"concurrent writes are siblings, highest HLC shown"`: two sets with empty `supersedes` at ms 5 (replica a) and ms 7 (replica b) → value from b, `conflicted: true`, 2 siblings.
  - `"resolve covers both siblings"`: a third set superseding both → not conflicted.
  - `"clear concurrent with set"`: clear (ms 9) and set (ms 8) concurrent → `value: null`, conflicted.
  - `"verbatim why"`: a `PROP_WHY` text with Review Focus 1's string comes back identical.
- [ ] **Step 2: Run** → FAIL. **Step 3: Implement.** **Step 4: Run** → PASS.
- [ ] **Step 5: Commit** `feat(fold): multi-value property registers with surfaced conflicts`.

### Task 6: Sensitivity and the shareable view

**Files:**
- Create: `packages/fold/src/Sensitivity.ts`
- Modify: `packages/fold/src/Project.ts`
- Test: `packages/fold/test/sensitivity.test.ts`

**Interfaces:**
- Produces: `shareableView(view: GraphView): GraphView` (drops private objects, private property values, private links); levels filled on every `ObjectView`, `PropertyView`, `LinkView`.

  Rules (spec §5.4, agreed with the user). For each target, the override is the `SensitivitySet` multi-value register on it (same `supersedes` rule as properties); if any live override is `"private"` the override is private (**private wins**), else if any is `"shareable"` it is shareable, else (`"inherit"` or none) no override.
  - **Type default**: override on `{t:"type"}` if set; else `Bootstrap.types` default; else **private** (new types).
  - **Object**: override, else its type's default.
  - **Property value**: private if its object is private; else override, else the property definition's default sensitivity (`Bootstrap.properties`, or a defined property's `PROP_DEFAULT_SENSITIVITY` value); unknown property → private.
  - **Link**: private if either end is private or missing; else override (`"inherit"` counts as "follow the ends" → shareable), else provenance `owner` → shareable, `derived` → private.

- [ ] **Step 1: Write failing tests**
  - `"starting type shareable, new type private"`: an Item is shareable; an object of a newly defined type (created as an object of `TYPE_TYPE`) is private.
  - `"why is private on a shareable item"`; `"name is shareable"`.
  - `"concurrent overrides: private wins"`: two concurrent overrides on one object, shareable and private → private.
  - `"derived link private until confirmed"`: derived link between two shareable items → private; `SensitivitySet {t:"link"} inherit` superseding nothing → shareable.
  - `"link to a private object is private"`.
  - `"shareableView drops private fields"`: the view of an Item with why and name has name only; private objects and links absent.
- [ ] **Step 2: Run** → FAIL. **Step 3: Implement.** **Step 4: Run** → PASS.
- [ ] **Step 5: Commit** `feat(fold): field, object, link and type sensitivity; shareable view`.

### Task 7: Aliases

**Files:**
- Create: `packages/fold/src/Alias.ts`
- Modify: `packages/fold/src/Project.ts`
- Test: `packages/fold/test/alias.test.ts`

**Interfaces:**
- Produces: `resolveAliases(events): (id: ObjectId) => ObjectId`, applied to object `type`s, property ids and link relations before the rules above.

  Rule: take `Aliased` events sorted by `(hlc, id)`; for each `from`, the latest alias wins; apply them in that order, skipping any alias that would create a cycle; resolution follows chains to the end. Properties from two aliased property ids merge as one register (their writes pooled).

- [ ] **Step 1: Write failing tests**
  - `"renamed type"`: objects of type T1, alias T1→T2 → `type` T2.
  - `"merged properties pool writes"`: values on P1 and P2, alias P1→P2 → one property P2 with both as siblings (conflicted).
  - `"chain"`: A→B, B→C → C.
  - `"concurrent cycle is broken deterministically"`: A→B (ms 5), B→A (ms 6) → both resolve to B (the later alias is skipped), regardless of insertion order.
- [ ] **Step 2: Run** → FAIL. **Step 3: Implement.** **Step 4: Run** → PASS.
- [ ] **Step 5: Commit** `feat(fold): alias-on-read for types, properties and relations`.

### Task 8: CRDT laws and the reference fold

**Files:**
- Create: `packages/fold/src/Reference.ts`, `packages/fold/test/arbitrary.ts`
- Test: `packages/fold/test/laws.test.ts`

**Interfaces:**
- Produces:
  - `referenceProject(events: ReadonlyArray<RawEvent>): GraphView`: sorts by `(hlc, id)`, dedups, and computes each rule by a straightforward single pass written independently of `Project.ts` (no shared helpers beyond `decodeBody` and `Bootstrap`).
  - `arbitrary.ts`: `eventSets: Arbitrary<ReadonlyArray<RawEvent>>`: 2–4 replicas, ≤ 8 objects drawn from a small id pool, all body kinds including unknown kinds and aliases, `supersedes`/`observed` drawn from earlier generated ids of the same target, HLCs increasing per replica. Built with `Arbitrary.all`, `array`, `flatMap`, `map`.

- [ ] **Step 1: Write failing tests** (each with `Arbitrary.checkEffect`, `runs: 500`)
  - `"order does not matter"`: `toJson(project(addAll(shuffle(es))))` equals `toJson(project(addAll(es)))` (shuffle seeded from the generated value).
  - `"duplicates do not matter"`: adding a random subset twice → equal.
  - `"merge is union"`: split `es` in two, project each half's state, merge states → equals projecting all.
  - `"matches the reference"`: `toJson(project(addAll(es)))` equals `toJson(referenceProject(es))`.
  - On failure the test prints `Arbitrary.formatCheckFailure`.
- [ ] **Step 2: Run** → FAIL. **Step 3: Implement** `Reference.ts`, `arbitrary.ts`; fix any divergence in `Project.ts` (the reference is the readable statement of the rules).
- [ ] **Step 4: Run** `bun test packages/fold` → PASS.
- [ ] **Step 5: Commit** `test(fold): CRDT laws and reference model`.

### Task 9: The event log port

**Files:**
- Create: `packages/replica/package.json`, `packages/replica/src/{EventLog,index}.ts`
- Test: `packages/replica/test/EventLogContract.ts`, `packages/replica/test/EventLog.test.ts`

**Interfaces:**
- Produces:
  - `class EventLog extends Context.Service<EventLog, { append: (e: RawEvent) => Effect<"added"|"present", InvalidEvent>; has: (id: EventId) => Effect<boolean>; get: (id: EventId) => Effect<Option<RawEvent>>; heads: Effect<ReadonlyArray<EventId>>; since: (cursor: number) => Stream<{ cursor: number; event: RawEvent }>; size: Effect<number> }>()("kb/EventLog")`.
  - `class InvalidEvent extends Schema.TaggedError<InvalidEvent>()("InvalidEvent", { id: Schema.String, reason: Schema.String })` (id mismatch).
  - `EventLog.layerMemory: Layer<EventLog, never, Digest.Digest>`.
  - `heads` = ids not named in any stored event's `parents`, sorted.
  - `eventLogContract(name: string, layer: Layer<EventLog, never, Digest.Digest>)`: registers the shared contract tests, reused by K1's file layer.

- [ ] **Step 1: Write failing contract tests**
  - `"append then get"`; `"append twice → present"` (Review Focus 3); `"tampered id → InvalidEvent"`; `"unknown kind is stored"` (Review Focus 5); `"heads follow parents"` (a ← b: heads = [b]; concurrent c: heads = [b, c]); `"since replays in append order from a cursor"`.
- [ ] **Step 2: Run** → FAIL. **Step 3: Implement** `layerMemory` (`Ref` of an array plus a `HashMap` index). **Step 4: Run** → PASS.
- [ ] **Step 5: Commit** `feat(replica): event log port, memory layer, contract tests`.

### Task 10: The writer

**Files:**
- Create: `packages/replica/src/Writer.ts`
- Test: `packages/replica/test/Writer.test.ts`

**Interfaces:**
- Consumes: `EventLog`, `HybridClock`, `makeUuid7`, `State`, `project`.
- Produces: `class Writer extends Context.Service<Writer, {...}>()("kb/Writer")` with
  - `create(type: ObjectId): Effect<ObjectId, UnknownType>`
  - `remove(object): Effect<void, UnknownObject>` (`observed` = all current creates of it)
  - `set(object, property, value: Value): Effect<void, UnknownObject | UnknownProperty | ValueKindMismatch>` (`supersedes` = current live writes)
  - `clear(object, property): Effect<void, UnknownObject | UnknownProperty>`
  - `link(from, relation, to, provenance?: Provenance): Effect<LinkId, UnknownObject | UnknownRelation>` (default `{t:"owner"}`)
  - `unlink(link): Effect<void, UnknownLink>`
  - `setLevel(target: Target, level: Level): Effect<void, UnknownTarget>`
  - `alias(from, to): Effect<void, UnknownSchemaObject>`
  - `defineType(name: string): Effect<ObjectId>`; `defineProperty(name: string, valueKind: ValueKind, defaultSensitivity: "shareable"|"private"): Effect<ObjectId>`; `defineRelation(name: string): Effect<ObjectId>` (each = `create` of the meta type + `set` of `PROP_NAME` and its settings)
  - `state: Effect<State>`; `view: Effect<GraphView>`
  - Errors are `Schema.TaggedError`s with the offending id.
  - `Writer.layer: Layer<Writer, never, EventLog | HybridClock | Digest.Digest>`. Each event's `parents` = log heads at write time. The writer folds its own events and anything appended to the log by sync (subscribes to `EventLog.since`).

- [ ] **Step 1: Write failing tests**
  - `"define, create, set, read back"`: `defineType("Venue")`, `create`, `set(name)` → `view` has the object with name, level private (new type).
  - `"set on an unknown property fails"` → `UnknownProperty`; `"text into a ref property fails"` → `ValueKindMismatch`.
  - `"second set supersedes the first"`: no conflict in view.
  - `"parents are the heads"`: two writes → second event's `parents` = [first id].
- [ ] **Step 2: Run** → FAIL. **Step 3: Implement.** **Step 4: Run** → PASS.
- [ ] **Step 5: Commit** `feat(replica): writer commands with schema validation`.

### Task 11: Transport, replicas and the simulation

**Files:**
- Create: `packages/replica/src/Transport.ts`, `packages/replica/src/Replica.ts`
- Test: `packages/replica/test/simulation.test.ts`

**Interfaces:**
- Produces:
  - `class Transport extends Context.Service<Transport, { push: (from: ReplicaId, events: ReadonlyArray<RawEvent>) => Effect<void, TransportError>; pull: (exclude: ReplicaId, known: (id: EventId) => boolean) => Effect<ReadonlyArray<RawEvent>, TransportError> }>()("kb/Transport")`; `Transport.layerMemory` (a shared store; `partition(replicas)` / `heal()` controls for tests via `MemoryTransport` handle).
  - `Replica.make(id: ReplicaId): Effect<Replica, never, Scope | Transport | Digest.Digest>` with `writer: Writer["Service"]`, `sync: Effect<void, TransportError>` (push own unpushed events, pull and `append` the rest; `HybridClock.observe` each pulled event's hlc).

- [ ] **Step 1: Write failing tests**
  - `"two replicas converge"`: a creates an Item and sets name; b sets name concurrently before syncing; both sync → equal `toJson(view)`, the name conflicted.
  - `"partitioned scripts converge after heal"` (`Arbitrary.checkEffect`, `runs: 200`): 3 replicas run a generated script of ≤ 30 commands with random `sync` calls and partitions; after `heal` and two rounds of `sync` on every replica, all views are equal, and equal to `referenceProject` of the union of their logs.
  - `"unknown kind from a newer replica syncs"` (Review Focus 5): b's log gets a raw unknown-kind event; after sync a has it (`EventLog.has`), views equal, event skipped.
- [ ] **Step 2: Run** → FAIL. **Step 3: Implement** `Transport.ts`, `Replica.ts` (each replica gets its own `EventLog.layerMemory` and `HybridClock.layer(id)`, built with `Layer.build` in its scope). **Step 4: Run** → PASS.
- [ ] **Step 5: Commit** `feat(replica): memory transport and converging replicas`.

### Task 12: Conformance vectors

**Files:**
- Create: `scripts/vectors.ts`, `spec/vectors/*.json`
- Modify: `spec/FORMAT.md` (§3 bootstrap ids, §4 merge rules in prose, §5 vector format)
- Test: `packages/fold/test/vectors.test.ts`

**Interfaces:**
- Consumes: `fixtures.ts`, `project`, `View.toJson`, `shareableView`.
- Produces: `spec/vectors/<name>.json` = `{ name, description, events: RawEvent[], view: Json, shareable: Json }`, one per case: `objects-add-wins`, `link-hidden`, `property-conflict`, `property-clear`, `sensitivity-private-wins`, `derived-link`, `new-type-private`, `alias-chain`, `alias-cycle`, `unknown-kind`, `verbatim-text`, plus `random-<n>` for 20 seeded arbitrary sets. `bun run scripts/vectors.ts` regenerates them deterministically (fixed seeds, fixed clocks).

- [ ] **Step 1: Write failing test** `"every vector folds to its expected view"`: for each file, `verifyId` holds for every event, `toJson(project(addAll(events)))` equals `view` and `toJson(shareableView(...))` equals `shareable`, for both the given order and the reversed order.
- [ ] **Step 2: Run** → FAIL (no vectors).
- [ ] **Step 3: Write** `scripts/vectors.ts`, generate, review the JSON of the named cases by eye against FORMAT.md §4, commit them.
- [ ] **Step 4: Run** `bun test && bun run typecheck` → PASS; `bun run scripts/vectors.ts && git diff --exit-code spec/` → no diff (deterministic).
- [ ] **Step 5: Commit** `spec: conformance vectors and normative format`.
