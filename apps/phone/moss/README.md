# Moss

The phone's home screen (`nixconf.moss`; alpha `nixconf.moss.alpha`). Type to
open apps, hosts and commands (`ssh b`, `t3`, `d`, `kp`, `ph`, …), draw a
shape to open a favourite, and read quiet hints about the fleet that appear
only when something matters (today's GB, tailnet off, butternut's route or
power, agents waiting, an always-on host down, sync behind, server mode).
Swipe up anywhere for every app A to Z with search on top (only apps unless Settings → Search shows turns on shortcuts, devices, commands, remote actions, `kp <words>` for KeePassDX or file names in picked folders); swipe down anywhere for notifications; slide two fingers for brightness. Only names take taps, so the rest of the screen takes gestures. Tap a hint or type `dev` for every device. `apps` manages home and hidden apps; `help` explains the rest. Backgrounds (grain, contours, Wikimedia's picture of the day, own image) are opt-in in Settings.

- Design: `docs/superpowers/specs/2026-12-06-moss-launcher-design.md`,
  mockups and picks in `design/moss/` and `design/moss-drawer/` (drawer, swipes, brightness, search kinds).
- Status is pulled when home shows (at most every 30 s), never in the
  background: butternut's `/routes` and battery, peacelily's llama-swap,
  Syncthing-Fork on the phone. Hosts and links come from `core`'s generated
  `assets/fleet.json` (`nix run .#phone-fleet`).
- Agent notifications, the one background job: `data/AgentPushService`, a foreground
  service holding butternut's ntfy stream (registry service `ntfy`; the protocol of
  `agent-ntfy-listen` in `agent-common.nix`). Needs input / done / host alerts on their
  own channels, one notification per project; tap opens T3. Settings → Agent
  notifications turns it off and asks for the battery exemption HyperOS needs.
- Logic with JVM tests: `src/main/java/nixconf/moss/model/` (ranking, hints,
  devices, gestures, day clock, commands). Fixtures only: no real usage data.
- Build and test: `nix run .#phone-app -- test`, `nix run .#phone-app -- build --alpha moss`.
- Release: `tools/moss-signing-keys.sh` once (key + GitHub secrets); CI then publishes
  `moss-v<version>` from main (`.github/workflows/phone.yml`).
- Remote actions (`caffeine b`, `server b`, `play`, `fern up|down`) are background
  `ssh butternut …` through Termux: ssh's key auth is the access control.
- Setup on the phone: "Moss" in `docs/plans/2026-11-17-user-actions.md`.
- Double tap to lock: needs the companion `apps/phone/moss-lock` (Moss Lock), installed
  over adb because Play Protect blocks sideloaded accessibility services.
- Written from scratch; inspired by Olauncher (GPL-3.0), no code copied.
