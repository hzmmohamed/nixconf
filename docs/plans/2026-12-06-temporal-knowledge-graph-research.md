# Knowledge system: temporal and bi-temporal graphs (Graphiti and alternatives)

2026-12-06. Research round for kb (`2026-11-28-knowledge-core-design.md`),
building on `2026-11-28-knowledge-system-research.md` §3–§4, which it does
not repeat. Question from the user: should kb adopt a **bi-temporal**
model as Graphiti does (valid time + transaction time on every fact),
instead of or on top of its own graph? Sources: web search, Graphiti's
source on GitHub (`main`, read 2026-12-06), kb's `spec/FORMAT.md` and
rulings. Versions, licences and dates are as of 2026-12-06. "From
memory" marks what was not re-checked this round; "secondary" marks
blog-level sources.

**Short answer.** Keep kb's log and fold. Transaction time is already
there (the log); what is missing is valid time, and it is small: an
optional validity interval on links, read by the query layer, never by
the merge rules. Graphiti's engine is not adoptable (Python, server
graph DB, mutable rows, an LLM in the write path), and what is worth
taking from it is about 40 lines of date arithmetic and three ideas.
Recommendation and open questions: §6–§7.

## 1. Graphiti, in depth

**What it is.** A Python library (`graphiti-core`), not a server.
Apache-2.0, v0.32.1 (2026-11-24), ~33k stars, 591 open issues, pushed
daily, still pre-1.0 with breaking changes in most minor releases
([repo](https://github.com/getzep/graphiti),
[releases](https://github.com/getzep/graphiti/releases)). The paper is
[arXiv 2501.13956](https://arxiv.org/abs/2501.13956) (2025-01). It needs
a graph database: Neo4j 5.26, FalkorDB, Amazon Neptune (+ OpenSearch for
full text), or, new in 0.32, **Relate**, Neo4j's embedded Rust engine
that runs inside the Python process (Apache-2.0, launched 2026-11;
[Neo4j Labs](https://neo4j.com/labs/genai-ecosystem/relate/)). **Kuzu
was removed in v0.32.0.** The repo's MCP and REST servers are labelled
reference implementations with no authentication, "not production
deployments" (README).

**Open vs Zep.** Zep (commercial) adds its own graph store (Konig),
users/threads/ingestion, governance, a dashboard, TS/Go SDKs and tuned
retrieval; managed or in the customer's cloud. Everything about the data
model and the extraction pipeline is in the open library (README "Zep vs
Graphiti").

**Data model** (`graphiti_core/nodes.py`, `edges.py`):

| Thing | Fields that matter | Time fields |
|---|---|---|
| Episode node | raw `content`, `source` (message/json/text), `source_description` | `valid_at` (reference time of the source), `created_at` |
| Entity node | `name`, `labels`, `summary` (LLM text, **overwritten**), `attributes`, name embedding | `created_at` only |
| Entity edge = a **fact** | `name` (relation), `fact` (a sentence), `episodes[]` (provenance), `attributes`, embedding | `valid_at`, `invalid_at`, `created_at`, `expired_at`, `reference_time` |
| Community node | LLM summary of a cluster | `created_at` |
| Episodic / community edges, Saga node | membership and ordering | `created_at` |

So the premise "every node and edge carries both times" is **not what
Graphiti does**: only entity edges are bi-temporal. Entities have a
creation time and a summary that is rewritten in place; a past state of
the graph cannot be rebuilt. There is no confidence field.

**The temporal fields.** `valid_at`/`invalid_at`: when the fact became
and stopped being true in the world. `created_at`: ingestion.
`expired_at`: "when Graphiti marked the edge as invalidated (transaction
time)". Two details from the code weaken the "transaction time" label:
an edge that arrives already carrying an end date gets `expired_at =
now` at once, and expiry is a **mutation of the stored edge**, not a new
record. Queries are filters on these four dates
([temporal model docs](https://mintlify.com/getzep/graphiti/concepts/temporal-model),
secondary); there is no "the graph as it was known on date T".

**Invalidation logic**
(`utils/maintenance/edge_operations.py`, `prompts/dedupe_edges.py`):

1. An LLM extracts entities and fact edges from the episode, and the
   dates of each fact relative to the episode's reference time (missing
   `valid_at` falls back to the reference time).
2. Hybrid search finds existing edges between the same nodes and
   similar ones. An exact text match short-cuts; otherwise **one LLM
   call** returns `duplicate_facts` and `contradicted_facts`. The prompt
   is full of guards ("NEVER mark facts as contradicted unless the new
   fact explicitly makes the old fact false"), which shows where it goes
   wrong.
3. Plain code then does the dates (`resolve_edge_contradictions`, ~40
   lines): if the intervals don't overlap, nothing; if the old fact
   started earlier, `old.invalid_at = new.valid_at`, `old.expired_at =
   now`; if a contradicting candidate starts later than the new edge,
   the new edge is the one closed.

**LLM vs data model.** The LLM does extraction, date parsing,
deduplication, contradiction detection, entity summaries and community
summaries; it "works best" with providers that support structured
output, with local servers (Ollama, llama.cpp) supported through the
OpenAI-compatible client (README). Without an LLM what remains is the
schema above, step 3, `add_triplet` for hand-made facts (from memory),
custom entity/edge types as Pydantic models, and hybrid retrieval (BM25
+ vectors + graph distance, reranked).

**Separable ideas.** (1) Facts are first-class edges with a validity
interval; contradiction closes an interval instead of deleting. (2)
Every derived fact points to the episodes it came from, and episodes are
kept verbatim. (3) Ending a fact (`invalid_at`) is a different act from
retracting a record (`expired_at`). None of the three needs the LLM, the
graph DB, or Python.

**Maturity caveats.** Benchmark claims are contested: Zep and Mem0
publish conflicting LoCoMo/LongMemEval numbers for each other, and
audits found the benchmarks themselves unreliable
([Mem0](https://mem0.ai/blog/ai-memory-benchmarks),
[audit](https://dev.to/penfieldlabs/we-audited-locomo-64-of-the-answer-key-is-wrong-and-the-judge-accepts-up-to-63-of-intentionally-33lg);
both secondary and interested). TypeScript ports exist but are
single-author with no users
([graphiti-ts](https://github.com/2b3pro/graphiti-ts), 0★).

## 2. Prior art for temporal facts

**Vocabulary.** Valid time (also application, actual, world time) vs
transaction time (system, record time). Bi-temporal = both, so one can
ask "what did we believe on T about V"
([Fowler, Bitemporal History](https://martinfowler.com/articles/bitemporal-history.html),
from memory; SQL:2011 names them application-time and system-time
periods).

| System | Time model | Form | Licence / status | For kb |
|---|---|---|---|---|
| Graphiti 0.32 | valid + "expired" on fact edges, mutable | Python lib + graph DB | Apache-2.0, active | ideas only (§1) |
| [XTDB](https://github.com/xtdb/xtdb) 2.2.1 (2026-11-26) | full bi-temporal per row, SQL:2011 syntax, Postgres wire | JVM node (Kotlin/Clojure), log + object store | MPL-2.0, active | server only; single log, no offline writers, no E2EE |
| Datomic | transaction time (`as-of`, `since`, `history`); valid time is your own attribute | JVM; Datomic Local embeddable | binaries Apache-2.0, closed source ([2023](https://blog.datomic.com/2023/04/datomic-is-free.html)) | the model kb already has |
| [Datahike](https://github.com/replikativ/datahike) 0.8.2021 (2026-12-04) | transaction time, optional history | Clojure/ClojureScript | EPL-1.0, heading to 1.0 | wrong language |
| Datalevin, DataScript | none (Datalevin drops history on purpose) | JVM/native; JS in memory | EPL | no |
| [TerminusDB](https://github.com/terminusdb/terminusdb) 12.0.x | commit graph: branch, merge, time travel = transaction time | server (Prolog/Rust) | Apache-2.0, maintained by DFRNT since 2025 | no valid time, server |
| [Minigraf](https://github.com/project-minigraf/minigraf) 2.0.12 (2026-11-18; v3 in prerelease) | bi-temporal Datalog facts, `:as-of`, `:valid-from` | embedded Rust, one file; npm WASM, Android `.aar` via UniFFI (experimental tier) | MIT/Apache-2.0, 230★, one small team | closest embeddable find; no sync, no CRDT, no encryption, so at most a projection |
| NodeDB | bi-temporal across engines, CRDT sync tests | embedded + server | Apache-2.0 lib, BUSL server | no E2EE; young |
| OverGraph, Kronroe | validity windows on edges; bi-temporal facts | embedded Rust | Apache-2.0; AGPL-3.0 | too young (65★; unverified) |
| Raphtory | temporal graph analytics | Rust/Python | GPL-3.0 | analytics, not a store |
| AeonG ([VLDB 2024](https://www.vldb.org/pvldb/vol17/p1515-lu.pdf)), T-GQL | temporal property graph: anchors + deltas; interval-labelled paths | research (Memgraph fork) | — | confirms "current store + history store" split |
| SQL:2011 | `PERIOD FOR`, system-versioned tables, `FOR SYSTEM_TIME AS OF`, `WITHOUT OVERLAPS` | in MariaDB, Db2, SQL Server (system time), PostgreSQL 18 (application time constraints; from memory) | standard | the query vocabulary to copy |
| Wikidata | statement = claim + **qualifiers** (P580 start, P582 end, P585 point in time) + references + **rank** (preferred/normal/deprecated); dates carry a precision | data model | — | best model for human-scale facts: overlap allowed, deprecate instead of delete, fuzzy dates |
| RDF 1.2 triple terms (`rdf:reifies`), named graphs | statements about statements | W3C, still Working Drafts ([Concepts](https://www.w3.org/TR/2025/WD-rdf12-concepts-20251205/)) | — | same idea as a link with an id |
| schema.org `Role` | an intermediate node with `startDate`/`endDate` between subject and object (from memory) | vocabulary | — | the "fact as an object" pattern, §4.2 D |
| Cognee | dates become Timestamp nodes; the event graph (`temporal_cognify`) was dropped after 1.6.2 ([docs](https://docs.cognee.ai/guides/time-awareness)); no supersession | Python | Apache-2.0, 34k★ | no |
| Mem0 | overwrites memories; graph memory left the open SDK in 2026-04 (secondary) | Python/TS | Apache-2.0 | no |
| Letta, LightRAG | none (memory blocks; static graph) | — | — | no |

Findings across them:

- **Nobody ships bi-temporal + multi-writer offline + E2EE.** Every
  bi-temporal store assumes one transaction log with one clock. That
  combination is exactly kb's log, so there is nothing to adopt
  underneath it.
- **Two designs for transaction time**: mutate rows and stamp them
  (Graphiti, SQL:2011 history tables), or keep an append-only log and
  derive (Datomic, XTDB, event sourcing). kb is the second kind, and
  Datomic's lesson applies: transaction time is for audit and debugging,
  and domain time must be modelled as data
  ([Val Waeselynck, 2017](https://vvvvalvalval.github.io/posts/2017-07-08-Datomic-this-is-not-the-history-youre-looking-for.html),
  the post Datalevin cites for dropping history).
- **Overlap is a policy, not a law.** SQL can forbid it per key; XTDB
  lets the later transaction win for the overlapped slice; Wikidata lets
  statements coexist and ranks them; Graphiti asks an LLM.

## 3. Personal knowledge graphs

**Academic.** Balog & Kenter, "Personal Knowledge Graphs: A Research
Agenda" (ICTIR 2019,
[Google Research](https://research.google/pubs/personal-knowledge-graphs-a-research-agenda/)):
a PKG holds entities that matter to one person whether or not they are
globally known, with a "spiderweb" shape centred on the owner, and links
out to public KGs where they exist. Skjæveland, Balog et al., "An
Ecosystem for Personal Knowledge Graphs" (AI Open 2024,
[arXiv 2304.09572](https://arxiv.org/abs/2304.09572)): population,
representation and use; the open problems they list are access control
per statement, provenance, and that work "remained mostly conceptual".
**PKG API** (WWW 2024 companion,
[arXiv 2402.07540](https://arxiv.org/abs/2402.07540),
[code](https://github.com/iai-group/pkg-api)): an RDF vocabulary whose
unit is a **reified statement** carrying provenance and access rights,
filled from natural-language statements. Temporal modelling is not a
focus of any of the three. **Solid**: now the W3C Linked Web Storage
group (formed 2024-09; Protocol 1.0 a
[Working Draft, 2026-07-28](https://www.w3.org/TR/2026/WD-lws10-core-20260728/));
a storage and permission protocol, server-side, no E2EE, adoption still
"lagging" by its own community's account. Not a fit, and no temporal
model.

**Companies** (little is published; this is what could be sourced):

- **Apple**: Photos builds "a private, on-device knowledge graph" of
  people, places, trips and events
  ([Apple ML Research, 2021](https://machinelearning.apple.com/research/recognizing-people-photos));
  the Saga platform papers describe a continuously built KG with
  per-fact provenance from many sources, and an on-device variant where
  all computation is local ([arXiv 2305.09464](https://arxiv.org/abs/2305.09464)).
  Own ontology, linked to the open-domain graph for public entities.
  Reports of a Siri "memory graph" on a fork of Kùzu are secondary
  ([MacRumors, 2026-11-09](https://macrumors.com/2026/11/09/siri-could-get-better-remembering-your-life)).
- **Microsoft**: the per-user graph is Microsoft Graph over the
  Substrate. Copilot "communication memory" is LLM summaries stored in
  the user's mailbox **for as long as the source data exists**: delete
  the email and the memory derived from it goes
  ([Microsoft, 2025](https://techcommunity.microsoft.com/t5/microsoft-365-copilot-blog/introducing-copilot-memory-a-more-productive-and-personalized-ai/ba-p/4432059)).
  That is derived data tied to its provenance, which kb's
  `derived-from` already allows.
- **Google**: "Personal Intelligence" (2026-01-14) is retrieval over
  connected apps (Gmail, Photos, YouTube, Search), off by default, with
  cited sources
  ([Google](https://blog.google/innovation-and-ai/products/gemini-app/personal-intelligence));
  no personal-graph model is published. **Meta**: nothing public found.

**What carries over.** Own vocabulary grown by use is the norm for
personal graphs (kb already does this); public entities get an optional
link out (a `same_as` URL or Wikidata id on an Artist or Venue) rather
than an imported ontology; the unit that carries provenance, access
level and time is the **statement**, not the node. In kb the statement
is the link (it has an id, a provenance and a level) and the property
write.

## 4. Fit with kb

### 4.1 Transaction time is the log, with three meanings

kb has no single clock, so "as known at T" must be said precisely:

| Meaning | Definition | Converges? | Cost |
|---|---|---|---|
| **as written by T** | fold of `{e : e.hlc ≤ T}` | yes, on every replica with the same events | none: the fold is a function of any event set. An HLC prefix is causally closed, since an event's HLC exceeds its parents' (K0 R7) |
| **as known at heads H** | fold of the causal past of a set of event ids | yes, exact | none in the fold; the caller keeps H (e.g. "what the agent saw when it answered") |
| as received here by T | by local arrival time | no, per replica | would need a local receipt journal; not recommended |

Graphiti's `expired_at` then needs no field: it is the HLC of the first
event that superseded or removed the write. A fact added offline on the
phone enters the past of "as written by T" when it syncs; that is
correct for the first meaning and is the reason the third exists. The
fold already keeps superseded writes in its state (it must, for
order-independence); the view only shows live ones. So the cost of
transaction-time queries is a query parameter and a `history(object,
property | link)` read, both K3.

This is stronger than Graphiti: any past graph can be rebuilt exactly,
schema and sensitivity included.

### 4.2 Valid time is data on a statement

Today a link can be added or removed. `LinkRemoved` conflates "this
ended" with "this was wrong", and a `PropertySet` that supersedes
another hides it. Valid time means a statement can stay in the graph,
closed. Four ways to carry it:

| | Option | Format change | Fold change | Notes |
|---|---|---|---|---|
| A | `valid_from`/`valid_to` fields on `LinkAdded` | yes (new keys) | small | an older replica drops unknown keys silently, so it would show closed facts as current: breaks fail-closed |
| B | new event `ValiditySet {target, interval, supersedes}` | new kind | a register per target, the `SensitivitySet` machinery | atomic interval; older replicas fail closed (R27); covers only time |
| **C** | **properties on links**: a `PropertySet` whose `object` is a link id, plus one Bootstrap property `valid` | none on the wire (ids share the UUIDv7 shape) | registers and levels for links; links gain `properties` in the view | time, a per-link "why", source, confidence all ride one mechanism; conflicts and sensitivity come for free. This is the property-graph edge and the Wikidata qualifier |
| D | a fact as an **object** (schema.org Role, n-ary relation): type `Stint` with ref properties and a `valid` date | none | none | works today; traversal is two hops; right for facts with more than two parties |

Whichever is chosen, three rules keep it cheap:

- **The fold stores validity, it never interprets it.** Merge rules stay
  as they are; "as of" is a filter in the query layer. The Kotlin fold
  gains at most "links have registers" (C) or nothing (D).
- **One value, not two.** A single interval value (an EDTF / ISO 8601-2
  string such as `2019-06/2023`, `2023-03-14/..`) is one register, so
  two replicas can't merge into a start after an end. `date` values are
  unchecked strings in K0, so this needs no new value kind, only a
  pinned grammar with shared test vectors for parsing and comparison.
- **Partial precision is required.** "Since 2019" must not become
  2019-01-01T00:00Z, which is what Graphiti stores. Wikidata's
  precision field and EDTF both solve it; compare by bounds.

Property values (a Project's status) keep "current value + log history"
in v1. When the change is recorded when it happens, transaction time
approximates valid time, which is also Graphiti's fallback. A value that
needs real backdating becomes a link or a fact object.

### 4.3 Conflicts between replicas

- **Two replicas set different intervals on the same link**: the
  register rule as it stands. Both kept as siblings, highest HLC shown,
  flagged conflicted, resolved in the tray.
- **Two links assert overlapping periods for a relation that should
  hold one value at a time** ("lives in"): "at most one at any instant"
  is a global invariant, and no CRDT keeps one without coordination.
  Don't try in the fold. Let both exist (Wikidata), let the relation's
  definition say `one-at-a-time`, and have the projection flag the
  overlap as a conflict to resolve. Never shorten a stored interval
  automatically.
- **A model proposes that a new fact ends an old one** (Graphiti's
  step 2–3): it writes a derived, private `valid` on the old link; the
  owner confirms it in the tray. That is the existing rule for derived
  links, and it keeps the LLM out of the merge path. Step 3's date
  arithmetic is the only code worth porting, into sub-project 4/5.

### 4.4 Privacy and erasure (new constraints this raises)

- **Levels are always judged now, over all events, never as of T.** A
  value shareable last month and private today must not reach an agent
  through an "as known at" query. Simplest rule: the agent surface has
  no transaction-time queries in v1; valid-time filters only, over the
  current shareable view.
- A link's validity is private if the link is; the interval of a
  shareable link is shareable only if `valid`'s level is (the existing
  value rule).
- "Never lose history" is the opposite of **erasure** (design §9, open).
  XTDB has `ERASE` and Datomic excision for this reason. Bi-temporal
  queries raise the value of the field-key answer that K1-D4 deferred.
- Snapshots (compaction) will bound how far back "as written by" can
  go; say so when they are designed.

### 4.5 Queries

| Question | How |
|---|---|
| now | fold(all); keep statements whose interval contains today or have none |
| as of valid date V | fold(all); filter intervals containing V |
| as written by T | fold(events with hlc ≤ T) |
| as known at T about V | both |
| history of one fact | all writes on its register or link id, each with [written, superseded) |
| what changed since T | diff fold(T) against fold(now): digests, agent context |

A few thousand items fold in milliseconds, so re-folding a filtered set
per query is enough; cache by T if it ever matters.

### 4.6 Cost

- **K2** (Kotlin fold): C adds link registers to the port and to the
  conformance vectors; D adds nothing. Either way the format is far
  cheaper to change **before** K2 than after: today one desktop replica
  and no second implementation exist.
- **K3**: `asOf {valid?, written?}` on queries, `history`, the overlap
  flag, the interval parser (TS and Kotlin, shared vectors). Perhaps a
  week on top of K3 as planned, mostly tests.
- Search projection: index the interval's bounds as two columns.

## 5. Options

| | Option | For | Against |
|---|---|---|---|
| a | Adopt an engine (Graphiti, XTDB, Minigraf) as the store | bi-temporal queries today | none runs as a full, encrypted, offline-writing replica on the phone and in TS; all would sit beside the log as a second truth; Graphiti puts an LLM in the write path and private text in a graph DB |
| a′ | An engine as a **projection** (Minigraf via WASM/`.aar`) | Datalog with `:as-of` for free | plaintext file unless wrapped; small project; kb's fold already answers the same questions |
| b | Graphiti's model as a layer: episodes, entities, fact edges with four timestamps | familiar to agent tooling | stores as fields what the log already derives; its mutable `expired_at` contradicts an append-only fold; entity summaries are not history-safe |
| **c** | **Keep the model; add validity on statements and as-of queries** (§4) | smallest change; convergent; private-wins intact; Kotlin stays simple | we own the interval grammar and its tests |
| d | Full Datomic-style rewrite to EAV datoms with time on each | uniform | discards K0/K1's proven fold for no new capability |

## 6. Recommendation

**(c), using Graphiti's three ideas and none of its code.**

1. **Transaction time**: no new data. Define "as written by T" and "as
   known at heads H" in `spec/FORMAT.md` §4 as folds over a subset, add
   `history` and `asOf` to the K3 query API. Owner surface only.
2. **Valid time**: properties on links (option C) with one Bootstrap
   property `valid` holding an EDTF interval; fact objects (D) for
   n-ary cases, which need nothing. Decide before K2.
3. **End vs retract**: closing a link's `valid` means "it ended";
   `LinkRemoved` means "this record was wrong". The tray and CLI offer
   both.
4. **Overlap**: allowed; relations may be declared one-at-a-time, and
   the projection flags violations as conflicts. No automatic
   truncation.
5. **Extraction** (sub-projects 4/5): a local model proposes facts and
   interval closures as derived, private writes with provenance to the
   Item or note they came from; Graphiti's contradiction prompt and
   date arithmetic are the reference. Not part of the core.

Why not more: kb's facts are mostly "I saved this, for this reason, for
this question", where the capture time is the fact. Time-varying world
facts (projects, people, places, the diary's "recorded vs about") are
the minority that benefit, and they are served by an optional interval.
Making every node and edge bi-temporal would tax every query and the
Kotlin port for the common case that doesn't need it; Graphiti itself
doesn't do it.

**Changes to the design doc if accepted** (not made here):

- §2 goals: add "history is queryable: by when it was written and by
  when it was true".
- §5.3: links may carry properties; Bootstrap property `valid`
  (interval, EDTF); relation definitions gain a cardinality-in-time
  flag.
- §5.4: one paragraph, "validity is stored, not merged"; overlap is a
  projection-level conflict; end vs retract.
- §5.7/§5.8: `asOf` and `history`; the shareable view answers "now" and
  valid-time filters only; levels are never evaluated as of a past T.
- §7: the format part lands before K2; the query part in K3.
- §9: erasure gains weight; snapshots bound transaction-time reach.
- `LinkAdded.provenance` may want several sources (Graphiti's
  `episodes[]`), so a fact confirmed twice shows both.

## 7. Open questions for the user

1. **Which facts do you expect to change over time?** If the honest
   list is short (project periods, people and places, diary events),
   option D alone, with no format change, may do for a year. If links
   themselves should carry a "why", C is worth it now.
2. **C before K2?** It changes the fold and the vectors while only one
   implementation exists. Yes / defer and use D meanwhile.
3. **Date precision**: is EDTF (year, month, day, open ends,
   approximate `~`) the right grammar, or are plain ISO dates enough?
4. **Overlaps**: flag only for relations marked one-at-a-time
   (proposed), or flag every overlap on the same relation and pair?
5. **Agents and history**: confirm that the agent surface gets no
   "as written by" queries in v1.
6. **Erasure**: does queryable history change your "decide as it comes
   up" position (design §9)? A deleted "why" would stay reachable
   through history unless field keys are built.
7. **Properties with history in the UI**: is "status changed on …" from
   the log enough, or do you want to backdate property values too?
