# Knowledge system and voice diary: brainstorm notes

2026-11-28. Raw shaping notes from one conversation with the user, before
any design. Two projects came out of it, explored in separate threads:
**A. the voice diary** (more important to the user) and **B. the
knowledge/media system** (capture, tray, inbox, graph). They share parts but
are designed separately. "User said" = their words; "proposal" = Claude's,
not yet agreed.

## Prior notes in the repo

- `2026-11-22-phone-dictation-keyboard-design.md:277` (Later): *Voice diary
  (own design): record-first, audio kept, encrypted and synced;
  sentence-timed transcripts to browse and replay; re-transcribed as better
  models (Egyptian Arabic) appear; private LLM processing.* The diary is to
  live in the phone companion app (Pollen), next to the keyboard.
- `2026-11-17-backlog.md:88`: *Knowledge base / references beyond Zotero;
  photo and file organisation with local LLMs.*
- `2026-11-25-attention-tracker-design.md`: the second brain / media inbox
  is a separate project; seam §5.10 exports `media.consumed` (YouTube id +
  channel, article URL, seconds, finished) and attention-state changes.
  Its §3 constraints (model boundary, no plaintext at rest, key custody,
  capture never depends on the network) and storage choice (signed,
  encrypted, append-only logs in S3 → one brain → encrypted DuckDB) are the
  template for personal data in this fleet.
- `2026-11-24-pollen-keyboard-audit-and-ideas.md`: phone-local Parakeet is
  English only, Arabic needs the server's Whisper; Egyptian Arabic is where
  fine-tuning pays off (LoRA on peacelily, later); Pollen keeps a dictation
  journal (`YYYY-MM-DD.md`), not a diary.
- `2026-11-25-dictation-training-lab-design.md` §5.7: Arabic audio kept
  indefinitely, other audio 90 days.
- Existing tools: Zotero shared via Syncthing (`shared-zotero.nix`), vault
  (KeePassXC over Syncthing, `vault.nix`), Immich pilot on butternut.
  Obsidian removed from the default app set.

## Standing constraint

Personal data (diary audio/text, reflections, "why" notes) is processed by
**open-weight models on the user's hardware only** (peacelily, butternut).
No commercial model, including the agents building this, reads real
entries. Agents design; they never see the data.

## The user's history with tools (user said)

- **Google Keep**: frictionless chronological dump (throwaway notes like a
  price, lyrics, verses, links, reflections). After a year it was
  overwhelming: nothing got resolved, only carried along.
- **Notion**: a life system centred on projects (work and knowledge-based
  interests: coding, reading, topics). PARA in the mix; never stuck to one
  system. Projects still fit.
- **Obsidian**: plugins (todo, private search) and the Zotero plugin.
- **Zotero**: good at keeping everything (papers, YouTube, blog posts,
  highlights), but heavy, ceremonious, and blind to media types: no
  captions or indexing for YouTube, no quick surfacing of what matters.
- **Anytype**: followed since before its stable launch; drawn to its graph
  of typed objects, not tried deeply.
- **Social posts today**: saved inside Instagram/Facebook or sent to self on
  WhatsApp. Fragmented, unsearchable, bad for privacy. The sharpest pain.

## A. Voice diary (user said)

- Deeply personal. Recorded by voice more and more; sometimes written.
  Mixed Egyptian Arabic / English.
- Not an inbox: you don't process and clear an entry. The interface looks
  back into one's life: read old entries, reflect on an older entry, see
  general sentiment over the past weeks, record memories and link them to
  photos, ask questions and search "what did I say a year ago". Many
  recurring themes and ideas.
- Entries link to each other; related to work and knowledge but a
  self-contained system.
- Earlier wishes: everything recorded and kept, encrypted; transcripts with
  timestamps; indexed, searchable, summarised.

Proposals (not agreed): links point one way, a diary entry may reference a
project, question or saved item, the knowledge system never sees inside the
diary; photo links go to Immich.

### A, outcome (2026-11-28, diary thread)

Shaped into `2026-11-28-voice-diary-design.md` (approved), which holds the
decisions, the rejected options and the reasons. In short:

- Voice first (typing possible, not designed around); entries in mixed
  Egyptian Arabic and English, mostly through earbuds.
- Existing entries (paper, notebooks, voice memos, a notes app) come in
  by a backfill phase: read aloud and photographed, or imported with their
  original dates. Each entry has two dates: recorded, and what it is about.
- A weekly review the user tells first, then sees what the week's entries
  said, then adds to (no model-drafted review).
- Mood: an optional self-rating tap wins; a local model's guess fills
  gaps, marked as a guess.
- Photos link both ways (attach from an entry; "tell this one" from a
  photo), events group photos and entries inside the diary; Immich holds
  originals, album mirroring opt-in with neutral names.
- Links to the knowledge system go one way, by an explicit "send" of
  selected words.
- Resurfacing ("a year ago today") shows everything.
- Daily and weekly nudges are welcome; no streaks.
- Storage reuses the attention tracker's pattern as a separate system;
  hiding everyday, a rare deliberate purge; one evening moment shared with
  the tracker (its chips, the diary's recording).

## B. Knowledge / media system (user said)

**Inbox as the shape of life.** Every input gets a definite output that
clears it, even if it returns. Not inbox zero, a healthy processing rate.
Inboxes of questions, material, videos, comedy, movies: something to look
forward to (a weekend list) instead of holding it all in memory. Pacing,
not a strict plan ("what is a healthy rate of acquisition?", "how am I
progressing on the questions that matter most?").

**Capture is where the work is.** Each save carries *why*: free-form,
kept verbatim, then turned by a local model into graph links (example: a
paper on a model's architecture saved "to understand its KV cache because I
run it locally" links to the llama setup, peacelily, related papers, the
question). Knowledge is contextual; things live in relation to other
things. Digital store ≠ what is internalised in the head; the system holds
metadata about *the user's relation* to items, not just facts.

**Questions as units.** Pursuit of knowledge starts with an inquiry,
gathers resources/observations, ends answered or still open. Objective
answers (how rockets steer in space) and subjective ones (sub-agents vs
threads). Questions can be stashed ("how do bees communicate?"). Rough map:
know / don't know but want to / don't care (discard).

**Lifecycle.** Tentative ("interesting, look when focused") → consumed →
out of the inbox, which needs its own reflection (spoken or typed). Ends
as: reference; a library of things dear (documentaries, old songs, short
films, like a YouTube playlist); key moments/highlights only; scoped to a
project and archived with it; discarded (irrelevant, near-duplicate).
Where kept things live: unclear, to be found by using it.

**Highlights.** A self-contained quote/idea can be an object of its own;
a key point inside a paper stays attached to its source.

**Two modes.** Mindful scrolling (10–20 saves in an hour after a week off
social media) and focused work on a topic. Mindless scrolling is
something to prevent.

**Saving on the phone.** A prompt to type or say why, skippable. Possibly
suggestions from a fast lookup in the existing graph ("fits this, this or
this?"). A **tray** (Claude's name): bounded (~20), emptied daily before the
reasons fade, the "back to the tent, sort the rocks and twigs" step; also
gives batch/rate-limited extraction time.

**Mechanical processing** (captions, bibliography, summaries, indexing) is
async background work with its own state, distinct from processing in the
head.

**Getting posts out of platforms.** Scraping is blocked; full-post
screenshots are unreliable (scrolling screenshot often not offered). The
user is willing to supply credentials for a headless browser. Proposals:
an Android accessibility service in Pollen reads the post text on screen
plus a screenshot for images (one-time manual permission for a sideloaded
app); headless browser on butternut for public pages, with the risk that a
logged-in automated session gets the account flagged. To test in a spike.

### B, second conversation (2026-11-28)

**What a save is for (user said).** It varies by what was saved: an
upcoming event (a play, a screening) goes to the calendar; a past event
that was missed is saved too; social commentary is to read; a podcast is
to listen to later; a photo or painting is kept. The "why" is often an
intended *action*, and the kind of thing decides where it ends up.

**Zotero (user said).** Not precious about it. Bloated (a Firefox
wrapper), search by name only, rarely indexes contents, links are manual
and only visible on the entry they're attached to, no graph; v7 is mostly
a new look; the useful bits are plugins (often Chinese-only UI). Over the
years it has given little value.

Proposals (not agreed): this system is the centre, not Zotero; Zotero at
most a later export for citations when writing (or dropped). Saves carry a
*kind* (event, read, listen, watch, image, …) that picks a default
destination, e.g. an event's date and place go to the calendar from the
tray. Pollen gets an Android share target (it has none today: only the
launcher and the IME) as the first capture path; the accessibility reader
only for when a share yields a bare link. attn's `media.consumed` (§5.10)
can mark items consumed automatically.

**Missed events (user said).** Mostly saved to catch the next one, though
often a miss is just a miss. The graph naturally needs venues, artists
and the like.

**Grow the schema by use (user said).** Don't design every type up front;
let types (venues in Cairo, …) and features surface as real cases come up,
and build a thing only when a real case makes it useful. The graph evolves
over time.

Proposals (not agreed): start with a handful of types (item, question,
project, highlight) and make adding a type or a link kind a cheap,
everyday act, not a schema migration; the local model may *suggest* a new
type from repeated "why" notes but never creates one silently.

**Where the tray is sorted (user said).** Unsure, to be found in
practice; start on the phone, the most mobile device.

**Anytype (user asked).** Wants to know what it offers before choosing:
integration points (can a custom app or inbox view sit on it?), how it
stores data, lock-in, openness, privacy.

Findings (checked on hazel, offline, from the nixpkgs build
`anytype-0.53.1` in the store; items marked *memory* are unverified):
- **Local API**: the desktop app's Go helper (`anytypeHelper`, from
  anytype-heart) serves REST on `localhost:31009`: `/v1/spaces`,
  `…/objects`, `…/types`, `…/properties` (+ tags), `…/lists/{id}/views`,
  `…/templates`, `/v1/search`; API keys through `/v1/auth/challenges` →
  `/v1/auth/api_keys` (a code shown in the app). So a custom tray/inbox can
  create and query typed objects. Strings mention MCP (official MCP server:
  *memory*). It runs only while the desktop app is running and unlocked;
  the Android app has no such API. A headless CLI/server exists (*memory*).
- **Storage**: SQLite through `anystore` (badger code still present);
  objects are logs of signed changes synced by any-sync, encrypted with
  keys from the 12-word recovery phrase (*memory*). Sync via Anytype's
  nodes, a self-hosted any-sync network, or local-only/LAN (*memory*).
  Local store at rest: object data encrypted, but the object store and
  full-text index are plaintext (see the research doc).
- **License**: "Any Source Available License 1.0": source-available, not
  OSI open source (nixpkgs builds it from source). any-sync is MIT
  (*memory*).
- `~/.config/anytype` on hazel holds only Electron caches: no account set
  up yet.

Full research (docs, forum reports, build-our-own options):
`2026-11-28-knowledge-system-research.md`.

Implications (proposals, not agreed): typed objects with user-made types
and relations match "schema grows by use"; the tray/inbox would be our own
UI over the API, Anytype's UI for browsing the graph; phone capture can't
write into Anytype on the phone, so Pollen queues and a desktop/server
instance ingests; key custody clashes with attn §3.3 if the unlocked app
runs as the user on an agent host (butternut); lock-in is bounded if our
own append-only capture log (attn-style) stays the source of truth and
Anytype is a view built from it.

**Direction (user said).** Build our own, boldly: don't conform to tools
that are almost aligned; chase the ideal version with diligent engineering
rather than short-term pragmatism. Effect throughout (as in routelab),
layered so the same core runs in memory (tests) or on disk. Learn from or
partly adopt others (Karakeep's platform fetching, Anytype's model,
codemix's graph). A graph CRDT as the source of truth; other forms (graph
for retrieval, search) derived and synchronised from it.

**Core approach: B, chosen (user said).** Our own graph CRDT where the
event log is the CRDT: signed, encrypted, content-addressed events
(item, why, link, type…) whose projection is order-independent; graph,
search and chat index are projections (in memory or on disk). Considered
and not chosen: A, a Loro/Automerge document with our graph on top; C,
Effect's `eventlog` with graph rules in conflict handlers. Prior art:
routelab's `graph-eventstore`. The user pointed at
[front-depiction/Effect-CRDTs](https://github.com/front-depiction/Effect-CRDTs)
(MIT, early, 15 commits, 6 stars): Effect state-based CRDTs (G/PN
counters, G/2P/OR sets, LWW/MV registers, LWW map), Schema-based
persistence, property tests for commutativity, associativity,
idempotence; no graph CRDT, no network protocol. Candidate primitives
for B's merge rules (or a model to follow).

**Memgraph (user said).** The name was Memgraph, an open-source graph
database on GitHub; the transcription garbled it and the agent searched
the web for the wrong word. (Research note: Memgraph runs as a server,
not embedded.)

**The knowledge system as context for agents (user said).** Saying a
known thing while dictating to an agent (T3 Code via Pollen) should: be
transcribed correctly, be linked to its object in the knowledge system,
and reach the model with its relevant metadata or a link to where the
knowledge system's API serves it, so the model reads it fast instead of
guessing with web searches (hit or miss, wasted tokens, possible
misunderstanding). Integration points:
1. The dictation vocabulary (training lab / Pollen profile) is fed from
   the knowledge system's objects.
2. Linking in the prompt: a hook or pre-processing step, or inside
   Pollen, that links words matching the personal dictionary to objects.
3. Explicit triggers: a spoken cue ("this is from my knowledge system"),
   or a button pressed before and after the word while recording; the
   transcript between the two timestamps is searched and hyperlinked.
Richer coding sessions are the payoff.

**Field sensitivity (agreed).** Every field of an object is marked
shareable or private. Shareable (may reach commercial coding agents):
public facts such as name, URL, description, type, links to other public
objects. Private (open-weight local models only): "why" notes,
reflections and anything derived from them, unless the user marks a
specific one shareable. The agent-facing lookup serves shareable fields
only.

**Sub-projects and order (agreed).** Designed one at a time:
1. Core: event log as graph CRDT, merge rules, types that grow by use,
   field sensitivity, projections (graph, search), encrypted sync,
   in-memory for tests.
2. Capture and tray in Pollen: share target, "why" prompt, daily tray,
   sort by kind.
3. Agent context: vocabulary from objects, prompt linking, button cue,
   agent lookup service (shareable fields only).
4. Fetch and enrichment: posts and pages, captions, summaries, link
   suggestions from "why" notes confirmed in the tray.
5. Questions, inboxes, reflections, chat (local models).

**Core: whole graph on the phone (user said).** Pollen holds a full
replica: browse and search offline, "fits this?" at save time.
Proposals (not agreed): merge rules and projection implemented twice
(Effect TS, Kotlin) and held equal by a shared conformance suite (golden
event sets → expected graph, plus generated shuffles), rather than
embedding a JS runtime in Pollen; the phone keeps text, metadata and
thumbnails, media stays on desktops/server and is fetched on demand.

**Core design** (sub-project 1): `2026-11-28-knowledge-core-design.md`.

## Open (next to explore)

- A: capture flow and interface on phone and desktop; what "ask the diary"
  looks like; sentiment/themes; storage and key custody (reuse attn's
  pattern?); re-transcription as models improve; how entries reference
  photos and knowledge items.
- B: object types and the graph; where questions live and how items attach;
  the tray and inbox UI; what happens to Zotero, Keep-style quick notes,
  existing saved posts; storage engine (Anytype-like vs own).
