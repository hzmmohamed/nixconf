# Kiro in T3 Code on butternut — design (2026-12-07)

## Intent

Use Amazon's Kiro agent from butternut's T3 Code, with **two subscriptions**
side by side: a personal account and a TfC work account, picked per thread
the way `claudeAgent` / `claudeWork` are today.

## Goals, non-goals, anti-goals

- Goals: "Kiro (personal)" and "Kiro (work)" in T3's picker on the owner
  server (port 3773); threads start in the project's dev shell like Claude and
  OpenCode; `kiro-cli` / `kiro-work` work in a terminal (login, chat);
  telemetry, auto-update and content sharing off.
- Non-goals: the isolated T3 server (3774) — Claude/OpenCode stay its only
  providers until the cut-over; Kiro on other hosts (the feature is opt-in per
  host); Kiro as T3's text generator (the driver doesn't support it — Claude
  keeps titles, commits, PR text).
- Anti-goals: the two accounts sharing credentials or config; long-lived API
  keys on disk; Kiro silently self-updating outside Nix.
- Auth (user requirement): no hand-made API tokens or secrets copied by
  hand. Every account signs in with Kiro's OAuth login: `kiro-cli login`
  (browser on butternut) or `--use-device-flow` (URL + one-time code, any
  browser, e.g. over SSH). `KIRO_API_KEY` stays unused.

## Facts this rests on (verified on butternut)

- T3 0.1.14 ships a `kiro` driver (Early Access, off by default,
  `supportsMultipleInstances`). It spawns
  `<binaryPath> acp --agent-engine=v3 --auth-method=cli`, probes
  `--version`, `whoami --format json`, `chat --list-models`. Its only config
  fields are `binaryPath` (default `kiro-cli`) and `customModels`; the
  instance `environment` offers `KIRO_API_KEY`. Supported runtime modes:
  approval-required and full-access (Autopilot). MCP tools, subagents,
  steering: yes. Text generation: no.
- The driver's comments target Kiro ≥ 2.27. nixos-26.05 has `kiro-cli` 2.3.0
  (too old); **nixpkgs-unstable has 3.3.0** (unfree; FHS-wrapped so its
  extracted `bun` runs). Built here; `acp --agent-engine=v3 --auth-method=cli`
  answers ACP `initialize` (agent 3.3.0, auth method `kiro-login`).
- `t3 policy check` accepts `kiro` in `limits.providers.allowedDrivers`.
- Kiro state: config (settings `cli.json`, agents, steering, MCP) under
  `$KIRO_HOME` (default `~/.kiro`); credentials in
  `$XDG_DATA_HOME/kiro-cli/data.sqlite3`. `KIRO_DATA_DIR` is ignored.
- Settings keys: `telemetry.enabled`, `app.disableAutoupdates`,
  `codeWhisperer.shareCodeWhispererContentWithAWS`.
- Login: `kiro-cli login [--license free|pro] [--identity-provider <url>
  --region <r>] [--social google|github] --use-device-flow` (device flow works
  over SSH).

## Approaches

1. **Wrapper per account (chosen).** `kiro-cli` (personal: defaults) and
   `kiro-work` (own `KIRO_HOME` + `XDG_DATA_HOME`), each with a
   `*-devshell` variant used as that T3 instance's `binaryPath`.
   Everything in Nix; terminal login is just `kiro-work login`; the wrapper
   can keep the XDG link folder fresh.
2. Instance environment: one pinned binary, `KIRO_HOME`/`XDG_DATA_HOME` in
   the work instance's T3 `environment`. Same isolation, but lives in mutable
   settings.json, no terminal command, link folder needs an activation step.
3. `KIRO_API_KEY` per instance from sops: no login, but Pro-only and
   long-lived keys on disk.

The user picked 1. Neither 1 nor 2 lets the accounts leak into each other.

## Design

**New feature `modules/nixos/features/agent-kiro.nix`** →
`flake.nixosModules.agent-kiro`, imported by butternut's `agents.nix`.

- Package: `kiro-cli` from `inputs.nixpkgs-unstable` with `allowUnfree`
  (pattern of `immich.nix` / `ai-server.nix`), exposed as
  `preferences.agents.kiro.package` (read-only) for agent-t3code.
- Option `preferences.agents.kiro.accounts` (attrsOf submodule, mirroring
  `claudeAccounts`): `instanceId`, `displayName`, `command`, `homeDir`
  (KIRO_HOME relative to $HOME), `dataDir` (null → default XDG data).
  Defaults:
  - `personal`: instanceId `kiro`, "Kiro (personal)", command `kiro-cli`,
    `.kiro`, dataDir null.
  - `work`: instanceId `kiroWork`, "Kiro (work)", command `kiro-work`,
    `.kiro-work`, dataDir `.local/share/kiro-work`.
- Wrappers (home packages):
  - Accounts with a non-default home get a `<command>` script: sets
    `KIRO_HOME=$HOME/<homeDir>`; when `dataDir` is set, refreshes
    `$HOME/<dataDir>` as a link farm (one symlink per entry of
    `~/.local/share` except `kiro-cli`, real `kiro-cli/` kept) and sets
    `XDG_DATA_HOME` to it, so direnv/nix/etc. run by Kiro still see the real
    data; then `exec kiro-cli "$@"`.
  - `<command>-devshell` per account: `agent-devshell <userBin>/<command>`
    (as `claude-devshell`). The personal one is `kiro-devshell`.
- Managed config per account home (activation, merge — Kiro rewrites
  `cli.json`, so no read-only store link): `telemetry.enabled=false`,
  `app.disableAutoupdates=true`,
  `codeWhisperer.shareCodeWhispererContentWithAWS=false`; the shared
  guidelines as `<homeDir>/steering/agent-guidelines.md` (store link).
- Persistence note for impermanence hosts: `.kiro*`, `.local/share/kiro-cli`,
  `.local/share/kiro-work` (butternut isn't impermanent; documented only).

**agent-t3code changes (owner server, `isoMode = false` only), gated on
`config.preferences.agents.kiro.enable` (option declared by agent-kiro;
agent-t3code checks `config.preferences.agents ? kiro`):**

- `allowedDrivers` += `"kiro"`. **No driver pin**: a pin is per driver and
  would force one binaryPath on both instances.
- `programs.t3code.userSettings.providerInstances` += one entry per account:
  `{driver = "kiro"; enabled = true; displayName; config.binaryPath =
  "<userBin>/<command>-devshell";}`.
- `defaultModelSelection` / `textGenerationModelSelection` unchanged
  (Claude).

**butternut**: import `agent-kiro`, `preferences.agents.kiro.enable = true`.

**User steps after deploy** (paste-ready, in the PR body):
`kiro-cli login --use-device-flow` (personal; Builder ID or social) and
`kiro-work login --license pro --identity-provider <TfC start URL> --region
<region> --use-device-flow`; then T3 → Settings → Providers → Refresh.

## Verification

- `just check` (eval-all, lint, fmt); `nix run .#fleet -- affects` → butternut
  (and any host importing agent-t3code only if its policy changes — it
  shouldn't: gated).
- Build the wrappers; `kiro-work whoami --format json` with a temp HOME shows
  separate `KIRO_HOME`/data dirs; link farm contains direnv etc.
- Policy file for butternut passes `t3 policy check` (build-time gate).
- After deploy (user): both instances "ready" in T3 after login; a Supervised
  Kiro thread asks for approval; a thread in nixconf shows
  `AGENT_DEVSHELL=loaded`.

## Left to the builder

- Exact link-farm refresh code (stdlib shell; must not follow/clobber real
  dirs; idempotent and fast at every start).
- Whether `kiro-cli chat` in a terminal also needs the FHS env for the TUI
  (nixpkgs wrapper already handles it).
- T3 VM tests (`t3code-host-vm`) — run on butternut only if the policy shape
  they assert on changes.
