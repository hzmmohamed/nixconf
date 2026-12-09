# kb learning: a first slice (design, 2026-12-09)

kb, the owner's knowledge system (core in the private repo `~/work/personal/kb`,
design in `docs/plans/2026-11-28-knowledge-core-design.md`), gains **learning**
as a native activity: inquiries broken into questions, learning sessions held
inside kb with a tutor that explains on a visual whiteboard, and what each
session leaves behind, the owner's own understanding. Shaped in conversation
with the owner on 2026-12-09. "Owner said" marks their decisions; the rest is
Claude's proposal, listed again in §9.

## 1. Intent and why

Owner said: the web prototype (kb PR #4) confirmed the direction: connections
between things, the tray, and a verbatim "why" on every save. It also showed
that knowledge is more than saved resources. It is also the **activities**
around them (watching, reading, a discussion with an AI while driving or at the
desk), and **recall** of what those activities taught. In an age of endless
information and thinly spread attention, the owner wants **focused, targeted,
roughly measurable learning**. Today's tools (Claude's or Gemini's list of chats
and list of artifacts) do not understand how knowledge builds up, how chats
connect or how they evolve.

The owner's own example: a two-day-old conversation about fully homomorphic
encryption (FHE) for ML inference (prompted by the Bell-0 release). The owner
started with a misconception (that the model might learn encryption), tested
hypotheses, and left with a core understanding: some operations behave the same
on ciphertext and plaintext, so a model's non-linear parts (ReLU, softmax) must be
reshaped into operations FHE supports. Lattice cryptography stayed fuzzy. Two
days later, recall took a minute of "I've forgotten it all" before the core came
back while explaining it aloud. There were no visuals; a visual explanation
might have grounded it better.

Owner said: what lasts is **core understandings** that stick and transfer across
fields, not facts. kb is a **tool, not a map of the owner's mind**: it must not
try to model every fact or how well it is known. What is practical: sessions are
recorded, processed overnight, and the next day kb prompts sessions that
solidify, deepen or extend what was learned, as part of a **daily learning
habit**, where any targeted activity counts (a new inquiry, a follow-up question,
a book chapter, a video).

## 2. Goals, non-goals, anti-goals

**Goals (this slice)**
- The learning model as **named classes** (owner said: semantic classes, pure
  Effect underneath): Inquiry, Question, Session, Understanding, Board.
- **Learning sessions inside kb** (owner said), with a tutor reached the way T3
  Code reaches Claude (owner said: borrow T3's approach and improve on it).
- A **visual-first whiteboard mode**: a constrained agent with one canvas,
  mostly visual, returning Effect UI components rather than a new text-heavy
  page each time (owner said). Diagrams with step-by-step reveals first.
- A session **ends with the owner's Understanding** in their own words, with
  solid / fuzzy / corrected marks.
- The **overnight step**, first as a button: a local model reads Understandings
  and proposes one targeted activity for the tray (deepen, extend, read).
- Everything a slice builds stays; nothing is a throwaway spike (owner chose
  approach C, §4).
- **Real daily use** (owner, 2026-12-09): sessions and Understandings survive
  reloads and nights. The kb-learn server keeps them in a real local replica
  (K1/K2a's encrypted, signed segment log on disk, sealed private fields), and
  the Claude Agent SDK writes **no plaintext** at rest: its own session files
  are turned off (or kept only in memory / under kb's encryption), with the
  transcript stored on the Session instead.

**Non-goals (here; later projects)**
- Recall and self-testing as their own features (owner said: later, but keep a
  practical path in view: §6.6).
- Live simulations on the board (owner said "it depends, contextual"; they come
  as parameterised blocks after diagrams).
- Session kinds other than tutor and a manual "I read / watched X" log; voice
  sessions while driving; importing chats from Claude.ai or Gemini.
- Free-form HTML / three.js artifacts (a later, sandboxed escape hatch).
- Video explainers generated offline.
- The full K3 API; the slice's save is the minimal one below.
- The phone. K2c and K2d pause during this work.

**Anti-goals (failure even if it works)**
- A commercial model reading private fields: the "why", reflections,
  Understandings, recall, or anything derived from them (core design §2).
- A chat list with a new name: sessions that do not connect to questions and
  leave no understanding behind.
- kb pretending to measure the owner's mind (scores per fact, mastery
  percentages).
- A board that runs model-written code in the page.
- Learning concepts bolted onto the core: the core stays generic (objects,
  properties, links); the classes are a layer above it.

## 3. Constraints

- **Effect throughout**, Effect UI for the interface, pleat vendored
  (`vendor/pleat`, kb PR #4), effect 4.2.1 (ships `effect/ai`: `LanguageModel`,
  `Tool`, `Toolkit`, `Chat`, `McpServer`, structured output).
- **Core unchanged** (`spec/FORMAT.md`): new concepts are types, properties and
  relations defined through the existing meta-schema (types grow by use; a
  built-in type is one more Bootstrap-style definition, not a format change).
- **Privacy rule** (core design, owner decisions): private fields are read only
  by local open-weight models. Understandings, recall and transcripts are
  private by default. **Owner, 2026-12-09: the owner chooses per session** what
  the tutor sees beyond the session's own conversation and kb's shareable view:
  starting a session, they tick which Understandings to share, and sharing is
  their explicit write (a `SensitivitySet` lifting that Understanding to
  shareable). An overnight proposal reaches Claude only as a Question the owner
  accepted (accepting is an owner write of its text).
- **The browser cannot drive Claude**: a localhost server is needed (T3's server
  uses `@anthropic-ai/claude-agent-sdk`, running Claude Code under the owner's
  subscription).
- Local models run on peacelily (llama-swap) or butternut; prompts to them carry
  private text, so they never leave the owner's machines.
- One shared UX for phone and desktop (owner, 2026-12-07); this slice is
  desktop-web first, laid out so the Desk's phone stacking still applies.

## 4. Approaches

| | Approach | For | Against | |
|---|---|---|---|---|
| A | Model first, then tutor, then overnight | most solid; nothing reworked | weeks before a real session; model designed before we know what a session produces | |
| B | Throwaway tutor spike, then the model | fastest feel | thrown away; tests the board without what a session leaves behind | |
| **C** | **One thin slice through model, tutor + diagram board, end-of-session Understanding, overnight as a button** | a real FHE-style session within one project; every part stays | each part starts small | **chosen (owner)** |

## 5. Decided

- Learning sessions happen inside kb (owner).
- The tutor is reached like T3 Code reaches Claude, improved on (owner).
- Effect AI for structured responses and tools where needed (owner).
- A constrained, visual-first whiteboard mode returning Effect UI components
  (owner).
- Diagrams vs simulations: contextual, chosen per explanation (owner);
  diagrams first (Claude, agreed in the approach).
- Recall and self-testing later (owner).
- Approach C (owner).

## 6. Design

### 6.1 The classes (a layer over the core)

A package beside `packages/web` (working name `@kb/learn`) defines each concept
once as an Effect Schema class and **compiles** it to the core's meta-schema:
one Type definition, its Properties (value kind, default sensitivity, single or
many) and the Relations it uses, all with fixed ids so every replica agrees. The
same class gives typed reads (decode an object's view into the class) and typed
writes (a class value to Writer commands). Types the owner makes by use stay
plain data; only kb's own concepts are classes.

*Claude's call (builder check):* no spec change. Question **reuses the existing
`TYPE_QUESTION`**; the other types are ordinary definitions with fixed ids,
written by one idempotent "install" batch, with their levels set explicitly by
`SensitivitySet` in that batch (Inquiry, Question, Board shareable; Session and
Understanding private), since ordinary definitions otherwise default to
private.

| Class | Is | Key properties | Links |
|---|---|---|---|
| **Inquiry** | a learning goal | title, status (active, paused, done) | has Questions (ordered) |
| **Question** | something to find out | text, state (open, answered, stashed) | part of Inquiry (optional); resources (Items) |
| **Session** | one learning activity | kind (tutor, log), started, ended, transcript (tutor only) | about Questions; produced Boards; produced Understandings |
| **Understanding** | a core idea in the owner's words | text (private), marks: solid / fuzzy / corrected spans or notes (private) | from Session; answers Question |
| **Board** | a whiteboard | blocks (structured data, §6.3), title | explains Question; from Session |

*Claude's call:* a session can leave **several** Understandings, one per core
idea, each optionally answering a Question. A revision (later, by recall) is a
**new value on the same Understanding**; the log keeps its history ("as written
by").

Project (the "doing" counterpart) and Item already exist. Recall (later) is a
Session kind that revises an Understanding: no new class.

### 6.2 The tutor

- **kb-learn server** (Bun + Effect, localhost only): owns the Claude
  conversation through `@anthropic-ai/claude-agent-sdk`, as T3's server does,
  and serves the web page.
- The tutor's **tools** are an `effect/ai` `Toolkit` exposed to Claude through
  the SDK's tool / MCP hook:
  - `board.draw(blocks)`: replace or extend the current board; input validated
    against the block schemas, rejected with the validation error otherwise.
  - `kb.lookup(query)`: search kb's **shareable view** for related things.
  - `question.propose(text)`: suggest a question for the inquiry (the owner
    accepts or not).
- A **system prompt** sets the mode: explain visually first, short text, ask the
  owner to put things in their own words, surface misconceptions.
- The session's transcript is kept on the Session, **private** by default (it
  holds the owner's own words). Understandings reach the tutor only when the
  owner ticked them for this session (§3).

### 6.3 The whiteboard

A fixed vocabulary of blocks, each an Effect Schema: box, arrow, label, formula,
group, and step (a reveal order over the others). The model returns blocks; kb
renders them with Effect UI and the pleat kit. A board is **data in the graph**
(a property holding its blocks), so it can be edited, linked and searched, and
needs no file store. Simulation blocks (parameters, sliders, drag handles) are
a later addition to the same vocabulary.

### 6.4 Ending a session

The session ends on a screen asking what the owner now understands: free text
(or dictated, through the existing dictation setup), plus marks on parts as
solid, fuzzy or corrected (a corrected mark records a misconception the session
fixed). It is written as an Understanding linked to the Session and its
Questions. The owner can also leave it empty.

### 6.5 The overnight step (a button first)

A job reads Understandings and their marks (private, so a **local model**,
called through `effect/ai` against llama-swap's OpenAI-compatible endpoint) and
proposes **one** targeted activity per day for the tray. *Claude's call:* a
proposal is a **Question** in state `proposed` (no sixth concept), linked to the
Understanding or resource behind it; accepting makes it `open` and offers to
start a session on it; dismissing removes it: deepen a fuzzy part,
extend with a follow-up question, or read/watch a linked resource. In the slice
it runs when the owner presses a button; scheduling it is later.

### 6.6 How recall fits later (not built here)

A recall session is the owner explaining an Understanding aloud from memory;
its transcript becomes a new revision of that Understanding, and the overnight
step compares revisions to pick what to deepen. No scores. Nothing in this slice
blocks it: Session kinds and Understanding revisions are already there.

## 7. Left to the builder

The block schemas' exact fields; how marks are stored (spans vs notes); the
server's process model and how the page talks to it; how the SDK tool hook is
wired to the Toolkit; the system prompt's wording; the seed inquiry (the FHE one
is the natural demo); the local model used for the overnight step.

## 8. Open

- When K2c/K2d resume, and whether the phone shell becomes React Native.
- Voice sessions and chat import as session kinds.

## 9. Claude's calls (not yet reviewed by the owner)

Five classes with Session and Understanding the only new ideas; recall as a
Session kind; boards as graph data with a fixed block vocabulary, no free code;
tutor tools board.draw / kb.lookup / question.propose; transcript kept on the
Session, private; the save is the K1/K2a disk replica behind the kb-learn
server; one daily
proposal from a local model; a package `@kb/learn` beside `packages/web`; a
localhost server using the Claude Agent SDK.
