# T3 isolation mode on butternut: cut-over runbook

> Status 2026-11-29: **not switched on yet.** butternut is the only T3 server.
> The VM suite (`checks.t3code-user/-broker/-host/-ui/-desktop`, §9 of the
> design doc) now covers the deploy, the runbook commands, the browser and
> the desktop app; the switch is `preferences.agents.t3code.isolation.enable
> = true` in `hosts/butternut/agents.nix`, then these steps.

Design: `2026-11-28-t3-separate-user-spike.md`. Modules: `services.t3code`
(`modules/nixos/features/t3code.nix`), `services.agent-broker`
(`modules/nixos/features/agent-broker.nix`), wired from
`preferences.agents.t3code.isolation` (`modules/nixos/features/agent-t3code/_isolation.nix`),
enabled in `modules/nixos/hosts/butternut/agents.nix`.

What changes on the switch: the T3 server moves from the owner's user service
(`~/.t3`) to the `t3` system user (`/var/lib/t3code/.t3`), every Claude run
becomes a transient systemd unit as `agent-<project>` in a sandbox, and the
projects are `t3`'s own clones under `/var/lib/t3code/projects/<name>`.
The owner's checkouts under `~` are not touched and are not visible to
agents. The old state stays in `~/.t3` for the rollback.

Commands the switch installs (all for the owner, on butternut):

| Command | Does |
|---|---|
| `t3ctl <t3 subcommand…>` | the T3 CLI as `t3` (pair, auth, project, thread, environment) |
| `t3sh [cmd…]` | a shell or one command as `t3` with the server's environment |
| `t3-project-clone <name>` | clone a configured project as `t3` and register it |
| `agent-claude <name> [args…]` | Claude as that project's user, in its config dir (login) |
| `t3-pair <label>` | pairing code/QR for the desktop app or a phone |
| `t3-projects` | the server's registered projects (title, path) |
| `agent-login <name> gh\|glab` | the project user's own forge login (pushes, PRs/MRs as itself) |

## 0. Before deploying

- Finish or stop the running T3 threads: the switch stops the old server
  (its threads are not migrated; the SQLite file stays in `~/.t3/userdata`).
- Butternut on a monitor, logged in: the Claude logins below are
  interactive, and the desktop app has to be re-paired.

## 1. Deploy

```bash
just deploy butternut switch
systemctl status t3code agent-broker.socket t3code-tailscale-serve --no-pager
systemctl status t3code-register-projects --no-pager   # "skipping … not cloned yet" for now
journalctl -u t3code -b --no-pager | tail -n 20
```

Expected: `t3code.service` active, listening on 127.0.0.1:3773,
`https://butternut.tail1a9f7c.ts.net/` answers (the root `tailscale serve`
oneshot replaces the one the old server ran as the owner).

## 2. Logins for the server user

`t3` fetches, pushes and opens PRs with its own tokens (the owner's gh/glab
logins are not readable by it).

```bash
t3sh gh auth login --web --git-protocol https --hostname github.com --insecure-storage
t3sh glab auth login --hostname gitlab.com    # token flow, follow the prompts
t3sh gh auth status
```

## 3. Clone the projects

```bash
t3-project-clone nixconf
t3-project-clone routelab-monorepo
t3-project-clone d_abm
t3-projects
```

Each clone lands in its pre-created `t3:proj-<name>` directory (setgid, group
rwx by default ACL), so the project's agent user can write to it and to the
worktrees T3 creates under `/var/lib/t3code/.t3/worktrees/<name>/`.

## 4. Log each project's Claude in

One login per project user (nixconf: personal subscription; routelab and
d_abm: work). `agent-claude` opens Claude as that user in its config dir;
run `/login` inside, follow the URL, paste the code, then `/exit`.

```bash
agent-claude nixconf
agent-claude routelab-monorepo
agent-claude d_abm
```

Dev shells: direnv state belongs to the agent user. Allow (and pre-build)
each project's shell as that user once, so threads start `loaded`:

```bash
for p in nixconf routelab-monorepo d_abm; do
  doas -u "agent-$p" env -i HOME="/var/lib/agents/$p" PATH=/run/current-system/sw/bin \
    DIRENV_CONFIG=/etc/direnv direnv allow "/var/lib/t3code/projects/$p"
  doas -u "agent-$p" env -i HOME="/var/lib/agents/$p" PATH=/run/current-system/sw/bin \
    DIRENV_CONFIG=/etc/direnv direnv exec "/var/lib/t3code/projects/$p" true
done
```

Forge logins for the project users (so agents push and open PRs/MRs as
themselves; gh keeps the token in the user's `~/.config/gh/hosts.yml`):

```bash
agent-login nixconf gh
agent-login routelab-monorepo glab --hostname gitlab.com
agent-login d_abm gh
```

OpenCode: each project has its own `opencode serve` (`agent-<name>-opencode.service`,
as the project user, `127.1.0.<n>:41xx`, password generated at boot) that T3
attaches to as instance `OpenCode (<name>)`. Its model logins live in the project
user's home: `doas -u agent-<name> env HOME=/var/lib/agents/<name> opencode auth login`.

Android (routelab): `t3-android-sdk` from routelab's mobile shell now fills
`/var/lib/t3code/android/sdk` (group-writable by you); the AVDs are read from
`t3`'s clone. Restart the server afterwards: `doas systemctl try-restart t3code`.

## 5. Re-pair the clients

```bash
t3-pair desktop     # the app opens the pairing link: t3code-desktop "t3code://pair?pairingUrl=<url-encoded link>"
t3-pair phone
```

## 6. Smoke test

Start a thread on `nixconf` with the `Claude (nixconf)` instance (the model
picker lists one Claude per project; the broker refuses a mismatch with
"CLAUDE_CONFIG_DIR … is not this project's" on the provider's stderr).

```bash
systemctl list-units 'agent-nixconf-*' --no-pager      # one unit per running turn
ps -o user,pid,cmd -C claude                           # agent-nixconf, not hfahmi/t3
journalctl -u 'agent-broker@*' -b --no-pager | tail    # every request, allowed or refused
systemctl show agents-nixconf.slice -p MemoryMax
```

Then in the thread: a worktree thread (`git worktree` as `t3`, the agent
commits in it), an attachment (image/paste: the agent reads it from
`/var/lib/t3code/.t3/userdata/attachments`), a T3 terminal (`id -u` prints
`agent-nixconf`).

## Rollback

`preferences.agents.t3code.isolation.enable = false` on butternut, deploy. The
owner's user service comes back on `~/.t3` with its old threads. The new
state (`/var/lib/t3code`, `/var/lib/agents`) stays until removed by hand.

## Known gaps in this first cut

- **Pushing** works two ways: the agent as itself after `agent-login`
  (its own token), or T3's git panel as `t3` (its login).
- **Egress is open**: the research doc's layer 4 (allowlisting proxy) is
  not built; the units have `IPAddressAllow=any` so Claude reaches its API.
  Everything else of the sandbox applies (no owner home, no other project,
  0700 state dir hidden, read-only system, private /tmp, caps).
- **OpenCode threads** run against the project's own server, which T3 did
  not spawn: such threads have no T3 MCP tools (`delegate_task`,
  `t3_thread_*`); Claude threads keep them. OpenCode 1.x only checks its
  password on `/api/*`; the per-project loopback address keeps other
  projects out once egress is no longer `any` (previous point).
- **Claude hooks, skills, guidelines** are set up per project user at boot
  (`agent-claude-setup-<name>.service`), like the owner's `~/.claude`; the
  desktop notification hook has no session to notify in a system unit (ntfy
  still works when configured).
- **Terminal fallback**: T3 tries the configured terminal shell first and,
  if that spawn fails, falls back to `$SHELL`, `/bin/sh`… as `t3`. Both knobs
  point at the brokered shell, so a thread terminal is the project user's
  shell; a broker outage would make the next terminal a `t3` shell. Check
  with `id -un` in a new terminal after a broker change.
- **`/tmp` is private** to each run: an `html_preview` of a `/tmp` path
  fails; artifacts belong under the worktree.
- **`t3.json` commands and setup scripts** still run as `t3` after
  approval (design open question 2): never approve one you did not write.
- **Default model instance**: `isolation.defaultProject` (else the
  alphabetically first project); pick the project's instance when starting
  a thread in another project.
