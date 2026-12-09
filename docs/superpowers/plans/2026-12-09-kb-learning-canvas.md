# kb learning, round 2: the inquiry canvas: implementation plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Replace slice 1's per-session board with one canvas per inquiry.
Questions become a flat graph. The tutor places component-tree pieces into
the region of the question they explain, and its reply streams beside the
canvas. Older sessions fade, and any session can be brought forward or
replayed in place. The screens match the owner's picks `1A 2A 3A 4A 5A`.

**Architecture:** `@kb/learn` loses the Inquiry and Board classes and gains a
`Piece` class, two question relations, and three pure modules:
- `Components.ts`: the component vocabulary as Effect Schemas, its checks,
  and the diagram and figure layouts.
- `Canvas.ts`: the region layout and the session lens.
- the read model `CanvasView`.

The server's tutor gets two new tools, `piece_place` and `piece_revise`. It
streams a `Piece` event for each piece it places. At the end of the turn it
writes the turn's pieces and its transcript in one batch, and the transcript
records where in the reply each piece was placed. The page draws the canvas as
DOM sheets in a transformed world, with SVG for links and drawings. The page
keeps its camera, lens and replay in the Learn Model.

**Tech Stack:** Bun 1.3, TypeScript (strict), effect 4.2.1 (`effect/ai`,
`effect/rpc`, `effect/ui`), Pleat, `bun:test`. No new dependency.

**Spec:** `docs/superpowers/specs/2026-12-09-kb-learning-canvas-design.md`
(nixconf; "the spec" below). Picks: `design/kb-learn/decision.md`. Frames:
`design/kb-learn/kb-learn.html` and the generator `design/kb-learn/build.py`,
which lays out every frame from the same data. Both are on nixconf PR #106,
branch `design/kb-learn-inquiry-canvas`. Kit: `design/_kit/kb.css`, section
"learn". Slice 1: its plan `docs/superpowers/plans/2026-12-09-kb-learning-slice.md`
(nixconf PR #103), kb PR #5 (branch `learn`), and `docs/learn-rulings.md` in kb.
Written against kb `learn` at a9ed398 (588 tests pass).

**Branch:** kb `canvas`, from `learn`, stacked on PR #5.

## Global Constraints

- The core format is unchanged: no edit to `spec/FORMAT.md`, no core package
  edit. New concepts are definitions under fixed ids (L1-D2).
- What the tutor sees beyond its own session's conversation is read from
  `shareableView` only. That covers the inquiry's questions, the pieces on its
  canvas, and Understandings the owner shared (slice 1, Proposals.ts header).
- No plaintext at rest. The SDK runs with `persistSession: false`, and
  transcripts are sealed values on the private Session (L1-D9, D11).
- Pieces are component trees from a fixed vocabulary, checked against Effect
  Schemas. Nothing the model writes ever runs: no code pieces, no HTML, no
  SVG from the model (spec §4, §5).
- No ink, photos, file store, level-3 widgets or recall this round (spec §5).
- Nothing pops in and out. No piece is hidden or moved by time. Fading and
  replay only restyle pieces in place (spec §2, 2A).
- The owner's position wins. A piece the owner moved keeps that position
  through every later tutor revision (spec §2).
- Colours come from the kit tokens only (nixconf invariant). Chart series
  use `--data-N`.
- Tests never reach a real model or a real Claude. Any real session uses
  synthetic content and a temporary data dir (slice 1, P1). Real kb data and
  keys (`~/.local/share/kb`, `~/.config/kb`, real vaults, S3) are never touched.
- `bunfig.toml` keeps `optional = false`. No `bun x`/`npx` for tools outside
  the dev shell or `package.json`. Commands run as `nix develop -c …` in kb.
- Code cites decisions as `L2-Dn` (below), as slice 1 cites `L1-Dn`.

## Decisions in this plan (Claude's calls, flagged for the owner)

Each entry gives what was decided, why, and what it costs if it is wrong.

Model
1. **No migration.** Slice 1's data is test data. The Inquiry and Board
   types leave the catalogue, and their ids (`0x01`, `0x04`, `PROP_STATUS 0x11`,
   `PROP_BLOCKS 0x19`, `REL_EXPLAINS 0x26`) are retired: listed in `Ids.ts` as
   comments and never reused. Old objects stay in the log, and no read
   matches them. A question whose `part of` points at an old Inquiry reads as
   a top question, so no question is lost. Cost: old boards are not shown.
   They were per-session drawings the canvas replaces.
2. **No Canvas object.** The canvas is the view of a top question and every
   question under it. Pieces link `about →` their Question and `from →`
   their Session. A stored Canvas would duplicate the tree and could disagree
   with it once a question moves (correction 1). Cost: a canvas-level setting
   (a saved camera, a title) would need a home later. The top Question is it.
3. **One tree parent per question.** A question has at most one parent link,
   `part of` or `follows from`. `related` links are extra and run both ways.
   Writes refuse a second parent and a cycle. Reads tolerate merged data: the
   parent link with the lowest link id wins, and a cycle is cut where it
   closes, so that question reads as a top question.
4. **Piece fields.** `content` is the component tree, stored as JSON text
   (L1-D4). `kind` is `PROP_KIND` with the one value `"tree"` (L1-D3; `code`,
   `ink` and `image` extend it later). `position` is optional `{x, y}`,
   relative to the piece's region, and is written only by the owner's drag.
   There is no stored size and no `faded` flag: a sheet sizes to its content,
   and fading follows from lineage (correction 2). The Piece type is
   shareable, as the Board was. A private owner-drawn piece is out of scope
   this round.
5. **Where a piece came from in the reply.** `Turn` gains an optional
   `pieces: [{id, offset}]`, where `offset` is the reply's length in
   characters when the tool was called. It lives in the sealed transcript,
   so the anchor never leaves the private Session. Chips and replay captions
   read it.
6. **Pieces are written with their turn.** `piece_place` mints the id
   (`makeUuid7`) and checks the tree. It answers the model at once with the
   id, and streams a `Piece` event. The write happens once, at turn end, in
   the batch that saves the transcript, using `create(TYPE_PIECE, { id })`
   (slice 1's Task 1). So a failed or stopped turn leaves no pieces and no
   chips that point nowhere, as slice 1's board did (L1-D9).
7. **The component vocabulary** (Task 2 holds the exact schemas):
   - Level 1: `Text`, `Heading`, `Formula` (plain Unicode in mono, no TeX), and
     the diagram's own shapes (box, arrow, label as a box's `sub` or a note,
     group).
   - Level 2: `KeyIdea`, `Diagram`, `Sequence`, `Comparison`, `Timeline`,
     `Figure`.
   - `Stack` holds up to 6 of these, vertically, at most 3 deep.
   - A tree is at most 8 KB of JSON, and each string is at most 280 characters.
   - The model never gives coordinates: diagrams lay themselves out
     (L2-D8), and figures take data coordinates on axes it names.
8. **Diagram auto-layout is layered.** A box's column is the longest arrow
   path into it, with back edges in input order ignored. Its row is its order
   of first appearance in that column. Groups frame their members. The SVG
   scales to the sheet's width through `viewBox`.
9. **Region layout is shelves** (Task 4 holds the constants):
   - The top question's own pieces stack in a column at the top left, under
     its title.
   - Its child regions fill shelves to the right, left to right, in outline
     order, up to a row width of 972. A region is as wide as its widest piece
     or child.
   - Inside a region, its pieces stack first, then its `part of` children
     stack below them at full inner width.
   - A `follows from` child is laid out in the same container as the question
     it follows from, right after it, with an arrow between the two.
   - Regions grow to hold their pieces, including owner-moved ones, and
     never overlap (1A notes).
10. **Canvas engine: DOM and CSS transforms, no library.** The world is
    absolutely positioned sheets inside one transformed element; links,
    diagrams and figures are inline SVG. The camera is the world point at the
    viewport's centre, plus a scale. So panning (pointer drag on the ground,
    with pointer capture) and centring on a region or piece need no viewport
    size. Fit and the opening scale use the viewport size, taken from
    `innerWidth`/`innerHeight` at start and on window `resize`, minus the
    fixed columns. Zoom uses − / + / Fit. Effect UI has no `wheel` event, so
    there is no wheel zoom this round.
11. **Lens and replay come from lineage.** A piece's session is its
    `from →` link, and its order is its UUIDv7 time.
    - With two or more sessions, the lens session's pieces are `new` and the
      rest `old` (faded).
    - With one session, nothing fades.
    - Replaying session S at step k: S's pieces before k are `new`, the k-th
      is `sel new`, and S's later pieces and every later session's pieces are
      `ghost`. Earlier sessions' pieces are `old`.
    - The caption is the sentence of the tutor's turn around the piece's
      anchor.
12. **Streaming stays on the RPC stream (ndjson over HTTP).** The client
    protocol streams framed responses (`effect/rpc/RpcClient.ts`, the
    `isFramed` branch of `makeHttpExchange`). Slice 1 pinned streaming only
    in process, so Task 6 pins it over a real socket. If that test fails, the
    fix comes from a debugging pass and is recorded as a ruling. The transport
    changes only if the debugging shows the RPC stream cannot carry it.
13. **Stop is `Tutor.close`.** A new `Stop` RPC interrupts the turn. The
    stream ends with `Failed {reason: "Stopped."}`, and nothing of the turn is
    saved. The next message replays, as after any failure (L1-D12).
14. **The tools:**
    - `piece_place {question, tree}` returns `{piece}`.
    - `piece_revise {piece, tree}` returns `{piece}`.
    - `question_propose {text, under?: {question, relation}}` returns `{id}`.
    - `kb_lookup` is unchanged.

    `question` must be in the session's inquiry. `piece_revise` takes a
    piece on this canvas, saved or placed earlier in the turn. A revision
    replaces only `content`. Refusals come back to the model as text
    (`failureMode: "return"`), as `board_draw`'s did.
15. **A proposed question can carry its parent.** `question_propose` with
    `under` writes the parent link at propose time, beside the private
    object override. Until accepted, the question is private and absent from
    the shareable view, and the owner's tree shows it as proposed. The
    overnight proposal keeps no parent.
16. **Sessions are on one inquiry.** `startSession` refuses questions from two
    trees. The session's canvas is that tree's top question (`SessionView.root`).
17. **The outline's lists map onto what kb holds** (5A; correction 4):
    - Questions: every top question, with the open inquiry's tree expanded.
    - Next: the pending proposal, with "Start a session on it" and "Not now",
      and "Suggest tomorrow's session".
    - Plan: the inquiry's unended sessions, each with "Continue".
    - Resources: Items linked `resource →` from the tree's questions, folded,
      with a count, and "I read / watched something".
    - Understandings: those that answer a question of the tree, newest first,
      with mark counts.
18. **The end of a session is one editor in the talk column (3A).** One idea by
    default, with "+ another idea" kept from slice 1 as a quiet button.
    "The tutor may read this next session" is a checkbox per idea. Ticking
    it lifts that Understanding in the End batch: the owner's explicit
    write, through the same lift as `share`. Marks quote a selected phrase
    (L1-D5) and show as underlined quotes under the editor, since a textarea
    cannot underline inside itself.
19. **The owner drags pieces, not regions.** Regions are placed by the layout,
    and areas push their neighbours and never overlap (1A notes). A dragged
    piece keeps its question. Dropping it over another region does not
    re-link it.
20. **The kit is ported, not linked.** `packages/web/src/kit/Learn.ts` holds
    the learn section of `design/_kit/kb.css` as Pleat styles, with a header
    naming the source and date. It ports only what the chosen frames use.
    The rejected variants' rules (`.bare`, `.pill`, `.lane-h`, `.scrub`) stay
    out. The tokens in `packages/web/design/` already equal nixconf's
    `design/tokens/kb/` (checked).

Page
21. **One page, four places.**
    - `Inquiry` (5A) replaces Home. It opens on the inquiry of the latest
      session, else the newest top question, else an empty canvas that asks
      for a first question.
    - `Start` stays as built.
    - `Session` (3A) includes the end editor.
    - `Log` stays.
22. **The canvas state lives in the Learn Model**, and its updates live in
    `CanvasUpdate.ts`: camera, lens, replay, drag, the live pieces of the turn
    in flight, and whether the owner panned during the turn. A child
    component would need its props kept in step with the outline and the
    chips, which Effect UI components do not do for us.
23. **The demo data is a script.** `scripts/learn-demo.ts <dir>` makes a
    data dir with a test vault and device (as `dataDirWithDevice`). It writes
    the mockup's FHE inquiry: 5 questions, 2 sessions, 7 pieces, and
    transcripts with anchors. The browser checks, and any later look at the
    screens, run on it.

## Corrections to the spec

Found while planning. None reverses an owner decision.

1. **§3 "Canvas: one per top question (`canvas of` → Question)".** It is
   dropped (L2-D2). The owner's decision, "the Board becomes the inquiry's
   Canvas", holds: the canvas is the top question's view, shareable through
   its pieces. An "inquiry is a view, not a type" (spec §2), and the canvas
   follows the same rule.
2. **§3 Piece "position and size … faded".** Position is stored, only when the
   owner moved the piece. Size and faded are derived (L2-D4).
3. **§4 level 1 "image ref"** waits with images, which need the file store
   that §5 defers.
4. **§1 lists "resources, the learning plan, what to read or watch next".** kb
   has no plan or reading-list model yet. This round maps Next and Plan onto
   the proposal and unended sessions (L2-D17); a real plan model is its own
   round.
5. **§3 "Session, Understanding … stay as built".** The Session's transcript
   schema gains the optional piece anchors (L2-D5), and End can lift an
   Understanding (L2-D18). Neither changes a level or a class.

## Review Focus

The five failure modes the spec implies that are most likely to bite, each
with the test that pins it in its owning task:

1. **The reply arrives whole instead of word by word**, the owner's complaint
   about slice 1. Test: Task 6, `the first Text event reaches a socket client
   before the turn ends`.
2. **The model sends a bad tree, a question outside the inquiry, or a piece id
   it never placed.** The model gets a reason it can act on, nothing is
   written, and no event reaches the page. Test: Task 5, `a bad tree, a
   foreign question or an unknown piece is refused with a reason, and nothing
   is saved`.
3. **The owner drags a piece, and the tutor later revises it.** The owner's
   position survives. Test: Task 3, `a revision replaces the content and keeps
   the owner's position`.
4. **Merged or old data makes a bad tree**: two parents, a `part of` cycle
   from two devices, or a question `part of` a retired Inquiry. Reads
   terminate and every question shows exactly once. Tests: Task 1, `two
   parents, a cycle and a retired Inquiry still read as one tree each`; Task 4,
   `a cut cycle lays out every question once`.
5. **A turn fails or is stopped after it placed pieces.** Its pieces are never
   saved, they leave the canvas once the session is read back, and no chip
   points nowhere. Tests: Task 5, `a failed or stopped turn saves no piece`;
   Task 10, `a failed turn's live pieces leave the canvas`.

---

## File structure

```
kb/
  packages/learn/src/
    Ids.ts             Task 1: TYPE_PIECE, PROP_CONTENT, PROP_POSITION, REL_FOLLOWS_FROM, REL_RELATED; retired ids as comments
    Classes.ts         Task 1: Inquiry gone, Question unchanged; Task 3: Piece, Position; Task 5: Turn.pieces; Board gone
    Install.ts         Task 1: catalogue without Inquiry/Board (+ Task 3's Piece entries)
    Questions.ts       Task 1: the question graph: addQuestion, relate, parentOf, inquiryOf, tree (new)
    Components.ts      Task 2: the vocabulary, checkTree, kindOf, widthOf, measure, layoutDiagram, figureScene (new)
    Pieces.ts          Task 3: writePieces, movePiece, canvasView (new)
    Canvas.ts          Task 4: layoutCanvas, lensOf, sentenceAt, camera helpers (new)
    Learning.ts        Tasks 1, 3, 5: sessions, sharing, home, sessionView adapted
    Proposals.ts       Tasks 1, 5: propose(under), tutorContext with tree and pieces
    View.ts            Tasks 1, 3, 5: QuestionNode, InquiryRow, CanvasView, PieceRow, TutorEvent.Piece
    Api.ts             Task 6: AddQuestion(under), Relate, Canvas, MovePiece, Stop; AddInquiry gone
    Board.ts           Task 5: deleted
  packages/learn/server/
    Tools.ts           Task 5: piece_place, piece_revise, question_propose(under); board_draw gone
    Tutor.ts           Task 5: pieces per turn, anchors, SYSTEM_PROMPT; Task 6: Stopped
    Server.ts          Task 6: the new RPCs
  packages/learn/test/ Questions, Components, Pieces, Canvas (new); Learning, Proposals, Tools, Tutor, Server, Install adapted; Board.test.ts deleted
  packages/web/src/kit/Learn.ts        Task 7: the kit's learn section as Pleat styles (new)
  packages/web/src/kit/Glyph.ts        Task 7: hist, quote, paper, watch, spark, image if missing
  packages/web/src/learn/
    Pieces.ts          Task 7: a tree as a sheet's body; the sheet (new)
    Canvas.ts          Task 8: the world, lens bar, zoom, replay caption (new)
    CanvasUpdate.ts    Task 8: camera, lens, replay, drag updates (new)
    Outline.ts         Task 9: the 5A column (new; Home.ts deleted)
    Session.ts, End.ts Task 10: 3A, the end editor in the talk column
    Model.ts, Learn.ts, Client.ts, testing.ts   Tasks 8 to 10
    BoardView.ts (+ test)   Task 8: deleted
  scripts/learn-demo.ts                Task 11 (new)
  README.md, docs/learn-rulings.md     Task 11, and rulings as they come
```

---

### Task 1: Questions become a graph; Inquiry leaves

**Files:**
- Modify: `packages/learn/src/{Ids,Classes,Install,Learning,Proposals,View,Api,index}.ts`
- Create: `packages/learn/src/Questions.ts`, `packages/learn/test/Questions.test.ts`
- Modify: `packages/learn/test/{Install,Learning,Proposals,Server,Store,Overnight,Tutor}.test.ts`, `test/support.ts` (every `addInquiry` becomes a top `addQuestion`)
- Modify: `packages/web/src/learn/{Home,Learn,Model,Client,testing}.ts`, `Learn.test.ts`. This is the least change that keeps the page compiling and its tests passing on the new Home: "+ inquiry" becomes "+ question" with no parent. Task 9 replaces Home.

**Interfaces:**
- Produces:
  - `Ids.ts`: `REL_FOLLOWS_FROM` `…0028` and `REL_RELATED` `…0029`, both shareable relations in the catalogue. `TYPE_INQUIRY`, `PROP_STATUS` and `REL_EXPLAINS` are removed as exports, with a `// retired (L2-D1), never reuse: 0x01 Inquiry, 0x04 Board, 0x11 status, 0x19 blocks, 0x26 explains` comment. `TYPE_BOARD`/`PROP_BLOCKS` go in Task 5, with their last users.
  - `Questions.ts`:
    - `type Relation = "part of" | "follows from"`.
    - `addQuestion(b, { text: string; under: { question: ObjectId; relation: Relation } | null }): Effect<ObjectId, WriteError | LearnError>`. It writes an open question with rank = max sibling rank + 1, plus the parent link. It refuses an unknown parent ("No such question.").
    - `relate(b, a, c): Effect<void, WriteError | LearnError>`. It writes `a related → c` unless either direction is already there. It refuses `a === c`, and questions in two trees ("Related questions share an inquiry.").
    - `parentOf(view, q): { question: ObjectId; relation: Relation } | null`. The lowest link id wins, and a target that is not a Question counts as no parent (L2-D1, D3).
    - `inquiryOf(view, q): ObjectId`. It walks parents to the top, and cuts a cycle at the first repeat.
    - `tree(view, root): Array<QuestionNode>`. It lists the tree in outline order: depth first, children by rank then id, and the root first at depth 0.
    - `tops(view): Array<ObjectId>`. These are the questions whose `inquiryOf` is themselves, and that are not `proposed`.
  - `View.ts`:
    - `QuestionNode = {id, text, state, parent: NullOr(String), relation: NullOr(Literals(["part of","follows from"])), related: Array(String), depth: Number, at: Number}`.
    - `InquiryRow = {id, text, state, questions: Number, sessions: Number}`. `questions` counts the tree without its root.
    - `Home.inquiries: Array(InquiryRow)`, newest activity first: the latest session's start, else the root's creation.
  - `Learning.startSession` refuses questions from two trees: "A session is on one inquiry." (L2-D16).
  - `Proposals.TutorContext` keeps `inquiry`, now the root's text, until Task 5.
  - `Api.ts`: `AddInquiry` goes. `AddQuestion {text, under: NullOr({question: String, relation: Literals(["part of","follows from"])})} → String` and `Relate {a, b} → Void` arrive. The server handlers are wired in this task, so the contract and server never disagree.

- [ ] **Step 1: Write the failing tests** (`Questions.test.ts`, over `withLearn` after `install`):

```ts
test("a sub-question joins its parent's children at the end", ...)
// root R; addQuestion under {R,"part of"} ×2, then one under {R,"follows from"}: tree(view,R) ids [R,a,b,c], depths [0,1,1,1], ranks 1,2,3
test("follows from nests in the outline under the question it follows from", ...)
// a part of R; c follows from a → tree order [R,a,c], c.depth 2, c.relation "follows from", c.parent a
test("a related link reads from both ends and is written once", ...)
// relate(a,c) twice + relate(c,a) → one REL_RELATED link; tree nodes a.related [c], c.related [a]
test("relating across inquiries, or a question to itself, is refused", ...)
test("two parents, a cycle and a retired Inquiry still read as one tree each", ...)
// raw links: x part of R and x follows from y (lower link id wins);
// p part of q, q part of p (each reads as top of a tree holding the other, never twice in one tree, tree() terminates);
// a question part of an object of type 0x…0001 → tops(view) includes it
test("a session on questions from two inquiries is refused", ...)   // LearnError "A session is on one inquiry."
```

- [ ] **Step 2: Run them to see them fail.** Run: `nix develop -c bun test packages/learn/test/Questions.test.ts`. Expected: FAIL (the module is missing).
- [ ] **Step 3: Implement** `Questions.ts`, the Ids and catalogue changes, and `home` with the new `InquiryRow`. `addInquiry` and the Inquiry class go. Extend `Install.test.ts` first: `REL_FOLLOWS_FROM` and `REL_RELATED` are defined and shareable, and `TYPE_INQUIRY`'s id is not installed on a fresh replica. Then adapt the callers and the web Home.
- [ ] **Step 4: Run.** Run: `nix develop -c bun test packages/learn packages/web && nix develop -c bun run typecheck`. Expected: PASS.
- [ ] **Step 5: Commit.** `git commit -m "learn: questions are a graph (part of, follows from, related); Inquiry retired (L2-D1, D3, D16)"`

---

### Task 2: The component vocabulary, its checks, and the drawings' layouts

**Files:**
- Create: `packages/learn/src/Components.ts`, `packages/learn/test/Components.test.ts`
- Modify: `packages/learn/src/index.ts`

**Interfaces:**
- Produces (pure, browser-safe):
  - Schemas, each with `_tag`. Every `string` is `Text280` (at most 280 characters), and counts are `Schema.isMaxLength`/`isMinLength` checks:
    - `Text {text}`, `Heading {text}`, `Formula {text}`
    - `KeyIdea {text, formulas?: Text280[] ≤4}`
    - `Diagram {boxes: {id, text, sub?, emphasis?: Boolean}[] 1..12, arrows?: {from, to, label?}[] ≤16, groups?: {title, members: String[]}[] ≤4}`
    - `Sequence {steps: {title, text, level?: Number 0..1, warn?: Boolean}[] 2..8, current?: Int}`
    - `Comparison {columns: Text280[] 2..3, rows: {label, cells: Text280[]}[] 1..8}`
    - `Timeline {events: {at, text}[] 2..8, now?: Int}`
    - `Figure {x: Axis, y: Axis, series: {label, kind: "line"|"points", points: [Number, Number][] ≤200}[] 1..4, vectors?: {from: [N,N], to: [N,N], label?}[] ≤6, band?: {from: N, to: N, label?}, notes?: {x, y, text}[] ≤4}`, with `Axis = {min: Number, max: Number, label?}`
    - `Stack {children: Tree[] 1..6}`
  - `Tree = Schema.Union([...])`, recursive through `Schema.suspend` for `Stack`.
  - `checkTree(tree: Tree): Result<Tree, string>` checks what the schema cannot:
    - box ids are unique;
    - arrows and group members name boxes;
    - every comparison row has one cell per column;
    - `current` and `now` are in range;
    - each axis has `min < max`;
    - `Stack` is at most 3 deep;
    - the JSON is at most 8 KB.

    Each reason names the node, e.g. `arrow 2 points to "zz", which is not a box of this diagram`.
  - `kindOf(tree): string` gives the sheet's head line: "Text", "Heading", "Formula", "Key idea", "Diagram", "Sequence", "Comparison", "Timeline" or "Figure". A `Stack` gives its first child's kind.
  - `widthOf(tree): number` is `WIDE = 940` for a `Sequence` of 4 or more steps (as top-level or a Stack's first child), else `NARROW = 438`.
  - `layoutDiagram(d: Diagram): DiagramScene`, where `DiagramScene = {w, h, boxes: {id, text, sub?, emphasis, x, y, w, h}[], arrows: {x1,y1,x2,y2,label?}[], groups: {title, x,y,w,h}[]}`. Constants: `BOX_W = 112`, `BOX_H = 60` (+16 with `sub`), `COL_GAP = 44`, `ROW_GAP = 20`, `GROUP_PAD = 10` (L2-D8). Arrows run between facing edge midpoints, as slice 1's `layout` did.
  - `figureScene(f: Figure, w = 414, h = 200): FigureScene` maps data to the 414×200 box, with a 34 px left and 22 px bottom margin for ticks. It gives `{paths: {label, kind, d?: string, dots?: {x,y}[], colour: 1|7|5|3}[], vectors, band?: {x, w, label?}, notes, ticks: {x: [..], y: [..]}}`. Series take `--data-1`, `--data-7`, `--data-5`, `--data-3` in order. A line point outside the y range is dropped and splits the path.
  - `measure(tree, width): number` estimates a sheet's height for the layout, including the 48 px head line and padding. The constants are per kind and generous. Task 11's browser check proves no sheet overflows its estimate.

- [ ] **Step 1: Write the failing tests.**

```ts
test("every kind of the mockup's component sheet decodes", ...)  // one fixture per kind, from build.py's component_sheet (FHE text): Schema.decodeUnknownSync(Tree) succeeds; kindOf matches the frame's head line
test("an arrow to a missing box, a short comparison row or a reversed axis is refused, naming it", ...)
test("a stack four deep or a tree over 8 KB is refused", ...)
test("model-written markup stays text", ...)   // Text {text:"<script>x</script>"} decodes; the page test in Task 7 shows it as text
test("a diagram lays out in columns along its arrows", ...)
// You → Server → You2 (build.py svg_flow): columns 0,1,2; x = col*(BOX_W+COL_GAP); a back arrow You2 → You leaves columns unchanged
test("a group frames its members", ...)        // frame = members' bounds ± GROUP_PAD
test("a figure maps data to the box and splits a line leaving the range", ...)
// ReLU and 0.117x²+0.5x+0.375 on x −6..6, y −1..7 (build.py svg_relu): x=0 → 34+185; the polynomial's path has one "M" per run inside the range
test("a longer text never measures shorter; a wide sequence is 940", ...)
```

- [ ] **Step 2: Run them to see them fail.** Run: `nix develop -c bun test packages/learn/test/Components.test.ts`. Expected: FAIL.
- [ ] **Step 3: Implement** `Components.ts`. The file's header comment says that nothing here is code from the model: the page draws these shapes, and the tool parameters are these schemas (spec §4).
- [ ] **Step 4: Run.** Run: `nix develop -c bun test packages/learn && nix develop -c bun run typecheck`. Expected: PASS.
- [ ] **Step 5: Commit.** `git commit -m "learn: the tutor's component vocabulary, levels 1 and 2, checked; diagrams and figures lay themselves out (L2-D7, D8)"`

---

### Task 3: Pieces: written, moved, and read as a canvas

**Files:**
- Modify: `packages/learn/src/{Ids,Classes,Install,View,index}.ts`
- Create: `packages/learn/src/Pieces.ts`, `packages/learn/test/Pieces.test.ts`
- Modify: `packages/learn/test/Install.test.ts`

**Interfaces:**
- Consumes: `Tree`, `checkTree` (Task 2); `tree`, `inquiryOf` (Task 1).
- Produces:
  - `Ids.ts`: `TYPE_PIECE` `…0005` (shareable type), `PROP_CONTENT` `…001a` (text, shareable), `PROP_POSITION` `…001b` (text, shareable).
  - `Classes.ts`: `Position = Schema.Struct({ x: Finite, y: Finite })`. `Piece = KbClass.make({ name: "Piece", type: TYPE_PIECE, fields: { kind: Field.select(PROP_KIND, ["tree"]), content: Field.json(PROP_CONTENT, Tree), position: Field.json(PROP_POSITION, Position) }, optional: ["position"] })`.
  - `Pieces.ts`:
    - `PieceDraft = { id: ObjectId; question: ObjectId; tree: Tree; revise: boolean }`.
    - `writePieces(b, session, drafts): Effect<void, WriteError | LearnError>`. A new piece is `create(TYPE_PIECE, {id})`, then `kind`, `content`, `about →` question and `from →` session. A revision sets `content` only. It refuses:
      - a question outside the session's inquiry: "That question is not in this inquiry.";
      - a revision of a piece not on this canvas: "No such piece on this canvas.";
      - a tree that fails `checkTree`, with its reason.
    - `movePiece(b, piece, position): Effect<void, …>` sets `position`.
    - `canvasView(view, root): Option<CanvasView>`. It is none when `root` is not a top question.
  - `View.ts`:
    - `PieceRow = {id, question, session: NullOr(String), tree: Tree, position: NullOr(Position), at: Number}`.
    - `CanvasSession = {id, started, ended: NullOr(String), lines: Array({piece, line})}`. Task 5 fills `lines`; here it is `[]`.
    - `CanvasView = {root, questions: Array(QuestionNode), pieces: Array(PieceRow), sessions: Array(CanvasSession), resources: Array({id, name, url: NullOr(String)}), understandings: Array(UnderstandingRow)}`. Pieces and sessions are oldest first. `understandings` holds those that answer a question of the tree.

- [ ] **Step 1: Write the failing tests.**

```ts
test("a placed piece reads back on its inquiry's canvas with its session", ...)
// writePieces(s, [{id: P, question: a, tree, revise:false}]) → canvasView(root).pieces[0] = {id:P, question:a, session:s, tree, position:null}
test("a revision replaces the content and keeps the owner's position", ...)
// movePiece(P,{x:40,y:12}) then writePieces(revise P, tree2) → tree2 and {x:40,y:12}
test("a piece for a question of another inquiry, or a revision of a foreign piece, is refused and writes nothing", ...)
test("pieces are shareable; the canvas the agents see holds their content", ...)
// shareableView has P with PROP_CONTENT; Install: TYPE_PIECE, PROP_CONTENT, PROP_POSITION defined, the type lifted
test("the canvas lists the tree's resources and the Understandings answering its questions", ...)
```

- [ ] **Step 2: Run them to see them fail.** Run: `nix develop -c bun test packages/learn/test/Pieces.test.ts`. Expected: FAIL.
- [ ] **Step 3: Implement.** Use `create(TYPE_PIECE, { id })` from slice 1's Task 1, citing L2-D6. Read `at` from the UUIDv7, as `Learning.createdAt` does, and move that helper to `Links.ts` so the two share it.
- [ ] **Step 4: Run.** Run: `nix develop -c bun test packages/learn && nix develop -c bun run typecheck`. Expected: PASS.
- [ ] **Step 5: Commit.** `git commit -m "learn: Piece, its own object on the inquiry's canvas; the owner's position wins (L2-D2, D4, D6)"`

---

### Task 4: The canvas layout and the session lens

**Files:**
- Create: `packages/learn/src/Canvas.ts`, `packages/learn/test/Canvas.test.ts`

**Interfaces:**
- Consumes: `CanvasView` (Task 3); `widthOf`, `measure` (Task 2).
- Produces (pure):
  - Constants (L2-D9), each from build.py's `REGIONS`/`PIECES`:

    | Constant | Value |
    |---|---|
    | `MARGIN` | 32 |
    | `TITLE_H` | 68 (the top question's title block) |
    | `PAD` | 16 |
    | `HEAD` | 50 (region head line) |
    | `GAP` | 16 (between pieces) |
    | `REGION_GAP` | 32 |
    | `SHELF_X` | `MARGIN + NARROW + 18` |
    | `ROW_MAX` | 972 |
    | `OPEN_H` | 156 (a region with nothing in it) |
  - `World = {w, h, title: Rect, regions: RegionBox[], pieces: PieceBox[], links: LinkLine[]}`, where:
    - `RegionBox = Rect & {question, title, relation: "part of" | "follows from" | null, followsFrom: string | null, pieces: number, at: number, depth: number, open: boolean}`;
    - `PieceBox = Rect & {id, question}`;
    - `LinkLine = {kind: "follows from" | "related", x1, y1, x2, y2}`.
  - `layoutCanvas(view: CanvasView): World`.
    - A piece with `position` sits at its region's body origin plus `position`, and the region grows to its bounds.
    - A `follows from` link runs from the source region's bottom-centre to the target's top-centre, or between the side midpoints when the two share a row.
    - A `related` link joins the nearest edge midpoints.
  - `PieceState = "" | "old" | "new" | "ghost" | "sel new"`.
  - `Lens = { session: string | null; replay: { session: string; step: number } | null }`. `session: null` means the latest session.
  - `lensOf(view, lens): Map<string, PieceState>` (L2-D11).
  - `replaySteps(view, session): ReadonlyArray<PieceRow>` lists that session's pieces in time order.
  - `sentenceAt(text, offset): string` gives the sentence (split on `. ! ?` followed by space or end) that holds `offset`, or the one before when `offset` sits at the end of one.
  - `Cam = {x, y, scale}`, the world point at the viewport centre. Helpers:
    - `centreOn(rect, cam)`;
    - `fit(world, viewport: {w, h}): Cam`, with scale clamped to 0.2..1.5 and 24 px of margin;
    - `zoom(cam, factor)` in steps of 1.25, clamped to 0.2..1.5.

- [ ] **Step 1: Write the failing tests.** The fixture is build.py's world: root "How do encrypted models run?" with 3 pieces; ReLU (2 pieces) and lattice (1 piece, with skew part of it, empty) part of root; bootstrapping follows from ReLU (1 wide sequence); lattice related to bootstrapping.

```ts
test("the mockup's inquiry lays out as frame 1A", ...)
// root pieces x=MARGIN in a column; ReLU and lattice share the first shelf row; bootstrapping on the next row, 940+2·PAD wide;
// skew nested inside lattice below its piece, open; no two regions or sheets overlap (pairwise rect test)
test("a follows-from link is an arrow from ReLU to bootstrapping; related is a line", ...)
test("a moved piece sits where the owner put it and its region grows to hold it", ...)
test("a cut cycle lays out every question once", ...)              // view from Task 1's cycle fixture → regions' question ids unique
test("the latest session is in full ink, older pieces fade; one session fades nothing", ...)
test("replaying Monday: earlier pieces in ink, the step selected, later ones ghosts", ...)
// session 1 (5 pieces), step 2 → [new,new,sel new,ghost,ghost] for its pieces; session 2's pieces ghost
test("a piece's caption is the sentence it was placed in", ...)     // sentenceAt("A. B is here. C.", 7) === "B is here."
test("fit shows the whole world; centreOn puts a region in the middle", ...)
```

- [ ] **Step 2: Run them to see them fail.** Run: `nix develop -c bun test packages/learn/test/Canvas.test.ts`. Expected: FAIL.
- [ ] **Step 3: Implement** `Canvas.ts`. The layout lays out recursively, inside out: a region's size comes from its pieces and children, then the shelves place regions. It never mutates `view`.
- [ ] **Step 4: Run.** Run: `nix develop -c bun test packages/learn`. Expected: PASS.
- [ ] **Step 5: Commit.** `git commit -m "learn: the canvas lays out questions as nested regions; the session lens and replay (L2-D9, D11)"`

---

### Task 5: The tutor places pieces

**Files:**
- Modify: `packages/learn/server/{Tools,Tutor}.ts`, `packages/learn/src/{Classes,Learning,Proposals,Pieces,View,Ids,Install,index}.ts`
- Delete: `packages/learn/src/Board.ts`, `packages/learn/test/Board.test.ts`; the Board class and catalogue entry
- Modify: `packages/learn/test/{Tools,Tutor,Learning,Proposals}.test.ts`
- Modify: `packages/web/src/learn/{Session,Learn,Model,testing}.ts`, `Learn.test.ts`: the board pane and the `Board` event go; the left pane says "The canvas is drawn here." until Task 8. `BoardView` stays unused until Task 8 deletes it.

**Interfaces:**
- Consumes: `Tree`, `checkTree` (Task 2); `PieceDraft`, `writePieces` (Task 3); `sentenceAt` (Task 4); `makeUuid7` (`@kb/model`).
- Produces:
  - `Classes.Turn` gains `pieces: Schema.optionalKey(Schema.Array(Schema.Struct({ id: String, offset: Int })))` (L2-D5).
  - `Learning.saveTurn(b, session, transcript, pieces: ReadonlyArray<PieceDraft>)` saves the transcript, then `writePieces`.
  - `SessionView = {id, root: String, questions: QuestionRow[], transcript: Turn[], ended: Boolean}`; `board` goes.
  - `Pieces.canvasView` fills `CanvasSession.lines` from the sessions' tutor turns through `sentenceAt`.
  - `Proposals.propose(b, {text, from, under?: {question, relation} | null})` (L2-D15).
  - `TutorContext = {tree: {id, text, depth, relation: string | null}[], questions: string[], pieces: {id, kind, question, gist}[], understandings: {text, marks}[]}`. All text comes from `shareableView`. `gist` is the piece's first text, at most 80 characters. A question or piece absent from the shareable view is left out.
  - `View.TutorEvent`: `Board` goes, and `Piece: {id, question, tree: Tree, offset: Int}` arrives.
  - `Tools.ts`:
    - `PiecePlace = Tool.make("piece_place", {parameters: {question: String, tree: Tree}, success: {piece: String}, failure: String, failureMode: "return"})`;
    - `PieceRevise`, likewise with `{piece, tree}`;
    - `QuestionPropose` gains `under: Schema.optional(Struct({question, relation}))`.
    - `LiveTools = { place(question, tree): Effect<Result<string, string>>; revise(piece, tree): Effect<Result<string, string>>; propose(text, under): Effect<string, StoreError> }`.
  - `Tutor.ts`. Each turn starts with one `store.read` of the session's inquiry: its question ids and piece ids. That is what `place`/`revise` check against, together with the pieces placed earlier in the turn. `place` mints the id, records `{id, offset: reply.length}` on the turn, and emits `TutorEvent.Piece`. On `result`, the turn saves `saveTurn(transcript, drafts)`.
  - `SYSTEM_PROMPT(context)` is the exact copy below. The replay message (L1-D12) keeps "Earlier in this session:" plus the turns, and drops "The board now", since the canvas is in the system prompt.

The system prompt (exact; `{…}` filled from `TutorContext`, one line per entry):

```
You are a tutor inside kb, the learner's knowledge tool. You explain on the inquiry's canvas, a shared space that keeps every piece from every session. Explain visually first: place a piece with piece_place in the region of the question it explains, then add a few short sentences. A piece is a component tree: text, heading, formula, key idea, diagram (boxes and arrows, laid out for you), sequence (every step shown, the current one emphasised), comparison, timeline, figure (curves and points on axes), or a stack of these. Build one idea at a time; revise a piece with piece_revise rather than placing a near copy. Ask the learner to put what they understood in their own words, and gently surface misconceptions. Use kb_lookup to find what the learner already saved. When a good next question comes up, offer it with question_propose under the question it belongs to; the learner decides.
The inquiry (question ids in brackets): {tree as "  "×depth + "- [id] text" + " (follows from)" when so}
This session is about: {questions joined by "; "}
Already on the canvas: {pieces as "- [id] Kind on [question id]: gist", or "nothing yet"}
What the learner chose to share of their earlier understanding: {as slice 1, or "nothing"}
```

- [ ] **Step 1: Write the failing tests.** They use slice 1's fakes: a scripted ClaudeQuery and `McpTest`.

```ts
// Tools.test.ts
test("piece_place with a bad tree returns the reason to the model", ...)      // isError, text contains checkTree's reason
test("the tool list offers the component schema", ...)                         // tools/list: piece_place inputSchema has "tree" with the Stack/Diagram definitions
test("piece_place reaches the session its token names", ...)
// Tutor.test.ts
test("a placed piece streams as a Piece event at its place in the reply and is saved with the turn", ...)
// script: text "Picture a grid. " → tool piece_place → text "Now…" → result; events Text, Piece{offset: 16}, Text, Done;
// transcript's tutor turn pieces [{id, offset:16}]; canvasView shows the piece from this session
test("a bad tree, a foreign question or an unknown piece is refused with a reason, and nothing is saved", ...)
test("a revision in a later turn keeps the owner's position", ...)
test("a failed or stopped turn saves no piece", ...)                           // fake errors after piece_place → Failed; canvasView pieces []
test("the prompt holds the inquiry and canvas from the shareable view only", ...)
// a proposed sub-question "SECRET-Q" (private) and a shared one: input.system has the shared one's [id] and text, not "SECRET-Q"
```

- [ ] **Step 2: Run them to see them fail.** Run: `nix develop -c bun test packages/learn/test/Tools.test.ts packages/learn/test/Tutor.test.ts`. Expected: FAIL.
- [ ] **Step 3: Implement**, then delete `Board.ts`, its test, the Board class, its catalogue entry and the exports `TYPE_BOARD`/`PROP_BLOCKS`. Update the retired-ids comment. If `McpServer.toolkit` cannot emit JSON Schema for the recursive `Tree` (the tool-list test shows it), give `Stack.children` the non-recursive union of the other kinds, so a stack cannot nest. Record that as a ruling.
- [ ] **Step 4: Run.** Run: `nix develop -c bun test packages/learn && nix develop -c bun run typecheck`. Expected: PASS.
- [ ] **Step 5: Commit.** `git commit -m "learn: the tutor places and revises pieces on the inquiry's canvas, anchored in its reply (L2-D5, D6, D14, D15)"`

---

### Task 6: The RPC contract, Stop, and streaming over a real socket

**Files:**
- Modify: `packages/learn/src/Api.ts`, `packages/learn/server/{Server,Tutor}.ts`, `packages/learn/test/Server.test.ts`
- Modify: `packages/web/src/learn/Client.ts` (services for the new RPCs)

**Interfaces:**
- Consumes: Tasks 1 to 5.
- Produces:
  - `Api.ts` adds:
    - `Canvas {root} → CanvasView` (`LearnError` "No such inquiry." when it is none)
    - `MovePiece {piece, position: Position} → Void`
    - `Stop {session} → Void`
  - `End`'s drafts gain `shared: Boolean` (L2-D18). `endSession` lifts the ticked ones through `share`'s lift, after writing them.
  - `Tutor`: an interrupted turn ends with `Failed {reason: "Stopped."}` (L2-D13).
  - `Client.ts`: `ReadCanvas` (a QueryService with `tags: [LearnTag]`), `MovePiece` and `Relate` (CommandServices that invalidate), and `Stop`.

- [ ] **Step 1: Write the failing tests.**

```ts
test("the first Text event reaches a socket client before the turn ends", ...)
// Bun.serve on 127.0.0.1:0 with the router; fake ClaudeQuery emits one text_delta then awaits a Deferred;
// an RpcClient over FetchHttpClient at http://127.0.0.1:<port>/rpc (Origin/Host set as the page sends them) gets Text before the Deferred is completed; then complete → Done
test("Stop ends the reply as Stopped and saves nothing of it", ...)
test("an idea ticked for the tutor is shareable after End; one not ticked stays private", ...)
test("Canvas, MovePiece and Relate round trip", ...)
```

- [ ] **Step 2: Run them to see them fail.** Run: `nix develop -c bun test packages/learn/test/Server.test.ts`. Expected: FAIL.
- [ ] **Step 3: Implement.** If the socket test fails while the in-process tests pass, use superpowers:systematic-debugging. Find which side buffers (the server's response body, `toWebHandler`, or `Bun.serve`). Fix that side, and record the ruling (L2-D12).
- [ ] **Step 4: Run.** Run: `nix develop -c bun test packages/learn packages/web && nix develop -c bun run typecheck`. Expected: PASS.
- [ ] **Step 5: Commit.** `git commit -m "learn: Canvas, MovePiece, Relate and Stop over RPC; the reply streams over a real socket (L2-D12, D13, D18)"`

---

### Task 7: The kit's learn section, and a piece as a sheet (4A)

**Files:**
- Create: `packages/web/src/kit/Learn.ts`, `packages/web/src/learn/Pieces.ts`, `packages/web/src/learn/Pieces.test.ts`
- Modify: `packages/web/src/kit/Glyph.ts` (the glyphs the frames use that it lacks, copied from `design/_kit/kb.css`'s masks: `hist`, `spark`, `quote`, `paper`, `watch`)

**Interfaces:**
- Consumes: `Tree`, `kindOf`, `layoutDiagram`, `figureScene` (Task 2).
- Produces:
  - `kit/Learn.ts` exports Pleat styles ported from the kit's learn rules (L2-D20), with a header naming `design/_kit/kb.css` "learn" (2026-12-09):
    - the rail, canvas and world: `irail`, `cv`, `world`;
    - regions and links: `rg`, `rgOpen`, `rgHead`, `rgMeta`, `ln`, `lnRel`, `lnText`;
    - sheets: `pc`, `pcHead`, `stag`, `stagNow`, `pcOld`, `pcNew`, `pcGhost`, `pcArriving`, `pcSel`;
    - components: `kidea`, `fx`, `lbl`, `seq`, `step`, `stepCur`, `meter`, `meterHot`, `cmp`, `cmpHead`, `cmpKey`, `tl`, `tlNow`;
    - SVG: `svBox`, `svBoxHi`, `svGrp`, `svT`, `svM`, `svF`, `svLn`, `svHead`, `svAx`, `svBand`, `svDot`, `svData(n)`;
    - talk and marks: `turn`, `who`, `tx`, `pref`, `prefLive`, `mkSolid`, `mkFuzzy`, `mkFixed`, `mkey`, `caret`.
  - `Pieces.ts`:
    - `pieceBody(h, tree): Html` draws each kind as build.py does (`kidea`, `svg_flow` via `layoutDiagram`, `sequence`, `comparison`, `svg_relu` via `figureScene`, `timeline`). Every model string is a text child, never markup.
    - `sheet(h, { piece: PieceRow, box: PieceBox, state: PieceState, stag: { label: string; now: boolean }, extra?: Html, onGrip?: … }): Html`. The head line holds `kindOf`, a spacer, `extra` and the stag. The element carries `data-piece={id}`.

- [ ] **Step 1: Write the failing tests** (`HtmlScene`):

```ts
test("each kind draws as its frame: head line with kind and session tag", ...)   // one sheet per kind from Task 2's fixtures; role/text locators for "Key idea", "Today"
test("a sequence shows every step, the current one marked", ...)                 // 5 steps present; aria-current on step 4
test("model-written markup shows as text", ...)                                   // "<script>x</script>" is a text node; no script element
test("a ghost sheet keeps its head line and hides its drawing", ...)
```

- [ ] **Step 2: Run them to see them fail.** Run: `nix develop -c bun test packages/web/src/learn/Pieces.test.ts`. Expected: FAIL.
- [ ] **Step 3: Implement.** Arrow heads use one `marker` per SVG, with an id from the piece id, so two diagrams never share a marker.
- [ ] **Step 4: Run.** Run: `nix develop -c bun test packages/web && nix develop -c bun run typecheck`. Expected: PASS.
- [ ] **Step 5: Commit.** `git commit -m "web: the kit's learn section; pieces drawn as sheets, levels 1 and 2 (4A, L2-D20)"`

---

### Task 8: The canvas: regions, lens, replay, pan, zoom and drag (1A, 2A)

**Files:**
- Create: `packages/web/src/learn/{Canvas,CanvasUpdate}.ts`, `packages/web/src/learn/Canvas.test.ts`
- Modify: `packages/web/src/learn/{Model,Learn,testing,main}.ts`
- Delete: `packages/web/src/learn/BoardView.ts`, `BoardView.test.ts`

**Interfaces:**
- Consumes: `layoutCanvas`, `lensOf`, `replaySteps`, `Cam`, `centreOn`, `fit`, `zoom` (Task 4); `sheet` (Task 7); `ReadCanvas`, `MovePiece` (Task 6).
- Produces:
  - `Model` gains:
    - `inquiry: NullOr(String)`, `canvas: NullOr(CanvasView)`, `cam: {x, y, scale}`;
    - `viewport: {w, h}`, the window's size;
    - `lens: NullOr(String)`, `replay: NullOr({session, step, playing: Boolean})`;
    - `drag: NullOr({kind: Literals(["pan","piece"]), id: NullOr(String), x, y, dx, dy})`;
    - `live: Array(PieceRow)`, the pieces of the turn in flight;
    - `panned: Boolean`, whether the owner panned during this turn.
  - Messages, with their updates in `CanvasUpdate.ts`:
    - `LoadedCanvas {canvas}`, `Resized {w, h}`;
    - `PressedGround {x, y}`, `PressedPiece {id, x, y}`, `Moved {x, y}`, `Released {}`;
    - `ClickedZoom {factor}`, `ClickedFit {}`;
    - `PickedSession {id}`, `ClickedReplay {}`, `ReplayStep {by: Number}`, `ToggledPlay {}`, `ReplayTick {}`;
    - `FocusedQuestion {id}`, `FocusedPiece {id}`.
  - `Canvas.ts`: `canvasPane(h, model, { bar: boolean, viewport: "inquiry" | "session" }): Html`. It draws:
    - the bar: the lens chips "Session N · <day>" with piece counts, Replay or "Replaying k of n", and the zoom `seg` with Fit;
    - the `cv` ground: the `world` with `transform: translate(-x·s, -y·s) scale(s)` inside a wrapper at the viewport's centre;
    - the regions (head: `q` glyph, title, meta; open ones dashed with "No pieces yet. The tutor places them here when it explains this.");
    - the links SVG, labelled "follows from" / "related";
    - the sheets, with the lens states from `lensOf` and the live pieces as `arriving`;
    - during replay, the caption: "k of n", the session's day and time, Back, Pause or Play, Next, and the tutor line.
  - Behaviour:
    - A drag on a sheet's head line moves it by `drag.dx/dy ÷ scale`. On release it writes `MovePiece` with the position relative to its region (L2-D19), then re-reads the canvas.
    - A drag on the ground pans and sets `panned`.
    - Play steps every 2.5 s through a delayed `ReplayTick` until the last step or Pause.
    - Region meta: `part of · 2 pieces`, `follows from <source, clipped to 24 chars> · 1 piece`, `asked <day>` when empty. Days come from `domain/Time.ts`: "Today", or the weekday and date, as the frames show "Mon 7".
  - `main.ts` passes `innerWidth`/`innerHeight` into the init, and subscribes to window `resize` → `Resized` (L2-D10).

- [ ] **Step 1: Write the failing tests** (Story and HtmlScene over the Task 4 fixture, moved into `testing.ts`):

```ts
test("the canvas draws the inquiry's regions nested, with the follows-from arrow", ...)   // 5 regions by name; the skew region shows the open note
test("the latest session's sheets are in ink, the others faded; picking Monday brings it forward", ...)
test("replay steps through Monday in place: no sheet is removed, later ones are ghosts", ...)
// count of [data-piece] constant across steps; caption shows the sentence for step 3
test("dragging a sheet writes its position relative to its region", ...)
// PressedPiece → Moved(+40,+10) at scale 0.5 → Released: MovePiece args position = old + {80, 20}
test("Fit fits the world to the viewport; zoom stays within 0.2 and 1.5", ...)
```

- [ ] **Step 2: Run them to see them fail.** Run: `nix develop -c bun test packages/web/src/learn/Canvas.test.ts`. Expected: FAIL.
- [ ] **Step 3: Implement.** The sheets and the ground get `touch-action: none` for pointer capture on touch (Effect UI `PointerDownOptions` note). The world element carries `transition: transform var(--motion-slow)`, except while dragging.
- [ ] **Step 4: Run.** Run: `nix develop -c bun test packages/web && nix develop -c bun run typecheck`. Expected: PASS.
- [ ] **Step 5: Commit.** `git commit -m "web: the inquiry canvas: nested areas, the session lens and replay in place, pan, zoom and drag (1A, 2A, L2-D10, D11, D19, D22)"`

---

### Task 9: The inquiry screen with its outline (5A)

**Files:**
- Create: `packages/web/src/learn/Outline.ts`, `packages/web/src/learn/Outline.test.ts`
- Modify: `packages/web/src/learn/{Learn,Model,Start,testing}.ts`, `Learn.test.ts`
- Delete: `packages/web/src/learn/Home.ts`

**Interfaces:**
- Consumes: `ReadHome`, `ReadCanvas`, `AddQuestion`, `Relate`, `Propose`, `Accept`, `Dismiss`, `canvasPane`.
- Produces:
  - `Place = Literals(["Inquiry","Start","Session","Log"])`. `Inquiry` opens as L2-D21 says.
  - `Model.selected: NullOr(String)`, the question chosen in the outline, which a session starts on (default: the root).
  - `Model.adding` holds the question being added under: `{under: NullOr(String), relation}`, or null.
  - `Outline.ts`: `outline(h, model, home, canvas): Html` is the `list` column, 300 px wide. Its sections are in this order, with this copy:
    - The bar: "Learn" and "+ Question". With a question selected, the add form offers "part of" / "follows from" the selected one; with none, it makes a new inquiry.
    - "Questions": every top question as a row (glyph `q`, text, "N sub-questions · M sessions"). The open inquiry's tree is indented under its root: 18 px per depth, sub-line "part of", "follows from <source>", "· related to <other>", "asked today" for proposed or empty ones, and its piece count on the right. A click selects the question and pans the canvas to it (`FocusedQuestion`). A row's "Related to…" select writes `Relate`.
    - "Next": the pending proposal (glyph `spark`) with "Start a session on it" and "Not now", then "Suggest tomorrow's session" (L2-D17).
    - "Plan": the inquiry's unended sessions, "Continue the session started <caption>". The section is hidden when there are none.
    - "Resources" with its count, folded by default; "I read / watched something".
    - "Understandings": glyph `quote`, the clipped text, and "N solid · N fuzzy · N corrected" with the day.
    - The foot: "Start a session" (primary, full width).
  - Phone (5A phone frame): the top bar "Learn" and "+ Question". Below it, a canvas card ("Canvas", "Open", and the world at the fit scale for a 358×200 box), then the outline's rows. "Open" shows the canvas full screen with a back button.

- [ ] **Step 1: Write the failing tests.**

```ts
test("the outline lists the question tree in order with its relations", ...)       // rows' text order and sub-lines from the fixture
test("choosing a question pans the canvas to its area", ...)                        // FocusedQuestion → model.cam centred on that region's rect
test("+ Question under a selected question adds it part of that question", ...)     // AddQuestion args {text, under:{question, relation:"part of"}}
test("the proposal sits under Next; Start a session on it goes to Start", ...)
test("Start a session starts on the selected question", ...)
```

- [ ] **Step 2: Run them to see them fail.** Run: `nix develop -c bun test packages/web/src/learn/Outline.test.ts`. Expected: FAIL.
- [ ] **Step 3: Implement.** The desk grid is `56px 300px minmax(0,1fr)`, with the `irail` holding only the brand and Learn: the Desk's other places live on the Desk page. On the phone it is one column, as `S.desk` stacks.
- [ ] **Step 4: Run.** Run: `nix develop -c bun test packages/web && nix develop -c bun run typecheck`. Expected: PASS.
- [ ] **Step 5: Commit.** `git commit -m "web: the inquiry screen: the outline column with the question tree, next, plan, resources and understandings (5A, L2-D17, D21)"`

---

### Task 10: The session screen: side talk, chips, and the end editor (3A)

**Files:**
- Modify: `packages/web/src/learn/{Session,End,Learn,Model,testing}.ts`, `Learn.test.ts`

**Interfaces:**
- Consumes: `Say`, `Stop`, `EndSession`, `ReadSession`, `ReadCanvas`, `canvasPane`, `sentenceAt`.
- Produces:
  - `Session.ts`: `sessionView(h, model)` is the 3A frame.
    - The bar: back, the root's text, "Session N · today 18:28 · 24 min", "Outline" (quiet) and "End session".
    - The canvas on the left: `canvasPane` with `viewport: "session"`, this session's pieces `new`, the live ones `arriving` with "drawing…" in the head line.
    - On the right, a 460 px talk column: the turns ("You" / "Tutor", and "Tutor · writing" while streaming). Each anchored piece is a `pref` chip ("Diagram · <question>") spliced into the text at its offset; a live one is dashed, with "· placing". The foot holds "Ask, or say what you think…", with Send, or Stop while streaming.
    - Behaviour:
      - A `Piece` event appends to `live` (or replaces by id) and pans to the piece unless `panned` (3A notes).
      - Clicking a chip sends `FocusedPiece`.
      - Clicking a sheet highlights the turn that made it (`aria-current` on that turn).
      - "Outline" lays the outline column over the canvas's left edge, and its close button hides it.
      - `Done` and `Failed` re-read the session and the canvas. A failed or stopped turn's live pieces are dropped.
  - `End.ts`: `endEditor(h, model)` replaces the talk column when ending:
    - "Your understanding · session N", and "In your own words. Mark what is solid, fuzzy, or corrected.";
    - the textarea;
    - the marks as underlined quotes, with the keys Solid / Fuzzy / Corrected;
    - the checkbox "The tutor may read this next session" (`shared`);
    - the foot: "Added today: N pieces, M sub-questions", "Back to the talk", "Save understanding", and "Leave it empty" (quiet). The canvas stays on the left with the session's pieces in ink.
  - Phone (3A phone frame): the top bar (back, title, "End"), the canvas 300 px high, and the talk as a sheet below it.

- [ ] **Step 1: Write the failing tests.**

```ts
test("a reply streams into the talk column and a chip appears where the piece was placed", ...)
// Text "Picture a grid. " → Piece{offset 16} → Text "Now…": the tutor turn's children are text, chip, text; the sheet is arriving
test("the canvas pans to an arriving piece unless the owner panned during the turn", ...)
test("a failed turn's live pieces leave the canvas", ...)
test("Stop sends Stop and shows Stopped with Send again", ...)
test("ending turns the talk column into the understanding editor; the tutor checkbox sends shared", ...)
test("a failed end keeps the drafts", ...)          // slice 1's test, on the new editor
```

- [ ] **Step 2: Run them to see them fail.** Run: `nix develop -c bun test packages/web/src/learn`. Expected: FAIL.
- [ ] **Step 3: Implement.**
- [ ] **Step 4: Run.** Run: `nix develop -c bun test packages/web && nix develop -c bun run typecheck`. Expected: PASS.
- [ ] **Step 5: Commit.** `git commit -m "web: the session screen: the reply streams beside the canvas, chips at the sentence, the end editor in the talk column (3A, L2-D18)"`

---

### Task 11: Demo data, the screens against the frames, packaging

**Files:**
- Create: `scripts/learn-demo.ts`
- Modify: `README.md` (the Learning section: the canvas, and what Claude sees now), `bun.nix` only if `bun.lock` changed, `docs/learn-rulings.md`

- [ ] **Step 1: Write `scripts/learn-demo.ts <dir>`** (L2-D23). It refuses a `<dir>` that exists and is not empty, and it refuses any path under `~/.local/share/kb` or `~/.config/kb`. Through `Store`, it writes build.py's inquiry: the five questions with their relations, two sessions (Mon 7 and today, both ended but the latest), the seven pieces as trees, and transcripts whose tutor turns anchor them. Run: `nix develop -c bun run scripts/learn-demo.ts "$(mktemp -d)/kb"`. Expected: the path is printed, and `KB_DATA=<path> nix develop -c bun packages/cli/src/main.ts ls Question` lists the five questions.
- [ ] **Step 2: The screens against the frames.** Start `KB_DATA=<demo> PORT=5199 nix develop -c bun packages/learn/server/main.ts` in the background. The local-model URL stays the default, and nothing calls it. Then:

```bash
for size in 1440,900 390,844; do
  nx -p chromium chromium --headless=new --disable-gpu --window-size=$size \
    --screenshot="$SCRATCH/learn-$size.png" http://127.0.0.1:5199/
done
```

  Compare by eye with frames 1A, 2A and 5A (`kb-learn.html`, desktop and phone), and with 4A at 100%. Drive the page by CDP from a scratch Bun script, never committed (`--remote-debugging-port`, `Runtime.evaluate` clicks). Without a model there is no live turn, so check the session screen on the demo's latest session, with its saved transcript and chips, then open the end editor. Screenshot each at both sizes. In the same script, assert that no `[data-piece]` has `scrollHeight > clientHeight + 1` (Task 2's `measure` is generous) and that no two regions overlap. Stop the server and Chromium. Write every deviation from the frames into the PR body.
- [ ] **Step 3: Optional, one real session on synthetic content**, as P1 and P3 of slice 1: a temporary data dir from the demo script, a scripted RPC driver, and the owner's `claude`. One question about FHE, one turn asking for a picture. It passes when the tutor's `piece_place` tree passes `checkTree` and a piece is saved. Afterwards, check that nothing new landed under `~/.claude/projects` (only `find -newer`, read-only). Skip it on the metered link if a pull would be needed, and say so.
- [ ] **Step 4: Run the whole suite, the vectors and the build.** Run: `nix develop -c bun test && nix develop -c bun run typecheck && nix develop -c bun run vectors && git diff --exit-code spec/vectors && nix build .#kb .#kb-web .#kb-learn`. Expected: PASS, the counts printed, no vector diff, and three builds.
- [ ] **Step 5: Commit.** `git commit -m "learn: demo data for the canvas; README: the canvas and what the tutor sees"`

---

## Self-review

- **Spec coverage:**
  - §2 "Inquiry merges into Question": Task 1.
  - "Board becomes the Canvas, with lineage": Tasks 3, 4 and 8.
  - "Graph regions, AI places within, owner's drag wins": Tasks 4, 5 and 8 (L2-D9, D19).
  - "Nothing pops in and out, fade, highlight, replay": Tasks 4 and 8.
  - "Streamed chat replies": Tasks 6 and 10.
  - §3 the model: Tasks 1, 3 and 5, with corrections 1, 2 and 5.
  - §4 levels 1 and 2: Tasks 2 and 7.
  - §5 non-goals: kept out (Global Constraints).
  - §7 left to the builder:
    - the canvas engine: L2-D10;
    - the auto-layouts: L2-D8, D9;
    - the schema details: Task 2;
    - the streaming transport: L2-D12;
    - the migration: L2-D1.
  - Picks: 1A (Tasks 4, 8), 2A (Tasks 4, 8), 3A (Task 10), 4A (Task 7), 5A (Task 9).
- **Types:** these are each defined once and used under those names:
  - `Tree`, `PieceDraft`, `PieceRow`, `CanvasView`, `QuestionNode`, `World`, `PieceState`, `Lens`, `Cam` (Tasks 2, 3, 3, 3, 1, 4, 4, 4, 4);
  - the tool names `piece_place`, `piece_revise`, `question_propose`, `kb_lookup`;
  - the RPCs `AddQuestion`, `Relate`, `Canvas`, `MovePiece`, `Stop`.
- **Proportion:** the plan is about six times the spec's length. The spec is short, and the plan also carries the mockup's frames, slice 1's rewrite and 23 calls. Code blocks are limited to test lists and the one piece of exact copy, the system prompt.
