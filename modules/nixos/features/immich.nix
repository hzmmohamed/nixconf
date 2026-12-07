{
  inputs,
  self,
  ...
}: {
  # Immich (photo/video library, phone backup), on loopback.
  # Design: docs/plans/2026-11-22-photos-immich-design.md.
  #
  # Immich 3.x (the phone app is 3.x) from the release branch since 26.11;
  # 26.05 needed module + package from nixpkgs-unstable. Postgres, its
  # pgvector/VectorChord extensions and Redis come as the module wires them:
  # Postgres 17, VectorChord 1.1.1, pgvector 0.8.2 sit inside Immich 3.4's
  # accepted ranges (>=14, >=0.3 <2, >=0.5 <1). The ML service runs
  # `cfg.package.machine-learning`, so it follows the package. `cuda` swaps
  # only that ML package's onnxruntime for the CUDA build of the same nixpkgs
  # (default config, so it substitutes from cache.nixos-cuda.org). Immich ML
  # picks the CUDAExecutionProvider on its own when onnxruntime offers it.
  #
  # Media stays plain files under `mediaLocation` (lock-in guard: the storage
  # template below gives library/<user>/2026/2026-11-22/IMG_….jpg). Settings
  # are declarative (the web settings page is read-only); keys not set here
  # keep Immich's defaults. Published on the tailnet by `tailscale serve`
  # (HTTPS, MagicDNS cert) when the host runs Tailscale; never Funnel.
  flake.nixosModules.immich = {
    config,
    lib,
    pkgs,
    ...
  }: let
    cfg = config.preferences.immich;
    pkgsCuda = import inputs.nixpkgs {
      inherit (pkgs.stdenv.hostPlatform) system;
      config = {
        allowUnfree = true;
        cudaSupport = true;
      };
    };
    # passthru only: the server's store path stays the cached one.
    immichCuda = pkgs.immich.overrideAttrs (old: {
      passthru =
        old.passthru
        // {
          machine-learning = old.passthru.machine-learning.override {
            python3 = pkgs.python3.override {
              packageOverrides = _: _: {inherit (pkgsCuda.python3Packages) onnxruntime;};
            };
          };
        };
    });
    hostName = config.networking.hostName;
    tailnetName = (self.hosts.${hostName} or {}).tailnetName or hostName;
    port = 2283;
    externalDomain =
      "https://${tailnetName}.${self.tailnet.domain}"
      + lib.optionalString (cfg.tailscaleServePort != 443) ":${toString cfg.tailscaleServePort}";
  in {
    options.preferences.immich = {
      mediaLocation = lib.mkOption {
        type = lib.types.path;
        default = "/var/lib/immich";
        description = ''
          Library root (originals, thumbnails, DB dumps). The same path on
          every host, so a migration is a plain copy/restore.
        '';
      };
      tailscaleServePort = lib.mkOption {
        type = lib.types.port;
        default = 443;
        description = "HTTPS port `tailscale serve` publishes Immich on.";
      };
      cuda = lib.mkEnableOption "CUDA onnxruntime for Immich's machine learning";
    };

    config = {
      # Pinned rather than picked by system.stateVersion (butternut's 23.05
      # would get 14, EOL 2026-11): 17 is what VectorChord was checked against
      # above, and the same major on every host keeps the butternut ->
      # peacelily move a plain dump/restore. A host already running another
      # Postgres gets an eval conflict here and has to choose.
      services.postgresql.package = pkgs.postgresql_17;

      services.immich = {
        enable = true;
        package =
          if cfg.cuda
          then immichCuda
          else pkgs.immich;
        # Server and ML units both: PrivateDevices off, these allowed (the
        # NVIDIA set ai-server admits for Piper).
        accelerationDevices = lib.mkIf cfg.cuda [
          "char-nvidia-uvm"
          "char-nvidia-frontend"
          "char-nvidia-caps"
          "char-nvidiactl"
        ];
        host = "127.0.0.1";
        inherit port;
        openFirewall = false;
        inherit (cfg) mediaLocation;
        machine-learning.enable = true;
        # Immich 3.4 config-file keys (server/src/dtos/config.dto.ts).
        settings = {
          storageTemplate = {
            enabled = true;
            template = "{{y}}/{{y}}-{{MM}}-{{dd}}/{{filename}}";
          };
          # Immich's defaults, made explicit: the restic backup (phase 2)
          # runs after this dump.
          backup.database = {
            enabled = true;
            cronExpression = "0 02 * * *";
            keepLastAmount = 14;
          };
          newVersionCheck.enabled = false; # Nix pins the version
          server = {inherit externalDomain;};
          # The ML unit binds `localhost` (module default), so not 127.0.0.1.
          machineLearning.urls = ["http://localhost:3003"];
          # Map tiles load in the *browser*. Immich's default
          # (tiles.immich.cloud, Cloudflare 188.114.96.6/97.6) was unreachable
          # from Cairo Wi-Fi (2026-11-23: TCP and ping dropped, other
          # Cloudflare ranges fine), so the map stayed blank. OpenFreeMap:
          # free, no key, MapLibre styles; style, tiles, fonts and sprites
          # all on tiles.openfreemap.org. No CSP to widen (Immich only sends
          # one with IMMICH_HELMET_FILE).
          map = {
            lightStyle = "https://tiles.openfreemap.org/styles/liberty";
            darkStyle = "https://tiles.openfreemap.org/styles/dark";
          };
        };
      };

      # Publish the loopback service on the tailnet (copied from
      # agent-opencode's opencode-tailscale-serve). Runs as root; the serve
      # config persists in tailscaled state. No Funnel.
      systemd.services.immich-tailscale-serve = lib.mkIf config.services.tailscale.enable {
        description = "Tailscale Serve for Immich";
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
            if tailscale serve --bg --https=${toString cfg.tailscaleServePort} http://127.0.0.1:${toString port}; then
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
