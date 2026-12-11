# T3 Code: ideas to patch locally, then send upstream

Collect improvements to T3 Code here as we hit them. Once a few have piled
up: patch them into our T3 build, use them for a while on butternut, then
open upstream PRs (one per idea).

Each entry: what goes wrong (with the thread or screenshot that showed it),
the change, where in T3's source, and status (`idea` → `patched locally` →
`PR #…` → `merged in <version>`).

Source paths are from the 0.1.13 bundle's source maps
(`/nix/store/*-t3code-0.1.13/libexec/t3code/apps/server/dist/client/assets/*.map`,
the `sourcesContent` field). Use them to find the right place before cloning
upstream.

## Ideas

### 1. Question card: let a note go with a picked option — `idea`

- **What goes wrong:** typed text in the composer *replaces* the picked
  option (`customAnswerActive` clears the selection), and clicking a
  single-choice option sends after 200 ms. So "pick 2, and also …" can't
  be said. Claude Code's terminal dialog has Other and per-option notes;
  agents trained on it write "choose Other / add notes" (thread for !240,
  build 6649, 2026-12-03). The guidelines work around it
  (`f7c1af9`), but the card should support it.
- **Change:** picking an option and typing text sends both: the option as
  the answer, the text as its note (Claude's `annotations[question].notes`;
  for Codex/OpenCode, append it to the answer). No auto-send once the
  composer has text, or once the user starts typing; Enter sends.
- **Where:** `src/components/chat/ComposerPendingUserInputPanel.tsx`
  (`customAnswerActive`, `handleOptionSelection` auto-advance),
  `src/components/chat/usePendingThreadRequests.ts` (answer building),
  `packages/client-runtime/src/state/pendingUserInput.ts`
  (`resolvePendingUserInputAnswer`, `buildPendingUserInputAnswers`).

### 2. Question card: show the free-text answer as a row — `idea`

- **What goes wrong:** the only sign that you can answer in your own words
  is the composer placeholder ("Type your own answer, or leave this blank
  to use the selected option"), which sits below the card and is easy to
  miss. The user didn't see it (2026-12-03).
- **Change:** a last row in the option list, "Type your own answer…",
  with the next number key (e.g. `5`), which focuses the composer.
  Hidden when `allowCustomAnswer === false`.
- **Where:** `ComposerPendingUserInputPanel.tsx` (option list, digit
  shortcut handler).

### 3. Question card: tell agents what the card can do — `idea`

- **What goes wrong:** the agent can't tell T3's card from Claude Code's
  terminal dialog, so it writes instructions for the wrong UI.
- **Change:** T3 already adds its own guidance to the session (pull-request
  and orchestration notes). Add one line about the question card: no
  Other, no notes (until idea 1), typed text replaces the pick, a click
  sends, the paperclip attaches files. Then our guideline line can go.
- **Where:** the server's provider session prompt (`apps/server`); find
  it by searching the bundle for "pull_request_linking".

### 4. Android app: selected chat text gets no app actions (Speak, Translate) — `idea`

- **What goes wrong:** in the T3 Code Android app (2.5.0), selecting text in
  a message shows only the library's copy items, none of the apps that
  offer `ACTION_PROCESS_TEXT`: Pollen's Speak, Translate, Claude, etc. The
  same apps do show in Chrome (Pollen Speak thread, 2026-12-07; Speak
  appears in the system's PROCESS_TEXT list on the phone).
- **Cause:** messages render through Software Mansion's
  `react-native-enriched-markdown`. `EnrichedMarkdown` builds its inner
  text views itself (`SegmentViewCreators.createTextView` →
  `EnrichedMarkdownInternalText(context)`) and never gives them an ID.
  Android adds the text actions only when `TextView.canProcessText()`
  holds, which starts with `if (getId() == View.NO_ID) return false`
  (AOSP `frameworks/base/core/java/android/widget/TextView.java`).
- **Change (upstream: the library):** give each internal text view an ID
  (`id = View.generateViewId()` in `createTextView`, or in
  `EnrichedMarkdownInternalText`'s init). The library's selection callback
  (`utils/text/view/SelectionActionMode.kt`) already keeps the system's
  items, so nothing else should be needed. T3 then picks it up with a
  library bump.
- **Where:** `packages/react-native-enriched-markdown/android/src/main/java/com/swmansion/enriched/markdown/segments/SegmentViewCreators.kt`
  in software-mansion/react-native-enriched-markdown.

## Patching locally

T3 comes prebuilt from `llm-agents` (`inputs.llm-agents.packages.<system>.t3code`,
used in `features/agent-t3code.nix` and `features/t3code.nix`), so it hits
cache.numtide.com. A source patch means building T3 ourselves:

1. Fork upstream, one branch per idea, rebased on the tag `llm-agents` pins.
2. Package override in this repo, e.g. `t3code.overrideAttrs { patches = [ … ]; }`
   if llm-agents builds from source, or our own build from the fork if it
   repackages a release. Check llm-agents' `packages/t3code` first.
3. Build on butternut only (`buildOnTarget`); hazel substitutes from
   butternut's cache. Keep the override behind an option
   (`t3code.localPatches`), off by default, so a broken patch falls back to
   the cached build.
4. Run the T3 VM checks (`modules/checks/t3code-vm.nix`,
   `t3code-host-vm.nix`) with the patched build.
5. After using it for a while: open the upstream PR, link it here, and drop
   the patch once a release carries it.

Not started. Do it once 3–4 ideas are listed here, or when one blocks work.
