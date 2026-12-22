# Agent services: supporting servers as their own kind, not "a command that never ends"

**Status:** proposed, 2026-12-22. Nothing is built. Two parts:
- `agent-svc`, a CLI in this repo that works today for every agent;
- a T3 Code change in the fork (`~/experiments/t3code`).

**Context:** the agent speed work in routelab, `docs/plans/2026-12-22-agent-speed-design.md` and `…-agent-time-waste-analysis.md` there.

## 1. Problem

An agent that needs a running system (a dev stack, a database, a preview server) starts it as a background shell command, for example:

```
ROUTELAB_DEV_SLOT=2 pnpm dev:stack > …/stack.log 2>&1
```

T3 then shows that server exactly like a test run or a `grep` that's still going: one more pending "command", with no end, in the same list. A healthy server looks like a hung command. On 2026-12-22 the owner took Hill climb 2's dev stack, up 1 h 37 min at 0 % CPU and serving every measurement, for a wasteful command. That is stressful and misleading, and it hides the cases that really are wasteful.

What's missing is a distinction everyone already makes in their head:

| | Job | Service |
| --- | --- | --- |
| Purpose | computes a result | supports other commands |
| Ends | by itself, with an exit code | when nothing needs it any more |
| "Done" means | finished | ready (port open, health check passes) |
| Long-running is | suspicious | normal |
| Relation | may *use* a service | is *used by* jobs, often several at once |

Agents also handle services badly today, and the waste study counted it:
- they poll logs or sleep until a port opens;
- they start a second copy of a stack that's already running;
- they leave stacks running after the thread is done, which is how a stack ends up looking like it "ran forever".

## 2. Model

- **Service:** a named, long-running process with:
  - a **readiness probe** (an HTTP URL, a TCP port, a log line matching a regex, or a command that exits 0);
  - an **owner scope**: the thread or task that started it;
  - **leases**: the jobs and threads currently using it.

  States: `starting → ready → unhealthy → stopped`.
- **Job:** a finite command. It may declare `uses: [service…]`, which takes a lease for its run and fails fast if the service isn't ready.
- **Lifetime:**
  - A service stops when its owner scope ends (the thread settles, the task finishes), when it has had no lease for `idle` minutes (default 30), or when someone stops it.
  - A service started by a task whose parent still holds a lease survives until the parent releases it.
- **Reuse:** `up` with the same name, working directory and config as a running service returns the existing one. The same service across worktrees (dev slots) is a different name.

Two ways to use it:
1. **One client, attached.** A single command against a fresh server, like `docker run` or `start-server-and-test`: `agent-svc with dev-stack -- node measure.mjs`. It starts the service (or reuses it), waits until ready, runs the job, and releases the lease.
2. **Several clients.** The agent brings the service up once, then runs several jobs against it, in parallel or across turns, each taking a lease. This is the hill-climb and factory shape: measurements, scorers and implementers all hit one stack.

## 3. `agent-svc` (CLI, buildable now)

It's packaged in this repo next to `agent-slow-watch` and `heavy`, and works for Claude Code, OpenCode and Codex alike.

```
agent-svc up <name> [--ready http://127.0.0.1:5273/ | --ready tcp:5432 | --ready-log 'ready in' | --ready-cmd '…']
                    [--timeout 120] [--idle 30m] [--cwd DIR] -- <command…>
                      # blocks until ready (or fails with the last log lines); prints URL/ports
agent-svc with <name> -- <job…>       # lease for one job (starts the service if it's defined and down)
agent-svc lease <name> / release <name>   # for multi-turn use
agent-svc ls                           # services: state, uptime, owner, leases, CPU, ports
agent-svc logs <name> [--since 5m] [--grep PAT]
agent-svc down <name> | --all-mine
```

**Built on `systemd-run --user`.** Each service is a transient unit (`agent-svc-<name>.service`):
- its cgroup gives a clean stop, with no orphan Vite or esbuild children;
- journald holds the logs, so no `> stack.log`;
- CPU and memory accounting are free;
- `systemctl --user` is the escape hatch.

**State and lifetime:**
- State lives in `$XDG_RUNTIME_DIR/agent-svc/`: name, unit, owner session or thread id, the readiness spec, and leases.
- The session id comes from the hook payload or `CLAUDE_SESSION_ID`.
- A `Stop`/`SessionEnd` hook releases the session's leases and stops the services it owns when nothing else holds them.
- An idle reaper (a user timer every 5 min) stops services with no lease for `--idle`.

**Readiness is event-driven:**
- curl or a TCP connect with a 250 ms back-off, capped at `--timeout`;
- or `journalctl -f` until the regex matches;
- never `sleep N`.

On timeout it fails loudly with the last 40 log lines.

**Per-repo definitions,** optional: `.agent/services.toml` names the repo's services once (command, readiness, ports, dev-slot env), so agents run `agent-svc up dev-stack` without remembering the incantation. routelab would define `dev-stack` (`pnpm dev:stack`, ready when the dashboard and `gql-api` answer) and `dashboard-prod` (`:5273`).

**Agent rules,** a line in the "Time" section of `~/.config/agents/guidelines.md`: start supporting servers with `agent-svc up`, never as background shell commands; run work against them with `agent-svc with` or a lease; never poll a log or sleep for readiness.

**Guard hook:** the PreToolUse guard (from the agent-speed work) warns when a background Bash command looks like a server (`dev`, `serve`, `start`, `watch`, `vite`, `dev:stack`, `docker compose up`) and suggests `agent-svc up`.

**agent-time:** service time counts as neither waste nor tool time. Waiting for readiness counts only when it exceeds the service's usual start time.

## 4. T3 Code (fork)

### 4.1 Show services as services

- **A Services strip in the thread header,** apart from the background-commands list. Each chip shows:
  - the name;
  - its state as a colour and a word: starting, ready, unhealthy, stopped;
  - uptime and ports (clickable when it's an HTTP URL);
  - the current lease count ("2 using");
  - CPU as a small sparkline.

  Clicking a chip opens its logs.
- **Ready is calm.** A ready service never shows a spinner and never counts toward a thread's "working" state. A thread whose only pending items are services shows as *waiting* or *idle*, with "dev-stack ready" beside it.
- **Jobs that use a service nest under it.** For example, "measure.mjs r02 · 184 s · used dev-stack", and the service chip says "3 jobs ran against it".
- **Attention only when it means something:**
  - unhealthy (the probe has been failing for over 30 s);
  - started but never ready within its timeout;
  - idle with no lease for a long time while the thread is settled. That one offers **Stop**.
- **Settling a thread** lists its running services with Stop (default) or Keep for the parent.

### 4.2 Give agents a first-class tool

Add T3 MCP tools that mirror the CLI, so agents in T3 don't need shell tricks:
- `service_up {name, command, cwd, ready, timeout, idle}` returns when ready, with URL and ports;
- `service_status` and `service_logs {since, grep}`;
- `service_down`;
- `job_run {command, uses:[…]}`, or a `uses` field on the existing background-command path.

The T3 server owns the process (or delegates to `agent-svc`/systemd when it's present) and therefore knows the kind, the readiness and the leases, so §4.1 needs no guessing.

### 4.3 Until agents use the tool: classify what they already do

Background commands started through Claude Code's `run_in_background` Bash arrive in T3 as plain commands. T3 can classify them:
- **A heuristic first:** the command matches server patterns, or the process listens on a port (`ss -ltnp` for its process tree). The command is then shown in the Services strip as "probably a service, no readiness probe".
- **No probe:** with no probe, a listening port counts as ready.
- **A misclassification is cheap:** the user can move a command between the two lists, and T3 remembers the pattern per project.

## 5. Prior art

- Playwright `webServer` (`url`, `reuseExistingServer`, `timeout`).
- `start-server-and-test`.
- docker compose `healthcheck` with `depends_on: condition: service_healthy`.
- process-compose readiness probes (as used by devenv).
- Procfile runners (foreman, overmind).
- Tilt resources.
- systemd units with `Type=notify`.

None of them ties a service's lifetime to an *agent* scope, or shows the service/job relation in an agent UI. That's the new part.

## 6. Bounds

- **Services per machine:** dev stacks are heavy. Each routelab slot is Postgres plus local Lambdas plus Vite, about 1.5–2 GB. `agent-svc` refuses a fourth heavy service per machine (configurable) and names the ones holding the slots, rather than letting a twentieth stack start. Leaf services (one Vite server) don't count.
- **Leases:** unbounded in number, cheap, cleaned up with their session.
- **Logs:** journald rotation, plus `logs --since` so agents never read whole logs.

## 7. Order of work

1. `agent-svc` (`up`, `with`, `lease`, `release`, `ls`, `logs`, `down`), the session-end release hook, the idle reaper, and the guidelines line.
2. routelab `.agent/services.toml` for `dev-stack`, and the hill-climb harness brief switched to `agent-svc with dev-stack -- node measure.mjs …`.
3. The guard-hook warning on server-like background commands, and agent-time treating services as their own kind.
4. T3 fork: the §4.3 classification and the §4.1 Services strip (for any service the CLI or the heuristic reports).
5. T3 fork: the §4.2 MCP tools, and T3 owning service processes.

## 8. Decisions for the owner

- **D1.** Should step 4 read `agent-svc`'s state (`$XDG_RUNTIME_DIR/agent-svc/`) directly, or only the T3-native tools from step 5? Reading the state directly gets the UI sooner.
- **D2.** The default idle timeout: 30 min, or tied to thread settle only.
- **D3.** The heavy-service cap: 3 per machine, or shared with the `heavy` command slots.
- **D4.** Upstream the T3 parts (§4.1, §4.3) to pingdotgg/t3code, or keep them in the fork.
