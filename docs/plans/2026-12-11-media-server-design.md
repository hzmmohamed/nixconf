# Media server: Jellyfin + arr stack (butternut)

Status: built and first deployed 2026-12-11 (`features/media-server.nix`,
`features/media-client.nix`); first-run setup made declarative the same day (below). Decisions came from the user (host, storage, scope, quota, VPN, clients);
Nixarr was picked over HolyArrs (young, Docker-only) and Nixflix.

## Pieces

| Service | Port | Reachable from | Unit |
|---|---|---|---|
| Jellyfin | 8096 (+ UDP 7359 discovery) | loopback, tailnet, **trusted LANs** (TV) | `jellyfin` |
| Jellyfin, HTTPS | 8446 | tailnet (`tailscale serve`) | `media-server-tailscale-serve` |
| Jellyfin, public (opt-in, off) | 10000 | **internet** via Tailscale Funnel ("Public Jellyfin") | `media-server-funnel` (+ hourly timer) |
| Seerr (requests) | 5055 | loopback, tailnet | `seerr` |
| Seerr, HTTPS | 8447 | tailnet (`tailscale serve`) | `media-server-tailscale-serve` |
| Sonarr / Radarr | 8989 / 7878 | loopback, tailnet | `sonarr` / `radarr` |
| Lidarr (music) | 8686 | loopback, tailnet | `lidarr` |
| Prowlarr / Bazarr | 9696 / 6767 | loopback, tailnet | `prowlarr` / `bazarr` |
| Transmission | 9091 | loopback, tailnet | `transmission` (+ `wg` with the VPN) |
| Free-space guard | – | – | `media-space-guard.timer` |

- All from **Nixarr** (`github:rasmus-kirk/nixarr`, its nixpkgs follows ours, 26.11;
  VPN-Confinement comes with it). Our module is a thin, host-agnostic layer:
  `preferences.media-server.*`.
- Only Jellyfin's 8096/tcp and 7359/udp are in a firewall list, and only in
  `preferences.trustedNetworks` (the homes `meadow`/`orchard`, the cable, the tailnet),
  never globally. The arr UIs aren't opened anywhere: tailnet (tailscale0 is a trusted
  interface) and loopback only. Never Funnel, except Jellyfin alone when
  `preferences.media-server.funnel.enable` is set (below, off by default).
- `tailscale serve` ports 8446/8447 are free fleet-wide (butternut: T3 443, OpenCode/T3
  isolated 8443; peacelily: 443/8444/8445), so the server can move to peacelily as is.
  `checks.tailscale-serve-ports` covers them.
- **Settings sync** (Nixarr): Transmission is the download client in Sonarr and Radarr,
  Sonarr and Radarr are Prowlarr apps (indexers flow to them), Prowlarr's indexers
  (`preferences.media-server.indexers`). Bazarr's Sonarr/Radarr connection is
  `media-settings`' job: Nixarr's Bazarr sync posts JSON, Bazarr's settings API reads
  form data, so it "succeeded" without changing anything (found 2026-12-11: Bazarr had
  no Sonarr/Radarr API key). Sonarr/Radarr/Prowlarr skip the login from localhost
  (`auth.required = DisabledForLocalAddresses`, which Nixarr's sync needs); tailnet
  clients get the login.
- **Hardware transcoding**: `preferences.media-server.nvenc` (butternut's `gpu.nix`):
  Jellyfin's `hardwareAcceleration` = NVENC on `/dev/nvidia0`, plus the NVIDIA device
  set immich/ai-server admit (`nvidiactl`, `nvidia-uvm`, `nvidia-caps`). NVDEC for
  H.264/HEVC(10-bit)/VP8/VP9/AV1/MPEG-2/VC-1, NVENC H.264 + HEVC (Ampere has no AV1
  encode). `forceEncodingConfig`: Nix owns `encoding.xml`, the dashboard's transcoding
  page resets on restart.

## Declarative first-run setup

Added 2026-12-11 after the first deploy; the web-UI settings (logins, indexers,
subtitles, Bazarr, Jellyfin notifications) followed the same day. A fresh deploy needs
no clicking: only the sops secrets below are typed by hand. Script:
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
| `media-settings` (+ daily timer) | see "Web-UI settings" below | warning per step, exit 0; the timer retries |
| `prowlarr-sync-config` (Nixarr; + `media-prowlarr-sync-retry` daily timer) | Sonarr/Radarr as Prowlarr apps; indexers **Knaben**, **YTS** (`https://yts.pw/`), **The Pirate Bay**, matched by name (the definition's), so the hand-added Knaben/YTS are updated, not duplicated | exit 1 counts as success (`SuccessExitStatus`): Prowlarr tests every indexer on save, a mirror being down never fails a deploy; traceback in the journal, retried daily |

### Web-UI settings (`media-settings`)

Each step adopts what exists and only writes what differs; a second run logs "already
in place" everywhere.

- **Sonarr / Radarr / Prowlarr login**: Forms, user = the app's name (`sonarr`,
  `radarr`, `prowlarr`), password = sops `media_ui_password`. Checked by signing in
  (`POST /login`; a wrong password redirects to `loginFailed=true`), so it's only set
  when it differs. **AllowedHosts** (Sonarr 5 / Prowlarr 3 require it while auth isn't
  "Enabled") = `localhost, 127.0.0.1, <hostName>, <ts4 from the registry>,
  <tailnetName>.<tailnet domain>`, exactly that list. Without `media_ui_password` only
  AllowedHosts is managed (the hand-set logins stay).
- **Sonarr / Radarr media management**: Import Extra Files on, extensions
  `srt,ass,ssa,sub,idx`, hardlinks on.
- **Sonarr / Radarr → Jellyfin** (Connect → Emby / Jellyfin, named "Jellyfin"):
  `127.0.0.1:8096`, the `nixarr-py` API key, update library on import, upgrade, rename
  and (file/series/movie) delete. An existing Emby/Jellyfin connection is adopted. Needs
  `jellyfin_admin_password` (the API key comes from it).
- **Phone pushes (ntfy)**, topic `preferences.media-server.ntfyTopic` = `media` (null:
  off) on the fleet's ntfy server (registry service "ntfy": loopback `127.0.0.1:2586`
  on butternut; tailnet only, so the topic isn't secret; separate from the agents'
  `/agents`). Only "ready to watch" and failures: Sonarr/Radarr Connect → ntfy with
  **On Import** (`onDownload`) and **On Upgrade**, **health errors** (warnings off) and
  **manual interaction required** (a stuck import); every other event off, no grabs.
  Tapping opens Jellyfin. An ntfy connection already on the topic (else the first one)
  is adopted. **Seerr** (`media-seerr-setup`): its ntfy agent on with **request
  failed** (adding to Radarr/Sonarr failed) among its types; types picked by hand stay.
- **Bazarr**: languages ar + en enabled (others kept); language profile **Arabic +
  English** (ar, en; adopted by name, never rewritten); default for series and movies;
  given to every title without a profile (a hand-picked one stays); providers
  **Embedded Subtitles**, **YIFY Subtitles** and **Subtitlecat** (no account; Subtitlecat's
  machine translations stay off) always, **OpenSubtitles.com** with `opensubtitles_username` +
  `opensubtitles_password`, **SubDL** with `subdl_api_key` (other providers enabled by
  hand stay); login Forms `bazarr` / `media_ui_password`; connected to Sonarr/Radarr
  (after the defaults, so Bazarr's first sync already uses the profile). Bazarr 1.6.2's
  settings API: `POST /api/system/settings`, form data, `settings-<section>-<key>`,
  `languages-enabled`, `languages-profiles` (the full list: a profile left out is
  deleted, so the existing ones are sent back with it).
- **Jellyfin** (needs `jellyfin_admin_password`): real-time monitoring on the
  Movies/Shows libraries; their subtitle download languages ara, eng when unset;
  metadata language `en` / country `US` when unset; each user's preferred subtitle
  language `ara` when unset.

**Optional sops keys** (`secrets/<hostname>/media.yaml`; per key: sops leaves the YAML
keys in clear text, so the module sees at eval which exist and skips the steps whose
key is missing; eval warns without `media_ui_password`):

| Key | Used for |
|---|---|
| `jellyfin_admin_password` | Jellyfin admin, API key, libraries, Seerr sign-in, Jellyfin notifications/options |
| `media_ui_password` | Sonarr/Radarr/Prowlarr/Bazarr web login |
| `opensubtitles_username`, `opensubtitles_password` | Bazarr OpenSubtitles.com (both needed) |
| `subdl_api_key` | Bazarr SubDL |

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
- **Not in Nix:** HolyArrs (web-UI only, trial in `features/holyarrs.nix`), the TV app.
  EZTV (every mirror behind Cloudflare's challenge; would need FlareSolverr).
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

## Music (Lidarr, added 2026-12-25)

- `nixarr.lidarr`; library `<mediaDir>/library/music` = Jellyfin's **Music** library
  (`media-server-setup`). Seerr has no music: albums are requested in Lidarr's own UI
  (`http://butternut:8686`, tailnet, the `lidarr` login with `media_ui_password`).
- Nixarr has no Lidarr download-client sync, so `media-settings` adds Transmission
  (same `localhost:9091` as Sonarr/Radarr, into `torrents/lidarr`); Prowlarr gets Lidarr
  as an app through Nixarr (`enable-nixarr-apps`) and syncs it the audio-capable
  indexers (Knaben, The Pirate Bay; YTS is films only).
- Quota: Lidarr has no Recyclarr. The root folder defaults new artists to the built-in
  lossy **Standard** profile (MP3/AAC, ≈ 100 MB an album; Lossless is 3-5×) and to
  monitoring **no** album, so adding an artist downloads nothing: monitor the albums you
  want and search. `media-quality-profiles` keeps every artist on Standard, turns its
  upgrades off and deletes the unused built-ins (Any, Lossless).
- butternut pins `lidarr.servarr.com` and `api.lidarr.audio` like the other arr hosts
  (`hosts/butternut/network.nix`, the unroutable Cloudflare range).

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

## Greenhouse: the server's own look (branding)

Butternut's Jellyfin is branded **Greenhouse** (design and picks: `design/greenhouse/`,
`decision.md`: 1B Night garden, 2C Leaf-play, 3C everything, Chlorophyll ink). Code:
`modules/packages/greenhouse.nix` (+ `greenhouse/greenhouse.py`), wired in
`features/media-server-branding.nix` (`preferences.media-server.branding`, default on).
Colours come from `design/tokens/greenhouse` (`inks.greenhouse` in theme.nix).

| Piece | What | Reaches |
|---|---|---|
| Custom CSS (`greenhouse-css`) | Night garden: Linen dark + Chlorophyll through jellyfin-web's `--jf-palette-*` variables, pill tabs/buttons, focus glow, TV home shows only the focused card's title, the mark as a data URI in the header and on the sign-in page, IBM Plex Sans Arabic (Latin + Arabic, 400/600) embedded as woff2. ~200 KB. Written for the TV's old Chromium (no `color-mix`, `:is`, `:has`). | every jellyfin-web client that loads the server's CSS: browsers, the laptop app window, the Jellyfin Android app (WebView of the server's web client), and the TV app (still to confirm on the TV) |
| Server name, login disclaimer | "Greenhouse"; "Grown at home on butternut. New here? Ask the gardener for a seat." | every client |
| Patched web (`greenhouse-web`) | jellyfin-web 12.4's built dist copied with title, manifest, favicon, touch icons, banners and the default page title replaced. No npm rebuild. Jellyfin serves it through `jellyfin-greenhouse` (the stock build, its `--webdir` re-pointed; no dotnet rebuild). | browsers (tab title, favicon, install icon), the Android app |
| TV app (`greenhouse-tizen`, `greenhouse-tv-install`) | jellyfin-tizen (pinned) built from the patched web, named Greenhouse (package id `Greenhouse`, so it installs beside a stock Jellyfin app), with the leaf tile as its icon | the Samsung TV's app row and everything inside the app |

How it is applied: `media-branding` (oneshot, after `jellyfin-api`) runs `media-setup
branding`: sets `ServerName`, `CustomCss` and `LoginDisclaimer` when they differ (Nix
owns them: a dashboard edit is put back on the next run), keeps the rest; never fails a
deploy; re-runs whenever the CSS, text or script changes. Needs the admin password
(`media.yaml`), like the other Jellyfin steps. Each user can still turn the CSS off under
Settings → Display → "Disable server-provided custom CSS".

On a Jellyfin bump the builds fail loudly if a patch target moved (a banner renamed,
the title literal gone, the `--webdir` flag changed): fix `greenhouse.py`, nothing ships
half-branded. Then reinstall the TV app (below): it bundles its own copy of the web client.

**TV app signing:** the Tizen CLI is not in nixpkgs; `greenhouse-tv-install` runs it in
`vitalets/tizen-webos-sdk:3.0` pinned by digest (the image install-jellyfin-tizen builds
on; ~1.1 GB, pulled on first use). The author certificate is created on the first run in
`~/.local/share/greenhouse-tv/` (`author.p12` + `password`, mode 700, never in the repo;
back it up). The TV only accepts an update signed by the same author: with a new
certificate, uninstall Greenhouse on the TV first. The distributor is the SDK's default
Tizen one, as for the community builds the TV already accepted.

### Verify (after deploy)

```sh
doas journalctl -u media-branding --no-pager | tail -5     # "jellyfin branding: server name, custom CSS, login disclaimer"
doas systemctl restart media-branding; doas journalctl -u media-branding -n 2 --no-pager   # "already in place"
curl -s localhost:8096/System/Info/Public | jq -r .ServerName   # Greenhouse
curl -s localhost:8096/Branding/Css | wc -c                     # ~200000
curl -s localhost:8096/web/ | grep -o '<title>[^<]*'            # <title>Greenhouse
```

In a browser: dark sign-in page with the leaf mark, green Sign In pill, fireflies, the
note under the form; tab says Greenhouse. On the phone app: the same after signing in
again. On the TV: open Greenhouse (new app) → the same sign-in page; home: only the
focused card shows its title. If the TV shows the mark but stock colours, the Tizen app
is not loading the server's CSS (the open question): note it here.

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

## Public Jellyfin (Tailscale Funnel, opt-in experiment)

For a friend without Tailscale. A deliberate exception to "never Funnel", for Jellyfin
only: Seerr, the arrs, Transmission and every other service stay tailnet-only. Off by
default; the user flips `preferences.media-server.funnel.enable`.

**What is public:** `https://butternut.tail1a9f7c.ts.net:10000` (Funnel allows 443, 8443
and 10000; on butternut 443 is T3's and 8443 OpenCode's `tailscale serve`). The whole
Jellyfin web UI and API, its login page and the hostname (public DNS, and the cert in
Certificate Transparency logs, both already true of the tailnet name). Traffic goes
internet → Tailscale's Funnel relay → tailscaled → `127.0.0.1:8096`.

**How it is locked down** (`media-setup jellyfin-public`, run by `media-server-funnel`
before every open; fail-closed: Funnel opens only when every step succeeded, otherwise
the unit closes it; it never fails the deploy):

- **Real client addresses.** Funnel and serve reach Jellyfin from loopback, and Jellyfin
  treats loopback as local, so without this the whole internet would be "local": no remote
  bitrate cap, the admin remote block void (checked in the 12.4 source:
  `HttpContextExtensions.IsLocal`, `NetworkManager.IsInLocalNetwork`).
  tailscaled's proxy *sets* `X-Forwarded-For` to the real source (Funnel: the public
  client from the ingress relay; tailnet: the 100.x/fd7a: address) after Go's
  `ReverseProxy` dropped any the client sent (`ipn/ipnlocal/serve.go`
  `addProxyForwardedHeaders`, 1.104.7), so it can't be spoofed. Jellyfin's network
  settings get `KnownProxies = 127.0.0.1` and `LocalNetworkSubnets` = loopback, RFC 1918
  and the tailnet (`100.64.0.0/10`, `fd7a:115c:a1e0::/48`): LAN and tailnet clients stay
  local, Funnel clients are remote. KnownProxies is only read at startup: the step asks
  `/System/Endpoint` with a forged public `X-Forwarded-For` and restarts Jellyfin once if
  it still answers "local"; if it still does after the restart, Funnel stays closed.
- **Bandwidth cap:** remote streaming at `funnel.remoteBitrateMbps` (default 4 Mbit/s, so
  about 1.8 GB of upload an hour), on the guest and server-wide. Jellyfin transcodes down to
  it on NVENC. Downloads are off for the guest, because a download is the whole file and
  skips the cap.
- **Admins local-only:** `EnableRemoteAccess = false` on every administrator. Jellyfin
  answers a remote admin sign-in with "Forbidden" before checking the attempt
  (`UserManager.AuthenticateUser`), so the internet can't guess an admin password or
  lock an admin out. Remote users without remote access are also left off the public user list.
- **Guest user** `funnel.guestUser` (default `guest`), password from the sops key
  `jellyfin_guest_password`: not an admin, hidden from the login screen, only the
  Movies/Shows libraries, no deletion, downloads, collection/subtitle management,
  Live TV, sharing or remote control, at most 2 sessions, and **locked after 5 failed
  sign-ins** (`LoginAttemptsBeforeLockout`; Jellyfin's default is no lockout). A
  locked guest stays disabled, and the journal says so. Re-enable it in Dashboard → Users. The password is
  re-set only when the sops value changes (tracked by a hash in
  `/var/lib/nixarr/secrets/jellyfin-guest-password.applied`), because a reset signs the guest
  out everywhere.

**Risks:** Jellyfin's own code faces the internet. Unauthenticated endpoints (login, public
system info, images) and any future Jellyfin CVE are exposed, so keep nixpkgs moving.
The guest name is guessable: anyone can lock the guest out with 5 wrong passwords (a
denial of service, not access). Funnel throughput is modest, because it goes through
Tailscale's relays, so expect a few Mbit/s, which the 4 Mbit/s cap fits. Every
byte the friend watches is **upload on the metered home link**. The settings stay in Jellyfin
after the option is turned off (harmless: no Funnel, the guest can't reach it).

**User steps:**

1. Tailnet policy (admin console → Access controls). Funnel needs MagicDNS and HTTPS
   (both on already) plus the `funnel` node attribute. Add this entry to `nodeAttrs`
   (Tailscale's own default; butternut is untagged and the only user is you, so it
   covers only your devices, and only butternut runs Funnel). Also add it in
   `docs/tailscale-policy.hujson`, which has it commented out:

   ```json
   {"target": ["autogroup:member"], "attr": ["funnel"]},
   ```

2. The guest password in sops:

   ```sh
   cd ~/nixconf; sops secrets/butternut/media.yaml
   # add the line:  jellyfin_guest_password: <a long random password>
   git commit -m "secrets: jellyfin guest password" -- secrets/butternut/media.yaml
   ```

3. Turn it on in `modules/nixos/hosts/butternut/configuration.nix` (next to the
   `media-server` import), then deploy:

   ```nix
   preferences.media-server.funnel.enable = true;
   ```

   ```sh
   just deploy butternut
   doas journalctl -u media-server-funnel --no-pager | tail -30   # "Jellyfin is public: …"
   tailscale funnel status
   ```

4. Send the friend `https://butternut.tail1a9f7c.ts.net:10000`, user `guest`, and the
   password, through a private channel. In the Jellyfin app, "Add server" with that URL.

**Turning it off:** set `funnel.enable = false` (or remove the line) and deploy:
`media-server-funnel` then closes every Funnel port that forwards to Jellyfin. Right away,
without a deploy: `doas tailscale funnel --https=10000 off` (the next deploy keeps it off
only when the option is off). Also remove the `funnel` nodeAttr to make it impossible.

**Watching usage:** Jellyfin Dashboard → Activity / Playback lists who streamed what, and
when. `data-usage today` and the report count the upload. The relayed bytes are sent by
tailscaled, so look for them there rather than under `jellyfin` (untested).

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
- `media-settings` was dry-run on butternut (2026-12-11) against the live Sonarr 5,
  Radarr, Prowlarr 3 and Bazarr 1.6.2: every read parsed and the planned writes were
  the expected ones, but no write was sent (that's the deploy). Jellyfin's steps
  weren't dry-run (its API key file is root-only). Prowlarr's test on save:
  The Pirate Bay passed, every EZTV mirror failed (Cloudflare). The ntfy step was
  dry-run against the live Sonarr/Radarr too; Seerr's ntfy step wasn't (Seerr's key
  is root-only), its API shape is from the 3.5.2 dist (`routes/settings/notifications`).
- Nixarr assigns fixed uids/gids (jellyfin 146, sonarr 274, …, media 169); eval checks
  for clashes, existing files keep their numbers.
- data-usage with the VPN: Transmission's sockets stay in `transmission.service`; the
  encrypted WireGuard packets are sent by the kernel and may count under another label.

- Public Jellyfin (Funnel) is unit-tested against a fake Jellyfin only. The endpoints,
  policy fields and network keys come from the 12.4 source, but nothing ran live. The
  `tailscale funnel … off` path and the funnel CLI with the nodeAttr missing (it may
  wait for approval; the unit stops it after 60 s) are untested.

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

5. **Web-UI password and subtitle accounts into sops** (one password for the Sonarr,
   Radarr, Prowlarr and Bazarr logins; users `sonarr`, `radarr`, `prowlarr`, `bazarr`;
   the subtitle keys are optional, leave out what you don't have):

   ```sh
   cd ~/nixconf
   sops secrets/butternut/media.yaml
   ```

   Add these lines next to `jellyfin_admin_password`:

   ```yaml
   media_ui_password: <the web-UI password>
   opensubtitles_username: <opensubtitles.com user>
   opensubtitles_password: <opensubtitles.com password>
   subdl_api_key: <subdl.com API key>
   ```

   Then:

   ```sh
   git add secrets/butternut/media.yaml
   git commit -m "secrets: media web-UI password and subtitle accounts" -- secrets/butternut/media.yaml
   just deploy butternut
   ```

6. **Check the web-UI settings and indexers:**

   ```sh
   doas journalctl -u media-settings --no-pager | tail -40     # WARNING lines = retried by the timer
   doas journalctl -u prowlarr-sync-config --no-pager | tail -20
   doas systemctl start media-settings; doas journalctl -u media-settings --no-pager -n 20   # 2nd run: "already in place"
   systemctl list-timers media-settings media-prowlarr-sync-retry --no-pager
   # Indexers (no duplicates of Knaben/YTS):
   curl -s -H "X-Api-Key: $(curl -s localhost:9696/initialize.json | jq -r .apiKey)" localhost:9696/api/v1/indexer | jq -r '.[].name'
   # Import Extra Files, Jellyfin notification:
   k=$(curl -s localhost:7878/initialize.json | jq -r .apiKey)
   curl -s -H "X-Api-Key: $k" localhost:7878/api/v3/config/mediamanagement | jq '{importExtraFiles, extraFileExtensions, copyUsingHardlinks}'
   curl -s -H "X-Api-Key: $k" localhost:7878/api/v3/notification | jq '.[] | {name, implementation, onDownload}'
   # Bazarr: profile, defaults, providers, Sonarr/Radarr on
   b=$(doas cat /var/lib/nixarr/secrets/bazarr.api-key)
   curl -s -H "X-API-KEY: $b" localhost:6767/api/system/languages/profiles | jq -c '.[] | {profileId, name}'
   curl -s -H "X-API-KEY: $b" localhost:6767/api/system/settings | jq '.general | {use_sonarr, use_radarr, enabled_providers, serie_default_profile, movie_default_profile}'
   ```

   Then sign in at `http://butternut:8989` (etc.) from another tailnet machine with the
   sops password.

   **Phone pushes:** in the ntfy app, subscribe to topic `media` on server
   `http://butternut.tail1a9f7c.ts.net:2586` (the same server as the agents' topic;
   i.e. `http://butternut.tail1a9f7c.ts.net:2586/media`). Test:
   `curl -d "test" http://127.0.0.1:2586/media` on butternut. Optional: Media Management → "Minimum Free Space" = 150000 MB.

7. **Bazarr** needs nothing by hand any more; more providers can still be enabled in
   its UI (they're kept).

8. **TV:** on the Samsung, Apps → search "Jellyfin" and install. Open it, it should find
   butternut (discovery); otherwise enter `http://<butternut's LAN IP>:8096`, sign in.
   If the store has no Jellyfin app for this model, sideload `jellyfin-tizen`
   (github.com/jellyfin/jellyfin-tizen, Developer Mode + Tizen CLI) and tell Claude.

   **Greenhouse TV app** (replaces it; redo after every Jellyfin update, once the update
   is deployed). On butternut (its IP, 192.168.1.12, is the TV's Developer Mode host IP),
   with the TV (192.168.1.2) on and in Developer Mode:

   ```sh
   cd ~/nixconf
   nix run .#greenhouse-tv-install -- 192.168.1.2     # first run pulls the ~1.1 GB Tizen SDK image
   ```

   Then on the TV: open **Greenhouse**, sign in, and uninstall the old "Jellyfin" app.
   `--wgt-only` writes `Greenhouse.wgt` without installing. Keep
   `~/.local/share/greenhouse-tv/` (the signing certificate).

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
