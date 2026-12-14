# Your action list — config refresh (2026-11-17)

Everything that needs you: commands to run, things to paste, settings to click.
Work top to bottom. Tick items off as you go (`[ ]` → `[x]`).

---

## 1. Switch butternut to the new config

- [ ] Wait for Claude to confirm the combined build succeeded (the NVIDIA kernel module compiles locally the first time).
- [ ] Activate the verified build (kernel 6.18.63 LTS + NVIDIA 595.71, built 2026-11-17).
      Use the store path directly while other work is in progress in the repo:

  ```sh
  doas nix-env -p /nix/var/nix/profiles/system --set /nix/store/z3xb3d4a5m766sdq3xzr8p0b03i1k7dv-nixos-system-butternut-26.05.20261115.b349185
  doas /nix/store/z3xb3d4a5m766sdq3xzr8p0b03i1k7dv-nixos-system-butternut-26.05.20261115.b349185/bin/switch-to-configuration boot
  ```

  (Later, normal switching is `doas nixos-rebuild switch --flake ~/nixconf#butternut`.)

- [ ] **Reboot** (kernel 7.2 → 6.18 LTS, NVIDIA driver, keyring change). A re-login is not enough this time.

**If login fails after reboot:** pick the previous generation in the boot menu, then tell Claude.
Most likely cause: sway can't find `/dev/dri/igpu` → remove the `WLR_DRM_DEVICES` line in
`modules/nixos/hosts/butternut/gpu.nix`.

## 2. Check it works (after reboot)

Run these and look at the results:

```sh
nvidia-smi                                                   # RTX 3050 listed
cat /sys/bus/pci/devices/0000:01:00.0/power/runtime_status   # active
powerprofilesctl get                                         # performance
pgrep -a gnome-keyring                                       # exactly ONE daemon
systemctl --user status waybar --no-pager | head -3          # active (running)
xdg-mime query default image/png                             # org.gnome.Loupe.desktop
```

On screen:

- [ ] Waybar is on the right at login, without waiting for sunset
- [ ] `Mod4+z` (focus mode) hides the bar and silences notifications; again restores both
- [ ] `Mod4+Space` opens vicinae; `Mod4+v` opens clipboard history; `Mod4+.` emoji picker types into the window
- [ ] Lock screen (`swaylock`) is themed, not white
- [ ] Chromium no longer asks for your password
- [ ] Notifications: swaync (`Mod4+Shift+n` notification centre, `Mod4+n` do-not-disturb)
- [ ] `darkman toggle` switches bar, launcher and GTK apps between light and dark
- [ ] Double-click an image / PDF / folder / video → Loupe / zathura / Thunar / mpv
- [ ] Apps open on their workspace (browser → 4, editor → 5, QGIS → 6, mixer → 3, files/office → 2)

## 3. One-time audio fix

```sh
rm ~/.local/state/wireplumber/default-nodes
systemctl --user restart wireplumber
```

- [ ] Open the mixer (right-click the volume icon in the bar) → Configuration tab → set the Intel HDA
      card's profile to **Off** (it only exposes unused HDMI outputs and was hijacking fallback).
- [ ] Test: connect the Bluetooth headset → becomes default; disconnect → falls back to the speakers.

## 4. Spotify on butternut

- [ ] Open Spotify on your iPhone → device picker → choose **butternut** (first time signs it in).
      If it doesn't appear: `spotifyd authenticate` in a terminal and follow the link.
- [ ] Bar media widget shows the track and controls it.

## 5. Email

- [ ] Google Cloud console → your OAuth project → **OAuth consent screen** → if "Testing", click
      **Publish app** (Testing mode expires refresh tokens every 7 days).
- [ ] Re-authorise:

  ```sh
  email-oauth2 setup personal
  email-oauth2 setup work
  systemctl --user restart imapnotify-personal imapnotify-work
  ```

- [ ] Gmail web → Settings → **Labels** → "All Mail" → untick **Show in IMAP**.
- [ ] Thunderbird → Settings → Privacy & Security → Passwords → untick **Use a Primary Password**
      (asks for the current one once).

## 6. Disk space (before the Immich pilot)

Disk is ~90% full. Reclaim Docker build cache (~200 GB):

```sh
docker builder prune
# only if nothing important lives in volumes:
docker volume prune
```

## 7. Security rollout (do in this order; keep an SSH session open while testing)

**a. hazel's key**

- [ ] On hazel: `cat ~/.ssh/id_ed25519.pub` → paste into `modules/ssh-keys.nix` (or give it to Claude).
- [ ] Switch every host (peacelily too). Then from butternut **and** hazel, for each host:

  ```sh
  ssh -p 7654 -o PasswordAuthentication=no -o KbdInteractiveAuthentication=no <host>
  ```

**b. Turn off SSH passwords**

- [ ] Set `preferences.ssh.passwordAuthentication = false;` (in `modules/nixos/features/openssh.nix`
      or per host), switch, re-test each host.

**c. New login password from sops** (must be different from the current one — the old hash is
public in git history)

- [ ] Generate a hash:

  ```sh
  mkpasswd -m yescrypt
  ```

- [ ] Add secrets:

  ```sh
  sops ~/nixconf/secrets/shared/user.yaml
  ```

  ```yaml
  user-hashed-password: <paste the hash>
  syncthing-gui-password: <a new password>
  ```

- [ ] `git -C ~/nixconf add secrets/shared/user.yaml`
- [ ] Set `preferences.user.passwordFromSops = true;` and `preferences.syncthing.guiPasswordFromSops = true;`, switch.
- [ ] Verify: `ls /run/secrets-for-users/user-hashed-password`, then log out/in, `doas true`,
      keyring unlocks, Syncthing GUI login works.
- [ ] Tell Claude to delete the committed hash and the `"password"` fallback.

**d.** Decide whether to keep **Tailscale SSH** (`--ssh` in `tailscale.nix`) — a second way in that bypasses sshd.

## 8. Answers Claude still needs

- [ ] **Immich pilot:** where do your photos/videos live (which drives, roughly how big, mounted on butternut?)
- [ ] After a week: **waybar vs Noctalia** — flip `preferences.desktopShell = "noctalia";` in
      `modules/nixos/hosts/butternut/configuration.nix`, switch, compare.
- [ ] Hazel/maple still keep Telegram/Element/Obsidian etc. via opt-in lines — remove there too?
- [ ] OpenRGB: if the boot profile fights the ASUS keyboard lighting, set `preferences.openrgb.profile = null;`.

## Handy commands for later

```sh
, freecad          # run an on-demand app (also: , obs  , blender  , vlc  , digikam)
sudo systemctl start ollama          # local LLMs (not started at boot any more)
systemctl --user start rnsd          # Reticulum
nvidia-offload blender               # render on the RTX 3050
```

## 9. Hazel over ethernet

Goal: plug a cable between butternut (`eno2`) and hazel, run `deploy hazel` on butternut.
butternut shares its port (DHCP + NAT, butternut = `10.42.0.1`), both announce `<host>.local`
over mDNS, and hazel pulls from butternut's nix-serve cache over the cable first.

**a. Switch butternut** (with section 1, or on its own later) — this adds the shared
ethernet profile, avahi and the `deploy` command.

- [ ] Verify the cache signing key matches the one hazel will trust:

  ```sh
  doas cat /run/secrets/nix-serve-secret-key | nix key convert-secret-to-public
  # must print: butternut:uXXUBdRO9KP5DDdmrN80171HDGjqRB5zsey1I7Db8XM=
  ```

  If it differs, put the printed key in `flake.nixServeKeys.butternut`
  (`modules/nixos/features/nix-serve.nix`) before switching hazel.

**b. Switch hazel once locally** — it does not have butternut's SSH key, avahi or the cache yet.

- [ ] On hazel, get the current repo (`git -C ~/nixconf pull`, or copy it over the cable:
      plug in, then from butternut `rsync -a -e 'ssh -p 7654' ~/nixconf/ <you>@<hazel-ip>:nixconf/` —
      hazel's IP: `cat /var/lib/NetworkManager/dnsmasq-eno2.leases` on butternut (10.42.0.x);
      password login still works at this point), then:

  ```sh
  doas nixos-rebuild switch --flake ~/nixconf#hazel
  ```

- [ ] Add hazel's own key for reverse access: on hazel `cat ~/.ssh/id_ed25519.pub`
      (create with `ssh-keygen -t ed25519` if missing) → `hazel = "...";` in `modules/ssh-keys.nix`
      (same as 7a).

**c. Test the cable** (cable plugged in, both switched)

```sh
nmcli device                       # butternut: eno2 connected (ethernet-share)
ping -c2 hazel.local               # from butternut
ssh -p 7654 hazel.local true       # no password prompt
curl http://10.42.0.1:5000/nix-cache-info   # from hazel: StoreDir: /nix/store ...
```

**d. Deploy from butternut**

```sh
deploy hazel           # build here, copy over the cable, show diff, switch
deploy hazel boot      # or: test / dry-activate
just deploy hazel      # same, from ~/nixconf (if `just` is installed)
```

It tries `hazel.local` first, then `hazel` (Tailscale / /etc/hosts), SSH port 7654.

Notes:
- While the cable is in, hazel's default route goes through butternut (NM's wired metric 100 beats
  wifi 600); internet still works via butternut's NAT. Unplug to go back to wifi.
- Off the cable, hazel tries `10.42.0.1` for at most 3 s, then uses cache.nixos.org as usual.

## Gaming

Module: `modules/nixos/features/gaming.nix` (butternut only). Steam always runs games on the RTX
3050 (PRIME offload env baked into the `steam` wrapper), so no per-game launch options needed.

**Xbox controller**
- USB: just plug it in (kernel `xpad` driver). Check with `evtest-qt`.
- Bluetooth (xpadneo + BlueZ `Privacy=device`, `JustWorksRepairing=always`, `FastConnectable`):
  1. Update controller firmware first if you can (Xbox Accessories app on Windows/Xbox); old
     firmware is the usual reason pairing fails.
  2. `bluetoothctl` → `power on`, `agent on`, `default-agent`, `scan on`.
  3. Hold the pair button on top of the controller until the Xbox logo flashes fast.
  4. `pair <MAC>`, `trust <MAC>`, `connect <MAC>`, `scan off`. (Or use blueman-manager.)
  5. If it connects then drops in a loop: `bluetoothctl remove <MAC>` and pair again.
     Fallback to try: add `Class = "0x000100"` to `hardware.bluetooth.settings.General`.
  6. Xbox Wireless Adapter (USB dongle) would need `hardware.xone.enable` instead (not set).

**Steam first run**
- Your Steam library on butternut is empty (only the client, 4.3 GB); reinstall games from Steam.
- Proton-GE: Steam → Settings → Compatibility → "Enable Steam Play for all other titles" → pick
  `GE-Proton…`. Per game: Properties → Compatibility.
- Launcher entries: game → Manage → "Add desktop shortcut" writes a `.desktop` to
  `~/.local/share/applications`, which vicinae picks up.
- Optional per game: launch options `gamemoderun %command%` or `mangohud %command%`.
- SteamOS-like mode: pick "Steam (gamescope)" in tuigreet's session list (F3). tuigreet remembers
  the last session, so switch back to Sway the same way. Experimental on this hybrid GPU: if it
  shows a black screen, Ctrl+Alt+F2 → log in → `sudo systemctl restart greetd`.

**Lutris / BioShock Remastered (GOG)**
- Wine prefix with the game is at `~/Games/gog/bioshock-remastered` (22 GB), but Lutris's DB lists it
  as not installed. In Lutris: BioShock → Install → "locally installed", point it at that prefix
  (exe: `drive_c/GOG Games/BioShock Remastered/Build/Final/BioshockHD.exe`).
- For the dGPU: game → Configure → System options → "Enable NVIDIA Prime Render Offload".
- Right-click game → "Create application menu shortcut" for vicinae.

**PS2 (PCSX2)**
- BIOS is already in `~/.config/PCSX2/bios` (SCPH-77008 selected). Never download BIOS files.
- ISOs: `~/Downloads/GTASA/Grand Theft Auto - San Andreas (USA) (v3.00).iso` (4.3 GB), plus NBA 2K12
  and PES 2014 under `~/Downloads`. In PCSX2: Settings → Game List → add `~/Downloads` (recursive),
  or launch them from Lutris (existing PS2 entries).

## Agentic workspace (T3 Code, OpenCode)

- [ ] Tailscale admin console: MagicDNS + HTTPS certificates enabled (done 2026-11-17)
- [ ] Logins on butternut: `claude auth login`, `opencode auth login claude-agent`, `glab auth login`
- [ ] T3 Code UI: `https://butternut.tail1a9f7c.ts.net/` — OpenCode UI: `https://butternut.tail1a9f7c.ts.net:8443` (or `oc` in a terminal)
- [ ] Pair each device with T3 Code (token valid 5 min, scan the QR or paste the token):

  ```sh
  t3-pair phone            # = t3 pair --base-dir ~/.t3 --tailscale --tailscale-serve-port 443 --label phone
  t3-pair hazel-desktop    # then turn off "Local environment" in hazel's T3 app
  ```

- [ ] If the T3 Code link fails after a reboot: `tailscale serve status` should list `/ proxy http://127.0.0.1:3773`;
      if missing, `systemctl --user restart t3code.service` (its own serve registration has a 10 s timeout).
- [ ] Merge the `agentic/onboarding` branches (worktrees under `~/work/tfc/repos/.agentic-onboarding/`) after review;
      rotate the routelab Tiltfile DB password and the two Flexprice keys.

## Removable media (butternut, hazel)

New `removable-media` feature (pulled in by `desktop`): udiskie automounts to
`/run/media/$USER/<label>`, a drive glyph appears on the bar while something is
mounted, and the butternut LUKS key stick (`BNKEY`) stays hidden. Before this,
nothing automounted: udiskie was not installed, only gvfs (Thunar sidebar, click to mount).

- [ ] After switching: log out and back in (or `systemctl --user start udiskie`), then
      `systemctl --user status udiskie` should be active. Re-plug the key stick once (or
      `doas udevadm trigger -s block`) so the new udev rules apply to it.
- [ ] **Plain stick** (vfat/exFAT/NTFS/ext4): plug in → one "Device mounted" toast with
      "Browse directory" (opens Thunar). The tray icon (inside the bar's tray drawer) and the
      bar's 󰕓 glyph show while it is mounted. `findmnt /run/media/$USER/*` lists `nosuid,nodev`.
- [ ] **Encrypted (LUKS) stick**: plug in → passphrase dialog → mounted toast. Cancel leaves
      it locked; unlock later from the udiskie tray menu.
- [ ] **Eject**: click the bar glyph (or "Drives" in vicinae) → `Eject <label>`. This unmounts
      every partition, locks LUKS and powers the drive off; the toast "Device unmounted" means
      it's safe to pull. Thunar's sidebar eject button works too. "Busy" → close files and retry.
- [ ] **Phone (MTP)**: unlock the phone, pick "File transfer" in its USB notification → it
      shows in Thunar's sidebar (gvfs, not automounted, no bar glyph). Unmount there before unplugging.
- [ ] **Key stick check (butternut)**: with BNKEY plugged in, `udisksctl info -b /dev/sda1 | grep HintIgnore`
      → `true`; no toast, no tray icon, not in Thunar. To read it by hand:
      `udisksctl mount -b /dev/disk/by-label/BNKEY -o ro`, then
      `udisksctl unmount -b /dev/disk/by-label/BNKEY`. More sticks to hide:
      `preferences.removableMedia.ignore.{labels,uuids,serials}`.

## Work repos: parallel setup

Design: `2026-11-17-repo-size-and-parallelism.md` (option b). T3 threads now start in
the shared main checkout (`local`); a worktree is a per-thread choice ("New worktree"
in the composer's workspace picker). Reference repos left the repos: one shallow,
read-only copy per machine in `~/.local/share/reference-repos/<name>` (already
populated on butternut from the old submodule checkouts, no network, 1.8 GB), reached
through git-ignored `.repos/<name>` symlinks. routelab keeps **`.repos/loom` as a
submodule** (CI and the dashboard image build it). Each repo's AGENTS.md has the
shared-checkout rules.

- [ ] **Switch** butternut (and hazel): the T3 policy's `defaultThreadEnvMode` becomes
      `local` (`t3code.service` restarts on policy change).
- [ ] **Review and merge** `agentic/onboarding` in both repos (worktrees in
      `~/work/tfc/repos/.agentic-onboarding/`; new commits on top of the earlier ones:
      `git log --oneline main..agentic/onboarding`). The merge deletes the submodule
      gitlinks; git leaves the populated `.repos/<name>` directories in place.
- [ ] **T3 project mode:** nothing to do. Both projects have no per-project override
      (`default_thread_env_mode` is NULL), so `t3.json` (`local`) applies once the main
      checkout has it. If one is set later, change it in the UI (Settings → project →
      "Where new threads in this project start"); `t3 project` has no flag for it. Don't
      edit `statev2.sqlite`.
- [ ] **routelab: remove the old submodule checkouts** (after the merge, in
      `~/work/tfc/repos/routelab-monorepo`). They hold 4.5 GB (incl. jazz's 2.85 GB
      `node_modules`/`target`) plus 0.8 GB of `.git/modules`; loom (71 M + 77 M) stays.
      None has modified tracked files or unpushed commits (checked 2026-11-17).
      ```bash
      cd ~/work/tfc/repos/routelab-monorepo
      bash .agents/reference-repos.sh status          # every entry "ok …, .repos/<n> is a real directory"
      for n in $(awk '!/^#/ && NF {print $1}' .agents/reference-repos.txt); do
        rm -rf -- ".repos/$n" ".git/modules/.repos/$n"
        git config --remove-section "submodule..repos/$n" 2>/dev/null
      done
      rm -rf .git/modules/typed .git/modules/repos
      for s in submodule.typed submodule.repos/tfc-plugins submodule..repos/.repos/tfc_qgis_plugins \
               submodule..repos/effect-v3 submodule..repos/eslint-plugin-boundaries submodule..repos/penpot-mcp \
               submodule..repos/react-native-coachmark submodule..agents/effect-atom submodule..agents/effect-machine; do
        git config --remove-section "$s" 2>/dev/null
      done
      bash .agents/reference-repos.sh link             # .repos/<name> -> the shared store
      git submodule status                             # only .repos/loom
      ```
- [ ] **d_abm: same, but save scrape-cedej first.** Its checkout has 1 unpushed commit
      on `main`, 3 modified tracked files, an ignored `src/` (184 M) and a 223 M VM image.
      Move it out as its own clone before deleting anything (the reference copy is read-only):
      ```bash
      cd ~/work/tfc/repos/d_abm
      # keep it as a standalone clone (its .git is a file pointing into .git/modules: absorb it first)
      dst=~/work/tfc/repos/scrape-cedej
      mv .repos/scrape-cedej "$dst" && rm -- "$dst/.git" && mv .git/modules/.repos/scrape-cedej "$dst/.git"
      git -C "$dst" config --unset core.worktree; git -C "$dst" status   # same changes as before
      rm -rf -- .repos/effect-smol .repos/kedro-mlflow .git/modules/.repos
      for n in effect-smol kedro-mlflow scrape-cedej; do git config --remove-section "submodule..repos/$n"; done
      bash .agents/reference-repos.sh link
      ```
- [ ] **Other hosts** (peacelily, maple) that check these repos out: copy the store once
      over the LAN instead of cloning from GitHub:
      `rsync -aH butternut:.local/share/reference-repos/ ~/.local/share/reference-repos/`,
      then `bash .agents/reference-repos.sh link` in each checkout. Bumps later:
      `bash .agents/reference-repos.sh sync [<name>]` (shallow, never deletes;
      `unlock` makes an entry writable again, e.g. before `rm -rf` of a dropped one).
- [ ] **Throwaway worktree test** (once per repo, before relying on it): pick "New worktree"
      for a trivial thread; the setup script should print `linked .repos/…`, and in d_abm
      write `conf/local/globals.yml` and `.envrc.worktree`
      (`direnv exec . env | grep CAIRO_SIM_` → `output/worktrees/<name>/…`).
- [ ] **Safe cleanups from the audit** (no data loss; dry runs first; details in §3 of the audit):
      ```bash
      cd ~/work/tfc/repos/routelab-monorepo
      rm -- ':5432' --desired-status --query --record-type .grafana.net observer-validate.log   # R13 junk files
      rm -rf infra/stack/.alchemy/log infra/analytics/.alchemy/log      # R2 2.6 GB (never .alchemy/state)
      rm -rf .devenv/state/prek                                         # R9 0.5 GB, rebuilt on next hook run
      find .turbo/cache -mtime +14 -delete                              # R8 (cache now lives in ~/.cache/routelab/turbo)
      git clean -ndX apps/dashboard apps/guide                          # R11 review, then -fdX
      git maintenance run --task=gc                                     # R12
      emulator -list-avds && rm -rf apps/observer/.android              # R3 2.5 GB duplicate AVD (check the list first)
      cd ~/work/tfc/repos/d_abm
      nix shell nixpkgs#rdfind -c rdfind -dryrun true -makehardlinks true -minsize 20000000 output   # A1, then without -dryrun (13.1 GB)
      git gc --prune=now                                                # A7 0.4 GB cruft pack
      rm -rf interactive/test-results interactive/dist                  # A8
      rm tools/matsim-2026.0-release.zip tools/osmosis-0.48.3.zip       # A9
      npm cache clean --force; rm -rf ~/.cache/pnpm                     # U1 11 GB
      ```
      R1 (jazz build output) is covered by removing the old checkouts above.

## Wired: LAN or cable, picked automatically (butternut, hazel)

`lan` (DHCP) is tried first on the ethernet port; with no DHCP server within 10 s NM falls back to `cable`
(static 10.42.0.1/.2). Details: network review §12.2. Fish-safe commands.

**After switching butternut**

- [ ] Remove the hand-made profile (eno2 then comes up on `lan` by itself), and any NM auto profile:

  ```sh
  nmcli con delete lan-dhcp
  nmcli -f NAME,TYPE con show | grep -i 'wired connection'   # if listed: nmcli con delete 'Wired connection 1'
  ```

- [ ] Make the wired home LAN trusted: copy the router's MAC (the `lladdr` value) into
      `flake.networks.home.gatewayMac` in `modules/hosts-registry.nix`, then switch again:

  ```sh
  ip neigh show 192.168.100.1        # 192.168.100.1 dev eno2 lladdr xx:xx:xx:xx:xx:xx REACHABLE
  ```

- [ ] Optional: reserve butternut's wired address on the router and put it in the registry as
      `butternut.lan` (gives `butternut-lan` in /etc/hosts and a LAN cache URL for hazel).

**Plugged into the router → LAN**

```sh
nmcli -f NAME,DEVICE,STATE con show --active   # lan  eno2 (hazel: enp4s0)  activated
ip -4 -br addr show eno2                       # 192.168.100.x/24
ip route show default                          # dev eno2 metric 100 listed before wlo1 metric 600
cat /run/trusted-networks/eno2                 # "lan via 192.168.100.1 <router MAC>"; missing = untrusted
journalctl -t trusted-networks -n 5            # why it is untrusted (MAC seen)
```

**Laptop to laptop → cable** (both switched; ~12 s after plugging in)

```sh
nmcli -f NAME,DEVICE,STATE con show --active   # cable on both ends
journalctl -b -u NetworkManager --since -3min | grep -E "'(lan|cable)'"   # lan: DHCP timeout, then cable
ping -c2 hazel-cable                           # from butternut (on hazel: ping -c2 butternut-cable)
ssh -G hazel | grep '^hostname'                # 10.42.0.2 while the cable is up
cat /run/trusted-networks/eno2                 # cable
cable-mode status
systemctl list-timers wired-recheck            # retries lan every 5 min when the peer is silent on the cable
```

Replug into the router afterwards: `lan` again. `cable-mode auto` = "reconnect wired" by hand.

**Bar and launcher**

```sh
systemctl --user status net-status-watch
net-status json | jq .
nmcli radio wifi off; sleep 3; nmcli radio wifi on   # Wi-Fi glyph disappears / comes back without a click
tailscale down; sleep 3; tailscale up                # Tailscale glyph faint, then back
```

Hover any of the three network glyphs (wired, Wi-Fi, Tailscale) for the tooltip; left click = Network picker;
right click = nmtui. In vicinae, type "Network" for the same picker.

**hazel: NO-CARRIER against butternut**

Likely cause: hazel runs `powertop --auto-tune`, which runtime-suspends the idle r8169; the switch keeps
ethernet controllers powered. Check, and if the link still does not come up, try one change at a time,
replugging after each:

```sh
lspci -nnk | grep -A3 -i ethernet                  # expect Realtek RTL8111/8168, driver r8169
cat /sys/class/net/enp4s0/device/power/control     # after the switch: on (auto = still suspended)
cat /sys/class/net/enp4s0/carrier                  # 1 = link
doas ethtool enp4s0                                # "Link detected", speed, link partner modes
doas ethtool --show-eee enp4s0
journalctl -k -b | grep -iE 'r8169|enp4s0'
echo on | doas tee /sys/class/net/enp4s0/device/power/control   # 1. runtime PM off (what the switch does)
doas ethtool --set-eee enp4s0 eee off                           # 2. EEE off
doas ethtool -s enp4s0 advertise 0x008                          # 3. 100 Mbit full only (undo: advertise 0x02f)
```

Also plug hazel into the router once: carrier there but not to butternut points at the pairing
(EEE/negotiation); no carrier anywhere points at hazel's NIC/driver.

## AWS SSO + secretspec (hazel / fern without static keys)

Paste-only phases in `docs/plans/2026-11-17-aws-sso-runbook.md`: sign-in check (phase 0), then on
butternut `bash scripts/aws-sso/setup.sh --dry-run && bash scripts/aws-sso/setup.sh` (permission sets
Admin / Operator / CloudBox), `bash scripts/aws-sso/store-config.sh` (sops), rebuild butternut + hazel,
then `aws-login` and `bash scripts/aws-sso/verify.sh` on hazel. Static keys are retired later (phase 5).

## GitHub login with gh (hazel, butternut, fern)

`features/github.nix`: `gh` for T3's PR panel and agents, no tokens in sops. Once per host,
after deploying it:

```fish
# Only if a stale backup exists: home-manager replaces ~/.config/gh/config.yml and refuses
# to overwrite an existing .backup.
test -e ~/.config/gh/config.yml.backup; and mv ~/.config/gh/config.yml.backup ~/.config/gh/config.yml.old
gh auth login --web --git-protocol ssh --hostname github.com
gh auth status
```

`gh auth login` prints a code: open github.com/login/device (any device: the host needs no
browser), sign in (password from KeePassXC, Super+p), approve, then press Enter on the host.
butternut and fern keep the token in `~/.config/gh/hosts.yml` (`preferences.github.tokenInFile`;
their keyring is locked over SSH), and there a typed `gh auth login` adds `--insecure-storage`
itself. Typing any `gh` command while logged out starts the login; desktops also notify at
session start, butternut and fern print a reminder in new shells.

- [x] hazel   - [x] butternut   - [ ] fern (when created)
- [ ] T3: a GitHub repo's PR panel lists pull requests

## Deploy from hazel: builds on butternut, repo sync (hazel is the primary device)

hazel's nix daemon offloads builds to butternut (`features/nix-builder.nix`), `deploy` builds
where there is room (`just deploy-plan <host>` prints it), and `just sync` keeps both
`~/nixconf` checkouts in step without GitHub. Commands are fish; each says where it runs.

- [ ] **hazel**: get the new code, preview the sync (adds a remote `butternut`; origin stays):

  ```fish
  cd ~/nixconf; git pull --ff-only origin main
  just sync --dry-run; and just sync
  ```

- [ ] **butternut**: the same once, so it has a remote `hazel`:

  ```fish
  cd ~/nixconf; just sync
  ```

- [ ] **butternut**: switch hazel (built here, copied over the cable/tailnet). hazel's activation
      creates `/root/.ssh/nix-builder_ed25519` and prints a `builderKey = "…"` line:

  ```fish
  cd ~/nixconf; just deploy hazel
  ```

- [ ] **hazel**: put the key in the registry, commit, sync (public half only; the private key never leaves hazel):

  ```fish
  cd ~/nixconf
  set key (doas cut -d' ' -f1,2 /root/.ssh/nix-builder_ed25519.pub)
  sed -i "s|      builderKey = null;|      builderKey = \"$key\";|" modules/hosts-registry.nix
  git diff modules/hosts-registry.nix
  git commit modules/hosts-registry.nix -m "hazel: nix builder key"
  just sync
  ```

- [ ] **hazel**: deploy butternut from hazel (built ON butternut: `buildOnTarget`), then hazel itself
      (local switch; afterwards its daemon offloads to butternut):

  ```fish
  cd ~/nixconf
  just deploy-plan butternut; and just deploy butternut
  just deploy hazel
  ```

- [ ] **hazel**: check the builder (the test build must say `on 'ssh-ng://nix-ssh@butternut-builder'`):

  ```fish
  cat /etc/nix/machines
  doas nix store info --store ssh-ng://butternut-builder
  nix build --no-link -L --max-jobs 0 --impure --expr '(builtins.getFlake "nixpkgs").legacyPackages.x86_64-linux.runCommand "builder-test-'(date +%s)'" {} "echo ok > $out"'
  ```

- [ ] **butternut**: fast-forward its `main` to hazel's commits: `cd ~/nixconf; just sync`
      (or from hazel: `ssh butternut nixconf-sync`).

Day to day, from either machine (`deploy` with no `just` works too once switched):

```fish
just deploy-plan maple            # where it would build / copy / activate; runs nothing
just deploy butternut --dry-run   # build + dry-activate: what would change
just deploy butternut             # out with hazel: builds on butternut, switches it
just deploy-all                   # every reachable host, this machine last; OK / unreachable / failed table
just deploy-all --skip peacelily  # leave a host out
just sync                         # after committing: fetch, fast-forward main, push to the peer
```

`just sync` never touches the other machine's working tree: it pushes to
`refs/remotes/<this host>/<branch>` there, and the other machine fast-forwards its `main` on its
own next `just sync`. On divergence it refuses and says how to rebase/merge.

Where builds go: hazel → butternut/fern build on the target; hazel → maple/peacelily build on
butternut and the target substitutes from butternut's cache (`http://<butternut ts4>:5000`,
falling back to `nix copy butternut → target` through hazel); butternut → anything else builds on
butternut and copies. butternut away: hazel builds locally (fallback, ~3 s connect timeout).

### Later: push to GitHub (history scrub first)

The unpushed commits still carry AWS identifiers in early docs commits. Before any push, on
**butternut** (its `origin` is GitHub), with a clean tree:

```fish
cd ~/nixconf; git fetch origin
$EDITOR scripts/repo/scrub-strings.local    # gitignored: one literal per line, e.g. 123456789012==>ACCOUNT_ID
just scrub-history                          # dry run: counts per string, filter-repo --dry-run
just scrub-history --apply                  # backup ref + typed confirmation, rewrites origin/main..main
git log --oneline origin/main..main | head
git push origin main
```

Then on **hazel**, whose history is now the old one (commit or push your work first):

```fish
cd ~/nixconf; git fetch butternut; git checkout main; git reset --hard butternut/main
```

### Agent environment rollout (agent-net, nx, agent-devshell, guidelines)

Deploy the two desktops first:

```fish
just deploy hazel
just deploy butternut
```

Then run these checks.

**1. `agent-devshell` loads the project's dev shell.** New T3 thread in a
direnv project (e.g. `~/nixconf`), ask the agent to run:

```fish
echo $AGENT_DEVSHELL
```

Expect `loaded`.

**2. Metered-network context.** Check whether the session context the agent
saw at thread start included a `Network:` line. If it didn't, the Agent SDK
isn't loading user-settings hooks — tell Claude, it's a known open question
to pin down via the provider's `environment` instead. In a plain terminal:

```fish
agent-net
```

prints e.g. `metered (wildflower, wlo1)`; override with
`agent-net set metered`, `agent-net set unmetered`, or `agent-net set auto`.

**3. T3 worktree threads start in the worktree.** In a T3 thread opened with
"New worktree", ask the agent to run:

```fish
pwd
```

Expect the worktree directory, not the main checkout.

**4. `nx` refuses a pull when told the link is metered.**

```fish
agent-net set metered; NX_METERED_LIMIT_MB=0 nx --exact -p hello hello; agent-net set auto
```

Expect it to refuse with a size (`hello` isn't in the store), or run
straight through if `hello` is already there. `agent-net set auto` drops
the override again.

**5. Guidelines import line.**

```fish
grep guidelines ~/.claude/CLAUDE.md ~/.claude-work/CLAUDE.md
```

Expect `@~/.config/agents/guidelines.md` in both.

## Phone: Nixconf dictation keyboard (butternut + the phone)

The Android app in `apps/phone/` (design: `docs/plans/2026-11-22-phone-dictation-keyboard-design.md`)
dictates through butternut's Whisper server over the tailnet and falls back to Parakeet on the
phone. butternut serves its profile, the Parakeet files and the published APKs on port 8180
(tailnet + trusted networks), at its MagicDNS name `butternut.tail1a9f7c.ts.net` (the app's
built-in profile URL; the phone's resolver may not search the tailnet domain, so no short names). Gradle and the Android SDK run on **butternut** only
(`phone-app build|test` refuse on hazel). Commands are fish.

- [ ] **hazel or butternut**: deploy butternut (adds the `phone-profile` service on 8180):

  ```fish
  cd ~/nixconf; just deploy butternut
  ```

- [ ] **any tailnet machine**: the profile and a model file answer (expect `["http://butternut.tail1a9f7c.ts.net:8178"]`
      and `200`):

  ```fish
  curl -s http://butternut.tail1a9f7c.ts.net:8180/profile.json | jq .servers
  curl -s -o /dev/null -w '%{http_code}\n' http://butternut.tail1a9f7c.ts.net:8180/models/parakeet/tokens.txt
  ```

  On butternut, `ls -la /var/lib/phone-profile` shows the dir and `app/` owned by you,
  `profile.json` and `models` as links into `/nix/store`.

- [ ] **butternut**: create the release key once (keytool asks for a store password and the
      key's details; then put the real passwords in `signing.properties`):

  ```fish
  mkdir -p ~/.config/phone-app
  nix shell --inputs-from ~/nixconf nixpkgs#jdk17 -c keytool -genkeypair -v -keystore ~/.config/phone-app/release.jks -keyalg RSA -keysize 4096 -validity 36500 -alias nixconf-phone
  printf '%s\n' 'storePassword=<store password>' 'keyAlias=nixconf-phone' 'keyPassword=<key password>' > ~/.config/phone-app/signing.properties
  chmod 600 ~/.config/phone-app/signing.properties
  $EDITOR ~/.config/phone-app/signing.properties
  ```

- [ ] **butternut**: back both files up in the vault (a lost key means uninstalling the app, and
      its drafts, to install a new one). With KeePassXC locked or closed:

  ```fish
  set db ~/Vault/<your database>.kdbx
  keepassxc-cli add $db "Nixconf phone release key"
  keepassxc-cli attachment-import $db "Nixconf phone release key" release.jks ~/.config/phone-app/release.jks
  keepassxc-cli attachment-import $db "Nixconf phone release key" signing.properties ~/.config/phone-app/signing.properties
  ```

- [ ] **phone**: Settings → About phone → tap "OS version" 7× → Developer options → turn on
      **USB debugging** and **Install via USB** (Xiaomi blocks `adb install` without the
      second). Plug the phone into butternut and accept "Allow USB debugging?".

- [ ] **butternut**: build the signed release, install it over USB, publish it (gives the in-app
      update a baseline):

  ```fish
  cd ~/nixconf
  nix run .#phone-app -- build --release; and nix run .#phone-app -- install; and nix run .#phone-app -- publish
  curl -s http://butternut.tail1a9f7c.ts.net:8180/app.json | jq
  ```

  Debug and release builds are signed with different keys: switching between them needs
  `adb uninstall nixconf.phone`, which deletes the app's drafts. Stay on release builds.

- [ ] **phone**: open **Nixconf** → **Allow microphone** → **Enable keyboard** (toggle Nixconf in
      the system list) → **Test**: the profile is fetched and butternut answers.

- [ ] **phone, on Wi-Fi**: Parakeet downloads by itself (~650 MB; or **Download now** in the
      app); wait for **"Parakeet ready"**.

- [ ] **phone**: the checklist (any text field, Nixconf picked as keyboard):
  - [ ] Dictate with butternut up: label **"butternut"**, text typed with a trailing space.
  - [ ] Wi-Fi and mobile data off: label **"on phone"**, text still typed (English).
  - [ ] Switch to another app while it transcribes: nothing is typed there; the panel shows
        **"1 pending"**; tap it, then tap the draft to type it into the current field or
        long-press to copy it.
  - [ ] Kill the app mid-recording (recents → swipe away): the draft is listed in Nixconf,
        **Share audio** plays the recording.
  - [ ] Language toggle (en ↔ ar), **Cancel** (nothing typed, draft cancelled), **⌨** switches
        back to the previous keyboard.
  - [ ] Update: commit something (versionCode = commit count, so each commit bumps it), then
        on butternut `nix run .#phone-app -- build --release; and nix run .#phone-app -- publish`;
        the app shows **"Update available"** → tap to install.

Later updates are the last item: commit, `build --release`, `publish`, tap "Update" on the phone.
No butternut redeploy is needed for a new APK.

## Grove signing keys (CI)

Android only installs an update signed with the same key as the installed
app. Until this runs, CI signs Grove α / Pollen α with a throwaway key per run
(every new build needs an uninstall, which deletes its entries) and builds no
real Grove at all. On butternut (needs `gh` logged in):

```fish
bash apps/phone/grove/tools/grove-signing-keys.sh
```

It creates Grove's release key and the alpha key under `~/.config/phone-app/`
(an existing key is never replaced) and stores them as the GitHub secrets
`GROVE_RELEASE_*` and `POLLEN_ALPHA_*`. Attach the four files it lists to a
KeePassXC entry ("Phone app signing keys"); on a headless host,
`bash apps/phone/grove/tools/vault-save-keys.sh` does it with keepassxc-cli
(and makes a new recovery key straight into the vault). **Losing the Grove release key
means uninstalling Grove, and every entry not yet synced, to install the next
version.** Then re-run the `phone` workflow on main (or push), uninstall the
old Grove α once, and install Grove from
https://github.com/hzmmohamed/nixconf/releases/latest.

## Diary recovery key (Grove)

Second recipient for every sealed diary entry (design doc §5.15), in case the
phone's own device key is ever lost. Your shell is fish, so run the script
with `bash`, not by sourcing it:

```fish
bash apps/phone/grove/tools/diary-recovery-key.sh
```

It generates an RSA-3072 key, asks you to attach the private PEM to a
KeePassXC entry called "Diary recovery key", then prints the fingerprint and
the public PEM - paste that into Grove → Settings → Recovery key.
Temp files are shredded on exit either way.

(Optional, probably already done: the Nixconf phone release-signing key
script a few sections up, "Phone: Nixconf dictation keyboard" → butternut
step - skip if `~/.config/phone-app/signing.properties` already exists.)

## Diary brain (peacelily): keys, deploy, pairing

Server side of the voice diary (design §11, `features/diary-brain.nix`).
Grove's upload client is a later task; this gets the brain ready for it.

1. **Keys** (once peacelily is back on the tailnet; your shell is fish, so run
   it with `bash`):

   ```fish
   bash scripts/diary-brain-key.sh
   ```

   It reads peacelily's SSH host key, generates a **diary-vault age key**
   (attach its private file to a KeePassXC entry "Diary vault age key" when
   asked), adds a `.sops.yaml` rule encrypting `secrets/peacelily/diary-brain.yaml`
   to those two keys only (not your primary key: it sits in your home on agent
   hosts), then generates the brain's RSA-3072 key and the database key straight
   into that file and `git add`s both. It prints the brain's fingerprint; Grove
   shows the same one when pairing. Commit the two files.

2. **Deploy**: `just deploy peacelily`. The model (Whisper large-v3-turbo,
   1.6 GB) is fetched by the build, not at run time. Check:

   ```fish
   ssh -p 7654 peacelily 'systemctl status diary-brain diary-brain-tailscale-serve --no-pager | head -20; doas diary-brain status'
   ```

   If `diary-brain` dies with SIGSYS or a CUDA error right at the first job,
   the systemd hardening is the suspect (untested on the GPU): tell Claude
   with `journalctl -u diary-brain -b | tail -30` (it logs no diary content).

3. **Pair Grove** (once the upload client exists): Grove shows a code, then on
   peacelily `doas diary-brain enrol approve K7QF-2M9X`; check that the device
   id and brain fingerprint it prints match what Grove shows, answer `y`.
   `doas diary-brain devices` / `devices revoke <id>` manage phones.

4. Optional, only if the phone ever gets the `tag:phone` tag: the tailnet
   policy has a new `tag:phone → tag:gpu tcp:8443` grant
   (`docs/tailscale-policy.hujson`); apply it with the usual OpenTofu plan/apply.
   Untagged (today) it already reaches peacelily.

Purges, re-runs with a new model and the rest: `doas diary-brain --help`.

## Phone hotspot (wildflower): direct tailnet path, untrusted profile

Design: `docs/plans/2026-11-22-hotspot-mode-design.md`. The tailnet policy now
carries `disable-android-bind-to-active-network`, so phone ↔ laptop traffic on
the hotspot goes direct instead of through DERP twice over mobile data. The
hotspot becomes a declared Wi-Fi profile on hazel and butternut: metered,
**untrusted** (friends join it, so no LAN service ports and no mDNS there; the
phone uses the services over the tailnet). The phone's tailnet name becomes
`wildflower`. Commands are fish.

- [ ] **Tailscale admin console** (login.tailscale.com → Machines):
  - the phone (`21081111rg`) → ⋯ → **Edit machine name** → untick "Auto-generate" →
    `wildflower` → Update.
  - the stale **`xiaomi-21081111rg`** node (offline, an old registration of the same
    phone) → ⋯ → **Remove**.

- [ ] **hazel or butternut**: apply the policy (expect one added entry in `nodeAttrs`; on
      mobile data the tofu provider may download if it isn't in the store yet):

  ```fish
  cd ~/nixconf
  bash scripts/tailscale/plan.sh
  bash scripts/tailscale/apply.sh     # answer y
  ```

- [ ] **phone, on the hotspot with a laptop joined**: Tailscale app → toggle off, then on.

- [ ] **hazel or butternut, on the hotspot**: the path is direct (expect `pong … via
      10.19.167.40:…`, not `via DERP(par)`; the address is whatever the phone's
      tether gateway is today):

  ```fish
  tailscale ping -c 3 wildflower
  tailscale status | grep wildflower  # expect: direct 10.19.167.40:…
  ```

  Rollback: delete the `disable-android-bind-to-active-network` line in
  `docs/tailscale-policy.hujson`, run `plan.sh`/`apply.sh` again.

- [ ] **hazel**: create the hotspot secret (sops opens your editor; replace the sample with the
      content below, save and quit):

  ```fish
  cd ~/nixconf
  sops secrets/shared/wifi-hotspot.yaml
  ```

  ```yaml
  wifi_hotspot_env: |
    WIFI_HOTSPOT_SSID=wildflower
    WIFI_HOTSPOT_PSK=<the hotspot password>
  ```

  ```fish
  git add secrets/shared/wifi-hotspot.yaml
  just eval hazel 2>&1 | grep -i hotspot   # expect: no "hotspot profile skipped" warning
  ```

- [ ] **hazel**: deploy both laptops (the hotspot enable is already in their configs; this also
      puts `wildflower` in `/etc/hosts`):

  ```fish
  cd ~/nixconf
  just deploy butternut
  just deploy hazel
  ```

- [ ] **hazel, on the hotspot**: switch to the declarative profile (NM id `hotspot`, under
      `/run/NetworkManager/system-connections/`) and delete the imperative `wildflower` one.
      Wi-Fi drops for a few seconds:

  ```fish
  nmcli connection up hotspot; and nmcli connection delete wildflower
  ```

  butternut, from hazel (the ssh session rides the tailnet and survives the switch):

  ```fish
  ssh butternut 'nmcli connection up hotspot && nmcli connection delete wildflower'
  ```

  If `nmcli` refuses for lack of privileges, run it as `doas nmcli …`. If it says the
  `wildflower` connection doesn't exist, there is nothing to delete: check
  `nmcli -f NAME,TYPE connection show` for another imperative copy of the hotspot.

- [ ] **each laptop, on the hotspot**: metered, untrusted, hotspot profile active:

  ```fish
  nmcli -f NAME,TYPE,DEVICE connection show --active    # expect: hotspot  wifi  <wlan>
  nmcli -g connection.metered connection show hotspot   # expect: yes
  nmcli -f GENERAL.CONNECTION,GENERAL.METERED device show (nmcli -g DEVICE,TYPE device | string replace -rf ':wifi$' '')
  ls /run/trusted-networks                              # expect: the Wi-Fi interface NOT listed
  ```

## peacelily bring-up

Runbook, decisions and verification: `docs/plans/2026-11-24-peacelily-bring-up.md` (§4).
First contact is at the console (no sshd on the April system, Tailscale key likely
expired); deploy from **butternut** with `DEPLOY_SSH_PORT=22 just deploy peacelily boot`.

## Immich on peacelily

Immich 3.x moved from the butternut pilot to peacelily (design:
`docs/plans/2026-11-22-photos-immich-design.md`, phase 3). A **fresh install**: the pilot's
29 test assets are not migrated, and the phone uploads everything again (Immich dedups by
checksum). Tailnet only, `https://peacelily.tail1a9f7c.ts.net:8444` (peacelily's ports: 443 T3
Code, 8443 diary-brain, 8444 Immich, 8445 OpenCode; `checks.tailscale-serve-ports`). Face detection and smart search run on the GPU (CUDA onnxruntime).
**No off-site backup yet** (B2, phase 2): peacelily's disk and the phone are the only
copies. Commands are fish, run from **butternut** unless marked.

- [ ] peacelily is on (`wake peacelily`, or the power button) and on the tailnet:

  ```fish
  tailscale status | grep peacelily
  ```

- [ ] Room for the library on peacelily's single NVMe (models take ~35 GB). Compare with the
      phone's photo/video size (phone: Settings → Storage):

  ```fish
  ssh peacelily df -h /
  ```

- [ ] Deploy peacelily (builds on butternut; Immich ML's CUDA onnxruntime comes from
      cache.nixos-cuda.org, ~4.7 GB download the first time):

  ```fish
  cd ~/nixconf; just deploy peacelily
  ```

- [ ] Everything is up and published (expect five `active`, a
      `https://peacelily.tail1a9f7c.ts.net:8444` → `http://127.0.0.1:2283` entry, `pong`):

  ```fish
  ssh peacelily systemctl is-active immich-server immich-machine-learning immich-tailscale-serve redis-immich postgresql
  ssh peacelily tailscale serve status
  curl -s https://peacelily.tail1a9f7c.ts.net:8444/api/server/ping
  ```

- [ ] **Once, if peacelily ran Immich on 443 before** (the 2026-11-29 first deploy): `tailscale
      serve` keeps old mappings, so after the deploy 443 still points at Immich and 8443 at
      OpenCode. Let T3 and diary-brain claim their ports back, then check for four entries
      (443 → T3 `:3773`, 8443 → diary-brain `:8765`, 8444 → Immich `:2283`, 8445 → OpenCode):

  ```fish
  ssh peacelily systemctl --user restart t3code
  ssh -t peacelily doas systemctl restart diary-brain-tailscale-serve
  ssh peacelily tailscale serve status
  ```

- [ ] **any tailnet browser**: open `https://peacelily.tail1a9f7c.ts.net:8444`, create the admin
      account (first-run screen), and put the password in the vault. The settings page is
      read-only on purpose (settings live in `features/immich.nix`).

- [ ] **phone (wildflower)**, in the Immich app:
  - [ ] Settings → **Sign out**. On the login screen set the server URL
        `https://peacelily.tail1a9f7c.ts.net:8444` and log in with the new admin account.
  - [ ] Backup → select **Camera** + the albums you want (Screenshots, WhatsApp, …). Turn
        **background backup** on. The first run uploads the whole library: keep the phone
        on home Wi-Fi and charging.
  - [ ] HyperOS (if not done for the pilot): Settings → Apps → Immich → Battery saver
        **No restrictions**, **Autostart** on. Keep **"Prefer remote images"** off.
  - [ ] **Do NOT use "Free up space"** until the B2 backup (phase 2) exists and has
        been checked. Until then the phone holds the only other copy.

- [ ] The ML runs on the GPU: while the first faces/search jobs run (web UI → Administration
      → Jobs), the ML worker shows in `nvidia-smi`, and the log names the CUDA provider:

  ```fish
  ssh peacelily nvidia-smi
  ssh peacelily journalctl -u immich-machine-learning -n 200 --no-pager | grep -i -E 'cuda|provider'
  ```

  If it logs only `CPUExecutionProvider`, report those lines (it still works, only slower).

- [ ] Large video check (`tailscale serve` must not cap the upload size): back up a video
      **over 1 GB** and watch it arrive. It should show up with the right length and play:

  ```fish
  ssh peacelily journalctl -fu immich-server
  ```

- [ ] Deploy butternut: its Immich, Postgres and Redis stop, and the **Photos** launcher now
      opens peacelily:

  ```fish
  cd ~/nixconf; just deploy butternut
  ```

- [ ] Optional, once the phone has backed up to peacelily: delete the pilot's data on
      butternut (media, Postgres 17 cluster, ML model cache):

  ```fish
  doas rm -rf /var/lib/immich /var/lib/postgresql /var/cache/immich
  ```

- [ ] Later, when peacelily's idle poweroff is enabled (`preferences.idleStop.enable`):
      Immich keeps the box awake while the app or web UI is open, an upload runs, or its
      jobs use CPU. `ssh peacelily idle-stop status` shows the reasons. While peacelily
      is off, the phone queues its backups until the next wake.

## attn: first deploy (hazel, butternut)

attn replaces ActivityWatch (`features/attn.nix`). The flake input is private: evaluate
and deploy from a shell with your GitHub SSH key loaded. Then, on each host:

- [ ] Deploy (`just deploy hazel`, `just deploy butternut`), then check the units:

  ```fish
  systemctl status attn-daemon
  systemctl --user status attn-sensor awatcher
  curl -s http://127.0.0.1:5600/api/0/info
  ```

  The sensor's unit sets `PrivateTmp`, which may fail in a user manager: if
  `attn-sensor` is failed with a namespace error, report it (the fix goes in attn's
  `device.nix`).
  If `attn-daemon` is failed with "address in use" (ActivityWatch still held port
  5600 during the switch): `doas systemctl restart attn-daemon`.
- [ ] The old ActivityWatch data (`~/.local/share/activitywatch`) is no longer read;
      keep or delete it as you like.

## CI: attn deploy key (GitHub Actions, once)

`.github/workflows/ci.yml` evaluates every host and runs the flake checks on each PR
and push to main. hazel, butternut and the checks reading them need the private attn
input; until this key exists they show as skipped (notice, not failure). A read-only
deploy key on attn, its private half stored as a nixconf Actions secret (fork PRs never
see it). The key only passes through `/tmp`:

- [ ] Create, install and delete the local copy:

  ```fish
  ssh-keygen -t ed25519 -N '' -C nixconf-ci -f /tmp/nixconf-ci
  gh repo deploy-key add /tmp/nixconf-ci.pub -R hzmmohamed/attn --title nixconf-ci
  gh secret set ATTN_DEPLOY_KEY -R hzmmohamed/nixconf < /tmp/nixconf-ci
  rm /tmp/nixconf-ci /tmp/nixconf-ci.pub
  ```

  (`gh repo deploy-key add` is read-only unless given `--allow-write`.)
- [ ] Re-run the latest `ci` run (`gh run rerun <id> -R hzmmohamed/nixconf`): hazel and
      butternut now show OK in the job summary, and `attn-wiring`, `phone-profile`,
      `immich-peacelily-config` run.

## CI: kb deploy key (GitHub Actions, once)

Same as the attn key above, for the private kb input (`features/kb.nix`, hazel and
butternut). Until it exists those hosts stay skipped in CI. A second key is needed:
GitHub won't add one deploy key to two repos. CI gives it to `ssh` only for
`hzmmohamed/kb` (`.github/actions/nix-setup`).

- [ ] Create, install and delete the local copy:

  ```fish
  ssh-keygen -t ed25519 -N '' -C nixconf-ci-kb -f /tmp/nixconf-ci-kb
  gh repo deploy-key add /tmp/nixconf-ci-kb.pub -R hzmmohamed/kb --title nixconf-ci
  gh secret set KB_DEPLOY_KEY -R hzmmohamed/nixconf < /tmp/nixconf-ci-kb
  rm /tmp/nixconf-ci-kb /tmp/nixconf-ci-kb.pub
  ```

- [ ] With both keys set, re-run the latest `ci` run: hazel and butternut show OK.
      If they fail fetching kb instead, report it (the per-repo `ssh` wrapper in
      nix-setup is the suspect).

## kb: first deploy (hazel, butternut)

`kb` and `kb-learn` are installed for your user, no service. After
`just deploy butternut` / `just deploy hazel`:

- [ ] `kb --help` works; `kb-learn` serves the Learn page on
      <http://127.0.0.1:5175> (`PORT=… kb-learn` for another port). The tutor runs
      the `claude` on PATH (`KB_CLAUDE=<path>` to override).

## attn: one-week local test (hazel + butternut, no cloud)

Segments go to `/var/lib/attn-sink` (group `attn-sink`, synced by Syncthing between
the desks; ciphertext only). After deploying both hosts:

- [ ] Syncthing is a system unit running as you; it only picks up the new
      `attn-sink` group when it restarts. After deploying, on each host:
      `doas systemctl restart syncthing` (your own shell gets the group at the next
      login). Then `journalctl -u syncthing -n 50 | grep -i -E 'denied|not permitted'`
      should print nothing.
- [ ] On each host:

  ```fish
  systemctl status attn-daemon
  systemctl --user status attn-sensor awatcher
  ls -la /var/lib/attn-sink            # drwxrws--- root attn-sink, .stfolder, .stignore
  systemctl status syncthing           # the "attn-sink" folder appears in the GUI (127.0.0.1:8384)
  ```

- [ ] After a few hours: `ls /var/lib/attn-sink/raw/` shows both device ids on both
      hosts (each daemon writes its own, Syncthing brings the other's).
- [ ] **The brain (butternut).** It needs its device registry, which never goes in
      git: each device's id and signing public key. The daemons and the brain make
      their signing keys on first start, so deploy both hosts first, then run this
      on **butternut** (bash: `bash ~/attn-devices.sh` after saving it there):

  ```bash
  #!/usr/bin/env bash
  # Writes /var/lib/attn-brain/devices.json from the running units' device
  # ids and each host's signing public key. Re-run after re-keying a device.
  set -euo pipefail
  # unit_env <unit> <VAR> [ssh-host]: a variable from a unit's Environment=.
  unit_env() {
    local out
    if [ -n "${3:-}" ]; then out=$(ssh -p 7654 "$3" systemctl show -p Environment "$1")
    else out=$(systemctl show -p Environment "$1"); fi
    grep -o "$2=[^ ]*" <<<"$out" | cut -d= -f2
  }
  hazel_id=$(unit_env attn-daemon ATTN_DEVICE_ID hazel)
  butternut_id=$(unit_env attn-daemon ATTN_DEVICE_ID)
  brain_id=$(unit_env attn-brain ATTN_BRAIN_DEVICE_ID)
  for v in hazel_id butternut_id brain_id; do [ -n "${!v}" ] || { echo "no $v: deployed yet?" >&2; exit 1; }; done
  hazel_key=$(ssh -p 7654 hazel doas attn pubkey /var/lib/attn/signing.key)
  butternut_key=$(doas attn pubkey /var/lib/attn/signing.key)
  brain_key=$(doas attn pubkey /var/lib/attn-brain/signing.key)
  jq -n \
    --arg hi "$hazel_id" --arg hk "$hazel_key" \
    --arg bi "$butternut_id" --arg bk "$butternut_key" \
    --arg ri "$brain_id" --arg rk "$brain_key" \
    '[{name: "hazel", device_id: $hi, signing_public_key: $hk},
      {name: "butternut", device_id: $bi, signing_public_key: $bk},
      {name: "brain", device_id: $ri, signing_public_key: $rk}]' |
    doas install -D -o attn-brain -g attn-brain -m 0400 /dev/stdin /var/lib/attn-brain/devices.json
  doas systemctl restart attn-brain
  echo "devices.json written; brain restarted"
  ```

  Until the registry exists, `attn-brain` fails and restarts every few seconds;
  that's expected (stop it with `doas systemctl stop attn-brain` if the journal
  noise bothers you). If `/var/lib/attn-brain/signing.key` doesn't exist yet,
  start the brain once
  (`doas systemctl start attn-brain`; it makes the key before it needs the
  registry) and run the script again.

- [ ] **First week, daily** (butternut):

  ```fish
  systemctl status attn-daemon attn-brain
  systemctl --user status attn-sensor awatcher
  doas attn-brain-status        # last cycle's counts (JSON)
  ls /var/lib/attn-sink/raw/    # three ids: hazel, butternut, the brain
  ```

  On hazel the same minus the brain: `systemctl status attn-daemon`,
  `systemctl --user status attn-sensor awatcher`, `ls /var/lib/attn-sink/raw/`
  (hazel's and butternut's ids; the brain's stays on butternut).

## Moss: the phone's home screen (wildflower, HyperOS)

Design: `docs/superpowers/specs/2026-12-06-moss-launcher-design.md`. After the
PR's CI run, the branch's pre-release `moss-alpha-<branch>` holds "Moss α".

- [ ] **Deploy butternut** (`just deploy butternut`): `/routes` gains the
  verdict, agents-waiting and server-mode fields (`phone-status` timer).
- [ ] **Install Moss α** on the phone from the pre-release page.
- [ ] **Make it the home app**: Settings → Apps → Manage apps → ⋮ → Default
  apps → Home app → Moss α. HyperOS switches to three-button navigation
  (full-screen gestures only work with its own launcher); accept that.
- [ ] **Keep it alive**: Settings → Apps → Moss α → Battery saver → No
  restrictions; in recents, long-press Moss α → lock.
- [ ] **Agent notifications** (on by default): Moss settings → Agent
  notifications → allow notifications, tap "Keep listening in the
  background" and allow; Settings → Apps → Moss α → Autostart → on. Check:
  after an hour idle, a "Claude done" push arrives and its tap opens T3.
- [ ] **Termux** (for `ssh b`, `ssh p`, `ssh m`), in Termux:

  ```bash
  mkdir -p ~/.termux
  grep -q '^allow-external-apps' ~/.termux/termux.properties 2>/dev/null ||
    echo 'allow-external-apps = true' >> ~/.termux/termux.properties
  termux-reload-settings
  ```

  then Settings → Apps → Moss α → Permissions → Additional permissions →
  "Run commands in Termux environment" → Allow.
- [ ] **Remote actions** (`caffeine b`, `server b`, `play`, `fern up|down`) run
  `ssh butternut …` in the background, so Termux needs a key butternut
  accepts without a prompt. In Termux, if `ssh -p 7654 butternut true` asks
  for anything: `ssh-keygen -t ed25519` (no passphrase, or load it in an
  agent), then add `~/.ssh/id_ed25519.pub` to butternut's authorized keys
  (`modules/ssh-keys.nix`) and deploy butternut.
- [ ] **Release key** (once, on butternut): `bash apps/phone/moss/tools/moss-signing-keys.sh`,
  then back up the two files it names. After that every merge to main
  publishes a signed `moss-v<version>` release; until then Moss α is the APK.
- [ ] **Double tap to lock**: install the Moss Lock companion. Play Protect
  blocks it from a file (it declares an accessibility service), so either
  (a) over adb from butternut: on the phone, Developer options → Wireless
  debugging → Pair device with pairing code, then on butternut

  ```bash
  nix shell --inputs-from . nixpkgs#android-tools -c adb pair <phone-ip>:<pair-port>   # type the code
  nix shell --inputs-from . nixpkgs#android-tools -c adb connect <phone-ip>:<port>
  nix run .#phone-app -- install moss-lock
  ```

  or (b) Play Store → profile → Play Protect → ⚙ → "Scan apps with Play
  Protect" off, open the APK, turn scanning back on. Then Settings →
  Accessibility → Downloaded apps → "Moss: lock on double tap" → on.
- [ ] **Sync hint** (optional): Syncthing-Fork → Settings → Options → API key
  → copy, paste into Moss (long-press the empty middle of home → Syncthing).
- [ ] **Gestures**: long-press the empty middle → Gestures → Draw a new
  gesture (twice), then pick what it opens.
- [ ] **Look at it**: home against `design/moss/moss.html` (1D, 2B, 3A, 4A);
  report what's off in the thread.
- [ ] **Drawer and swipes** (`design/moss-drawer/`): swipe up for the A–Z
  drawer, down for notifications; check the drawer follows the finger and
  that drawn shapes still match. If swipe down does nothing on HyperOS, say so.
- [ ] **Brightness from home**: long-press empty space → "Brightness from
  home" → allow "Modify system settings". Then slide two fingers on home;
  check max really is the panel's max (HyperOS ranges differ).
- [ ] **Search shows** (optional): Settings → Search shows: switch on
  Commands (ssh b, t3…) if you miss them; try KeePass search (`kp gmail`) and
  Files (add a Syncthing folder), keep what's useful.
- [ ] Optional, finicky: the Second Space trick for full-screen gestures with
  a third-party launcher (turn on Second Space, choose Gestures there, switch
  back); recents swipe still needs Fluid Navigation Gestures. Not designed for.

## Media server (butternut): Jellyfin + arr stack

Design and full steps: `2026-12-11-media-server-design.md` ("User actions"). Transmission
runs **without a VPN** until the VPN secret exists (eval warns); then it is confined
automatically.

- [ ] Deploy after the PR is merged: `cd ~/nixconf; git pull; just deploy butternut`
- [ ] DHCP reservation for butternut on the orchard router (`ip -br link show wlo1; ip -4 -br addr show wlo1`), address into `butternut.lan` in `modules/hosts-registry.nix`
- [ ] Jellyfin admin password into sops: `sops secrets/butternut/media.yaml` → `jellyfin_admin_password: <current password>`, `git add` + commit it, `just deploy butternut`; then libraries, arr root folders, Seerr and Recyclarr set themselves up (check: design doc "User actions" 4)
- [ ] Web-UI password + subtitle accounts into the same sops file: `media_ui_password` (Sonarr/Radarr/Prowlarr/Bazarr logins, users = app names), optional `opensubtitles_username`, `opensubtitles_password`, `subdl_api_key`; `git add` + commit, `just deploy butternut`. Indexers, Bazarr profile/providers, Import Extra Files and Jellyfin notifications then set themselves up (check: design doc "User actions" 6)
- [ ] Phone: ntfy app → subscribe to `http://butternut.tail1a9f7c.ts.net:2586/media` (imports, upgrades, failures)
- [ ] TV (Samsung, Tizen 6): Apps → "Jellyfin", server `http://<butternut LAN IP>:8096`
- [ ] When the AWS VPN hands over `wg.conf`: `sops secrets/butternut/media-vpn.yaml` (key `wg_conf: |` + the whole config indented), `git add` + commit it, `just deploy butternut`, then check `doas ip netns exec wg curl -s https://ifconfig.me` shows the VPN's IP

- [ ] SharePoint snapshot in AWS (one-off, ~$5-15): follow `docs/plans/2026-12-14-sharepoint-snapshot-aws-runbook.md` after the PR merges (smoke test, bucket, token, job, fetch, destroy)
