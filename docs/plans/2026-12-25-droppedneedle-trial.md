# DroppedNeedle trial (butternut)

Status: built 2026-12-25 (`features/droppedneedle.nix`, `packages/droppedneedle.nix`),
not deployed yet. The user asked for a Spotify-like app where searching and playing
music happen in one place; MusicSeerr was picked, and turned out to be DroppedNeedle v3.

## What it is

DroppedNeedle 3.5.0 (AGPL, Rust; MusicSeerr up to v2): search the MusicBrainz catalogue,
request an album or a single track, play it in the browser or in any Subsonic/Jellyfin
app (Finamp, Symfonium, Feishin). v3 dropped Lidarr: it downloads only through slskd
(Soulseek), Usenet (SABnzbd/NZBGet) or Deemix. Decision (user, 2026-12-25): DroppedNeedle
+ slskd, next to Lidarr, on the same library.

| Piece | Port | Reachable from | Unit |
|---|---|---|---|
| DroppedNeedle | 8688 | loopback | `droppedneedle` |
| DroppedNeedle, HTTPS | 8449 | tailnet (`tailscale serve`) | `droppedneedle-tailscale-serve` |
| slskd | 5030 | loopback (in the `wg` namespace with the VPN) | `slskd`, `slskd-credentials` |
| Soulseek peers | 50300 | outgoing only, no port opened | `slskd` |

- **Package:** the upstream release binaries + web UI (checksums match upstream's
  `SHA256SUMS`), `autoPatchelfHook` (they need only glibc + libgcc). The server copies its
  web UI into the cache keeping the source modes, so the unit stages a writable copy in
  `/run/droppedneedle/static` first (a store path fails with "cannot prepare the web UI").
- **Files:** library `/srv/media/library/music` (Lidarr's root folder, Jellyfin's Music);
  slskd downloads to `/srv/media/slskd/{incomplete,complete}` on the same filesystem, so
  imports are moves. Everything group `media`, umask 002. State in `/var/lib/droppedneedle`.
- **Soulseek shares:** Soulseek bans clients that share nothing, so slskd shares the music
  library (aliased `Music`, `preferences.droppedneedle.shares`). Uploads: 1 slot, 10 KiB/s
  (≤ 0.8 GB/day; the quota counts GB). Without the VPN secret slskd runs unconfined: the
  home IP is visible to peers, as with Transmission today.
- **One app grabs an album:** request each album in Lidarr *or* DroppedNeedle, not both,
  or it downloads twice.

## User actions

1. Soulseek account (any new name + password registers on first login; no `'` in them):

   ```fish
   cd ~/nixconf; sops secrets/butternut/media.yaml
   # add: soulseek_username: <name>
   #      soulseek_password: <password>
   ```

2. Deploy: `just deploy butternut`.
3. Open `https://butternut.<tailnet>:8449`, create the admin account.
4. Settings > Library: add `/srv/media/library/music`, then Scan for changes.
5. Settings > Sources: slskd, URL `http://127.0.0.1:5030` (with the VPN:
   `http://192.168.15.1:5030`), API key from `cat /var/lib/droppedneedle/slskd.api-key`
   (group media), Test, Save.
6. Optional: Settings > media servers: Jellyfin at `http://127.0.0.1:8096`.

## Later

- Declarative first run (admin, library, slskd source) through its `/api/v3`, like
  `media_setup.py`, if the trial sticks.
- Remove: `preferences.droppedneedle.enable = false` (state stays).
