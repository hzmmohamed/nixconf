{self, ...}: {
  # Music Assistant (nixpkgs services.music-assistant): one search and library
  # across your own music and free streaming sources, played on the house's
  # players (the TV over DLNA, the browser). Sources and players are set up
  # in its web UI; Nix only decides which providers are installed.
  #
  #   piece            port   reachable from
  #   web UI + API     8095   tailnet (tailscale0 is trusted); https://<host>.<tailnet>:<tailscaleServePort>
  #   audio streams    8097   trusted LANs (players fetch the audio from here)
  #   DLNA discovery   1900/udp  trusted LANs (renderers' SSDP announcements)
  #
  # No commercial streaming source: nixpkgs' build has no Spotify/Qobuz/Tidal
  # app credentials (upstream doesn't license them for redistribution), and
  # its YouTube Music provider needs Premium.
  flake.nixosModules.music-assistant = {
    config,
    lib,
    pkgs,
    ...
  }: let
    cfg = config.preferences.music-assistant;
    hostName = config.networking.hostName;
    tailnetName = (self.hosts.${hostName} or {}).tailnetName or hostName;
    serveUrl = "https://${tailnetName}.${self.tailnet.domain}" + lib.optionalString (cfg.tailscaleServePort != 443) ":${toString cfg.tailscaleServePort}";
    webPort = 8095;
    streamPort = 8097;
  in {
    options.preferences.music-assistant = {
      enable = lib.mkEnableOption "Music Assistant (free sources + your library, played on the house's players)";
      tailscaleServePort = lib.mkOption {
        type = lib.types.port;
        default = 8450;
        description = "HTTPS port `tailscale serve` publishes the web UI on.";
      };
      providers = lib.mkOption {
        type = lib.types.listOf lib.types.str;
        default = [
          # Sources
          "jellyfin" # your library (Lidarr's and DroppedNeedle's albums)
          # internet radio directory (BBC Radio 3, Classic FM, …). Not
          # bbc_sounds: nixpkgs lacks its auntie-sounds dependency.
          "radiobrowser"
          "tunein"
          "internet_archive" # public-domain recordings
          "soundcloud"
          # Players (the browser player is built in)
          "dlna" # the Samsung TV and other DLNA renderers
        ];
        description = "Music Assistant providers whose dependencies are installed.";
      };
    };

    config = lib.mkIf cfg.enable {
      services.music-assistant = {
        enable = true;
        inherit (cfg) providers;
        # Ports go to trusted networks below, never globally.
        openFirewall = false;
      };

      preferences.trustedNetworks = {
        allowedTCPPorts = [streamPort];
        allowedUDPPorts = [1900];
      };

      systemd.services.music-assistant-tailscale-serve = lib.mkIf config.services.tailscale.enable {
        description = "Tailscale Serve for Music Assistant";
        after = ["tailscaled.service" "tailscaled-autoconnect.service" "tailscaled-set.service"];
        wants = ["tailscaled.service"];
        wantedBy = ["multi-user.target"];
        serviceConfig = {
          Type = "oneshot";
          RemainAfterExit = true;
          ExecStop = "${lib.getExe config.services.tailscale.package} serve --https=${toString cfg.tailscaleServePort} off";
        };
        path = [config.services.tailscale.package pkgs.coreutils];
        script = ''
          for _ in $(seq 60); do
            if tailscale serve --bg --https=${toString cfg.tailscaleServePort} http://127.0.0.1:${toString webPort}; then
              echo "Music Assistant: ${serveUrl}"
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
