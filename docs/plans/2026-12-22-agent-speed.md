# Agent speed: the machine-wide part

**Status:** built 2026-12-22 (branch `agent-speed`), from routelab's
`docs/plans/2026-12-22-agent-speed-design.md` §3, §6, §7 and §8, approved by
the owner the same day (D1: block the clear-cut cases from day one; D2:
`heavy` uses half the cores; D3: `agent-time` lives here). Evidence: routelab
`docs/plans/2026-12-22-agent-time-waste-analysis.md`.

Code: `modules/nixos/features/agent-speed.nix` + `agent-speed/` (stdlib
Python, tests in `agent-speed/tests`, run by `checks.agent-speed`).

## What runs where

| Piece | What it does |
| --- | --- |
| Guidelines "Time" section | `agent-env/guidelines.md`: every agent (Claude, OpenCode, Codex) reads it. §7 verbatim, plus `agent-time usual` and `heavy` |
| `agent-guard pre` (PreToolUse, `Bash`) | **Blocks** (exit 2, replacement in the message): foreground `sleep` > 5 s; `pgrep -f` in an `until`/`while` loop; `gh pr checks --watch`, `gh run watch`, `glab ci status --live`, CI polling loops. **Warns** (additionalContext): other foreground polling loops (a `timeout`-bounded one with ≤ 2 s sleeps passes); the same full test command within 10 min (`AGENT_GUARD_RERUN_MIN`) with no edit, `git pull/rebase/…` since; build-then-test chains; test/build/typecheck outside `heavy` while slots are busy; the old `flock …heavy.lock` |
| `agent-guard post` (PostToolUse, `Bash\|Write\|Edit\|MultiEdit`) | A Bash call over 3× its usual duration (and 10 s over it), or over 60 s with none on record: context naming both. Duration from the payload's `duration_ms`, else the PreToolUse timestamp keyed on `tool_use_id`. Write/Edit adding `waitForTimeout`, `networkidle` (anywhere), `time.sleep(≥1)` or `setTimeout(…, ≥1000)` (scripts, harnesses, tests only): context with the line and the event to wait on |
| `heavy <cmd>` / `heavy -c '<shell>'` | Counting semaphore over flock'd slot files in `/run/agent-heavy` (tmpfiles, 1777: every user's agents share it). Slots: `nproc / 2` (10 here), `HEAVY_SLOTS` overrides. All busy: one thread blocks per slot, first grant wins, no polling. Logs queue and run time |
| `agent-time` | Port of routelab's `analyze.py` + `report.py` (rules unchanged): `scan [days]`, `report [--patterns \| --detail ID]`, `usual '<cmd>'`, `dashboard` |
| `agent-time.timer` (user) | 03:30 nightly, `scan 3`, pushes to GreptimeDB when `preferences.agents.time.greptimeUrl` is set |
| `agent-time.json` | Grafana dashboard (Prometheus-type datasource on GreptimeDB): avoidable minutes per pattern per day, top sessions, full-suite and build counts, heavy queue time, hook blocks and warnings per day. Path: `agent-time dashboard` |

State: `~/.local/state/agent-time/` — `sessions.jsonl` (command text, 0600,
never leaves the machine), `daily.jsonl` (the only thing pushed: per-day
aggregates, session ids, project dir names and titles), `usual-durations.json`,
`hooks.jsonl` and `heavy.jsonl` (no command text in the hook log). Per-session
hook state: `$XDG_RUNTIME_DIR/agent-guard/`.

Hooks never fail a tool call on their own error (any exception exits 0).
Latency: about 30–38 ms median per call on a busy butternut, of which ≈17 ms
is Python's start; only Bash, Write and Edit calls pay it (matched groups,
`preferences.agents.claudeToolHooks`).

## Decision: no auto-wrapping through `updatedInput`

Claude Code 2.1.332 honours `updatedInput` from a PreToolUse hook (it also
takes `additionalContext`). The guard still doesn't rewrite commands into
`heavy …`:

- The command the user approves and the permission rules match would no
  longer be the one that runs.
- Agent commands are compound (`cd x && pnpm build && vitest …`, loops,
  pipes); wrapping the whole line holds a slot through the cheap parts, and
  wrapping pieces needs a shell parser.
- Queue time would eat the foreground timeout silently: the agent sized its
  timeout for the job, not the queue.
- A backgrounded dev server or watcher would hold a slot for hours.

Instead the guideline says to use `heavy`, and the guard nudges only when it
matters: a heavy command outside `heavy` while another holds a slot.

## Claude Code OpenTelemetry (off)

routelab's `feat/observability-phase-1` compose runs GreptimeDB on
`127.0.0.1:4000`, which takes OTLP/HTTP at `/v1/otlp` (checked: metrics and
logs answer 200) next to the Prometheus remote-write that its Vector
container uses. `preferences.agents.claudeTelemetry.enable = true;` (in a
host file, e.g. `hosts/butternut/agents.nix`) adds the env for both accounts:
metrics, events (table `claude_code_events`) and the beta traces
(`greptime_trace_v1` pipeline), with no prompts or tool arguments
(`OTEL_LOG_USER_PROMPTS` and `OTEL_LOG_TOOL_DETAILS` stay unset). Turning it
off removes the keys again. With the stack down, Claude's exporter fails
quietly and the shutdown flush is capped at 1 s.

## Not done

- **OpenCode / Codex hooks.** Codex isn't installed here (only its
  `AGENTS.md`). OpenCode 2.4.5 has an internal `execute.before` plugin trigger
  but no documented way to register one in its v2 config; the guidelines
  reach both.
- **Session ↔ T3 thread links** on the dashboard: the mapping lives in T3's
  sqlite, which agents may not read.
- **routelab briefs and memory** still say `flock /tmp/claude-1000/heavy.lock`;
  the guard warns on it, and the briefs should switch to `heavy`.
