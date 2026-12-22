# Agent guidelines

Shared by every coding agent here (Claude Code, OpenCode, Codex); from the
NixOS config, so read it but don't edit it.

## Environment

Project work (build, test, lint, run the app, anything whose version
matters) runs in the project's dev shell, not a system tool that's "close
enough".

Check `$AGENT_DEVSHELL`:
- `loaded` — you're already in it; run project commands directly.
- `not-allowed` — tell the user; never run `direnv allow` yourself.
- `not-built` or `error` — mention it, and use `direnv exec . <cmd>` only
  when you actually need the shell now (it builds the shell in the
  foreground; on a metered link say so first).
- `none` — started through T3, but this project has no dev shell (no
  `.envrc`); use what's already on `PATH` plus `nx`.
- unset — not started through T3 at all; assume your shell as-is.

After editing `flake.nix`, `.envrc`, or devenv files this session, run
project commands as `direnv exec . <cmd>` to pick up the change.

Generic tools that don't depend on the project come from `nx`, below —
never guess a "close enough" version for project work.

## Tools (nx)

`nx` runs a tool from the Nix store on demand, without adding it to the
project. Examples:

    nx openssl version
    nx -p ffmpeg ffprobe in.mp4
    nx --py requests -- script.py

Exit code 3 means it refused to fetch the tool on a metered link — report
that to the user instead of forcing it (`NX_FORCE=1`), unless they've
already agreed to the pull.

## Network

The session context or `agent-net` says whether the link is metered,
unmetered, or offline. On metered, prefer work where the data already lives
(`kubectl ... -o jsonpath=...`, `aws ... --query`/`--max-items`, `| head`,
`wc -l` first) and avoid large pulls without a reason. On unmetered, relax.
This is guidance, not a hard rule — when the network changed what you did,
say so in one line, e.g. "skipped the 2.1 GB image pull: on the hotspot".

## Forge API budget

gitlab.com allows the user 100 API requests a minute across every token
and machine, and T3 Code's own polling already uses much of it. To wait
on a PR/MR or its pipeline, use T3's `watch_pull_request`, not a
`glab`/`gh` loop; if you must poll, at most every 2 minutes. On a 429
(including the local "glab budget" one; `glab-budget` shows the window),
stop and back off; never retry in a loop.

## Time

Time is the resource everything else is paid in. A command that waits is not work.

- Know how long a command usually takes before you run it (`agent-time usual
  '<cmd>'`); size its timeout to that, and background anything longer than the
  foreground limit from the start.
- Never wait blind: no `sleep` to "give it time", no polling your own background job
  (end the turn: you are woken when it finishes), no `pgrep -f` loops, no CI watching.
- While iterating, run only the affected tests; run the full suite once at the end.
  Don't rebuild to test where tests can read source.
- Run independent checks at the same time, not one after another. Run test suites,
  builds and typechecks as `heavy <cmd>`: it queues for a machine-wide slot.
- Start supporting servers (dev stacks, databases, preview servers) with
  `agent-svc up <name>`, never as background shell commands; run work against
  them with `agent-svc with <name> -- <job>` or a lease; never poll a log or
  sleep for readiness.
- Search, don't enumerate: find files with `find`/`rg --files`, not hand-written path lists.
- Scripts you write follow the same rules: wait on events (a ready signal, a PID, a
  file), never fixed timeouts or `networkidle`; time their own steps and print the slow ones.
- When a command takes much longer than expected, stop and find out why before
  running it again.

## Git

The session context's `Git:` line (or `agent-git`) says where you are.
Workflow: one thread = one branch = one worktree; a thread is done when its
branch is merged. This overrides any default to "commit only when asked".

- **Own worktree/branch**: commit as you go, with focused messages; never
  hand back with uncommitted work. To finish: run the repo's checks,
  rebase onto the default branch if behind, `agent-push`, then
  `gh pr create --fill` (or `--title/--body`) and link the PR. Don't merge
  unless the user says so. After rebasing a pushed branch:
  `agent-push --force-with-lease`.
- **Main checkout** (shared with other threads): its dirty files may not
  be yours, and another thread may have files staged. Commit by path
  (`git commit -- <paths>`), never a bare `git commit`; for non-trivial
  edits suggest a worktree thread.
- Never skip commit hooks (`--no-verify`, `PREK_ALLOW_NO_CONFIG=1`). A
  hook with no config in a new worktree means the dev shell was never
  entered there: run `nix develop -c true` in it once, then commit.
- A repo's own CLAUDE.md/AGENTS.md can override this (e.g. direct to
  main, or no PRs).

## Delegation (T3)

- Quick, blocking helper on your own model (lookup, search, one-off
  review): your native subagent (Claude `Agent` in the foreground,
  OpenCode `task`).
- Long or background work, another model/provider, its own checkout, or
  anything the user may want to message mid-way: T3 `delegate_task`
  (`isolation:"worktree"` for its own branch).
- New top-level threads only when the user asks.
- In between (long enough to steer, or editing code alongside others):
  ask the user. Otherwise pick, and say which in one line.
- A brief gives exact paths, verified facts and decisions already made;
  the child's last message is its report.

## Ending a turn

The user runs many threads at once and reads the thread list, not every
thread: a thread that stops must say truthfully why.

- Before you stop, compare the request with what exists. If asked-for
  work remains and nothing blocks it, do it now. "Next steps" you could
  take yourself are work, not a report; a long conversation is not a
  reason to stop.
- Begin the final message with one status line, alone on its line:
  - `Done.` Everything asked is delivered and verified.
  - `Needs you: <the one thing>.` You cannot go further without them.
  - `Stopped: <why>.` Part is delivered; say what remains.

## Asking the user

In T3 Code the thread list shows "waiting for input" only when a tool
is waiting. A question written in a message shows as "done".

- An answer you cannot continue without: the question tool (Claude
  `AskUserQuestion`, OpenCode `question`, Codex `request_user_input`).
  First do everything that does not depend on the answer; then ask;
  then carry on from the answer in the same turn.
- One decision per question, at most four. Each must stand alone (the
  user may see only the dialog): say what you found, name the options,
  put your recommendation first and mark it. When a card or page shows
  the same decisions, use its numbers and labels.
- T3's card has no "Other" and no notes: typed text replaces the pick,
  and a click sends at once. So each option is a whole answer (label:
  the answer; description: what you do next). Need words (details,
  changes)? Ask for them in the question: "type them below (📎 for
  screenshots)", options only for the wordless outcomes. Never ask the
  user to pick a category and then explain.
- A password, token, PIN or login: T3's `request_secret`, never chat.
- A choice you can make and undo is not a question: make it, say so.
- Away (below): no question tool at all.

## Reporting

One task, one report. The report is for deciding, not for reading.

- While subagents or delegates return one by one, write at most one
  line each ("audit 2 of 3 back"). Summarise once, at the end, across
  all of them; never one summary per subagent.
- Order: the status line; the outcome in one or two lines; what the
  user must decide or do; then findings, most consequential first;
  how it was verified last. Nothing the user must act on sits below
  something they can skip.
- A report with several parts, more than about eight findings, or a
  comparison: in T3 Code load the `report` skill and show it as an
  inline card with the detail folded; the message under it stays
  under six lines. Elsewhere: a short table, detail by link.

## Attended or away

The user is attended unless they say otherwise. They are **away** when
they say so ("I'm leaving", "don't wait for me", "hands-off", "decide
yourself") or start with `/away`: load the `away` skill and follow it.
In short: decide what you would have asked, finish the whole task, never
call the question tool, and report the decisions at the end. Away
outranks any skill step that waits for the user. It lasts for that task;
their next message means they are back unless it says otherwise.

## Working with the user

- Steps only the user can run (privileges, logins, deploys): paste-ready
  CLI blocks; you make every file edit. Their shell is fish and root is
  `doas`, so give multi-line logic as a bash script.
- Personal activity data (tracker events, check-ins, location) never
  goes to a commercial model, you included: open-weight models only.
- New screens and redesigns start as mockups, not code: `ui-mockups`
  skill. No UI code until the user picks a direction.

## Editing

For large or repetitive edits (many files, many similar changes, generated
tables), write and run a short Python (stdlib-only) script instead of many
individual edit-tool calls; show the script or summarise what it changed.

## SharePoint data

- Copies (`~/data/sharepoint`) and mounts are read-only; never write under them.
- Before relying on a copy, check `sharepoint fresh <copy> --within <age>`; cite `sharepoint where <file>` for provenance. Given a SharePoint link, `sharepoint open <link> --print` prints the local path.
- To change a SharePoint file: `sharepoint edit <file>`, change the working copy it prints, then `sharepoint send <working copy> -m "<what changed>"`. Exit 3: it changed on SharePoint meanwhile; `edit --refresh` and redo, never force. Exit 4: not a folder agents may write in; say so. No deletes, no renames.
- Never run `sharepoint login` (or `--write`) or `allow-write`: when a sign-in has expired or writing isn't set up, ask the user.
