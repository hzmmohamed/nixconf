# VPN exit host (yarrow) implementation plan

**Goal:** build the design in `docs/plans/2026-12-11-vpn-exit-design.md`: a Hetzner
NixOS host `yarrow` with WireGuard + NAT for butternut's torrent netns and a
Tailscale exit node, with OpenTofu IaC and a user runbook.

**Architecture:** one new feature (`vpn-exit`) owning WireGuard, NAT, firewall
and its sops secret. One new host (`yarrow`) composing it. A small
`authKeyFile` option in `tailscale.nix`. A separate OpenTofu root
`infra/hetzner` with its own state key in the existing bucket, driven by
`scripts/hetzner/tofu.sh`.

**Tech stack:** NixOS 26.05 (flake-parts), disko, sops-nix, OpenTofu +
`hetznercloud/hcloud`.

**Spec:** `docs/plans/2026-12-11-vpn-exit-design.md`.

## Global constraints

- No IPs, keys, tokens or account IDs committed. WireGuard public keys only.
- Agents never run `tofu apply`, `nixos-anywhere`, `deploy`, `sops`, `age` or `doas`; agent-side checks are `tofu validate` and `just check`.
- Usernames come from `config.preferences.user.name`, hostnames from `config.networking.hostName`; never hardcode either.
- The primary age key never goes on yarrow.

## Review focus

1. Eval without any `secrets/yarrow/*` file: the host must evaluate (warn and omit wg0's key, don't fail).
2. A peer with `publicKey = null`: it is omitted with a warning, and eval does not fail.
3. `forwardPorts = []` (the default): no DNAT rules and no tofu firewall rules for peer ports.
4. IPv6 through the tunnel: masqueraded (NAT66), never routed out unNATed from a ULA.
5. Tailnet: `tag:connector` cannot reach `tag:server` (policy test).

---

### Task 1: `preferences.tailscale.authKeyFile`
**Files:** modify `modules/nixos/features/tailscale.nix`.
- [ ] Add a `nullOr str` option, default null. When set: `services.tailscale.authKeyFile` = it, no `tailscale_authkey`/`tailscale_oauth` sops secret is declared, and no tags are advertised (the key carries them).
- [ ] `just eval hazel` + `just eval peacelily` unchanged (same drvPath before and after).

### Task 2: feature `vpn-exit`
**Files:** create `modules/nixos/features/vpn-exit.nix` (`flake.nixosModules.vpn-exit`).
**Produces:** `preferences.vpn-exit.{externalInterface, port, address4, subnet4, address6, subnet6, dns, peers, tailscaleExitNode}`, where `peers` is a list of `{name, publicKey (nullOr str), ip4, ip6, forwardPorts (listOf port, default [])}`.
- [ ] wg0 via `networking.wireguard.interfaces`, key from `secrets/${hostName}/wireguard.yaml` (`wireguard_private_key`), gated on `pathExists` with a warning.
- [ ] `networking.nat` (v4 + v6, nftables) and `forwardPorts` from peers.
- [ ] Exit node: `useRoutingFeatures = "server"`, `extraSetFlags` `--advertise-exit-node`.

### Task 3: host `yarrow` + registry
**Files:** create `modules/nixos/hosts/yarrow/{configuration,disko,hardware-configuration}.nix`; modify `modules/hosts-registry.nix`.
- [ ] Hetzner: qemu-guest, GRUB on a BIOS-boot GPT disk, networkd DHCP, sops via the SSH host key, `authKeyFile = "/var/lib/tailscale-bootstrap/authkey"`, peer `butternut-media` (ip `10.77.0.2`/`fd77::2`, `publicKey = null` until the user supplies it).
- [ ] Registry: `created = false`, `buildOnTarget = true`, `alwaysOn = true`, `tags = ["tag:connector"]`.
- [ ] `just eval yarrow` → OK; nftables ruleset text contains a masquerade for `10.77.0.0/24`.

### Task 4: tailnet policy
**Files:** modify `docs/tailscale-policy.hujson`.
- [ ] Grant member → `tag:connector` `tcp:7654`, `icmp:*`; ssh `check` rule; tag comment.
- [ ] Policy test: `tag:connector` is denied `tag:server:7654`.

### Task 5: IaC + script
**Files:** create `infra/hetzner/{versions,variables,main,outputs}.tf`, `.gitignore`, `backend.hcl.example`, `yarrow.auto.tfvars.example`, `.terraform.lock.hcl`, `scripts/hetzner/tofu.sh`.
- [ ] `tofu init -backend=false && tofu validate` → "Success".
- [ ] `shellcheck scripts/hetzner/tofu.sh` → clean.

### Task 6: runbook, sops rule, PR
- [ ] `.sops.yaml`: commented `secrets/yarrow/` rule with `&yarrow` placeholder.
- [ ] Design §9 → full paste-ready runbook. Entry in `2026-11-17-user-actions.md`.
- [ ] `just check`, `nix run .#fleet -- affects`, `agent-push`, `gh pr create`.
