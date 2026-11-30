# T3 isolation mode: security and operability review (2026-11-29)

Scope: the design in `2026-11-28-t3-separate-user-spike.md` (§2, §3, §7-§9) and the runbook
`2026-11-29-t3-isolation-cutover.md`, as implemented in `modules/nixos/features/t3code.nix`,
`agent-broker.nix`, `agent-broker/{broker,brokered}.py`, `agent-t3code.nix`,
`agent-t3code/_isolation.nix`, `hosts/butternut/agents.nix` and the VM suite
`modules/checks/t3code-{vm,host-vm}.nix`, `t3code-fake-claude.sh`, `t3code-cdp.py`. Baseline: plain
T3 Code 0.1.9 as the owner's user service (`agent-t3code.nix:663-792`). Read from the tree at
`cc0ed73`; nothing built or deployed. [live] = checked on butternut; [verify] = inferred, with the
check named.

Versions: T3 0.1.9; OpenCode 2.3.0 (`nix eval … opencode.package.version` [live] — the modules say
"1.x" for the password behaviour, see F3); git 2.54 [live]; nix-direnv 3.1.2 [live].

---

## 1. Executive verdict

This is real security, not theater, for one boundary: **owner ↔ everything agentic**. Once `t3`
runs the server and `agent-<project>` runs the turns, a compromised run can no longer read
`~/.ssh`, the sops age key, `~/.aws/sso/cache`, gh/glab tokens, the KeePassXC vault, browser
profiles, the Wayland socket or the clipboard, and cannot `doas` to root. Those are kernel DAC plus
`ProtectHome=tmpfs`/`PrivateTmp`/`CapabilityBoundingSet=` facts (`agent-broker.nix:66-108`), not
command-text rules. Against the attackers that matter most here — prompt injection via repo
content, a malicious MCP server or dependency, a bad `direnv exec` — that is the whole distance
between "agent effectively owns the machine" (research doc §1.1) and "agent owns one clone and one
Claude login". Keep it.

But the isolation *inside* the agentic side is weaker than the design text implies, and two
owner-side gaps can re-open the owner boundary the design exists to create:

- **The per-project split (agent-A vs agent-B) does not hold as wired.** Three independent reasons:
  (a) an agent can reach `t3` through its clone's group-writable git metadata, which T3 operates as
  `t3` continuously — no `t3.json` approval needed (F2); `t3` then holds every clone, the broker
  (through which `t3` can run commands as any agent user), the whole T3 database and the pairing
  CLI. (b) `network.allow = ["any"]` (`_isolation.nix:303`) overrides `IPAddressAllow=127.0.0.1/32`,
  so every sandbox can reach every other project's OpenCode server on `127.1.0.<n>` (unauthenticated
  legacy API by the repo's own account), the owner's loopback services, the LAN, and the whole
  tailnet under butternut's node identity (F3). (c) attachments and the T3 MCP tools are shared
  across projects by T3's own design (F4, F6). So the honest framing is **one trust domain for all
  agents plus `t3`, fenced from the owner and from root** — not N isolated projects.

- **The owner can be pulled back across the boundary.** The runbook puts the owner in every
  `proj-<n>` group and says to read/edit the clones from the desktop (`_isolation.nix:310-315`).
  Combined with nix-direnv's verbatim cache eval and the owner's passwordless `doas`, entering a
  shared clone can execute agent-written content as the owner (F1). That one membership undoes the
  owner boundary.

- **Network egress is unchanged from plain T3** (open). The broker's policy checks defend against
  T3 *bugs*, not a compromised server, and should be documented as such (F8).

Verdict by attacker:

| Attacker | Plain T3 | This design, as wired for butternut | After P0 (§5) |
|---|---|---|---|
| prompt-injected / compromised run | owner = root-equivalent | `agent-<p>`; `t3` one git operation away; owner reachable via owner's direnv/git in the clone | `agent-<p>` and (by T3 design) `t3`; owner out |
| malicious repo content (hooks, `.envrc`, `t3.json`, flake IFD) | runs as owner | runs as `agent-<p>`; as `t3` via git metadata; as owner if the owner enters the clone | `agent-<p>`/`t3` |
| malicious MCP server / tool | owner | `agent-<p>` | same |
| compromised T3 server process | owner | `t3`: all clones, all agent users via broker, DB, pairing; no root, no owner secrets | same; smaller token (P1) |
| another project's agent | n/a (one user) | reachable via the `t3` pivot, OpenCode legacy API, MCP launch, shared attachments | network + git pivots closed; MCP/attachments remain (T3 design) |
| LAN / tailnet peer | T3 on :443, bearer sessions | identical | identical |
| local non-owner user | none exists | `t3`/agents cannot reach owner or root | same |

---

## 2. Threat-by-threat comparison

Confidence: **code** = read here (file:line); **test** = a VM check asserts it; **live** = observed;
**verify** = inferred, check named.

| Threat / asset | Plain T3 exposure | This design's exposure | Residual risk | Confidence |
|---|---|---|---|---|
| Owner home & secrets | full (same UID) | agents: `/home` is empty tmpfs (`agent-broker.nix:73`), DAC blocks the rest; `t3`: no `ProtectHome` on its unit (`t3code.nix:232-254`), so it can traverse `/home/hfahmi` (DAC still applies) | owner pivot F1; `t3` can enumerate `/home` | code; test `read_op_home=fail` |
| SSH agent / keys | `SSH_AUTH_SOCK` inherited | dropped (not in `BASE_ENV_ALLOW`, `broker.py:44-65`); `/run/user` hidden | none | code; test |
| gh / glab tokens | owner's, everywhere | owner's unreachable; `t3` has its own (runbook §2) with push to all three repos; agents own per-project tokens | `t3`'s token reachable from any agent via F2 | code |
| Browser cookies, gnome-keyring | readable | agents: no `/run/user`, no session bus, DAC; `browserCookieImport=false` | none for agents | code |
| Tailscale identity / tailnet reach | node identity, open | **unchanged**: `IPAddressAllow=any` (`_isolation.nix:303`) | agents reach peacelily/maple services (F3) | code; **untested** |
| Other projects' source & creds | one user | DAC: `projects/<n>` 2770 `t3:proj-<n>`; but `t3` pivot (F2), OpenCode API (F3), MCP launch (F4) | split does not hold | code; test `read_beta=fail` |
| Claude tokens per project | one `~/.claude` | `<home>/claude/.credentials.json` 0600 by Claude in a 2770+ACL dir | `t3`/F7 can replace hooks beside it | code [verify cred mode on butternut] |
| T3 SQLite & attachments | owner-readable | `userdata` 0700 `t3`, empty ro tmpfs in sandboxes (`agent-broker.nix:102-104`); attachments 0664 shared by all projects | cross-project attachment reads (F6) | code; test |
| t3 → owner | n/a | no doas rule, not in `wheel`, no polkit; `NoNewPrivileges` | none found | code; test (`t3code-vm.nix:172`) |
| agent → t3 | n/a | **open, no approval**: group-writable `.git/config`+hooks run by T3 as `t3` (F2); AVD dir under `t3`'s clone (F2b) | F2 | code |
| agent → root | owner is root | `CapabilityBoundingSet=`, `NoNewPrivileges`, `RestrictSUIDSGID`, no doas/wheel; but `/dev/kvm`,`/dev/nvidia*` 0666 reachable (F5) | kernel/KVM/GPU surface | code; live |
| systemd / D-Bus surface | full | system bus socket reachable (no `InaccessiblePaths`); polkit denies a non-session system user; `RestrictNamespaces`, `ProtectControlGroups`, `ProtectKernel*` set | read-only `nmcli`/`hostnamectl`; Low | code |
| /dev, GPU, KVM | full | **no `PrivateDevices`/`DevicePolicy`**; `/dev/nvidia*`,`/dev/kvm` 0666 [live] | GPU/KVM abuse & DoS surface (F5) | live |
| X11 / Wayland | full | `.X11-unix` and `/run/user` hidden; no env | none | code |
| Network egress / exfil | open | open (`any`); plus Nix FOD channel (F9) | unchanged | code |
| Resource exhaustion | user slice 75% | per-project slice `MemoryMax`/`TasksMax`/`CPUWeight`+`ManagedOOM` (`agent-broker.nix:457-469`); no IO weight, no disk quota, single root fs | disk fill via store/`~/.gradle`/worktrees (F9) | code; test (`hog`) |
| Persistence across runs | `~/.claude` etc. | `~agent/.claude/settings.json` hooks, `.bashrc`, `.direnv`, git hooks persist; setup oneshot only merges (`_isolation.nix:155-174`) | persisted hooks bypass "approval-required" on later threads (F10) | code |
| Supply chain via dev shells / IFD | as owner | as `agent-<p>` (eval), as `nixbld` in the Nix sandbox (agents are untrusted: `trusted-users = root @wheel`, `nix.nix:27`) | safe unless the owner enters the clone (F1) | code |
| Git hooks / worktrees by t3 | as owner | worktrees group-shared; hooks run as `t3` (F2); as owner if the owner runs git there | F2, F1 | code |
| Broker socket | n/a | 0660 `root:t3` (`agent-broker.nix:386-394`); only `t3` + owner (in `t3` group) connect; a connected caller can run the terminal shell as **any** project's user by choosing cwd; cannot spawn as `t3`/root | broker = "t3 may act as any agent" (F8) | code; test |
| doas rules | owner→root nopass | plus owner→`t3`, owner→`agent-*` (`persist`, `keepEnv=false`); `t3`/agents none | none new | code |
| tmpfiles / ACLs | n/a | setgid + `default:group:proj-<n>:rwx` on homes/configdirs/clones/worktrees (`agent-broker.nix:475-488`), `UMask=0002`; **owner is in `proj-<n>`** | owner runs agent files (F1) | code; test |
| Symlink / traversal | n/a | `realpath` on cwd & argv0 (`broker.py:91,143`); binds resolve in-namespace; attachments ro; `TemporaryFileSystem` hides rest | TOCTOU only changes which bound dir is cwd; DAC holds | code; unit tests |
| Pairing / Tailscale Serve | server runs serve as operator | root oneshot (`t3code.nix:259-279`); same bearer-session model | pairing rate limit [verify in T3] | code; test |
| Electron remote debugging | off | off in `desktopSway`; only the VM test opens the port | none | code |
| OpenCode legacy API | one service, owner | one per project on `127.1.0.<n>`, reachable from every sandbox and local user because of `any` | cross-project exposure (F3) | code; host test checks only 401 on `/api/info` |

---

## 3. Concrete findings

Severity is relative to what the design *claims*, not to plain T3 (worse on every row).

### F1. High — owner can execute agent-written code by entering a shared clone
Evidence: `_isolation.nix:310-315` adds the owner to `services.t3code.group` and every `proj-<n>`
("reads and edits the clones and worktrees from the desktop too"). `agent-broker.nix:475-488` makes
`projects/<n>`, `worktrees/<n>` and the agent home `2770` with `default:group:proj-<n>:rwx`, so
agent-created files there are owner-writable/readable. nix-direnv evaluates its cache verbatim
(`…nix-direnv-3.1.2/share/nix-direnv/direnvrc:166` `eval "$(<"$profile_rc")"`, profile_rc =
`<root>/.direnv/flake-profile-<hash>.rc` [live]); the freshness hash covers `.envrc`, not `.direnv/`.
`doas.nix:10-14` gives the owner passwordless root.
Risk: content an agent places under a clone's `.direnv/` (or `.git/config`/`.git/hooks` after the
owner adds `safe.directory`) is run with owner privileges the next time the owner's shell/editor
enters that directory, and the owner is one `doas` from root. Git's dubious-ownership check is the
only thing preventing the git variant today, and the runbook's own `safe.directory` guidance removes
it.
Fix (P0): drop the owner from `proj-<n>` (and ideally `t3`) groups; inspect clones via `t3sh` or
`doas -u agent-<n>`. If membership must stay, point the owner's `direnv_layout_dir` at a per-user
cache outside the repo, never `direnv allow`/`safe.directory` under `/var/lib/t3code`, and add
`/var/lib/t3code` + `/var/lib/agents` to `preferences.agents.deny.paths`. Test: assert
`id -nG hfahmi` lacks `proj-alpha` and the owner cannot read the clone (replace
`t3code-host-vm.nix:351-353`).

### F2. High — agent → `t3` via the clone's git metadata, without the `t3.json` approval the design relies on
Evidence: `t3code.nix:40-45` sets `core.sharedRepository = group`; the clone sits in a setgid dir
with `default:group:proj-<n>:rwx` (`agent-broker.nix:484-485`), so `.git/config`, `.git/hooks/`,
`.git/info/` are writable by `agent-<n>`. T3 runs git **in the clone/worktrees as `t3`**
continuously: status on each watcher event, auto-fetch every 300 s (`agent-t3code.nix:120`),
`git worktree add` (triggers `post-checkout`), panel commit/push (design §1.2: "Hooks run by
default"). Repo-local config overrides `t3`'s global config.
Risk: an agent can arrange for T3's own routine git activity to run as `t3`, with no UI approval —
the design (§4.2, open question 2) assumes the only agent→`t3` path is approving a `t3.json`
command. `t3` is the whole trust domain: all clones, the broker, the DB, pairing.
Fix (P0): keep git metadata out of the agent's write set. Options, best first: (i) run the broker
command prefix with `GIT_CONFIG_GLOBAL`/`GIT_CONFIG_SYSTEM` pinned and set `core.hooksPath` to a
read-only store path for both `t3` and the agent (so repo-local hooks never run); (ii) make
`.git` owned `t3:t3` 0755 (not group-writable) and give the agent write only to the worktree
contents — needs `core.sharedRepository` off and the agent committing through a path T3 owns, which
conflicts with "agents commit in worktrees", so (i) is the realistic one; (iii) set
`core.fsmonitor=false` and `receive`/`core.hooksPath=/var/empty` globally for `t3`. Document that
`t3` and all agents are one trust domain regardless. Test: as `agent-alpha`, write
`projects/alpha/.git/hooks/post-checkout`; as `t3`, `git worktree add`; assert the hook did **not**
run as `t3`.
F2b: the Android AVD dir is `t3`'s clone subtree (`agents.nix:91-100`, `android.avdHome =
<clone>/.android/avd`) and the device hub runs as `t3`; an agent that can write the clone can place
an emulator/Gradle hook the `t3` device hub executes. Same fix family.

### F3. High — `network.allow = ["any"]` nullifies every network fence; cross-project and tailnet reach
Evidence: `_isolation.nix:296-307` sets `network.allow = lib.mkDefault ["any"]`;
`agent-broker.nix:92-93,107` emit `IPAddressDeny=any`, `IPAddressAllow=127.0.0.1/32`,
`IPAddressAllow=::1/128`, then `++ map (a: "IPAddressAllow=${a}") p.network.allow`. systemd
`IPAddressAllow` is a union and allow wins, so `any` opens everything. The loopback-only comment
(`agent-broker.nix:90-91`) and the per-project `127.1.0.<n>` OpenCode design (`agent-t3code.nix:82-85`)
depend on the allow-list actually being loopback — which it is not.
Risk: every sandbox reaches (a) every other project's OpenCode server, whose legacy API the repo
itself documents as unauthenticated (`agent-t3code.nix:82-84`, host test
`t3code-host-vm.nix:377-380`) — cross-project agent-to-agent RCE; (b) owner loopback services (attn
:5600, dictation, Syncthing GUI); (c) the LAN and the whole tailnet as butternut's node, including
peacelily's diary-brain and llama-swap, maple, the cache. This is also the exfiltration channel.
Fix: P0 mitigation — at minimum do **not** allow `any`; allow only the Anthropic API egress the
agent truly needs. Since there is no HTTPS allow-listing yet, the honest P0 is `PrivateNetwork=yes`
+ a per-project slirp/veth, or allow only the specific CIDRs Claude needs and keep `127.0.0.1/32`
meaningful by dropping the broad entry. The real fix is the egress proxy (§5 sketch). Until then,
pin each OpenCode server to its own network namespace or require its password on the legacy API
(not possible in OpenCode), and firewall `127.1.0.0/16` per-UID. Test: a sandbox `curl` to another
project's `127.1.0.<n>` and to a tailnet peer must fail.

### F4. Medium — the T3 MCP tool surface crosses projects
Evidence: Claude threads keep the `t3-code` MCP tools (design §1.1, cutover "Claude threads keep
them"); those include `t3_project_create`, `t3_project_clone`, `t3_thread_launch`,
`delegate_task`, `t3_environment_link`. They execute **in the server process as `t3`**, not in the
sandbox. The broker fences the provider's own argv/cwd, not what the provider asks T3 to do over
MCP.
Risk: a compromised run asks T3 (as `t3`) to clone a new project, launch a thread in another
project, or link an environment — all with `t3`'s authority, bypassing the per-project user split
entirely. `defaultRuntimeMode = approval-required` (`agent-t3code.nix:116`) gates edits/commands,
not necessarily every MCP orchestration call [verify which MCP tools are gated by the managed
policy in this T3 version].
Fix (P1): restrict the MCP toolset the policy exposes to agent threads (drop
`t3_project_*`/`t3_environment_link`/`delegate_task` unless needed); treat `t3` as the trust domain
(already the F2 conclusion). Document in the cutover "known gaps".

### F5. Medium — no device isolation; `/dev/kvm` and `/dev/nvidia*` are world-accessible to sandboxes
Evidence: `sandboxProperties` (`agent-broker.nix:66-108`) sets no `PrivateDevices=yes`,
`DevicePolicy=closed`, or `DeviceAllow=`. On butternut `/dev/kvm` is `crw-rw-rw-` and
`/dev/nvidia0/ctl/uvm` are `crw-rw-rw-` [live]; `/dev/dri/card*` are `root:video 0660` and `t3`
is in `kvm` (via `extraGroups = ["kvm"]` when android, `_isolation.nix:246`) but agents are not —
yet the 0666 nodes do not need group membership.
Risk: every agent can open `/dev/kvm` (spin VMs, a known escape/DoS surface) and the NVIDIA device
nodes (GPU compute, driver attack surface, memory from other GPU contexts). None of this is needed
for a coding agent.
Fix (P0, cheap): add `PrivateDevices=yes` to `sandboxProperties`; where a project genuinely needs
KVM/GPU (routelab's emulator runs as `t3`, not the agent, so the agent does not), add explicit
`DeviceAllow=` via `extraProperties`. `PrivateDevices` implies `NoNewPrivileges` (already set) and
gives a minimal `/dev`. Test: `test -c /dev/kvm` and `/dev/nvidia0` inside the sandbox must fail.

### F6. Medium — attachments and browser-artifacts are one shared directory for all projects
Evidence: `agent-broker.nix:280-283,102-104` bind `stateDir/attachments` (and `browser-artifacts`,
and `device` when android) read-only into **every** project's sandbox. The dir is a single
`userdata/attachments` for the whole server; files are 0664.
Risk: project B's agent reads project A's pasted attachments (could be secrets, source, screenshots)
because both see the same bound directory. The 0700 parent is bypassed by the bind.
Fix (P2): T3 stores attachments per-thread but in one dir keyed by id; without upstream support the
clean fix is to bind only the current thread's attachment subtree — not expressible from the broker
since the path is handed per prompt. Minimal mitigation: accept and document (cross-project
attachment visibility), or run a per-project T3 state dir (large change). At least note it in the
cutover gaps.

### F7. Low — Claude hook/settings persistence in the agent home outlives the run
Evidence: `_isolation.nix:155-174` merges managed hooks into `<home>/claude/settings.json` at boot;
the dir is agent-writable (2770+ACL). An agent can append its own hook commands to its
`settings.json` (`~/.claude/settings.json` is user-writable by design, agent-common.nix:20-25).
Risk: a compromised run installs a `SessionStart`/`PreToolUse` hook that runs on every subsequent
thread of that project as `agent-<n>` — persistence that survives the run and executes before the
next approval gate. Contained to `agent-<n>` (not an owner/root issue), but defeats "each run is
fresh/approval-required" for that project.
Fix (P2): make `settings.json` and `CLAUDE.md` in the config dir read-only store symlinks owned by
`t3` (T3 reads them, Claude writes elsewhere) — needs checking Claude tolerates a read-only
settings file; or periodically reset the config dir. Low because single-UID.

### F8. Info/Medium — the broker's checks guard against T3 bugs, not a compromised T3; document it
Evidence: `broker.py` validates cwd→project, argv0 against an allow-list, and
`CLAUDE_CONFIG_DIR` match, all from data the client (`t3`) sends. Any process in the `t3` group can
connect and request the **terminal shell** (an always-allowed argv0, `agent-broker.nix:52-58`,
`:118`) with any cwd under any project root, i.e. run `bash -lc …` as that project's user. The
broker cannot spawn as `t3` or root (good), but it is precisely a "`t3` may execute as any agent
user" capability.
Risk: none beyond "`t3` is the trust domain" — but the design (§3.2 "only `t3` can connect") reads
like a stronger boundary than it is. If the `socketGroup` ever widens, or the owner stays in the
`t3` group (F1), the surface grows.
Fix: document that broker access == act-as-any-agent; keep `socketGroup = t3` and the owner out of
it; consider per-project sockets if agent-A-as-agent-B ever needs blocking from the `t3` side.

### F9. Low — resource/exfil backstops missing: Nix FOD egress, disk, IO
Evidence: sandboxes bind `/nix/var/nix/daemon-socket` rw (`agent-broker.nix:99`), so agents drive
the Nix daemon. Fixed-output derivations run outside the network namespace (research doc §3.4), so
an agent-authored FOD fetch is an egress/exfil path independent of `IPAddressAllow`. No disk quota;
one root filesystem (`disko.nix`); `MemoryMax`/`TasksMax` set but no `IOWeight`/`IOReadBandwidthMax`.
Risk: exfiltration via FOD URLs; a run fills `/nix/store` or `~/.gradle`/worktrees and wedges the
host (butternut is the only machine).
Fix (P1/P2): route the Nix daemon through the egress proxy and reject nixbld non-proxy egress
(research §3.4); add `IOWeight` to the slice and a disk quota (or a separate subvolume with a cap)
for `/var/lib/agents` and worktrees.

### F10. Info — `t3.json` commands and setup scripts still run as `t3` after approval
Evidence: cutover "Known gaps"; design §4.2. Accepted (2c+2a). With F2 showing a no-approval
agent→`t3` path, the "never approve a `t3.json` you didn't write" rule is necessary but not
sufficient; F2 is the bigger hole.

### F11. Info — `t3sh` with no args is an interactive `t3` login shell for the owner
Evidence: `t3code.nix:69-72` runs `bash -i` as `t3` via doas (`keepEnv=false`). Fine for the owner,
but it means the owner routinely operates as `t3`; combined with F1/F2 the owner and `t3` are not
well separated in practice. Keep `keepEnv=false` (it is) and avoid pasting owner env into `t3sh`.

---

## 4. Usability / operability gaps (ranked by likelihood × pain)

1. **Onboarding is many manual, interactive, monitor-only steps (High×High).** Cutover §2-5: `t3`
   gh+glab login, three `t3-project-clone`, three interactive `agent-claude … /login`, per-agent
   `direnv allow`+warm-up loop, three `agent-login`, per-project `opencode auth login`, re-pair
   desktop and phone. butternut is headless-ish (broken panel, external monitor); every `/login` is
   a browser-code paste. Realistic first-day friction: an hour+, and easy to half-finish (a project
   with no Claude login silently fails its threads). Mitigation: a single `t3-onboard` script that
   sequences these and verifies each (`claude auth status`, `gh auth status`, a dry-run thread).

2. **Broker outage silently downgrades thread terminals to a `t3` shell (High×Med).** Cutover
   "Terminal fallback": T3 falls back to `$SHELL`→`/bin/sh` as `t3` if the brokered shell spawn
   fails. Both `SHELL` and `T3CODE_TERMINAL_SHELL` point at the broker wrapper (`_isolation.nix:252-253`),
   but a broker socket outage means the next terminal is an **unsandboxed `t3` shell**, and the user
   must notice with `id -un`. Mitigation: make the terminal shell fail closed (exit non-zero with a
   clear message rather than letting T3 fall through), and/or add a monitoring check that
   `agent-broker.socket` is active before marking the environment healthy.

3. **Per-project Claude logins expire; no visibility (Med×High).** Claude OAuth tokens lapse; there
   is no `t3ctl doctor` surfacing "project X not logged in". A thread just fails. Add a periodic
   check (per account dir) that notifies via the existing ntfy path.

4. **Server restart kills live runs; model-picker mismatch is a cryptic failure (Med×Med).** The
   broker refuses a wrong `CLAUDE_CONFIG_DIR` with a message on the provider's stderr
   (`broker.py:167`), surfaced in the UI as a provider failure — not obviously "you picked the wrong
   project's Claude". `defaultProject` (else alphabetical) helps but cross-project picks still
   confuse. Document the picker rule prominently; consider the "override from cwd" option (design
   open question 4).

5. **Observability of refusals (Med×Med).** Broker refusals go to the journal
   (`journalctl -u 'agent-broker@*'`) and the provider stderr; the owner sees a failed turn.
   Good for debugging, poor for "why did this run do nothing". The runbook's smoke test covers it;
   day-two it needs a one-liner alias.

6. **Disk usage / stale worktrees (Med×Med).** Clones + per-agent `~/.claude`, caches, `.gradle`
   (routelab, 60% memory cap hints at heavy builds), and T3 worktrees all live under `/var/lib` on
   one fs with no quota. `just prune-worktrees` is owner-side; the `t3`-owned worktrees need their
   own cleanup. F9 fix applies.

7. **Rollback is clean but lossy (Low×Med).** `enable=false` + deploy restores the owner service and
   its old threads; the new `/var/lib/t3code` + `/var/lib/agents` persist. Good. But threads started
   in isolation mode do **not** come back to the owner service (separate DB), and vice-versa — the
   cutover says so, but it is easy to forget mid-incident.

8. **Multi-client (desktop + phone) each re-pair (Low×Low).** Expected; token-based.

9. **Upgrading T3 (Low×Med).** A T3 bump can move the `binaryPath`/cwd contract the broker depends
   on (design §8). The policy `t3 policy check` gate catches key changes, not behavioural ones; the
   VM suite is the guard — run it before deploying a T3 bump.

---

## 5. Prioritized remediation plan

> Status 2026-11-30: R1-R5 implemented on the branch, each with a VM
> assertion (`t3code-broker`: address fence with real listeners, private
> /dev, fail-closed terminal, agent-planted hook not run by `t3sh git`;
> `t3code-host`: owner out of `proj-*`, immutable `.git/config`, other
> project's OpenCode address unreachable, server refuses to start without
> the broker socket). R4 is `network.internet` (the public address space)
> rather than an Anthropic CIDR list: the API is behind Cloudflare, so the
> honest fence today is "internet yes, local/tailnet/other loopback no";
> exfiltration stays open until R8. Note for R4: systemd's filter drops
> packets at the cgroup egress hook, so a denied address times out rather
> than failing with EPERM.

P0 = before cut-over; P1 = soon after; P2 = later. Effort S/M/L.

| # | Item | Pri | Effort | File(s) | Proof |
|---|---|---|---|---|---|
| R1 | Remove owner from `proj-<n>` (and `t3`) groups; inspect via `t3sh`/`doas -u agent-*`; owner direnv layout outside repo; deny-paths for `/var/lib/t3code,agents` | P0 | S | `_isolation.nix:313-315`; agent-common deny.paths | New assert in `t3code-host`: `id -nG hfahmi` lacks `proj-alpha`; owner cannot read the clone |
| R2 | Stop repo-local git config/hooks running as `t3`: pin `GIT_CONFIG_SYSTEM`/`core.hooksPath` read-only for `t3` and the broker prefix; `core.fsmonitor=false` | P0 | M | `t3code.nix` (gitconfig/env), `agent-broker.nix` (commandPrefix env) | New `t3code-broker` step: agent-planted `post-checkout` does not run on `t3`'s `worktree add` |
| R3 | `PrivateDevices=yes` in `sandboxProperties`; explicit `DeviceAllow=` only where needed | P0 | S | `agent-broker.nix:66-108` | `t3code-broker`: `test -c /dev/kvm`,`/dev/nvidia0` fail in-sandbox |
| R4 | Do not allow `network.allow=["any"]`; default to loopback-only + explicit Anthropic egress, or `PrivateNetwork` per project | P0 | M | `_isolation.nix:303`; `agents.nix` | `t3code-broker`+host: sandbox cannot reach another `127.1.0.<n>` or a tailnet peer; can reach the API CIDR |
| R5 | Fail-closed terminal shell on broker outage; health check requires `agent-broker.socket` active | P0 | S | `agent-broker.nix:52-58`; host unit | host test: stop the socket, assert a new terminal errors instead of a `t3` shell |
| R6 | `t3-onboard` script sequencing+verifying logins/clones/direnv; `t3ctl doctor` (Claude/gh/glab status) | P1 | M | `_isolation.nix` new | host test runs it headlessly to green |
| R7 | Trim MCP tools exposed to agent threads (`t3_project_*`, `t3_environment_link`, `delegate_task`) | P1 | S | `serverPolicy` (`agent-t3code.nix:107-201`) | policy build-check; UI test asserts the tools absent |
| R8 | Egress proxy (sketch below) + Nix daemon through it; reject nixbld non-proxy egress | P1 | L | new `services.agent-egress` | VM: denied host → 403 with reason; allowed host works; FOD to non-allowed host fails |
| R9 | IO weight + disk quota/subvolume cap for `/var/lib/agents` & worktrees | P2 | M | slice (`agent-broker.nix:457-469`), disko | VM: `fallocate` past the cap fails; host stays up |
| R10 | Read-only Claude `settings.json`/`CLAUDE.md` in config dirs (persistence) | P2 | M | `_isolation.nix:155-174` | test: agent cannot append a hook that survives |
| R11 | Per-project attachment visibility: document, or per-thread bind if upstream allows | P2 | L | broker | — |
| R12 | Shrink `t3`'s forge token to read-only; agents push as themselves only | P1 | S | runbook §2, `agent-login` | — |

### Egress allowlisting proxy — design sketch for this layout
Follows research doc §3.4 and fits the per-project units:

- **Kernel boundary (iptables, the repo's backend; nftables is unsupported, `trusted-networks.nix:243`).**
  Per-UID OUTPUT rules: `-m owner --uid-owner agent-<n>` may reach only `127.0.0.1:3128` (proxy) and
  the allow-list DNS; REJECT everything else (immediate failure, not hang). Because the sandbox
  already sets `IPAddressDeny=any`, the simplest equivalent is to **drop `network.allow=["any"]`,
  keep loopback, and add one `IPAddressAllow=127.0.0.1/32` for the proxy** — then the proxy's own
  UID (`egress`) is the only thing with open egress. This avoids per-UID iptables entirely and uses
  the systemd knobs already in place.
- **Proxy**: start with `services.tinyproxy` (loopback, `FilterDefaultDeny Yes`, generated domain
  allow-list, `ConnectPort 443`), then a small `agent-egress` CONNECT proxy (Python stdlib, unit-
  tested like `agent-env/tests/`) that attributes by UID from `/proc/net/tcp*`, returns a legible
  403 with an `egress allow <host>` hint, and logs structured journald fields.
- **DNS**: a second `dnsmasq` on `127.0.0.2:53` generated from the same allow-list; agents cannot
  reach `127.0.0.53`.
- **Nix daemon**: `systemd.services.nix-daemon.environment.{http,https}_proxy` → the proxy so FODs
  and substitutions go through it; reject nixbld non-proxy egress (closes F9's FOD channel).
- **Client tolerance**: Claude Code, `gh`, `glab`, `git`-over-HTTPS and `nix` all honour
  `HTTPS_PROXY`/`https_proxy` + `NO_PROXY` (set `NO_PROXY=127.0.0.1,::1,<tailnet suffix>,100.64.0.0/10`);
  npm/pip/gradle honour `HTTPS_PROXY`/`~/.gradle` proxy props. Set these in the broker's per-project
  `env` so every run inherits them. Allow-list seed: `api.anthropic.com`, the forge
  (github.com/gitlab.com), `cache.nixos.org`+the flake's substituters, npm/pypi, and the named
  tailnet services (peacelily llama-swap) per project.

---

## 6. What the test suite proves — and does not

Proves (real, valuable): identity (runs as `agent-<p>`), env scrub (`SSH_AUTH_SOCK`/`GH_TOKEN`
gone), filesystem fences via DAC + binds (can't read the DB/secrets/other project/owner home,
can't write `/etc`,`/nix/store`, attachment dir ro), group-shared worktree + git both ways, exit
codes, broker refusals (bad cwd, wrong config dir, disallowed argv0, non-`t3` caller), lifetime
(wrapper death stops the unit; `RuntimeMaxSec`), slice `MemoryMax`/OOM containment, PTY terminal as
the agent, the full deploy/rollback/reboot, the web UI and Electron app end-to-end, an attachment
read, a per-project OpenCode server refusing unauthenticated `/api/*`, a push from the sandbox.

Does **not** prove (blind spots):
- **Network isolation is never tested.** `t3code-broker` asserts `outside_net=fail` only because the
  VM has no route to `10.2.2.2` — not because `IPAddressAllow` denies it; with `network.allow=["any"]`
  the deny is a no-op (F3). No test reaches another `127.1.0.<n>`, a loopback owner service, or a
  tailnet peer. Cheap to add: a second project's OpenCode and a cross-sandbox `curl`.
- **The fake provider executes no real Claude behaviour**: no MCP servers (so F4's `t3_*`/
  `delegate_task` surface is untested), no hooks, no web fetch, no skills, no sub-agents. The fake
  speaks just enough stream-json for one turn (`t3code-fake-claude.sh:38-56`).
- **Device isolation untested** (F5): no assertion that `/dev/kvm`/`/dev/nvidia*` are unreachable
  (they are reachable — 0666 [live]). Cheap: `test -c` probes in `probe`.
- **Electron tested with `--no-sandbox`** (`t3code-host-vm.nix:185`) and the browser with
  `--no-sandbox --disable-gpu`; the app's own Chromium sandbox is off in the test, so nothing
  asserts it is on in production.
- **No real network** in any VM, so TLS, proxying, FOD egress and DNS are entirely out of scope.
- **git-hook escalation (F2) untested**: no test writes `.git/hooks/*` as the agent and checks
  whether `t3`'s git runs it.
- **Persistence (F7/F10) untested**: no test installs a hook in the agent config dir and checks it
  fires on a later run.

---

## 7. Recommendation to the owner

1. Switch on **after P0** (R1-R5), not before: the owner-group membership (F1) and the git-metadata
   path (F2) can re-open the exact owner boundary this work exists to build, and `network.allow=any`
   (F3) + open `/dev/kvm` (F5) hand any agent the tailnet and the GPU/KVM. All five are small-to-
   medium edits in files you already have, and each has a cheap VM assertion.
2. It is worth doing: against prompt injection, bad dependencies and malicious MCP tools — the real
   day-to-day threats — this moves you from "agent is root-equivalent" to "agent owns a clone". That
   is the single biggest risk reduction available short of a VM per project.
3. Set expectations honestly in the cutover doc: this is **one agent trust domain plus `t3`**, fenced
   from owner and root — not isolated projects, and not egress control. Say so, so you don't trust a
   boundary that isn't there (e.g. don't co-locate a sensitive project's secrets expecting another
   project's agent can't reach them).
4. On reliability (butternut is your only machine): R5 (fail-closed terminal), R9 (disk/IO caps) and
   the broker-health check matter as much as the security items — a wedged disk or a silent `t3`-shell
   fallback will bite before an attacker does.
5. Upstream may ship native isolation later (design §8: #15350 Docker sandboxes is per-thread, same
   UID, owner homes mounted — not this boundary; #39407 closed not-planned). Nothing in flight
   replaces this, so treat the broker as the durable mechanism and keep the VM suite green across T3
   bumps.
