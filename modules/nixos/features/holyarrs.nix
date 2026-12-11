{self, ...}: {
  # HolyArrs (holyarrs.com, AGPL, Go + Svelte): one app in place of Sonarr,
  # Radarr, Prowlarr, Bazarr and Seerr. A TRIAL next to Nixarr
  # (features/media-server.nix), not a replacement yet: it doesn't download
  # (hands off to Transmission) or play (notifies Jellyfin). Design, user
  # steps and the "only one stack grabs" rule:
  # docs/plans/2026-12-11-holyarrs-trial.md.
  #
  # Docker-only upstream, so an oci-container (docker backend), pinned by tag
  # AND index digest. Networking: host network, the app bound to 127.0.0.1.
  # That way it reaches Transmission/Sonarr/Radarr/Prowlarr/Jellyfin on
  # 127.0.0.1 exactly as they are configured, publishes no Docker port (Docker's
  # port NAT bypasses the NixOS firewall) and is unreachable from any LAN or
  # even the tailnet directly; `tailscale serve` (HTTPS) is the only way in.
  #
  # Files: /srv/media mounted at the same path inside the container, so
  # Transmission's paths match and imports are hardlinks. Runs as the `holyarrs`
  # user, group `media`, UMASK 002: new files are group-writable like the
  # arrs'. State (databases, holyarrs.key) in /var/lib/holyarrs, local disk.
  #
  # Remove: preferences.holyarrs.enable = false (state stays in stateDir).
  flake.nixosModules.holyarrs = {
    config,
    lib,
    pkgs,
    ...
  }: let
    cfg = config.preferences.holyarrs;
    hostName = config.networking.hostName;
    tailnetName = (self.hosts.${hostName} or {}).tailnetName or hostName;
    tailnetHost = "${tailnetName}.${self.tailnet.domain}";
    serveUrl = "https://${tailnetHost}" + lib.optionalString (cfg.tailscaleServePort != 443) ":${toString cfg.tailscaleServePort}";
  in {
    options.preferences.holyarrs = {
      enable = lib.mkEnableOption "the HolyArrs trial (Docker, loopback + tailnet only)";
      image = lib.mkOption {
        type = lib.types.str;
        # Latest release on 2026-12-11; the digest is the multi-arch index
        # (registry-1.docker.io, manifests/1.3.32). Bump both together.
        default = "docker.io/holyarrs/holyarrs:1.3.32@sha256:6c5d4023a10fb912c842db07a0d9bc023e8b307081eedc10177dd4ec5bf27181";
        description = "Image, pinned to a release tag and digest (never `latest`).";
      };
      port = lib.mkOption {
        type = lib.types.port;
        default = 6262;
        description = "Web UI port, bound to 127.0.0.1 only.";
      };
      uid = lib.mkOption {
        type = lib.types.int;
        default = 6262;
        description = "Fixed uid of the `holyarrs` user (the container gets it as PUID).";
      };
      mediaDir = lib.mkOption {
        type = lib.types.str;
        default = config.preferences.media-server.mediaDir or "/srv/media";
        description = "Media root (torrents/ + library/), mounted at the same path inside the container.";
      };
      stateDir = lib.mkOption {
        type = lib.types.str;
        default = "/var/lib/holyarrs";
        description = "The container's /config: databases, settings, holyarrs.key. Local disk only.";
      };
      tailscaleServePort = lib.mkOption {
        type = lib.types.port;
        default = 8448;
        description = "HTTPS port `tailscale serve` publishes HolyArrs on.";
      };
    };

    config = lib.mkIf cfg.enable {
      assertions = [
        {
          assertion = config.virtualisation.docker.enable;
          message = "holyarrs: needs Docker (self.nixosModules.docker).";
        }
      ];

      # Nixarr owns the group (gid 169); stand-alone, take the same gid.
      users.groups.media.gid = lib.mkDefault 169;
      users.users.holyarrs = {
        isSystemUser = true;
        inherit (cfg) uid;
        group = "media";
        home = cfg.stateDir;
      };

      systemd.tmpfiles.settings.holyarrs.${cfg.stateDir}.d = {
        user = "holyarrs";
        group = "media";
        mode = "0750";
      };

      virtualisation.oci-containers = {
        backend = lib.mkDefault "docker";
        containers.holyarrs = {
          inherit (cfg) image;
          # Root only for setup (chown /config), then it drops to PUID:PGID.
          environment = {
            PUID = toString cfg.uid;
            PGID = toString config.users.groups.media.gid;
            UMASK = "002";
            TZ = config.time.timeZone or "Etc/UTC";
            HOLYARRS_ADDR = "127.0.0.1:${toString cfg.port}";
            # tailscale serve proxies from loopback with Host = the tailnet name.
            HOLYARRS_ALLOWED_HOSTS = tailnetHost; # comma list of host names; IPs and localhost are always allowed
            HOLYARRS_TRUSTED_PROXIES = "127.0.0.1";
            # The image is pinned here; no update pings. The install-count
            # ping has no env switch (Settings > This app > Count this install).
            HOLYARRS_UPDATE_CHECK = "off";
          };
          volumes = [
            "${cfg.stateDir}:/config"
            "${cfg.mediaDir}:${cfg.mediaDir}"
          ];
          extraOptions = [
            "--network=host"
            "--health-cmd=/holyarrs -healthcheck"
            "--health-interval=60s"
          ];
        };
      };

      systemd.services.holyarrs-tailscale-serve = lib.mkIf config.services.tailscale.enable {
        description = "Tailscale Serve for HolyArrs";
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
              echo "HolyArrs: ${serveUrl}"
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
