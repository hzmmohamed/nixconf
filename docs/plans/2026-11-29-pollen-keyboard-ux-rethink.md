# Pollen keyboard: UX rethink (layout and drafts)

2026-11-29. Design: five layout directions for the dictation keyboard's
panel, a critique of the panel on this branch (`pollen-keyboard-ux-rethink`,
after "top row fits a phone held upright"), and a recommendation.
**Chosen by the user 2026-11-29: B (States) with D's draft peek.**
**Implemented 2026-11-29 on `pollen-keyboard-layout-b`** (`ime/PanelLayout.kt`
holds the per-state decisions, `ime/Panel.kt` the rows; the device checks
of the plan's Task 4 step 8 and Task 5 step 2 are pending). The
implementation plan is `2026-11-29-pollen-keyboard-ux-rethink-plan.md`;
it moves the peek into the status row (see §4) and settles §7's questions:
mic centred (no handedness setting yet), the tier chip keeps its word and
the chip row scrolls at large font scales, `Not now` ships, discarding
stays in the app.

Read with the to-scale mockups in
`2026-11-29-pollen-keyboard-ux-rethink.html` (open in a browser: one tab
per state, the current panel next to each direction, 100/75/50 %; `?state=all`
prints every state). The ASCII sketches below are the same frames, for
the terminal and GitHub. All sample text is invented.

Paths are relative to `apps/phone/app/src/main/java/nixconf/phone/`.
Earlier audits: `2026-11-23-phone-app-ux-audit.md` (F-numbers),
`2026-11-24-pollen-keyboard-audit-and-ideas.md` (N-numbers, idea numbers),
`2026-11-25-dictation-training-lab-design.md` §5.8 (the tier chip's
decisions). This doc does not re-propose what those settled or rejected
(§6 lists what it builds on).

## 1. The panel today

Fixed 260 dp (at most 55 % of the screen height), 12 dp side padding,
three rows (`ime/Panel.kt`):

```
┌──────────────────────────────────────────────┐ 48 dp  top row
│ ⌨   EN   Auto  (🔒 Personal)          1 draft │        ⌨ · language · where · tier · [state action]
├──────────────────────────────────────────────┤
│  ╭────╮                                      │ 156 dp main: 80 dp latch mic + status column
│  │ ●  │  Tap to dictate                      │        (status line, notice, level meter, Keep on,
│  ╰────╯                                      │         Undo/Copy, Insert here/Copy/Retry)
├──────────────────────────────────────────────┤        or the drafts list in its place
│ [ ⌫ ]           🎤 Phone mic              ↵  │ 48 dp  key row: delete · mic-input chip · enter
└──────────────────────────────────────────────┘
```

The right end of the top row is one slot with four meanings: `N drafts`
(idle, done, kept), `Back` (drafts open), `Cancel` (recording),
`Stop waiting` (finishing). Everything in the top row and the key row is
disabled while a session runs, except the mic chip and `Cancel`.

## 2. Critique

### 2.1 Two kinds of control share one row

The top row mixes **session settings** (language, where, tier; the mic
input is a fourth, in the key row) with **state actions** (drafts, back,
cancel, stop waiting). Settings change a few times a day at most; the
state action is what the user needs *now*. Putting both in one 48 dp row
means:

- The row is full at 411 dp (about 300 dp of controls plus the right
  label) and overflows at 360 dp or a 1.15 font scale; the "1 draft" wrap
  that this branch fixed is the symptom, not the cause.
- The four settings have four looks: a glyph button (`⌨`), a text button
  (`EN`, `Auto`), an outlined chip with a lock (`Personal`), and in the key
  row an emoji-prefixed text button (`🎤 Phone mic`). The tier chip, the
  rarest control, is the only outlined element on the panel, so it draws
  the eye first.
- `Cancel` and `Stop waiting`, the actions a user reaches for in a hurry,
  sit in the far top-right corner, the hardest spot for a right thumb
  holding a 6.7" phone one-handed; the mic is at the opposite corner.
  While recording the row shows four greyed settings and one live
  button, so finding `Cancel` means scanning past the greyed ones.

### 2.2 Words that collide

- **"Phone" means two things**: `Auto / Phone` (where to transcribe) and
  `🎤 Phone mic` / `📌 Phone mic` (which microphone). On a panel that
  shows both, "Phone" next to "Phone mic" reads as one setting.
- **"Auto" appears once and is implied once**: the where toggle says
  `Auto`; the mic chip in Auto mode shows the device name with no "auto"
  in it, and in pinned mode shows `📌`. Two toggles with the same
  Auto/forced semantics present it differently.
- The emoji (🎧 🎤 📌) render per OEM and font (F24, still open) and the
  keyboard glyph `⌨` is a text character that falls back to an emoji on
  some devices (as in the screenshot).

### 2.3 The drafts flow

- **A count, not a draft.** Once the user moves on from the `Kept` state
  (`newInput()` on the next field), the newest draft, the one most likely
  wanted, becomes "1 draft": two taps to see what it says (open the list,
  read), one more to insert. The text was already on screen a moment ago.
- **A mode, not a view.** The list replaces the mic. From the list, a
  new dictation costs `Back` first. The list stays open after an insert
  (N13, open), so the next burst starts with `Back` as well.
- **Hidden primary action.** Tapping a row inserts, but nothing on the
  row says so; `Copy` is the only visible button, so it reads as the
  primary. The untranscribed row's "tap to transcribe and insert" copy
  carries the hint that transcribed rows lack.
- **No way to let go.** A draft the user does not want (a false start,
  a message already typed by hand) can only be discarded in the app.
  It stays as "1 draft" in the keyboard's top row until then, for
  `keepDays`.
- **The Kept offer and the list do the same job in two places** with
  different controls (`Insert here` + `Copy` buttons vs. tap-row + `Copy`).

### 2.4 Reach, one-handed

Thumb-zone map of the current panel (right hand): the key row is the
easy zone, the mic at bottom-left of the main area is reachable, the
top row is a stretch, the top-right corner is the worst spot. What sits
where:

| Zone | Control | How often |
|---|---|---|
| easiest (key row centre) | mic-input chip | a few times a day |
| easy (key row ends) | ⌫, ↵ | most bursts |
| reachable (main, left) | mic | every burst |
| stretch (top-left) | ⌨ | most bursts that need editing |
| worst (top-right) | Cancel, Stop waiting, drafts, Back | rare but urgent |

The most reachable spot holds a daily control; the urgent ones are the
furthest away.

### 2.5 Smaller things

- `↵` is a 20 sp glyph in a borderless text button while `⌫` is a 72 × 40
  key box: the two keys of the key row look like different kinds of thing.
  In the screenshot `↵` is barely visible.
- `Keep recording in background` is 29 characters; it wraps at a larger
  font scale and pushes the status column around.
- The status column centres its content vertically, so when a notice
  ("Copied", an error) or the no-profile line appears, the status line
  jumps up. The geometry is fixed for the panel, not for the text inside.
- `Done` shows the typed text (useful next to Undo), `Kept` shows the
  text (useful next to Insert); both at 2 lines, which is right. But the
  drafts list caps at the same 2 lines with no way to read more.
- Password fields: the panel keeps its full height with a greyed mic, a
  sentence telling the user to switch keyboard, and the switch itself as
  a 22 sp glyph in the top-left. The one useful action is the smallest.
- Landscape (914 × 226): the three rows stack as in portrait. The mic
  sits at the left edge with 800 dp of mostly empty status column; the
  drafts list shows two rows.

### 2.6 What each state needs

A control audit, per state. "need" is how often the control is wanted
*in that state* when dictating all day: `●` most sessions, `○` sometimes,
`·` rarely, `–` never (and today's panel shows it anyway, greyed).

| Control | Idle | Recording | Finishing | Done | Kept | Drafts open | Password |
|---|---|---|---|---|---|---|---|
| Mic (start / stop) | ● | ● | – (spinner) | ● | ● | ○ (hidden today) | – |
| Enter / action, ⌫ | ○ | – | – | ● | ○ | · | ○ |
| ⌨ switch keyboard | ○ | – (unless kept on) | · (queued) | ● | ○ | · | ● |
| Undo, Copy (last text) | – | – | – | ○ | – | – | – |
| Cancel | – | ○ | – | – | – | – | – |
| Stop waiting | – | – | ○ | – | – | – | – |
| Keep on | – | ○ | – | – | – | – | – |
| Insert here / Copy / Retry | – | – | – | – | ● | ● | – |
| Language | ○ | – (show, don't offer) | – | · | · | – | – |
| Where (Auto / Phone) | · | – (show) | – | · | · | – | – |
| Mic input | ○ | ○ (switch mid-session works) | – | · | · | – | – |
| Tier | · | – (show) | – | · | · | – | – |
| Drafts (count / open) | ○ when any | – | – | ○ | ○ | (Back/Close) | – |

Reading it: while a session is active, the four settings are information,
not controls; `Done` and `Kept` need two buttons each, next to the text;
`Idle` is the only state where the settings are controls, and even there
only language and mic input are more than occasional.

## 3. Directions

Five distinct layouts. Each keeps what the audits settled: fixed height,
the latch mic, the `Finishing` ring, the password/incognito rules, the
polite live region without the timer, haptics only at transitions. All
five keep TalkBack order top-to-bottom, left-to-right, and keep every
action a real button (gestures only as shortcuts for a visible button).

Legend for the sketches: `( )` chip, `[ ]` key, `╭●╮` the mic, `━━━` the
level meter, greyed controls in `_underscores_`.

### A · Strip: one row for the session settings

The four settings become one uniform row of small chips (same shape, same
size, same disabled look) between the main area and the key row. The top
row keeps only `⌨` and the state action. The mic and status stay where
they are. Enter becomes a key box like `⌫`.

```
Idle                                              Recording
┌──────────────────────────────────────────────┐  ┌──────────────────────────────────────────────┐
│ ⌨                                    1 draft │  │ _⌨_                                   Cancel │
│  ╭────╮                                      │  │  ╭────╮  0:12 · butternut                    │
│  │ ●  │  Tap to dictate                      │  │  │ ■  │  ━━━━━━━━━━━━━━━━━━━━━━━━━░░░░░░░░░░░  │
│  ╰────╯                                      │  │  ╰────╯  Keep on                             │
│ (EN) (Auto) (Buds) (🔒 Personal)              │  │ _(EN) (Auto) (Buds) (🔒 Personal)_            │
│ [ ⌫ ]                                   [ ↵ ]│  │ _[ ⌫ ]_                                _[ ↵ ]_│
└──────────────────────────────────────────────┘  └──────────────────────────────────────────────┘
Drafts open
┌──────────────────────────────────────────────┐
│ ⌨                                       Back │
│ Deploy butternut after the kernel…  Insert Copy │
│ 5 min ago                                    │
│ Not transcribed · tap to transcribe and insert│
│ (EN) (Auto) (Buds) (🔒 Personal)              │
│ [ ⌫ ]                                   [ ↵ ]│
└──────────────────────────────────────────────┘
```

Rows: 40 + 124 + 40 + 48 (+ 8 padding) = 260. The mic still fits (80 dp
in 124).

- **Fixes**: the crowding and the four looks (§2.1); the "Phone" clash
  shrinks because the chips sit together and can be read as one group
  (`Auto` next to `Buds` reads as *where* and *which mic*); enter gets a
  key. The settings row is always in the same place and never changes
  width, so the state action on the right never wraps.
- **Costs**: `Cancel` stays top-right; the mic stays at the edge (F13
  open). Four rows make the panel busier at a glance than three. The
  drafts flow is unchanged apart from a visible `Insert`.
- **TalkBack**: unchanged semantics; the chips keep their
  `stateDescription`s. The strip reads as four consecutive toggles,
  which is clearer than today's scattered order.
- **Effort**: small. `Panel.kt` only: move `TierChip`, the language and
  where buttons into a `SessionStrip` composable with one chip style,
  turn `MicChip` into the same chip, give `KeyRow` an enter key box.
  Strings: "Keep on" (shorter), chip labels. Half a day plus the JVM
  label tests.

### B · States: each state shows only what it needs

The panel is rebuilt around the state. Row 1 is the status (what is
happening, two lines, with the level meter under it while recording).
Row 2 is the mic, **centred**, with one action slot on each side that
holds the two things that matter in that state. Row 3 is the settings
strip when idle, and a plain read-only summary (`EN · butternut · Galaxy
Buds · Personal`) while a session runs. Row 4 is the key row with `⌨` at
the left (where other keyboards put their switch key) and `⌫` `↵`
together at the right.

```
Idle                                              Recording
┌──────────────────────────────────────────────┐  ┌──────────────────────────────────────────────┐
│ Tap to dictate                     2 drafts ›│  │ 0:12 · butternut                             │
│                                              │  │ ━━━━━━━━━━━━━━━━━━━━━━━━━━━░░░░░░░░░░░░░░░░░ │
│                   ╭────╮                     │  │     Cancel        ╭────╮        Keep on      │
│                   │ ●  │                     │  │                   │ ■  │                      │
│                   ╰────╯                     │  │                   ╰────╯                      │
│ (EN) (Auto) (Buds) (🔒 Personal)              │  │ EN · butternut · Galaxy Buds · Personal       │
│ ⌨                               [ ⌫ ] [ ↵ ]  │  │ _⌨_                            _[ ⌫ ] [ ↵ ]_ │
└──────────────────────────────────────────────┘  └──────────────────────────────────────────────┘
Finishing                                         Done
┌──────────────────────────────────────────────┐  ┌──────────────────────────────────────────────┐
│ Finishing 2 of 3 · butternut                 │  │ Rebase the branch onto main and rerun the    │
│                                              │  │ eval check before opening the PR             │
│  Stop waiting     ╭────╮     ⌨ After typing  │  │      Undo         ╭────╮         Copy        │
│                   │ ◌  │                     │  │                   │ ●  │                      │
│                   ╰────╯                     │  │                   ╰────╯                      │
│ EN · butternut · Galaxy Buds · Personal       │  │ (EN) (Auto) (Buds) (🔒 Personal)              │
│ _⌨_                            _[ ⌫ ] [ ↵ ]_ │  │ ⌨                               [ ⌫ ] [ ↵ ]  │
└──────────────────────────────────────────────┘  └──────────────────────────────────────────────┘
Kept                                              Drafts open
┌──────────────────────────────────────────────┐  ┌──────────────────────────────────────────────┐
│ Saved as draft (field changed)     2 drafts ›│  │ Drafts · 2                             Close │
│ Deploy butternut after the kernel update, th…│  │ Deploy butternut after the ker…  Insert Copy │
│   Insert here     ╭────╮         Copy        │  │ 5 min ago                                    │
│                   │ ●  │                     │  │ Not transcribed                   Transcribe │
│                   ╰────╯                     │  │ 2 h ago                                      │
│ (EN) (Auto) (Buds) (🔒 Personal)              │  │ ابعت التقرير قبل الاجتماع …       Insert Copy │
│ ⌨                               [ ⌫ ] [ ↵ ]  │  │ ⌨                               [ ⌫ ] [ ↵ ]  │
└──────────────────────────────────────────────┘  └──────────────────────────────────────────────┘
Password field
┌──────────────────────────────────────────────┐
│ Password field: dictation off                │
│                                              │
│        ┌──────────────────────────┐          │
│        │     Switch keyboard      │          │
│        └──────────────────────────┘          │
│                                              │
│ ⌨                               [ ⌫ ] [ ↵ ]  │
└──────────────────────────────────────────────┘
Landscape, recording (914 × 226)
┌───────────────────────────────────────────────────────────────────────────────────────────────┐
│ 0:12 · butternut                                        EN · butternut · Galaxy Buds · Personal │
│ ━━━━━━━━━━━━━━━━━━━━━━━━━━━░░░░░░░░░░░░░░                                                      │
│        Cancel      ╭────╮      Keep on             Newest draft · 5 min ago                    │
│                    │ ■  │                          Deploy butternut after the kernel update,   │
│                    ╰────╯                          then check the cache                        │
│ _⌨_                                                                            _[ ⌫ ] [ ↵ ]_  │
└───────────────────────────────────────────────────────────────────────────────────────────────┘
```

Rows: 44 + 120 + 40 + 48 (+ 8) = 260. The mic's centre never moves between
states (the same 120 dp slot in every state, the list only replaces rows
1–3 together).

- **Fixes**: §2.1 (settings and actions separated; while active the
  settings are shown as text, as the 2026-11-24 note asked: the user
  sees *why* it says "on phone"), §2.4 (every urgent action is next to
  the mic, which is where the thumb already is; `Cancel` is on the left,
  `Keep on` on the right, so a one-handed user never crosses the mic to
  reach them), §2.5 (enter is a key; `⌨` sits where Gboard's switch key
  is; the status row has fixed height, so notices no longer move the
  text; password fields get one big useful button), §2.3 in part
  (`Insert` is visible on every row, `Transcribe` on untranscribed rows,
  the list closes on insert and when a recording starts, and a tap on
  the mic from the list starts a dictation without `Back`). Landscape
  puts the settings and the newest draft in the otherwise empty right
  half.
- **Costs**: the mic moves from the left edge to the centre; a left-handed
  user gets the same deal as a right-handed one, which is neither better
  nor worse than today. The flanking actions are text buttons with no
  box, so their hit area must be the full 110 dp slot (easy in Compose).
  `Keep on` is one word, which needs its `stateDescription` to carry
  the meaning. Drafts are still a list the user opens; the newest one is
  not visible from idle (that is what D adds).
- **TalkBack**: the status row stays the live region. The flanking
  actions come right after the mic in traversal, which matches how a
  sighted user finds them. The read-only summary is plain text with a
  content description ("Session: English, butternut, Galaxy Buds,
  Personal"), not four disabled buttons, so TalkBack stops reading
  "disabled" four times per recording.
- **Effort**: medium. `Panel()`, `Main()` and `Status()` in `Panel.kt`
  are replaced by `StatusRow`, `MicRow(left, mic, right)`,
  `SessionStrip | SessionSummary` and `KeyRow`; `PendingList` gains the
  `Insert`/`Transcribe` buttons. `PanelModel`/`PanelActions` and the
  session are untouched (the list-closing needs `showDrafts` to react to
  `insert`/`retry`/`Recording`, the N13 fix). About two days, plus a
  device check in landscape.

### C · Sheet: progressive disclosure

Only what every burst needs stays on the panel: `⌨`, the language (the
one setting toggled daily, EN/AR), the mic, `⌫`, `↵`. The other three
settings collapse into one **summary button** (`Auto · Buds · Personal ▾`)
that opens an in-panel sheet with labelled rows and two-way segmented
controls, plus the drafts entry. The sheet lives inside the 260 dp (no
popup window: IME windows and popups do not mix well).

```
Idle (closed)                                     Idle, sheet open
┌──────────────────────────────────────────────┐  ┌──────────────────────────────────────────────┐
│ ⌨   EN   Auto · Buds · Personal ▾     1 draft│  │ ⌨   EN   Auto · Buds · Personal ▾     1 draft│
│  ╭────╮                                      │  │ Session                                 Done │
│  │ ●  │  Tap to dictate                      │  │ Language              [EN│AR]                │
│  ╰────╯                                      │  │ Transcribe            [Auto│On phone]        │
│                                              │  │ Microphone            [Galaxy Buds│Phone mic]│
│                                              │  │ Tier                  [Personal│Work]        │
│ [ ⌫ ]                                   [ ↵ ]│  │ 1 draft ›                                    │
└──────────────────────────────────────────────┘  └──────────────────────────────────────────────┘
Recording                                         Drafts open
┌──────────────────────────────────────────────┐  ┌──────────────────────────────────────────────┐
│ _⌨   EN   Auto · Buds · Personal ▾_   Cancel │  │ ⌨   EN   Auto · Buds · Personal ▾       Back │
│  ╭────╮  0:12 · butternut                    │  │ Deploy butternut after the ker…  Insert Copy │
│  │ ■  │  ━━━━━━━━━━━━━━━━━━━━━━━━━░░░░░░░░░░░  │  │ 5 min ago                                    │
│  ╰────╯  Keep on                             │  │ Not transcribed · tap to transcribe and insert│
│                                              │  │ 2 h ago                                      │
│ _[ ⌫ ]_                                _[ ↵ ]_│  │ [ ⌫ ]                                   [ ↵ ]│
└──────────────────────────────────────────────┘  └──────────────────────────────────────────────┘
```

- **Fixes**: the panel is the calmest of the five at rest: one glyph,
  one word, one summary, the mic, two keys. The sheet gives every setting
  a label ("Transcribe", "Microphone"), which dissolves the "Phone" clash
  (§2.2) better than any relabelling. Segmented controls show both
  values, so the user sees what a tap would do before tapping.
- **Costs**: where, mic input and tier cost two taps instead of one
  (open, pick; the sheet closes itself after a pick to keep it at two).
  Mic input is a daily toggle for this user, so that is felt. **It moves
  the tier chip out of the top row**, against the 2026-11-25 decision
  (§5.8a: "always visible in Pollen's top row"); the tier stays visible
  as a word in the summary, but the flip is one tap deeper. Discoverability
  of the sheet depends on the `▾`. The drafts list stays a mode.
- **TalkBack**: the summary button needs a description that reads the
  three values and says it opens settings. The sheet must take focus
  when it opens and return it to the summary button on `Done`
  (`focusRequester`, `Modifier.semantics { paneTitle = "Session" }`),
  else TalkBack users do not know it opened. Segmented controls are
  `selectableGroup`s with `Role.RadioButton`.
- **Effort**: medium. A `SessionSheet` composable (about 120 lines) with
  focus handling, `TopRow` rewrite, `Where`/`MicMode` rendered as
  segmented pairs. Two days; the focus handling is the part that needs a
  device with TalkBack on.

### D · Tray: the newest draft peeks in a fixed message slot

Drafts leave the top row. A **message slot** (40 dp, between the main
area and the keys) is always reserved. When pending drafts exist and the
panel is not active, it shows the newest draft's first line with
`Insert` and `⌄`; otherwise it shows the notice ("Copied", errors, the
no-profile hint), which today lands inside the status column and moves
it (§2.5); otherwise it is empty. `⌄` (or the text) opens a **tray** over
the main area with the whole list, `Not now` (hides the peek until a new
draft appears) and `Close`. The settings are uniform chips in the top
row (as in A, but up there, since the slot takes the strip's place).

```
Idle, one draft pending                           Recording
┌──────────────────────────────────────────────┐  ┌──────────────────────────────────────────────┐
│ ⌨  (EN) (Auto) (Buds) (🔒 Personal)           │  │ _⌨  (EN) (Auto) (Buds) (🔒 Personal)_  Cancel │
│  ╭────╮                                      │  │  ╭────╮  0:12 · butternut                    │
│  │ ●  │  Tap to dictate                      │  │  │ ■  │  ━━━━━━━━━━━━━━━━━━━━━━━━━░░░░░░░░░░░  │
│  ╰────╯                                      │  │  ╰────╯  Keep on                             │
│ ─────────────────────────────────────────────│  │ ─────────────────────────────────────────────│
│ “Deploy butternut after the ke…” · 5 min  Insert ⌄│  │                                              │
│ [ ⌫ ]                                   [ ↵ ]│  │ _[ ⌫ ]_                                _[ ↵ ]_│
└──────────────────────────────────────────────┘  └──────────────────────────────────────────────┘
Tray open                                         Done, after Copy
┌──────────────────────────────────────────────┐  ┌──────────────────────────────────────────────┐
│ ⌨  (EN) (Auto) (Buds) (🔒 Personal)           │  │ ⌨  (EN) (Auto) (Buds) (🔒 Personal)           │
│ Drafts · 2                   Not now   Close │  │  ╭────╮  Rebase the branch onto main and     │
│ Deploy butternut after the ker…  Insert Copy │  │  │ ●  │  rerun the eval check before openi…  │
│ 5 min ago                                    │  │  ╰────╯  Undo   Copy                         │
│ Not transcribed                   Transcribe │  │ ─────────────────────────────────────────────│
│ 2 h ago                                      │  │ Copied                                       │
│ [ ⌫ ]                                   [ ↵ ]│  │ [ ⌫ ]                                   [ ↵ ]│
└──────────────────────────────────────────────┘  └──────────────────────────────────────────────┘
```

Rows: 44 + 120 + 40 + 48 (+ 8) = 260.

- **Fixes**: §2.3 almost entirely. The newest draft is one tap from
  insertion in every idle moment, with its text visible, and it stays
  visible after the user moved to another field (today it survives only
  as a count). The list is a tray over the panel, not a mode: the keys
  stay, `Close` is where `Not now` is. `Not now` is the first way to
  make a draft stop nagging without discarding it. Notices get a fixed
  home, so the status line never jumps.
- **Costs**: the top row is as full as today minus the drafts button (it
  fits at 411 dp with 32 dp chips; at 360 dp the `Personal` chip would
  need to drop its word for the lock, or the row scrolls). The slot's
  40 dp are empty most of the time (no drafts, no notice), which is the
  price of fixed geometry. The peek shows one line only. The `⌄` glyph
  needs an icon.
- **TalkBack**: the peek is one row with merged semantics ("Draft from
  5 minutes ago: Deploy butternut…; actions: Insert, Copy, More") and
  custom accessibility actions; the tray takes focus like C's sheet.
  Notices in the slot are the live region, so "Copied" is announced
  without a separate hidden text.
- **Effort**: medium. `MessageSlot` and `DraftsTray` composables in
  `Panel.kt`; `PanelModel` gains `dismissedDrafts: Set<String>` (or a
  `hiddenUntilNew` timestamp) owned by `DictationIme`; the notice moves
  from the status column to the slot. Two days.

### E · Bar: the mic is the thumb row

The circle goes away. The mic is a **wide bar** in the bottom row between
`⌫` and `↵`, a space bar's worth of target: the thumb lands on it anywhere,
in either orientation, without looking. Recording turns the bar red with
`■ Stop · 0:12`; finishing greys it with a spinner. The main area is
status and actions only. The settings are uniform chips in the top row,
with the state action on the right.

```
Idle                                              Recording
┌──────────────────────────────────────────────┐  ┌──────────────────────────────────────────────┐
│ ⌨  (EN) (Auto) (Buds) (🔒 Personal)   2 drafts│  │ _⌨  (EN) (Auto) (Buds) (🔒 Personal)_  Cancel │
│                                              │  │ 0:12 · butternut                             │
│ Tap to dictate                               │  │ ━━━━━━━━━━━━━━━━━━━━━━━━━━━░░░░░░░░░░░░░░░░░ │
│                                              │  │ Keep on                                      │
│                                              │  │                                              │
│ [⌫]  ╭────────────  ● Dictate  ───────────╮ [↵]│  │ [⌫]  ╭──────────  ■ Stop · 0:12  ─────────╮ [↵]│
│      ╰────────────────────────────────────╯     │  │      ╰────────────────────────────────────╯     │
└──────────────────────────────────────────────┘  └──────────────────────────────────────────────┘
Drafts open                                       Landscape, recording (914 × 226)
┌──────────────────────────────────────────────┐  ┌──────────────────────────────────────────────────────┐
│ ⌨  (EN) (Auto) (Buds) (🔒 Personal)      Back │  │ _⌨  (EN) (Auto) (Buds) (🔒 Personal)_          Cancel │
│ Deploy butternut after the ker…  Insert Copy │  │ 0:12 · butternut                                     │
│ 5 min ago                                    │  │ ━━━━━━━━━━━━━━━━━━━░░░░░░░░                           │
│ Not transcribed                   Transcribe │  │ Keep on                                              │
│ 2 h ago                                      │  │ [⌫]  ╭────────────────  ■ Stop · 0:12  ────────────╮ [↵]│
│ [⌫]  ╭────────────  ● Dictate  ───────────╮ [↵]│  │      ╰──────────────────────────────────────────────╯   │
└──────────────────────────────────────────────┘  └──────────────────────────────────────────────────────┘
```

Rows: 44 + 112 + 56 (+ 8) = 220, leaving 40 dp of slack the main area
absorbs (or the panel shrinks to 220 dp: it is the only direction where
that is free).

- **Fixes**: reach (§2.4) more than any other: start, stop, delete and
  send are all in the bottom 56 dp. Landscape stops being a portrait
  layout turned sideways. The drafts list keeps the mic: a tap on the
  bar from the list starts a dictation and closes it. The bar's label
  says what a tap does (`Dictate`, `Stop`), which the circle's `●`/`■`
  only implies.
- **Costs**: a wide red bar is the loudest element Pollen would have
  (the circle at 80 dp is already the only filled element; the bar is
  three times its area). Accidental starts when reaching for `↵` or `⌫`
  need a 12 dp gap and a 150 ms press threshold. The circle is Pollen's
  silhouette in the audits and the icon work; the bar loses it. Status
  and actions float in the main area with nothing to anchor them.
  Cancel stays top-right unless it joins the bar row, where there is no
  room.
- **TalkBack**: simplest of the five: one button whose description
  changes ("Start dictation" / "Stop recording") and a state description
  while recording, as today. The bar's `Dictate` label is the content
  description, so nothing is hidden from TalkBack.
- **Effort**: medium. `MicBar` replaces `MicButton` (the haptics, the
  spinner and the semantics carry over), `KeyRow` becomes the bar row,
  `Main` loses the mic. One and a half days, plus the landscape check.

## 4. Recommendation

**Pick B (States), and take D's draft peek into it.** The peek goes in
the **status row**, not in a slot of its own: when idle with a pending
draft, row 1 shows the newest draft's first line, its age, `Insert` and
`N drafts ›` instead of "Tap to dictate" (which carries no information),
so row 3 keeps the settings chips reachable whatever is pending. `Not now`
in the drafts view hides a draft from the peek until a new one appears.
Notices ("Copied", errors) take the status row's second line. Every row
has one job:

| Row | Idle | Active | Done / Kept | Drafts open |
|---|---|---|---|---|
| 1 status | "Tap to dictate" · `N drafts ›`, or the newest draft's peek · Insert · `N drafts ›` | timer · engine, meter | the text / the reason (+ notice) | "Drafts · N" · Not now · Close |
| 2 mic | centred mic | Cancel · mic · Keep on / Stop waiting · ◌ · After typing | Undo · mic · Copy / Insert · mic · Copy | the list (rows 1–3) |
| 3 strip | settings chips | summary text (mic part still tappable) | settings chips | |
| 4 keys | ⌨ · ⌫ ↵ | greyed | ⌨ · ⌫ ↵ | ⌨ · ⌫ ↵ |

Why B over the others:

- It is the only direction that fixes both halves of the critique at
  once: the settings/actions split (§2.1) and reach (§2.4). A moves the
  settings but leaves the urgent actions in the corner; E fixes reach
  but makes the panel louder than this user wants; C trades a daily
  toggle (mic input) for calm and crosses a decision already taken.
- Its per-state rule ("two actions, next to the mic") is a rule the
  next feature can follow (idea 3's `⌫ word`, idea 8's `Tidy` go in a
  flanking slot or the key row; a voice-diary entry point, if one ever
  lands in the keyboard, would be a chip in row 3). The other directions
  leave the next feature looking for a home in the top row again.
- Its cost is the lowest of the medium-effort ones: no new model state
  (B alone), one composable per row, and the session untouched.
- D's peek is cheap to add on top (one `Set<String>` in the IME) and is
  what makes the drafts flow one tap instead of three.

If the user wants a smaller first step, **A** is the same idea with the
rows kept in place: it can ship in half a day, and B can replace it
without throwing the strip away (B reuses `SessionStrip`).

Not recommended as the base: **C** (two taps for the mic input, and the
tier chip decision would have to be reopened) and **E** (reach is real,
but it changes the one thing that is already right: a calm circle).
E's bar is worth revisiting only if the user finds the centred circle
still too far from the thumb on the device; a handedness setting
(mic in the left or right slot of row 2) is the smaller answer to that.

## 5. Independent improvements, any direction

Small, separable, in rough value order. Items marked *open* were already
proposed in an audit and are listed only so they are not forgotten.

1. **Relabel the where toggle** `Auto / Phone` → `Auto / On phone`, and
   drop the emoji from the mic chip: `Galaxy Buds`, `Phone mic`,
   `Phone mic · kept` (pinned). "Phone" then never stands alone. The
   TalkBack descriptions already say the rest.
2. **Enter as a key box** like `⌫` (same height, 56–72 dp wide, `↵` or
   the action word), so the key row reads as two keys.
3. **`Keep on`** instead of "Keep recording in background", with the
   explanation in the `stateDescription` (already there) and, when on,
   `✓ Keeps on` in the status line's engine slot rather than a second
   line.
4. **Insert on every draft row** as a visible button, `Transcribe` on
   untranscribed rows; keep tap-to-insert as the shortcut.
5. **The list closes** on insert, retry and when a recording starts (N13,
   *open*).
6. **`Not now` on the drafts offer** (hide until a new draft appears) and
   **Discard** from the keyboard, long-press or a trailing `⋯`, with the
   5 s Undo the app will get (F20, *open*). Both need only
   `DraftStore.update` as `MainActivity.discard` does.
7. **Fixed status geometry**: the status line gets a fixed 2-line slot
   and notices a fixed 1-line slot (or the message slot of D), so text
   never jumps when a notice appears.
8. **Password fields**: one big `Switch keyboard` button in the mic's
   place (B's frame), whatever the direction.
9. **Cancel undo**: a 5 s `Undo` chip after Cancel while recording (F8,
   *open*; `Stop waiting` already covers finishing).
10. **Landscape**: two columns (mic and actions left, settings and the
    newest draft right) for any direction that keeps the circle; E gets
    it for free.
11. **Vector icons** for `⌨`, `●`/`■`, `⌫`, `↵`, the lock and the headset
    (F24, *open*); it removes the OEM emoji lottery visible in the
    screenshot's `⌨`.
12. **Font scale check**: every direction above fits 411 dp at scale 1.0;
    at 1.3 the settings strip needs the chips to drop to `EN · Auto · Buds
    · 🔒` (lock only), or the tier chip to go lock-only at any scale
    (`🔒` = Personal, ink outline = Work, with the word in the description).
    Worth deciding before implementation, since the user's phone is at
    scale 1.0 today.
13. **Per-app memory** of language and mic input (N10, idea 6, *open*)
    makes the two daily toggles rare, which makes C's cost small and B's
    strip mostly informational; it is the change that most reduces taps
    whatever the layout.

## 6. Already settled, not re-proposed

- Fixed panel height (F3): every direction keeps 260 dp; E could shrink
  to 220 dp but need not.
- The tier chip always visible (2026-11-25 §5.8a): A, B, D and E keep
  it in a row of chips; C demotes it to a word in the summary and is
  marked as such.
- `Stop waiting` instead of Cancel while finishing (F8/N4): kept
  everywhere, and in B it moves next to the spinner.
- The queued keyboard switch (`⌨ After typing`, F2): kept; in B it is
  the right-hand action while finishing.
- The no-speech countdown, Keep on as a toggle not a mode, haptics only
  at transitions, the polite live region without the timer: unchanged.
- Hiding the tier chip when the app is on neither list (rejected in
  §5.8a): not proposed.
- Varying the panel height per state (rejected by F3): not proposed.
- The voice diary (`voice-diary-design`): it touches the keyboard only
  to refuse dictation in the diary's own field (`FieldKind.DIARY`, same
  frame as the password state). No direction adds a diary entry point to
  the keyboard; the Pollen app's Diary home is where that lives, so the
  layouts above do not collide with that branch.

## 7. Questions for the user

1. Direction: B with D's slot (the pick), A as a stepping stone, or
   another?
2. Mic position in B: centred, or a left/right handedness setting from
   the start?
3. Tier chip at small widths: keep the word, or lock-only with the
   outline carrying "Work" (§5.12)?
4. Should discarding a draft be possible from the keyboard (§5.6), or
   stay an app-only action?
