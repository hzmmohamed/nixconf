# HolyArrs trial (butternut, next to Nixarr)

Status: built 2026-12-11 (`modules/nixos/features/holyarrs.nix`,
`preferences.holyarrs.enable = true` in butternut's `configuration.nix`), not deployed.
A trial to compare with the Nixarr stack (`2026-12-11-media-server-design.md`), which
stays as it is. Nixarr was picked first partly because HolyArrs is young and
Docker-only; this lets the user judge it on the real library.

## What it is

HolyArrs (holyarrs.com, github.com/HolyArrs/HolyArrs, AGPL, Go + Svelte) is one app
for what five do now:

| Replaces | Does not replace |
|---|---|
| Sonarr, Radarr (and Lidarr) | Transmission: it hands downloads off, doesn't download |
| Prowlarr (indexers; it can also link to Prowlarr) | Jellyfin: it notifies Jellyfin, doesn't play |
| Bazarr (subtitles) | `media-space-guard`, the quota policy, the VPN (all Transmission-side) |
| Seerr (requests) | |

## How it runs

| | |
|---|---|
| Image | `holyarrs/holyarrs:1.3.32@sha256:6c5d40…f27181` (latest release 2026-12-08; index digest read from the registry). Bump tag + digest together in `preferences.holyarrs.image` |
| Unit | `docker-holyarrs.service` (oci-containers, docker backend, which butternut already runs) |
| Network | `--network=host`, app bound to `127.0.0.1:6262` (`HOLYARRS_ADDR`) |
| Tailnet | `https://butternut.tail1a9f7c.ts.net:8448` (`holyarrs-tailscale-serve.service`; `checks.tailscale-serve-ports` knows 8448) |
| User | `holyarrs` (uid 6262), group `media` (gid 169), `UMASK=002` |
| Files | `/srv/media` mounted at `/srv/media` (same path as on the host); state `/var/lib/holyarrs` → `/config` |

- **Why host networking on loopback**: Sonarr, Radarr, Prowlarr, Jellyfin and
  Transmission listen on 127.0.0.1 on the host; with host networking HolyArrs reaches
  them at exactly those addresses (and import keeps working unchanged). Binding to
  127.0.0.1 means no LAN and not even the tailnet can reach port 6262 directly, and
  there's no `-p` mapping, so Docker's NAT rules (which bypass the NixOS firewall) never
  come into play. The only way in is `tailscale serve` (HTTPS, tailnet only, no Funnel).
  Bridge networking would need the services to listen on the docker bridge, or a
  published port.
- **Paths**: one mount of the media root, at the same path, so a path Transmission
  reports (`/srv/media/torrents/…`) is valid inside HolyArrs and moving into
  `/srv/media/library/…` is a hardlink. Separate `/movies`, `/tv`, `/downloads` mounts
  would make every import a copy.
- **Transmission with the VPN**: once `media-vpn.yaml` exists, Transmission lives in
  the `wg` namespace at `192.168.15.1:9091` (Nixarr also proxies it on the host). Use
  whatever address Sonarr has for it (the import copies it).
- **Users/permissions**: the container starts as root only to chown `/config`, then
  drops to `PUID:PGID` = `holyarrs:media`. It never chowns media; `/srv/media` is
  group `media`, setgid, so new files land group-writable for Nixarr's services too.
- **Outside contacts**: the metadata server `api.holyarrs.com` (needed: lookups,
  install token; it sends search words, TMDB ids, language and your public IP),
  `image.tmdb.org` (posters), trackers for seeder checks. Turned off: the update check
  (`HOLYARRS_UPDATE_CHECK=off`, the image is pinned by Nix). The install count (public
  IP → country) has **no env switch**: turn it off in the UI (step 4 below). On the
  metered links the metadata calls are small.
- **Remove**: `preferences.holyarrs.enable = false` (or drop the line) and deploy. The
  container, user and serve go; `/var/lib/holyarrs` stays (delete it by hand), the
  `:8448` serve is turned off by the unit's stop.

## User steps

1. Deploy (from hazel or butternut):

   ```bash
   just deploy butternut
   ```

   First start pulls the image (amd64, tens of MB). Check:
   `systemctl status docker-holyarrs holyarrs-tailscale-serve`.
2. Open https://butternut.tail1a9f7c.ts.net:8448 from a tailnet device and run the
   first-run wizard: language, owner account (or sign in with Jellyfin), **Parts →
   "Import from my apps"**, **Folders**: `/srv/media/library/movies` and
   `/srv/media/library/shows`, Sources and Downloads: **Skip for now** (the import brings
   them).
3. Settings → Import from other apps → Add an app, then **Test** each:
   - Sonarr `http://127.0.0.1:8989`, Radarr `http://127.0.0.1:7878` (also Prowlarr
     `:9696`, Bazarr `:6767`, Seerr `:5055` if you want them). API keys on butternut:

     ```bash
     doas cat /var/lib/nixarr/secrets/sonarr.api-key
     doas cat /var/lib/nixarr/secrets/radarr.api-key
     ```

   The import is read-only: Sonarr/Radarr are not changed.
4. Settings → This app → turn off **Count this install**.
5. Back up the master key: Settings → Backups → **Download key kit** (or copy
   `/var/lib/holyarrs/holyarrs.key`, `doas cat` it into the vault). Backups never
   include this key and are unreadable without it.

## Only one stack grabs during the trial

Both stacks hand downloads to the same Transmission and write into the same library.
If both monitor the same titles they both search, grab and import, doubling downloads
on a metered link. For the trial **HolyArrs grabs, Nixarr only watches**:

- In Sonarr and Radarr, set every series/movie to **unmonitored** (Series/Movies →
  Mass Editor → select all → Monitored: off) and turn off **RSS sync** (Settings →
  Indexers → RSS Sync Interval `0`).
- Keep **Seerr** off the requests path: requests go to HolyArrs' own requests page;
  don't approve in Seerr (or set its Sonarr/Radarr servers to not search on add).
- To go back: re-monitor in Sonarr/Radarr, disable HolyArrs (`enable = false`).

Alternatively, keep Nixarr grabbing and use HolyArrs only to browse: then don't link
any downloader in HolyArrs. Don't run both with downloaders and monitoring on.

## Verified vs. untested

- Verified: eval of butternut/hazel (`just check`), the generated `docker run` line,
  tag 1.3.32 is the newest `1.x` tag and the index digest (registry API), serve port not
  clashing (`checks.tailscale-serve-ports`).
- Untested (not run on butternut): `HOLYARRS_ADDR=127.0.0.1:6262` (docs only show
  `host:port` with `0.0.0.0`), whether `HOLYARRS_ALLOWED_HOSTS` needs anything more for
  tailscale serve's Host header, the health check command, the import itself.
