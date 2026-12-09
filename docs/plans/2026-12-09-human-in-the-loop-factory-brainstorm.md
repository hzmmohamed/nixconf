# A human-in-the-loop software factory: brainstorm (2026-12-09)

Notes from a long voice brainstorm, plus reflections on it. Follows on from
`2026-11-28-software-factory-research.md` (the landscape, Fractal, gates) and
applies mostly to routelab, but also to Cellmates and the personal apps.
Nothing here is decided; it is raw material for a later design.

## 1. What was said (cleaned up)

**Status quo in routelab.** Merging deploys: merge to `staging` deploys staging,
merge to `main` deploys production. Staging exists partly because looking at
changes locally is no longer interesting, and partly because it is a shareable
link for colleagues ("this is what the UI will look like"). No per-PR preview
environments: the stack is mostly serverless but sits on RDS (Neon branching
would change that).

**The loop today.** Open a T3 thread, ramble the feature (technical and
non-technical constraints, style, tools), let it go. What comes back is
hit-or-miss: sometimes a PR, sometimes just code on a branch. The PR mostly is
not read. It is merged to staging and tried there. Being a solo developer at
this pace means no longer reading code, and drifting away from the directory
structure.

**What PRs were for.** Communicating a change and collecting feedback, on the
code or through a preview. For a solo developer whose own agent wrote the
change, neither audience exists: the PR is a formality before trying it.

**What T3 does not understand.**
- *Settled* means "the linked PR merged". It does not know that merged to
  `staging` is not merged to `main`, or what the branches mean.
- The project's architecture: it does not know or care what the modules,
  components, queries or aggregates are.
- A thread is one agent session, not a piece of work across its life.

**Kinds of work.** Most threads are one or more of:
1. Features (e.g. "export all data": backend job + UI).
2. Bug fixes.
3. Improvements to existing features, mostly UI, often hill-climbing ("the
   header is crowded: investigate options").
4. Performance improvements.

Features and bugs come from the developer or are reported by users and
colleagues.

**The wish.**
- *Intake inside the app*: users annotate, talk, request; the request lands in a
  tray, saved locally or tied to their account (with consent), and they are
  notified when it ships.
- *Shaping*: requests are refined (AI-assisted), related to previous work,
  discussed, approved.
- *A thread as the whole life of a request*, from idea to production, carrying
  artifacts specific to its kind. A UI change shows the component in context
  across the app and the agent's variants, rendered, to choose between.
- *Typed tools, not skills*: today the mockup flow is a skill that nudges the
  model into writing an HTML page, rendering it in chat and asking a question;
  three overlapping mechanisms. It should be a structured output the system
  understands ("register a variant").
- *A team dashboard*: non-technical colleagues see what is being built, read
  transcripts and variant explanations, see tags (UI-only, touches backend,
  touches export).
- *A pipeline that knows what a change touches* and what that implies for CI
  and deploy.
- *Deterministic workflows*: the model follows structured workflows per kind of
  work and returns structured outputs the app renders.
- Picture: a crossover of the Claude web console, the Vercel deployment
  dashboard and preview environments, built on Effect (Alchemy's domain
  package came up as a reference for scalable DDD, though aggregate-based
  where routelab uses a single event log).

## 2. Reflections

### 2.1 The unit is the work item, not the thread

A thread is a *session*; what the user is describing is a *work item* (a
request) that lives for days and passes through stages, with many sessions
attached: a shaping chat, an implementation child, a review child, a fix-up.
Every product in the research report that works has this split: Fractal's
missions vs. workers, Beads' issues vs. agent runs, Claude Projects' items vs.
sessions. T3 already has the pieces (issue tools, PR linking, child threads);
what is missing is the work item as the primary object and threads hanging
off it.

### 2.2 "Settled" is a position in the pipeline, not an event

With merge = deploy, *the environment is the state*: a change is "on staging"
or "in production", and those are different states with different
audiences. A work item's lifecycle is then something like:

```
reported → shaped → approved → building → verified → on staging
        → accepted → in production → reporter notified
```

T3's "PR merged ⇒ done" collapses four of these into one. The fix is not a
smarter merge check; it is letting the project declare its pipeline (branch →
environment → state) so the tool can read where a change actually is. The same
shape as `just affects` / `just status` in this repo: "which hosts does this
touch, and are they current?" is exactly "which apps does this touch, and is it
in production yet?".

### 2.3 The PR is vestigial for a solo dev; the running thing is the review

What gets reviewed is behaviour on staging, not the diff. Two consequences:

- **Staging is a single, serial review lane.** Two work items on staging at
  once blur each other, and colleagues see a mix. Per-item preview
  environments are the real unlock, and the database is the only blocker
  (RDS). Options, cheapest first: feature flags per work item on the shared
  staging (merge ≠ release, and colleagues can toggle the item they were sent);
  Neon branches for previews only, RDS kept for staging/prod; full per-item
  stacks.
- **Feature flags change what "merge" means.** If merged code is dark until a
  flag flips, the review gate moves from merge to flag-flip, and the
  staging/main distinction matters less. Worth deciding before building any
  pipeline tooling around branches.

### 2.4 Evidence should be typed by the kind of work

The cost of a human decision is mostly the cost of *trying the thing*. Each
kind of work has a natural piece of evidence that makes trying cheap:

| Kind | Evidence the factory should produce | Gate |
|---|---|---|
| UI improvement | Variants rendered in context (all usages), screenshots per viewport, a recommended pick | Human picks a variant |
| Feature | Preview link or staging flag, a demo script/recording, API/schema diff, sample output (e.g. an export file) | Tests + human accepts on preview |
| Bug | Reproduction before, passing after (test or recorded replay) | Repro test goes red → green |
| Performance | Numbers before/after on the same benchmark | Threshold met |

This is the research report's "gates decide done" made concrete per category,
and it is what the user meant by structured outputs the app can render. The
mockup skill is an ad-hoc version of the first row; turned into a typed tool
(`register_variant`, `submit_evidence`), the dashboard can render and compare
evidence without parsing HTML.

### 2.5 Deterministic workflows: the system is deterministic, the model fills nodes

The idea the user half-remembers is well established; the consistent finding is
that the *model* cannot be made deterministic, so the surrounding workflow is.
Each kind of work gets a fixed state machine (the table above), and the LLM only
fills the nodes with schema-validated output. Likely sources for "where did I
see this":

- Stripe Minions: deterministic "blueprint" nodes interleaved with agentic ones
  (in the research report, §1).
- *Blueprint First, Model Second* (arXiv 2508.02721): deterministic LLM
  workflows for procedurally strict settings.
- *FlowAgent* (arXiv 2502.14345): compliance vs. flexibility in workflow agents,
  the most likely match for the "compliance in a general sense" memory.
- Stack Overflow blog, *Make your AI agents boring: the determinism layer*
  (2026-10-07); n8n, *Deterministic AI*.
- Fractal's missions + gates and StrongDM Attractor's DOT graphs are the same
  shape applied to software.

### 2.6 The factory needs a model of the codebase, and Effect makes one cheap

"T3 does not know the architecture" is the gap the user felt when drifting away
from the directory structure. Two uses for a codebase model:

- **For the pipeline**: which apps/packages a work item touches → which gates,
  which previews, which deploys, which colleagues to show. routelab's turbo
  affected-graph already answers most of this; it just is not surfaced.
- **For the human**: a level between "the code" and "the feature", the user's
  modules, components, queries and event types, where they can stay engaged
  without reading diffs. A work item card that says "touches: `export` events,
  `ExportJob` service, header component (6 usages)" is architecture awareness
  without reading code.

Effect helps here more than any code graph would: `Schema`s, services, layers
and Effect UI components are values the tooling can introspect and, for UI,
*render* in isolation (the "render the header in all its contexts" wish). The
research report found generic code graphs a token economy, not a quality lever;
a model built from the project's own typed structure is a different thing,
because it is the vocabulary the human thinks in.

### 2.7 Event sourcing makes in-app reports reproducible

The in-app feedback idea gets much stronger in routelab specifically: with a
single event log, a report can carry *where in the log* the user was (stream,
position, app version, route, screenshot). A bug report then comes with a
replayable state, and the agent's first gate is "reproduce from these events".
Privacy needs care (consent, scrubbing, which events leave the device), but
this is the one idea here no hosted factory can offer, because it depends on
the app's architecture.

### 2.8 One work item, three audiences

The same object rendered three ways: for **colleagues** (what, status, try-it
link, variants, plain-language explanation); for **the developer** (only
decisions waiting: pick a variant, accept on preview, approve a spec); for
**agents** (spec, constraints, gates, touched modules). "Claude console ×
Vercel dashboard" is roughly that: transcripts and decisions on one side,
environments and deploys on the other.

### 2.9 Where human time actually goes

Not in writing code. In (1) shaping the request, (2) trying the result, (3)
deciding. The factory should make (1) conversational and reusable (relate to
past items), (2) nearly free (previews, rendered evidence), and (3) batched (a
morning queue of decisions). Unattended overnight runs (stage 1 of the
research report) only pay off once (2) is cheap; otherwise the morning is spent
trying ten branches by hand.

### 2.10 Dogfood the domain

A work item is naturally an event stream: `Reported`, `Shaped`,
`VariantRegistered`, `GatePassed`, `DeployedTo(staging)`, `Accepted`,
`Released`, `ReporterNotified`. That is routelab's own architecture. Building
the tracker as a small event-sourced Effect app (rather than on GitLab issues)
would let the dashboard, the agents and the in-app widget all read and write the
same log, and the "pipeline position" in §2.2 becomes a projection.

## 3. Mapping onto what exists

- **T3 Code** now has issue tools (`create_issue`, `link_issue`,
  `list_issues`), PR tools, child threads, scheduled tasks and `html_render`.
  A thin version of §2.1 is possible today: one issue per work item, threads
  linked to it, the issue body as the state.
- **Research report stage 1** (queue file, overnight coordinator, gates, morning
  report) is the "building → verified" segment of §2.2. Adding typed evidence
  (§2.4) to its morning report is a small step.
- **routelab** is on GitLab, so hosted factories that need GitHub are out (see
  the report); the work-item log would live in routelab's own infrastructure or
  on butternut.
- **Local patches to T3** are already collected in
  `2026-12-03-t3code-upstream-ideas.md`; "pipeline-aware settled" (§2.2) and
  "typed variant tool" (§2.4) belong there.

## 4. Possible first steps (smallest first)

1. Declare routelab's pipeline in a file (branch → environment → URL) and teach
   the morning report / a T3 patch to say "on staging" vs. "in production"
   instead of "merged".
2. Turn the mockup skill into a typed tool: `register_variant {component,
   name, html|story, rationale, recommended}`, rendered as one comparison card.
3. Per-kind templates for the overnight queue (UI / feature / bug / perf), each
   with its evidence and gates from §2.4.
4. Decide feature flags vs. preview environments (§2.3) before any of the above
   grows around branches.
5. Prototype the in-app feedback widget in routelab's dashboard, capturing
   route, version and event-log position, writing to a local tray.

## 5. Open questions

- Feature flags per work item, or Neon-backed previews, or both?
- Does the work-item log belong inside routelab (a product feature: users see
  their requests' status) or beside it (a developer tool for all projects,
  Cellmates and the personal apps included)?
- What can a colleague *do* on the dashboard: watch, comment, pick variants,
  approve?
- Consent model for in-app reports that carry event-log context.
- How much of this is a T3 patch vs. a separate app that drives T3 through its
  MCP tools?
