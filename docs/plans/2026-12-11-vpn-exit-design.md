# VPN exit host: design (2026-12-11)

Status: approved 2026-12-11, implemented (host, feature, policy, infra/hetzner, scripts); runbook §9 is the user's part. Branch `feat/aws-vpn-design`.

## 1. Intent

A VPN exit that we own and run, so traffic leaves from a datacenter IP
instead of the home connection.

- **First consumer:** butternut's torrent client (media-server thread: Nixarr,
  Jellyfin, arr stack). Nixarr confines the client to a network namespace
  whose only route out is a WireGuard tunnel, built from a standard wg-quick
  `.conf` (`nixarr.vpn.wgConf`).
- **Also:** everyday use on the phone and laptops, picked as a Tailscale exit
  node.

**Threat model, as decided by the user:** hide traffic from the **home ISP**.
This is not anonymity from rights holders. The exit IP belongs to a provider
account in the user's name, so copyright notices reach that provider and then
the user. The user accepted this. A commercial VPN was the alternative for
anonymity, and it was declined.

## 2. Goals, non-goals, anti-goals

Goals
- An always-on host with WireGuard and NAT, declared in this flake like any other fleet host.
- A wg-quick client `.conf` for butternut that Nixarr accepts as is, with:
  - `[Interface]` Address, PrivateKey, DNS
  - `[Peer]` PublicKey, Endpoint, `AllowedIPs = 0.0.0.0/0, ::/0`
- Torrent peer-port forwarding (DNAT from the exit to butternut's tunnel address) **supported but off**: the media-server design decided no seeding and says to leave forwarding off unless downloads are slow. One list (`forwardPorts`, tofu `forward_ports`) turns it on. Fewer inbound connections also means fewer abuse reports to the Hetzner account.
- The same box is a Tailscale exit node for the phone and laptops.
- Infrastructure as code (OpenTofu) for the server, its firewall and its IPs.

Non-goals
- WireGuard peers for the phone or laptops (decision A: they use the exit node).
- Several exit locations, failover, or a web UI.
- Anonymity against rights holders (see §1).

Anti-goals: what would make this a failure even if it works
- Any private key, public IP, account ID or API token in the public repo.
- Torrent traffic leaking outside the tunnel when the tunnel is down. Nixarr's netns has no other route, so this is a property to verify, not to build.
- The internet-facing box can reach home machines. It must not be able to reach butternut, peacelily or maple over the tailnet.
- The primary age key (which decrypts every secret) on the internet-facing box.

## 3. Constraints

- **Cost:** the user chose a non-AWS VPS (§4). Rough monthly cost at 100 / 300 GB downloaded (no seeding, per the media-server design; seeding would add as many GB again on EC2):
  - EC2 eu-central-1: ≈ $8 / ≈ $26 (t4g.nano + IPv4 ≈ $8, egress $0.09/GB after the first free 100 GB; each downloaded byte leaves AWS once toward home).
  - Lightsail: $5 / $5 (1 TB allowance, which counts every byte twice: in and out).
  - Hetzner Cloud: ≈ €4.5 flat (20 TB in EU regions, outbound only; overage ≈ €1/TB). The builder checks the current type and price.
- **AWS acceptable use:** complaints about an EC2 IP go to the AWS account that will also hold fern and work-adjacent infra. That is why this is not on AWS.
- **Home links are metered.** The VPN doesn't change home usage: the same bytes come down either way, plus about 4% WireGuard overhead.
- **Public repo:** WireGuard private keys only via sops, created by the user. Public keys may be committed (they identify, they don't authorize). The endpoint IP lives only in the sops-encrypted client `.conf` and in local tofu state/outputs.
- **Agents never run:** `tofu apply`, `nixos-anywhere`, `deploy`, `sops`, `age`, `doas`. Those are the user's steps (§9): paste-ready, fish shell, root via doas.

## 4. Approaches

Hosting (user decision: **non-AWS VPS**)

| Option | Trade-off |
|---|---|
| **Non-AWS VPS (Hetzner Cloud), chosen** | Cheapest at any volume. NixOS via nixos-anywhere, OpenTofu `hcloud` provider. Complaints stay off AWS. Hetzner forwards abuse reports and expects a reply; repeated reports can end the account, which here holds nothing else. |
| Separate AWS account | Reuses infra/aws conventions. Egress-priced, and a second AWS account to keep. |
| Main AWS account, EC2 | As first briefed. Puts the shared account at risk of suspension. |
| Ride on fern | Rejected: fern stops itself when idle, and the tunnel must be always on. |

Server software (my call, no objection raised)

| Option | Verdict |
|---|---|
| **Plain WireGuard (`networking.wireguard`) + `networking.nat`, chosen** | Declarative, keys in sops, exactly the wg-quick format Nixarr wants. |
| wg-easy | Docker plus a web UI holding state outside the repo. Dropped. |
| Headscale / Netbird | A second mesh next to the existing tailnet. Dropped. |
| OpenVPN | Slower, and Nixarr wants WireGuard. Dropped. |
| Tailscale exit node alone | Nixarr's confinement needs a wg-quick config, so butternut still needs WireGuard. Used for the other devices. |

Other devices (user decision: **A, Tailscale exit node**). Android runs one VPN
at a time, so a separate WireGuard app on the phone would drop the tailnet.
With the box as an exit node, the phone and laptops use the Tailscale app they
already have, with no extra keys.

## 5. Design

### 5.1 Host `yarrow` (name: my call, the fleet's plant naming)

`modules/nixos/hosts/yarrow/{configuration.nix,disko.nix,hardware-configuration.nix}`
→ `flake.nixosConfigurations.yarrow`, `flake.nixosModules.hostYarrow`.

- Headless. `base` + `general` + `sops` + `openssh` + `tailscale` + `doas` + the new `vpn-exit` feature. No desktop, and none of maple's dev tooling.
- Hetzner Cloud x86 (`cx23` class, the builder checks availability):
  - qemu guest profile (`(modulesPath + "/profiles/qemu-guest.nix")`)
  - **legacy BIOS boot**: GRUB on a GPT disk with a 1 MiB BIOS-boot partition, plus ext4 root
  - disko on `/dev/sda`
  - `networking.useNetworkd = true`, DHCP on the public NIC, IPv4 and IPv6 both via DHCP/RA on Hetzner. If RA turns out not to give the /64, set it statically from the tofu output; that is the builder's check.
- sshd on 7654, **reachable only over the tailnet**. The Hetzner firewall doesn't open 7654, and neither does the NixOS firewall on the public NIC.
- **sops via the SSH host key** (like peacelily and fern), never the primary key:
  - `sops.age.keyFile = lib.mkForce null;`
  - `sops.age.sshKeyPaths = ["/etc/ssh/ssh_host_ed25519_key"];`
  - The host key is generated on the user's machine before install and passed with `nixos-anywhere --extra-files`, so the age recipient is known and secrets decrypt on first boot (§9.3).
- Registry entry in `modules/hosts-registry.nix`: `roles = ["vpn-exit" "cloud"]`, `tags = ["tag:connector"]`, `sshPort = 7654`, `buildOnTarget = true`, `alwaysOn = true`, `created = false` until installed, `ts4`/`hostKey` filled in after first boot.
  - `buildOnTarget = true` (my call): yarrow builds its own closure and substitutes from cache.nixos.org on Hetzner's unmetered link. Only derivations cross the metered home uplink. Copying from home, or substituting from butternut's cache (which the new policy blocks on purpose), would do worse.
- **Tailscale login (my call): a one-time, pre-authorised, non-reusable auth key tagged `tag:connector` only.**
  - The user mints the key in the admin console (or via `infra/tailscale`) and passes it once through `nixos-anywhere --extra-files` at `/var/lib/tailscale-bootstrap/authkey`.
  - The node state in `/var/lib/tailscale` keeps it logged in afterwards, and the file is deleted after first boot.
  - Neither the shared auth key nor the OAuth client goes near the box:
    - the shared key would join it untagged, as one of the user's own devices, reaching home through `autogroup:self`;
    - the OAuth client owns every host tag.
  - So yarrow needs **no** rule on `secrets/shared/tailscale*.yaml` in `.sops.yaml`.
  - Needs a small option in `tailscale.nix`: `preferences.tailscale.authKeyFile` (nullable path; when set, it replaces the sops-based choice and no sops secret is declared).

### 5.2 Feature `vpn-exit` (`modules/nixos/features/vpn-exit.nix`)

Owns its secrets, firewall ports and NAT, per the repo's invariants.

```nix
preferences.vpn-exit = {
  externalInterface = "enp1s0";          # Hetzner's NIC name; the builder checks it
  port = 51820;                          # WireGuard UDP
  subnet4 = "10.77.0.0/24";  address4 = "10.77.0.1/24";
  subnet6 = "fd77::/64";     address6 = "fd77::1/64";
  peers = [{
    name = "butternut-media";
    publicKey = "…";                     # committed (public); null → peer omitted, with a warning
    ip4 = "10.77.0.2"; ip6 = "fd77::2";
    forwardPorts = [];                   # e.g. [51413]: tcp+udp DNAT from the public IP (off: no seeding)
  }];
  tailscaleExitNode = true;
};
```

Implementation:
- `networking.wireguard.interfaces.wg0`:
  - `ips = [address4 address6]`, `listenPort = port`
  - `privateKeyFile = config.sops.secrets."wireguard_private_key".path`, from `secrets/${hostName}/wireguard.yaml`
  - one peer per entry: `allowedIPs = ["<ip4>/32" "<ip6>/128"]`
- `networking.nat`:
  - `enable`, `enableIPv6`, `externalInterface`
  - `internalInterfaces = ["wg0"]`
  - `internalIPs = [subnet4]`, `internalIPv6s = [subnet6]` (NAT66 masquerade: the peer's v6 traffic must not fall through to nothing, since AllowedIPs includes `::/0`)
  - `forwardPorts` generated from each peer's `forwardPorts`: tcp and udp, `destination = "<ip4>:<port>"`
- `networking.nftables.enable = true` (the nat module's nftables backend).
- Firewall on the public NIC: `allowedUDPPorts = [port]`. The forwarded ports go through the FORWARD path, so the builder checks that the nat module's forward rules accept them under nftables and adds `networking.firewall.filterForward` rules if not.
- `boot.kernel.sysctl` forwarding comes from `networking.nat`. Tailscale's routing features set the same.
- **Exit node:**
  - `services.tailscale.useRoutingFeatures = "server"`
  - `services.tailscale.extraSetFlags = ["--advertise-exit-node"]` (set flags re-apply on every start; up flags only apply at first login)
  - `tag:connector` is already in the policy's `autoApprovers.exitNode`, so no manual approval.
- No DNS server on the box. Client DNS = Quad9 (`9.9.9.9`, `2620:fe::fe`) through the tunnel. The ISP sees neither the queries nor where they go.

### 5.3 Tailnet policy (`docs/tailscale-policy.hujson`)

`tag:connector` currently has no grants as a destination, and none as a source,
which is what we want for an internet-facing box: it can reach nothing at home.

Add only:
- `autogroup:member` → `tag:connector`: `tcp:7654` (deploy, ssh) and `icmp:*`.
- An `ssh` `check` rule with `tag:connector` as dst, `users: ["hfahmi"]`.
- Update the tag comment: `tag:connector  yarrow (VPN exit node + WireGuard exit for butternut's torrents)`.
- A policy `tests` entry: `tag:connector` cannot reach `tag:server:7654`.

Butternut (deploy source, via the builder) is a member device, so it is covered.
The user applies this with `bash scripts/tailscale/apply.sh` (§9).

### 5.4 IaC (`infra/hetzner/`)

A separate OpenTofu root, its own state key in the existing state bucket
(same pattern as `infra/tailscale`):

- `versions.tf`: provider `hetznercloud/hcloud` (pinned `~> 1.x`, lock file committed), `backend "s3" {}`.
- `variables.tf`: `name` (yarrow), `location` (`nbg1`), `server_type` (`cx23`), `image` (`debian-12`: the install base nixos-anywhere replaces), `ssh_public_keys` (list), `wg_port` (51820), `forward_ports` ([]; [51413] to enable), `allow_install_ssh` (bool, default false).
- `main.tf`:
  - `hcloud_ssh_key` per key
  - `hcloud_primary_ip` v4 + v6 (`auto_delete = false`, so the endpoint survives a server rebuild and the client `.conf` stays valid)
  - `hcloud_server` with `public_net { ipv4 = …, ipv6 = … }`, `lifecycle.ignore_changes = [image, ssh_keys]`, labels `project=vpn-exit`
  - `hcloud_firewall`:
    - always: udp `wg_port`; icmp; tcp+udp for each of `forward_ports` (none by default)
    - only when `allow_install_ssh = true`: tcp 22 from anywhere, for nixos-anywhere
  - `hcloud_firewall_attachment`.
- `outputs.tf`: `ipv4`, `ipv6`, `server_id`. These go to the user's terminal and the gitignored state, never the repo.
- `.gitignore` copied from `infra/aws` (`*.auto.tfvars`, `backend.hcl`, state).
- `backend.hcl.example` (key `hetzner/terraform.tfstate`), `yarrow.auto.tfvars.example`.
- Credentials: `HCLOUD_TOKEN` from `secrets/admin/hetzner.yaml` (primary key only, already matched by the `secrets/admin/` rule).
  - `scripts/hetzner/tofu.sh plan|apply`: writes `backend.hcl` from `infra/aws/backend.hcl` (as `scripts/tailscale/lib.sh` does), exports the token from sops into tofu's environment only, runs `init` + `plan`, and for `apply` asks y/N.
  - Agents may run `tofu init -backend=false && tofu validate` only.

### 5.5 Butternut side (handover to the media-server thread)

- Client `.conf`, assembled by the user (§9.4), stored in sops as `secrets/butternut/media-vpn.yaml`, key `wg_conf` (the whole file as a YAML block scalar). This is the contract in the media-server design's "VPN handover" (commit 92e6bdbd). `DNS` is required there, and Quad9 through the tunnel satisfies it.
- Nixarr side, already built by that thread: Transmission's `peerPort` = 51413. If forwarding is ever turned on here, it forwards that port.
- Template:

```ini
[Interface]
Address = 10.77.0.2/32, fd77::2/128
PrivateKey = <butternut-media private key>
DNS = 9.9.9.9, 2620:fe::fe

[Peer]
PublicKey = <yarrow wg public key>
Endpoint = <yarrow ipv4>:51820
AllowedIPs = 0.0.0.0/0, ::/0
PersistentKeepalive = 25
```

`scripts/hetzner/keys.sh client-conf` writes exactly this. No `MTU` line: VPN-Confinement's default (1420) is fine unless large transfers stall while handshakes work; then add `MTU = 1380` (home link may be PPPoE).

## 6. Calls made without the user (check these)

- Host name `yarrow`.
- Plain WireGuard over wg-easy, Headscale, Netbird and OpenVPN.
- Quad9 as client DNS; no resolver on the box.
- Port forwarding built but off (following the media-server no-seeding decision).
- `buildOnTarget = true`.
- A one-time `tag:connector` Tailscale key instead of the shared key or OAuth.
- Reuse `tag:connector`, which the policy already auto-approves as an exit node. The policy's planned "egypt-blocked" app connector could later run here with one `--advertise-connector` flag. It is **not** part of this work.
- State in the existing S3 bucket under its own key.
- Hetzner `nbg1`, `cx23`.

## 7. Left to the builder

- The current Hetzner type name and price (`cx23` vs. successors), and the NIC name (`enp1s0`).
- Whether IPv6 comes up from RA or needs static config.
- Forward-chain behaviour of `networking.nat.forwardPorts` under nftables.
- That VPN-Confinement parses `MTU` and `PersistentKeepalive`.
- That `just check` passes. The new host goes into `eval-all` (it evaluates without the secrets files; sops paths are only read at activation).
- No host `.yaml` secrets are created by the agent. The module references `secrets/yarrow/wireguard.yaml` the way other features do. If eval needs the file to exist, gate it on `builtins.pathExists` with a warning, as `tailscale.nix` does for OAuth.

## 8. Verification

From the agent: `just check`, `tofu validate` in `infra/hetzner`, `nix run .#fleet -- affects` (expected: yarrow only, plus nothing else since the feature is new).

From the user, after install (§9.6):
- `curl -s ifconfig.me` inside the confined namespace on butternut returns yarrow's IPv4.
- The same with the tunnel down returns nothing (no leak).
- Only if forwarding is turned on: the forwarded port is reachable from outside.
- The phone using yarrow as exit node shows yarrow's IP.

## 9. User actions (runbook)

Run on hazel or butternut, from the repo root of this branch (or main once
merged), inside the dev shell (`nix develop --impure`, or direnv). Every
command is single-line, so it works in fish; the multi-step work lives in
`scripts/hetzner/`. Steps that end in **REPORT BACK**: paste the block to Claude,
who makes the file edits (or edit them yourself, as described).

### 9.0 What you need
- An AWS login for the existing state bucket (`AWS_PROFILE`; `infra/aws/backend.hcl` exists).
- `bash scripts/tailscale/plan.sh` working (admin OAuth client in sops).

### 9.1 Hetzner account and API token
1. Sign up at Hetzner Cloud, create a project `vpn`. ID verification may be asked.
2. Project → Security → API tokens → Generate, **Read & Write**.
3. Store it (the editor opens; add one line `hcloud_token: <token>`):
   ```
   sops secrets/admin/hetzner.yaml
   git add secrets/admin/hetzner.yaml
   ```

### 9.2 Create the server (install SSH open)
```
cp infra/hetzner/yarrow.auto.tfvars.example infra/hetzner/yarrow.auto.tfvars
```
Edit it: your two SSH public keys (`modules/ssh-keys.nix`), `allow_install_ssh = true`. Then:
```
bash scripts/hetzner/tofu.sh apply
bash scripts/hetzner/tofu.sh output
```
Keep the `ipv4` value in your terminal only (public repo).

### 9.3 Host key, sops rule, server WireGuard key
```
mkdir -m 700 ~/yarrow-install
bash scripts/hetzner/keys.sh host-key ~/yarrow-install
```
**REPORT BACK** (age recipient + host key). Claude:
- puts the recipient in `.sops.yaml` (uncommenting the `&yarrow` anchor and the `secrets/yarrow/` rule);
- puts the host key in the registry `hostKey`.

Or do it yourself: replace `AGE_RECIPIENT` and uncomment those lines. Then:
```
bash scripts/hetzner/keys.sh server-wg
```
This writes and git-adds `secrets/yarrow/wireguard.yaml` and prints the server's public key. You need it in 9.4; nothing to commit for it.

### 9.4 Butternut's client config
```
bash scripts/hetzner/keys.sh client-conf
```
This writes and git-adds `secrets/butternut/media-vpn.yaml` (key `wg_conf`, the full wg-quick config: the media-server design's contract). **REPORT BACK** (client public key): Claude sets `publicKey` of peer `butternut-media` in `modules/nixos/hosts/yarrow/configuration.nix`.

Commit (Claude does this with the edits above):
```
git commit -m "yarrow: keys enrolled" -- .sops.yaml modules/hosts-registry.nix modules/nixos/hosts/yarrow/configuration.nix secrets/yarrow/wireguard.yaml secrets/butternut/media-vpn.yaml
```

### 9.5 Tailnet policy, one-time key, install
1. Apply the policy (adds the `tag:connector` grants):
   ```
   bash scripts/tailscale/plan.sh
   bash scripts/tailscale/apply.sh
   ```
2. Admin console → Settings → Keys → Generate auth key:
   - **not** reusable, **not** ephemeral, **pre-approved**
   - tags `tag:connector`
   - expiry 1 day

   Save it into the install tree (the editor opens; paste the `tskey-auth-…` line):
   ```
   install -d -m 700 ~/yarrow-install/var/lib/tailscale-bootstrap
   nano ~/yarrow-install/var/lib/tailscale-bootstrap/authkey
   chmod 600 ~/yarrow-install/var/lib/tailscale-bootstrap/authkey
   ```
3. Install (wipes the Debian base; builds on the box, so only derivations cross your uplink). Replace `IPV4`:
   ```
   nix run github:nix-community/nixos-anywhere -- --flake .#yarrow --build-on remote --extra-files ~/yarrow-install --target-host root@IPV4
   ```
4. Close public SSH: set `allow_install_ssh = false` in `infra/hetzner/yarrow.auto.tfvars`, then:
   ```
   bash scripts/hetzner/tofu.sh apply
   ```
5. Clean up. Keep `~/yarrow-install/etc/ssh/` if you want to be able to reinstall with the same sops recipient; otherwise shred it too:
   ```
   shred -u ~/yarrow-install/var/lib/tailscale-bootstrap/authkey
   ```

### 9.6 Enroll and deploy
```
tailscale status | grep yarrow
```
**REPORT BACK** (its 100.x address). Claude fills `ts4` and drops `created = false` in the registry. Then, once that is committed:
```
ssh yarrow doas rm /var/lib/tailscale-bootstrap/authkey
just deploy yarrow
```

### 9.7 Hand over to the media server
`secrets/butternut/media-vpn.yaml` is all the media-server thread needs: Nixarr's confinement switches on when the file exists. Deploy butternut from that thread's branch once it is merged:
```
just deploy butternut
```

### 9.8 Verify
On yarrow (handshake from butternut, NAT rules):
```
ssh yarrow doas wg show
ssh yarrow doas iptables -t nat -S
```
On butternut, inside Nixarr's namespace (`wg`):
```
doas ip netns exec wg curl -s ifconfig.me
```
It must print yarrow's IPv4 (`bash scripts/hetzner/tofu.sh output -raw ipv4`), never your home IP.

Leak check: stop the tunnel and expect no answer, then start it again:
```
doas systemctl stop wg.service
doas ip netns exec wg curl -s -m 5 ifconfig.me; or echo "no route: good"
doas systemctl start wg.service transmission.service
```
(If the namespace is gone while stopped, `ip netns exec` errors: that is also no leak.)

Exit node from a laptop (any member device):
```
tailscale set --exit-node=yarrow
curl -s ifconfig.me
tailscale set --exit-node=
```
Phone: Tailscale app → Exit node → yarrow, then open ifconfig.me.

### 9.9 Optional later
- Incoming torrent peers:
  - set `forwardPorts = [51413]` on the peer (Claude);
  - set `forward_ports = [51413]` in `yarrow.auto.tfvars`, then `bash scripts/hetzner/tofu.sh apply`;
  - `just deploy yarrow`.

  More inbound connections also mean more abuse reports to the Hetzner account.
- Rotate the client key: delete `secrets/butternut/media-vpn.yaml`, re-run 9.4, deploy yarrow and butternut.
