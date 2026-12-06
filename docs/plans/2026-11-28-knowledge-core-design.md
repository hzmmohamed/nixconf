# Knowledge system, sub-project 1: the core (design, 2026-11-28)

The core of the bespoke knowledge/media system: an event log that is a
graph CRDT, the rules that fold it into a typed graph, the projections
built from it, and encrypted sync between full replicas. Working name
**kb** (to be named). Shaped in conversation with the user; the raw notes
are `2026-11-28-knowledge-and-diary-brainstorm.md` (section B), research
in `2026-11-28-knowledge-system-research.md`. "User said" marks the user's
decisions; everything unmarked is Claude's proposal, listed again in §10.

## 1. Intent

The user wants a place where saving something is where the thinking
happens: each save carries a verbatim "why" that ties it to questions,
projects and their setup; a daily tray of ~20 is sorted before reasons
fade; inboxes are paced rather than zeroed; items leave with a reflection.
Existing tools are almost aligned and fail on the parts that matter
(Keep: a pile; Zotero: no graph, no indexing; Anytype: plaintext index,
weak capture, data-loss reports, local-only is "experimental"). The user
chose to build their own, boldly: chase the ideal version with diligent
engineering, Effect throughout, layered so the same core runs in memory
or on disk (user said).

Five sub-projects, designed in this order (user said): **1 core** (this
document), 2 capture and tray in Pollen, 3 agent context (dictation
vocabulary from objects, prompt linking, agent lookup), 4 fetch and
enrichment, 5 questions, inboxes, reflections, chat. The core must make
2–5 possible without rework; it builds none of their UIs.

## 2. Goals, non-goals, anti-goals

**Goals**
- One source of truth: an append-only, signed, encrypted event log whose
  fold is order-independent, so it is the sync mechanism too (user chose
  approach B).
- A typed graph that **grows by use** (user said): a new type, property
  or relation is one event, never a migration.
- **Full replicas** everywhere the user reads, the phone included: browse
  and search offline (user said).
- **Field sensitivity** on every property (agreed): shareable or private;
  private is what local open-weight models only may read.
- Swappable layers: storage, transport and projections each behind a
  port with an in-memory implementation, so the whole system runs in one
  test process.
- Proven convergence: property tests that any delivery order,
  duplication or delay of events yields the same graph.
- An API surface that sub-projects 2–5 build on: commands, queries, live
  subscriptions, and a shareable-only view for agents.
- **History is queryable** both ways: by when a fact was written (the
  log) and by when it was true in the world (an optional validity on
  links). Added 2026-12-06; see §5.11.

**Non-goals (here)**
- Capture UI, tray, inboxes, chat, fetchers, enrichment, vocabulary
  export (sub-projects 2–5).
- Real-time collaborative text editing between devices (a text CRDT can
  be embedded in a property later; see §5.4).
- Multi-user sharing. Single owner, several devices.
- The voice diary (sibling project; may later reference kb objects one
  way, never the reverse).

**Anti-goals** (failure even if it works)
- A commercial model reading private fields, or anything derived from
  them.
- Plaintext personal data on any disk (§3).
- Two replicas showing different graphs after seeing the same events.
- A schema change that rewrites or invalidates old events.
- A silently dropped conflicting write.
- Losing a capture because a device was offline.

## 3. Constraints

Inherited from the attention tracker's §3 (`2026-11-25-attention-tracker-design.md`),
which the user set as the template for personal data in this fleet:

1. **Model boundary.** Private fields ("why" notes, reflections, anything
   derived from them) reach only open-weight models on the user's
   hardware (peacelily, butternut). Agents that build kb never see real
   data. Shareable fields may reach commercial coding agents (agreed).
2. **No plaintext at rest.** The application encrypts regardless of disk
   encryption: logs, replicas' projections, caches, the phone, S3, temp
   files. Plaintext only in process memory.
3. **Key custody.** No secret that decrypts or signs kb data is readable
   by the owner's Unix user on a host where agents run (hazel,
   butternut, later peacelily); the sops primary key is never such a
   secret's recipient.
4. **Capture never depends on the network.** Every replica writes
   locally and syncs when it can.
5. **Stack.** Effect v4, pinned exactly, on Bun for TypeScript; Kotlin on
   Android (Pollen, `apps/phone/`). Patterns follow routelab's
   `packages/graph-eventstore` (`Context.Service`, `Layer.effect`,
   `Schema.TaggedError` on the wire, `@effect/vitest`, shared contract
   tests across backends).
6. **Public nixconf.** Nothing personal (keys, real data, hostnames
   beyond the fleet's) is committed here; kb's code lives in its own
   private repository, like attn.

## 4. Approaches

| | Approach | Trade-off | Verdict |
|---|---|---|---|
| A | Loro or Automerge document holds the graph; our types and links on top; encrypted updates via a relay | proven merges, collaborative text and movable trees for free; history in the library's format; Loro has no Kotlin (UniFFI), Automerge is large; Effect only wraps it | not chosen |
| **B** | **Our own graph CRDT: the event log is the CRDT.** Signed, encrypted, content-addressed events; deterministic fold; graph, search, chat index are projections | builds on routelab's event store and attn's encrypted logs; "why" kept verbatim forever; Effect throughout; Kotlin native; merge rules are ours to prove | **chosen (user)** |
| C | Effect's `effect/unstable/eventlog` with graph rules in conflict handlers; its encrypted server | fastest start; unstable, recent merge bugs, not a CRDT | not chosen |

Borrowed from the others: codemix/graph's typed traversal API for the
in-memory projection; Effect-CRDTs (front-depiction, MIT) as primitives
or a model for the register/set types and their property tests (user
pointed at it); Effect eventlog's ciphertext-only relay idea; Loro's text
type if collaborative text is ever needed.

## 5. Design

### 5.1 Layers

```
  commands ──► Writer ──► Log (port) ◄──► Sync (port) ◄──► other replicas
                            │
                            ▼
                     Fold (pure, deterministic)
                            │
            ┌───────────────┼──────────────────┐
            ▼               ▼                  ▼
      Graph projection  Search projection  Vector projection (later, §5.7)
      (in memory)       (encrypted SQLite)  (peacelily)
            │
            ▼
   Query / Subscribe API ──► Shareable view (agents)
```

Each box is an Effect service with an in-memory layer. A test composes
N in-memory replicas and an in-memory transport in one process.

### 5.2 Events

An event is `{header, body}`:

- `header`: `format_version`, `id`, `parents` (ids of this replica's
  current heads when written: the causal DAG, as in routelab's
  backlinks), `replica` (device id), `hlc` (hybrid logical clock:
  physical ms, counter, replica), `signature` (device key over the
  canonical encoding of everything else).
- `body`: one of the kinds in §5.3, encoded with Effect Schema.
- `id` = SHA-256 of the canonical encoding of header-minus-id-and-signature
  plus body (golden tests pin it, as routelab's `EventHash` does).

Object ids are UUIDv7 minted by the writer. Canonical encoding is one
deterministic JSON form (sorted keys, no floats in ids or clocks),
specified with golden vectors.

**On disk and in flight: attn's frame log.** Events are batched into
segments of independently age-encrypted, zstd-compressed frames with a
signed sidecar (attn §5.2), so one writer and reader format serves both
projects. Recipients per §6.

**Key indirection for private fields.** A private property value is
sealed separately under a **field key** referenced by `key_id`, then the
whole event is encrypted as usual. In v1 every field key is one space
key, so this costs one indirection. It keeps real erasure possible
later (destroy per-object keys = content unreadable everywhere, backups
included) without changing the log; the user left erasure to decide as
they go.

### 5.3 Event kinds

Everything, schema included, is objects, properties and links:

- `ObjectCreated {object, type}` · `ObjectRemoved {object, observed: [create ids]}`
- `PropertySet {object, property, value, sensitivity?}` · `PropertyCleared {object, property}`
- `LinkAdded {link, from, relation, to}` · `LinkRemoved {link, observed: [add ids]}`
- **Links carry properties** (from K2, §5.11): `PropertySet`/`PropertyCleared`
  may target a link as well as an object, under the same register and
  sensitivity rules. The first use is the Bootstrap property `valid`.
- `SensitivitySet {target, property?, level}`: on a property value, an
  object, a link or a type.
- `Aliased {from, to}`: a type, property or relation renamed or merged.

**Meta-schema.** `Type`, `Property`, `Relation` are themselves types,
bootstrapped by fixed ids. Defining a type is `ObjectCreated {type: Type}`
plus its properties; a property definition carries its value schema
(text, number, date, URL, select, object ref, list of these), its default
sensitivity, and whether it may hold several values. Starting types:
**Item** (a saved thing, with `kind`: event, read, listen, watch, image,
paper, …), **Question**, **Project**, **Highlight**. The "why" is a
property of Item, private by default, kept verbatim (user said). New
types (Venue, Artist…) arrive when a real case needs one (user said).

### 5.4 Merge rules (the CRDT)

The graph is a function of the **set** of events received, never their
order. Rules:

- **Objects: add-wins observed-remove set.** An object exists if some
  `ObjectCreated` for it is not covered by an `ObjectRemoved` that
  observed it. A remove concurrent with an unseen re-create loses.
- **Properties: multi-value register by causality.** Concurrent writes
  (neither in the other's causal past) are all kept as siblings. The
  projection shows a winner (highest HLC, replica id as tiebreak) and
  flags the property as **conflicted**; conflicts surface for the user to
  resolve (in the tray, sub-project 2), and resolving is an ordinary
  write that covers the siblings. Nothing is silently dropped.
- **Links: add-wins observed-remove set** keyed by link id. A link whose
  end is removed is **hidden, not deleted**; it reappears if the object
  is restored.
- **Sensitivity: private wins** (agreed with the user). Levels apply to
  property values, objects, links and types:
  - **Types** carry a default visibility; the starting types (Item,
    Question, Project, Highlight) default to shareable, so agents may
    know such an object exists, its type and kind and its shareable
    fields; **new types default to private**.
  - **Property values**: the property definition's default unless
    overridden; "why" and reflections are private.
  - **Links**: a link the owner made follows its two ends (shareable
    only if both are); a link **derived from private text** (e.g. a
    local model reading a "why") is private until the owner confirms it
    in the tray, which is a write that sets it to follow its ends.
    `LinkAdded` records its provenance (`owner` or `derived-from:
    <event id>`).
  - Concurrent overrides resolve to private; unknown properties, kinds
    and types are private.
- **Schema: alias on read.** `Aliased` maps old ids to new at fold time;
  old events are never rewritten. Changing a property's value schema
  means a new property plus an alias with a pure decode function, the
  "migrate on replay" pattern (routelab's `EventRegistry.revisePayload`,
  Cambria lenses).
- **Unknown kinds** (from a newer replica) are kept, synced, and skipped
  by the fold until the replica upgrades, then folded.
- **Text.** v1 properties are plain values under the register rule. A
  property type backed by a text CRDT can be added later without
  changing anything else.

**Proof.** The fold is written as pure functions over immutable state
(Effect data types), with the CRDT laws (commutativity, associativity,
idempotence) checked by property tests over generated event sets with
shuffles, duplicates, partitions and delays (fast-check through
`@effect/vitest`), plus a model-based test against a naive reference fold
that re-sorts all events.

**As built in K0 (2026-11-28).** The normative statement of these rules
is now `spec/FORMAT.md` §4 in the kb repo, checked by conformance vectors
and an independent reference fold; the build refined the sensitivity and
alias rules while closing privacy holes found in review (record:
`docs/k0-rulings.md` there). The refinements, all "private wins":
- An object is shareable only if every type on its alias chain is a live
  type whose level is shareable and its own override isn't private; an
  override never lifts an object of a private, unknown or removed type.
- Schema objects (types, properties, relations) have their own level:
  Bootstrap ones shareable, user-made ones private unless overridden. A
  property's name and its values are separate: values default to the
  definition's unanimous `default_sensitivity`, and are shareable only if
  the property's own level is too.
- A link is private if its relation isn't a live, shareable relation; a
  value (any sibling of it) referencing a private or missing object is
  private.
- Aliases: same kind only, meta and Bootstrap ids never sources;
  overrides never move across an alias; along each origin's chain any
  private id makes the result private. Writes (not overrides) pool under
  the resolved property.
- Bootstrap ids are reserved: creating one is ignored.
- The shareable view strips a derived link's source event id, and is
  empty whenever the replica holds an event it can't decode (fail closed,
  so an outdated replica never serves what a newer one keeps private).

### 5.5 Storage and sync

- **Log port** (`EventLog`): append, has, read by id, heads, stream
  since a cursor. Layers: memory; local file (attn segments, the
  default on every replica); contract tests shared across layers, as
  routelab's `subscribeContract` etc.
- **Sync port** (`Transport`): push sealed segments, list and fetch
  others'. Layers: memory (tests); **S3** in the user's AWS account,
  each replica writing only `raw/<replica>/…` and reading every prefix
  (unlike attn, every replica is a reader); LAN direct later. Missing
  parents are fetched by id; a replica's state is the union of all
  segments it has verified.
- **Signatures, enrolment, revocation**: §6.
- **Latency.** kb writes are human-paced, so unlike attn a replica seals
  a segment per command batch (within seconds), not every 15 min.
  Replicas poll S3 listings every few seconds while active and back off
  when idle; S3 event notifications or LAN sync can replace polling
  later. Goal: a save on the phone is visible on the desktop within
  ~10 s when both are online (Claude's call).
- **Compaction**: none in v1 (text events for a few thousand items are
  megabytes). Snapshots (an encrypted fold state at a set of heads) are
  the planned path when needed; tombstones are never garbage collected
  without one.

### 5.6 Replicas

- **Desktops and server** run **kb-replica**, a Bun + Effect service
  under its own system user (constraint 3): it holds the keys, the log
  and the projections, and serves the local API over a Unix socket and
  loopback HTTP. The owner's UI clients authenticate (passkey or a
  token kept away from agents); agents get only the shareable view
  (§5.8). Same pattern as attn-brain.
- **Pollen** holds a full replica (user said) in Kotlin: log, fold and
  graph projection, keys in the Android Keystore. **Private fields sit
  behind a second unlock** (agreed): a PIN or biometric per session,
  separate from the screen lock, gates a Keystore key that unwraps the
  field keys; locked, Pollen still captures, shows shareable fields and
  queues private writes encrypted. A stolen, revoked phone exposes what
  it held up to revocation only if that unlock is also broken. Text, metadata and
  thumbnails live on the phone; full media stays on desktops/server and
  is fetched on demand (sub-project 4 defines media).
- **Two implementations, one behaviour.** The fold is written in Effect
  TS and in Kotlin. A shared conformance suite in the kb repo's `spec/`
  holds the canonical encoding, golden events with expected ids, golden
  event sets with expected graphs (including conflicts, hidden links,
  aliases, unknown kinds), and a generator both test runners consume.
  Event schemas are written once in Effect Schema; JSON Schema is
  generated from it and Kotlin types from that.

### 5.7 Projections

Projections are disposable and rebuilt from the log; each records the
heads it reflects.

- **Graph** (in memory, every replica): typed nodes and links with
  indexes by type, property and relation; a traversal API modelled on
  codemix/graph's; live queries emitting changes as events fold in.
- **Search** (desktops, server, phone): SQLite with FTS5 under
  SQLCipher, rebuilt from the log; holds both shareable and private text
  for the owner's queries.
- **Vectors** (peacelily, sub-project 5): embeddings of private text are
  derived personal data; where and how they are encrypted at rest is
  decided there (Qdrant does not encrypt at rest).
- **Shareable view**: the graph filtered by the effective levels above
  (shareable objects of shareable types, their shareable fields, links
  whose effective level is shareable), the only thing the agent API
  serves.

### 5.8 API for later sub-projects

An Effect RPC group (as routelab's `EventSyncRpcs`) served by
kb-replica, mirrored in Pollen in-process:

- **Commands**: create object, set/clear property, link/unlink, define
  type/property/relation, alias, set sensitivity, resolve conflict. Each
  validates against the current schema projection and writes events.
- **Queries**: get object (with its links), find by type/property,
  full-text search, traverse, list conflicts.
- **Subscribe**: live query results.
- **Agent surface**: get and search over the shareable view only,
  intended to back sub-project 3's lookup (`kb.get("memgraph")`) and an
  MCP server; never private fields, never derived text.

### 5.9 Testing

- Pure fold: property tests (§5.4) and the conformance suite, in both
  languages.
- Ports: contract tests run against every layer (memory, file, S3 via a
  local S3 stand-in).
- System: N in-memory replicas plus in-memory transport, random
  partitions and heals, asserting equal graphs.
- Golden: canonical encoding, ids, signatures, segment frames (shared
  with attn's `spec/` where the format is the same).
- Crypto: no plaintext test, as attn's, scanning every file a replica
  writes for seeded marker strings.

### 5.10 Repository and deployment

- Own private repository (like attn): `packages/` for schema, fold,
  log, transport, projections, replica service, conformance `spec/`;
  the Kotlin replica as a library Pollen consumes.
- Nix packaging and a NixOS feature module (`kb-replica`: system user,
  sops for its keys, socket, firewall) land in nixconf when the service
  exists; hosts opt in.

### 5.11 Time: written-at and valid-when (2026-12-06)

From `2026-12-06-temporal-knowledge-graph-research.md` (Graphiti and
alternatives). Graphiti's ideas, none of its code; no engine adopted.

- **Transaction time is the log.** "As written by T" is the fold over
  events with `hlc ≤ T`; "as known at heads H" is the fold over H's
  causal past. No new data; defined in `spec/FORMAT.md` §4, served as
  `asOf`/`history` queries in K3.
- **Valid time is data on a statement.** Bootstrap property `valid` on a
  link: an EDTF interval string (year/month/day precision, open ends,
  approximate). The fold stores it under the ordinary register rule and
  never interprets it; "true on date D" is a query-layer filter, so the
  Kotlin fold stays as simple as the TS one. Facts with more than two
  parties are ordinary objects with their own `valid`.
- **End vs retract.** Closing a link's `valid` means "it ended";
  `LinkRemoved` means "this record was wrong". The tray and CLI offer
  both.
- **Overlap is stored, not merged.** "One value at a time" is a global
  invariant no CRDT keeps offline. Relation definitions may be marked
  one-at-a-time; the projection flags overlapping intervals there as
  conflicts for the tray. No automatic truncation.
- **Privacy.** Levels are always evaluated over all events, never as of
  a past T. The agent surface answers "now" and valid-time filters only,
  no transaction-time history.
- **Extraction** (sub-projects 4/5, not the core): a local model may
  propose facts and interval closures as derived, private writes with
  provenance; Graphiti's contradiction prompt and date arithmetic are
  the reference.
- **Timing (user, 2026-12-06): before K2.** Link properties change the
  fold and the conformance vectors, cheapest while only the TS fold
  exists. The query part lands in K3.

## 6. Keys, enrolment, revocation

Builds on attn §6 (device signing keys generated on the device: Keystore
on Android, a file owned by the kb user on desktops), with one change
forced by full replicas: every replica reads, so segments are encrypted
to a **shared epoch key**, not to per-device keys.

- **Epoch key.** Segments (and v1's field keys) are encrypted under the
  current epoch's space key. Each epoch key is wrapped to every enrolled
  replica's age key and to the owner's offline vault key (KeePassXC), and
  the wrapped copies are published as events. A newly enrolled replica
  receives every past epoch key, so it reads the whole archive from S3;
  the archive survives losing any device.
- **Trust root.** The offline vault key signs enrolment and revocation
  events; replicas accept a device's signatures only under a vault-signed
  enrolment. Devices are few and enrolment rare, so a manual step is
  acceptable (Claude's call). The new replica's prefix-scoped S3
  credentials are created by the owner's IaC run, as attn's are.
- **Revocation.** A vault-signed `Revoked {device, last_seq}` names the
  last segment sequence number of that device that counts. Its later
  segments are **quarantined, not dropped**: shown to the owner to
  accept or discard (deterministic: by sequence number, not by clock).
  Revocation also starts a new epoch, wrapped only to the remaining
  replicas; the revoked device can't read anything written after it.
- **Dependency.** kb-replica's keys must not be readable by the owner's
  Unix user on agent hosts (§3.3); that needs attn's P0 (sops primary key
  off agent hosts) or keys that never pass through sops. K1 on an agent
  host waits for it.

**As built in K1 (2026-11-29).** Normative statement: kb `spec/FORMAT.md`
§6–§8; decisions: kb `docs/k1-rulings.md`. Changes against §5.2–§6:
- Segments are signed, events are not: an event is accepted only inside
  its author's signed segment (`header.replica` = the segment's device).
  No relay; every replica reads every prefix.
- Field keys (§5.2) are not built: a value's level is decided by the fold
  and can change after the write, so a writer can't know what to seal.
  Needs an answer before the phone's second unlock (K2).
- One epoch, no revocation yet (K2). Wrapped epoch copies are store files
  under the device's prefix (`keys/<n>.age`, `<n>.vault.age` with a
  device-signed sidecar), not events.
- Sidecars always say `bucket_id: "kb"`, `tz: "UTC"`.
- A segment per writer command; `kb watch` is the service for now,
  running as the owner on hazel only.
- The single-writer lock is a kernel-held abstract Unix socket (Linux).

## 7. Milestones

- **K0**: schema, canonical encoding, fold, property tests, in-memory
  log and transport; N replicas converge in one process.
- **K1**: file log (attn segments), encryption, signatures, S3
  transport, kb-replica on one desktop; no-plaintext test.
- **K2**: first, link properties and the `valid` Bootstrap property in
  the TS fold and vectors (§5.11); then the Kotlin fold passing the
  conformance suite; Pollen replica syncing with the desktop.
- **K3**: search projection, RPC API (with `asOf`/`history` for the
  owner and valid-time filters), shareable view; ready for sub-projects
  2 and 3.

## 8. Left to the builder

The exact HLC encoding; the canonical JSON spec details; the in-memory
graph's index structures; whether to depend on Effect-CRDTs or write the
register/set types in-house after reading it; the local S3 stand-in for
tests; segment size limits; RPC transport details on the Unix socket.

## 9. Open

- **Erasure**: keep forever vs real erasure by destroying per-object
  field keys; decided as it comes up (user said). The key indirection
  in §5.2 keeps both open. Queryable history (§5.11) raises the stakes:
  a deleted "why" stays reachable "as written by T" unless field keys
  are destroyed.
- **Time details** (§5.11, Claude's proposals, not yet reviewed): EDTF
  vs plain ISO dates; overlap flagged only on one-at-a-time relations;
  no history queries for agents in v1; whether property values (not
  only links) need backdating; several provenance sources per link.
- **Name** of the project and repo.
- **Vectors at rest** (sub-project 5).
- **LAN sync** between phone and desktop without S3.
- **Shared code with attn**: whether the frame-log writer/reader
  becomes a shared library or is copied.
- **graph-eventstore as a dependency**: K0 borrows its patterns but
  no code. It is going to be open-sourced (user, 2026-11-28), so for
  K1 and later kb could depend on its storage ports (SQLite, KV/MMKV)
  and contract tests rather than copying them, provided they store
  kb's events as opaque content-addressed bytes. kb's event identity
  (`spec/FORMAT.md`) and fold stay its own, since Kotlin must match
  them.

## 10. Decisions

User decided: build our own; approach B (event log as graph CRDT); Effect
throughout, layered memory/disk; types grow by use; field sensitivity
(shareable/private) with agents seeing shareable only; full replica on
the phone; sub-project order; erasure left open; private fields on the
phone behind a second unlock; visibility per type (starting types
shareable, new types private), owner links follow their ends, derived
links private until confirmed; validity on links (link properties) lands
before K2 (2026-12-06).

Claude's calls (not yet reviewed by the user): attn's frame log reused;
shared epoch keys wrapped per replica and to the vault; vault-signed
enrolment and revocation; quarantine of a revoked device's later
segments by sequence number; per-batch sealing and S3 polling (~10 s);
K1 on agent hosts waits for attn's P0; per-field key indirection; add-wins sets for objects and links;
multi-value registers with surfaced conflicts; private-wins sensitivity;
alias-on-read schema changes; unknown kinds kept and skipped; kb-replica
as its own system user; dual TS/Kotlin fold held by a conformance suite;
search in SQLCipher; no compaction in v1; own private repo.
