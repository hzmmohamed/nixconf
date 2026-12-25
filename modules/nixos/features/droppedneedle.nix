{self, ...}: {
  # DroppedNeedle (MusicSeerr before v3; package in packages/droppedneedle.nix):
  # search MusicBrainz, request an album or track, play it, in one app. A
  # TRIAL next to Lidarr (features/media-server.nix), on the same music
  # library. Design, user steps and the "one app grabs an album" rule:
  # docs/plans/2026-12-25-droppedneedle-trial.md.
  #
  #   piece          port    reachable from
  #   DroppedNeedle  8688    loopback; https://<host>.<tailnet>:<tailscaleServePort>
  #                          (web player + Subsonic/Jellyfin APIs for Finamp, Symfonium, …)
  #   slskd          5030    loopback only (DroppedNeedle drives it by API key)
  #   Soulseek       50300   outgoing only (no port opened)
  #
  # v3 downloads through slskd, Usenet or Deemix, not torrents, so it brings
  # slskd (Soulseek). Soulseek bans clients that share nothing: `shares`
  # (default: the music library, aliased "Music") goes out to the network,
  # throttled to `uploadSlots`/`uploadLimit` (the quota). With
  # secrets/<host>/media-vpn.yaml slskd runs in Nixarr's `wg` namespace like
  # Transmission; without it, unconfined (home IP visible to peers).
  #
  # Secrets (optional-secret pattern, secrets/<host>/media.yaml):
  # soulseek_username + soulseek_password (a new pair registers the account
  # on first login). Without them slskd is off and DroppedNeedle still plays
  # the library and takes drop imports. slskd's web login and its API key for
  # DroppedNeedle are generated: <stateDir>/slskd.api-key (group media).
  #
  # Settings live in DroppedNeedle's database (first run in its UI: admin
  # account, library folder, slskd source), not here.
  #
  # Remove: preferences.droppedneedle.enable = false (state stays in stateDir).
  flake.nixosModules.droppedneedle = {
    config,
    lib,
    pkgs,
    ...
  }: let
    cfg = config.preferences.droppedneedle;
    hostName = config.networking.hostName;
    tailnetName = (self.hosts.${hostName} or {}).tailnetName or hostName;
    serveUrl = "https://${tailnetName}.${self.tailnet.domain}" + lib.optionalString (cfg.tailscaleServePort != 443) ":${toString cfg.tailscaleServePort}";
    package = self.packages.${pkgs.stdenv.hostPlatform.system}.droppedneedle;

    mediaFile = ../../../secrets + "/${hostName}/media.yaml";
    mediaKeys = lib.optionalString (builtins.pathExists mediaFile) ("\n" + builtins.readFile mediaFile);
    hasKey = key: lib.hasInfix "\n${key}:" mediaKeys;
    soulseekOn = hasKey "soulseek_username" && hasKey "soulseek_password";
    vpnOn = soulseekOn && builtins.pathExists (../../../secrets + "/${hostName}/media-vpn.yaml");

    slskdDir = "${cfg.mediaDir}/slskd";
    downloads = "${slskdDir}/complete";
    slskdPort = 5030;
    apiKeyFile = "${cfg.stateDir}/slskd.api-key";
    musicDir = "${cfg.mediaDir}/library/music";
  in {
    options.preferences.droppedneedle = {
      enable = lib.mkEnableOption "the DroppedNeedle trial (music requests + player; slskd with Soulseek secrets)";
      port = lib.mkOption {
        type = lib.types.port;
        default = 8688;
        description = "Web/API port, bound to 127.0.0.1 only.";
      };
      tailscaleServePort = lib.mkOption {
        type = lib.types.port;
        default = 8449;
        description = "HTTPS port `tailscale serve` publishes DroppedNeedle on.";
      };
      mediaDir = lib.mkOption {
        type = lib.types.str;
        default = config.preferences.media-server.mediaDir or "/srv/media";
        description = "Media root: library/music (shared with Lidarr/Jellyfin) and slskd/ on one filesystem.";
      };
      stateDir = lib.mkOption {
        type = lib.types.str;
        default = "/var/lib/droppedneedle";
        description = "ROOT_APP_DIR: database, backups, encryption key, plugins, drop imports.";
      };
      shares = lib.mkOption {
        type = lib.types.listOf lib.types.str;
        default = ["[Music]${musicDir}"];
        description = ''
          slskd shares (slskd syntax: `[alias]path`, `!path` excludes).
          Everything here is uploaded to whoever asks, within the limits.
        '';
      };
      uploadSlots = lib.mkOption {
        type = lib.types.ints.positive;
        default = 1;
        description = "Concurrent Soulseek uploads.";
      };
      uploadLimit = lib.mkOption {
        type = lib.types.ints.positive;
        default = 10;
        description = "Total Soulseek upload speed, KiB/s (10 ≈ 0.8 GB/day at worst; the quota counts GB).";
      };
    };

    config = lib.mkIf cfg.enable {
      warnings =
        lib.optional (!soulseekOn) "droppedneedle: secrets/${hostName}/media.yaml lacks soulseek_username/soulseek_password; slskd is off, so DroppedNeedle can't download (library, player and drop imports still work)."
        ++ lib.optional (soulseekOn && !vpnOn) "droppedneedle: no secrets/${hostName}/media-vpn.yaml; slskd runs WITHOUT the VPN (home IP visible to Soulseek peers).";

      # Nixarr owns the group (gid 169); stand-alone, take the same gid.
      users.groups.media.gid = lib.mkDefault 169;
      users.users.droppedneedle = {
        isSystemUser = true;
        group = "media";
        home = cfg.stateDir;
      };

      systemd.tmpfiles.settings.droppedneedle = {
        ${cfg.stateDir}.d = {
          user = "droppedneedle";
          group = "media";
          mode = "0750";
        };
        ${musicDir}.d = {
          user = "root";
          group = "media";
          mode = "0775";
        };
        "${slskdDir}".d = lib.mkIf soulseekOn {
          user = "slskd";
          group = "media";
          mode = "0775";
        };
        "${slskdDir}/incomplete".d = lib.mkIf soulseekOn {
          user = "slskd";
          group = "media";
          mode = "0775";
        };
        ${downloads}.d = lib.mkIf soulseekOn {
          user = "slskd";
          group = "media";
          mode = "0775";
        };
      };

      systemd.services.droppedneedle = {
        description = "DroppedNeedle (music requests, library and player)";
        after = ["network-online.target"] ++ lib.optional soulseekOn "slskd.service";
        wants = ["network-online.target"];
        wantedBy = ["multi-user.target"];
        environment = {
          ROOT_APP_DIR = cfg.stateDir;
          # The server copies the web UI into its cache keeping the source
          # modes, then rewrites index.html: a read-only store copy fails
          # ("cannot prepare the web UI"), so stage a writable one.
          DROPPEDNEEDLE_STATIC_DIR = "/run/droppedneedle/static";
          COMMIT_TAG = package.passthru.commitTag;
          PORT = toString cfg.port;
          BIND_HOST = "127.0.0.1";
          # tailscale serve proxies from loopback.
          TRUSTED_PROXY_IPS = "127.0.0.1,::1";
          SLSKD_DOWNLOADS_PATH = downloads;
          TZ = config.time.timeZone or "Etc/UTC";
          NO_COLOR = "1";
        };
        # ffmpeg: transcoding for the player and apps; python3: plugins.
        path = [pkgs.ffmpeg-headless pkgs.python3];
        serviceConfig = {
          User = "droppedneedle";
          Group = "media";
          # Group-writable media, like the arrs (the stateDir itself is 0750).
          UMask = "0002";
          RuntimeDirectory = "droppedneedle";
          ExecStartPre = "${pkgs.coreutils}/bin/cp -r --no-preserve=mode ${package}/${package.passthru.staticDir} /run/droppedneedle/static";
          ExecStart = lib.getExe package;
          Restart = "on-failure";
          ReadWritePaths = [cfg.stateDir cfg.mediaDir];
          ProtectSystem = "strict";
          ProtectHome = true;
          PrivateTmp = true;
          PrivateDevices = true;
          NoNewPrivileges = true;
          ProtectKernelTunables = true;
          ProtectKernelModules = true;
          ProtectControlGroups = true;
          RestrictSUIDSGID = true;
          LockPersonality = true;
        };
      };

      # slskd's API key and web login: generated once, alphanumeric (no
      # quoting in the EnvironmentFile), the key readable by group media so
      # it can be pasted into DroppedNeedle's Settings > Sources.
      systemd.services.slskd-credentials = lib.mkIf soulseekOn {
        description = "Generate slskd's API key and web login";
        before = ["slskd.service"];
        requiredBy = ["slskd.service"];
        after = ["systemd-tmpfiles-setup.service"];
        serviceConfig = {
          Type = "oneshot";
          RemainAfterExit = true;
          UMask = "0077";
          RuntimeDirectory = "slskd-credentials";
          RuntimeDirectoryPreserve = true;
        };
        path = [pkgs.coreutils];
        script = ''
          gen() { tr -dc A-Za-z0-9 </dev/urandom | head -c 40; }
          [ -s ${apiKeyFile} ] || { gen > ${apiKeyFile}; }
          chgrp media ${apiKeyFile}
          chmod 0640 ${apiKeyFile}
          [ -s ${cfg.stateDir}/slskd.web-password ] || gen > ${cfg.stateDir}/slskd.web-password
          {
            echo "SLSKD_API_KEY=$(cat ${apiKeyFile})"
            echo "SLSKD_USERNAME=slskd"
            echo "SLSKD_PASSWORD=$(cat ${cfg.stateDir}/slskd.web-password)"
          } > /run/slskd-credentials/env
        '';
      };

      sops.secrets = lib.mkIf soulseekOn {
        soulseek-username = {
          sopsFile = mediaFile;
          key = "soulseek_username";
        };
        soulseek-password = {
          sopsFile = mediaFile;
          key = "soulseek_password";
        };
      };
      # Single quotes: the value is taken literally (no `'` in it).
      sops.templates."slskd-soulseek.env" = lib.mkIf soulseekOn {
        content = ''
          SLSKD_SLSK_USERNAME='${config.sops.placeholder.soulseek-username}'
          SLSKD_SLSK_PASSWORD='${config.sops.placeholder.soulseek-password}'
        '';
      };

      services.slskd = lib.mkIf soulseekOn {
        enable = true;
        group = "media";
        domain = null;
        # Required by the module; the unit's list below adds the generated file.
        environmentFile = config.sops.templates."slskd-soulseek.env".path;
        openFirewall = false;
        settings = {
          directories = {
            incomplete = "${slskdDir}/incomplete";
            inherit downloads;
          };
          shares.directories = cfg.shares;
          transfers.upload = {
            slots = cfg.uploadSlots;
            speed_limit = cfg.uploadLimit;
          };
          web = {
            port = slskdPort;
            # Inside the VPN namespace the host reaches it on the veth.
            ip_address =
              if vpnOn
              then "0.0.0.0"
              else "127.0.0.1";
          };
        };
      };
      systemd.services.slskd = lib.mkIf soulseekOn {
        serviceConfig = {
          EnvironmentFile = lib.mkForce [
            config.sops.templates."slskd-soulseek.env".path
            "/run/slskd-credentials/env"
          ];
          # DroppedNeedle (group media) moves the completed files.
          UMask = "0002";
        };
        vpnConfinement = lib.mkIf vpnOn {
          enable = true;
          vpnNamespace = "wg";
        };
      };
      vpnNamespaces.wg = lib.mkIf vpnOn {
        portMappings = [
          {
            from = slskdPort;
            to = slskdPort;
          }
        ];
      };

      systemd.services.droppedneedle-tailscale-serve = lib.mkIf config.services.tailscale.enable {
        description = "Tailscale Serve for DroppedNeedle";
        after = ["tailscaled.service" "tailscaled-autoconnect.service" "tailscaled-set.service"];
        wants = ["tailscaled.service"];
        wantedBy = ["multi-user.target"];
        serviceConfig = {
          Type = "oneshot";
          RemainAfterExit = true;
          # Unpublish on stop, so a disabled trial leaves no dangling serve.
          ExecStop = "${lib.getExe config.services.tailscale.package} serve --https=${toString cfg.tailscaleServePort} off";
        };
        path = [config.services.tailscale.package pkgs.coreutils];
        script = ''
          for _ in $(seq 60); do
            if tailscale serve --bg --https=${toString cfg.tailscaleServePort} http://127.0.0.1:${toString cfg.port}; then
              echo "DroppedNeedle: ${serveUrl}"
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
}
