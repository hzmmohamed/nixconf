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

    jellyfinPort = config.nixarr.jellyfin.port;
    seerrPort = config.nixarr.seerr.port;

    serveUrl = port: "https://${tailnetName}.${self.tailnet.domain}" + lib.optionalString (port != 443) ":${toString port}";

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
        "media-server: secrets/${hostName}/media-vpn.yaml (key wg_conf) is missing or not git-added; Transmission runs WITHOUT the VPN (home IP visible to the swarm). Add the secret and redeploy to confine it.";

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

        jellyfin.enable = true;
        seerr.enable = true;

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
}
