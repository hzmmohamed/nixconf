# Trellis: software that understands its own making (vision, 2026-12-09)

Status: vision, no code. Written as the design pass after
`2026-12-09-human-in-the-loop-factory-brainstorm.md` (§1 there is the owner's own words and
the primary input) and `2026-11-28-software-factory-research.md` (the landscape). The brief was
to drop inherited concepts and bias, imagine the thing from first principles, then make it
concrete enough to build. Where this doc disagrees with the brainstorm's §2 it says so.

How claims are marked: **[repo]** read in `routelab-monorepo` (branch `feat/observability-phase-1`,
HEAD `9c70bbf07`) or in this repo; **[t3]** read in the T3 Code source at
`~/experiments/t3code` (HEAD `b3803e53f3`); **[doc]** a web page, cited; **[A]** my judgement.
Nothing in routelab or T3 was built, run or changed.

Concept frames (the owner's morning, a change page, the team page, the in-app report sheet),
drawn with the generated system tokens: `design/factory-vision/index.html`.

Outline:

0. The idea in one paragraph, and the name
1. What was questioned, and what survived
2. The primitives: Want, Change, Audience, Evidence, Verdict, Trace, the System Map
3. The lifecycle, per kind of work
4. Effect-native: what Trellis reads from the application, and what that buys
5. The experience: six walkthroughs (developer, colleagues, end users, agents)
6. Architecture: what runs where, storage, agents, git and CI, extend T3 or not
7. Wild ideas (labelled)
8. The smallest slice: a weekend or two
9. Risks, hype, open questions

---

## 0. The idea, and the name

Software has a life: someone wants it different, the want is shaped into a change, the change
is built, witnessed, judged, released to wider and wider audiences, and then it either earns
its place or raises the next want. Today that life is spread across a chat tool (T3 threads),
a forge (GitLab issues, merge requests, pipelines), a cloud console (Alchemy stages, RDS,
CloudFront), a phone's screenshot folder, and the owner's memory, and none of those knows what
the application *is*: its events, commands, projections, screens, components and resources.
**Trellis** is one system that holds the whole life of every change and knows the application
from the inside, because it reads the application's own Effect declarations. Wants are
located on a map of the application rather than typed into a ticket; changes carry typed
evidence rendered from the application's real components and scenario data instead of a diff;
"done" is the audience a change has reached, not a merged pull request; and after release the
application reports back, through its own event log, whether the change did what it was for.
The deterministic structure is Trellis's; the model fills the nodes, like a plant on a trellis.

The name: a trellis is the fixed frame a growing thing climbs. The frame (workflows, gates,
schemas) is deterministic; what grows on it (the model's work) is not. It also sits with the
plant names of this repo's hosts and apps. No collision in nixconf, routelab or T3 [repo][t3].

---

## 1. What was questioned, and what survived

The brief asked to question every inherited concept. The test for each: *what job does it do
for a solo developer whose agents write the code and whose colleagues judge behaviour, not
text?* Keep the job, drop the artifact where the artifact was only a human-paced carrier.

| Inherited concept | The job it actually does | Verdict |
|---|---|---|
| **Issue / ticket** | Record a want: who, what, why, where in the product | Keep the *want*; drop the ticket's board, columns and status churn (they are projections). The owner's 2026-11-29 decision "inbox = GitLab issues, through agents" [repo] is compatible as a *mirror* for the manager's existing access, not as the source (§9 Q1) |
| **Thread** | One agent session with a transcript | Keep as a **trace** attached to a change or a want; never the unit of work. The brainstorm's §2.1 holds |
| **Branch** | Isolate a change in progress so it can be evaluated before adoption | Keep git branches as the storage mechanism, hide the name. A change owns its branch the way a thread owns its worktree in T3 today |
| **Pull / merge request** | A request to adopt a change, with a diff, a conversation and CI results | The diff and the conversation have no audience here; the CI run and the adoption gate do. Replace with **a change carrying evidence, awaiting a verdict**. The GitLab MR survives as plumbing because protected `main` and the pipeline need it [repo] |
| **Review** | Find defects in text | Split in three: machine gates (types, tests, scenarios, plan diff), agent passes, and a human judging *behaviour*. No human reads the diff unless they ask to |
| **Environment** | A running copy of the system somebody can experience | Generalise to a **stage**: the cheapest thing on which this change can be witnessed. For a UI change that is a render; for a bug, a replay; for a feature, a preview or a flag; for infra, a plan. Full environments are the expensive end of a range, not the only option |
| **Deploy** | Move built code to an environment | Generalise to **reaching an audience**. Staging is "the team can see it"; production is "the field can see it"; an OTA at 10 % is "a tenth of the field"; a flag flip for one organisation is an audience too. One primitive covers deploys, flags and rollouts |
| **Repository** | The store of source history and the thing the developer navigates | Keep git as history. Replace the *navigation* with the **system map**: events, commands, projections, screens, components, resources, glossary terms, derived from the code. The owner's "drifting away from the directory structure" is cured by never needing it |
| **CI** | Run checks on a commit | Keep, as the executor of machine gates. Trellis decides *which* gates (from the touch map) and reads the results as data |
| **Release notes / updates** | Tell people what changed | Derived from changes that reached an audience, never hand-written per change (the delivery-loop design's anti-goal [repo]) |

What did not survive from the brainstorm's §2: "the work item" as a generic tracker object
(§2.1) is replaced by two objects, a Want and a Change, because intake and building have
different authors, lifetimes and audiences; "settled is a position in the pipeline" (§2.2)
becomes the audience model, which also absorbs flags and rollouts; "evidence typed by kind"
(§2.4) survives whole and becomes the centre of the design; "the factory needs a model of the
codebase" (§2.6) survives but is sharpened: the model is not a code graph, it is the
application's own declarations, and the research report's warning about code graphs [doc]
does not apply to it because nothing is inferred from text.

---

## 2. The primitives

Seven nouns. Everything else (boards, queues, reports, notifications, the weekly update) is a
projection over them.

### 2.1 Want

Something somebody wants different. Raised by the owner (voice, from the phone), a colleague
(the team page), a field researcher (inside Observer), an end user of the dashboard, an agent
that noticed something while doing other work, or the system itself (an alarm, a dead-letter
queue, a failed restore drill, a hypothesis that did not come true, see §7).

A want carries **who**, **what** (free text, a recording, a screenshot), **why** when known,
and a **location** on the system map: a screen, a component, an event type, a command, a
projection, a resource, a glossary term. Location is what makes a want more than a ticket:
it is how wants are related to each other and to past changes without anyone tagging them,
and how a bug report becomes reproducible (§4.5). An in-app want also carries **context**
captured by the SDK: app version, route, machine state, the local store's head event ids.

Wants are shaped, not edited: `Raised → Located → Shaped → (Merged into another | Parked |
Declined | Taken up)`. Shaping is a conversation (the owner's "ramble the feature" stays);
its *output* is structured: a title, a kind, a one-paragraph spec, acceptance in plain words,
constraints, and a **hypothesis**: what should be different afterwards, in terms the event log
can answer ("TESS stops asking for CSVs by email" is not answerable; "at least one
`ProjectExportRequested` a week from TESS's organisation" is).

### 2.2 Change

The response to one or more wants. A change has a **kind** (UI improvement, feature, bug,
performance, infrastructure, content, chore), a **shape** (spec, constraints, gates, as
produced by shaping), a **touch map** (which map nodes it alters, computed from the diff, §4.2),
**workings** (its branch, worktree, commits, MR: plumbing, hidden by default), **traces**
(agent sessions), **evidence** (typed, §2.4), **verdicts** (§2.5), **reach** (the audiences it
has reached, with timestamps), and an **aftermath** (adoption, regressions, hypothesis
outcome, follow-up wants).

A change is small by construction: one kind, one touch map a reader can hold in their head.
"Export all data" is two or three changes (the backend job, the page, the recorded-export
act), related as a **bundle** that reaches audiences together when they must (release order,
§4.3) and separately when they can.

### 2.3 Audience

A set of people experiencing one version of the system, and the mechanism that puts a version
in front of them. For routelab today [repo]:

| Audience | Mechanism | Today's name |
|---|---|---|
| `developer` | a worktree, `alchemy dev` with floci, the emulator | local |
| `team` | the `staging` stage, deployed by every `main` pipeline | staging (decided 2026-11-29) |
| `team` for one change | a `pr-<n>` preview stage over staging's database server, or a frontend-only preview, or a flag on staging | previews (research §3.4) |
| `field` | the `prod` stage: CloudFront, Lambdas, RDS | production |
| `field`, phones | Observer OTA `production` branch with a rollout percentage; a new APK when native code changed | `observer-promote` |
| `field`, one organisation | a feature flag keyed by organisation (does not exist yet) | — |
| `self-hosters` | a `v*` tag and `release.json` in the public bucket | `release-publish` |

Reach is recorded as events (`ChangeReached { audience, mechanism, at, by }`), written by
the pipeline (a deploy records the commit range it shipped, as the delivery-loop design
already asks [repo]), by the OTA promote, and by flag flips. **"Settled" means: reached the
audience the change was shaped for, and everyone who raised a want it answers has been told.**
T3's "linked PR merged" [t3] is one event on the way, not the end.

### 2.4 Evidence

What makes judging cheap. Each kind of work has natural evidence, and each piece of evidence
is a typed value the system renders, never a paragraph the agent wrote:

| Evidence | Produced by | Rendered as |
|---|---|---|
| `Render` | the component, in every usage site, with scenario data, at phone/tablet/desktop widths, light and dark | a comparison strip; variants side by side (§5.2) |
| `Replay` | events from a want's context fed to an in-memory store, then the fold or the component | before: wrong, after: right; the event ids that prove it is the same situation |
| `Measurement` | a benchmark scenario, before and after, same world and seed | two numbers and a threshold |
| `ScenarioRun` | Maestro or Playwright over a `packages/scenarios` world | pass/fail per flow, screenshots, a video |
| `SchemaDiff` | the event registry, the command registry, the GraphQL export, REST bodies, before vs after | added/changed/removed, with the projections and clients each one touches |
| `Plan` | `alchemy plan` for the stage, as Alchemy's typed `PlannedResource` rows [repo] | create/update/replace/delete per resource; a replace or delete is red |
| `Sample` | an actual output: an export file, a GTFS feed, a PDF, an email | the file, with its size and row counts |
| `Checks` | the gate commands with exit codes and durations | green/red per gate |
| `Transcript` | a trace | folded, for the curious |

Agents produce evidence through **typed tools** (`register_variant`, `submit_evidence`,
`measure`), whose inputs are schemas the system validates and renders. This replaces the
mockup skill's "write HTML, render it, ask a question" trio with one call whose result is a
card (§6.4).

### 2.5 Verdict and gate

A gate is a decision that advances a change. **Machine gates** are commands with exit codes
and typed outputs (typecheck, unit and Postgres suites, scenario runs, schema diff policy,
plan policy, parity checks for projectors). **Human verdicts** are the few decisions only a
person can take: pick a variant, accept a feature on the team audience, approve a plan with a
replace, decide a shaped want is worth doing, release to the field. Only verdicts reach the
owner; they arrive as a queue (a morning's worth, answerable from the phone), each with its
evidence attached. A colleague's "try it" verdict is a verdict too, when the owner allows it
(§9 Q3).

Rules that keep verdicts cheap: a verdict never needs the diff; a verdict shows exactly one
piece of evidence per option; a verdict has a recommended option; a change with a failed
machine gate never asks for a verdict.

### 2.6 Trace

An agent session: today a T3 thread, with its worktree, transcript, tool calls and cost. A
change has many traces (shaping, building, a review pass, a fix-up, the release watch); a
want may have one (the shaping conversation). Traces are kept whole and linked; nothing in
Trellis is derived by re-reading transcripts. T3 stays the place where traces live and are
read (§6.4).

### 2.7 The system map

The vocabulary everything above is located in: a graph of the application's declared parts,
derived from code at every commit, never hand-maintained. For routelab the nodes are: event
types (from `routeLabEventsRegistry`, with group, description, payload schema, backlinks,
revisions [repo]); commands (from the command registry, with invariants); projections (the
projector catalog, their tables and which events feed them); screens (dashboard routes from
the generated route tree, Observer screens from the Expo router); components and their
**usage sites**; resources (the Alchemy stack's FQNs, by file); packages and apps (the
workspace graph turbo already has); glossary terms (`packages/glossary`, with their Arabic
and French [repo]); and machines (effect-machine definitions in Observer, with their states).
Edges: feeds, renders, uses, declares, explains.

Two uses. For the pipeline: a diff → the touched nodes → the gates that apply, the audiences
affected, the release order, the evidence to produce. For people: the level between "the
code" and "the feature" at which the owner stays engaged without reading diffs, and at which
colleagues can read a change at all ("touches: the Export page, the `ProjectExportRequested`
act, the export builder; new term: *recorded export*").

### 2.8 Type sketches

Illustrative, Effect 4 style as routelab writes it [repo]. Ids are content-addressed like
routelab's events, so a tool call repeated by a confused agent is a no-op.

```ts
import { Schema as S } from "effect"

export const MapNodeRef = S.Union([
  S.TaggedStruct("Event",      { tag: S.String }),              // "ProjectExportRequested"
  S.TaggedStruct("Command",    { name: S.String }),
  S.TaggedStruct("Projection", { name: S.String }),
  S.TaggedStruct("Screen",     { app: S.Literals(["dashboard", "observer"]), route: S.String }),
  S.TaggedStruct("Component",  { app: S.String, name: S.String, file: S.String }),
  S.TaggedStruct("Resource",   { fqn: S.String }),              // Alchemy FQN
  S.TaggedStruct("Package",    { name: S.String }),
  S.TaggedStruct("Term",       { id: S.String }),               // glossary TermId
  S.TaggedStruct("Machine",    { name: S.String, state: S.optional(S.String) }),
])

export const Kind = S.Literals(["ui", "feature", "bug", "perf", "infra", "content", "chore"])

export const Audience = S.Literals(["developer", "team", "field", "self-hosters"])
export const Reach = S.Struct({
  audience: Audience,
  mechanism: S.Literals(["stage", "preview", "flag", "ota", "apk", "tag"]),
  /** A preview's id, a flag's key, an OTA rollout percentage, an organisation. */
  scope: S.optional(S.String),
})

/** Context an in-app want carries; payloads only with consent (§4.5). */
export const AppContext = S.Struct({
  app: S.Literals(["dashboard", "observer"]),
  version: S.String,
  route: S.String,
  machines: S.Record(S.String, S.String),      // machine name → state
  headEvents: S.Array(S.Struct({ id: S.String, tag: S.String })),
  screenshot: S.optional(S.String),            // attachment id
})

export const Evidence = S.Union([
  S.TaggedStruct("Render", {
    component: MapNodeRef, variant: S.String, usages: S.Array(S.Struct({
      screen: S.String, width: S.Int, theme: S.Literals(["light", "dark"]), image: S.String,
    })), rationale: S.String, recommended: S.Boolean,
  }),
  S.TaggedStruct("Replay", { events: S.Array(S.String), before: S.String, after: S.String }),
  S.TaggedStruct("Measurement", { scenario: S.String, metric: S.String, before: S.Number, after: S.Number, threshold: S.Number }),
  S.TaggedStruct("SchemaDiff", { added: S.Array(S.String), changed: S.Array(S.String), removed: S.Array(S.String), affects: S.Array(MapNodeRef) }),
  S.TaggedStruct("Plan", { stage: S.String, rows: S.Array(S.Struct({ fqn: S.String, action: S.Literals(["create", "update", "replace", "delete", "noop"]) })) }),
  S.TaggedStruct("Sample", { name: S.String, attachment: S.String, bytes: S.Int, rows: S.optional(S.Int) }),
  S.TaggedStruct("Checks", { gates: S.Array(S.Struct({ name: S.String, exit: S.Int, ms: S.Int })) }),
])

/** Trellis's own log: entity-less, backlinks as in routelab's registry. */
// .add("WantRaised",      { payload: { by, text, context?: AppContext }, backlinks: {} })
// .add("WantLocated",     { payload: { at: MapNodeRef[] },                backlinks: { want: "WantRaised" } })
// .add("WantShaped",      { payload: { kind, spec, acceptance, hypothesis }, backlinks: { want: "WantRaised" } })
// .add("ChangeOpened",    { payload: { kind, title },                     backlinks: { wants: ["WantRaised"] } })
// .add("ChangeTouched",   { payload: { nodes: MapNodeRef[], commit },      backlinks: { change: "ChangeOpened" } })
// .add("EvidenceSubmitted",{ payload: Evidence,                           backlinks: { change: "ChangeOpened", trace?: "TraceStarted" } })
// .add("GatePassed" | "GateFailed", { payload: { gate, exit, ms },        backlinks: { change } })
// .add("VerdictGiven",    { payload: { question, answer, by },            backlinks: { change, evidence: ["EvidenceSubmitted"] } })
// .add("ChangeReached",   { payload: Reach,                               backlinks: { change } })
// .add("WanterTold",      { payload: { channel },                         backlinks: { want, reach: "ChangeReached" } })
// .add("HypothesisChecked",{ payload: { outcome: "held" | "failed" | "unknown", measure }, backlinks: { want: "WantShaped", reach } })
```

---

## 3. The lifecycle, per kind

One spine, and per kind a few extra nodes. The spine:

```
Want:   Raised → Located → Shaped ─┐
                                   ├─► Change: Opened → Working → Evidenced → Judged → Reaching(team) → Judged → Reaching(field) → Observed → Closed
Want:   Raised → Located → Shaped ─┘                                                          │
                                                                              Wanters told ◄──┘   Hypothesis checked ─► new Want?
```

The deterministic frame per kind, with the node the model fills in *italics* and the gate in
**bold**. The model never decides whether a node is done; the gate does (Fractal's rule,
ralph's backpressure [doc]).

| Kind | Extra nodes, in order | Natural evidence | Human verdicts |
|---|---|---|---|
| **UI improvement** | *propose 2–4 variants* → `register_variant` each → **renders exist for every usage site** → pick → *apply the pick* → **checks** | `Render` strip | pick a variant; accept on `team` |
| **Feature** | *shape* → **spec names map nodes that exist** → *build* → **checks** → `SchemaDiff` policy (**additive, or a release order exists**) → **preview or flag reaches `team`** → *demo script* → accept | `Sample`, `ScenarioRun`, `SchemaDiff`, a try-it link | approve the shape; accept on `team`; release to `field` |
| **Bug** | *locate from context* → `Replay` **reproduces (before: wrong)** → *fix* → **replay after: right** → **checks** → the fix's test kept or not (T3's keep bar [t3] is a good rule) | `Replay` | none until `team`, unless the replay cannot reproduce |
| **Performance** | *pick the benchmark scenario* → **`Measurement` before** → *change* → **after ≥ threshold on the same seed** → **checks** | `Measurement` | accept the trade-off when something else got slower |
| **Infrastructure** | *change the stack* → **`alchemy plan` has no replace/delete** (else a verdict) → **checks** → apply on `team` → **smoke** → apply on `field` | `Plan` | approve a replace/delete; release to `field` |
| **Content** (glossary, guide, updates) | *write* → **caps and coverage checks** (the glossary's coverage CLI, the announcements' length tests [repo]) | the rendered page | accept |

What the owner's four kinds (§1 of the brainstorm) gain: features and bugs stop being
"hit-or-miss, sometimes a PR, sometimes code on a branch", because the frame does not have a
node for "code on a branch"; the only way out of *build* is evidence plus gates. UI
hill-climbing becomes a loop of pick → apply → pick, each round a few minutes of the owner's
time on the phone.

After `field`: the change is **Observed** for a period its kind sets (two weeks for a
feature, a release cycle for Observer): adoption from the event log (the hypothesis), alarms
and error reports located on its touch map, wants raised against it. Then `Closed`, with the
aftermath written on it. A failed hypothesis raises a new want, by the system (§7).

---

## 4. Effect-native: what Trellis reads from the application, and what that buys

The claim to test: a tool that reads the application's own typed declarations can do things no
generic factory can, and the human vocabulary falls out of it for free. Everything below names
the routelab value it would read [repo].

### 4.1 Building the map

| Nodes | Source | How it is read |
|---|---|---|
| Events | `routeLabEventsRegistry` (`packages/events/src/events.ts`): `.add(tag, { group, description, payload, backlinks })`, `.revisePayload`, `.addBacklink`, `.deprecate` | Import the registry in a Node process and walk it: tags, groups, the description strings (already written for people), payload schemas as JSON Schema or an AST, backlink targets. Revisions give the event's history |
| Commands | the command registry in `packages/commands` (`CommandRegistry`, `PreconditionViolated`, invariants) | Same: import and walk |
| Projections | `packages/projections` (`declared-projectors.ts`, `catalog.ts`, the `Projector` declarations with their tables and `Freshness`) | Import and walk: which event tags each projector consumes, which tables it owns; parity files mark the ones with a check |
| Screens | `apps/dashboard/src/routeTree.gen.ts` (TanStack Router, generated); Observer's `app/` file routes | Parse the generated tree; list the Expo router files |
| Components and usages | the TypeScript program (`tsgo` is already the typechecker) | For each exported component in `components/`, its import sites and the screen each site belongs to. Cached per commit |
| Resources | `infra/stack/alchemy.run.ts` and `src/*.ts`; `scripts/render-plan.ts` renders a stage's resources offline | Run the offline render per stage: FQNs, types, the file that declares each |
| Terms | `packages/glossary` entries (`TermId`, localised labels, domains) | Import |
| Machines | effect-machine definitions in Observer (`connectivity.machine.ts`, `auth.machine.ts`, `tour.machine.ts`) | Import; states and transitions are values |
| Packages | the pnpm/turbo workspace graph | `turbo` already computes affected packages for CI (`ci/scripts/lib.sh`) |

Edges come from the same walk: an event *feeds* the projectors that consume it; a screen
*renders* the components it imports; a component *reads* the GraphQL documents it uses (the
dashboard has scripts that already check documents against the schema, `check:graphql`,
`check:unused-fields`); a resource *declares* the Lambda whose bundle includes a package; a
term *explains* the events and screens whose descriptions mention it.

The map is a derived artifact, rebuilt by a gate on every change, like `routeTree.gen.ts`.
Nothing is hand-maintained, so it cannot lie the way `CODEMAP.md` can go stale.

### 4.2 Touch maps from diffs

A diff touches files; the map knows which node each file region belongs to (the TS program
gives source positions for every `.add(` call, every component, every resource). A change's
**touch map** is the set of nodes its commits altered, and from it, deterministically:

- **Gates to run**: typecheck and tests for the affected packages (turbo's filter, as CI does
  today); `PROJECTOR_IT=1` suites when a projection is touched; the GraphQL export when a
  schema input is touched; a Maestro hermetic flow when an Observer screen is touched; a
  `Plan` when a resource is touched; parity when a projector with a parity file is touched.
- **Audiences affected**: Observer screens → the `field` phones, hence an OTA or an APK
  (native fingerprint changed or not, which the release workflow already computes); dashboard
  → CloudFront; a Lambda → the stage; a resource → an infra verdict.
- **Evidence to produce**: a component touched → a `Render` for every usage site; an event or
  command touched → a `SchemaDiff`; a resource → a `Plan`; a projection → a parity result.
- **Who to tell**: the glossary terms the touched nodes carry name the colleagues' vocabulary;
  a want located on a touched node is a want this change may answer.

The card a colleague reads ("touches: Export page, the *recorded export* act, the export
builder; no change to phones") is this set rendered with glossary labels. The brainstorm's
tags (UI-only, touches backend, touches export) are no longer tags; they are facts.

### 4.3 Release order as a computation

`docs/operations/release.md` rule 5 [repo] says, in prose: when a release changes events or
projections, phones must be able to read what the server writes; deploy the server first when
it only adds; when the Observer must change first, promote the OTA and wait. Trellis computes
this from the `SchemaDiff` and the map: an event the Observer *writes* with a changed payload →
the phones reach `field` first, and the server change waits until the OTA has reached the
rollout percentage the owner sets; an event only the server writes, additive → server first;
a removed field anyone still reads → red. The bundle (§2.2) reaches audiences in that order,
and the pipeline refuses to do it in another. Today this is a paragraph the owner remembers.

### 4.4 Rendering in context

The owner's wish: "a UI change shows the component in context across the app and the agent's
variants, rendered, to choose between." The ingredients exist:

- usage sites, from the map (§4.1);
- data: `packages/scenarios` builds, from `{ seed, epochMs }`, the events of a Cairo world
  **and the GraphQL fixtures derived from them** (`GraphqlFixture { operationName, variables,
  data }`), byte-identical per seed [repo]. A usage site's queries can be answered from
  fixtures, no database;
- a renderer: the dashboard has Storybook configured (two stories so far) and the Product
  updates drawer already renders real components standalone inside a `DemoFrame` with static
  values and local atoms [repo]; T3 bundles a headless Chromium for `html_render` [t3].

`register_variant` therefore means: the agent names the component and a variant (a branch
commit, or a props/CSS delta), Trellis generates a story per usage site with the site's
screen chrome around it, answers its GraphQL from fixtures, screenshots it at three widths in
both themes, and stores a `Render`. The owner sees the strip; nobody sees a mockup. For
Observer, the same through Expo web or the emulator with Maestro's screenshots, slower.

What it costs: components that reach for global providers or the router directly must
accept them from context (the `DemoFrame` rules in the announcements README are exactly the
discipline). A gate can enforce it for touched components; the rest of the dashboard becomes
renderable one change at a time.

### 4.5 Replayable reports from the event log

Observer's state during data collection is a fold over the phone's local events (the owner's
binding principle, 2026-11-25 [repo]); event ids are content hashes of tag, payload,
`occurredAt` and backlinks (`EventHash.ts` [repo]). So a report's context can carry the **ids
and tags** of the head events (a few hundred bytes), and the server side can check whether it
already holds those events (synced) or needs them. A bug report then reproduces by
construction: feed the events to the in-memory store (`memory.ts`), run the fold or the
projector, compare. The first node of the bug frame, "reproduce", is a gate, not an agent's
claim; and the fix's `Replay` evidence proves it is the *same* situation, because the ids
match.

Privacy, by schema: payload fields are already typed; a schema annotation (`personal: true`
on GPS readings, names, answers) lets the SDK redact at the source, so what leaves the phone
without consent is ids, tags, machine states, route and version. With consent, payloads with
personal fields scrubbed by the same annotation. POPIA concerns (TESS) are met by
construction rather than by policy text.

### 4.6 Deterministic workflows with schema-validated model output

T3's Workflows (Labs) are durable Effect scripts: `step(name, { returns: Schema }, effect)`,
`ask` with choices that surface in a **Needs you** list, agent steps that run in hidden threads
with typed `returns`, `within` pools, triggers on schedules, webhooks, issues and PRs, and a
`subject` link to an issue, PR or thread [t3]. That is the frame. What Trellis adds is that the
schemas the model's output is decoded against are the **application's**: a shaped export want
must name a `DatasetId` from the export catalogue; a variant must name a component the map
has; a located want must name map nodes; a release-order claim must agree with the computed
one. A model that returns a `DatasetId` that does not exist fails the step, visibly, instead
of producing a page for a dataset nobody has.

### 4.7 Infrastructure as data, flags as audiences

Alchemy's engine emits one typed event union (`Events.ts`: `ApplyStatus`, `PlannedResource`
with `create | update | adopted | replace | delete | noop`, bindings, provider mode) and
separates presentation (`Report.ts`) from the engine [repo]. A `Plan` is data Trellis reads,
not a log it greps. The stack already gates features by configuration (`ROUTELAB_EXPORTS_BUILD`,
`ROUTELAB_EXPORTS_API`, `ROUTELAB_OTA`, `ROUTELAB_READ_SCOPE=OFF|SHADOW|ON` [repo]): per-change
flags keyed by audience are the same idea with a runtime switch, which makes "reach `team` for
one change on the shared staging" a flag flip rather than a stage.

Preview stages (`pr-<n>`, referencing staging's VPC, database server and CloudFront, from the
2026-11-29 research [repo]) are Alchemy stages declared in the same language as prod; Trellis
asks for one when the touch map says a frontend-only preview will not do.

### 4.8 Alchemy's domain package: what to take

`@alchemy.run/domain` (docs read today [doc]: model, aggregate, projection, saga pages): a
DDD toolkit on Effect where a `Domain.Model` lists aggregates (with `decide`/`evolve`/
`invariants`), decisions across instances, views, projections, policies and sagas (durable
workflows with compensations, on `Workflow`/`Activity`/`DurableDeferred`); runs in memory for
tests and on Cloudflare, Rivet or Effect Cluster; annotations on every declaration feed its
tooling (API tools, CLI, OpenAPI, MCP for agents). It is **not installed** in routelab (only
`alchemy` and `@alchemy.run/aws` are) [repo].

Take: the *vocabulary* (policies that react to events, sagas for multi-step reach with
compensation, views with versions that rebuild on deploy) and the *annotations-feed-tooling*
stance, which is §4.6 said from the other side. Leave: aggregates. Trellis's objects (wants,
changes, evidence, reach) form a DAG with backlinks, exactly routelab's entity-less model, and
the content-addressed ids give the idempotency agent tools need. Dogfooding routelab's own
`graph-eventstore` (SQLite locally, Postgres on butternut, the same KV store on the phone for
an offline want tray) is the leaner choice for a solo developer who already maintains it (§6.2).
Revisit if the domain package stabilises and a saga is genuinely needed.

### 4.9 What a generic tool cannot do

Rendering a component in all its real contexts with real-shaped data; diffing the *domain*
(events, commands, projections, API) rather than files; computing release order; reproducing a
bug from content-addressed events; validating model output against the application's own
schemas; mapping a diff to the audiences, gates and evidence it implies; labelling all of it in
the words the glossary already gives colleagues in English, Arabic and French; and, after
release, answering "did it work?" from the application's own log. Each one depends on the
application being written the way routelab is written. That is the whole argument for building
Trellis beside the application rather than buying a factory.

---

## 5. The experience

Six walkthroughs, routelab-shaped. Names and numbers are invented; the map nodes are real.

### 5.1 A field researcher reports a bug (end user → bug)

Amal ends a census shift on Observer; the summary says 0 interviews, though she did eleven.
She long-presses the screen: "Report". The sheet shows what will be sent (app version, screen
`census-response/summary`, machine states, the ids and tags of the last 60 events, a
screenshot) and one switch, "include my answers' details", off. She types "it says zero" and
sends; offline, it sits in her tray and syncs later. She sees "Reported. We'll tell you here
when it is fixed."

Trellis locates the want: screen → `QuestionnaireShiftEnded`, the `questionnaire_responses`
projection, the `census-response` machine in state `Summary`. The bug frame starts a trace on
butternut: it fetches the 60 events by id (they synced an hour ago), replays them into a memory
store, runs the shift summary fold: 0. **Reproduced**, no human involved. The agent finds the
fold counting `QuestionnaireResponseSubmitted` events by a backlink the eleventh event lacks
(a revision), fixes the fold, replays: 11. **Replay after: right.** Checks pass; the touch map
says Observer JS only → OTA, no APK. The change reaches `team` on the next `main` pipeline; the
owner's morning queue shows "Shift summary counted 0: replay 0 → 11, OTA only" with one
button, *release to field*. The OTA goes out at 10 %, then 100 % that evening. Amal's phone
shows "Fixed in today's update: the shift summary now counts every interview", linked to her
report. The change is observed for a release cycle: no new wants on that screen, hypothesis
("no shift summary reports 0 with responses present") held.

### 5.2 A colleague: "the header is crowded" (colleague → UI improvement)

Nour, who runs field operations, opens the team page on her phone, looks at staging, and taps
"Suggest" on the screenshot of the Field Ops page; she draws a box around the context bar and
writes "too much in the header, I can't find the project switcher". The box lands on the
component the build tagged there (`ScopePicker` inside the navbar), so the want is located
without her knowing what a component is. She sees "Thanks. This is with the team."

Shaping relates it: two older wants on the same component, the 2026-12-01 dashboard UX audit
in `docs/plans`. The owner says "go" from the queue. The UI frame: the agent proposes three
variants, each a commit, and calls `register_variant` three times. Trellis renders the navbar
in its six usage screens with scenario data, at 390, 834 and 1280 px, light and dark: 108
images, folded into one strip per variant with the recommended one marked. The owner's queue
shows the pick as one card; he taps B on the phone, with a note "keep the bell". The agent
applies B, checks pass, `team` reached. Nour's team page shows the change under "Try it on
staging", with the plain explanation the agent wrote for colleagues and the before/after
strip. She taps 👍. A week later the hypothesis ("fewer than two taps to switch project, from
the usage events") is checked against the log and holds; the change closes. Nobody opened a
mockup HTML, nobody wrote a ticket.

### 5.3 "Export all data" (owner → feature bundle)

The owner rambles it from the car: every dataset of a project, every format, one click, kept
and shareable with TESS. Shaping (a trace on a cheap model first, then a strong one) locates it
on `ProjectExportRequested`, the export catalogue (`DatasetId`, `ServerFormat`), the Export
page, the `ExportBuilds` queue and its builder Lambda, and the 2026-11-25 exports design; it
proposes a bundle of three changes: a "whole project" scope in the catalogue and builder
(feature), the page's new entry (UI), and a recorded export act that keeps the files (feature,
touches an event and the drain). It proposes a hypothesis: "TESS's organisation records at
least one export a fortnight after the first." The owner approves the shape from the queue,
with one correction typed under the card.

Each change runs its frame. The builder change's evidence is a `Sample`: a real whole-project
export built from the Cairo scenario world (the file, 7 datasets, 41 MB, row counts per file),
a `SchemaDiff` (one added literal in `ExportScope`, additive, server-first), and the Postgres
suite. The page change's evidence is a `Render` strip. The act change adds an event, so its
`SchemaDiff` lists the projections it feeds and the drain; the computed release order says
server first (phones do not write it). The bundle reaches `team` as a preview stage
(`pr-312`, over staging's database server, seeded), because the touch map includes a Lambda.
The owner tries the export on the preview on Saturday morning, opens the file, accepts.
`field` is one button. TESS's manager, who raised the want in a call, gets the weekly update's
item drawn from the change: what, where, "try it", "tested: 160 checks, a sample export of the
demo project". Two weeks later the hypothesis is checked: TESS exported twice; held.

### 5.4 "The Field Ops map is slow with fifty researchers" (owner → performance)

The perf frame refuses to start without a benchmark: the agent picks the `heavy` scenario
(weeks of fieldwork) and a Playwright run that marks first render and interaction latency of
the live map; **before**: 3.9 s and 410 ms. The change (a projection index and a batched
atom) is measured on the same seed: 1.1 s and 90 ms. The threshold (≥ 40 % better, nothing
else slower by more than 10 %) passes; checks pass; no verdict needed until `team`. The
owner's queue shows two numbers and "accept".

### 5.5 The agent's view (agent)

A trace starts with a **brief rendered from the change**, not a prose prompt: the spec and
acceptance from shaping; the touch map so far; the house rules scoped to the touched packages
(the `AGENTS.md` files that apply, as Stripe does with subdirectory rules [doc]); the gates as
commands; the evidence tools available for this kind (`register_variant` for UI, `measure` for
perf, `submit_evidence` always); the constraints ("no lockfile changes", "one package per
stream" from routelab's T3 rules); and what it may *not* do (open an MR by hand, deploy,
decide a gate). Its worktree and branch exist before it starts (Trellis made them from the
change id); when its evidence is in and gates are green, Trellis opens the MR with the
evidence summary as the body, and the trace ends. If the agent notices something out of
scope, it calls `raise_want`, located, and keeps to its change. Its last message is a typed
report (evidence ids, gates, what is left), which T3's typed agent `returns` already supports
[t3].

### 5.6 The owner's morning, the team's page, the weekly update (developer, colleagues)

The owner opens one list: **verdicts waiting**. Each is one card with one piece of evidence
per option and a recommended answer: pick a navbar variant (strip), accept the export preview
(link + the sample file), approve an infra plan that replaces the NAT instance (red row), say
yes to a shaped want (a paragraph). Eight cards, twelve minutes, on the phone. Below it, **what
reached where** since yesterday, as a strip of changes by audience, and **what is being worked**
with the traces running now (a tap opens the T3 thread).

Colleagues open the team page: changes grouped by status in plain words ("being built", "try
it on staging", "live since Tuesday"), each with its glossary labels, its explanation written
for them, its evidence they can understand (strips, samples, try-it links) and the wants it
answers, with the names of who raised them. A "Suggest" button on every staging screenshot.
The weekly update the owner presents is drawn from the same log: what reached `field`, what is
on `team`, what came in, the plan said last week beside what happened, with the strips as the
screenshots. The `/digest` collector already gathers most of this from git and plans [repo];
with Trellis it reads changes instead of guessing from commit subjects.

---

## 6. Architecture

### 6.1 What runs where

```
 phones / browsers                 butternut (always on, agent host)                 cloud
 ─────────────────                 ───────────────────────────────────                ─────
 Observer + SDK ─ wants, told ──►  trellisd (Effect)                                  GitLab: MRs as CI carriers,
 dashboard + SDK ─ suggest/report  ├ the log (graph-eventstore, SQLite → Postgres)     protected main, pipelines
 team page (colleagues) ◄────────  ├ projections: queue, reach, team page, weekly      on butternut's runner
 owner's phone: T3 mobile ◄──────  ├ HTTP API + web (colleagues)                      AWS staging account:
   (verdict cards, Needs you)      ├ MCP server + MCP Apps (agents' typed tools)       staging stage, pr-<n>
                                   ├ map extractor + renderer (Chromium, Storybook)    previews, CodeBuild for
                                   └ gate runner (worktrees) / reads CI results        Docker jobs
                                   T3 server: threads (traces), workflows (frames),   AWS prod: field audience,
                                     worktrees, Needs you, hidden agent threads        OTA server (phones)
                                   peacelily: local models for locating, scrubbing,   GitLab Pages: the internal
                                     related-work search, first-pass review            weekly page (optional)
```

- **Inside the application**: a small SDK package (generic core, a routelab adapter):
  `raise` with context capture, the offline tray on the phone (the same KV event store
  Observer already uses), "told" notifications, the `data-trellis` attributes the build adds to
  components so a colleague's box on a screenshot lands on a map node. The map extractor's
  routelab adapter also lives in the monorepo (`tools/trellis/`), because it imports the
  registries and the TS program.
- **butternut**: `trellisd`, the T3 server that runs the frames, the renderer, the worktrees.
  Butternut is already the decided GitLab runner [repo], so machine gates run there whether
  Trellis runs them directly or CI does.
- **peacelily**: every step that sees field data content (replay triage with payloads, report
  scrubbing, searching past wants) runs on local open models, per the house rule that personal
  activity data never reaches a commercial model. Shaping and building use frontier models
  through T3, on text the owner wrote and code.
- **Cloud**: unchanged from the delivery-loop design (staging, previews, CodeBuild, GitLab).
  Trellis reads from them (pipeline results, deploy ranges, MR state) and asks for previews.
- **Where the log lives** is a governance question (§9 Q5): butternut (the owner's machine)
  for the slice; the staging account's small Postgres, with butternut as the worker, once
  researchers' wants flow in.

### 6.2 Storage: dogfood the graph event store

Trellis's log is routelab's own `graph-eventstore` (SQLite store for the slice, Postgres on
butternut later, the KV store on phones for the tray) [repo]. Reasons: the objects form a DAG
with backlinks (a change to its wants, evidence to its change and trace, reach to its change,
told to its want and reach), which is the entity-less model routelab already has, so no
aggregate boundaries to debate; content-addressed ids make agent tools idempotent (an agent
that re-submits the same evidence appends nothing); projections are the same `Projector`
shape as routelab's, so the owner maintains one mental model; and the phone tray needs no new
storage. The projections: *verdict queue*, *reach by change*, *team page*, *weekly*, *map
version by audience*. Alchemy's domain package is the reference for the vocabulary, deferred
as a dependency (§4.8); plain tables would be faster for a weekend but lose the DAG and the
replay story, so the slice uses the SQLite store and keeps the projections in-process.

### 6.3 Driving agents: T3 is the runtime

The per-kind frames are **T3 workflows** in `~/.t3/workflows/trellis-<kind>.ts` on butternut:
code steps for the deterministic nodes (map, touch, gates, render, MR, reach), `agent` steps
for the model's nodes with typed `returns`, `ask` for verdicts (they appear under **Needs you**
and on T3 mobile), `within("renderer", { limit: 1 })` and `within("android", { limit: 1 })`
for the shared Chromium and emulator, `subject` pointing at the want, triggers from the Trellis
API (webhook) and from schedules for the overnight queue [t3]. The workflow writes every
transition to the Trellis log; the log is the source of truth, the run is disposable, so a
Labs API change costs a rewrite of the frame, not of the history.

Agents get Trellis's **MCP server**: `locate`, `related`, `register_variant`, `submit_evidence`,
`measure`, `raise_want`, `brief` (the change rendered for the agent). Cards are **MCP Apps**,
which T3 renders below the tool call on web, desktop and mobile (Claude Code ≥ 2.1.301) [t3];
the fallback is `html_render` plus a typed question. Traces are ordinary T3 threads, hidden
from the sidebar when started by a workflow, open from the run.

A fork patch registers a Trellis **issue tracker driver** beside Jira and Linear
(`apps/server/src/issue/IssueTrackerRegistry.ts` takes a static list of drivers [t3]), so
wants appear as issues: `link_issue`, `list_issues`, issue triggers for workflows, and the
thread → want link, with no new UI in T3. Fallback runtime for unattended nights if T3's
workflows prove too young: a systemd unit on butternut running the frame as a plain Effect
program that starts `claude -p` or `opencode` children in worktrees, same log, same tools.

### 6.4 Git and CI: keep, hide

Kept: git history, one branch per change (`change/<id>-<slug>`), a worktree per trace, GitLab
MRs (CI needs them and protected `main` needs them), fast-forward merges to `main`, `main` →
staging on every pipeline, production on one click, OTA promote with rollout. Hidden: branch
names, MR pages, pipeline pages, the GitLab UI altogether (an owner decision already [repo]).

Changed: Trellis makes the branch and worktree before the trace starts, opens the MR as
`Draft:` (drafts run no CI in routelab [repo]) and marks it ready when evidence is in and local
gates are green, so CI minutes are spent once; the MR body is the evidence summary, machine
written; commits carry a `Trellis-Change: <id>` trailer so git ↔ log stays grep-able; the merge
is Trellis's step after the verdict; the deploy job records the commit range it shipped (as the
delivery-loop design asks) and Trellis turns that into `ChangeReached(team)`; the production
click and the OTA promote do the same for `field`. CI stays the executor of machine gates;
Trellis decides which gates from the touch map (today `ci/scripts/lib.sh` decides from paths,
which is the same idea with less information) and reads results through the API.

### 6.5 Extend T3, or a new app: the verdict

T3 is an agent GUI: environments, projects, threads, turns, providers, worktrees, checkpoints,
diffs, PR and issue links, scheduled tasks, workflows, MCP Apps, guest links per thread [t3].
It is the right home for **traces** and for the **developer's Needs you**. It is the wrong home
for a product surface colleagues and field researchers use, for an SDK inside the application,
for the application's map, and for a log that outlives any T3 install.

**Verdict [A]: a new, small system with three faces, that uses T3 as its agent runtime and
developer console, plus two or three fork patches.** The faces: the SDK in the application,
`trellisd` with its web page for colleagues, and the MCP server + workflows for agents. The
patches, collected in `2026-12-03-t3code-upstream-ideas.md` and upstreamed when stable: the
issue tracker driver (§6.3); a settlement rule that honours the linked issue's terminal state
or an external settlement provider (today a thread settles on its PR merging or closing,
`ThreadSettlementService.ts` [t3], which is wrong for `staging` vs `main`); and, only if MCP
Apps fall short, a typed verdict card. Not: a second chat, a second thread list, a second
diff viewer. The brainstorm's §3 "thin version today: one issue per work item" is the
degenerate case of this design with GitLab as the log; it loses the map, the evidence types
and the audiences, which are the point.

---

## 7. Wild ideas

Labelled WILD: not costed, some may be wrong.

1. **WILD: the database-less preview.** `packages/scenarios` already derives GraphQL fixtures
   from a world's events [repo]. A static dashboard build plus a service worker answering
   `/graphql` from fixtures is a preview of a dashboard change with no stage, no database and
   no sign-in: a link a colleague opens on a phone. If fixture coverage is good enough for the
   touched screens (a gate can check), the environment disappears for the majority of changes
   that are dashboard-only (60 % of merges in the CI budget mix [repo]).
2. **WILD: the application raises its own wants.** Alchemy alarms, the export builder's dead
   letters, a failed restore drill, a pg_trickle scheduler stall, a Sentry-like error located
   by route and version: each becomes a want with its evidence attached and its location on
   the map, in the same queue as human wants. Operations and product become one inbox.
3. **WILD: hypotheses as a first-class artifact.** Every feature carries a hypothesis the log
   can answer; a page shows "what we believed" against "what happened" per quarter. Failed
   hypotheses raise wants. The roadmap's "Next" is argued from this page.
4. **WILD: audiences as people, not percentages.** A `pilot` audience of researchers who opt in
   to early OTAs; TESS's supervisors as an audience for the census pages; the self-host
   release as an audience with its own told-channel (the release notes drawn from reach).
5. **WILD: the glossary gate.** A change that introduces a word must add a glossary entry; the
   entry is the colleague-facing explanation; Arabic and French follow through the existing
   coverage CLI. The language stays one language across the product, the updates and the team
   page.
6. **WILD: time travel for colleagues.** The map is versioned by audience, so the team page can
   show "what the field sees" next to "what the team sees" and the difference is next week's
   update, written before the week.
7. **WILD: where researchers struggle.** Wants from phones aggregated by screen and machine
   state make a heatmap over Observer; the roadmap's UX work is pointed by evidence rather than
   by the loudest call.
8. **WILD: scenario worlds as a small digital twin.** Satisfaction scoring over many scenario
   runs (StrongDM's idea without the budget [doc]) for Observer flows on butternut's emulator,
   as a gate for changes touching field screens; the first use of the Maestro suite that has
   never run on a device [repo].
9. **WILD: Trellis as a RouteLab feature.** Self-hosters' wants flow to TfC through the same SDK;
   "the product that knows its own development" is part of the open-source story; a client's
   UAT acceptance is a verdict by an external audience, and the log is the audit trail
   government contracts want.
10. **WILD: the factory for the factory, and for nixconf.** Trellis tracks its own changes; this
    repo's hosts are audiences (`just status` is a reach projection already: deployed commit vs
    `main`) and `fleet affects` is a touch map.
11. **WILD: cost on the card.** Agent minutes and, when T3 exposes them, tokens per trace, so a
    verdict card says "this cost 40 minutes of agents"; a budget per change kind.
12. **WILD: shaping from the field.** A researcher's voice note in Arabic becomes a located,
    shaped want through peacelily's models, answered in Arabic when it ships.

---

## 8. The smallest slice: a weekend or two

Prove one thing: *a change that knows what it touches, with typed evidence rendered from the
real application, makes trying and deciding cheap enough that the owner stops reading MRs and
stops opening mockup pages.* Everything in the slice lives in routelab's working branch under
`tools/trellis/` (Node 24 runs TypeScript directly, as `scripts/digest/collect.ts` does [repo])
and in `~/.t3/workflows/` on butternut. No service yet, no SDK, no colleagues.

1. **`trellis map`** (a day): walk the event registry, the projector catalog, the dashboard
   route tree, the glossary, the Alchemy offline render for `staging`, and the TS program for
   the components under `components/navbar` and `components/exports`; write `.trellis/map.json`,
   deterministic. Check: the map lists every event tag the registry has, every route, and the
   six usage sites of the navbar's scope picker.
2. **`trellis touch [base]` and `trellis where <sha>`** (half a day): the touched nodes of the
   branch with their implied gates, audiences and evidence; and for a commit, which of
   `staging` and `main` contain it plus the deploy range when recorded, printed as "on team
   since …" or "in the field since …". Check against ten past commits and the owner's memory.
3. **`register_variant` end to end for one component** (a day): generated stories per usage site
   with scenario fixtures, screenshots at three widths in two themes through the Chromium T3
   bundles, a strip, a pick recorded. The card as an MCP App if it takes an hour; else
   `html_render` plus a typed question.
4. **One frame, `trellis-ui.ts`** (half a day): a want's text → an agent step proposes variants
   (typed returns) → render → `ask` the pick → an agent step applies → gates for the package →
   a draft MR through `glab` marked ready → stop. The owner runs it on the real "header is
   crowded" want.
5. **The log, minimal** (half a day): `WantRaised`, `ChangeOpened`, `ChangeTouched`,
   `EvidenceSubmitted`, `VerdictGiven`, `ChangeReached` in the SQLite graph event store; one
   projection, the change page, rendered as HTML for the owner's phone.

What to learn, and the exit criteria:

- **Renderability**: how many of the touched components render standalone today, and the
  minutes per strip. Exit: a strip for a six-site component in under five minutes of wall clock.
- **Decision quality**: after three real picks, does the owner prefer the strip to the mockup
  page? If not, the premise is wrong and the rest should not be built.
- **Touch-map precision**: on ten past commits, the computed touch map and implied audiences
  match the owner's recollection; the misses say what the map is missing.
- **T3 fit**: are MCP Apps usable for a card on the phone; do workflows survive a server restart
  mid-frame; does a hidden agent thread's typed return arrive intact.
- **Redundancy**: does the log feel like a second T3, or like the thing T3 lacks? If the former,
  keep only the map and the evidence tools and let T3 hold the rest.

Next after the slice, if it holds: the bug frame with `Replay` (first against events from the
Maestro hermetic suite, before any phone sends one), `ChangeReached` written by the deploy job,
the team page as a static projection on GitLab Pages, then the SDK's `raise` in the dashboard.
The Observer SDK, previews on request and peacelily's steps come after staging exists.

---

## 9. Risks, hype, open questions

### 9.1 Risks

- **Building the factory instead of RouteLab.** The owner has a UAT build on 2026-12-18 [repo].
  Cap: the slice, then only what a real change needs that week; every Trellis task is itself a
  change with a hypothesis.
- **Renderability debt.** Components that reach for providers or the router cannot be
  rendered in context without work; the gain is per component, the cost is paid once each.
- **Map drift.** Any hand-maintained part will lie. Rule: derived or absent.
- **Young dependencies.** T3 Workflows is Labs; Alchemy is beta.85 with its plan schema in
  flux; MCP Apps need a recent Claude Code. The log is the source of truth and the frames are
  small so each can be rewritten.
- **Privacy and governance.** Wants from TESS's researchers carry context about client
  fieldwork; where the log lives and what leaves the phone need a decision before the Observer
  SDK ships (§9.3 Q4, Q5). The schema-annotation redaction (§4.5) is the mechanism, not the
  decision.
- **Two trackers.** The owner decided GitLab issues as the inbox on 2026-11-29 [repo]; this
  design makes the Trellis log the source and GitLab a mirror at most. Running both for long
  would be the worst outcome.
- **Colleague verdicts** reverse part of the "one-way communication" decision [repo]. Watch and
  suggest can ship first; verdicts by colleagues are a separate decision.

### 9.2 What is hype

- **"Deterministic workflows."** The frame is deterministic; the model inside a node still
  fails, loops and over-reaches. Frames earn their place by being few and short, with gates
  that reject; a frame with fifteen nodes is a worse prompt.
- **"Digital twins."** Scenario worlds cover what someone wrote into them. They make UI and
  replay evidence cheap; they do not make the field predictable.
- **"The codebase model."** The research report's negative result on code graphs stands [doc].
  The map avoids it by containing only declarations the type checker already verifies; the
  moment inference from text enters it, the result applies.
- **"No human review."** The human still reviews; what changed is the object (behaviour and
  evidence rather than text) and the batching (a queue, not a stream).

### 9.3 Open questions for the owner

| # | Question | Recommendation [A] |
|---|---|---|
| Q1 | Wants in Trellis's own log, with GitLab issues as a mirror for the manager, or GitLab issues as the source (the 2026-11-29 decision)? | Own log; mirror only if the manager asks for GitLab specifically. Decide before the slice's step 5 |
| Q2 | Trellis inside routelab (a product feature, self-hosters included) or beside it (nixconf-level, for Cellmates and the phone apps too)? | Both by construction: a generic core and SDK, a routelab adapter in the monorepo, `trellisd` beside. Start inside routelab's branch (the slice), extract when a second application wants it |
| Q3 | What may a colleague do: watch, suggest, 👍/👎, pick variants, accept on `team`? | Watch and suggest first; 👍/👎 as signal, not verdict; owner-only verdicts until the team page has been used for a month |
| Q4 | Consent model for in-app wants: ids and tags by default, payloads on an explicit switch, never names and GPS? | Yes, with redaction derived from schema annotations; a per-project policy as the geofence policy already is |
| Q5 | Where does the log live once researchers' wants flow: butternut, or a small Postgres in the staging account with butternut as the worker? | The staging account, when the Observer SDK ships; SQLite on butternut for the slice |
| Q6 | Team audience for one change: feature flags on staging, preview stages, or the database-less scenario preview (WILD 1)? | Scenario previews for dashboard-only changes if coverage holds; preview stages when a Lambda is touched; flags for the field rollout of risky features. Decide after measuring fixture coverage |
| Q7 | Storage: dogfood `graph-eventstore`, Alchemy's domain package, or plain tables? | Dogfood (§6.2) |
| Q8 | The name. | Trellis, unless it reads wrong in Arabic or French to the team |

---

## Appendix: what was read, and the network

Routelab [repo], read-only: `AGENTS.md`, `ROADMAP.md`, `.gitlab-ci.yml`,
`docs/architecture/deployment.md` (describes the Kubernetes era; production has been the
serverless Alchemy stack since 2026-11-11 per `infra/stack/alchemy.run.ts`),
`docs/operations/release.md`, `docs/plans/2026-11-29-delivery-loop-design.md`,
`docs/plans/2026-11-29-serverless-ci-and-staging-research.md` §3,
`docs/plans/2026-11-25-owner-decisions-and-reviews.md`, `docs/updates/README.md` and the
2026-11-30 weekly, `scripts/digest/collect.ts`, `packages/events/src/events.ts` (registry
API, `QuestionnaireShiftEnded`, `ProjectExportRequested`), `packages/commands/src/commands.ts`
(imports), `packages/projections/src/` (listing, `composed-cores.ts`),
`packages/graph-eventstore/src/kv.ts`, `packages/exports/src/{job,jobs-store}.ts`,
`packages/scenarios/src/{scenario,world}.ts`, `packages/glossary/src/{entry,domains}.ts`,
`apps/dashboard/package.json`, `components/announcements/{README.md,announcement.ts}`,
`components/navbar/`, `.storybook/`, `apps/observer/` layout and `lib/connectivity.machine.ts`,
`infra/stack/alchemy.run.ts`, `infra/stack/src/Exports.ts`,
`infra/stack/node_modules/alchemy/src/{Events,Report}.ts`, `agentic/onboarding:t3.json`.
Alchemy's domain package is not in routelab's `node_modules`.

T3 Code [t3], at `~/experiments/t3code` HEAD `b3803e53f3`: `AGENTS.md`,
`docs/internals/{00_glossary,01_architecture}.md`, `docs/user/{workflows,html-renders}.md`,
`packages/contracts/src/{issue,workflow,agentFeedback,agentTools}.ts`,
`apps/server/src/orchestration-v2/ThreadSettlementService.ts`,
`apps/server/src/issue/IssueTrackerRegistry.ts`, `apps/server/src/mcpApps/McpAppSnapshot.ts`,
`apps/server/src/htmlRender/`.

Web [doc]: https://alchemy.run/domain/ and its `model`, `aggregate`, `projection`, `saga`
pages (about 88 KB, through a fetch subagent). Factory-landscape claims are from
`2026-11-28-software-factory-research.md`, not re-fetched. No clones, no installs; well under
1 MB of network in total.
