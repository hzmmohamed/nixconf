{self, ...}: {
  # SuggestArr (github.com/giuseppe99barchetta/SuggestArr, MIT): reads
  # Jellyfin's watch history, finds similar titles on TMDb and requests them
  # in Seerr. Here every suggestion waits for approval in SuggestArr
  # (Approvals > "Approve requests before sending them to Seer", set in its
  # UI): nothing reaches Seerr, so nothing downloads, until approved (the
  # quota). Its optional AI mode reads watch history: open-weight models only
  # (peacelily's llama-swap), never a commercial API.
  #
  # Docker-only upstream: an oci-container pinned by tag AND index digest,
  # host network so it reaches Jellyfin (8096) and Seerr (5055) on
  # 127.0.0.1, bound to 127.0.0.1 itself (`--host` after the entrypoint's
  # 0.0.0.0 wins), no Docker port published; `tailscale serve` (HTTPS) is
  # the only way in. Runs as its own uid; config.yaml, requests.db and
  # secret.key in stateDir. Settings (TMDb key, Jellyfin/Seerr keys, jobs)
  # live in its UI.
  #
  # Remove: preferences.suggestarr.enable = false (state stays in stateDir).
  flake.nixosModules.suggestarr = {
    config,
    lib,
    pkgs,
    ...
  }: let
    cfg = config.preferences.suggestarr;
    hostName = config.networking.hostName;
    tailnetName = (self.hosts.${hostName} or {}).tailnetName or hostName;
    serveUrl = "https://${tailnetName}.${self.tailnet.domain}" + lib.optionalString (cfg.tailscaleServePort != 443) ":${toString cfg.tailscaleServePort}";
  in {
    options.preferences.suggestarr = {
      enable = lib.mkEnableOption "SuggestArr (watch-history suggestions into Seerr, approval first)";
      image = lib.mkOption {
        type = lib.types.str;
        # Latest release on 2026-12-27; the digest is the multi-arch index
        # (hub.docker.com tags API). Bump both together.
        default = "docker.io/ciuse99/suggestarr:v3.8.0@sha256:5245450a1e8c49f738c68461dbfe36769c802ab34e51b786ed8ae112e547e27e";
        description = "Image, pinned to a release tag and digest (never `latest`).";
      };
      port = lib.mkOption {
        type = lib.types.port;
        # 5000 is taken on butternut.
        default = 5057;
        description = "Web UI port, bound to 127.0.0.1 only.";
      };
      uid = lib.mkOption {
        type = lib.types.int;
        default = 5057;
        description = "Fixed uid/gid of the `suggestarr` user the container runs as.";
      };
      stateDir = lib.mkOption {
        type = lib.types.str;
        default = "/var/lib/suggestarr";
        description = "The container's config_files: config.yaml, requests.db, secret.key. Back it up.";
      };
      tailscaleServePort = lib.mkOption {
        type = lib.types.port;
        default = 8451;
        description = "HTTPS port `tailscale serve` publishes SuggestArr on.";
      };
    };

    config = lib.mkIf cfg.enable {
      assertions = [
        {
          assertion = config.virtualisation.docker.enable;
          message = "suggestarr: needs Docker (self.nixosModules.docker).";
        }
      ];

      users.groups.suggestarr.gid = cfg.uid;
      users.users.suggestarr = {
        isSystemUser = true;
        inherit (cfg) uid;
        group = "suggestarr";
        home = cfg.stateDir;
      };
      systemd.tmpfiles.settings.suggestarr.${cfg.stateDir}.d = {
        user = "suggestarr";
        group = "suggestarr";
        mode = "0750";
      };

      virtualisation.oci-containers = {
        backend = lib.mkDefault "docker";
        containers.suggestarr = {
          inherit (cfg) image;
          user = "${toString cfg.uid}:${toString cfg.uid}";
          environment = {
            SUGGESTARR_PORT = toString cfg.port;
            TZ = config.time.timeZone or "Etc/UTC";
            # The UI is reached through tailscale serve (another origin).
            SUGGESTARR_ALLOWED_ORIGINS = serveUrl;
          };
          volumes = ["${cfg.stateDir}:/app/config/config_files"];
          # Appended to the entrypoint's uvicorn args: the later --host wins.
          cmd = ["--host" "127.0.0.1"];
          extraOptions = ["--network=host"];
        };
      };

      systemd.services.suggestarr-tailscale-serve = lib.mkIf config.services.tailscale.enable {
        description = "Tailscale Serve for SuggestArr";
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
            if tailscale serve --bg --https=${toString cfg.tailscaleServePort} http://127.0.0.1:${toString cfg.port}; then
              echo "SuggestArr: ${serveUrl}"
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
