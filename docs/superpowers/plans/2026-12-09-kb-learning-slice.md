# kb learning, a first slice: implementation plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** One thin slice of learning in kb, for real daily use. The owner keeps
inquiries and questions, holds a tutor session with Claude on a diagram
whiteboard, ends it with Understandings in their own words, and presses a
button for one proposal from a local model. All of it is saved in the
device's own encrypted replica, and nothing is written in plaintext at rest.

**Architecture:** A pure package `@kb/learn` defines the five classes once.
They are compiled to the core's meta-schema under fixed ids and installed by
one idempotent batch. On top sit the learning writes and reads as functions
over a batch or a view. A localhost Bun server (`packages/learn/server`) owns
four things:
- the replica, opened under the CLI's lock for each operation;
- the Claude conversation, through `@anthropic-ai/claude-agent-sdk` with
  persistence, built-in tools and filesystem settings all off;
- the tutor's `effect/ai` Toolkit, served to Claude as an Effect `McpServer`
  on the same server;
- the overnight job, against an OpenAI-compatible local model.

The page is a second Effect UI entry in `packages/web`. It speaks to the
server by Effect RPC. Everything sent to Claude is read from the fold's
`shareableView` or from the session's own conversation. That is one code
path, and it is tested.

**Tech Stack:** Bun 1.3, TypeScript (strict), effect 4.2.1 (`effect/ai`,
`effect/rpc`, `effect/http`, `effect/ui`), `bun:test`. One new dependency:
`@anthropic-ai/claude-agent-sdk` 0.3.321 (the version T3 Code runs), in the
server only.

**Spec:** `docs/superpowers/specs/2026-12-09-kb-learning-design.md` (nixconf;
"the spec" below). Context: `docs/plans/2026-11-28-knowledge-core-design.md`
§2, §5; `design/kb-web/decision.md`. In kb: `spec/FORMAT.md` (§3 Bootstrap
ids, §4.3 objects, §4.6 sensitivity, §4.7 shareable view; unchanged by this
plan), `docs/k2a-rulings.md`. Written against kb `origin/main` 338c6e8 (K0,
K1, K2a and the web prototype merged).

**K2b is not needed.** The slice runs on one device and never syncs, and K2b
(kb PR #3: revocations, manifests) touches neither the writer's `create` nor
the fold. Branch from `main`. If K2b merges first, Task 1 rebases with no
conflict in substance.

## Global Constraints

- The core format is unchanged: no edit to `spec/FORMAT.md`. New concepts are
  Type, Property and Relation definitions written through the writer (spec §3).
- Private fields are read only by local open-weight models. Understandings,
  marks and transcripts are private by default (spec §3, anti-goals).
- What the tutor sees beyond its own session's conversation is `shareableView`
  only. An Understanding reaches it only after the owner's explicit
  `SensitivitySet` write at session start. A proposal reaches it only as a
  Question the owner accepted, and accepting is the owner's write of its text
  (spec §3).
- No plaintext at rest. The Claude Agent SDK runs with `persistSession: false`.
  Transcripts live only as sealed values on the Session (spec §2, "Real daily
  use").
- The board never runs model-written code. Its content is a fixed block
  vocabulary, checked against Effect Schemas (spec §6.3, anti-goals).
- No scores, no mastery percentages (spec anti-goals).
- The core stays generic. Learning lives in `@kb/learn`. The only core edit is
  Task 1's generic writer option.
- The server listens on `127.0.0.1` only, as `packages/web/serve.ts` does.
- Effect throughout: effect pinned at `4.2.1`, Effect UI and pleat for the page
  (spec §3). Tests never reach a real model or a real Claude. They use fakes.
- Code cites decisions as `L1-Dn` (below), like `K2a-Dn` today.

## Decisions in this plan (Claude's calls, flagged for the owner)

Each entry gives what was decided, why, and what it costs if it is wrong.

Model
1. **Layout.** `packages/learn/src` is pure and safe in a browser: ids,
   classes, install, board, learning functions, read models and the RPC
   contract. `packages/learn/server` is Bun-only (replica, SDK, MCP, local
   model) and the page never imports it. The page is `packages/web/learn.html`
   plus `src/learn/`, so it shares the kit and pleat. The seeded Desk stays as
   it is. Cost: three places to look.
2. **Fixed ids in a block of their own.** The ids take the form
   `00000000-0000-7000-8001-NNNNNNNNNNNN` (the Bootstrap shape with variant
   group `8001`, which fits `UUID_V7_PATTERN`). Install writes each definition's
   name. If two devices install concurrently before syncing, they conflict only
   on name registers (identical values), and Keep settles that. In this slice
   only one device runs kb-learn.
3. **Reuse the starting properties.** `name` (`PROP_NAME`) holds an Inquiry's
   title, a Question's text and a Board's title. `kind` (`PROP_KIND`) holds a
   Session's kind. This means no parallel "title" property, and the Desk's
   Question rows keep working.
4. **Structured fields are JSON text values.** Blocks, transcript and marks
   are each one `text` value, encoded with `Schema.fromJsonString`. A
   `list` value is too weak for nested data. Cost: no fact-level history
   inside them. The log keeps whole versions.
5. **Marks are quoted notes**: `{ kind: "solid" | "fuzzy" | "corrected", text }`.
   `text` is a phrase copied from the Understanding, or a note. There are no
   character offsets, so editing the text cannot break a mark.
6. **Question order is a `rank` number** on the Question, set to the highest
   rank in its inquiry plus one. Membership is the `part of` link. There is no
   reorder UI in the slice.
7. **Sharing is durable, and unticking takes it back.** The start dialog shows
   every Understanding, with shared ones already ticked. The ticks are the
   exact shared set after the start: lift what is newly ticked, and lower and
   reseal what was unticked (correction 3).

Server
8. **The replica is opened per operation, under the CLI's lock**
   (`withLock` + `Session.open`, as `kb watch` does around each sync), so `kb`
   commands still run beside the server. The cost is one full replica open per
   read or write; Task 12 measures it. Fallback: hold the lock for the server's
   life and tell the CLI to wait.
9. **The transcript is saved after every completed turn**, as a whole new
   value. A crash loses at most the turn in flight. Cost: a quadratic number of
   bytes, about 120 KB per 20-turn session (estimated), all sealed.
10. **Tools reach Claude over MCP on HTTP.** The Toolkit is served by
    `McpServer.layerHttp` at `/mcp` on the same server. A per-session bearer
    token tells a tool call which session it belongs to (`HttpServerRequest`
    is a request service handlers may read, `effect/ai/McpServer.ts:196-205`),
    the way T3 passes `{type:"http", url, headers}` (T3
    `ClaudeAdapterV2.ts:3040-3050`). The SDK's in-process `tool()` takes only
    zod shapes (`sdk.d.ts:130, 10324`), which would mean a second schema
    language.
11. **The SDK is hardened:**
    - `persistSession: false` becomes `--no-session-persistence`, which
      writes nothing to `~/.claude/projects` (`sdk.d.ts:1890-1900`).
    - `tools: []` turns off every built-in tool (`sdk.d.ts:1715-1726`).
    - `settingSources: []` loads no user settings, hooks or CLAUDE.md
      (`sdk.d.ts:2355-2367`; the default loads all of them).
    - `strictMcpConfig: true` and `allowedTools: ["mcp__kb__*"]`.
    - `canUseTool` denies anything else.
    - `cwd` is `$XDG_RUNTIME_DIR/kb-learn` (tmpfs).
12. **Resume replays the session.** After a server restart or a crash of the
    CLI process, the next message opens a fresh query whose first user turn
    carries the saved transcript and current board. That is the session's own
    conversation (spec §3), and there is no SDK transcript to resume from.
13. **The binary and model are the owner's.** `pathToClaudeCodeExecutable`
    is `KB_CLAUDE` (default `claude` on `PATH`, the NixOS package), not the
    npm package's unpatched native binary. The model is Claude Code's default
    unless `KB_LEARN_MODEL` sets one.
14. **The page talks to the server by Effect RPC over HTTP (ndjson).** Every
    route checks `Host` against `127.0.0.1:<port>` / `localhost:<port>`, and
    `/rpc` also checks `Origin`. This defends against DNS rebinding and other
    pages. No token is needed for the page.

Board and overnight
15. **The board vocabulary:**
    - Box: text, plus `col` and `row` in a 6×6 grid.
    - Arrow: `from`, `to`, optional label.
    - Label: text, optionally `near` a block.
    - Formula: plain Unicode text in mono, with no TeX engine.
    - Group: title and members.
    - Step: the ids it reveals. Steps are in array order, and blocks in no step
      always show.

    Limits are at most 40 blocks and 200 characters of text per block. There is
    one Board per session.
16. **Overnight keeps one pending proposal at a time.** Pressing the button
    while one is pending returns it without calling the model. The default
    endpoint is `http://peacelily:9292/v1`, model `qwen3.5:9b-nothinker`
    (llama-swap, nixconf `modules/nixos/features/ai-server.nix:233`). The URL's
    host must be loopback, a bare hostname, a private address or `*.ts.net`,
    and anything else is refused at start.
17. **The local model is a hand-written OpenAI-compatible `LanguageModel`**
    (`LanguageModel.make` + `HttpClient`, `/chat/completions` with
    `response_format: json_schema`). effect 4.2.1 ships no OpenAI provider
    (correction 5). About 100 lines and no new dependency.
18. **A log session ("I read / watched X")** creates or reuses an Item by URL
    or name, and links Question `resource →` Item and Session `about →`
    Question. The overnight step reads `resource` links when it proposes "read".
19. **The "tray" for proposals is the Learn home's top card.** The Desk's
    tray is a seeded prototype. They join when the Desk reads the real replica
    (K3).

## Corrections to the spec

Found while planning. None reverses an owner decision.

1. **§6.1 "no spec change" holds for FORMAT, but the writer needs one generic
   option.** `create` always mints a UUIDv7 (`packages/replica/src/Writer.ts:484-491`),
   so fixed ids cannot be written today. FORMAT allows any non-Bootstrap id
   (§4.3). Task 1 adds `create(type, { id })`, which refuses Bootstrap ids.
2. **§6.1 / §3: the Understanding type must be shareable.** FORMAT §4.6: "An
   object override can lower an object, never lift it above its type". Under
   a private Understanding type, the owner's `SensitivitySet` could never make
   one shareable. So the type is shareable, and every Understanding is created
   with a private object override; its `understanding` and `marks` properties
   are private by default. Sharing writes four things:
   - an object override `inherit`;
   - `shareable` value overrides on both properties;
   - an `unseal` of each value.

   Session keeps a private type, so no Session ever reaches the shareable view.
3. **§3: sharing is a durable write, not a per-session view.** Once lifted, an
   Understanding is in the shareable view, so `kb.lookup` finds it in any later
   session too. The slice makes the start dialog's ticks the exact shared set
   (L1-D7). Earlier clear writes stay in the log, which is inside encrypted
   segments, and never return to the shareable view.
4. **§6.1's Question states omit `proposed`, which §6.5 introduces.** The
   select is `proposed | open | answered | stashed`. A proposed Question has a
   private object override until accepted.
5. **§6.5 "effect/ai against llama-swap's OpenAI-compatible endpoint"**: there
   is no OpenAI provider in effect 4.2.1 (`node_modules/effect/src/ai/` has only
   `OpenAiStructuredOutput.ts`), so the plan writes one (L1-D17).
6. **§6.4 "dictated, through the existing dictation setup"** needs nothing
   here. System dictation types into the focused field.

## Review Focus

The five failure modes the spec implies that are most likely to bite, each
with the test that pins it in its owning task:

1. **A second message while a reply is streaming**, from two tabs or a double
   Enter, is refused with "A reply is still coming". The transcript never
   interleaves. Test: Task 9, `say while a reply streams is refused`.
2. **The kb lock is held (by `kb watch` or `kb add`) when the owner ends a
   session.** The page gets `StoreError Busy`, the End screen keeps every
   draft, and Retry writes it. Tests: Task 6, `a held lock is Busy, not a
   hang`; Task 11, `a failed end keeps the drafts`.
3. **The Claude process dies, or is not logged in, mid-turn.** The page shows
   a `Failed` event with the CLI's reason, and the transcript stays as of the
   last completed turn. The next message reopens with a replay. Test: Task 9,
   `a dead query fails the turn and the next message replays`.
4. **Another web page, or a DNS-rebound name, calls the server.** It gets 403.
   An MCP call without the session token gets 401. Tests: Task 10, `foreign
   Host or Origin is 403`; Task 8, `a call without the session token is 401`.
5. **The local model returns junk, names an Understanding it was not given,
   or is unreachable.** No proposal is written and the page shows why. A
   public model URL is refused before anything is sent. Tests: Task 7,
   `junk, a foreign id or a dead endpoint writes nothing` and `a public host
   is refused`.

---

## File structure

```
kb/
  packages/replica/src/Writer.ts          Task 1: create(type, { id }), ReservedId
  packages/cli/package.json               Task 6: exports ./Session, ./Lock
  packages/learn/                         @kb/learn
    package.json, tsconfig.json, tsconfig.test.json
    src/Ids.ts                            fixed ids (L1-D2)
    src/Field.ts                          a class field: id, kind, level, codec
    src/KbClass.ts                        KbClass.make: typed read / create / update
    src/Classes.ts                        Inquiry, Question, Session, Understanding, Board; Turn, Mark
    src/Install.ts                        the catalogue and install(batch)
    src/Board.ts                          block schemas, check, reveal + layout
    src/Batch.ts                          Batch = WriterCommands + owner view
    src/View.ts                           read models (Home, SessionView, …)
    src/Learning.ts                       inquiries, questions, sessions, sharing, home
    src/Proposals.ts                      propose / accept / dismiss, tutorContext, lookup
    src/Api.ts                            the RpcGroup the page and server share
    src/index.ts
    server/Store.ts                       lock + open + batch per operation
    server/LocalModel.ts                  OpenAI-compatible LanguageModel, host guard
    server/Overnight.ts                   the proposal job
    server/Tools.ts                       Toolkit + McpServer at /mcp, token → session
    server/ClaudeQuery.ts                 the SDK port: sdkOptions, layerSdk
    server/Tutor.ts                       live sessions, turns, events, saves
    server/Server.ts                      RPC handlers, guards, router
    server/main.ts                        config from env, Bun.serve
    test/*.test.ts, test/support.ts
  packages/web/learn.html, src/learn/*.ts Task 11: the Learn page
  packages/web/build.ts                   Task 11: second entrypoint
  nix/learn.nix, flake.nix, bun.nix, README.md   Task 12
```

---

### Task 1: The writer creates an object under a given id

**Files:**
- Modify: `packages/replica/src/Writer.ts` (`WriterCommands.create`, the `create` command around `:484`, a new error next to `UnknownType` at `:40`)
- Modify: `packages/replica/src/index.ts` (export `ReservedId`)
- Test: `packages/replica/test/Writer.test.ts`

**Interfaces:**
- Produces: `create: (type: ObjectId, options?: { readonly id?: ObjectId }) => Effect<ObjectId, UnknownType | ReservedId>`, and
  `class ReservedId extends Schema.TaggedError<ReservedId>()("ReservedId", { id: ObjectId })`.
  The committed `writer.create` keeps the same signature, plus `LogError`.

- [ ] **Step 1: Write the failing tests** in a new `describe("create under a given id")`:

```ts
test("an object takes the id it is given", ...)
// batch: create(TYPE_ITEM, { id: X }) with X = "00000000-0000-7000-8001-000000000099"
// expect(returned).toBe(X); expect(project(state).objects.get(X)?.type).toBe(TYPE_ITEM)
test("a Bootstrap id is refused and nothing is written", ...)
// create(TYPE_ITEM, { id: PROP_NAME }) fails ReservedId { id: PROP_NAME }; log length unchanged
test("creating a live id again adds a create and the object stays one", ...)
// two batches create X; project(state).objects.size counts X once (add-wins, FORMAT §4.3)
```

- [ ] **Step 2: Run them to see them fail.** Run: `bun test packages/replica/test/Writer.test.ts -t "given id"`. Expected: FAIL (the second argument is ignored, and `ReservedId` is undefined).
- [ ] **Step 3: Implement.** Use `options?.id ?? (yield* makeUuid7)`. Refuse with `isBootstrapId` (`:121`) before the type check, and leave a comment citing L1-D2 and FORMAT §4.3. `define` keeps minting ids.
- [ ] **Step 4: Run the replica suite.** Run: `bun test packages/replica && bun run typecheck`. Expected: PASS. The existing count is unchanged, plus 3.
- [ ] **Step 5: Commit.** `git commit -m "replica: create under a given id, Bootstrap ids refused (L1-D2)"`

---

### Task 2: `@kb/learn`: the classes, compiled and installed

**Files:**
- Create: `packages/learn/{package.json,tsconfig.json,tsconfig.test.json}`, `src/{Ids,Field,KbClass,Classes,Install,Batch,index}.ts`
- Create: `packages/learn/test/support.ts`, `test/Install.test.ts`, `test/KbClass.test.ts`
- Modify: root `package.json` `typecheck` (add `tsc --noEmit -p packages/learn/tsconfig.test.json`)

**Interfaces:**
- Consumes: `create(type, { id })` (Task 1); `WriterCommands`, `openView` (`@kb/replica`); `GraphView`, `shareableView`, `project` (`@kb/fold`); `TestReplica` (`@kb/replica/testing`), `TestVault` (`@kb/keys/testing`).
- Produces:
  - `Ids.ts` exports these constants, with suffixes after `00000000-0000-7000-8001-`:
    - Types: `TYPE_INQUIRY` `…0001`, `TYPE_SESSION` `…0002`, `TYPE_UNDERSTANDING` `…0003`, `TYPE_BOARD` `…0004`.
    - Properties: `PROP_STATUS` `…0011` (select, shareable), `PROP_STATE` `…0012` (select, shareable), `PROP_RANK` `…0013` (number, shareable), `PROP_STARTED` `…0014` (date, shareable), `PROP_ENDED` `…0015` (date, shareable), `PROP_TRANSCRIPT` `…0016` (text, private), `PROP_UNDERSTANDING` `…0017` (text, private), `PROP_MARKS` `…0018` (text, private), `PROP_BLOCKS` `…0019` (text, shareable).
    - Relations: `REL_PART_OF` `…0021`, `REL_RESOURCE` `…0022`, `REL_ABOUT` `…0023`, `REL_FROM` `…0024`, `REL_ANSWERS` `…0025`, `REL_EXPLAINS` `…0026`, `REL_DERIVED_FROM` `…0027`.
    - Each is padded to 12 hex digits.
  - `Batch.ts`: `interface Batch extends WriterCommands { readonly view: GraphView }`. `view` is the owner view, opened, as the batch began.
  - `Field.ts`: `interface Field<A> { id: ObjectId; kind: ValueKind; encode(a: A): PlainValue; decode(v: Value | null): Option<A> }`, with constructors `Field.text(id)`, `Field.select(id, literals)`, `Field.number(id)`, `Field.date(id)` (an ISO 8601 string), `Field.json(id, schema)`. A sealed or wrong-kind value decodes to `Option.none()`.
  - `KbClass.ts`: `KbClass.make<F extends Record<string, Field<any>>, O extends keyof F>({ name, type, fields, optional: O[] })` returns `KbClass<A>` with:
    - `schema` (the `Schema.Struct` of the fields);
    - `read(view, id): Option<A & { id: ObjectId }>`;
    - `all(view): Array<A & { id }>` (objects of `type` that read);
    - `create(b: Batch, value: A): Effect<ObjectId, WriteError>`;
    - `update(b, id, patch: Partial<A>): Effect<void, WriteError>`.

    `WriteError` is the union of the writer's command errors.
  - `Classes.ts`:
    - `Inquiry {title, status: active|paused|done}`
    - `Question {text, state: proposed|open|answered|stashed, rank?}`, with type `TYPE_QUESTION`
    - `Session {kind: tutor|log, started, ended?, transcript?: Turn[]}`
    - `Understanding {text, marks: Mark[]}`
    - `Board {title?, blocks: Block[]}`
    - `Turn = Schema.Struct({ role: Literals(["owner","tutor"]), text: String, at: Number })`
    - `Mark = Schema.Struct({ kind: Literals(["solid","fuzzy","corrected"]), text: String })`
    - `Block` is imported from `Board.ts`. Task 3 fills it; this task declares `Block = Schema.Unknown` behind a `// Task 3` comment, so the classes do not wait.
  - `Install.ts`: `catalogue` (types, properties, relations with name, kind and default level) and `install(b: Batch): Effect<"installed" | "current", WriteError>`.

The levels install writes:
- Shareable by object override: `TYPE_INQUIRY`, `TYPE_BOARD`, `TYPE_UNDERSTANDING` (correction 2), and every relation.
- `TYPE_SESSION` stays private by default.
- Property definitions get their level from `defineProperty`'s order (default, then kind, then name, as `Writer.ts:619-624` does), written here with `create(TYPE_PROPERTY, { id })` + `set`s.

- [ ] **Step 1: Write `test/support.ts`.** `withLearn(body)` runs `body` against a `TestReplica` (`TestVault.layer`, `Remote.memory()`, `Digest` layer). `batchOf(replica)` gives a `Batch` (writer batch + `replica.view`). Copy the web's `batchOn` shape (`packages/web/src/kb/services/Kb.ts:68-96`) without the by-name helpers.
- [ ] **Step 2: Write the failing tests.**

```ts
// Install.test.ts
test("install defines every class under its fixed id", ...)
// after install: view.objects.get(TYPE_INQUIRY)?.type === TYPE_TYPE; same for each catalogue entry
test("install a second time writes nothing", ...)
// first returns "installed", second "current"; log length unchanged by the second
test("the agents see Inquiry, Question, Board and Understanding types, never Session", ...)
// shareableView(writer.view).objects: has TYPE_INQUIRY, TYPE_BOARD, TYPE_UNDERSTANDING; not TYPE_SESSION
test("transcript, understanding and marks are private by default; blocks and state are not", ...)
// set each on a fresh object of its class: shareableView shows PROP_BLOCKS / PROP_STATE, never the three private ones
// KbClass.test.ts
test("a value written through a class reads back equal", ...)        // each of the five classes
test("a sealed field this device cannot open reads as none", ...)   // a Session whose transcript sealed under a key not held → read(...) is none
test("a malformed JSON field reads as none, not a throw", ...)      // set PROP_MARKS {t:"text", v:"{"} → Understanding.read is none
```

- [ ] **Step 3: Run them to see them fail.** Run: `bun test packages/learn`. Expected: FAIL (the modules are missing).
- [ ] **Step 4: Implement** `Ids`, `Field`, `KbClass`, `Classes`, `Batch` and `Install`. `install` skips an entry whose id exists in `b.view.objects` (or is a Bootstrap id), and returns `"current"` when it skipped everything.
- [ ] **Step 5: Run.** Run: `bun test packages/learn && bun run typecheck`. Expected: PASS.
- [ ] **Step 6: Commit.** `git commit -m "learn: the five classes under fixed ids, installed by one idempotent batch (L1-D2..D5)"`

---

### Task 3: The board: blocks, checks, reveal and layout

**Files:**
- Create: `packages/learn/src/Board.ts`, `test/Board.test.ts`
- Modify: `src/Classes.ts` (`Block` from `Board.ts`)

**Interfaces:**
- Produces:
  - `Block = Schema.Union([Box, Arrow, Label, Formula, Group, Step])`, each with `_tag`:
    - `Box {id, text, col: Int 0..5, row: Int 0..5}`
    - `Arrow {id, from, to, label?}`
    - `Label {id, text, near?}`
    - `Formula {id, text, col, row}`
    - `Group {id, title, members: string[]}`
    - `Step {id, show: string[]}`
  - `Draw = Schema.Struct({ mode: Literals(["replace","extend"]), title: optional(String), blocks: Array(Block) })`.
  - `check(current: ReadonlyArray<Block>, draw: Draw): Result<Array<Block>, string>` gives the next board or a reason the model can act on.
  - `Scene = { boxes: {id,text,x,y,w,h,mono}[]; arrows: {id,x1,y1,x2,y2,label?}[]; labels: {id,text,x,y}[]; groups: {id,title,x,y,w,h}[]; steps: number }`.
  - `layout(blocks, revealed: number): Scene`.

- [ ] **Step 1: Write the failing tests.**

```ts
test("replace starts over; extend keeps what was there", ...)
test("an arrow to a missing id is refused, naming it", ...)        // reason contains `arrow "a1" points to "zz", which is not on the board`
test("duplicate ids, more than 40 blocks, or text over 200 characters are refused", ...)
test("a step reveals its blocks in order; blocks in no step always show", ...)
// blocks b1,b2,b3; Step s1 show [b2], Step s2 show [b3]: layout(_,0) boxes = [b1]; (_,1) = [b1,b2]; (_,2) all; steps === 2
test("an arrow is drawn only when both ends are shown", ...)
test("a box sits in its grid cell", ...)                            // col 2,row 1 → x = 2*CELL_W + GAP, y = CELL_H + GAP (constants exported)
```

- [ ] **Step 2: Run them to see them fail.** Run: `bun test packages/learn/test/Board.test.ts`. Expected: FAIL.
- [ ] **Step 3: Implement** `Block`, `Draw`, `check` and `layout`. Export the constants `CELL_W = 180`, `CELL_H = 110`, `GAP = 24`, `BOX_W = 150`, `BOX_H = 70`. An arrow runs from the edge midpoints of the two boxes that face each other. A group's frame wraps the boxes it shows, plus `GAP / 2`.
- [ ] **Step 4: Run.** Run: `bun test packages/learn`. Expected: PASS.
- [ ] **Step 5: Commit.** `git commit -m "learn: the board's fixed vocabulary, its checks, and reveal by step (L1-D15)"`

---

### Task 4: Inquiries, questions, sessions and sharing

**Files:**
- Create: `packages/learn/src/{View,Learning}.ts`, `test/Learning.test.ts`

**Interfaces:**
- Consumes: the classes, `Batch`, `install` (Task 2); `Draw`/`check` (Task 3).
- Produces (`Learning.ts`; every write takes a `Batch`; reads take the owner `GraphView`):
  - `addInquiry(b, title: string): Effect<ObjectId, WriteError>`, with status `active`.
  - `addQuestion(b, inquiry: ObjectId, text: string): Effect<ObjectId, WriteError | LearnError>`, with state `open` and rank = max + 1, plus a `part of →` link.
  - `startSession(b, { questions: ObjectId[]; share: ObjectId[] }): Effect<ObjectId, WriteError | LearnError>`. Each question must be `open`. It writes the shared set (correction 2/3, L1-D7) and a Session `{kind: "tutor", started: now}` with `about →` each question.
  - `saveTurn(b, session, transcript: Turn[], board: Draw | null): Effect<void, …>`. Board null leaves the board alone. Otherwise it writes the session's Board: created on first save with `from →` the session and `explains →` each of its questions.
  - `endSession(b, session, drafts: UnderstandingDraft[]): Effect<ObjectId[], …>`. `UnderstandingDraft = {text, marks: Mark[], answers: ObjectId | null}`. It writes `ended`, and for each draft with non-blank text an Understanding with a private object override, `from →` the session, and `answers →` its question. A question that is answered becomes `answered`. An empty list is allowed.
  - `logSession(b, { question, resource: {name, url}, drafts }): Effect<ObjectId, …>` follows L1-D18.
  - `share(b, ids: ObjectId[]): Effect<void, …>` sets the exact shared set of Understandings:
    - Lifting writes `setLevel object inherit`, `setLevel value shareable` on both properties, and `unseal` both.
    - Lowering writes `setLevel object private` and `reseal` both.
  - `home(view): Home` and `sessionView(view, session): Option<SessionView>`.
  - `class LearnError extends Schema.TaggedError("LearnError", { reason: String })`.
- Produces (`View.ts`, all Schemas):
  - `QuestionRow {id, text, state}`
  - `InquiryRow {id, title, status, questions: QuestionRow[]}` (by rank)
  - `UnderstandingRow {id, text, marks, shared: Boolean, question: NullOr(String), at: Number}`
  - `ProposalRow {id, text, from: NullOr(String)}`
  - `SessionRow {id, kind, started, ended: NullOr}`
  - `Home {inquiries, understandings, proposal: NullOr(ProposalRow), sessions: SessionRow[]}`
  - `SessionView {id, questions: QuestionRow[], transcript: Turn[], board: NullOr({title, blocks}), ended: Boolean}`

- [ ] **Step 1: Write the failing tests.** They run over `withLearn` after `install`.

```ts
test("a question joins its inquiry at the end", ...)                       // ranks 1,2,3; home().inquiries[0].questions texts in that order
test("a session starts only on open questions", ...)                       // a proposed question → LearnError "Only open questions can start a session."
test("ticked Understandings become shareable, unticked ones private again", ...)
// U1,U2 private; start share [U1] → shareableView has U1 with PROP_UNDERSTANDING text, not U2;
// start again share [U2] → U2 in, U1 out and its live value sealed (value.t === "sealed")
test("a saved turn and board read back after reopening the replica", ...)  // sessionView(...).transcript / board equal what was saved
test("the transcript is sealed in the log", ...)                           // writer.state events for PROP_TRANSCRIPT: every value.t === "sealed"
test("ending writes one private Understanding per idea and marks the question answered", ...)
// 2 drafts, one blank → 1 Understanding; level private; question state "answered"; shareableView has no PROP_UNDERSTANDING
test("ending with nothing written ends the session and writes no Understanding", ...)
test("a log session links the question to the resource", ...)             // REL_RESOURCE link Question → Item named as given
```

- [ ] **Step 2: Run them to see them fail.** Run: `bun test packages/learn/test/Learning.test.ts`. Expected: FAIL.
- [ ] **Step 3: Implement.** `now` comes from `Clock.currentTimeMillis`, formatted as ISO. Within each batch, `share` writes overrides before `unseal`, as K2a-D8 requires (`unseal` fails `StillPrivate` otherwise).
- [ ] **Step 4: Run.** Run: `bun test packages/learn`. Expected: PASS.
- [ ] **Step 5: Commit.** `git commit -m "learn: inquiries, questions, sessions, Understandings and the owner's sharing (L1-D6, D7, D9)"`

---

### Task 5: Proposals, the tutor's context and lookup: what may leave the device

**Files:**
- Create: `packages/learn/src/Proposals.ts`, `test/Proposals.test.ts`

**Interfaces:**
- Consumes: Task 4.
- Produces:
  - `propose(b, { text, from: ObjectId | null }): Effect<ObjectId, …>` writes a Question in state `proposed`, under a private object override, with `derived from →` the Understanding (provenance `{t:"derived", from: <that Understanding's latest PROP_UNDERSTANDING event>}`), and no inquiry.
  - `accept(b, question, text: string): Effect<void, …>` does three things in order: `setLevel object inherit`, `set` name to `text` (clear: it supersedes the sealed sibling), and state `open`. Accepting a question that is not `proposed` is a `LearnError`.
  - `dismiss(b, question): Effect<void, …>` is `remove`.
  - `pending(view): Option<ProposalRow>`.
  - `TutorContext = { questions: string[]; inquiry: string | null; understandings: { text: string; marks: Mark[] }[] }`.
  - `tutorContext(view, session): TutorContext`. It takes question ids from the owner view, and **every text from `shareableView(view)`**. A question or Understanding absent there is left out.
  - `lookup(view, query: string): Array<{ id, type: string, name: string }>`. It searches `shareableView(view)` names, all terms case-insensitive, and returns at most 10.

- [ ] **Step 1: Write the failing tests.**

```ts
test("a proposal is private until accepted, and accepting writes its text in the clear", ...)
// after propose: shareableView lacks it; after accept(q, "edited"): shareableView name === "edited", no sealed sibling
test("dismissing removes the proposal", ...)
test("the tutor's context never holds a private Understanding", ...)
// U1 shared, U2 private with text "SECRET-U2": JSON.stringify(tutorContext(...)) contains U1's text, not "SECRET-U2"
test("lookup finds only what agents may see", ...)
// an Item named "lattice notes" (shareable) found; a Session and a private Understanding containing "lattice" not found
```

- [ ] **Step 2: Run them to see them fail.** Run: `bun test packages/learn/test/Proposals.test.ts`. Expected: FAIL.
- [ ] **Step 3: Implement.** Put a module comment saying that this file and `Learning.home` are the only readers of private text that can reach the server's outbound paths, and that the outbound ones read `shareableView`.
- [ ] **Step 4: Run.** Run: `bun test packages/learn`. Expected: PASS.
- [ ] **Step 5: Commit.** `git commit -m "learn: proposals, and the tutor's context and lookup read the shareable view only"`

---

### Task 6: The server's store: the real replica, under the CLI's lock

**Files:**
- Modify: `packages/cli/package.json` (`"exports": { "./Session": "./src/Session.ts", "./Lock": "./src/Lock.ts" }`)
- Create: `packages/learn/server/Store.ts`, `src/Errors.ts` (error schemas the page also decodes; Tasks 7 and 9 add theirs here), `test/Store.test.ts`
- Modify: `packages/learn/test/support.ts` (`dataDirWithDevice()`, which copies `vaultInit`/`init`/`enrol` from `packages/cli/test/cli.test.ts:62-90`, isolated env included)

**Interfaces:**
- Consumes: `open` (`@kb/cli/Session`), `withLock`, `LockBusy` (`@kb/cli/Lock`), `Batch`, `install`.
- Produces: `class Store extends Context.Service<Store, { run<A,E>(body: (b: Batch) => Effect<A,E>): Effect<A, E | StoreError>; read<A>(f: (view: GraphView) => A): Effect<A, StoreError> }>`, with:
  - `Store.layer({ dataDir }): Layer<Store, StoreError>`, which runs `install` once at build;
  - `Store.layerTest: Layer<Store>` over a `TestReplica`, for the later tasks.

  `class StoreError` (in `src/Errors.ts`) `extends Schema.TaggedError("StoreError", { reason: Literals(["Busy","Open","Write"]), message: String })`. The message for `Busy` is "kb is busy (another kb command holds the data directory). Try again in a moment."

- [ ] **Step 1: Write the failing tests.**

```ts
test("a write is read back by the next operation", ...)          // run(addInquiry "FHE") then read(home).inquiries[0].title === "FHE"
test("the store installs the classes on first open", ...)        // read(view => view.objects.has(TYPE_INQUIRY)) === true
test("a write between two operations by the kb CLI is seen", ...) // spawn `kb add Item "x"` between; read finds "x"
test("a held lock is Busy, not a hang", ...)                     // spawn packages/cli/test/holdLock.ts; KB_LOCK_WAIT_MS=200; run fails StoreError Busy within 2 s
```

- [ ] **Step 2: Run them to see them fail.** Run: `bun test packages/learn/test/Store.test.ts`. Expected: FAIL.
- [ ] **Step 3: Implement.** Each operation is `withLock(dataDir, undefined, Effect.scoped(open(dataDir, false) → replica.writer.batch / replica.view))`, with the batch's `view` from `replica.view` (L1-D8). Map `LockBusy` to Busy, `KeyError`/`LogError` from open to Open, and any other failure to Write. Errors from `body` pass through untouched.
- [ ] **Step 4: Run.** Run: `bun test packages/learn && bun run typecheck`. Expected: PASS.
- [ ] **Step 5: Commit.** `git commit -m "learn: the server's store opens the real replica per operation, under the CLI's lock (L1-D8)"`

---

### Task 7: The local model and the overnight step

**Files:**
- Create: `packages/learn/server/{LocalModel,Overnight}.ts`, `test/LocalModel.test.ts`, `test/Overnight.test.ts`

**Interfaces:**
- Consumes: `Store` (Task 6), `pending`/`propose` (Task 5), `LanguageModel` (`effect/ai`), `HttpClient` (`effect/http`).
- Produces:
  - `LocalModel.layer({ url: string; model: string }): Layer<LanguageModel.LanguageModel, LocalModelError, HttpClient.HttpClient>` (`url` like `http://peacelily:9292/v1`).
    - `generateText` posts `{model, messages, response_format?}` to `${url}/chat/completions`. `responseFormat.type === "json"` becomes `{type:"json_schema", json_schema:{name: objectName, schema, strict: true}}`.
    - The reply maps to `[{type:"text", text}, {type:"finish", reason, usage}]`.
    - `streamText` fails with `AiError` "streaming is not used".
  - `checkHost(url): Result<URL, string>`.
  - `Suggestion = Schema.Struct({ kind: Literals(["deepen","extend","read"]), text: String.check(maxLength 200), understanding: String })`.
  - `Overnight.propose: Effect<ProposalRow | null, OvernightError | StoreError, Store | LanguageModel.LanguageModel>`. It returns the pending proposal if there is one. It returns null when there are no Understandings, without calling the model.
  - `class OvernightError` (in `src/Errors.ts`) `extends Schema.TaggedError("OvernightError", { reason: String })`.

The prompt (exact copy; `{…}` are filled in as JSON):

```
You help one person keep a daily learning habit. Below are the core ideas they wrote down after recent learning sessions, each with parts they marked solid, fuzzy or corrected, the question it answers and resources linked to that question.
Propose exactly one short activity for tomorrow: "deepen" a fuzzy part, "extend" with a follow-up question, or "read" a linked resource. Write it as a question they can start a session on. Name the idea it builds on by its id.
Ideas: {understandings}
```

- [ ] **Step 1: Write the failing tests.**

```ts
// LocalModel.test.ts: a fake HttpClient (HttpClient.make) records the request, replies with canned JSON
test("generateObject asks for the schema and decodes the reply", ...)  // request url ends "/chat/completions"; body.response_format.type === "json_schema"; value decoded
test("a 500 from the endpoint is an AiError, not a defect", ...)
test("a public host is refused", ...)                                // checkHost("https://api.openai.com/v1") is failure; "http://peacelily:9292/v1", "http://127.0.0.1:8080/v1", "http://100.64.1.2/v1", "https://x.tail1.ts.net/v1" succeed
// Overnight.test.ts: Store.layerTest + a fake LanguageModel (LanguageModel.make, Chat.ts:44-54 pattern)
test("one proposal from the fuzzy parts, private and linked to its idea", ...)
// the fake sees the prompt containing the Understanding's text and "fuzzy"; result text equals suggestion; shareableView lacks it
test("a pending proposal is returned without calling the model", ...) // fake counts calls: 1 after two presses
test("no Understandings: no call, null", ...)
test("junk, a foreign id or a dead endpoint writes nothing", ...)    // three fakes: "not json", understanding "zz", AiError → OvernightError; pending(view) is none
```

- [ ] **Step 2: Run them to see them fail.** Run: `bun test packages/learn/test/LocalModel.test.ts packages/learn/test/Overnight.test.ts`. Expected: FAIL.
- [ ] **Step 3: Implement.** `checkHost` accepts loopback; a hostname without a dot; IPv4 in 10/8, 172.16/12, 192.168/16 and 100.64/10; and `*.ts.net`. The Overnight read happens in one `Store.read`. The model call happens outside the lock, then one `Store.run(propose)` follows, and that write re-checks `pending`.
- [ ] **Step 4: Run.** Run: `bun test packages/learn`. Expected: PASS.
- [ ] **Step 5: Commit.** `git commit -m "learn: the overnight step on a local OpenAI-compatible model, one proposal at a time (L1-D16, D17)"`

---

### Task 8: The tutor's tools, served to Claude over MCP

**Files:**
- Create: `packages/learn/server/Tools.ts`, `test/Tools.test.ts`

**Interfaces:**
- Consumes: `Draw`, `check` (Task 3); `lookup` (Task 5); `Store`.
- Produces:
  - Tools: `Tool.make("board_draw", { description, parameters: Draw.fields, success: Schema.Struct({ blocks: Number }), failure: Schema.String, failureMode: "return" })`, `Tool.make("kb_lookup", { parameters: { query: String }, success: Array(...) })` and `Tool.make("question_propose", { parameters: { text: String }, success: Schema.Struct({ id: String }) })`. MCP names are `mcp__kb__board_draw` etc. (dots are not valid in MCP tool names, so the spec's `board.draw` is spelled `board_draw`).
  - `TutorToolkit = Toolkit.make(...)`.
  - `interface LiveTools { draw(draw: Draw): Effect<Result<number,string>>; propose(text): Effect<string, StoreError> }`.
  - `class Sessions extends Context.Service<Sessions, { byToken(token: string): Effect<Option<LiveTools>> }>`. Task 9 implements it.
  - `mcpLayer: Layer<never, …, HttpRouter | Sessions | Store>`, which is `McpServer.layerHttp({ name: "kb", version: "0.1.0", path: "/mcp", protocols: [McpProtocol.v2025_06_18], registrations: McpServer.toolkit(TutorToolkit) })` with handlers.
  - Each handler reads `Authorization: Bearer <token>` from `HttpServerRequest.HttpServerRequest` and resolves it through `Sessions`.
  - A guard middleware answers 401 before MCP when the token is unknown.

- [ ] **Step 1: Write the failing tests.** They drive the router through `HttpRouter.toWebHandler` and post JSON-RPC MCP requests; use `McpTest.makeClient` for the toolkit-level ones.

```ts
test("board_draw with a bad block returns the reason to the model", ...)   // isError result, text contains the check() reason
test("board_draw reaches the session its token names", ...)               // two fake sessions; token B's draw lands in B only
test("kb_lookup returns shareable things only", ...)
test("a call without the session token is 401", ...)                      // no header, and an unknown token
```

- [ ] **Step 2: Run them to see them fail.** Run: `bun test packages/learn/test/Tools.test.ts`. Expected: FAIL.
- [ ] **Step 3: Implement.** If `HttpServerRequest` is not provided to toolkit handlers under `layerHttp` (the first test shows it), switch to `layerHttpRequestScoped` with `McpProtocol.v2026_07_28` and say so in the commit. Nothing else changes.
- [ ] **Step 4: Run.** Run: `bun test packages/learn`. Expected: PASS.
- [ ] **Step 5: Commit.** `git commit -m "learn: board_draw, kb_lookup and question_propose as an MCP server, a token per session (L1-D10)"`

---

### Task 9: The tutor: Claude through the Agent SDK

**Files:**
- Create: `packages/learn/server/{ClaudeQuery,Tutor}.ts`, `test/ClaudeQuery.test.ts`, `test/Tutor.test.ts`
- Modify: `packages/learn/package.json` (dependency `"@anthropic-ai/claude-agent-sdk": "0.3.321"`), `bun.lock`, `src/View.ts` (`TutorEvent`), `src/Errors.ts` (`TutorError`)

**Interfaces:**
- Consumes: `Store`, `startSession`/`saveTurn`/`sessionView` (Task 4), `tutorContext`/`propose` (Task 5), `Draw`/`check` (Task 3), `Sessions`/`LiveTools` (Task 8).
- Produces:
  - `ClaudeQuery.ts`:
    - `interface QueryInput { system: string; mcpUrl: string; token: string; cwd: string; claude: string; model?: string }`.
    - `sdkOptions(input): Options` is pure; see L1-D11 for the exact fields.
    - `interface Conversation { send(text: string): Effect<void>; messages: Stream<SDKMessage, TutorError> }`.
    - `class ClaudeQuery extends Context.Service<ClaudeQuery, { open(input): Effect<Conversation, TutorError, Scope> }>`.
    - `ClaudeQuery.layerSdk` follows T3's pattern: a `Queue<SDKUserMessage>` as `Stream.toAsyncIterable` prompt, `Stream.fromAsyncIterable(query)` out, `close()` on scope end (T3 `ClaudeAdapterV2.ts:1845-1851, 1994-1997, 2089`).
  - `Tutor.ts`:
    - `TutorEvent = UiSchema.TaggedEnum({ Text: {delta}, Board: {title: NullOr, blocks}, Proposed: {id, text}, Done: {}, Failed: {reason} })`, exported from `src/View.ts` so the page shares it.
    - `class Tutor extends Context.Service<Tutor, { say(session: ObjectId, text: string): Stream<TutorEvent, TutorError>; close(session): Effect<void> }>`.
    - `Tutor.layer({ mcpUrl, cwd, claude, model? })` also provides `Sessions`.
    - `class TutorError` (in `src/Errors.ts`) `extends Schema.TaggedError("TutorError", { reason: String })`.
  - `SYSTEM_PROMPT(context: TutorContext): string`, exact copy below.

The system prompt (exact; `{…}` filled from `TutorContext`):

```
You are a tutor inside kb, the learner's knowledge tool. Explain visually first: draw on the board with board_draw (boxes, arrows, labels, formulas, groups, and steps that reveal them in order), then add at most a few short sentences. Build one idea at a time. Ask the learner to put what they understood in their own words, and gently surface misconceptions. Use kb_lookup to find what the learner already saved. When a good next question comes up, offer it with question_propose; the learner decides.
This session is about: {questions}
Inquiry: {inquiry}
What the learner chose to share of their earlier understanding: {understandings, or "nothing"}
```

- [ ] **Step 1: Write the failing tests.**

```ts
// ClaudeQuery.test.ts
test("the SDK writes nothing to disk and has no tools but kb's", ...)
// sdkOptions(...): persistSession false; tools []; settingSources []; strictMcpConfig true;
// allowedTools ["mcp__kb__*"]; mcpServers.kb {type:"http", url, headers:{Authorization:"Bearer t"}};
// pathToClaudeCodeExecutable === input.claude; cwd === input.cwd; systemPrompt === input.system (a string, not the claude_code preset)
test("canUseTool denies anything that is not kb's", ...)  // await options.canUseTool("Bash", {}, …) → behavior "deny"
// Tutor.test.ts: a fake ClaudeQuery scripted with SDK-shaped messages (stream_event text deltas, assistant, result)
test("a turn streams text, then Done, and the transcript is saved", ...)
test("a board drawn through the session's token arrives as a Board event and is saved with the turn", ...)
test("the opening prompt holds shared Understandings only", ...)   // fake records input.system: has U1's text, not "SECRET-U2"
test("say while a reply streams is refused", ...)                  // second say fails TutorError "A reply is still coming."
test("a dead query fails the turn and the next message replays", ...)
// fake 1 errors mid-stream → Failed{reason}; transcript has only earlier turns; next say opens fake 2 whose first
// sent message contains every saved turn and the board's blocks
```

- [ ] **Step 2: Run them to see them fail.** Run: `bun test packages/learn/test/ClaudeQuery.test.ts packages/learn/test/Tutor.test.ts`. Expected: FAIL.
- [ ] **Step 3: Implement.**
  - `say` opens the conversation lazily. If it is new, `say` reads `sessionView`; with saved turns, the first message sent is "Earlier in this session:\n" + the turns + "\nThe board now: " + blocks JSON + "\n\n" + the owner's text (L1-D12).
  - Text deltas come from `stream_event` `content_block_delta`/`text_delta`.
  - A `result` message ends the turn. Then `Store.run(saveTurn(...))` with the turn appended and the board if it changed, then `Done`.
  - A `result` with an error subtype, or a stream failure, gives `Failed` and drops the conversation.
  - A per-session `Semaphore(1)` with `withPermitsIfAvailable` enforces "still coming".
  - The token is `crypto.randomUUID()` per live session.
  - Run `bun add @anthropic-ai/claude-agent-sdk@0.3.321 --cwd packages/learn` first. On the metered link, say so: the native optional packages are large, and none is used (L1-D13).
- [ ] **Step 4: Run.** Run: `bun test packages/learn && bun run typecheck`. Expected: PASS.
- [ ] **Step 5: Commit.** `git commit -m "learn: the tutor on the Claude Agent SDK, no session files, replay on reopen (L1-D11..D13)"`

---

### Task 10: The server: the RPC contract, guards and main

**Files:**
- Create: `packages/learn/src/Api.ts`, `server/{Server,main}.ts`, `test/Server.test.ts`

**Interfaces:**
- Consumes: Tasks 4 to 9.
- Produces:
  - `Api.ts`: `class LearnApi extends RpcGroup.make(...)`. Each `Rpc.make` has a payload, a success schema and `error: Schema.Union([LearnError, StoreError, TutorError, OvernightError])`:
    - `Home → Home`
    - `AddInquiry {title} → String`
    - `AddQuestion {inquiry, text} → String`
    - `Start {questions: String[], share: String[]} → String`
    - `Session {id} → SessionView`
    - `Say {session, text} → stream TutorEvent`
    - `End {session, drafts: UnderstandingDraft[]} → String[]`
    - `Log {question, resource:{name,url}, drafts} → String`
    - `Propose → NullOr(ProposalRow)`
    - `Accept {question, text} → Void`
    - `Dismiss {question} → Void`
  - `Server.ts`: `router(config): Layer<never, never, HttpRouter | Store | Tutor | LanguageModel>` mounts four things:
    - `RpcServer.layerHttp({ group: LearnApi, path: "/rpc", protocol: "http" })` with `RpcSerialization.layerNdjson`;
    - `mcpLayer` (Task 8);
    - `GET /` (the built `learn.html`) and its assets;
    - the guard middleware.

    The guard answers 403 "kb-learn answers only its own page" unless `Host ∈ {127.0.0.1:<port>, localhost:<port>}`, and, for `/rpc`, `Origin` is `http://<that host>`. `End` also closes the tutor session.
  - `main.ts` reads its configuration from the environment:
    - `PORT` (default 5175)
    - `KB_DATA` (default the CLI's `resolveDataDir`)
    - `KB_CLAUDE` (default `claude`)
    - `KB_LEARN_MODEL`
    - `KB_LEARN_LOCAL_MODEL_URL` (default `http://peacelily:9292/v1`, refused by `checkHost` before serving)
    - `KB_LEARN_LOCAL_MODEL` (default `qwen3.5:9b-nothinker`)

    It builds the page with Bun as `packages/web/build.ts` does, or serves `argv[2]` as a built dir. It runs `Bun.serve({ hostname: "127.0.0.1", port, fetch: HttpRouter.toWebHandler(...).handler })`, makes `cwd` (`$XDG_RUNTIME_DIR/kb-learn`, mode 0700), and prints `kb learn on <url>`.

- [ ] **Step 1: Write the failing tests.** They use the in-process web handler with `Store.layerTest`, a fake `ClaudeQuery` and a fake `LanguageModel`, and an `RpcClient` over a fetch bound to the handler.

```ts
test("home, add an inquiry and a question, start, say, end: one round trip each", ...)
// Say stream yields Text…, Done; End returns one id; Home then lists the Understanding as not shared
test("foreign Host or Origin is 403", ...)          // Host: evil.example:5175 → 403; Origin: http://evil.example → 403 on /rpc
test("a store that is busy reaches the page as StoreError Busy", ...)  // Store fake failing Busy → the client's error._tag/reason
test("a public local-model URL stops the server before it serves", ...) // main's config step fails with checkHost's reason
```

- [ ] **Step 2: Run them to see them fail.** Run: `bun test packages/learn/test/Server.test.ts`. Expected: FAIL.
- [ ] **Step 3: Implement** `Api`, `Server` and `main`.
- [ ] **Step 4: Run.** Run: `bun test packages/learn && bun run typecheck`. Expected: PASS.
- [ ] **Step 5: Commit.** `git commit -m "learn: the localhost server, RPC for the page, guarded against other origins (L1-D14)"`

---

### Task 11: The Learn page

**Files:**
- Create: `packages/web/learn.html`, `packages/web/src/learn/{Learn,Home,Start,Session,End,BoardView,Client}.ts`, `packages/web/src/learn/Learn.test.ts`, `BoardView.test.ts`
- Modify: `packages/web/build.ts` (entrypoints: `index.html`, `learn.html`), `packages/web/package.json` (dependency `@kb/learn`)

**Interfaces:**
- Consumes: `LearnApi`, the read models, `TutorEvent`, `layout`/`Scene` (`@kb/learn`); the kit (`#kit/Style`, `#kit/Glyph`) and `Pleat.layer`.
- Produces:
  - `Client.ts` is a `Command.Service` per RPC (the effect/ui pattern, `ai-docs/src/90_ui/01_basics`) over `RpcClient` at `/rpc`.
  - `Learn` is the root component, with `model.place: Home | Start | Session | End | Log` and messages per screen.
  - `BoardView` is a component with props `{blocks, revealed}`. Its view draws `layout(...)` in `h.svg`, and it has Next and Back for steps.

What each screen does (the copy is fixed here):
- **Home.** At the top is the proposal card when there is one: its text, "Start a session on it" (Accept, then Start), "Not now" (Dismiss), and the button "Suggest tomorrow's session" (Propose). Below are inquiries with their questions and "+ question", and "+ inquiry". Then recent Understandings, each marked "shared" when it is. Then "I read / watched something" (Log). It follows the Desk layout (places | list | page), so the phone stacks.
- **Start.** The ticked questions, and the Understandings with checkboxes under "Share with the tutor for this session", already ticked when shared. Then "Start".
- **Session.** The board on the left (BoardView), and the conversation on the right with a text box. A `Failed` event shows its reason and "Send again". The button "End session" is at the bottom.
- **End.** "What do you understand now?" One draft per idea ("+ another idea"), each with a question picker (one of the session's questions, or none). Marks: select a phrase, then Solid / Fuzzy / Corrected, which adds `{kind, text: selection}`. Then "Save" or "Leave it empty". A failure keeps the drafts and shows the error with "Try again".

- [ ] **Step 1: Write the failing tests.** These are Story tests (`effect/ui/testing`), with fixture read models in `src/learn/testing.ts`.

```ts
test("Start offers every Understanding and ticks the shared ones", ...)
test("a Text delta appends to the tutor's reply; Done unlocks the box; a Board event redraws", ...)
test("a failed end keeps the drafts", ...)          // End fails StoreError Busy → model.drafts unchanged, model.error === the Busy message
test("selecting a phrase and pressing Fuzzy adds a mark with that phrase", ...)
test("Next reveals the next step, Back hides it", ...) // BoardView.test.ts
```

- [ ] **Step 2: Run them to see them fail.** Run: `bun test packages/web/src/learn`. Expected: FAIL.
- [ ] **Step 3: Implement.** Colours come from the kit's tokens only (nixconf invariant: no hand-written hex). Arrows are SVG `line`s with a `marker`.
- [ ] **Step 4: Run.** Run: `bun test packages/web && bun run typecheck && (cd packages/web && bun build.ts /tmp/kb-web-check)`. Expected: PASS, and the build lists both entries.
- [ ] **Step 5: Commit.** `git commit -m "web: the Learn page: home and proposal, start with sharing, the board and tutor, end with Understandings"`

---

### Task 12: Packaging, and a real session with nothing left in plaintext

**Files:**
- Create: `nix/learn.nix` (like `nix/web.nix`: builds `learn.html` and wraps `bun packages/learn/server/main.ts <dist>` as `kb-learn`)
- Modify: `flake.nix` (`packages.kb-learn`, `apps.kb-learn`), `bun.nix` (regenerate with `bun2nix -o bun.nix`), `README.md` (a "Learning" section: run it, the env vars, what stays private, what Claude sees)

- [ ] **Step 1: Build.** Run: `nix build .#kb-learn`. Expected: success. The closure has no `claude-agent-sdk-linux-*` binary that is ever used (`KB_CLAUDE` points at the system `claude`).
- [ ] **Step 2: Run the whole suite.** Run: `bun test && bun run typecheck`. Expected: PASS, with the count printed.
- [ ] **Step 3: A real session (the owner, or the implementer with the owner's go: it uses their subscription and their data dir).** Run:

```bash
touch /tmp/kb-learn-marker
nix run .#kb-learn &
# in the page: inquiry "FHE for ML inference", question "Why must ReLU be reshaped under FHE?",
# start, ask, see a board, end with one Understanding containing the phrase KBLEARN-CANARY
find ~/.claude ~/.config/claude "$XDG_RUNTIME_DIR/kb-learn" -newer /tmp/kb-learn-marker -type f 2>/dev/null
grep -rl KBLEARN-CANARY ~/.claude ~/.config/claude "$XDG_RUNTIME_DIR" ~/.local/share/kb 2>/dev/null
```

  Expected: `find` lists no transcript (no `projects/**.jsonl`; any file it lists is named in the report), and `grep` finds nothing, because the store's copy is sealed. `kb show` (owner view) shows the Understanding, and `kb show --shareable` does not.
- [ ] **Step 4: Measure L1-D8.** Log each operation's open time in the server (debug level) and note the median in the README. If it is over 500 ms, record it for the owner (fallback: lifetime lock).
- [ ] **Step 5: Commit.** `git commit -m "nix: kb-learn; README: learning, what stays private"`

---

## Self-review

- **Spec coverage:**
  - §6.1 classes: Tasks 2 and 4.
  - §6.2 server, tools, prompt, transcript: Tasks 6, 8, 9 and 10.
  - §6.3 board: Tasks 3 and 11.
  - §6.4 ending: Tasks 4 and 11.
  - §6.5 overnight button: Tasks 5, 7 and 11.
  - §2 "real daily use": Tasks 6, 9 and 12.
  - §3 sharing per session: Tasks 4 and 5 (corrections 2 and 3).
  - Log sessions (in scope by the non-goals' wording): Task 4 and L1-D18.
  - §6.6 recall: nothing blocks it. A Session kind and a new value on an Understanding are already possible.
- **Types:**
  - `Batch`, `Draw`, `TutorContext`, `TutorEvent`, `StoreError`, `ProposalRow` and `UnderstandingDraft` are each defined once (Tasks 2, 3, 5, 9, 6, 4, 4) and used under those names afterwards.
  - The tool names are `board_draw`, `kb_lookup` and `question_propose` everywhere.
- **Proportion:** the plan is a little over three times the spec's length, mostly Interfaces and test names. Code blocks are limited to test lists and the two pieces of exact copy the spec leaves to the builder (system prompt, overnight prompt).
