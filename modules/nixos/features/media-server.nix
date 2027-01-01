{
  inputs,
  self,
  ...
}: {
  # Home media server: Jellyfin + the arr stack (Sonarr, Radarr, Lidarr,
  # Prowlarr, Bazarr, Seerr) and Transmission, through Nixarr (github:rasmus-kirk/nixarr).
  # Design, ports, quota policy and user steps:
  # docs/plans/2026-12-11-media-server-design.md.
  #
  #   piece         port   reachable from
  #   Jellyfin      8096   loopback, tailnet, trusted LANs (TV app; + UDP 7359 discovery)
  #                        and https://<host>.<tailnet>:<tailscaleServe.jellyfin>
  #   Seerr         5055   loopback, tailnet; https://<host>.<tailnet>:<tailscaleServe.seerr>
  #   Sonarr        8989   loopback, tailnet (tailscale0 is a trusted interface)
  #   Radarr        7878   ”
  #   Lidarr        8686   ” (music: no Seerr, request albums in its UI)
  #   Prowlarr      9696   ”
  #   Bazarr        6767   ”
  #   Transmission  9091   ” (rpc-whitelist: loopback, tailnet)
  #
  # Nothing else is opened: the arr ports are not in any firewall list, so a
  # LAN (even a trusted one) can't reach them. Never Funnel, with one opt-in
  # exception: Jellyfin alone (`funnel.enable`, off by default) for a friend
  # without Tailscale, behind the hardening below. Seerr, the arrs and
  # Transmission stay tailnet-only even then.
  #
  # Funnel (opt-in experiment, docs/plans/2026-12-11-media-server-design.md
  # "Public Jellyfin"): `media-server-funnel` runs `media-setup
  # jellyfin-public` first (Jellyfin trusts tailscaled's X-Forwarded-For so
  # internet clients count as remote, remote bitrate cap, admins local-only,
  # a hidden guest user limited to Movies/Shows) and opens
  # `tailscale funnel --https=<funnel.port>` only when every step succeeded;
  # otherwise, and whenever the option is off, it closes the Funnel ports
  # that point at Jellyfin. Never fails a deploy; hourly re-check.
  #
  # Layout (Nixarr's, hardlink-friendly): <mediaDir>/torrents (Transmission),
  # <mediaDir>/library/{shows,movies,…} (Jellyfin), one filesystem so imports
  # are hardlinks, not copies. Service state lives in `stateDir`, apart from
  # the media, so the media can move to another disk on its own.
  #
  # VPN (optional-secret pattern, like wifi-home's orchard): when
  # secrets/<hostname>/media-vpn.yaml (key `wg_conf`: a whole wg-quick
  # client .conf) exists and is git-added, Transmission runs confined in
  # VPN-Confinement's `wg` network namespace: no route out but the tunnel, so
  # nothing leaks when the tunnel is down. Without it Transmission runs
  # unconfined (home IP visible to the swarm) and eval warns. Adding the
  # secret and redeploying is the whole switch-over.
  #
  # Quota policy (both homes are metered; the quota counts GB, not speed),
  # with or without the VPN: small files, not slow downloads. Size caps
  # (`sizeCap`, ~4 GB a film, ~1.5 GB an episode) through Recyclarr's
  # size overrides (Radarr: quality definitions; Sonarr 5: on the quality
  # profile, checked after every sync), x265 1080p preferred, 720p fallback, no
  # upgrades (each one is a second download), every title on the Recyclarr
  # profiles (media-quality-profiles). Download speed uncapped by default;
  # upload ~zero, seeding stops on completion (ratio 0), public trackers only
  # (no cross-seed), and `media-space-guard` stops Transmission while the
  # media filesystem has less than `minFreeGiB` free (the disk is shared with
  # nix builds and the binary cache).
  #
  # Every service is its own systemd unit (jellyfin, sonarr, radarr, lidarr,
  # prowlarr, bazarr, seerr, transmission), so data-usage counts each by its cgroup.
  #
  # First-run setup is declarative (media-server/media_setup.py, idempotent,
  # adopts whatever was set up by hand, never deletes or duplicates):
  #   media-server-setup  Sonarr/Radarr/Lidarr root folders; Jellyfin's
  #                       Nixarr API key and the Movies/Shows/Music libraries.
  #   media-seerr-setup   Seerr: Jellyfin sign-in, libraries, external URL,
  #                       Radarr/Sonarr default servers. Never fails; retried
  #                       daily (media-seerr-setup.timer).
  #   recyclarr           TRaSH 1080p profiles + quality definitions, daily,
  #                       with our size caps / x265 / no-upgrade overrides;
  #                       then `media-setup sizes` checks the caps are what
  #                       Radarr/Sonarr hold (fails the unit otherwise).
  #   media-quality-profiles  after every Recyclarr sync (and boot): titles,
  #                       import lists and Seerr servers onto the Recyclarr
  #                       profiles, artists onto Lidarr's lossy "Standard"
  #                       (upgrades off); unused built-in profiles deleted.
  #   media-settings      what used to be clicked in the web UIs: Sonarr/
  #                       Radarr/Lidarr/Prowlarr Forms login + AllowedHosts,
  #                       Import Extra Files (subtitles), Jellyfin
  #                       notifications in Sonarr/Radarr/Lidarr, Lidarr's
  #                       Transmission client (Nixarr has no sync for it); Bazarr's Sonarr/Radarr connection,
  #                       "Arabic + English" profile (default, applied to
  #                       titles without one), providers, login; Jellyfin
  #                       real-time monitoring, subtitle/metadata languages.
  #                       Never fails; retried daily (media-settings.timer).
  #                       Phone pushes on ntfy topic `ntfyTopic` (Sonarr/
  #                       Radarr: imported/upgraded, health errors, manual
  #                       import needed; Seerr: request failed).
  #   prowlarr-sync-config  Nixarr's: Sonarr/Radarr/Lidarr apps + `indexers`
  #                       (Knaben, YTS, The Pirate Bay); made non-fatal
  #                       here, retried daily.
  # Secrets come from sops (optional-secret pattern, per key):
  # secrets/<hostname>/media.yaml, keys jellyfin_admin_password (Jellyfin and
  # Seerr sign-in), media_ui_password (Sonarr/Radarr/Lidarr/Prowlarr/Bazarr web
  # login), opensubtitles_username + opensubtitles_password, subdl_api_key
  # (Bazarr providers). A missing key skips its step; eval warns.
  flake.nixosModules.media-server = {
    config,
    lib,
    pkgs,
    ...
  }: let
    cfg = config.preferences.media-server;
    user = config.preferences.user.name;
    hostName = config.networking.hostName;
    tailnetName = (self.hosts.${hostName} or {}).tailnetName or hostName;

    vpnFile = ../../../secrets + "/${hostName}/media-vpn.yaml";
    vpnOn = cfg.torrent.enable && builtins.pathExists vpnFile;

    mediaFile = ../../../secrets + "/${hostName}/media.yaml";
    jellyfinAdminOn = builtins.pathExists mediaFile;
    jellyfinAdmin = "jellyfin";
    # sops leaves the YAML keys in clear text: each optional key is detected
    # at eval, so a missing one skips its step instead of failing activation.
    mediaKeys = lib.optionalString jellyfinAdminOn ("\n" + builtins.readFile mediaFile);
    hasMediaKey = key: lib.hasInfix "\n${key}:" mediaKeys;
    uiPasswordOn = hasMediaKey "media_ui_password";
    opensubtitlesOn = hasMediaKey "opensubtitles_username" && hasMediaKey "opensubtitles_password";
    subdlOn = hasMediaKey "subdl_api_key";
    guestPasswordOn = hasMediaKey "jellyfin_guest_password";
    funnelOn = cfg.funnel.enable && config.services.tailscale.enable;
    mediaSecret = key:
      lib.mkIf (hasMediaKey key) {
        sopsFile = mediaFile;
        inherit key;
        mode = "0400";
      };
    secretPath = name: config.sops.secrets.${name}.path;

    # Web UIs: each app's login is its own name; AllowedHosts (required by
    # Sonarr 5 / Prowlarr 3 unless auth is "Enabled") = every name the
    # host is reached by.
    registry = self.hosts.${hostName} or {};
    allowedHosts = lib.unique (
      ["localhost" "127.0.0.1" hostName tailnetName]
      ++ lib.optional ((registry.ts4 or null) != null) registry.ts4
      ++ ["${tailnetName}.${self.tailnet.domain}"]
    );
    # Phone pushes: the fleet's ntfy server (registry service named "ntfy",
    # as agent-common finds it), loopback when it runs here. Tailnet only,
    # so the topic isn't a secret.
    ntfyHits = lib.concatMap (n:
      map (s: {inherit n s;})
      (lib.filter (s: s.name == "ntfy") (self.hosts.${n}.services or [])))
    (lib.attrNames self.hosts);
    ntfyHit = lib.findFirst (h: h.n == hostName) (lib.findFirst (_: true) null ntfyHits) ntfyHits;
    ntfyPublicBase = h: "${h.s.scheme or "http"}://${self.hosts.${h.n}.tailnetName or h.n}.${self.tailnet.domain}:${toString h.s.port}";
    ntfyOn = cfg.ntfyTopic != null && ntfyHit != null;
    ntfy = {
      url =
        if ntfyHit.n == hostName
        then "http://127.0.0.1:${toString ntfyHit.s.port}"
        else ntfyPublicBase ntfyHit;
      topic = cfg.ntfyTopic;
    };

    # Subtitles: Bazarr profile (ISO 639-1), Jellyfin preferences (639-2).
    subtitleProfile = "Arabic + English";
    subtitleLanguages = ["ar" "en"];
    jellyfinSubtitleLanguages = ["ara" "eng"];

    # Recyclarr's guide-backed TRaSH profiles (the names they create).
    radarrProfile = "HD Bluray + WEB";
    sonarrProfile = "WEB-1080p";
    # Lidarr's built-in lossy profile (MP3/AAC, ~100 MB an album; Lossless
    # is 3-5x that). Lidarr has no Recyclarr: media-quality-profiles turns
    # its upgrades off.
    lidarrProfile = "Standard";

    jellyfinPort = config.nixarr.jellyfin.port;
    seerrPort = config.nixarr.seerr.port;

    serveUrl = port: "https://${tailnetName}.${self.tailnet.domain}" + lib.optionalString (port != 443) ":${toString port}";

    # What Jellyfin counts as local once it trusts tailscaled's
    # X-Forwarded-For: its own default (loopback + RFC 1918) plus the tailnet
    # (100.64.0.0/10, fd7a:115c:a1e0::/48), so tailnet clients through
    # `tailscale serve` stay local and only Funnel clients are remote.
    jellyfinLanSubnets = ["127.0.0.0/8" "10.0.0.0/8" "172.16.0.0/12" "192.168.0.0/16" "100.64.0.0/10" "fd7a:115c:a1e0::/48"];

    secretsDir = "${cfg.stateDir}/secrets";
    libraries = {
      movies = "${cfg.mediaDir}/library/movies";
      shows = "${cfg.mediaDir}/library/shows";
      music = "${cfg.mediaDir}/library/music";
      # Family videos, filled by hand (no *arr, no Seerr, no metadata lookup).
      home = "${cfg.mediaDir}/library/home";
      # Filmed concerts (BBC Proms, Karajan's Unitel/DG films, …): a movies
      # library of its own, so it is its own row in the apps. Radarr files
      # there when it's picked as the root folder; files dropped in by hand
      # are named "Title (Year)" for TMDb's match.
      concerts = "${cfg.mediaDir}/library/concerts";
    };
    arrPort = name: config.nixarr.${name}.port;

    # Size caps. Radarr/Sonarr store sizes per minute of runtime (MB/min), so
    # a cap in GB is pinned to a reference runtime: 2 h for a film, 45 min for
    # an episode. Longer titles get proportionally more (a 3 h film ≈ 6 GB at
    # the default cap), shorter ones less. Rounded down to 0.1 MB/min.
    perMinute = gb: minutes: builtins.floor (gb * 1024.0 * 10 / minutes) / 10.0;
    movieMax = perMinute cfg.sizeCap.movieGB 120;
    episodeMax = perMinute cfg.sizeCap.episodeGB 45;
    # Profile qualities: 1080p first, 720p as fallback; Bluray and WEB of a
    # resolution grouped, so custom-format scores (x265, release tiers) pick
    # between them, not the source. Unlisted qualities (Remux, 2160p, SD,
    # BR-DISK, HDTV except below) are disabled by Recyclarr. `extra1080`
    # joins the 1080p group.
    profileQualities = extra1080: [
      {
        name = "1080p";
        qualities = ["Bluray-1080p" "WEBDL-1080p" "WEBRip-1080p"] ++ extra1080;
      }
      {
        name = "720p";
        qualities = ["Bluray-720p" "WEBDL-720p" "WEBRip-720p"];
      }
    ];
    movieQualities = profileQualities [];
    # Sonarr parses some small x265 encodes (MeGusta's "1080p HEVC x265") as
    # HDTV-1080p: allowed, under the same cap.
    episodeQualities = profileQualities ["HDTV-1080p"];

    # One cap for every allowed quality; "preferred" (what Radarr/Sonarr rank
    # best) at 60 % of it, so smaller wins among equals; the floor (8 MB/min
    # at 1080p, 4 at 720p) keeps junk out (TRaSH's own minimums, e.g. 50.8
    # MB/min for Bluray-1080p, sit above the cap and would block every Bluray
    # encode).
    sizes = max: qualities:
      map (name: {
        inherit name max;
        min =
          if lib.hasSuffix "1080p" name
          then 8
          else 4;
        preferred = builtins.floor (max * 6) / 10.0;
      }) (lib.concatMap (g: g.qualities) qualities);
    movieSizes = sizes movieMax movieQualities;
    episodeSizes = sizes episodeMax episodeQualities;

    # TRaSH's HD profiles score x265 (HD) -10000 through the "[Optional]
    # Golden Rule HD" CF group: skip that group and score x265 (HD) up instead
    # (above the release-group tiers, ~1600–1800), so a small HEVC encode wins
    # within a resolution. Jellyfin transcodes HEVC on the GPU if needed.
    x265Score = 2000;
    # TRaSH's "LQ" release-group CF lists YTS/YIFY, worldmkv, MeGusta … and
    # scores it -10000, which rejects exactly the small (~0.7–2.5 GB) 1080p
    # encodes the quota wants. Neutral instead: LQ groups are still outranked
    # by every scored release tier, and "LQ (Release Title)" (upscales, cams
    # …) keeps its -10000.
    recyclarrProfile = qualities: trashId: x265TrashId: lqTrashId: goldenRuleGroup: {
      profile = {
        trash_id = trashId;
        reset_unmatched_scores.enabled = true;
        # No upgrades: every upgrade is another full download.
        upgrade = {
          allowed = false;
          until_quality = "1080p";
        };
        inherit qualities;
      };
      custom_formats = [
        {
          trash_ids = [x265TrashId]; # x265 (HD)
          assign_scores_to = [
            {
              trash_id = trashId;
              score = x265Score;
            }
          ];
        }
        {
          trash_ids = [lqTrashId]; # LQ
          assign_scores_to = [
            {
              trash_id = trashId;
              score = 0;
            }
          ];
        }
      ];
      custom_format_groups.skip = [goldenRuleGroup]; # [Optional] Golden Rule HD
    };
    radarrRecyclarr = recyclarrProfile movieQualities "d1d67249d3890e49bc12e275d989a7e9" "dc98083864ea246d05a42df0d05f81cc" "90a6f9a284dff5103f6346090e6280c8" "f8bf8eab4617f12dfdbd16303d8da245";
    sonarrRecyclarr = recyclarrProfile episodeQualities "72dae194fc92bf828f32cde7744e51a1" "47435ece6b99a0b477caf360e79ba0bb" "9c11cd3f07101cdba90a2d81cf0e56b4" "158188097a58d7687dee647e04af0da3";

    setupScript = pkgs.writers.writePython3Bin "media-setup" {
      flakeIgnore = ["E501"];
    } (builtins.readFile ./media-server/media_setup.py);

    jellyfinSetup = lib.optionalAttrs jellyfinAdminOn {
      jellyfin = {
        url = "http://127.0.0.1:${toString jellyfinPort}";
        admin_username = jellyfinAdmin;
        admin_password_file = config.sops.secrets.jellyfin-admin-password.path;
        api_key_file = config.nixarr.jellyfin.api.apiKeyFile;
        libraries =
          [
            {
              name = "Movies";
              collection_type = "movies";
              path = libraries.movies;
            }
            {
              name = "Shows";
              collection_type = "tvshows";
              path = libraries.shows;
            }
            {
              name = "Music";
              collection_type = "music";
              path = libraries.music;
            }
            {
              name = "Home Videos";
              collection_type = "homevideos";
              path = libraries.home;
            }
            {
              name = "Concerts";
              collection_type = "movies";
              path = libraries.concerts;
            }
          ]
          # Pinchflat's downloads (media-server-youtube.nix).
          ++ lib.optional cfg.youtube.enable {
            name = "YouTube Concerts";
            collection_type = "homevideos";
            path = cfg.youtube.library;
          };
      };
    };

    # Only with Funnel on, so the JSON (and every unit restarted by it) is
    # unchanged while it's off.
    publicSetup = lib.optionalAttrs (funnelOn && jellyfinAdminOn) {
      jellyfin_public = {
        url = "http://127.0.0.1:${toString jellyfinPort}";
        api_key_file = config.nixarr.jellyfin.api.apiKeyFile;
        known_proxies = ["127.0.0.1"];
        lan_subnets = jellyfinLanSubnets;
        remote_bitrate = builtins.floor (cfg.funnel.remoteBitrateMbps * 1000000);
        guest_username = cfg.funnel.guestUser;
        guest_password_file =
          if guestPasswordOn
          then secretPath "media-jellyfin-guest-password"
          else null;
        guest_applied_file = "${secretsDir}/jellyfin-guest-password.applied";
        library_paths = [libraries.movies libraries.shows];
        login_attempts = 5;
        max_sessions = 2;
      };
    };

    setupConfig = pkgs.writers.writeJSON "media-setup.json" (jellyfinSetup
      // publicSetup
      // {
        arr = {
          sonarr = {
            url = "http://127.0.0.1:${toString (arrPort "sonarr")}";
            api_key_file = "${secretsDir}/sonarr.api-key";
            root_folder = libraries.shows;
            profile = sonarrProfile;
          };
          radarr = {
            url = "http://127.0.0.1:${toString (arrPort "radarr")}";
            api_key_file = "${secretsDir}/radarr.api-key";
            root_folder = libraries.movies;
            # Second root folder: pick it when adding a concert film.
            extra_root_folders = [libraries.concerts];
            profile = radarrProfile;
          };
          lidarr = {
            url = "http://127.0.0.1:${toString (arrPort "lidarr")}";
            api = "/api/v1";
            api_key_file = "${secretsDir}/lidarr.api-key";
            root_folder = libraries.music;
            profile = lidarrProfile;
            metadata_profile = "Standard";
            no_upgrades = true;
          };
        };
        seerr = {
          url = "http://127.0.0.1:${toString seerrPort}";
          api_key_file = "${secretsDir}/seerr.api-key";
          external_url = serveUrl cfg.tailscaleServe.jellyfin;
          jellyfin_host = "127.0.0.1";
          jellyfin_port = jellyfinPort;
          libraries = [{name = "Movies";} {name = "Shows";}];
          ntfy =
            if ntfyOn
            then ntfy
            else null;
          radarr = {
            hostname = "127.0.0.1";
            port = arrPort "radarr";
            api_key_file = "${secretsDir}/radarr.api-key";
            root_folder = libraries.movies;
            profile = radarrProfile;
          };
          sonarr = {
            hostname = "127.0.0.1";
            port = arrPort "sonarr";
            api_key_file = "${secretsDir}/sonarr.api-key";
            root_folder = libraries.shows;
            profile = sonarrProfile;
          };
        };
        settings =
          {
            auth = {
              allowed_hosts = allowedHosts;
              password_file =
                if uiPasswordOn
                then secretPath "media-ui-password"
                else null;
              apps = lib.genAttrs ["sonarr" "radarr" "lidarr" "prowlarr"] (name: {
                url = "http://127.0.0.1:${toString (arrPort name)}";
                api =
                  if lib.elem name ["prowlarr" "lidarr"]
                  then "/api/v1"
                  else "/api/v3";
                api_key_file = "${secretsDir}/${name}.api-key";
                username = name;
              });
            };
            extra_file_extensions = "srt,ass,ssa,sub,idx";
            # Transmission where Nixarr has no sync for it: Lidarr's grabs,
            # and Prowlarr's search page (its grab button). Same client as
            # Nixarr sets in Sonarr/Radarr (localhost: Nixarr proxies the
            # RPC port out of the VPN namespace), each into its own folder
            # (see the Sonarr/Radarr note below). Both refuse a category next
            # to a directory (HTTP 400), hence the empty ones.
            download_clients = lib.optionalAttrs cfg.torrent.enable (let
              transmission = {
                host = "localhost";
                port = config.nixarr.transmission.uiPort;
                useSsl = false;
              };
              client = name: fields: {
                url = "http://127.0.0.1:${toString (arrPort name)}";
                api = "/api/v1";
                api_key_file = "${secretsDir}/${name}.api-key";
                implementation = "Transmission";
                fields = transmission // fields;
              };
            in {
              lidarr = client "lidarr" {
                musicDirectory = "${cfg.mediaDir}/torrents/lidarr";
                musicCategory = "";
              };
              prowlarr = client "prowlarr" {
                directory = "${cfg.mediaDir}/torrents/prowlarr";
                category = "";
              };
            });
            ntfy =
              if ntfyOn
              then ntfy // {click_url = serveUrl cfg.tailscaleServe.jellyfin;}
              else null;
            bazarr = {
              url = "http://127.0.0.1:${toString (arrPort "bazarr")}";
              api_key_file = "${secretsDir}/bazarr.api-key";
              sonarr = {
                ip = "127.0.0.1";
                port = arrPort "sonarr";
                api_key_file = "${secretsDir}/sonarr.api-key";
              };
              radarr = {
                ip = "127.0.0.1";
                port = arrPort "radarr";
                api_key_file = "${secretsDir}/radarr.api-key";
              };
              profile = subtitleProfile;
              languages = subtitleLanguages;
              # Embedded Subtitles, YIFY Subtitles (real Arabic for YTS
              # releases) and Subtitlecat (no machine translations) need no
              # account; the others only with their sops keys.
              providers =
                ["embeddedsubtitles" "yifysubtitles" "subtitlecat"]
                ++ lib.optional opensubtitlesOn "opensubtitlescom"
                ++ lib.optional subdlOn "subdl";
              credential_files =
                lib.optionalAttrs opensubtitlesOn {
                  "opensubtitlescom-username" = secretPath "media-opensubtitles-username";
                  "opensubtitlescom-password" = secretPath "media-opensubtitles-password";
                }
                // lib.optionalAttrs subdlOn {
                  "subdl-api_key" = secretPath "media-subdl-api-key";
                };
              username = "bazarr";
              password_file =
                if uiPasswordOn
                then secretPath "media-ui-password"
                else null;
            };
          }
          # Jellyfin's API key exists only with the admin password.
          // lib.optionalAttrs jellyfinAdminOn {
            jellyfin_notify = {
              host = "127.0.0.1";
              port = jellyfinPort;
              api_key_file = config.nixarr.jellyfin.api.apiKeyFile;
            };
            jellyfin = {
              url = "http://127.0.0.1:${toString jellyfinPort}";
              api_key_file = config.nixarr.jellyfin.api.apiKeyFile;
              library_paths = [libraries.movies libraries.shows libraries.concerts] ++ lib.optional cfg.youtube.enable cfg.youtube.library;
              subtitle_languages = jellyfinSubtitleLanguages;
              metadata_language = "en";
              metadata_country = "US";
            };
          };
      });

    # Prowlarr's grabs (download_clients) into the libraries.
    # What `media-setup sizes` expects Radarr/Sonarr to hold once Recyclarr
    # ran: the same lists Recyclarr gets, read with the API keys from
    # Recyclarr's own environment.
    sizesConfig = pkgs.writers.writeJSON "media-sizes.json" {
      sizes = {
        radarr = {
          url = "http://127.0.0.1:${toString (arrPort "radarr")}";
          api_key_env = "RADARR_API_KEY";
          qualities = movieSizes;
        };
        sonarr = {
          url = "http://127.0.0.1:${toString (arrPort "sonarr")}";
          api_key_env = "SONARR_API_KEY";
          profile = sonarrProfile;
          profile_api = "/api/v5";
          qualities = episodeSizes;
        };
      };
    };

    prowlarrImportConfig = pkgs.writers.writeJSON "media-prowlarr-import.json" {
      prowlarr_import = {
        src = "${cfg.mediaDir}/torrents/prowlarr";
        music = libraries.music;
        video = libraries.concerts;
        done_file = "/var/lib/media-prowlarr-import/done";
      };
    };

    apiUnits = ["sonarr-api.service" "radarr-api.service" "lidarr-api.service"] ++ lib.optional jellyfinAdminOn "jellyfin-api.service";

    spaceGuard = pkgs.writeShellApplication {
      name = "media-space-guard";
      runtimeInputs = [pkgs.coreutils pkgs.systemd pkgs.util-linux];
      text = ''
        flag=/run/media-space-guard.stopped
        avail=$(df --output=avail -BG ${lib.escapeShellArg cfg.mediaDir} | tail -n1 | tr -dc 0-9)
        if [ "$avail" -lt ${toString cfg.minFreeGiB} ]; then
          if systemctl is-active -q transmission.service; then
            logger -t media-space-guard "''${avail} GiB free on ${cfg.mediaDir} (< ${toString cfg.minFreeGiB}): stopping transmission"
            touch "$flag"
            systemctl stop transmission.service
          fi
        elif [ -e "$flag" ] && [ "$avail" -ge ${toString (cfg.minFreeGiB + 10)} ]; then
          # Only restart what the guard stopped (a manual stop stays stopped).
          logger -t media-space-guard "''${avail} GiB free on ${cfg.mediaDir}: starting transmission again"
          rm -f "$flag"
          systemctl start transmission.service
        fi
      '';
    };
  in {
    imports = [inputs.nixarr.nixosModules.default];

    options.preferences.media-server = {
      mediaDir = lib.mkOption {
        type = lib.types.str;
        default = "/srv/media";
        description = ''
          Media root (Nixarr's mediaDir): torrents/ and library/ on one
          filesystem (hardlinks). Its parents must be root-owned. Point it at
          an external drive's mount to move the library.
        '';
      };
      stateDir = lib.mkOption {
        type = lib.types.str;
        default = "/var/lib/nixarr";
        description = "Service state (databases, Jellyfin metadata), kept apart from the media.";
      };
      minFreeGiB = lib.mkOption {
        type = lib.types.ints.positive;
        default = 150;
        description = ''
          Free space (GiB) to keep on the media filesystem: below it
          `media-space-guard` stops Transmission, 10 GiB above it restarts it.
        '';
      };
      sizeCap = {
        movieGB = lib.mkOption {
          type = lib.types.numbers.positive;
          default = 4;
          description = ''
            Largest film Radarr grabs, GB, for a 2 h film (Radarr limits
            size per minute of runtime: a 3 h film may be 1.5× this).
            Applied to every 720p/1080p quality through Recyclarr.
          '';
        };
        episodeGB = lib.mkOption {
          type = lib.types.numbers.positive;
          default = 1.5;
          description = ''
            Largest episode Sonarr grabs, GB, for a 45 min episode (per
            minute of runtime, as for films; season packs are checked per
            episode).
          '';
        };
      };
      nvenc = lib.mkEnableOption "NVENC/NVDEC hardware transcoding in Jellyfin (NVIDIA hosts)";
      tailscaleServe = {
        jellyfin = lib.mkOption {
          type = lib.types.port;
          default = 8446;
          description = "HTTPS port `tailscale serve` publishes Jellyfin on.";
        };
        seerr = lib.mkOption {
          type = lib.types.port;
          default = 8447;
          description = "HTTPS port `tailscale serve` publishes Seerr on.";
        };
      };
      funnel = {
        enable = lib.mkOption {
          type = lib.types.bool;
          default = false;
          description = ''
            Publish Jellyfin (only Jellyfin) on the public internet through
            Tailscale Funnel, for a viewer without Tailscale. Opens only
            after the hardening step succeeds (guest user from the sops key
            jellyfin_guest_password, admins local-only, remote bitrate cap)
            and needs the `funnel` nodeAttr for this node in the tailnet
            policy. Off: any Funnel to Jellyfin is closed on the next deploy.
          '';
        };
        port = lib.mkOption {
          type = lib.types.enum [443 8443 10000];
          default = 10000;
          description = ''
            Public HTTPS port (Funnel allows only 443, 8443, 10000). 10000:
            on butternut 443 is T3's and 8443 OpenCode's `tailscale serve`.
          '';
        };
        guestUser = lib.mkOption {
          type = lib.types.str;
          default = "guest";
          description = "Jellyfin user for public viewers (not admin, Movies/Shows only, hidden from the login screen).";
        };
        remoteBitrateMbps = lib.mkOption {
          type = lib.types.numbers.positive;
          default = 4;
          description = ''
            Streaming cap for remote clients, Mbit/s (guest policy and
            server-wide): Jellyfin transcodes down to it. 4 Mbit/s ≈ 1.8 GB
            an hour of upload.
          '';
        };
      };
      ntfyTopic = lib.mkOption {
        type = lib.types.nullOr lib.types.str;
        default = "media";
        description = ''
          ntfy topic for phone pushes on the fleet's ntfy server (registry
          service "ntfy"): Sonarr/Radarr "imported/upgraded" (ready to
          watch), health errors and imports needing manual action; Seerr
          "request failed". Separate from the agents' topic. null: off.
        '';
      };
      indexers = lib.mkOption {
        type = lib.types.listOf (lib.types.attrsOf lib.types.anything);
        default = [
          {
            sort_name = "knaben";
            fields = {
              baseUrl = "https://knaben.org/";
              # Knaben's .torrent proxy for some sites (1337x) answers 501;
              # each failure puts Knaben in a back-off in Prowlarr and the
              # arr apps. Magnets skip that fetch.
              "torrentBaseSettings.preferMagnetUrl" = true;
            };
          }
          {
            sort_name = "yts";
            fields.baseUrl = "https://yts.pw/";
          }
          {
            sort_name = "pirate bay";
            fields.baseUrl = "https://thepiratebay.org/";
          }
          # Public-domain and freely licensed audio and film (old broadcasts,
          # 78s, concert films). Its .torrent lists archive.org as a web
          # seed, so it downloads with no peers; a bare magnet often stalls.
          {
            sort_name = "internet archive";
            fields.noMagnet = true;
          }
        ];
        description = ''
          Prowlarr indexers (Nixarr's `prowlarr.settings-sync.indexers`):
          `sort_name` picks the definition, the name defaults to the
          definition's ("Knaben", "YTS", "The Pirate Bay", "Internet Archive"), so indexers added
          by hand under that name are adopted, not duplicated. Schemas:
          `doas nixarr show-prowlarr-schemas indexer | jq '.[] | select(.sortName == "eztv")'`.
          EZTV is left out: every mirror is behind Cloudflare's challenge
          (needs FlareSolverr).
        '';
      };
      torrent = {
        enable = lib.mkOption {
          type = lib.types.bool;
          default = true;
          description = "Run Transmission (VPN-confined when the media-vpn secret exists).";
        };
        downloadLimit = lib.mkOption {
          type = lib.types.nullOr lib.types.ints.positive;
          default = null;
          example = 1024;
          description = ''
            Download speed cap, KB/s (1024 ≈ 8 Mbit/s), or null for none.
            The quota counts GB, not speed: `sizeCap` is what saves it.
          '';
        };
        uploadLimit = lib.mkOption {
          type = lib.types.ints.positive;
          default = 5;
          description = "Upload cap, KB/s: near zero (the swarm's tit-for-tat needs a trickle).";
        };
        peerPort = lib.mkOption {
          type = lib.types.port;
          default = 51413;
          description = ''
            Peer port inside the VPN namespace (only with the VPN). The VPN
            server may forward it to the client; without that Transmission
            still downloads over outgoing connections.
          '';
        };
      };
    };

    config = {
      warnings =
        lib.optional (cfg.torrent.enable && !vpnOn)
        "media-server: secrets/${hostName}/media-vpn.yaml (key wg_conf) is missing or not git-added; Transmission runs WITHOUT the VPN (home IP visible to the swarm). Add the secret and redeploy to confine it."
        ++ lib.optional (!jellyfinAdminOn)
        "media-server: secrets/${hostName}/media.yaml (key jellyfin_admin_password) is missing or not git-added; Jellyfin libraries and Seerr's Jellyfin sign-in are not set up declaratively."
        ++ lib.optional (!uiPasswordOn)
        "media-server: secrets/${hostName}/media.yaml has no media_ui_password; the Sonarr/Radarr/Lidarr/Prowlarr/Bazarr web logins are not set declaratively (AllowedHosts still is)."
        ++ lib.optional (cfg.funnel.enable && !(jellyfinAdminOn && guestPasswordOn))
        "media-server: funnel.enable is set but secrets/${hostName}/media.yaml lacks jellyfin_admin_password or jellyfin_guest_password; Funnel stays closed."
        ++ lib.optional (cfg.funnel.enable && !config.services.tailscale.enable)
        "media-server: funnel.enable needs services.tailscale; nothing is published.";

      sops.secrets.jellyfin-admin-password = lib.mkIf jellyfinAdminOn {
        sopsFile = mediaFile;
        key = "jellyfin_admin_password";
        mode = "0400";
      };

      sops.secrets.media-ui-password = mediaSecret "media_ui_password";
      sops.secrets.media-opensubtitles-username = mediaSecret "opensubtitles_username";
      sops.secrets.media-opensubtitles-password = mediaSecret "opensubtitles_password";
      sops.secrets.media-subdl-api-key = mediaSecret "subdl_api_key";
      sops.secrets.media-jellyfin-guest-password = mediaSecret "jellyfin_guest_password";

      sops.secrets.media-vpn-wg-conf = lib.mkIf vpnOn {
        sopsFile = vpnFile;
        key = "wg_conf";
        mode = "0400";
      };

      nixarr = {
        enable = true;
        inherit (cfg) mediaDir stateDir;
        mediaUsers = [user];

        vpn = lib.mkIf vpnOn {
          enable = true;
          wgConf = config.sops.secrets.media-vpn-wg-conf.path;
        };

        jellyfin = {
          enable = true;
          # Nixarr's jellyfin-api unit: on a fresh install it creates the
          # admin user with the sops password and completes the wizard; when
          # the wizard is already done it only logs in (never changes the
          # password). The API key is media-server-setup's job: Nixarr's own
          # helper adds a duplicate key on every run once its file matches.
          api = lib.mkIf jellyfinAdminOn {
            enable = true;
            adminUsername = jellyfinAdmin;
            adminPasswordFile = config.sops.secrets.jellyfin-admin-password.path;
            # Must stay true: with it false, Nixarr's generated script has
            # three blank lines in a row and its flake8 check (E303) fails
            # the build. Harmless: the sops file exists and isn't empty, so
            # ensure_admin_password_file() writes nothing.
            autoCreateAdminPasswordFile = true;
            # Off: nixarr-py's admin login calls
            # UserApi.authenticate_user_by_name, which the jellyfin client in
            # this nixpkgs lacks (AttributeError, unit fails). The wizard is
            # done on butternut; media_setup.py signs in on its own.
            autoCreateAdminUserAndCompleteWizard = false;
            autoCreateApiKeyAndFile = false;
          };
        };
        seerr.enable = true;

        # TRaSH 1080p: guide-backed profiles (custom formats and scores come
        # with them) + quality definitions, synced daily, with the quota
        # overrides above (size caps, 720p fallback, x265, no upgrades).
        # Recyclarr rewrites these on every sync, so the overrides live here,
        # not in the arr UIs.
        recyclarr = {
          enable = true;
          configuration = {
            radarr.movies = {
              base_url = "http://127.0.0.1:${toString (arrPort "radarr")}";
              api_key = "!env_var RADARR_API_KEY";
              quality_definition = {
                type = "movie";
                qualities = movieSizes;
              };
              quality_profiles = [radarrRecyclarr.profile]; # HD Bluray + WEB
              inherit (radarrRecyclarr) custom_formats custom_format_groups;
            };
            sonarr.series = {
              base_url = "http://127.0.0.1:${toString (arrPort "sonarr")}";
              api_key = "!env_var SONARR_API_KEY";
              # Sonarr 5 keeps sizes on each quality profile, and Recyclarr
              # then prefers the TRaSH profile's own size reference over an
              # instance-wide `quality_definition`, silently: the caps sit
              # on the profile itself.
              quality_profiles = [
                (sonarrRecyclarr.profile
                  // {
                    quality_definition = {
                      type = "series";
                      qualities = episodeSizes;
                    };
                  })
              ]; # WEB-1080p
              inherit (sonarrRecyclarr) custom_formats custom_format_groups;
            };
          };
        };

        # Downloads land in Nixarr's per-app folders (torrents/{sonarr,radarr},
        # 0775 group media), not the torrents root (0755 transmission): when a
        # torrent has stopped seeding the arr *moves* the file out, and that
        # needs write access to the folder it sits in.
        sonarr = {
          enable = true;
          settings-sync.transmission = {
            enable = cfg.torrent.enable;
            config.fields.tvDirectory = "${cfg.mediaDir}/torrents/sonarr";
          };
        };
        radarr = {
          enable = true;
          settings-sync.transmission = {
            enable = cfg.torrent.enable;
            config.fields.movieDirectory = "${cfg.mediaDir}/torrents/radarr";
          };
        };
        # Music: Lidarr, its library at <mediaDir>/library/music (Jellyfin's
        # Music). Transmission, root folder, login: media_setup.py.
        lidarr.enable = true;
        # Registers Sonarr, Radarr and Lidarr as Prowlarr apps (indexers
        # sync to each by category: YTS only to Radarr) and the indexers.
        prowlarr = {
          enable = true;
          settings-sync = {
            enable-nixarr-apps = true;
            inherit (cfg) indexers;
          };
        };
        # Nixarr's Bazarr settings-sync posts JSON, Bazarr's settings API
        # reads form data: it "succeeds" without changing anything.
        # media-settings connects Bazarr to Sonarr/Radarr instead.
        bazarr.enable = true;

        transmission = {
          inherit (cfg.torrent) enable;
          vpn.enable = vpnOn;
          # Only inside the VPN namespace; unconfined, no listening port.
          peerPort = lib.mkIf vpnOn cfg.torrent.peerPort;
          # Tailnet clients (100.64.0.0/10) on top of loopback/LAN.
          extraAllowedIps = ["100.*"];
          # extraSettings is a plain attrs option: no mkIf inside.
          extraSettings =
            {
              speed-limit-down-enabled = cfg.torrent.downloadLimit != null;
              speed-limit-up-enabled = true;
              speed-limit-up = cfg.torrent.uploadLimit;
              # Stop seeding as soon as a torrent completes.
              ratio-limit-enabled = true;
              ratio-limit = 0;
              idle-seeding-limit-enabled = true;
              idle-seeding-limit = 1;
              # The blocklist is a GitHub download on every start: skip it.
              blocklist-enabled = false;
            }
            // lib.optionalAttrs (cfg.torrent.downloadLimit != null) {
              speed-limit-down = cfg.torrent.downloadLimit;
            };
        };
      };

      # Nixarr's settings sync talks to the arr APIs from localhost; tailnet
      # clients still get the login (set on first visit, design doc).
      services.sonarr.settings.auth.required = "DisabledForLocalAddresses";
      services.radarr.settings.auth.required = "DisabledForLocalAddresses";
      services.lidarr.settings.auth.required = "DisabledForLocalAddresses";
      services.prowlarr.settings.auth.required = "DisabledForLocalAddresses";

      # Nixarr opens the peer port on the host firewall whenever it is set;
      # with the VPN it only matters inside the namespace.
      services.transmission.openPeerPorts = lib.mkForce false;

      # Nixarr makes the *arr libraries; these are ours. Setgid media, so
      # files copied in by any media-group user stay readable by Jellyfin.
      systemd.tmpfiles.rules =
        map (d: "d ${d} 2775 root media -") [libraries.home libraries.concerts]
        # Prowlarr's grabs (download_clients): group media moves them out.
        ++ lib.optional cfg.torrent.enable "d ${cfg.mediaDir}/torrents/prowlarr 0775 transmission media -";

      # The Tizen TV app on the home LAN: HTTP + client discovery, trusted
      # networks only (trusted-networks.nix), never globally.
      preferences.trustedNetworks = {
        allowedTCPPorts = [jellyfinPort];
        allowedUDPPorts = [7359];
      };

      services.jellyfin = lib.mkIf cfg.nvenc {
        hardwareAcceleration = {
          enable = true;
          type = "nvenc";
          device = "/dev/nvidia0";
        };
        # Nix is the source of truth for encoding.xml.
        forceEncodingConfig = true;
        transcoding = {
          enableHardwareEncoding = true;
          # Ampere (RTX 30xx) NVDEC; NVENC: H.264 (always on) + HEVC, no AV1.
          hardwareDecodingCodecs = {
            h264 = true;
            hevc = true;
            hevc10bit = true;
            mpeg2 = true;
            vc1 = true;
            vp8 = true;
            vp9 = true;
            av1 = true;
          };
          # Transcodes go out as H.264 (NVENC's default), not HEVC: Moonfin
          # for Tizen shows a playback error on Jellyfin's HEVC stream (a VP9
          # YouTube concert, 2026-12-27) and plays H.264 fine. A transcode
          # only happens for what the client can't play as is (the TV plays
          # H.264 and AV1 files directly).
          hardwareEncodingCodecs.hevc = false;
        };
      };
      # The rest of the NVIDIA device set (immich/ai-server admit the same).
      systemd.services.jellyfin.serviceConfig.DeviceAllow = lib.mkIf cfg.nvenc [
        "char-nvidiactl rw"
        "char-nvidia-uvm rw"
        "char-nvidia-caps rw"
      ];

      # Root folders + Jellyfin key/libraries. Fails loudly (a real error);
      # re-runs on every boot and whenever the script or its config changes.
      systemd.services.media-server-setup = {
        description = "Media server first-run setup (arr root folders, Jellyfin libraries)";
        after = apiUnits;
        wants = apiUnits;
        wantedBy = ["multi-user.target"];
        restartTriggers = [setupScript setupConfig];
        serviceConfig = {
          Type = "oneshot";
          RemainAfterExit = true;
          UMask = "0027";
          Group = lib.mkIf jellyfinAdminOn "jellyfin-api";
          ExecStart = "${lib.getExe setupScript} arr-jellyfin --config ${setupConfig}";
        };
      };

      # Seerr: always exits 0 (warnings in the journal); the timer retries
      # whatever wasn't possible yet (e.g. Recyclarr's profile on day one).
      systemd.services.media-seerr-setup = let
        deps = apiUnits ++ ["seerr-api.service" "media-server-setup.service"];
      in {
        description = "Seerr first-run setup (Jellyfin sign-in, libraries, Radarr/Sonarr)";
        after = deps ++ ["recyclarr.service"];
        wants = deps;
        wantedBy = ["multi-user.target"];
        restartTriggers = [setupScript setupConfig];
        serviceConfig = {
          Type = "oneshot";
          ExecStart = "${lib.getExe setupScript} seerr --config ${setupConfig}";
        };
      };
      systemd.timers.media-seerr-setup = {
        wantedBy = ["timers.target"];
        timerConfig = {
          OnCalendar = "daily";
          RandomizedDelaySec = "1h";
          Persistent = true;
        };
      };

      # Quota guard: every title on the Recyclarr profiles, unused built-in
      # profiles deleted (the size caps live on the Recyclarr profiles only).
      # Runs after each Recyclarr sync and at boot; never fails.
      systemd.services.media-quality-profiles = let
        deps = ["sonarr-api.service" "radarr-api.service" "lidarr-api.service" "seerr-api.service"];
      in {
        description = "Keep every movie/series/artist and Seerr on the quota quality profiles";
        after = deps ++ ["recyclarr.service" "media-seerr-setup.service"];
        wants = deps;
        wantedBy = ["multi-user.target"];
        restartTriggers = [setupScript setupConfig];
        serviceConfig = {
          Type = "oneshot";
          ExecStart = "${lib.getExe setupScript} profiles --config ${setupConfig}";
        };
      };
      # After each sync: the caps must be what Radarr/Sonarr hold, or the
      # unit fails (`systemctl --failed`) instead of a sync that "succeeded"
      # without them. `journalctl -u recyclarr` shows the check either way.
      systemd.services.recyclarr = {
        unitConfig.OnSuccess = ["media-quality-profiles.service"];
        serviceConfig.ExecStartPost = "${lib.getExe setupScript} sizes --config ${sizesConfig}";
      };

      # Recyclarr only runs on its daily timer, so a deploy that changes its
      # config (size caps, scores) took up to a day to reach Radarr/Sonarr.
      # This stays active and is restarted by a deploy whenever the Recyclarr
      # config (or what its size check expects) differs, kicking off one sync
      # right away.
      systemd.services.recyclarr-on-change = {
        description = "Run Recyclarr once when its configuration changed";
        after = ["sonarr-api.service" "radarr-api.service"];
        wants = ["sonarr-api.service" "radarr-api.service"];
        wantedBy = ["multi-user.target"];
        restartTriggers = [(builtins.toJSON config.nixarr.recyclarr.configuration) sizesConfig];
        serviceConfig = {
          Type = "oneshot";
          RemainAfterExit = true;
          ExecStart = "${config.systemd.package}/bin/systemctl start --no-block recyclarr.service";
        };
      };

      # The web-UI settings (header). Never fails; the timer retries.
      systemd.services.media-settings = let
        deps =
          ["sonarr-api.service" "radarr-api.service" "lidarr-api.service" "prowlarr-api.service" "bazarr-api.service" "media-server-setup.service"]
          ++ lib.optional jellyfinAdminOn "jellyfin.service";
      in {
        description = "Media server web-UI settings (logins, subtitles, Jellyfin notifications, Bazarr)";
        after = deps;
        wants = deps;
        wantedBy = ["multi-user.target"];
        restartTriggers = [setupScript setupConfig];
        serviceConfig = {
          Type = "oneshot";
          UMask = "0077";
          ExecStart = "${lib.getExe setupScript} settings --config ${setupConfig}";
        };
      };
      systemd.timers.media-settings = {
        wantedBy = ["timers.target"];
        timerConfig = {
          OnCalendar = "daily";
          RandomizedDelaySec = "1h";
          Persistent = true;
        };
      };

      # Prowlarr's search-page grabs: no arr tracks them, so when Transmission
      # moves a finished one into torrents/prowlarr, file it (video ->
      # Concerts, audio -> Music, hardlinks) for Jellyfin to pick up. Once per
      # download name; anything without audio or video stays put.
      systemd.services.media-prowlarr-import = lib.mkIf cfg.torrent.enable {
        description = "File Prowlarr's grabs into the Concerts/Music libraries";
        serviceConfig = {
          Type = "oneshot";
          # Owner of the downloads: may hardlink them (protected_hardlinks).
          User = "transmission";
          Group = "media";
          UMask = "0002";
          StateDirectory = "media-prowlarr-import";
          ExecStart = "${lib.getExe setupScript} prowlarr-import --config ${prowlarrImportConfig}";
        };
      };
      systemd.paths.media-prowlarr-import = lib.mkIf cfg.torrent.enable {
        wantedBy = ["paths.target"];
        # A finished torrent arrives whole: Transmission renames it in from
        # torrents/.incomplete (same filesystem).
        pathConfig.PathChanged = "${cfg.mediaDir}/torrents/prowlarr";
      };

      # Nixarr's Prowlarr sync (apps, indexers) fails on any indexer Prowlarr
      # can't reach while saving (it tests each one): exit 1 counts as done
      # (the traceback stays in the journal), so a mirror being down never
      # fails a deploy; the daily timer runs it again.
      systemd.services.prowlarr-sync-config.serviceConfig.SuccessExitStatus = "1";
      systemd.services.media-prowlarr-sync-retry = {
        description = "Re-run Nixarr's Prowlarr sync (indexers, apps)";
        serviceConfig = {
          Type = "oneshot";
          ExecStart = "${pkgs.systemd}/bin/systemctl restart prowlarr-sync-config.service";
        };
      };
      systemd.timers.media-prowlarr-sync-retry = {
        wantedBy = ["timers.target"];
        timerConfig = {
          OnCalendar = "daily";
          RandomizedDelaySec = "1h";
          Persistent = true;
        };
      };

      systemd.services.media-space-guard = lib.mkIf cfg.torrent.enable {
        description = "Stop Transmission while the media filesystem is low on space";
        serviceConfig = {
          Type = "oneshot";
          ExecStart = lib.getExe spaceGuard;
        };
      };
      systemd.timers.media-space-guard = lib.mkIf cfg.torrent.enable {
        wantedBy = ["timers.target"];
        timerConfig = {
          OnBootSec = "1min";
          OnUnitActiveSec = "5min";
        };
      };

      # Publish Jellyfin and Seerr on the tailnet (immich.nix pattern). Runs
      # as root; the serve config persists in tailscaled state. No Funnel
      # here (Jellyfin's opt-in Funnel is media-server-funnel below).
      systemd.services.media-server-tailscale-serve = lib.mkIf config.services.tailscale.enable {
        description = "Tailscale Serve for Jellyfin and Seerr";
        after = ["tailscaled.service" "tailscaled-autoconnect.service" "tailscaled-set.service"];
        wants = ["tailscaled.service"];
        wantedBy = ["multi-user.target"];
        serviceConfig = {
          Type = "oneshot";
          RemainAfterExit = true;
        };
        path = [config.services.tailscale.package pkgs.coreutils];
        script = ''
          for _ in $(seq 60); do
            if tailscale serve --bg --https=${toString cfg.tailscaleServe.jellyfin} http://127.0.0.1:${toString jellyfinPort} \
              && tailscale serve --bg --https=${toString cfg.tailscaleServe.seerr} http://127.0.0.1:${toString seerrPort}; then
              echo "Jellyfin: ${serveUrl cfg.tailscaleServe.jellyfin}  Seerr: ${serveUrl cfg.tailscaleServe.seerr}"
              exit 0
            fi
            sleep 5
          done
          echo "tailscale serve failed (logged in? HTTPS certificates enabled for the tailnet?)" >&2
          exit 1
        '';
      };

      # Jellyfin on the public internet (opt-in, header). Fail-closed: Funnel
      # opens only after `jellyfin-public` succeeds; otherwise, and with the
      # option off, every Funnel port forwarding to Jellyfin is closed (the
      # config persists in tailscaled, so closing must be explicit). Never
      # fails the unit; with the option on, the timer re-checks hourly.
      systemd.services.media-server-funnel = lib.mkIf config.services.tailscale.enable (let
        deps = ["tailscaled.service" "jellyfin.service" "media-server-setup.service"];
      in {
        description = "Tailscale Funnel for Jellyfin (opt-in; closes it when off)";
        after = deps ++ ["tailscaled-autoconnect.service" "tailscaled-set.service" "media-server-tailscale-serve.service"];
        wants = deps;
        wantedBy = ["multi-user.target"];
        restartTriggers = [setupScript setupConfig];
        serviceConfig.Type = "oneshot";
        path = [config.services.tailscale.package pkgs.coreutils pkgs.jq];
        script =
          ''
            target=http://127.0.0.1:${toString jellyfinPort}
            for _ in $(seq 30); do
              [ "$(tailscale status --json 2>/dev/null | jq -r .BackendState)" = Running ] && break
              sleep 2
            done
            # Ports on which Funnel forwards to Jellyfin.
            ours() {
              tailscale serve status --json 2>/dev/null | jq -r --arg t "$target" '
                (.AllowFunnel // {}) as $f
                | (.Web // {}) | to_entries[]
                | select($f[.key] == true and ([.value.Handlers[]?.Proxy] | index($t)) != null)
                | .key | split(":") | last' || true
            }
            close() { # $1: a port to keep
              for p in $(ours); do
                [ "$p" = "''${1:-}" ] && continue
                tailscale funnel --https="$p" off && echo "Funnel to Jellyfin closed on :$p"
              done
            }
          ''
          + (
            if funnelOn
            then ''
              if ${lib.getExe setupScript} jellyfin-public --config ${setupConfig}; then
                if timeout 60 tailscale funnel --bg --https=${toString cfg.funnel.port} "$target" </dev/null; then
                  echo "Jellyfin is public: ${serveUrl cfg.funnel.port}"
                  close ${toString cfg.funnel.port}
                else
                  echo "tailscale funnel failed: funnel nodeAttr for this node in the tailnet policy? (media-server design doc, Public Jellyfin)" >&2
                  close
                fi
              else
                echo "Jellyfin hardening incomplete: Funnel stays closed (retried hourly)" >&2
                close
              fi
            ''
            else ''
              close
            ''
          );
      });
      systemd.timers.media-server-funnel = lib.mkIf funnelOn {
        wantedBy = ["timers.target"];
        timerConfig = {
          OnCalendar = "hourly";
          RandomizedDelaySec = "5min";
          Persistent = true;
        };
      };
    };
  };

  perSystem = {pkgs, ...}: {
    checks.media-server-setup = pkgs.runCommand "media-server-setup-check" {nativeBuildInputs = [pkgs.python3];} ''
      cp -r ${./media-server} media-server
      python3 -m unittest discover -s media-server/tests -v
      touch $out
    '';
  };
}
