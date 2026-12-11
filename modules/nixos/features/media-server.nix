{
  inputs,
  self,
  ...
}: {
  # Home media server: Jellyfin + the arr stack (Sonarr, Radarr, Prowlarr,
  # Bazarr, Seerr) and Transmission, through Nixarr (github:rasmus-kirk/nixarr).
  # Design, ports, quota policy and user steps:
  # docs/plans/2026-12-11-media-server-design.md.
  #
  #   piece         port   reachable from
  #   Jellyfin      8096   loopback, tailnet, trusted LANs (TV app; + UDP 7359 discovery)
  #                        and https://<host>.<tailnet>:<tailscaleServe.jellyfin>
  #   Seerr         5055   loopback, tailnet; https://<host>.<tailnet>:<tailscaleServe.seerr>
  #   Sonarr        8989   loopback, tailnet (tailscale0 is a trusted interface)
  #   Radarr        7878   ”
  #   Prowlarr      9696   ”
  #   Bazarr        6767   ”
  #   Transmission  9091   ” (rpc-whitelist: loopback, tailnet)
  #
  # Nothing else is opened: the arr ports are not in any firewall list, so a
  # LAN (even a trusted one) can't reach them. Never Funnel.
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
  # Quota policy (both homes are metered), with or without the VPN:
  # download capped, upload ~zero, seeding stops on completion (ratio 0),
  # public trackers only (no cross-seed), and `media-space-guard` stops
  # Transmission while the media filesystem has less than `minFreeGiB` free
  # (the disk is shared with nix builds and the binary cache).
  #
  # Every service is its own systemd unit (jellyfin, sonarr, radarr, prowlarr,
  # bazarr, seerr, transmission), so data-usage counts each by its cgroup.
  #
  # First-run setup is declarative (media-server/media_setup.py, idempotent,
  # adopts whatever was set up by hand, never deletes or duplicates):
  #   media-server-setup  Sonarr/Radarr root folders; Jellyfin's Nixarr API
  #                       key and the Movies/Shows libraries.
  #   media-seerr-setup   Seerr: Jellyfin sign-in, libraries, external URL,
  #                       Radarr/Sonarr default servers. Never fails; retried
  #                       daily (media-seerr-setup.timer).
  #   recyclarr           TRaSH 1080p profiles + quality definitions, daily.
  # The Jellyfin admin password comes from sops (optional-secret pattern):
  # secrets/<hostname>/media.yaml, key jellyfin_admin_password. Without it
  # the Jellyfin and Seerr sign-in steps are skipped and eval warns.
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

    # Recyclarr's guide-backed TRaSH profiles (the names they create).
    radarrProfile = "HD Bluray + WEB";
    sonarrProfile = "WEB-1080p";

    jellyfinPort = config.nixarr.jellyfin.port;
    seerrPort = config.nixarr.seerr.port;

    serveUrl = port: "https://${tailnetName}.${self.tailnet.domain}" + lib.optionalString (port != 443) ":${toString port}";

    secretsDir = "${cfg.stateDir}/secrets";
    libraries = {
      movies = "${cfg.mediaDir}/library/movies";
      shows = "${cfg.mediaDir}/library/shows";
    };
    arrPort = name: config.nixarr.${name}.port;

    setupScript = pkgs.writers.writePython3Bin "media-setup" {
      flakeIgnore = ["E501"];
    } (builtins.readFile ./media-server/media_setup.py);

    jellyfinSetup = lib.optionalAttrs jellyfinAdminOn {
      jellyfin = {
        url = "http://127.0.0.1:${toString jellyfinPort}";
        admin_username = jellyfinAdmin;
        admin_password_file = config.sops.secrets.jellyfin-admin-password.path;
        api_key_file = config.nixarr.jellyfin.api.apiKeyFile;
        libraries = [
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
        ];
      };
    };

    setupConfig = pkgs.writers.writeJSON "media-setup.json" (jellyfinSetup
      // {
        arr = {
          sonarr = {
            url = "http://127.0.0.1:${toString (arrPort "sonarr")}";
            api_key_file = "${secretsDir}/sonarr.api-key";
            root_folder = libraries.shows;
          };
          radarr = {
            url = "http://127.0.0.1:${toString (arrPort "radarr")}";
            api_key_file = "${secretsDir}/radarr.api-key";
            root_folder = libraries.movies;
          };
        };
        seerr = {
          url = "http://127.0.0.1:${toString seerrPort}";
          api_key_file = "${secretsDir}/seerr.api-key";
          external_url = serveUrl cfg.tailscaleServe.jellyfin;
          jellyfin_host = "127.0.0.1";
          jellyfin_port = jellyfinPort;
          state_dir = "${cfg.stateDir}/media-setup";
          libraries = [{name = "Movies";} {name = "Shows";}];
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
      });

    apiUnits = ["sonarr-api.service" "radarr-api.service"] ++ lib.optional jellyfinAdminOn "jellyfin-api.service";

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
      torrent = {
        enable = lib.mkOption {
          type = lib.types.bool;
          default = true;
          description = "Run Transmission (VPN-confined when the media-vpn secret exists).";
        };
        downloadLimit = lib.mkOption {
          type = lib.types.ints.positive;
          default = 1024;
          description = "Download cap, KB/s (1024 ≈ 8 Mbit/s, ≈ 3.6 GB an hour).";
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
        "media-server: secrets/${hostName}/media.yaml (key jellyfin_admin_password) is missing or not git-added; Jellyfin libraries and Seerr's Jellyfin sign-in are not set up declaratively.";

      sops.secrets.jellyfin-admin-password = lib.mkIf jellyfinAdminOn {
        sopsFile = mediaFile;
        key = "jellyfin_admin_password";
        mode = "0400";
      };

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
        # with them) + quality definitions, synced daily.
        recyclarr = {
          enable = true;
          configuration = {
            radarr.movies = {
              base_url = "http://127.0.0.1:${toString (arrPort "radarr")}";
              api_key = "!env_var RADARR_API_KEY";
              quality_definition.type = "movie";
              quality_profiles = [
                {
                  trash_id = "d1d67249d3890e49bc12e275d989a7e9"; # HD Bluray + WEB
                  reset_unmatched_scores.enabled = true;
                }
              ];
            };
            sonarr.series = {
              base_url = "http://127.0.0.1:${toString (arrPort "sonarr")}";
              api_key = "!env_var SONARR_API_KEY";
              quality_definition.type = "series";
              quality_profiles = [
                {
                  trash_id = "72dae194fc92bf828f32cde7744e51a1"; # WEB-1080p
                  reset_unmatched_scores.enabled = true;
                }
              ];
            };
          };
        };

        sonarr = {
          enable = true;
          settings-sync.transmission.enable = cfg.torrent.enable;
        };
        radarr = {
          enable = true;
          settings-sync.transmission.enable = cfg.torrent.enable;
        };
        # Registers Sonarr and Radarr as Prowlarr apps (indexers sync to them).
        prowlarr = {
          enable = true;
          settings-sync.enable-nixarr-apps = true;
        };
        bazarr = {
          enable = true;
          settings-sync.sonarr.enable = true;
          settings-sync.radarr.enable = true;
        };

        transmission = {
          inherit (cfg.torrent) enable;
          vpn.enable = vpnOn;
          # Only inside the VPN namespace; unconfined, no listening port.
          peerPort = lib.mkIf vpnOn cfg.torrent.peerPort;
          # Tailnet clients (100.64.0.0/10) on top of loopback/LAN.
          extraAllowedIps = ["100.*"];
          extraSettings = {
            speed-limit-down-enabled = true;
            speed-limit-down = cfg.torrent.downloadLimit;
            speed-limit-up-enabled = true;
            speed-limit-up = cfg.torrent.uploadLimit;
            # Stop seeding as soon as a torrent completes.
            ratio-limit-enabled = true;
            ratio-limit = 0;
            idle-seeding-limit-enabled = true;
            idle-seeding-limit = 1;
            # The blocklist is a GitHub download on every start: skip it.
            blocklist-enabled = false;
          };
        };
      };

      # Nixarr's settings sync talks to the arr APIs from localhost; tailnet
      # clients still get the login (set on first visit, design doc).
      services.sonarr.settings.auth.required = "DisabledForLocalAddresses";
      services.radarr.settings.auth.required = "DisabledForLocalAddresses";
      services.prowlarr.settings.auth.required = "DisabledForLocalAddresses";

      # Nixarr opens the peer port on the host firewall whenever it is set;
      # with the VPN it only matters inside the namespace.
      services.transmission.openPeerPorts = lib.mkForce false;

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
          hardwareEncodingCodecs.hevc = true;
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
      # as root; the serve config persists in tailscaled state. No Funnel.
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
