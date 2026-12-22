# peacelily as a second T3 agent host (2026-11-29)

**Status:** implemented on branch `feat/peacelily-t3-agent-host` (stacked on
PR #27, `local-ai-research`). Not deployed. peacelily was offline on the
tailnet while this was written, so nothing below was checked on the box
itself (see "Not verified").

**Why.** butternut is the main T3 server and, with hazel dead, the only
laptop. It goes to the office and on trips, so its threads stop when it
sleeps or runs out of battery. peacelily stays home on mains power and an
unmetered link. It becomes the always-on agent host, with its own T3
environment that the phone and butternut drive, linked to butternut so
work can move between the two.

**Scope (user's decision).** peacelily registers **only `~/nixconf`**.
routelab-monorepo, d_abm and the Android device stay on butternut, where
iteration is faster. nixconf is the dogfood project for working across
machines. Collaboration on one repo goes through **separate clones,
branches and PRs**, never shared checkouts or file sync. **Symmetry:**
butternut may later live at home on ethernet. Nothing here assumes
peacelily is the only always-on host: the scheduling policy is a reusable
feature (`agent-scheduling`), and the T3 wiring is the same `agent-*`
stack every agent host imports.

## 1. What T3 linked environments can and cannot do

Verified against the installed **T3 Code 0.1.9** (`t3 --version`; the server
bundle `libexec/t3code/apps/server/dist/server-*.mjs` from llm-agents),
the `t3 environment` CLI and the MCP tool schemas. Line references are to
that bundle.

**Model.** Every machine is its own environment, with its own SQLite store,
projects and threads. A *link* lets agents in environment A act in
environment B. Links are one-directional (link both ways for both
directions) and per environment:

- **Pairing:** a 5-minute `t3 pair` code from B is used on A
  (`t3 environment link <B-url> --pairing-code … --access …`).
  `t3-link <host>` (agent-t3code.nix) does both halves over SSH.
- **Access level:** set at link time (`read-only` … `full-access`). It caps
  the runtime mode of anything A starts on B.
- **Lifetime:** links last **30 days** (`MCP_CLIENT_SESSION_TTL = days(30)`),
  then must be linked again.
- **No Labs flag since 0.1.17:** links are on by default (the
  `linkedEnvironmentsEnabled` setting is gone); only the managed policy's
  `limits.linkedEnvironments = false` turns them off.
- **Transport:** HTTPS only, so both ends need Tailscale Serve
  (`--tailscale-serve`). Every agent host has it.

**What works across a link.**

- **Every orchestration tool that takes `environmentId`.** The whole call is
  forwarded to the other environment's `/mcp` (`McpToolAccess.routed` →
  `PeerForwarding`) and runs there as if issued locally. That covers:
  - thread list, read, search, send and wait;
  - `t3_thread_launch` (a top-level thread there, including
    `workspaceStrategy: worktree`);
  - project list, clone and create;
  - worktree list and status;
  - scheduled tasks;
  - `t3_thread_interrupt`.
- **`delegate_task` with `target.environmentId`** (`RemoteDelegation.delegate`):
  - **What it does:** launches a thread on the other side (carrying
    `delegatedFrom`), records it as a remote child task of the calling
    thread, and follows it. An async delegation wakes the parent when the
    child settles (`completionWake: "always"`). `task_status` and
    `task_cancel` work on it.
  - **Project:** picked by repository identity (same git remote), or by
    `target.projectId` if given. If there is no match, the error tells the
    agent to `t3_project_clone` and `t3_project_create` there first.
  - **Model:** `target.model` is required whenever the provider instance
    differs from the parent's. Use `orchestrator_capabilities` with that
    `environmentId`.
  - **`isolation: "worktree"` is refused for remote children:** "runs in that
    project's checkout". For a separate branch there, use `t3_thread_launch`
    with `environmentId` and `workspaceStrategy: {type: "worktree", …}`.
    That makes a top-level thread, which does **not** report back to the
    launcher. Its launcher reads it with `t3_thread_read`/`t3_thread_wait`
    plus `environmentId`.

**What does not work.**

- **No thread migration between environments.** `t3_thread_transfer`
  (`fork` / `merge_back`) does take an `environmentId`, but that only
  forwards the whole call. The source and the new thread live in the *same*
  environment ("a new thread with the same setup"; `merge_back` is "in the
  same project"). `t3_worktree_handoff` takes no `environmentId` at all.
  Moving work from butternut to peacelily therefore means:
  1. commit and `agent-push` the branch;
  2. start a thread on the other host on that branch, either with
     `t3_thread_launch` plus a brief, or with a `delegate_task` brief.

  (The integration doc §7.3 already says this.)
- **No shared checkouts or state.** Each environment has its own clones,
  worktrees and threads. That fits the scope decision: separate clones,
  branches and PRs.
- **Linking servers pairs no clients.** The phone and butternut's desktop app
  each pair with each environment once (`t3-pair`).
- **Not in 0.1.9:** `keepAwakeWhileAgentsWork` and
  `requireConnectDeviceApproval` arrive in 0.1.10, so the policy check
  rejects them. Native resume of stopped threads is also 0.1.10. The T3
  server exposes no "agents are working" state to the OS, so the scheduler
  below measures cgroup CPU instead.

**Tailnet ACL** (`docs/tailscale-policy.hujson`):

| Direction | Allowed | Effect |
|---|---|---|
| butternut → peacelily | everything (member → `tag:server`) | |
| peacelily → butternut | `tcp:443` only (`tag:server` → member) | Both link directions work over HTTPS. **`t3-link butternut` run *on peacelily* fails**, because it SSHes to butternut on 7654, which is not granted. So both links are made from butternut (step 6). |
| phone → peacelily | everything (member → `tag:server`) | |

## 2. Topology

```
                    phone (wildflower): T3 mobile app
                    paired with both (t3-pair), steers threads
                       │ https://*.ts.net       │
                       ▼                        ▼
 ┌───────────────────────────────┐   link    ┌────────────────────────────────┐
 │ butternut (travels)           │ ────────▶ │ peacelily (home, mains, unmet.)│
 │ T3 env: routelab, d_abm,      │ ◀──────── │ T3 env: nixconf                │
 │   nixconf; desktop app        │  (opt.)   │ OpenCode, herdr, agent-run     │
 │ Android emulator, Immich, …   │           │ llama-swap, LibreChat, Qdrant… │
 └───────────────┬───────────────┘           └───────────────┬────────────────┘
                 │  git push / gh pr  (separate clones)      │
                 └──────────────▶  github.com/…/nixconf ◀────┘
```

**butternut → peacelily** is the main link. butternut's agents hand peacelily
the work that suits it:

- long nix builds and evals (`just check`, toplevel builds);
- anything that needs bandwidth (CUDA closures, flake input pulls);
- runs that must survive butternut's lid closing.

**peacelily → butternut** is optional. It lets a peacelily thread start
routelab or Android work on butternut while butternut is awake.

**Deploys.** The hosts registry now marks peacelily `buildOnTarget`.
`just deploy peacelily` from a travelling butternut evaluates locally and
sends only derivations. peacelily then builds or substitutes, including from
the CUDA cache, over its own link. `DEPLOY_BUILD_ON=local` restores the old
behaviour.

**nixconf on both.** Each host has its own clone from GitHub. Threads work on
branches and finish with `agent-push` and a PR. `nixconf-sync`
(`just sync`) stays a desktop-to-desktop tool (its peers default to the
registry desktops) and doesn't cover peacelily. That's on purpose: no worktree
or file sync.

**If butternut later stays home on ethernet.** The roles swap or double up
without a redesign:

- butternut imports `agent-scheduling` too (no model services there, so it
  only gets the user.slice protection and the nix-daemon oomd preference);
- it can become `builderFor` peacelily or the reverse (open question 3);
- the links and pairings stay as they are.

## 3. Scheduling policy

Implemented in `modules/nixos/features/agent-scheduling.nix` (host-agnostic)
and configured in `modules/nixos/hosts/peacelily/agents.nix`.

**Principle:** agents (T3/OpenCode/agent-run in `user.slice`, their nix builds
in `nix-daemon.service`) come before model serving. Everything stays
work-conserving: an idle box gives the models every core and as much RAM as
they want, and contention decides who yields. The goals are no OOM kill of
agent work and no thrashing, without heavy optimisation.

### 3.1 RAM budget (16 GB)

| Consumer | Host RAM | Notes |
|---|---|---|
| Kernel, sshd, tailscaled, journald… | ~0.7 GiB | |
| Services (LibreChat, MongoDB 0.5 GB cache, Qdrant, Kokoro, Prometheus, Grafana) | ~2.1 GiB | measured by the model-tuning thread |
| Resident models (embedder, reranker, qwen3.5:4b; on the GPU) | ~2 GiB | llama-server processes + CUDA host buffers |
| Free for agents + builds, idle models | **~10 GiB** | |
| qwen3.6:35b-a3b when loaded | +3–8 GiB | 2–4 GiB experts (mmap'd file pages, reclaimable), host KV/compute buffers, `--cache-ram` (anon) |
| Free for agents + builds, MoE loaded | **~3–6 GiB** | ← where it would thrash, and what the governor fixes |

Behind RAM: zram (7.7 G, compressed, priority 5) and an 8 GiB swapfile
(memory-guard).

### 3.2 CPU: weights, no pinning

| cgroup | CPUWeight | IOWeight | Contents |
|---|---|---|---|
| `user.slice` | 100 (default) | 100 | T3 agents (`app-t3code.slice`), OpenCode, herdr, agent-run, shells |
| `system.slice` | 100 (default) | 100 | nix-daemon (agents' builds), LibreChat, Qdrant, … |
| **`ai.slice`** (new) | **25** | **25** | llama-swap (+ its llama-server children), kokoro-tts |

- **Under full contention** ai.slice gets ≥ 25/225 ≈ **11 %** of the CPU (about
  1.5 of 14 cores). It gets all 14 cores when agents are idle. Inside
  ai.slice, Kokoro keeps its CPUWeight 50 relative to llama-swap's 100.
- **No `AllowedCPUs` pinning.** Pinning the models to the E-cores (6–13)
  would cap them at 8 cores even on an idle box, and llama.cpp's `--threads
  12`/`14` would then oversubscribe them. Pinning agents doesn't fit either:
  builds scale to every core they get. Weights give the same priority
  without wasting idle cores.
- **Not `CPUWeight=idle`.** It would starve an interactive chat completely
  during a long build. "Interleaving is fine" means slow, not frozen.
- **Known weak spot:** llama.cpp's worker threads spin-wait. A 12-thread MoE
  decode that only gets ~1.5 cores degrades badly, worse than linearly. The
  answer is not finer CPU tuning. When agents stay busy, the governor
  unloads the MoE (§3.5), and the GPU-only models barely use the CPU
  (`--threads 1`).

### 3.3 RAM protection

**`user.slice` `MemoryLow = 25%` (~4 GiB).**

- The kernel reclaims from every unprotected cgroup first: model page cache,
  idle services, finished build outputs. Agents' memory is reclaimed last.
- systemd mounts cgroup2 with `memory_recursiveprot`, so the protection
  reaches `app-t3code.slice`, `agents.slice` and their scopes without
  per-slice settings.
- memory-guard's `MemoryMin = 1G` (the session reserve) stays underneath.

**`ai.slice` `MemoryLow = 2G`.**

- This protects the resident models' host RAM, so embeddings and search keep
  working while a build runs.
- cgroup protection never exceeds the parent's. So 2G is also the ceiling of
  any MemoryLow set on llama-swap itself (see §4).

**`ai.slice` `MemoryHigh = 65%` (~10 GiB).** Above it the models are throttled
and reclaimed, mmap'd experts first. There is no MemoryMax, because a hard
limit would OOM-kill a llama-server in the middle of a load.

**Agent slice caps stay as they are.** `agents.slice` and `app-t3code.slice`
keep MemoryHigh 60 % / MemoryMax 75 % and pressure-kill at 50 %
(agent-host, agent-t3code).

### 3.4 OOM ordering

What happens first when memory really runs out:

1. **model-governor** unloads on-demand models (§3.5). This is the normal
   path, and the others are backstops.
2. **systemd-oomd on `ai.slice`:** `ManagedOOMMemoryPressure=kill`,
   **limit 30 %** for oomd's default 30 s, against **50 %** on the agent
   slices.
   - A thrashing model (experts paged back in from NVMe) is killed long
     before an agent.
   - llama-swap has `Restart=on-failure`, so it comes back and preloads the
     residents.
3. **oomd swap kill** (memory-guard, `-.slice` `ManagedOOMSwap=kill`) picks
   the biggest swap user. `nix-daemon.service` gets
   `ManagedOOMPreference=avoid`, because killing it ends every running build
   at once. model-governor itself is `omit`.
4. **Kernel OOM killer:**
   - llama-swap `OOMScoreAdjust=300` (`mkDefault`, so the model-tuning
     thread's identical value merges cleanly);
   - user units inherit 100 from `user@.service`;
   - builds hit nix-daemon's own MemoryMax first (memory-guard 75 %,
     `OOMPolicy=continue`), so a compiler dies, not the daemon.

**Caveat.** `ManagedOOMPreference` on *user* units (T3 sets `avoid` on
`t3code.service`) is most likely ignored: oomd only trusts the xattr on
root-owned cgroups, and the user manager's subtree belongs to the user. Agent
protection therefore rests on MemoryLow and on the ordering above, not on
preferences.

### 3.5 model-governor (unloading models when agents need the box)

`modules/nixos/features/agent-scheduling/model_governor.py` is stdlib
Python, with 22 unit tests run as the `checks.agent-scheduling` flake check.
It runs as a system service (`DynamicUser`, `MemoryMax=64M`,
`OOMScoreAdjust=-500`, loopback only) and polls every 5 s.

**Inputs:**

- `/proc/meminfo` MemAvailable;
- `/proc/pressure/memory` "some avg10";
- `cpu.stat` `usage_usec` of `user.slice` + `system.slice/nix-daemon.service`;
- llama-swap `GET /running`;
- each model's own llama-server `/metrics` `llamacpp:requests_processing`,
  using the fixed proxy ports from ai-server.nix.

**Resident models** are read from llama-swap's config (persistent group
members, ttl 0): embedder, reranker and qwen3.5:4b. They are never unloaded.

**Rules** (first match wins; peacelily's defaults):

| Rule | Trigger | Unloads |
|---|---|---|
| critical | MemAvailable < **1024 MiB** | every on-demand model, even mid-request |
| pressure | MemAvailable < **2048 MiB** or PSI some avg10 ≥ **15** | on-demand models idle ≥ **20 s** |
| agents busy | agent cgroups ≥ **4 CPUs** averaged over **60 s** | `busyModels` (peacelily: only `qwen3.6:35b-a3b`) idle ≥ **120 s** |

- **Idle** means no request in flight and not `starting`.
- **Cooldown:** 30 s after any unload.
- **Unload call:** `POST /api/models/unload/<id>` (llama-swap 268).

**Why only the MoE when agents are busy.** The 9B variants are GPU-only with
`--threads 1`, so unloading them frees little and costs a reload. Memory
pressure still takes them.

**Interleaving.** A chat request reloads the MoE through llama-swap as usual
(slowly, at weight 25). It stays loaded while the chat is active, and goes
again after 120 s idle if the agents are still busy.

**Commands:**

- `model-governor status`: what it sees, with thresholds.
- `model-governor unload`: frees on-demand RAM and VRAM now. An agent or the
  user can run it before a heavy build; no root needed, since it uses
  loopback HTTP.
- `journalctl -u model-governor`: each unload, with its reason.

**Tuning knob:** `preferences.agentScheduling.governor.thresholds`, for
example `{ busyCores = 6; idleSeconds = 300; }`.

**Not built:** an `agent-run`/nix pre-build hook that unloads first. The busy
rule catches a long build within ~60 s, memory pressure within 5–25 s, and
`model-governor unload` covers the cases where an agent knows in advance.
Add a hook only if the logs show builds losing that race.

### 3.6 nix-daemon

**Jobs and cores.** `max-jobs = 4`, `cores = 4` on peacelily, set through
`preferences.agentScheduling.nix`; the defaults were `auto` (14 jobs) and
`0` (all cores).

- 4 × 4 roughly matches the 14 cores.
- At 1–2 GiB per C++ compiler that is 4–8 GiB, which stays inside
  nix-daemon's MemoryMax (memory-guard 75 %).

**Priority.** The daemon stays at weight 100 in `system.slice`, level with
user.slice, because its builds *are* agent work. The governor counts its CPU
as agent CPU, and oomd avoids it.

### 3.7 VRAM

Out of scope: agents rarely touch the GPU, and nvcc compiles on the CPU.
When a CUDA test needs VRAM:

- **`model-governor unload` frees the on-demand model:** 6–13 GB of the 16 GB.
  The residents keep about 5 GB.
- **The whole GPU** needs llama-swap stopped (`doas systemctl stop
  llama-swap`, a user step).

If it becomes routine, a later version can read `nvidia-smi` usage by
non-llama processes and treat it like memory pressure.

## 4. Interaction with the model-tuning thread's proposals

That thread edits `ai-server.nix` on PR #27. This branch leaves
`ai-server.nix` untouched and sets everything from the feature and the host
file.

| Proposal | Verdict | How |
|---|---|---|
| llama-swap `MemoryLow=8G` | **Superseded: agents win.** 8 GiB protected on a 16 GiB box would leave ~5 GiB for agents and builds, and push *them* to swap and oomd first. | ai.slice `MemoryLow=2G` caps the effective protection whatever llama-swap sets (cgroup protection ≤ parent's). If 8G lands, it is harmless but has no effect; recommend dropping it or setting it to 2G. |
| llama-swap `OOMScoreAdjust=300` | **Agreed.** | Also set here with `mkDefault 300`, so whichever lands first wins and the two merge cleanly. |
| Soft MemoryHigh/Max on the other services | **Compatible.** | They nest inside system.slice, or inside ai.slice for Kokoro. Keep MemoryMax off llama-swap: a hard cap kills mid-load. |
| oomd monitoring of system.slice, `ManagedOOMPreference=avoid` on core services | **Compatible, with one condition:** don't mark llama-swap `avoid`. | llama-swap and Kokoro now live in **ai.slice**, outside system.slice, with their own oomd rule at 30 %. nix-daemon is `avoid` here too. |
| `--cache-ram`, threads, ubatch for the MoE | **Their call.** One constraint: `--cache-ram` is anonymous RAM that only an unload frees. Keep it ≤ 2 GiB for the MoE so ai.slice's MemoryHigh (65 %) isn't hit by the cache alone. | |

## 5. User steps (in order)

Agents never deploy, log in or pair. Commands are fish-compatible
one-liners from **butternut** unless they say otherwise. The multi-line ones
are bash scripts.

1. **After #27 merges, retarget this PR to `main`** (`gh pr edit <n> --base
   main`), then merge it.

2. **Deploy peacelily.** It now builds on peacelily itself:

   ```fish
   nix run .#deploy -- --plan peacelily
   just deploy peacelily
   ```

   T3, OpenCode and herdr start as user services; the user lingers.

   Check it from butternut:

   ```fish
   ssh peacelily systemctl --user status t3code opencode herdr
   ssh peacelily model-governor status
   ssh peacelily systemctl status ai.slice model-governor
   ```

3. **GitHub login on peacelily.** The token goes in `~/.config/gh/hosts.yml`;
   peacelily is headless. Accept gh's offer to create and upload an SSH key,
   because `agent-push` pushes over SSH.

   ```fish
   ssh -t peacelily gh auth login --web --git-protocol ssh --hostname github.com --insecure-storage
   ssh peacelily gh auth status
   ```

4. **Clone nixconf on peacelily and allow its dev shell.** `direnv allow` is
   a user step. `nix develop` builds the shell and installs the git hooks the
   agents' commits need.

   ```bash
   #!/usr/bin/env bash
   # run on butternut: bash this-script.sh
   set -euo pipefail
   ssh peacelily bash -s <<'EOF'
   set -euo pipefail
   test -d ~/nixconf || git clone git@github.com:hzmmohamed/nixconf.git ~/nixconf
   cd ~/nixconf
   direnv allow .
   nix develop --impure -c true
   # Projects register at T3 start; the oneshot skipped it while the clone was missing.
   systemctl --user restart t3code-projects
   EOF
   ```

5. **Claude login on peacelily.** Personal subscription, default config dir
   `~/.claude`; only the personal account is configured there.

   ```fish
   ssh -t peacelily claude auth login
   ```

   OpenCode needs no login: its `peacelily` provider is the local llama-swap
   at `http://127.0.0.1:9292/v1`.

6. **Link the environments, both from butternut** (§1: peacelily cannot SSH
   to butternut).

   - **butternut → peacelily.** butternut's agents may start threads there.
     Pick the access level: `approval-required` is the default; `auto` lets
     delegated build runs proceed unattended.

     ```fish
     t3-link peacelily auto
     ```

   - **peacelily → butternut** (optional):

     ```bash
     #!/usr/bin/env bash
     # run on butternut: bash this-script.sh [access]
     set -euo pipefail
     access=${1:-approval-required}
     code=$(t3 pair --base-dir "$HOME/.t3" --label peacelily-link --ttl 5m | sed -n 's/^Token: //p')
     test -n "$code"
     ssh peacelily bash -s -- "$code" "$access" <<'EOF'
     set -euo pipefail
     exec t3 environment link --base-dir "$HOME/.t3" https://butternut.tail1a9f7c.ts.net/ \
       --pairing-code "$1" --access "$2"
     EOF
     ```

   - **Check both sides:**

     ```fish
     t3 environment list --base-dir ~/.t3
     ssh peacelily t3 environment list --base-dir .t3
     ```

   Links expire after 30 days; run the same commands again then.

7. **Pair the clients with peacelily.**

   - **Phone:** this shows a QR code; scan it in the T3 mobile app (Tailscale
     on).

     ```fish
     ssh -t peacelily t3-pair phone
     ```

   - **butternut's desktop app:** add the link in Settings → Environments.

     ```fish
     ssh -t peacelily t3-pair butternut-desktop
     ```

8. **Smoke test.**
   1. From a nixconf thread on butternut, ask for a `delegate_task` with the
      peacelily `environmentId` that runs `just check`.
   2. The child should appear in peacelily's T3 with "delegated from".
   3. The butternut thread should wake when it finishes.
   4. While `just check` runs, `ssh peacelily model-governor status` should
      show agent CPUs above 4.
   5. If the MoE was loaded, `ssh peacelily journalctl -u model-governor`
      should log its unload ~2 min after its last request.

## 6. Open questions

1. **Access level for butternut → peacelily.** `auto` (unattended build runs)
   or `approval-required` (each delegated command asks on the phone)?
2. **Thresholds** are educated guesses until there are logs: busyCores 4,
   idle 120 s, PSI 15, MemAvailable 2/1 GiB. Revisit after a week of
   `journalctl -u model-governor`.
3. **Builders.** When both machines are home, should peacelily be
   `builderFor = ["butternut"]`? It has fewer threads (14 vs 20) and less
   RAM. It's a better fit the other way round once butternut stays home:
   butternut builds for peacelily.
4. **Deploying *from* peacelily.** For full symmetry, peacelily could import
   `remote-deploy` and put its user key in `ssh-keys.nix`. Agents never
   deploy, so this only matters if the user wants to deploy from a
   peacelily shell.
5. **`tag:agent-host` on peacelily.** It grants nothing it doesn't already
   have (members reach `tag:server` on every port), so it was left off. Add
   it if the ACL ever narrows `tag:server`.

## 7. Not verified (peacelily was offline)

**On the box.** peacelily showed `offline, last seen 6m ago` in `tailscale
status`, and SSH timed out. Nothing was checked on it:

- the real `/running` JSON shape (the parser accepts the documented
  `{"running":[{"model","state"}]}` and plain lists);
- the `llamacpp:requests_processing` metric name on b9190;
- the RAM numbers in §3.1;
- the cgroup paths under `/sys/fs/cgroup`;
- that `memory_recursiveprot` is on (`grep cgroup2 /proc/mounts`).

**From source only, not live.**

- llama-swap 268's unload path (`/api/models/unload/{model...}`) is read
  from the binary's strings.
- The remote-delegation wake-up is read from T3's source; it was not
  exercised.

**Build.** Not built: the peacelily toplevel was evaluated, plus the
`agent-scheduling` check.
