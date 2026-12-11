# Media server: Jellyfin + arr stack (butternut)

Status: built and first deployed 2026-12-11 (`features/media-server.nix`,
`features/media-client.nix`); first-run setup made declarative the same day (below). Decisions came from the user (host, storage, scope, quota, VPN, clients);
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

## Declarative first-run setup

Added 2026-12-11 after the first deploy. A fresh deploy needs no clicking except
indexers (Prowlarr), logins (arr UIs) and Bazarr's languages. Script:
`features/media-server/media_setup.py` (stdlib Python, unit tests in
`media-server/tests/`, `checks.media-server-setup`). Every step **adopts what exists**:
it only creates what is missing and never duplicates anything. The one exception is
quality profiles (quota policy, below): titles and Seerr servers are moved onto the
Recyclarr profiles and the arrs' unused built-in profiles are deleted.

| Unit | Does | On failure |
|---|---|---|
| `jellyfin-api` (Nixarr) | fresh install: creates admin `jellyfin` with the sops password, completes the wizard. Wizard already done: only logs in (password untouched) | unit fails |
| `media-server-setup` | Sonarr root folder `/srv/media/library/shows`, Radarr `/srv/media/library/movies`; Jellyfin API key `nixarr-py` → `/var/lib/nixarr/secrets/jellyfin.api-key`; Jellyfin libraries **Movies** (movies) and **Shows** (tvshows), skipped when a library already holds the path or has that name | unit fails (logged per step) |
| `media-seerr-setup` (+ daily timer) | Seerr: signs in with Jellyfin as `jellyfin` if no media server yet; external URL = the Jellyfin `tailscale serve` URL if empty; enables the libraries holding movies/shows if none is enabled; adds Radarr/Sonarr as **default** servers (library root folder, Recyclarr profile, Season Folders on, scan on) if Seerr has none; puts every non-4K Radarr/Sonarr server on the Recyclarr profile and makes one the default; marks Seerr initialized once everything is done | warning, exit 0; the timer retries |
| `recyclarr` (Nixarr, daily) | TRaSH guide-backed profiles: Radarr **HD Bluray + WEB**, Sonarr **WEB-1080p** (custom formats and scores included) + quality definitions, with the quota overrides (below) | unit fails |
| `media-quality-profiles` (after every Recyclarr run, `OnSuccess=`, and at boot) | every movie/series and import list onto the Recyclarr profile; Seerr's servers too; then deletes the arrs' **built-in** profiles (Any, SD, HD-720p, HD-1080p, Ultra-HD, HD - 720p/1080p) that nothing uses | warning, exit 0; next Recyclarr run retries |

- **Jellyfin admin password** from sops (optional-secret pattern, like the VPN):
  `secrets/<hostname>/media.yaml`, key `jellyfin_admin_password`. Absent or not
  git-added: eval warns, the arr root folders are still set up, Jellyfin and Seerr's
  sign-in are skipped.
- Nixarr's own API-key helper is off (`autoCreateApiKeyAndFile = false`): once its file
  matches it creates another key on every run. Ours reuses the existing `nixarr-py` key.
- **Recyclarr profile in Seerr:** if the profile doesn't exist yet when Seerr's step
  runs (Recyclarr's first sync hasn't happened), Seerr gets the arr's first profile; a
  later run (either unit) switches it to the Recyclarr profile. Servers added by hand
  are kept (name, folder, tags) but moved onto the Recyclarr profile too; none is
  deleted. With no default non-4K server, the lowest-id one becomes the default; with
  several defaults, the journal warns. The old fallback marker files in
  `/var/lib/nixarr/media-setup/` are no longer read.
- **Not in Nix:** indexers (Prowlarr page, by choice), the arr/Prowlarr logins, Bazarr's
  languages/providers, the TV app.
- Seerr's API shapes come from its compiled server (`seerr-3.5.2/share/dist`); the
  Recyclarr trash ids from recyclarr.dev's v8 examples.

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

The home quota counts **GB downloaded**, not speed (revised 2026-12-11: a film added on
Radarr's built-in "HD - 720p/1080p" profile grabbed a 33 GB Remux; moved to the TRaSH
profile it grabbed an 11.9 GB x264 BluRay). So: small files, uncapped speed.

### Size caps (`preferences.media-server.sizeCap`)

| Option | Default | Per minute (Radarr/Sonarr unit) | Typical title | Long title |
|---|---|---|---|---|
| `movieGB` | 4 | 4 × 1024 / 120 min = **34.1 MB/min** | 2 h film ≤ 4.0 GB | 3 h film ≤ 6.0 GB |
| `episodeGB` | 1.5 | 1.5 × 1024 / 45 min = **34.1 MB/min** | 45 min episode ≤ 1.5 GB | 60 min ≤ 2.0 GB, 22 min ≤ 0.75 GB |

- **How:** Recyclarr's `quality_definition.qualities` overrides (Recyclarr 8.8.1 supports
  per-quality `min`/`max`/`preferred`, MB/min) for the six allowed qualities
  (Bluray/WEBDL/WEBRip × 1080p/720p). Recyclarr writes them on every daily sync, so a
  hand edit in the arr UI is undone, and the cap can't drift. Radarr and Sonarr reject
  any release above max for the title's runtime; Sonarr checks a season pack per
  episode.
- **Preferred** = 60 % of max (20.4 MB/min: ≈ 2.4 GB a 2 h film, ≈ 0.9 GB an episode):
  the arrs rank releases at or under it above bigger ones of the same quality and score.
- **Floors:** 8 MB/min for 1080p (≈ 1 GB a film, ≈ 360 MB an episode), 4 MB/min for
  720p. TRaSH's own minimums (Bluray-1080p 50.8 MB/min ≈ 6 GB a film) sit above the cap
  and would block every Bluray encode, so they're overridden.
- **Why per minute, not an absolute size:** that's the arrs' own size model (no
  custom-format juggling against Recyclarr's score reset), and it treats season packs
  right. Cost: a long film can reach 1.5× `movieGB`. A title with no runtime in its
  metadata skips the size check (rare; arr behaviour).
- **Not capped:** HDTV/Remux/2160p sizes keep TRaSH's values, but those qualities are
  disabled in the profiles, so nothing is grabbed at them.

### Profiles: what is grabbed

Recyclarr's TRaSH profiles (Radarr **HD Bluray + WEB**, Sonarr **WEB-1080p**) with these
overrides in `media-server.nix`:

- **Qualities:** group **1080p** (Bluray, WEBDL, WEBRip) first, group **720p** (same)
  as fallback. Grouped by resolution so custom-format scores, not the source, decide
  within one. Everything else (Remux, BR-DISK, 2160p, HDTV, SD, CAM…) disabled.
- **x265 preferred:** TRaSH scores *x265 (HD)* −10000 through the default
  "[Optional] Golden Rule HD" CF group. That group is skipped
  (`custom_format_groups.skip`) and *x265 (HD)* scored **+2000** instead (above the
  release-group tiers, 1600–1800), so a small HEVC encode wins. Jellyfin transcodes HEVC
  on the RTX 3050 when a client can't play it (the 2021 Samsung TV plays it natively).
- **Still blocked** (−10000, TRaSH's "[Unwanted]" group): BR-DISK, LQ, LQ (Release
  Title), Upscaled, 3D, AV1, Extras, Bad Dual Groups, …
- **No upgrades** (`upgrade.allowed = false`): each upgrade is a second full download.
  The first grab stays; to replace a file, search manually in Radarr/Sonarr.
- **Only these profiles are used** (`media-quality-profiles`): after every Recyclarr
  sync it moves any movie/series and import list on another profile onto them, moves
  Seerr's servers onto them, then deletes Radarr's/Sonarr's built-in profiles nothing
  uses, so neither the arr "Add" dialog nor Seerr can pick them again. Profiles you
  create by hand are not deleted (but titles on them are moved). Deletion is skipped
  when Seerr couldn't be checked that run, so a Seerr server never points at a deleted
  profile. Radarr/Sonarr have no server-side "default profile for new titles" setting
  (the Add dialog remembers the last pick in the browser); with the built-ins gone the
  Recyclarr profile is the only choice.

### Transmission

Always on, with or without the VPN (`preferences.media-server.torrent.*`):

- Download speed **uncapped**: `downloadLimit` = null → `speed-limit-down-enabled =
  false` (set a KB/s number to cap it again). The size caps are what save the quota.
- Upload ~zero: `uploadLimit` = 5 KB/s (a trickle keeps tit-for-tat peers sending).
- No seeding: `ratio-limit` 0 (a torrent stops the moment it completes) + idle limit 1
  min; Sonarr/Radarr's completed-download handling then imports (hardlink) and removes
  the torrent.
- Public trackers only: DHT/PeX on, no cross-seed, no private-tracker settings.
- Transmission's blocklist is off (it downloads the list from GitHub on every start).
- data-usage sees every service as its own unit (`transmission.service`, `sonarr`, …).

### Verify (on butternut, after deploy)

```bash
# Recyclarr applied the overrides (no errors; x265 (HD) score 2000, qualities 34.1)
journalctl -u recyclarr -b --no-pager | tail -40
# Profile guard ran after it: "moved N title(s)", "deleted unused built-in profile …"
journalctl -u media-quality-profiles -u media-seerr-setup -b --no-pager
# Transmission: download limit off
transmission-remote 127.0.0.1:9091 -si | grep -i 'download speed limit'
```

```bash
# Profiles, upgrade flag and x265 score (as root: the key file is root-only)
k=$(cat /var/lib/nixarr/secrets/radarr.api-key)
curl -s -H "X-Api-Key: $k" http://127.0.0.1:7878/api/v3/qualityprofile |
  jq '.[] | {id, name, upgradeAllowed, x265: [.formatItems[] | select(.name=="x265 (HD)") | .score]}'
# Size caps, MB/min (max × runtime = biggest file)
curl -s -H "X-Api-Key: $k" http://127.0.0.1:7878/api/v3/qualitydefinition |
  jq -r '.[] | select(.quality.resolution==1080 or .quality.resolution==720) | "\(.title)\t\(.minSize)\t\(.preferredSize)\t\(.maxSize)"'
# Every movie on the Recyclarr profile (one line, its id)
curl -s -H "X-Api-Key: $k" http://127.0.0.1:7878/api/v3/movie | jq '[.[].qualityProfileId] | unique'
# Sonarr: same with sonarr.api-key, port 8989, /api/v3/series
```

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
- The setup units are unit-tested against fakes only; the Jellyfin (12.4) and Seerr
  (3.5.2) calls run for real only after deploy. Recyclarr's profile names ("HD Bluray +
  WEB", "WEB-1080p") are the guide's; if Recyclarr names them differently, Seerr keeps
  the fallback profile and `media-quality-profiles` moves nothing (journal warnings)
  until `radarrProfile`/`sonarrProfile` in the module match.
- The quota overrides were checked with `recyclarr sync --preview` (8.8.1, current
  TRaSH guide) against a stub arr API: config accepted, Golden Rule HD skipped, x265
  (HD) +2000, 1080p/720p groups, caps 34.1 MB/min, upgrades off. The arr bulk-editor,
  import-list and profile-delete calls (Radarr/Sonarr v3 API) run for real only after
  deploy. The trash ids (x265 (HD), Golden Rule HD groups) are the guide's; if TRaSH
  renames or drops them, Recyclarr errors in its journal.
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

3. **Jellyfin admin password into sops** (the password of the `jellyfin` user you
   already created; the setup units need it):

   ```sh
   cd ~/nixconf
   sops secrets/butternut/media.yaml
   ```

   In the editor write one line, `jellyfin_admin_password: <your current password>`,
   save, then:

   ```sh
   git add secrets/butternut/media.yaml
   git commit -m "secrets: jellyfin admin password for butternut" -- secrets/butternut/media.yaml
   just deploy butternut
   ```

4. **Check the setup units** (each logs what it created or adopted):

   ```sh
   doas systemctl status jellyfin-api media-server-setup media-seerr-setup recyclarr --no-pager
   doas journalctl -b -u jellyfin-api -u media-server-setup --no-pager | tail -40
   doas journalctl -b -u media-seerr-setup --no-pager | tail -40   # WARNING lines = retried later
   doas systemctl start recyclarr; doas journalctl -u recyclarr --no-pager | tail -30
   doas systemctl start media-seerr-setup   # after recyclarr: switches Seerr to the TRaSH profile
   systemctl list-timers recyclarr media-seerr-setup --no-pager
   ```

   Expect: root folders and Movies/Shows libraries present (added or "already"), Seerr
   with Radarr/Sonarr as default servers on "HD Bluray + WEB" / "WEB-1080p", Seerr's
   setup finished. A failed `jellyfin-api` usually means the sops password doesn't match.

5. **Sonarr / Radarr / Prowlarr logins** (`http://butternut:8989`, `:7878`, `:9696`): set
   the login (Forms) on first visit. Optional: Media Management → "Minimum Free Space" =
   150000 MB.

6. **Prowlarr indexers** (`http://butternut:9696`): Indexers → Add Indexer → public
   torrent indexers of your choice. Sonarr and Radarr are already its apps, so indexers
   sync to them.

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
