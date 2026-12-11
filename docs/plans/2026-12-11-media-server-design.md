# Media server: Jellyfin + arr stack (butternut)

Status: built 2026-12-11 (`features/media-server.nix`, `features/media-client.nix`), not
deployed yet. Decisions came from the user (host, storage, scope, quota, VPN, clients);
Nixarr was picked over HolyArrs (young, Docker-only) and Nixflix.

## Pieces

| Service | Port | Reachable from | Unit |
|---|---|---|---|
| Jellyfin | 8096 (+ UDP 7359 discovery) | loopback, tailnet, **trusted LANs** (TV) | `jellyfin` |
| Jellyfin, HTTPS | 8446 | tailnet (`tailscale serve`) | `media-server-tailscale-serve` |
| Seerr (requests) | 5055 | loopback, tailnet | `seerr` |
| Seerr, HTTPS | 8447 | tailnet (`tailscale serve`) | `media-server-tailscale-serve` |
| Sonarr / Radarr | 8989 / 7878 | loopback, tailnet | `sonarr` / `radarr` |
| Prowlarr / Bazarr | 9696 / 6767 | loopback, tailnet | `prowlarr` / `bazarr` |
| Transmission | 9091 | loopback, tailnet | `transmission` (+ `wg` with the VPN) |
| Free-space guard | – | – | `media-space-guard.timer` |

- All from **Nixarr** (`github:rasmus-kirk/nixarr`, its nixpkgs follows ours, 26.11;
  VPN-Confinement comes with it). Our module is a thin, host-agnostic layer:
  `preferences.media-server.*`.
- Only Jellyfin's 8096/tcp and 7359/udp are in a firewall list, and only in
  `preferences.trustedNetworks` (the homes `meadow`/`orchard`, the cable, the tailnet),
  never globally. The arr UIs aren't opened anywhere: tailnet (tailscale0 is a trusted
  interface) and loopback only. Never Funnel.
- `tailscale serve` ports 8446/8447 are free fleet-wide (butternut: T3 443, OpenCode/T3
  isolated 8443; peacelily: 443/8444/8445), so the server can move to peacelily as is.
  `checks.tailscale-serve-ports` covers them.
- **Settings sync** (Nixarr): Transmission is the download client in Sonarr and Radarr,
  Sonarr and Radarr are Prowlarr apps (indexers flow to them), Bazarr knows Sonarr and
  Radarr. Sonarr/Radarr/Prowlarr skip the login from localhost
  (`auth.required = DisabledForLocalAddresses`, which Nixarr's sync needs); tailnet
  clients get the login.
- **Hardware transcoding**: `preferences.media-server.nvenc` (butternut's `gpu.nix`):
  Jellyfin's `hardwareAcceleration` = NVENC on `/dev/nvidia0`, plus the NVIDIA device
  set immich/ai-server admit (`nvidiactl`, `nvidia-uvm`, `nvidia-caps`). NVDEC for
  H.264/HEVC(10-bit)/VP8/VP9/AV1/MPEG-2/VC-1, NVENC H.264 + HEVC (Ampere has no AV1
  encode). `forceEncodingConfig`: Nix owns `encoding.xml`, the dashboard's transcoding
  page resets on restart.

## Storage

- `preferences.media-server.mediaDir` = `/srv/media` (Nixarr's `mediaDir`): `torrents/`
  (Transmission) and `library/{shows,movies,…}` (Jellyfin) on **one filesystem**, so an
  import is a hardlink, not a copy. Service state in `stateDir` = `/var/lib/nixarr`, apart
  from the media.
- butternut's 2 TB NVMe (~710 GB free) is shared with nix builds and the harmonia cache.
  **Guard** (`minFreeGiB`, default 150): `media-space-guard` (timer, every 5 min) stops
  Transmission when the media filesystem has less than 150 GiB free and starts it again
  at 160 GiB, only if the guard was what stopped it. Chosen over the arr "Minimum Free
  Space" setting, which lives in the arr database (not declarative) and only blocks
  imports, not downloads. Optional extra: set that too (first-run steps).
- Your user is in the `media` group (`nixarr.mediaUsers`): read/write the library from a
  shell or the file manager.

## Quota policy (both homes are metered)

Always on, with or without the VPN (`preferences.media-server.torrent.*`):

- Download capped: `downloadLimit` = 1024 KB/s (≈ 8 Mbit/s, ≈ 3.6 GB an hour).
- Upload ~zero: `uploadLimit` = 5 KB/s (a trickle keeps tit-for-tat peers sending).
- No seeding: `ratio-limit` 0 (a torrent stops the moment it completes) + idle limit 1
  min; Sonarr/Radarr's completed-download handling then imports (hardlink) and removes
  the torrent.
- Public trackers only: DHT/PeX on, no cross-seed, no private-tracker settings.
- Transmission's blocklist is off (it downloads the list from GitHub on every start).
- data-usage sees every service as its own unit (`transmission.service`, `sonarr`, …).

## VPN gating (unconfined now, confined once the VPN exists)

User decision 2026-12-11: Transmission runs **now, without a VPN**, and is confined
automatically once the VPN is ready (a separate thread builds a WireGuard server on AWS,
`infra/aws/`). No code change at switch-over: add the secret, redeploy.

- Secret present and git-added → `nixarr.vpn` on with `wgConf` = the sops secret,
  `nixarr.transmission.vpn.enable` → Transmission runs in VPN-Confinement's `wg` network
  namespace. Only Transmission: Nixarr advises against the arrs behind a VPN (indexer
  rate limits), and Prowlarr only does HTTPS searches.
- Secret absent → Transmission runs unconfined, eval prints:
  `media-server: secrets/butternut/media-vpn.yaml (key wg_conf) is missing or not
  git-added; Transmission runs WITHOUT the VPN …`
- The UI stays at `http://butternut:9091` either way (with the VPN Nixarr adds an nginx
  proxy into the namespace).

**Risk while unconfined:** the home IP is in every public swarm Transmission joins, so
the ISP and anyone watching those swarms (rights holders' monitors) can see what is
downloaded; the ISP also sees the BitTorrent traffic itself. The no-seeding/no-upload
policy shortens the exposure but does not remove it.

### VPN handover (contract for the AWS VPN thread)

- **File:** `secrets/<hostname>/media-vpn.yaml` (butternut: `secrets/butternut/media-vpn.yaml`),
  sops-encrypted with the catch-all rule (primary key), git-added.
- **Key:** `wg_conf`, holding one **complete wg-quick client config** as a YAML block scalar.
- **Format** (VPN-Confinement parses wg-quick and strips the wg-quick-only keys):

  ```ini
  [Interface]
  PrivateKey = <client private key>
  Address = 10.66.0.2/32            # tunnel address(es); add an IPv6 one if the server has it
  DNS = 10.66.0.1                    # REQUIRED: VPN-Confinement refuses to start without DNS;
                                     # a resolver reachable through the tunnel
  # MTU = 1420                       # optional
  # PostUp/PreDown/Table/SaveConfig are ignored

  [Peer]
  PublicKey = <server public key>
  Endpoint = <server public IP or name>:51820
  AllowedIPs = 0.0.0.0/0, ::/0       # everything; with no IPv6 Address, IPv6 just fails (no leak)
  PersistentKeepalive = 25           # recommended: home is behind NAT
  ```

- **Port forwarding:** optional. Transmission's peer port inside the namespace is
  `preferences.media-server.torrent.peerPort` = **51413 (TCP + UDP)**. If the server
  DNATs its public `:51413` to the client's tunnel address `:51413`, peers can connect
  in (faster swarms); without it Transmission still downloads over outgoing connections.
  With no seeding, **leave it off** unless downloads are slow.
- **Kill switch:** confinement is the kill switch. Transmission lives in a namespace whose
  only way out is the `wg0` interface (DNS restricted to the config's servers), and
  `transmission.service` is bound to `wg.service`: if the tunnel unit stops, Transmission
  stops; if the peer is unreachable, its traffic goes nowhere. It never falls back to the
  home connection.
- **Quota note for the server side:** everything Transmission downloads crosses the VPN
  server twice (in from the swarm, out to home). On AWS the outbound leg is billed
  egress (~$0.09/GB in eu-central-1) and WireGuard adds ~5 % to the home quota.

## Clients

- **Phone and laptops:** `https://butternut.tail1a9f7c.ts.net:8446` (Jellyfin) and `:8447`
  (Seerr) over the tailnet; both are in the phone's fleet.json (`services` in the
  registry). Jellyfin's Android app works with the HTTPS URL.
- **hazel / butternut desktop** (`media-client`, desktop hosts only): a "Jellyfin"
  launcher entry (web UI as a Chromium app window) and `jellyfin-mpv-shim` (its own
  launcher entry: a cast target that plays in mpv). Chosen over Jellyfin Media Player
  (`jellyfin-desktop`, Qt WebEngine: a large closure on a metered link, and it is a
  pre-release snapshot in 26.11). The server is the registry host with role `media`.
- **TV** (Samsung UA55AU7000, Tizen 6, at orchard): the Jellyfin Tizen app over the LAN to
  `http://<butternut's LAN IP>:8096`. 8096/7359 are open on `orchard` because it is a
  trusted connection (it is only while butternut's orchard profile has its secret). Give
  butternut a DHCP reservation on the orchard router so the address never changes.

## Moving later

- **External drive:** mount it **at `/srv/media`** (a `fileSystems."/srv/media"` entry, a
  root-owned mountpoint): no option or arr path changes. Stop the services, copy with
  hardlinks kept (`rsync -aHAX`), mount, deploy. A different mountpoint means setting
  `preferences.media-server.mediaDir` and re-pointing the arr root folders and Jellyfin
  libraries.
- **peacelily:** import `media-server` there (`nvenc = true`), move the `media` role and
  the `services` entries in the registry, copy `/var/lib/nixarr` and the media, move the
  VPN secret to `secrets/peacelily/media-vpn.yaml` (re-encrypted for peacelily's key).
  Caveat: peacelily idle-stops by design; Jellyfin wants an always-on host.

## Open risks

- Not built or run yet: eval only (metered link; NVIDIA). NVENC is the module's standard
  path but unverified on this GPU until deployed.
- Nixarr pins nixpkgs 25.11 upstream; we follow 26.11. It evaluates; the settings-sync
  Python is untested here until deployed.
- Nixarr assigns fixed uids/gids (jellyfin 146, sonarr 274, …, media 169); eval checks
  for clashes, existing files keep their numbers.
- data-usage with the VPN: Transmission's sockets stay in `transmission.service`; the
  encrypted WireGuard packets are sent by the kernel and may count under another label.

## User actions

Paste-ready (fish; root is `doas`). Also in `2026-11-17-user-actions.md`.

1. **Deploy** (from hazel or butternut, after the PR is merged):

   ```sh
   cd ~/nixconf; git pull; just deploy butternut
   ```

2. **DHCP reservation for butternut on the orchard router.** Find the Wi-Fi MAC and
   current address, then reserve that address in the router's LAN/DHCP page:

   ```sh
   ip -br link show wlo1; ip -4 -br addr show wlo1
   ```

   Then put the address in `modules/hosts-registry.nix` (`butternut.lan`) or tell Claude.

3. **Jellyfin first run:** open `https://butternut.tail1a9f7c.ts.net:8446`, create the
   admin user, add libraries **Shows** → `/srv/media/library/shows` and **Movies** →
   `/srv/media/library/movies`. Dashboard → Playback → Transcoding should show NVIDIA
   NVENC.

4. **Sonarr / Radarr** (`http://butternut:8989`, `http://butternut:7878`): set the login
   (Forms) on first visit; Settings → Media Management → Root Folders: add
   `/srv/media/library/shows` (Sonarr), `/srv/media/library/movies` (Radarr). Transmission
   is already the download client; leave "Remove Completed" on. Optional: Media
   Management → "Minimum Free Space" = 150000 MB.

5. **Prowlarr** (`http://butternut:9696`): set the login, Indexers → Add Indexer → public
   torrent indexers of your choice. Sonarr and Radarr are already listed under
   Settings → Apps, so indexers sync to them.

6. **Seerr** (`https://butternut.tail1a9f7c.ts.net:8447`): sign in with Jellyfin (server
   `http://127.0.0.1:8096`, the admin from step 3), then add Sonarr
   (`127.0.0.1:8989`) and Radarr (`127.0.0.1:7878`) with their API keys:

   ```sh
   doas cat /var/lib/nixarr/secrets/sonarr.api-key /var/lib/nixarr/secrets/radarr.api-key
   ```

   (If those files don't exist: Settings → General → API Key in each app.)

7. **Bazarr** (`http://butternut:6767`): pick subtitle languages and providers.

8. **TV:** on the Samsung, Apps → search "Jellyfin" and install. Open it, it should find
   butternut (discovery); otherwise enter `http://<butternut's LAN IP>:8096`, sign in.
   If the store has no Jellyfin app for this model, sideload `jellyfin-tizen`
   (github.com/jellyfin/jellyfin-tizen, Developer Mode + Tizen CLI) and tell Claude.

9. **VPN, when the AWS VPN hands over its client config** (`wg.conf`, contract above):

   ```sh
   cd ~/nixconf
   sops secrets/butternut/media-vpn.yaml
   ```

   In the editor write the key and paste the whole config indented by two spaces:

   ```yaml
   wg_conf: |
     [Interface]
     PrivateKey = …
     …
   ```

   Then:

   ```sh
   git add secrets/butternut/media-vpn.yaml; git commit -m "secrets: media VPN for butternut" -- secrets/butternut/media-vpn.yaml
   just deploy butternut
   doas systemctl status wg transmission --no-pager | head -20
   doas ip netns exec wg curl -s https://ifconfig.me; echo   # the VPN server's IP, not home's
   ```
