# Knowledge system: research on Anytype and a bespoke build

2026-11-28. Research for section B of
`2026-11-28-knowledge-and-diary-brainstorm.md`, from web search and docs
(metered link: nothing cloned or downloaded). Three passes: Anytype
technical, Anytype user reports, build-our-own. Reddit was unreachable, so
user reports lean on the official forum, which skews critical. Claims are
as reported by the sources linked; "uncertain" marks what the sources
didn't settle.

## 1. Anytype, technical

**Versions.** nixpkgs has desktop 0.53.1 (heart 0.44.0); current is
desktop 0.57.x, anytype-cli 0.5.4 (2026-11-17, heart 0.51.9), Android
0.48.9. The local build likely speaks API 2025-05-20, not the latest.

**Local API** ([changelog](https://developers.anytype.io/docs/reference/changelog),
[OpenAPI](https://raw.githubusercontent.com/anyproto/anytype-heart/main/core/api/docs/openapi.yaml)).
- Desktop only (`localhost:31009`, toggle and port setting since 0.57.0);
  none on Android (heart is embedded via gomobile).
- v1 (dated versions via `Anytype-Version`; latest 2025-11-08): CRUD on
  spaces, objects, types, properties, tags; runtime creation of types and
  properties; object-link properties (format `objects`, array of ids);
  markdown body on create, whole-body replace on update, no block editing;
  filters (AND/OR, eq…contains/in/empty) with offset/limit paging; lists
  and collection add/remove; templates and members read-only. Files API
  (2026-05), chat with SSE (2026-06), search-update streaming (0.57.7).
- No webhooks or change subscriptions: mirroring means polling (or the
  new search SSE).
- Rate limit 1 req/s, burst 60 (`ANYTYPE_API_DISABLE_RATE_LIMIT=1`).
- API v2 pre-release: one AnyBlock JSON document per object, etags,
  idempotency keys; may change without a new version.
- A third-party MCP author (anytype-mcp-plus, 2026-03) hit silent no-ops
  in v1: PATCH `body` ignored, search `FilterExpression` ineffective,
  PATCH requiring `name`
  ([thread](https://community.anytype.io/t/anytype-mcp-plus-v1-1-0-enhanced-mcp-server-with-34-tools-bug-fixes-and-api-research/30466)).

**Headless** ([anytype-cli](https://github.com/anyproto/anytype-cli), MIT).
Embeds heart as a systemd user service; HTTP 31012, gRPC 31010; a "bot
account" (account key, no mnemonic) that sees only spaces it joins by
invite; self-hosted networks since v0.1.6; scoped/read-only API keys since
v0.4.0. One account per instance, no export. Conflicting reports: in
2026-03 a user found the documented REST port never opened
([thread](https://community.anytype.io/t/anytype-cli-rest-api-port-31012-never-opens-docs-appear-incorrect/30505));
a 2026-10 report runs CLI + remote MCP on a VPS happily but says
self-hosted any-sync isn't supported in that setup
([thread](https://community.anytype.io/t/use-anytype-from-claude-on-your-phone-a-remote-mcp-connector-you-run-on-your-own-server-open-source/31338)).
Uncertain which holds today.

**MCP.** Official `@anyproto/anytype-mcp` (MIT) wraps the OpenAPI spec;
also an "agents skill" of ~30 higher-level methods.

**Storage and crypto** ([data safety](https://doc.anytype.io/anytype-docs/advanced/data-and-security/how-we-keep-your-data-safe),
[access control](https://sync.any.org/access-control/)).
- Object data (`spaceStoreNew`) encrypted; the **object store and the
  full-text index (`objectstore`, `fts_tantivy`) are plaintext on disk**.
  The app does not give encryption at rest; disk encryption must.
- Keys: BIP-39 mnemonic → Ed25519 master (SLIP-10); per-space AES read
  key under an ACL; per-object keys from space key + CID; per-file keys.
- Sync nodes group changes per object but can't read content; exactly
  what metadata they see is not fully documented.

**Sync** ([sync and backup](https://doc.anytype.io/anytype/data/sync-and-backup.md)).
Anytype network, self-hosted
([any-sync-dockercompose](https://github.com/anyproto/any-sync-dockercompose):
coordinator, 3 sync nodes, filenode, consensus, MongoDB, Redis, Garage,
~1 GB RAM; or the one-binary
[any-sync-bundle](https://pkg.go.dev/github.com/grishy/any-sync-bundle)),
or local-only (LAN or cable). Network chosen per identity at onboarding;
switching means logging out everywhere. Free tier: 100 MB of files on
their network (was 1 GB); Builder $10/month, 128 GB (third-party copies;
official page didn't render).

**Export** ([import/export](https://doc.anytype.io/anytype/data/import-and-export.md)).
Desktop only: Markdown (YAML properties since ~0.47), Any-Block JSON or
Protobuf (best fidelity, for re-import), PDF, HTML. AnyBlock v2 export in
preview. No known tool reads the SQLite store directly.

**License.** Apps and heart: Any Source Available License 1.0 (personal,
academic, R&D use and modification allowed; commercial use only on
networks Any Association authorises; never converts to open source).
MIT: any-sync, any-block, anytype-cli, anytype-mcp, any-sync-dockercompose.

**Model.** Objects with types; properties (text, number, date, select,
URL, file, **object**); Queries (ex-Sets) and Collections with grid, list,
gallery, kanban and calendar views; backlinks and a graph view. Spaces are
being renamed Channels (with chat).

**Capture.** Android share target makes a new Bookmark or Note (space,
collection and type selectable per one source; comment ≤2000 chars); no
append to an existing object, no page content
([anytype-kotlin#2711](https://github.com/anyproto/anytype-kotlin/issues/2711),
open since 2025-09). A desktop web clipper exists (~3.5★).

## 2. Anytype, user reports (2024–2026)

Widely repeated (5+ independent sources):
- **Praise**: local-first speed and offline use, including Android
  ([MakeTechEasier 2026-03](https://maketecheasier.com/anytype-android-notion-alternative));
  user-held keys; types and global properties; open incident reports.
- **Lock-in and export** ("I can export to practically unusable formats",
  2025-10).
- **Half-finished features and priorities** (AI/chat/MCP before tables;
  web clipper, kanban, graph thin).
- **Mobile editor gaps** (inline queries don't render, links hard to
  select).
- **Slow at scale**: ~12 s startup at 15k objects; improved in 2026 (lazy
  loading, desktop 0.56 "It's Fast"), not proven.
- **Self-hosted sync breaks on client updates** (0.46.7, 0.56.0: about a
  week to fix on Android, two on iOS).

Several reports:
- **Data loss after updates and with media**
  ([Data-Loss tag](https://community.anytype.io/tag/Data-Loss)): data after
  a date lost after 0.55.4 (2026-05), pages with YouTube embeds vanishing
  (2026-10, 30 replies), journals scrambled (2026-02), export silently
  dropping media in local-only mode (2026-06), offline images failing on
  Android (2026-08).
- **Local-only isn't first-class**: a 2026-02 bug silently moved
  local-only users onto Anytype's network
  ([post-mortem](https://community.anytype.io/t/port-mortem-local-only-mode-and-sync-bug/30158));
  the co-founder calls local-only ~1% of users and "experimental".
- **Telemetry** on by default on desktop (in-house, Amplitude, Sentry),
  Firebase push on Android even in local-only mode
  ([thread](https://community.anytype.io/t/privacy-sovereignty-and-direction-what-the-anytype-code-the-balderton-thread-and-the-governance-structure-actually-tell-us/30996));
  VC-funded (Balderton, $13.4M).

Leavers mostly went to Obsidian (readable files, Git backups, low-end
Android speed); one back to Keep + Notion (no gallery browsing, anxiety
about invisible orphans and duplicates). No long-form account of Anytype
as a read-later or media inbox was found.

## 3. Building our own

**Prior art, none of it the whole thing.** Nothing combines a growable
typed schema, a "why" at capture, a daily tray, questions as units and
local graph RAG.
- **Karakeep** (ex-Hoarder, AGPL): Android share target, Ollama tagging
  and summaries, yt-dlp archiving, Instagram/X/TikTok renderers, REST API;
  no typed objects. The best capture-and-crawl part to borrow or run.
- **Logseq DB** (2.0 beta, 2026-07): tags as classes with typed
  properties, Markdown round-trip, CLI; the closest open typed-object
  model; no LLM pipeline.
- **Tana / Capacities** (closed): types made by using them; the
  interaction to copy.
- SilverBullet (objects emerge from text), Trilium (typed attributes,
  relations, ETAPI), Memos (quick-capture UX); Linkwarden, Wallabag,
  Readeck (read-later with APIs). Omnivore shut down (2024-11); Khoj Cloud
  shut down (2026-04), self-hosted continues; Reor stalled.

**Graph from notes with open models.** Only **Graphiti** (human-defined
entity and edge types, temporal) and **Cognee** (declared typed
`DataPoint`s, OWL) keep a human-owned schema; GraphRAG, LightRAG,
nano-graphrag, Mem0, HippoRAG invent entities. Ideas to copy rather than
stacks to adopt: LazyGraphRAG (no precomputed community summaries) and
HippoRAG 2 (Personalized PageRank for associative recall). Small models
work when decoding is grammar-constrained (llama.cpp `json_schema`):
Qwen3-14B or Gemma 3 12B fit a 16 GB card, Qwen3-30B-A3B with experts on
CPU is the best quality. Estimate: 10–20 s per item, a few thousand items
in one or two nights.

**Storage.** SQLite (FTS5; SQLCipher for encryption, also on Android) or
DuckDB 1.4+ (native AES-GCM at rest, as attn uses; weak at many small
writes), with an `edges` table and Qdrant (on peacelily) or sqlite-vec
(still alpha) for vectors. Avoid niche engines: Kuzu was archived after
Apple bought it (2025-10), CozoDB unmaintained, SurrealDB's encryption at
rest is enterprise-only.

**Social posts.** The Android share sheet is the robust path (URL, often
with caption). Official exports of saved posts give links only.
gallery-dl, instaloader and yt-dlp work with cookies but break every few
weeks (gallery-dl's X extractor: four releases in Sept–Oct 2026; yt-dlp's
403 wave in 2026-08). Accessibility-service apps (AwayDoomscrollin',
FeedLock) already read Instagram/TikTok on-screen nodes, so reading the
caption and author at save time is proven. Ban risk is low for occasional
cookie fetches of one's own saves, real for bulk logged-in scraping; use
a rate limit, fetch on demand, and a throwaway account for backfill.

**Risks of building our own**: scrapers as permanent maintenance; small
model extraction noise without a review step; schema evolution (renames,
merges) is where hobby PKMs die; the tray, inbox and mobile are mostly UI
work; one brain host and its keys must be right from day one.

## 4. Graph CRDTs, sync engines, and our own prior art

Second pass, after the user chose to build a bespoke system with a graph
CRDT as the source of truth, in Effect.

**codemix/graph** ([repo](https://github.com/codemix/graph), MIT, 0.3.0,
2026-04, alpha; a reference clone sits in routelab's
`.repos/code-mix-graph`). A schema-typed in-memory property graph
(Standard Schema, so Effect Schema works) with Gremlin-style traversals,
mostly-Cypher, hash/B-tree/full-text indexes, live queries and change
events. **Not Effect**: its only runtime dependency is
`@standard-schema/spec`. The CRDT is `@codemix/y-graph-storage`, which
puts the whole graph in a Yjs document; no graph-level move, no
encryption, sync via any Yjs provider. No Effect graph CRDT was found
anywhere.

**Effect.** No official CRDT library. Effect 4.0 stable 2026-09-30
(LTS to 2029-09). `Graph` is a plain graph structure.
`effect/unstable/eventlog` is event sourcing with app-defined conflict
handlers, compaction, SQL/IndexedDB journals and an encrypted server
(`EventLogServerEncrypted`: AES-256-GCM per identity, ciphertext-only
server) over Effect RPC; unstable, recent bug fixes.

**Sync engines** (fit for a typed graph):
- **Loro**: Map, List, MovableList, Text, movable tree; stable; no
  official Kotlin (UniFFI could generate it); no E2EE.
- **Automerge 3**: JSON CRDT, Rust core, 10x less memory than v2;
  Keyhive (E2EE, convergent capabilities) in progress.
- **Yjs**: very mature; codemix builds on it; no Kotlin.
- **DXOS ECHO**: typed objects + relations + refs on Automerge, schemas
  in Effect Schema (Effect 3), epochs for compaction and migration;
  web/Node only, heavy.
- **Jazz 2.0** (E2EE, signed, groups; alpha), **Evolu** (E2EE SQLite,
  dropped Effect), **LiveStore** (Effect inside, event-sourced SQLite,
  pre-1.0, no Kotlin), Triplit (Supabase-acquired), Electric (wrong
  model), Ditto (proprietary, has KMP).

**Graph CRDT research.** 2P2P and add-wins graphs (Shapiro);
Kleppmann's replicated-tree move op (2021) and JSON move (2024);
"Towards Local-First Distributed Property Graphs" (PaPoC 2025: graph
invariants such as no dangling edges, structure sync); "A Datalog
Framework for CRDTs" (2026-05: graph CRDTs as Datalog, checked by
property tests). Hard parts: edge to a deleted node (add-wins revives,
remove-wins cascades, or weak refs filtered at read: the common choice);
schema migration across replicas (Cambria lenses, DXOS epochs, migrate on
replay); tombstone GC needs causal stability, so snapshots/epochs;
encryption means the server can't merge, so it stores opaque blobs or
client-made encrypted snapshots.

**"Memograph."** Memgraph is a C++ Cypher server, not embedded, no
device sync. Embedded candidates: **Grafeo** (Rust, Apache-2.0, GQL,
Cypher, Gremlin, SQL/PGQ; Node, WASM, C FFI; no sync), **LadybugDB**
(Kuzu fork, Cypher, Node/WASM; no sync), **NodeDB-Lite** (embedded
multi-model with Loro-based CRDT sync to a server, Android Kotlin/JNI;
beta 2026-05; no E2EE), **Silk-graph** (Merkle-CRDT typed property graph,
Rust/Python, FSL licence).

**Our own prior art: routelab's `packages/graph-eventstore`** (Effect
4.1.1, Node). A content-addressed DAG of events (SHA-256 ids, backlinks
to parent events, no aggregates); `EventRegistry` with schema evolution
(`revisePayload`, `addBacklink`, `deprecate`); `Commutativity` rules;
swappable stores behind one `EventStore` interface (memory, KV over MMKV
on mobile, SQLite, Postgres) with shared contract tests; projectors with
checkpoints and leases; replication slices (`ReplicationStream`),
`SyncClient`/`SyncServer` over Effect RPC; tests with `@effect/vitest`
and `RpcTest` in memory. Patterns: `Context.Service`, `Layer.effect`,
`Schema.TaggedError` on the wire, `Config.nested`, exact version pins.
This already is most of a log-is-the-truth, graph-is-a-projection
system, with the in-memory/on-disk layering the user wants.
