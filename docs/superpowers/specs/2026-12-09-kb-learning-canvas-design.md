# kb learning, round 2: the inquiry canvas (design, 2026-12-09)

Follows `2026-12-09-kb-learning-design.md` (slice 1, built as kb PR #5). The
owner tried slice 1's workflow and found the direction right but the UI crude:
replies not streamed, a board whose steps pop boxes in and out, little care for
layout. This round reshapes two concepts and redesigns the screens, mockups
first. "Owner said" marks their decisions.

## 1. Intent

Owner said: the board becomes a **canvas for the whole inquiry**, a mural that
unfolds as the inquiry does, across sessions. A session is one continuous
sitting; an inquiry spans several sessions. The canvas is a spatial
representation of an inquiry: "FHE itself", "why ReLU breaks", "lattices" are
areas of one space, not separate diagrams. What goes on it is open: text, a
diagram, an animation, an interactive piece. The AI works with a **design
system** of components at several levels of sophistication, returning
structured output (component trees) that kb checks against it; interactive or
stateful pieces may be code, which must be verified. The owner can draw on it
(tablet, phone) or add photos of paper notes. Pieces keep their lineage (which
session made them). Structured things stay as lists outside the canvas:
resources, the learning plan, what to read or watch next. Not a canvas for
everything.

## 2. Decided (owner, 2026-12-09)

- **Inquiry merges into Question.** Questions are a flat set related by links;
  an "inquiry" is a question with sub-questions, a view, not a type.
- **The Board becomes the inquiry's Canvas**, spanning sessions, with lineage.
- **Layout: graph regions, AI places within.** Each question is a region with
  its sub-questions nested inside; the AI places a new piece in the region of
  the question it explains; the owner drags anything anywhere and the owner's
  position wins.
- **Nothing pops in and out:** the whole canvas stays visible and pannable;
  older pieces fade, a session's additions can be highlighted or replayed.
- **Streamed chat replies.**
- **Approach C:** a mockup round first (canvas, session screen with streaming,
  the first two component levels), then a thin build of exactly that. Code
  pieces, ink and photos come in later rounds.

## 3. Model changes (Claude's proposal)

- **Question** (the existing `TYPE_QUESTION`) gains relations: *part of*
  (sub-question), *follows from* (asked because of another), *related*. The
  Inquiry class and its install go.
- **Canvas**: one per top question (`canvas of` → Question). Shareable, as the
  Board was.
- **Piece**: its own object on a canvas, so edits merge per piece and each can
  be linked and searched. Properties: content, kind, position and size (only
  when the owner moved it; otherwise derived from the region), faded. Links:
  *on* Canvas, *about* Question, *from* Session. Levels follow slice 1: a piece
  is shareable like the Board; a piece the owner draws or writes is private by
  default (it holds their own thinking).
- **Content kinds**: *tree* (component JSON, this round); *code* (sandboxed,
  later); *ink* and *image* (later; image needs a file store kb lacks).
- Session, Understanding and the per-session sharing rule stay as built.

## 4. The component system (Claude's proposal)

One vocabulary, Effect Schemas, rendered by Effect UI with the pleat kit, in
levels:

1. **Primitives**: text, heading, formula, box, arrow, label, group, image ref.
2. **Composites**: diagram (boxes + arrows with auto-layout), sequence (steps
   shown together, current one emphasised, never hidden), comparison, timeline,
   annotated figure, key-idea card.
3. **Widgets with parameters** (later round): a few interactive pieces driven by
   sliders or drag handles, e.g. a two-link arm, a vector field.

The AI returns trees; kb validates them against the schemas and returns the
validation error to the model on failure. This round mocks levels 1 and 2.

## 5. Non-goals (this round)

Code pieces and their sandbox; ink; photos (and the file store); level-3
widgets; recall; the phone layout beyond keeping the Desk's stacking possible.

## 6. Mockup round: what it decides

A review page `design/kb-learn/kb-learn.html` (ui-mockups skill, kb kit
`design/_kit/kb.css`) covering: the inquiry canvas (regions, nesting, fading,
lineage highlight, panning, where the lists live beside it); the session screen
(streamed chat beside the canvas, how a new piece arrives and is placed); the
look of level-1 and level-2 components; how sub-questions and the question
graph read. After the owner picks, `decision.md`, then the build plan.

## 7. Left to the builder

Canvas engine (SVG vs a canvas library), auto-layout algorithm for regions and
diagrams, piece schema details, streaming transport (SSE vs the existing RPC
stream), migration of slice 1 data (Inquiry objects become Questions; Boards
become Pieces), still before any real use.
