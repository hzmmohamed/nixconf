# Architecture

This is a NixOS configuration for multiple hosts, built on
[flake-parts](https://github.com/hercules-ci/flake-parts) with
[import-tree](https://github.com/vic/import-tree) for automatic module
discovery. Every `.nix` file under `modules/` is a flake-parts module.

## How it works

```
flake.nix
    |
    +--> imports all of modules/ via import-tree
              |
              +--> modules/user.nix          (flake.user — single source of truth for username)
              +--> modules/theme.nix         (flake.theme — color palette, accessible everywhere)
              +--> modules/flake-parts.nix   (systems, custom flake options)
              |
              +--> modules/nixos/base/       (option declarations: user, keymap, monitors, autostart, persistence)
              +--> modules/nixos/features/   (composable NixOS modules: desktop, sway, gaming, ...)
              +--> modules/nixos/extra/      (integration layers: home-manager bridge, theme switch, impermanence)
              +--> modules/nixos/hosts/      (per-host configurations)
              |
              +--> modules/vms/             (purpose-built test VMs)
              +--> modules/wrappedPrograms/  (per-system packages built with the wrappers library)
```

**Key idea:** NixOS modules (`flake.nixosModules.*`) define system configuration.
Wrapped programs (`perSystem.packages.*`) are standalone packages with baked-in
config. Hosts compose both.

## Module layers

### `modules/` — top-level

| File | Exports | Purpose |
|------|---------|---------|
| `user.nix` | `flake.user` | Username and home path. Change it here, it cascades everywhere. |
| `theme.nix` | `flake.palettes`, `flake.inks`, `flake.withInk`, `flake.dataPalette`, `flake.fonts`, `flake.color`, `flake.theme`, `flake.catppuccin`, `flake.catppuccinMocha` | Palettes (`palettes.catppuccin`: Latte/Mocha `{light,dark}` consumed by the desktop via `preferences.theme.palette`; `palettes.linen`: the apps' and web pages' paper, same role keys, Sheets layering) and fonts; `inks.<app>.{light,dark}` (`{accent; onAccent;}` for grove, pollen, prune (+ `prune.pastel` for the phone), attn, kb, system); `withInk palette ink` (a palette with one app's ink); `dataPalette.{linen,catppuccin}.{light,dark}` (`{data = [7]; none; unknown;}`); legacy Gruvbox `theme` for the niri wrappers. |
| `flake-parts.nix` | systems (x86_64-linux), options | Declares mergeable flake options (`wrapperModules`, `diskoConfigurations`). |
| `devshell.nix` | `perSystem.devShells.default`, treefmt | devenv shell (`nix develop --impure`) with nix tooling, sops, age, just, claude-code; alejandra + deadnix git hooks. |
| `checks.nix` | `perSystem.checks.<host>-eval`, `design-contrast`, `phone-profile`, `phone-design`, `phone-fleet`, `design-tokens` | Eval-only check per nixosConfiguration (`just eval-all` is the fast equivalent); `design-contrast`: the contrast contract for Catppuccin and Linen, each ink on ground, sheet and control, and the chart palette (`packages/design-data-check.py`: contrast and colour-blind separation); butternut's phone profile against the app's `Profile.kt`; `phone-design`: the phone's generated files (core's palette/fonts, Moss's ink, Prune's ink file) equal a fresh render and the inks keep their contrast; `phone-fleet`: `fleet.json` equals a fresh render of the hosts registry; `design-tokens`: `design/tokens/**` equals a fresh render. |
| `checks/immich-vm.nix` | `perSystem.checks.immich-vm`, `immich-peacelily-config` | NixOS VM test of the `immich` feature (Immich 3.x up on 26.05's Postgres/VectorChord, loopback only, settings read back over the API, no serve unit without Tailscale, survives a restart; builds Immich, run on butternut); eval check of peacelily's wiring (443, externalDomain, serve unit, CUDA onnxruntime in the ML closure, NVIDIA devices, `photos` role, butternut's pilot gone). |
| `checks/tailscale-serve-ports.nix` | `perSystem.checks.tailscale-serve-ports` | Eval-only: on every host, the services published with `tailscale serve` (T3 Code, OpenCode, Immich, diary-brain) use distinct HTTPS ports. A second `--https=N` silently replaces the first. Add new publishers to its `servePorts`. |
| `dictation-models.nix` | `flake.dictationModels` | `pkgs -> { parakeet; parakeetArchive; whisperSmall; sileroVadOnnx; }`: dictation model pins shared by the laptops and the phone profile (`dictation.nix` still carries identical copies until it is rewired). |
| `dictation-vocabulary.nix` | `flake.dictationVocabulary` | Fleet vocabulary for the Whisper prompt (phone profile; desktop clients later). |

### `modules/nixos/base/` — option declarations

These files all contribute to `flake.nixosModules.base`. They define the
`preferences.*` and `persistance.*` option schemas that feature modules read.

| File | Options defined |
|------|-----------------|
| `user.nix` | `preferences.user.{name, passwordFromSops}` (default name: `self.user.name`) |
| `keymap.nix` | `preferences.keymap` (nested keybinding tree with chord support) |
| `monitors.nix` | `preferences.monitors` (width, height, refresh, position per output) |
| `start.nix` | `preferences.autostart` (list of packages/commands to exec at login) |
| `persistance.nix` | `persistance.{enable, data, cache, directories, files}` |
| `keyboard.nix` | `preferences.keyboard.{layouts, toggle, extraOptions}` |
| `theme.nix` | `preferences.theme.{source, palette, stateDir, files, dconf, reloadHooks}` |
| `desktop-shell.nix` | `preferences.desktopShell` (`waybar` \| `noctalia`, Sway hosts) |
| `profile.nix` | `preferences.desktop.enable` (set by `desktop`; gates GUI bits in always-imported modules) |

### `modules/nixos/features/` — composable feature modules

Each file exports one `flake.nixosModules.<name>`. Hosts pick which ones to import.

| Module | What it does | Imports |
|--------|-------------|---------|
| `general` | Creates user, sets shell, persistence dirs | `extra_hjem`, `extra_theme`, `fish`, `gtk` (inactive unless `preferences.desktop.enable`), `nix` |
| `desktop` | WM-agnostic desktop base, sets `preferences.desktop.enable`: fonts, polkit, bluetooth, graphics, pipewire, browsers, VT switching disabled (NAutoVTs=0) | `gtk`, `wallpaper`, `pipewire`, `firefox`, `chromium` |
| `sway` | Sway WM: keybinds, input (US+Arabic), gaps, brightness, XDG portals (wlr+gtk), env import for systemd/dbus | `wofi-theme` |
| `hyprland` | Hyprland WM: keybinds, animations, monitors, dwindle layout | (home-manager `wayland.windowManager.hyprland`; unused, slated for removal) |
| `waybar` | Right-side vertical status bar with Catppuccin Latte theme: rotated clock, persistent workspaces, expandable CPU/mem/temp drawer, battery, `custom/sharepoint` (when the sharepoint feature is imported) | |
| `swayidle` | Idle timeout (5min lock, 10min DPMS off), caffeine; the lock screen (hyprlock: clock disc + quiet plates, `preferences.lockScreen`) in `lock-screen/lock-screen.nix` + `lock_info.py` | |
| `clipse` | Clipboard history (clipse); unused, slated for removal | |
| `gammastep` | Blue light filter (Cairo coordinates) | |
| `gaming` | Steam, Lutris, Heroic, Proton GE, DXVK, MangoHUD | |
| `vr` | WiVRn, OpenXR, xrizer, OpenVR paths | |
| `phone-status` | Root timer (1 min) writing `/run/phone-status/status.json`: agents waiting (every user's agent-status files), server mode, the quota verdict (`data-usage today` as the user); butternut's `/routes` passes the counts on (verdict to the registry's phones only) for Moss's hints | |
| `ntfy` | Tailnet-only ntfy server (port/topic from the host's registry service `ntfy`, no firewall port: tailscale0 only). `agent-notify` (T3/Claude done or waiting), headless-boot and hot-CPU alerts publish to it (`preferences.agents.ntfy.url`, derived from the registry); desktop hosts run `agent-ntfy-listen` (pushes from other hosts → notifications); the phone subscribes | |
| `pipewire` | Audio: PipeWire + ALSA + PulseAudio + JACK + DeepFilter | |
| `powersave` | power-profiles-daemon, thermald, LACT for AMD GPU | |
| `impermanence` | Ephemeral root with btrfs + tmpfs | `extra_impermanence` |
| `firefox` | Firefox with persistence | |
| `chromium` | Ungoogled Chromium | |
| `discord` | Vesktop + Discord | |
| `telegram` | Telegram Desktop | |
| `youtube-music` | YouTube Music client | |
| `gimp` | GIMP 3 | |
| `gtk` | adw-gtk3 + Papirus recoloured from the palette, light/dark via `theme-mode`; gated on `preferences.desktop.enable` | |
| `nix` | direnv, nix-index, flakes, nix-ld, formatters, cuda-maintainers cachix | |
| `wallpaper` | swww daemon with wallpaper image (used by sway/hyprland; niri uses noctalia wallpaper management) | |
| `sops` | Enables sops-nix with age key path | `inputs.sops-nix` |
| `syncthing` | Syncthing service with device IDs, reads certs from sops secrets | |
| `shared-zotero` | Zotero + Syncthing folders + sops secrets (see below) | |
| `sharepoint` | rclone: read-only SharePoint library mounts (`~/sharepoint`), timed mirrors for agents (`~/data/sharepoint`), whole-library backups with kept versions, hourly sign-in check, one actionable notification per problem (replaced, closed when cleared), copies paused on metered links; declared in Nix or ad hoc (`sharepoint mount/copy`), sites/libraries picked from a list (`sharepoint add`). Launcher commands (SharePoint, Connect SharePoint Library, SharePoint Backups) with a daily file-name index, waybar glyph (`custom/sharepoint`), agent view (`sharepoint where/fresh/status --json`, state in `status.json` via `sharepoint-core`), backups' `changes/versions/restore`, budget pruning oldest versions first, one-off resumable `snapshot` of every site onto a drive (`sp_snapshot*.py`: discover, state, run; `snapshot-status`, `snapshot-app-setup`) | |
| `rbw` | Bitwarden CLI (rbw) with pinentry (kept during the move to `vault`) | |
| `vault` | KeePassXC vault in a Syncthing folder (`~/Vault`) shared with phone/hosts; KeePassXC GUI + config on desktops, folder only on headless hosts (`preferences.vault.*`) | |
| `github` | `gh` (HM `programs.gh`, `git_protocol: ssh`) + `/etc/gitconfig` credential helper for HTTPS github.com; per-host device-flow login, token kept by gh (keyring, or `hosts.yml` with `preferences.github.tokenInFile`: headless + butternut), nothing in sops; non-blocking browser launcher. Prompts: fish `gh` auto-login (TTY only), desktop notification at session start, shell reminder on `tokenInFile` hosts | |
| `office` | Obsidian, LibreOffice, Typst, Element Desktop, zathura | |
| `docker` | Docker daemon + compose + lazydocker + dive | |
| `media` | MPV, VLC, HandBrake, DigiKAM, yt-dlp, ffmpeg, playerctl | |
| `adb` | Android Debug Bridge | |
| `tailscale` | Tailscale VPN with SSH, firewall rules, system tray (desktop hosts only) | |
| `vscode` | VSCodium with extensions (Nix, Python, GitLab, Claude Code), Catppuccin theme, gnome-keyring integration | |
| `k8s` | kubectl, helm, kubectx, k9s, kind, stern, eksctl | |
| `aws` | AWS CLI + aws-vault | |
| `atuin` | Shell history sync with vim keybindings, config via home-manager | |
| `zellij` | Terminal multiplexer | |
| `yazi` | File manager with image/PDF preview, config via home-manager | |
| `design` | Inkscape, Blender, FontForge, font-manager | |
| `niri-desktop` | Niri + Noctalia shell: wrapped niri config via NIRI_CONFIG env, noctalia-shell as systemd user service (Restart=always), wallpaper via noctalia | |
| `doas` | Replaces sudo with doas (passwordless, keepEnv) | |
| `gpg` | GnuPG agent with SSH support, pinentry | |
| `nodejs` | Node.js, npm, pnpm | |
| `cad` | FreeCAD, OpenSCAD | |
| `ai` | Ollama service, whisper-cpp | |
| `ai-server` | llama-swap (nixpkgs llama.cpp with CUDA), Kokoro TTS on the CPU, Qdrant, LibreChat | |
| `email` | OAuth2 email (Gmail/O365), Thunderbird, aerc TUI, imapnotify desktop notifications, gnome-keyring, PAM integration | |
| `openrgb` | OpenRGB service + GUI for hardware RGB lighting | |
| `reticulum` | Reticulum mesh networking, MeshChat launchers | `inputs.reticulum-flake` |
| `music` | Ardour, Audacity, Carla, Surge XT, Hydrogen, Yabridge, plugin paths | |
| `agent-common` (`agent-env.nix` part) | Network-aware agent tooling: `agent-net` (metered/unmetered/offline from NetworkManager, override via `agent-net set`; Claude SessionStart/UserPromptSubmit hooks), `nx` (store-first tool runner that refuses big downloads/builds on metered links), `agent-devshell` (starts T3's Claude/OpenCode inside the project's cached direnv dev shell, never fails closed), shared guidelines at `~/.config/agents/guidelines.md` (Claude `CLAUDE.md` import line, OpenCode `instructions`). Options: `preferences.agents.claudeHooks` (extra Claude Code hook commands per event, appended to the built-in ones), `preferences.agents.guidelinesFile` (read-only store path). Unit tests run as `checks.agent-env`. `agent-net` itself is `packages.agent-net` (`modules/packages/agent-net.nix`) | |
| `agent-common` (`agent-speed.nix` part) | Agent speed (docs/plans/2026-12-22-agent-speed.md): `agent-guard` Claude hooks for both accounts (PreToolUse on Bash blocks foreground `sleep` > 5 s, self-matching `pgrep -f` loops and CI watching, warns on polling loops, full-suite reruns without an edit, build-then-test and heavy commands outside `heavy`; PostToolUse flags slow commands against their usual duration and fixed waits written into scripts), `heavy <cmd>` (flock slot semaphore in /run/agent-heavy, half the cores, queue time logged), `agent-time` (transcript scan/report/usual durations, nightly user timer, optional GreptimeDB push, Grafana dashboard in `agent-speed/grafana/`), `agent-svc` (supporting servers as `systemd-run --user` units with event-driven readiness, leases, SessionEnd release and a 5-minute idle reaper; `.agent/services.toml`; state format in docs/plans/2026-12-22-agent-svc.md). Options: `preferences.agents.time.greptimeUrl`, `preferences.agents.claudeTelemetry.{enable,endpoint}` (Claude Code OTel, off by default); agent-common gains `claudeToolHooks` (event → tool matcher → commands), `claudeEnv`/`claudeEnvRemove` (settings.json `env`). Tests: `checks.agent-speed` | |
| `cable-link` | Ethernet between the laptops: `lan` (DHCP) falls through to a static `cable` link; manual `<me>-shares`/`<peer>-shares` internet sharing. `preferences.cable.peerSharesMetered` marks `<peer>-shares` metered (NM `metered=1`) so `agent-net` sees a carried peer's hotspot | |
| `wake-on-lan` | `wake [-n] <host>`: magic packet to the registry `mac` (home-LAN broadcast), then waits for the host's sshd; on butternut, maple, peacelily. `preferences.wakeOnLan.target` arms the wired NICs (NetworkManager `ethernet.wake-on-lan` = magic) | |
| `idle-stop` | Root timer: `action` (poweroff/suspend) after `idleMinutes` without a busy signal (agents working, user CPU, terminal input, open T3 tab, `extraChecks` snippets, `idle-stop hold`); `idle-stop status`. fern (45 min), peacelily (3 h, llama-swap + GPU checks; `enable = false` until WoL is tested) | |
| `dictation` | Push-to-talk dictation (`dictate`, Mod4+d): first reachable whisper server, else (or when it is too slow) Parakeet/Whisper small on the CPU; types only into the window it started in, holds off the idle lock; drafts, a panel beside the bar that ends with where the text went, the launcher's Dictation page (`vicinae/extensions/dictation`), "Paste last dictation" | |
| `dictation-server` | whisper.cpp server (Whisper large-v3-turbo, Vulkan, socket-activated with idle unload) on 8178. `phone.enable`: darkhttpd on 8180 serving the phone profile (`profile.json`: servers, languages, vocabulary prompt, hashed Parakeet files, `appUrl`, segmenting `pauseMs`/`maxSegmentSec` from the host's `dictation` settings and `mode`; every URL uses the MagicDNS FQDN, `phone.url` = `http://<host>.<self.tailnet.domain>:8180`), the Parakeet files and the APKs from `phone-app publish` (`/var/lib/phone-profile`, owned by the user) | |
| `immich` | Immich 3.x photo/video library on `127.0.0.1:2283` with ML, local Postgres 17 (pinned) + Redis. Module and package from `nixpkgs-unstable` (26.05 has 2.7.5; `disabledModules` + unstable's module file; drop at 26.11). Declarative settings: storage template `{{y}}/{{y}}-{{MM}}-{{dd}}/{{filename}}`, daily DB dump (02:00, keep 14), no version check, `server.externalDomain` = `https://<host>.<self.tailnet.domain>[:port]`. With Tailscale: `immich-tailscale-serve` oneshot (`tailscale serve --https=<port>`, no Funnel). `preferences.immich.{mediaLocation,tailscaleServePort,cuda}` (443 default). `cuda`: Immich ML's onnxruntime swapped for unstable's CUDA build (passthru override, server path unchanged; substitutes from cache.nixos-cuda.org) and the NVIDIA devices admitted via `accelerationDevices` | |
| `attn` | attn attention tracker (replaces ActivityWatch; hazel, butternut): attn's `nixosModules.device` with the system daemon (`User=attn`, ingest-only AW API on `127.0.0.1:5600`, age-encrypted frame log in the shared `dir:///var/lib/attn-sink`: group `attn-sink` 2770, a Syncthing folder between `preferences.attn.sinkDevices`, no cloud yet; `agent-net` for the metered policy), `attn-brain` where `preferences.attn.brain.enable` (butternut: reads the sink, keys from the SSH host key, owner-written `/var/lib/attn-brain/devices.json`), the `attn-sensor` user unit (fish cwd hook, git roots `~/work` + `~/nixconf`), swayidle's 180 s idle/resume entry and an `awatcher` user unit. The ActivityWatch Chromium/VS Code extensions post to it. Hosts set `services.attn.device.deviceId` | `inputs.attn` |
| `kb` | The knowledge base CLI `kb` and `kb-learn` (Learn page server, `127.0.0.1:5175`, started by hand; no unit, no launcher) in the user's packages (hazel, butternut). The tutor runs the `claude` on PATH (`KB_CLAUDE`) | `inputs.kb` |

### `modules/nixos/extra/` — integration layers

| File | Exports | Purpose |
|------|---------|---------|
| `hjem/hjem.nix` | `nixosModules.extra_hjem` | Home-manager bridge (despite the name): imports `home-manager.nixosModules.home-manager` + catppuccin modules, sets up `home-manager.users.<user>` |
| `theme.nix` | `nixosModules.extra_theme` | Implements `preferences.theme.*`: per-mode palette files under `~/.local/state/theme`, `theme-mode light|dark` switch (driven by darkman) |
| `impermanence.nix` | `nixosModules.extra_impermanence` | Btrfs subvolume setup, old root cleanup, `/persist` mounts |

### `modules/nixos/hosts/` — host configurations

Each host directory has `configuration.nix` (imports + host-specific config),
`hardware-configuration.nix` (auto-generated hardware), and optionally `disko.nix`
(disk layout).

| Host | WM | Hardware | Notable features |
|------|----|----------|------------------|
| **butternut** | Sway | ASUS TUF (Intel Alder Lake + RTX 3050), LUKS ext4 | Laptop used as a desktop (broken panel, external monitor, always on AC). NVIDIA PRIME offload with the dGPU kept awake for CUDA, LTS kernel. Split files: `gpu.nix`, `power.nix`, `audio.nix`, `games.nix`, `network.nix`. Home build server for hazel (`nix-builder`: `nix-ssh` via nix.sshServe) and binary cache (nix-serve/harmonia). greetd, email, reticulum, openrgb, gaming |
| **hazel** | Sway | ThinkPad E14 Gen 2 (i5-1135G7), LUKS NVMe | **Primary device**, carried; 256 GB disk, so builds go to butternut (`nix-builder` client, `deploy` plans the build location). greetd, battery notifications, lan-cache client, remote-deploy |
| **maple** | None (headless) | Intel laptop, dead screen, LUKS ext4 | Always-on node: SSH, Tailscale, syncthing, nix-serve, docker/k8s CLI. Lid switch ignored, sleep targets disabled, user lingering, journald capped |
| **peacelily** | None (headless) | Intel, NVIDIA GPU | AI server: llama-swap, Kokoro TTS (CPU), Qdrant, LibreChat. Immich (photos, CUDA ML) on tailnet HTTPS `:8444` (443 T3 Code, 8443 diary-brain, 8445 OpenCode). Not yet redeployed with the current config. Deployed via nixos-anywhere (`scripts/install-host.sh peacelily <ip>`) |

**Switching WMs:** Hosts choose their window manager by importing one line:
```nix
self.nixosModules.sway          # Sway (+ waybar or noctalia via preferences.desktopShell)
self.nixosModules.niri-desktop  # Niri + Noctalia (currently broken, unused)
```

### `modules/vms/` — test VMs

Purpose-built QEMU VMs for testing specific aspects. Each VM includes
only the modules needed for its test — not a replica of any host.

| File | nixosConfiguration | Purpose |
|------|-------------------|---------|
| `desktop-test.nix` | `desktop-vm` | Sway + waybar + desktop essentials. Auto-login, no secrets. |
| `niri-desktop-test.nix` | `niri-desktop-vm` | Niri + Noctalia desktop. Requires `QEMU_OPTS="-device virtio-vga-gl -display gtk,gl=on"` for GPU acceleration (niri needs DRM/KMS, bochs VGA won't work). |

Network test VMs (butternut+maple pair for syncthing/tailscale/SSH) will
be added as separate files when needed.

### `modules/wrappedPrograms/` — standalone packages

These use the [wrappers](https://github.com/Lassulus/wrappers) and
[wrapper-modules](https://github.com/BirdeeHub/nix-wrapper-modules) libraries
to create packages with baked-in configuration. They export `perSystem.packages.*`
and optionally `flake.wrapperModules.*`.

| Module | Packages | What it wraps |
|--------|----------|---------------|
| `environment.nix` | `desktop`, `terminal`, `environment` | Niri+Kitty+Fish bundle with ~30 runtime tools |
| `fish.nix` | `fish` | Fish shell with prompt, zoxide, direnv, vi keys |
| `kitty.nix` | `kitty` | Kitty terminal; colours from `~/.local/state/theme/current/kitty.conf` (palette, light/dark), cursor trail |
| `neovim/` | `neovim`, `neovimDynamic`, `devMode` | Neovim with LSP, treesitter, blink-cmp, custom VJXL language |
| `niri.nix` | `niri` | Niri compositor with keybinds, which-key menus, hotkeys help (Mod+Shift+?), default terminal from wrapped package |
| `noctalia/` | `noctalia-shell` | Desktop shell: bar, launcher, notifications, OSD, screen recorder, wallpaper management |
| `git.nix` | `git` | Git with author name/email from `self.user` |
| `jj.nix` | `jujutsu`, `jjui` | Jujutsu VCS + TUI with user config |
| `nh.nix` | `nh` | Nix helper with flake path |
| `lf.nix` | `lf` | File manager with shortcuts and preview |
| `qalc.nix` | `qalc` | Calculator |
| `wlr-which-key/` | (library) | Which-key menu generator, used by niri |
| `quickshell/` | `quickshellWrapped` | Quickshell with zoxide |

### `secrets/` — encrypted secrets

Secrets are managed with [sops-nix](https://github.com/Mic92/sops-nix) and
age encryption. The private key lives at `~/.config/sops/age/keys.txt` on
each host (not in the repo).

```
secrets/
├── README.md               (documents each file and its usage)
├── atuin.yaml              (atuin sync key)
├── shared/                 (librechat, tailscale auth key, home Wi-Fi)
├── butternut/              (syncthing, nix-serve)
├── hazel/                  (syncthing)
├── maple/                  (syncthing, nix-serve)
└── <hostname>/
    └── <service>.yaml
```

Convention: `secrets/<hostname>/<service>.yaml`. The `.sops.yaml` at the repo
root matches `secrets/**/*.yaml` with the primary age key.

### Shared feature pattern: `shared-zotero.nix`

Some features need cross-host infrastructure (syncthing, sops secrets) to
work. Rather than scattering this wiring across host configs, the feature
module owns it all.

```
shared-zotero.nix
    |
    +--> installs Zotero
    +--> reads config.networking.hostName → "butternut"
    +--> declares sops.secrets from secrets/butternut/syncthing.yaml
    +--> declares syncthing folders (zotero-db, zotero-attachments)
```

**How it resolves per-host:** The module constructs the sopsFile path
dynamically from `config.networking.hostName`:

```nix
secretsFile = ../../.. + "/secrets/${hostname}/syncthing.yaml";
```

Each host has its own encrypted file with its own syncthing cert/key. The
module doesn't know or care which host it's on — it just follows the naming
convention.

**To add a new host to the Zotero share:**
1. Create `secrets/<hostname>/syncthing.yaml` with that host's syncthing
   cert/key (use `sops` to encrypt)
2. Import `shared-zotero`, `syncthing`, and `sops` in the host config
3. Done — the module wires everything from the hostname

**To disable sharing** (Zotero without sync):
```nix
preferences.zotero.sharing = false;
```

This pattern can be reused for other shared resources that need per-host
secrets and syncthing folders.

### `apps/phone/` — Android apps (Pollen, Grove)

One Gradle project, three modules: `:app` is **Pollen** (below), `:grove` is
**Grove** (`nixconf.grove`), the voice diary (docs/plans/2026-11-28-voice-
diary-design.md), and `:core` is the library both use (microphone capture,
the theme, and `DiaryField`, which keeps Pollen's keyboard from dictating into
Grove's typed-entry field). Grove is local-first: no network permission,
entries sealed on the phone, out only as ciphertext (Export; a later upload
plugs into `grove/…/sync/Sync.kt`). Offline recovery tools:
`apps/phone/grove/tools/`. Each app has its own application id, icon, version
line and release cadence; CI (`.github/workflows/phone.yml`) tests all modules
and keeps a "Pollen α" and a "Grove α" pre-release per branch.

**Pollen** (`nixconf.phone`): a dictation keyboard (IME) for the phone. Records
to crash-safe WAV drafts, sends them to the first reachable `servers` entry of
the phone profile (butternut's whisper server over the tailnet), falls back to
Parakeet int8 on the phone (sherpa-onnx; files and hashes from the profile),
and only types into the field the dictation started in (else the draft stays
pending on the panel). As on the laptops, Silero VAD (bundled in the APK,
run through sherpa-onnx) cuts the recording at its pauses (profile
`pauseMs`/`maxSegmentSec`) and each segment is transcribed while recording
goes on; profile `mode` picks batch (typed at stop) or stream (composing text
as it grows). Kotlin + Compose; pure logic (profile, engine choice, WAV,
drafts, segmenter, session) is JVM-tested. The keyboard panel
(`ime/Panel.kt`) renders per-state decisions that live in `ime/PanelLayout.kt`
— which two actions flank the mic, what the status row shows, chips or a
session summary in the third row, and which pending draft peeks through when
idle — pure functions JVM-tested like the copy in `ime/PanelText.kt`.

Built on butternut with `nix run .#phone-app -- build [--release | --alpha]
[pollen | grove | prune | moss | all] | test | install [pollen | grove | prune | moss] | publish` (`modules/packages/phone-app.{nix,sh}`: nixpkgs Gradle +
an `androidenv` SDK, refuses on hosts that offload builds). The app's default
profile URL is built in from flake data (`-PprofileUrl` → `BuildConfig.PROFILE_URL`:
`phone.url` of the host with `dictation-server.phone.enable`). `publish` copies
Pollen's release APK to `/var/lib/phone-profile/app/` and writes `app.json`,
which Pollen's in-app update reads (Grove has none yet). The release key lives in
`~/.config/phone-app/` (never in git).

Grove's look (`docs/plans/2026-11-29-grove-design-system.md`; Grove keeps the Catppuccin pastel paper, decision 7A) comes from the repo:
`nix run .#phone-design` (`modules/packages/phone-design.{nix,py}`) renders
`core/src/main/res/values{,-night}/palette.xml` (`paper_*` roles from
`palettes.catppuccin`, Grove's green ink) and copies IBM Plex Sans Arabic/Mono
from nixpkgs into `core/src/main/res/font/`; the files are checked in (Gradle
stays Nix-free) and `checks.phone-design` keeps them equal to a fresh render.
The same package also renders Prune's own plum ink as
`prune/src/main/res/values{,-night}/palette_ink.xml` (`paper_accent`,
`paper_on_accent` override core's; from `inks.prune.pastel`).
`:core`'s `GroveTheme` reads them; Material Symbols icons are vendored by
`core/tools/material-symbols.py`. The component kit of the spec's §5 lives next
to it in `nixconf.core.ui` (`Screen`, `TopBar`, the buttons, chips, `MoodScale`,
`WeekStrip`, `EntryRow`, `PlayerBar`, `Banner`, `SettingsRow`, …), token-only and
free of diary types so Pollen can adopt it; Grove's dates, times and durations go
through `grove/ui/GroveFormat.kt` (Latin digits everywhere).

### Design tokens: Linen for apps and web pages

`docs/superpowers/specs/2026-12-06-design-system-design.md` is the source for
paper, layers (Sheets: `surface` is the page ground, `surfaceContainerLow` the
brightest sheet) and inks. `nix run .#design-tokens` (`just tokens`,
`modules/packages/design-tokens.{nix,py}`) renders
`design/tokens/{system,attn,kb}/tokens.{css,json}` from `palettes.linen`,
`inks.<target>` and `dataPalette.linen`: kebab-case custom properties
(`--surface-container-low`), light and dark under `prefers-color-scheme` and
`[data-theme]`, plus `--data-1…7`, `--data-none`, `--data-unknown`. The files
are checked in and generated: never edit them; `checks.design-tokens` fails on
any difference. Who reads what:

| consumer | palette |
|---|---|
| desktop (Sway, kitty, gtk, waybar, …) | `palettes.catppuccin` or the wallpaper palette, via `preferences.theme.palette` and `preferences.theme.files` |
| Grove, `apps/phone/core` | Catppuccin pastel paper (`phone-design`); Prune adds its plum ink. Pollen reads no `paper_*` colour (its own `NixconfTheme`); its gold ink is in `inks.pollen` for a later theme pass, no consumer yet |
| data-usage report, dictation lab page | `design/tokens/system/tokens.css`, inlined (fixed Linen, `inks.system`; stacked bars use `--data-1`, `-2`, `-3`, `-7` and `--data-none`) |
| attn (private repo), kb | vendor `design/tokens/<target>/tokens.css` by copy; attn: `docs/plans/2026-12-06-attn-linen-handover.md` |

### `scripts/` — deployment automation

| Script | Purpose |
|--------|---------|
| `install-host.sh` | nixos-anywhere install for any host: `install-host.sh <hostname> <ip>`. Copies the age key, supports `--cache` (local nix-serve), `--mount-only` and `--luks-password`. |

### External flake inputs

| Input | Purpose | Used by |
|-------|---------|---------|
| `nixpkgs-unstable` | Single modules/packages newer than 26.05 (no `follows`) | `immich` (Immich 3.x module + package) |
| `llama-cpp` (`ggml-org/llama.cpp`) | Upstream llama.cpp with CUDA package | `ai-server` (`.packages.${system}.cuda`) |
| `reticulum-flake` | Reticulum mesh networking overlays and modules | `reticulum` |
| `catppuccin` | Catppuccin theming for NixOS/home-manager | `extra_hjem` |
| `attn` (`git+ssh`, private) | attn's device module and package, on its own nixpkgs (no `follows`: store paths match attn's CI) | `attn` |
| `kb` (`git+ssh`, private) | `kb` and `kb-learn` packages, on kb's own nixpkgs (no `follows`: kb's builds stay cacheable) | `kb` |
| `sops-nix` | Secret management with age encryption | `sops`, `ai-server`, `email`, `syncthing` |

## Data flow: how a host configuration is built

```
1. flake.nix calls mkFlake with import-tree ./modules
2. import-tree discovers all .nix files → they become flake-parts modules
3. A host (e.g., butternut) defines:
     flake.nixosConfigurations.butternut = nixpkgs.lib.nixosSystem {
       modules = [ self.nixosModules.hostButternut ];
     };
4. hostButternut imports: base → general → desktop → sway → [feature modules]
5. base defines preferences.* options
6. general creates the user, imports the home-manager bridge (extra_hjem) and extra_theme
7. desktop sets up fonts, hardware, browsers (WM-agnostic)
8. sway configures the WM (programs.sway + home-manager)
9. feature modules register palette files via preferences.theme.files
10. Wrapped packages (terminal, fish, git, neovim, ...) are
    referenced by general.nix as the user's shell
```

## Invariants

- **One username, one place.** `modules/user.nix` defines `flake.user`. NixOS
  modules get it via `config.preferences.user.name`. Wrapped programs get it via
  `self.user`. Never hardcode a username.

- **Themes live in one place.** `modules/theme.nix` defines the palettes;
  NixOS modules read colours from `config.preferences.theme.palette.{light,dark}`
  (wrapped programs may use the flake-level attrs). Never hardcode hex values.
  Apps and the repo's web pages take `palettes.linen` plus `inks.<app>` through
  the generated tokens (see "Design tokens" above), not the desktop palette.

- **Feature modules are independent.** A feature module should not import another
  feature module (except `desktop` which aggregates shared desktop basics). Hosts
  compose features.

- **desktop.nix is WM-agnostic.** It provides fonts, hardware, polkit, browsers.
  Window managers (sway, hyprland, niri) are separate modules chosen per-host.

- **Wrapped programs don't access NixOS config.** They're `perSystem` packages.
  They read `self.user` and `self.theme` from flake-level attrs, not from
  `config.preferences.*`.

- **home-manager, not hjem.** User-level config uses home-manager
  (`home-manager.users.<name>`). The `extra_hjem` module name is historical.

- **Features own their infrastructure.** When a feature needs syncthing
  folders or sops secrets, it declares them itself (like `shared-zotero.nix`
  does). Host configs should not contain syncthing folder definitions or
  sops secret declarations that belong to a feature.

- **Secrets follow `secrets/<hostname>/`** convention. Feature modules
  resolve the right file via `config.networking.hostName`. Never hardcode
  a hostname in a sopsFile path.

- **Files must be git-tracked.** Nix flakes only see git-tracked files. New
  modules must be `git add`'ed before they're visible to `nix build`/`nix eval`.
