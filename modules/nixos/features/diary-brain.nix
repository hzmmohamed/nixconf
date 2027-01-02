{
  inputs,
  self,
  ...
}: {
  # diary-brain: the voice diary's server (design: docs/plans/2026-11-28-voice-
  # diary-design.md §11; protocol: docs/plans/2026-11-29-diary-brain-protocol.md;
  # package: packages/diary-brain.nix). Grove pushes its sealed entries here
  # over the tailnet; the brain keeps them sealed, transcribes them with
  # faster-whisper and serves transcripts back.
  #
  #   API       127.0.0.1:`port`, published on the tailnet by `tailscale serve`
  #             (HTTPS, MagicDNS cert) on `tailscaleServePort`; never Funnel,
  #             no firewall port. Every request is signed by an enrolled device.
  #   metrics   127.0.0.1:`metricsPort` (Prometheus text), scraped by the
  #             monitoring feature when the host runs it.
  #   admin     /run/diary-brain/admin.sock, root/diary-brain only:
  #             `doas diary-brain status | enrol … | devices … | runs … | rerun … | purge …`
  #   state     /var/lib/diary-brain (0700): entries/<id>/{meta,audio}.pdy as
  #             uploaded (ciphertext) and brain.db (SQLCipher).
  #   secrets   secrets/<hostname>/diary-brain.yaml (`brain_key`: RSA-3072 PEM,
  #             `db_key`: 64 hex chars), encrypted to the host's SSH key and the
  #             offline diary-vault key only (.sops.yaml; never the primary key,
  #             which lives in the owner's home on agent hosts). Written by
  #             scripts/diary-brain-key.sh. Until the file exists the service is
  #             not installed (a warning says so).
  #
  # Analysis and semantic search (`analysis.*`, design 2027-01-01) call
  # llama-swap on loopback.
  #
  # No network beyond loopback (IPAddressDeny): the Whisper model is a store
  # path (`models`), nothing is downloaded at run time. Decrypted audio and
  # text only ever exist in the service's memory (no swap, no core dumps).
  # GPU: the model loads on the first job and unloads after `idleUnloadSec`
  # idle, so its ~1.5 GB of VRAM (turbo, int8_float16) is held only while
  # there is work, beside llama-swap.
  flake.nixosModules.diary-brain = {
    config,
    lib,
    pkgs,
    ...
  }: let
    cfg = config.services.diary-brain;
    hostName = config.networking.hostName;
    sopsFile = ../../.. + "/secrets/${hostName}/diary-brain.yaml";
    present = builtins.pathExists sopsFile;
    tailnetName = (self.hosts.${hostName} or {}).tailnetName or hostName;

    # The system's nixpkgs with cudaSupport, default config otherwise, so
    # faster-whisper/CTranslate2 come from cache.nixos-cuda.org. (ai-server's
    # CUDA set is 26.05, for llama.cpp only.)
    pkgsCuda = import inputs.nixpkgs {
      inherit (pkgs.stdenv.hostPlatform) system;
      config = {
        allowUnfree = true;
        cudaSupport = true;
      };
    };
    defaultPackage = self.diaryBrain.package {
      inherit pkgs;
      python3Packages =
        if cfg.cuda
        then pkgsCuda.python3Packages
        else pkgs.python3Packages;
    };

    stateDir = "/var/lib/diary-brain";
    configFile = pkgs.writeText "diary-brain.json" (builtins.toJSON {
      state_dir = stateDir;
      brain_key_file = config.sops.secrets."diary-brain-key".path;
      db_key_file = config.sops.secrets."diary-brain-db-key".path;
      admin_socket = "/run/diary-brain/admin.sock";
      listen_host = "127.0.0.1";
      listen_port = cfg.port;
      metrics_host = "127.0.0.1";
      metrics_port = cfg.metricsPort;
      models = lib.mapAttrs (_: toString) cfg.models;
      inherit (cfg) model device;
      compute_type = cfg.computeType;
      idle_unload_s = cfg.idleUnloadSec;
      max_audio_bytes = cfg.maxAudioBytes;
      max_photo_bytes = cfg.maxPhotoBytes;
      public_url = "https://${tailnetName}.${self.tailnet.domain}:${toString cfg.tailscaleServePort}";
      analysis_enabled = cfg.analysis.enable;
      llm_url = cfg.analysis.url;
      analysis_model = cfg.analysis.model;
      embed_model = cfg.analysis.embedModel;
      max_defer_hours = cfg.analysis.maxDeferHours;
      resident_models = cfg.analysis.residentModels;
    });
  in {
    options.services.diary-brain = {
      enable = lib.mkEnableOption "diary-brain, the voice diary's server";
      package = lib.mkOption {
        type = lib.types.package;
        default = defaultPackage;
        defaultText = lib.literalExpression "self.diaryBrain.package (CUDA Python set when `cuda`)";
        description = "The diary-brain package.";
      };
      cuda = lib.mkEnableOption "CUDA builds of faster-whisper/CTranslate2 (the ai-server package set) and the NVIDIA devices";
      port = lib.mkOption {
        type = lib.types.port;
        default = 8765;
        description = "Loopback port of the API (behind tailscale serve).";
      };
      metricsPort = lib.mkOption {
        type = lib.types.port;
        default = 9311;
        description = "Loopback port of the Prometheus metrics.";
      };
      tailscaleServePort = lib.mkOption {
        type = lib.types.port;
        default = 8443;
        description = "HTTPS port `tailscale serve` publishes the API on (443 stays free for Immich).";
      };
      models = lib.mkOption {
        type = lib.types.attrsOf lib.types.path;
        default = self.diaryBrain.models pkgs;
        defaultText = lib.literalExpression "self.diaryBrain.models pkgs";
        description = "CTranslate2 Whisper models by name; `diary-brain rerun --model <name>` picks one.";
      };
      model = lib.mkOption {
        type = lib.types.str;
        default = "large-v3-turbo";
        description = "Model new uploads are transcribed with (its run is the ingest run).";
      };
      device = lib.mkOption {
        type = lib.types.enum ["cuda" "cpu"];
        default =
          if cfg.cuda
          then "cuda"
          else "cpu";
        defaultText = lib.literalExpression ''if cuda then "cuda" else "cpu"'';
        description = "CTranslate2 device.";
      };
      computeType = lib.mkOption {
        type = lib.types.str;
        default =
          if cfg.cuda
          then "int8_float16"
          else "int8";
        defaultText = lib.literalExpression ''if cuda then "int8_float16" else "int8"'';
        description = "CTranslate2 compute type (part of each run's model_id).";
      };
      idleUnloadSec = lib.mkOption {
        type = lib.types.ints.positive;
        default = 300;
        description = "Unload the model (free its VRAM) after this long without a job.";
      };
      maxAudioBytes = lib.mkOption {
        type = lib.types.ints.positive;
        default = 256 * 1024 * 1024;
        description = "Largest audio.pdy accepted in one upload.";
      };
      maxPhotoBytes = lib.mkOption {
        type = lib.types.ints.positive;
        default = 8 * 1024 * 1024;
        description = "Largest photo-<id>.pdy accepted in one upload.";
      };
      analysis = {
        enable = lib.mkOption {
          type = lib.types.bool;
          default = config.services.llama-swap.enable;
          defaultText = lib.literalExpression "services.llama-swap.enable";
          description = "Analyse transcripts (mood guess, mentions) and index them for semantic search.";
        };
        url = lib.mkOption {
          type = lib.types.str;
          default = "http://127.0.0.1:${toString config.services.llama-swap.port}";
          defaultText = lib.literalExpression ''"http://127.0.0.1:''${toString services.llama-swap.port}"'';
          description = "llama-swap's base URL. Loopback: the service can reach nothing else.";
        };
        model = lib.mkOption {
          type = lib.types.str;
          default = "diary:9b";
          description = "llama-swap model that analyses entries (features/ai-server.nix: no cache, unlisted).";
        };
        embedModel = lib.mkOption {
          type = lib.types.str;
          default = "qwen3-embedding:0.6b";
          description = "llama-swap model that embeds sentences and search queries.";
        };
        maxDeferHours = lib.mkOption {
          type = lib.types.ints.unsigned;
          default = 24;
          description = "Analysis waits at most this long for other models to unload before taking its turn.";
        };
        residentModels = lib.mkOption {
          type = lib.types.listOf lib.types.str;
          default = config.services.llama-swap.settings.groups.resident.members or [];
          defaultText = lib.literalExpression "services.llama-swap.settings.groups.resident.members or []";
          description = "Always-loaded models, which analysis never waits for.";
        };
      };
    };

    config = lib.mkIf cfg.enable (lib.mkMerge [
      {
        assertions = [
          {
            assertion = cfg.models ? ${cfg.model};
            message = "services.diary-brain.model (${cfg.model}) is not in services.diary-brain.models.";
          }
          {
            # Grove seals a photo as one frame of up to 4 MiB plus the PDY1 header (recipients).
            assertion = cfg.maxPhotoBytes >= 4 * 1024 * 1024 + 64 * 1024;
            message = "services.diary-brain.maxPhotoBytes (${toString cfg.maxPhotoBytes}) must be at least 4 MiB + 64 KiB (4259840): Grove's photos are up to one 4 MiB frame plus the header, and smaller limits refuse them.";
          }
        ];
        warnings = lib.optional (!present) ''
          diary-brain: secrets/${hostName}/diary-brain.yaml does not exist yet, so the
          service is not installed. Run scripts/diary-brain-key.sh (docs/plans/
          2026-11-17-user-actions.md, "Diary brain"), then deploy again.'';
      }
      (lib.mkIf present {
        users.users.diary-brain = {
          isSystemUser = true;
          group = "diary-brain";
          home = stateDir;
        };
        users.groups.diary-brain = {};

        sops.secrets."diary-brain-key" = {
          inherit sopsFile;
          key = "brain_key";
          owner = "diary-brain";
          mode = "0400";
          restartUnits = ["diary-brain.service"];
        };
        sops.secrets."diary-brain-db-key" = {
          inherit sopsFile;
          key = "db_key";
          owner = "diary-brain";
          mode = "0400";
          restartUnits = ["diary-brain.service"];
        };

        environment.etc."diary-brain/config.json".source = configFile;
        # The CLI (admin socket: needs doas).
        environment.systemPackages = [cfg.package];

        systemd.services.diary-brain = {
          description = "diary-brain (voice diary server)";
          wantedBy = ["multi-user.target"];
          # After llama-swap, so the boot backlog pass finds it listening (else one LlmError
          # and a wait of defer_recheck_s). Ordering only: it doesn't pull llama-swap in.
          after = ["network.target"] ++ lib.optional (cfg.analysis.enable && config.services.llama-swap.enable) "llama-swap.service";
          restartTriggers = [configFile];
          environment = {
            DIARY_BRAIN_CONFIG = "/etc/diary-brain/config.json";
            HOME = stateDir;
            HF_HUB_OFFLINE = "1";
            PYTHONDONTWRITEBYTECODE = "1";
          };
          serviceConfig =
            {
              ExecStart = "${lib.getExe cfg.package} serve";
              User = "diary-brain";
              Group = "diary-brain";
              StateDirectory = "diary-brain";
              StateDirectoryMode = "0700";
              RuntimeDirectory = "diary-brain";
              RuntimeDirectoryMode = "0750";
              UMask = "0077";
              Restart = "on-failure";
              RestartSec = 10;

              # Plaintext stays in RAM: no swap, no core dumps.
              MemorySwapMax = 0;
              LimitCORE = 0;
              MemoryMax = "12G";

              # Loopback only: tailscale serve reaches it, nothing leaves.
              IPAddressAllow = ["localhost"];
              IPAddressDeny = "any";
              RestrictAddressFamilies = ["AF_UNIX" "AF_INET" "AF_INET6"];

              NoNewPrivileges = true;
              ProtectSystem = "strict";
              ProtectHome = true;
              PrivateTmp = true;
              ProtectKernelTunables = true;
              ProtectKernelModules = true;
              ProtectKernelLogs = true;
              ProtectControlGroups = true;
              ProtectClock = true;
              ProtectHostname = true;
              RestrictNamespaces = true;
              RestrictRealtime = true;
              RestrictSUIDSGID = true;
              LockPersonality = true;
              CapabilityBoundingSet = "";
              AmbientCapabilities = "";
              SystemCallArchitectures = "native";
              SystemCallFilter = ["@system-service"];
              PrivateDevices = !cfg.cuda;
            }
            // lib.optionalAttrs cfg.cuda {
              # The NVIDIA devices, as ai-server admits them for Piper.
              DeviceAllow = [
                "char-nvidia-uvm"
                "char-nvidia-frontend"
                "char-nvidia-caps"
                "char-nvidiactl"
              ];
            };
        };

        # Publish the loopback API on the tailnet (as features/immich.nix). Runs as
        # root; the serve config persists in tailscaled's state. No Funnel.
        systemd.services.diary-brain-tailscale-serve = lib.mkIf config.services.tailscale.enable {
          description = "Tailscale Serve for diary-brain";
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
              if tailscale serve --bg --https=${toString cfg.tailscaleServePort} http://127.0.0.1:${toString cfg.port}; then
                exit 0
              fi
              sleep 5
            done
            echo "tailscale serve failed (logged in? HTTPS certificates enabled for the tailnet?)" >&2
            exit 1
          '';
        };

        services.prometheus.scrapeConfigs = lib.mkIf config.services.prometheus.enable [
          {
            job_name = "diary_brain";
            static_configs = [{targets = ["127.0.0.1:${toString cfg.metricsPort}"];}];
          }
        ];

        persistance.directories = [
          {
            directory = stateDir;
            user = "diary-brain";
            group = "diary-brain";
            mode = "0700";
          }
        ];
      })
    ]);
  };
}
