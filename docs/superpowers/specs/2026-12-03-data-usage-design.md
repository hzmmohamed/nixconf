# Data usage accounting on butternut: design

Date: 2026-12-03. Status: **approved by the user 2026-12-03** (with round 2: tailnet route). Builder check done; isolation mode, home detection on the wired link and agent access settled.
UI decided in `design/data-usage/decision.md` (page: `design/data-usage/data-usage.html`).

## Why

The household Wi-Fi has a 200 GB monthly quota (plus paid top-ups). A 100 GB
top-up ran out on 2026-12-02 around 18:10. vnstat on butternut (wlo1) shows
butternut alone used about 94 GiB over Nov 30 to Dec 2: 2 to 7 GB an hour
through working hours, not one runaway command. Afterwards only part of it
could be explained:

- **Claude API uploads:** about 4 GB of Dec 1's 13.3 GiB upload. Measured on
  the wire at ~1.3 bytes per context token; request bodies are compressed.
- **GitLab CI:** 68 jobs on Dec 2, about 100 MB each, plus the 1.14 GB image
  whenever it changes.
- **Docker `pnpm install` builds** with no cache mount, Gradle/Maven pulls, a
  d_abm data pull at night, and a few GB from nix.
- **Unexplained:** roughly half of the downloads and ~9 GiB of Dec 1's upload.
  Candidates: CI artifact and cache uploads, ECR pushes, staging deploys, git
  pushes, DERP-relayed tailnet traffic, the browser.
- **Home was treated as unmetered**, so the existing guards (`agent-net`,
  `nx`) never engaged.

The user wants to know, while it happens and afterwards, **who used the
quota**: which program or service, and which T3 thread ("this feature cost
X GB of quota and Y Claude tokens"). They also want a warning early enough to
change course.

## Goals

1. A collector that keeps a history of bytes per program or service, per
   container (CI job) and per T3 thread. It counts only traffic that uses the
   quota.
2. Per T3 thread: quota GB, with delegates rolled into their top-level
   thread, plus Claude tokens from the transcripts.
3. A Waybar cell (1A: GB today) with a verdict-first tooltip (2A). The
   forecast follows the user's own weekday pattern.
4. A static report page (3A, 4A): tiles, cycle burn-up and forecast, per-day
   stacked bars, then Days / Programs and services / Threads tabs. Opened from
   a launcher entry and by clicking the bar cell.
5. Warnings (5:yes): one notification when the forecast turns over pace,
   again at 80% and 95% of butternut's share.
6. Private settings outside the public repo: reset day, quota size,
   butternut's share, top-ups.
7. The home connections are marked metered, so `agent-net`, `nx` and agent
   discipline engage at home.

## Non-goals

- Throttling or blocking anything (warn only). A hard limit is acceptable on
  peacelily later, but it is out of scope here.
- Other hosts, a fleet view, cloud watchers (`docs/plans/2026-11-30-fleet-monitoring-research.md`
  is broader than needed).
- Per-request Claude cost or a percentage of the subscription plan. Plans are
  shared with other devices, so only token counts are reported.

## Anti-goals (a failure even if it works)

- Usage data, or anything that summarises it, reaching a commercial model.
  It counts as personal activity data under the user's rules. The verdict and
  forecast are plain arithmetic on butternut; no model is involved.
  **Strict (decided by the user):**
  - No agent can read it. `data-usage` refuses to print any figures inside
    an agent session (`T3CODE_THREAD_ID`, `CLAUDECODE` or `AGENT_DEVSHELL`
    set: it exits 3 with "usage data is not shown to agents").
  - The databases are readable only by root and the user; agent users
    (isolation mode) can't read them.
  - The builder (an agent) develops and tests against synthetic fixtures
    only, and never opens the real databases, the real report or the real
    `bar` output.
  - The user runs the first real check against vnstat.
- The reset day or quota numbers committed to the public repo.
- A collector that slows the machine or loses data silently. Every minute
  says how much of the interface's traffic it attributed ("counted 93%"), and
  the rest shows as **Not traced**.
- Counting traffic that doesn't use the quota (office Wi-Fi, LAN copies to
  maple, loopback, Docker bridges) *toward the quota*. Since round 3
  (2026-12-06) internet traffic on every network is shown too, tagged by
  network; LAN, loopback and bridges still count nowhere.

## Constraints

- Repo rules (CLAUDE.md):
  - features own their infrastructure
  - colours come from the palette (new chart series tokens are added to the
    palette module, not as literals)
  - a launcher entry, no keybinding
  - username from `config.preferences.user.name`
  - `just check`, plus the `fleet affects` line in the PR
- Butternut only. NixOS 26.05 with the LTS kernel; kernel BTF is present
  (`/sys/kernel/btf/vmlinux`).
- T3 runs in two modes on butternut, and both are counted:
  - owner mode: agents in `app-t3code-agents-*.slice/t3code-*-*.scope` under
    the user manager
  - isolation mode (`t3code.isolation`, running alongside): agents run as
    `agent-<project>` in system `agents-<p>.slice`, started by the root
    broker with `systemd-run --uid`, and the server's state is under
    `/var/lib/t3code`
- The agent sandbox can't read T3's state (`~/.t3/userdata`), so the design
  can't depend on an agent verifying T3 internals. The collector runs outside
  the sandbox.
- Butternut travels: at the office it's on another network (today:
  "Transport for Cairo 5G") that doesn't use the household quota.

## Approaches considered

| | Approach | Trade-off | Verdict |
|---|---|---|---|
| A | **Own kernel probe** (bpftrace) counting bytes per cgroup, process and remote address; Python daemon labels and stores | Precise per thread, container and service; about 300 lines of our code; counts payload bytes (a few % under the wire count, reconciled against interface counters) | **Picked** |
| B | picosnitch (nixpkgs module) plus glue | Little code and has domain names, but no cgroups: threads, CI containers and agent child processes mostly land in "unknown" | Rejected |
| C | systemd `IPAccounting` per unit | No code, but the user manager can't attach it to T3's agent scopes: no per-thread numbers | Ruled out |

## How it works

```
 kernel ── bpftrace probe ──► data-usage-collector (root, system service)
                                   │  labels cgroups (unit / container / T3 thread)
                                   │  gates on the active NM connection (quota or not)
                                   ▼
                       /var/lib/data-usage/usage.sqlite
                                   ▲                       ▲
   user timer (5 min): `data-usage refresh`                │
     - Claude tokens from transcripts                      │
     - T3 thread titles/parents (t3ctl)                    │
     - report.html, notifications                          │
   waybar: `data-usage bar` (60 s)  ───────────────────────┘
   terminal / agents: `data-usage today|report|threads`
```

### 1. The probe (decided: bpftrace, per cgroup)

- Hooks TCP and UDP send/receive in the kernel: the tcptop pattern of
  `tcp_sendmsg` and `tcp_cleanup_rbuf`, plus the UDP equivalents so QUIC and
  WireGuard are covered.
- Counts bytes keyed by (cgroup id, tgid, comm, direction, remote address,
  v4/v6), and prints and clears its maps every 60 s as JSON lines.
- Kprobes see every network namespace, so processes inside Docker containers
  are counted in their container's cgroup, against the real remote address.
  Forwarded bridge traffic has no socket here, so nothing is counted twice.
- Builder's call: the exact probe functions for this kernel, and IPv6 handling.
- If bpftrace turns out unworkable, the fallback is the same design in
  bcc-python or libbpf. The collector's input format stays the same.

### 2. The collector (root system service)

Every minute it:

1. **Classifies remote addresses.** Loopback, RFC1918, link-local, CGNAT and
   the tailnet range (100.64/10), ULA and multicast are not quota traffic.
   Encrypted tailnet traffic still counts, because it leaves as tailscaled's
   UDP to public addresses (direct or DERP). That is how DERP relaying
   becomes visible.
2. **Checks whether the minute uses the quota.**
   - It reads the active NetworkManager connection on the default route.
   - A minute is **home** (it uses the quota) when either:
     - the connection is the `home` Wi-Fi profile (`wifi-home.nix`), or
     - the connection is cable-link's `lan` **and** its gateway matches
       `flake.networks.home`, IP and MAC. This is the same test
       trusted-networks uses. `lan` is any wired DHCP network (office, café),
       so the profile name alone isn't enough.
   - While `flake.networks.home.gatewayMac` is unset (a TODO for the user in
     `hosts-registry.nix`), wired minutes never count as home. The report
     says so.
   - Minutes on other connections are stored, tagged with the connection.
     They stay out of the quota totals and the forecast; the bar number and
     the report's other views include them (design round 3: 9A, 10A).
3. **Reads the interface counters** (`/sys/class/net/<dev>/statistics`) for
   the default-route device. This is the minute's ground truth: attributed
   bytes divided by interface bytes gives "counted N%", and the remainder is
   **Not traced**.
4. **Labels each cgroup** the first time it is seen, from the cgroup path and
   `/proc`. The label is stored keyed by cgroup id, because scopes and
   containers are short-lived.
   - Isolation-mode agents (`agents-<p>.slice`): handled the same way. Root
     reads their environ, and their transcripts sit under the agent user's
     home. **Builder verifies** that `T3CODE_THREAD_ID` reaches the brokered
     process; if it doesn't, the label is the project and session only.
   - `…/t3code-claude-*.scope` (and codex/opencode scopes if present): reads
     `T3CODE_THREAD_ID` from `/proc/<pid>/environ` of a process in
     `cgroup.procs`. It also records the Claude session id (`--session-id` /
     `--resume` in its cmdline), the cwd (the worktree) and the config dir
     (`CLAUDE_CONFIG_DIR`, which tells personal from work).
   - `system.slice/docker-<id>.scope`: the container's name, image and labels.
     These are captured from `docker events` when the container starts,
     because CI containers often finish before the next flush. GitLab
     runner labels give the job id, project, job name and **ref** (branch).
   - Other system and user units: the unit name (`nix-daemon`,
     `gitlab-runner`, `tailscaled`, `docker`, `app-firefox-….scope`
     → Firefox, …).
5. **Attributes work done on someone's behalf** to the client:
   - **nix-daemon workers** are started as `nix-daemon <client-pid>`. Bytes
     from a worker's tgid (and its build processes, by parent chain) go to
     the client's cgroup, i.e. the thread that ran `nix build`, or the
     user's shell. The rest stays with `nix-daemon`.
   - **CI jobs** are tied to a thread when the job's ref equals the branch
     checked out in that thread's worktree. That gives "CI jobs it started".
   - **Docker builds** (dockerd/buildkit traffic): split among the threads
     that have a `docker build`/`docker compose build` process running in
     that minute. It's a heuristic and is labelled as such in the report.
     With no such client, the bytes stay with `docker`.
6. **Writes rows** to `/var/lib/data-usage/usage.sqlite`. Minute rows are
   kept 14 days, hourly rows forever. Per hour and consumer, the top remote
   addresses are kept as /24 or /48 prefixes.

The database is readable by the user (group of `preferences.user.name`, mode
0640) and writable only by the collector.

### 3. The user side (`data-usage` CLI, Python, stdlib only)

- **`refresh`**, run by a user timer every 5 minutes and when the session
  starts:
  - **Claude tokens:** scans `~/.claude/projects` and `~/.claude-work/projects`
    transcripts incrementally (offsets kept). The isolated agents'
    transcripts, in the agent users' homes, are scanned by the root collector
    into the root database. The user timer can't read them. It sums the `usage` fields
    (input, cache read, cache write, output) per session per day, and links
    sessions to threads through the collector's session table.
  - **T3 metadata:** fetches thread titles, parents and projects with
    `t3ctl thread list --json`, as the user, for each project.
    - The exact call, and whether it lists delegated or subagent threads with
      `parentThreadId`, is **unverified**: the agent sandbox can't reach T3.
      It has to be checked first when building.
    - Fallback: the worktree's branch name as the title, and no rollup for
      that thread.
    - The user-side data lives in `~/.local/state/data-usage/user.sqlite`;
      the root database isn't written by the user.
  - **The report:** writes `~/.local/state/data-usage/report.html`, a static
    page (decision 3A, layout 4A) with its data embedded as JSON so the tabs
    work offline. No server.
  - **Notifications:** `notify-send` with actions "Open report" and "Today by
    thread". The first fires when the forecast turns over pace, then at 80%
    and 95% of the share. Each fires once per cycle; the state is kept in the
    user database. They replace each other (same notification tag) rather
    than stacking.
- **`bar`**: the Waybar JSON (text, tooltip, class). It reads both databases
  only and must finish in under 200 ms.
- **`today`, `report [--cycle|--days N]`, `threads [--cycle]`**: text output
  for the terminal and SSH (`--json` too). None of them works inside an agent
  session (see the anti-goals).
- **`set reset-day N | quota GB | share PCT`** and **`topup GB [--date]`**
  edit the private settings (below).

### 4. Private settings

- `~/.config/data-usage/settings.json` is written by `data-usage set` and
  never comes from Nix. Fields: `reset_day`, `quota_gb` (household, default
  200), `share_pct` (butternut's share, default 60), `topups` (list of date
  and GB).
- Nix supplies only non-private defaults: the quota connection names and the
  defaults above.
- With no `reset_day` set, the bar shows today's GB and the tooltip says
  "set the reset day: `data-usage set reset-day N`"; there's no forecast.
- Each top-up adds `GB × share` to the current cycle's budget.
- Reset day 29 to 31 in a shorter month falls on that month's last day.

### 5. The forecast (local arithmetic, no model)

- **Expected use per weekday:** the mean of that weekday over the last 8
  weeks of quota-day totals. The minimum of 2 samples per weekday is the
  builder's call. History starts with the vnstat backfill (below).
- **Working days** are learned: a weekday whose expected use is at least 25%
  of the busiest weekday's. Here that should come out as Sun–Thu, with Fri
  and Sat quiet. It is never assumed to be Sat/Sun.
- **Today:** the larger of what has been used so far and the weekday's
  expected total, scaled by the share of the day that has passed.
- **Run-out date:** walk forward from tomorrow, adding each day's expected
  use to the cycle's use so far (counting today in full), until the budget
  is reached. If that happens before the reset, the verdict is **over pace**.
  Otherwise it is **on track**. At or above 100% of the budget it is
  **used up**.
- **"To last":** (budget − used − expected use on quiet days) ÷ working days
  left. The tooltip says "up to X GB a working day".
- **The bar class** follows the verdict: normal, `warning` when over pace,
  `critical` when used up. Colours come from the palette (status roles).

### 6. Backfill

- **vnstat:** on first start, the collector imports vnstat's daily totals for
  `wlo1` and `eno2` (`vnstat --json d`). vnstat can't tell connections apart,
  so these days are marked **before tracking**: they count toward the
  weekday pattern and are drawn hatched or labelled in the report, but they
  carry no attribution.
- **Tokens:** the transcripts cover the past already. For network figures
  per thread before the collector existed, there's no data. Optionally, an
  estimate of ~1.3 bytes per context token can be shown, labelled
  "estimated" (builder's call; not needed for v1).

### 7. Desktop wiring

- **Waybar:** `custom/data-usage` in `modules-right` next to the network
  modules, present only when the feature is enabled. This follows the pattern
  of `sharepoint = lib.hasAttrByPath …`.
  - `exec = data-usage bar`, `interval = 60`, a `signal` for refresh.
  - `on-click`: open the report. `on-click-right`: `data-usage threads --today`
    in a terminal.
  - Format: glyph, then the value (decided 1A).
- **Launcher:** a home-manager `xdg.desktopEntries` "Data usage", which opens
  the report with `xdg-open`.
- **Chart colours:** add the series roles (`--series-1..4`,
  `--series-other`; values in `design/_kit/kit.css`) to `modules/theme.nix`.
  The report then gets light and dark values from the palette, switched by
  `prefers-color-scheme` / `theme-mode`.

### 8. Metered home (independent fix, first commit)

- **Wi-Fi:** `wifi-home.nix` gains `preferences.wifi.home.metered`, default
  `true`, which sets `connection.metered = 1` on the home profile.
- **Wired:** the `lan` profile can't be marked metered statically, because it
  is any wired network. A NetworkManager dispatcher script owned by the
  feature runs on `up`: if the gateway matches `flake.networks.home` (IP and
  MAC), it marks the device metered with `nmcli device modify <dev>
  connection.metered yes`. With no gateway MAC set, it does nothing.
- The quota is household-wide, so the Wi-Fi change applies on every host that
  joins home.
- Effect: `agent-net` reports metered at home, `nx` refuses large pulls
  without `NX_FORCE`, and agents follow the metered guidance.
- The user is told in the PR that this changes behaviour at home on every
  host with these profiles.

### 9. Tailnet route indicator (round 2: `6A 7A 8B+8C`)

Assurance, not a fix. Details in `design/data-usage/decision.md`.

- **Route per peer**, from `tailscale status --json`:
  - LAN: `CurAddr` is a private address
  - internet: `CurAddr` is a public address; this spends quota
  - relay: `CurAddr` is empty and `Relay` is set
  - idle: no recent handshake
- **Shared helper:** `data-usage routes [--json]` (no usage numbers, so it is
  allowed in agent sessions).
  - The collector also serves it as JSON on the trusted networks, next to
    battery-notify's `/battery` endpoint pattern: `GET /routes` on a small
    port opened only on trusted interfaces.
  - Each entry: peer name, route, address, and for the asking peer, "how
    butternut reaches you".
  - The phone tile shows a GB figure, so that number is served only to the
    tailnet's own devices. Those devices belong to the user, so this is not
    agent access.
- **Butternut (6A):** `network-ui.nix`'s Tailscale tooltip line gains the peer
  list. The tailscale cell gets a `net`/`relay` caption and a warning class
  while an active peer is on a costly path.
  - network-ui reads the route helper only when the data-usage feature is
    present (`lib.hasAttrByPath`), so features stay independent.
- **Hazel (7A):** battery-notify's remote bar item fetches butternut's
  `/routes` with the battery status and reads its own entry.
  - LAN: unchanged item; the route goes in the tooltip.
  - internet / relay: caption and warning or error class.
  - Hazel is down right now: build and evaluate it, and test it when hazel
    is back.
- **Phone (8B):** a Pollen quick-settings tile "Butternut".
  - The subtitle is the route (plus GB today when costly); it is lit while
    costly.
  - It polls `http://butternut.<tailnet>:<port>/routes` when the tile is
    shown (TileService `onStartListening`). No background loop.
  - **Plus 8C:** a silent notification "Butternut over mobile data · N GB
    today" while the route is internet or relay, cleared once it is LAN
    again or butternut can't be reached.
    - Triggered by a `ConnectivityManager.registerNetworkCallback`
      registered with a PendingIntent, so it survives process death. On each
      network change a receiver fetches `/routes` once.
    - Also refreshed whenever the tile is shown. No polling loop.
  - The code goes in `apps/phone/app`, with JVM tests for parsing, the
    route → label mapping and the notify/clear decision.
- **Volume:**
  - vnstat gains `tailscale0`.
  - The collector counts tailnet addresses (100.64/10,
    `fd7a:115c:a1e0::/48`) as class `tailnet`, per peer (address → peer name
    from tailscale status) and per program.
  - The report's Programs tab lists tailnet per peer. Tailnet traffic never
    counts toward the quota itself; its quota cost is tailscaled's public UDP.

## Packaging

- `modules/nixos/features/data-usage.nix` (`flake.nixosModules.data-usage`).
  It owns:
  - the probe (`pkgs.bpftrace`)
  - the collector service (`data-usage-collector.service`: root,
    `ProtectSystem=strict`, `StateDirectory=data-usage`, needs
    `CAP_BPF`/`CAP_PERFMON`/`CAP_SYS_ADMIN` for kprobes and
    `CAP_SYS_PTRACE` for other users' `/proc/<pid>/environ`)
  - the user timer, the CLI package and the launcher entry
  - options `preferences.data-usage.{enable, defaults}`
- The code lives in `modules/nixos/features/data-usage/`: `collector.py`,
  `probe.bt`, `cli.py`, `core.py` (shared: cycle math, forecast, address
  classes, SQLite schema), `report.html.tmpl`, and `tests/` (unittest, run at
  build time as in `agent-env`).
- Butternut imports the feature. Waybar picks it up automatically.
- Tests cover:
  - address classification
  - cgroup path → label (T3 scope, docker scope, units)
  - nix-daemon client attribution
  - cycle boundaries (reset day 31, February) and top-ups
  - the forecast: weekday learning, run-out date, "to last"
  - the verdict thresholds and notification once-per-cycle
  - transcript token parsing (fixture JSONL)
  - `bar` output shape
  - settings parse and defaults

## Left to the builder

- Exact kprobe symbols, and IPv6 address extraction.
- The SQLite schema and indices; how often to roll minute rows into hours.
- How the report page draws its charts: inline SVG like the mockup, no
  external libraries.
- The `docker events` listener: a thread inside the collector, or a second
  small unit.
- The `t3ctl` invocation and how it pages through projects (verify first;
  fallback above).

## Rollout

1. Metered home (one commit, deployable on its own).
2. The collector, probe and database, tested with fixtures. The user deploys,
   then checks "counted N%" against vnstat for a day. The agent doesn't see
   the real figures.
3. The CLI: `bar`, `today`, settings, forecast. Then the Waybar cell and the
   tooltip.
4. Tokens and T3 metadata, the report page, the launcher entry,
   notifications.

All of it goes in one branch and one PR. Commits follow the steps above.
