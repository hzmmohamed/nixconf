# Agents first, models second: how coding agents (T3/OpenCode/agent-run in
# user.slice, nix builds in nix-daemon) share a box with local AI services
# (llama-swap, Kokoro). Host-agnostic: any agent host with model services
# imports it (peacelily today; butternut once it stays home, without a
# redesign). Design + numbers: docs/plans/2026-11-29-peacelily-agent-host.md.
#
#   CPU     model services move to ai.slice (CPUWeight 25 vs 100 for
#           user.slice and system.slice): work-conserving, so a model gets
#           every core while agents are idle and ~1/9 of the CPU under
#           contention. No AllowedCPUs pinning (it would cap the models even
#           on an idle box, and builds scale to every core).
#   RAM     user.slice gets MemoryLow (agents' memory is reclaimed last);
#           ai.slice gets a small MemoryLow (the resident models' host RAM)
#           that also caps what a llama-swap MemoryLow can protect (cgroup
#           protection never exceeds the parent's), plus a soft MemoryHigh.
#   oomd    ai.slice is killed at 30% memory pressure (agent slices: 50%),
#           nix-daemon avoided: a thrashing model goes before a build.
#   unload  model-governor (stdlib Python) unloads llama-swap's on-demand
#           models when memory runs short or the agent cgroups stay busy;
#           the resident group is never touched. `model-governor status`
#           shows what it sees, `model-governor unload` frees RAM/VRAM now.
#   nix     optional max-jobs/cores for the daemon (16 GB boxes).
#
# Check:  systemctl status ai.slice;  model-governor status
#         journalctl -u model-governor;  oomctl
{...}: {
  flake.nixosModules.agent-scheduling = {
    config,
    lib,
    pkgs,
    ...
  }: let
    cfg = config.preferences.agentScheduling;
    swap = config.services.llama-swap;
    swapSettings = swap.settings or {};

    # llama-swap's never-unloaded models: persistent groups + ttl 0.
    residentFromSwap = lib.unique (
      lib.concatMap (g: lib.optionals (g.persistent or false) (g.members or []))
      (lib.attrValues (swapSettings.groups or {}))
      ++ lib.attrNames (lib.filterAttrs (_: m: (m.ttl or null) == 0) (swapSettings.models or {}))
    );
    # Each model's own llama-server (its /metrics says whether a request is
    # in flight), from the fixed `proxy` URLs in ai-server.nix.
    proxies = lib.filterAttrs (_: p: p != null) (lib.mapAttrs (_: m: m.proxy or null) (swapSettings.models or {}));

    governorConfig = pkgs.writeText "model-governor.json" (builtins.toJSON ({
        url = "http://127.0.0.1:${toString (swap.port or 9292)}";
        resident = cfg.governor.residentModels;
        inherit (cfg.governor) busyModels;
        inherit proxies;
        inherit (cfg.governor) agentCgroups;
      }
      // cfg.governor.thresholds));

    governor =
      pkgs.runCommand "model-governor" {
        nativeBuildInputs = [pkgs.makeWrapper];
        meta.mainProgram = "model-governor";
      } ''
        makeWrapper ${pkgs.python3}/bin/python3 $out/bin/model-governor \
          --add-flags ${./agent-scheduling/model_governor.py}
      '';
  in {
    options.preferences.agentScheduling = {
      modelServices = lib.mkOption {
        type = lib.types.listOf lib.types.str;
        default = lib.optional (swap.enable or false) "llama-swap";
        defaultText = lib.literalExpression ''lib.optional services.llama-swap.enable "llama-swap"'';
        example = ["llama-swap" "kokoro-tts"];
        description = "System services moved into ai.slice (low CPU/IO weight, capped protection).";
      };

      ai = {
        cpuWeight = lib.mkOption {
          type = lib.types.ints.between 1 10000;
          default = 25;
          description = "CPUWeight (and IOWeight) of ai.slice; user.slice and system.slice keep 100.";
        };
        memoryLow = lib.mkOption {
          type = lib.types.str;
          default = "2G";
          description = ''
            MemoryLow of ai.slice: what the resident models' host RAM needs.
            Also the ceiling for any MemoryLow set on the services inside.
          '';
        };
        memoryHigh = lib.mkOption {
          type = lib.types.str;
          default = "65%";
          description = "MemoryHigh of ai.slice (throttle + reclaim above it; no hard MemoryMax).";
        };
      };

      agents.memoryLow = lib.mkOption {
        type = lib.types.str;
        default = "25%";
        description = ''
          MemoryLow of user.slice (T3 agents, OpenCode, agent-run, shells):
          reclaimed after everything unprotected. memory-guard's MemoryMin
          (the session reserve) stays underneath.
        '';
      };

      nix = {
        maxJobs = lib.mkOption {
          type = lib.types.nullOr lib.types.ints.positive;
          default = null;
          description = "nix.settings.max-jobs (null: leave as is).";
        };
        cores = lib.mkOption {
          type = lib.types.nullOr lib.types.ints.unsigned;
          default = null;
          description = "nix.settings.cores per build job (null: leave as is).";
        };
      };

      governor = {
        enable = lib.mkOption {
          type = lib.types.bool;
          default = swap.enable or false;
          defaultText = lib.literalExpression "services.llama-swap.enable";
          description = "Run model-governor (unloads llama-swap's on-demand models for agents).";
        };
        residentModels = lib.mkOption {
          type = lib.types.listOf lib.types.str;
          default = residentFromSwap;
          defaultText = lib.literalExpression "llama-swap's persistent group members and ttl = 0 models";
          description = "Models the governor never unloads.";
        };
        busyModels = lib.mkOption {
          type = lib.types.nullOr (lib.types.listOf lib.types.str);
          default = null;
          example = ["qwen3.6:35b-a3b"];
          description = ''
            Models the "agents busy" rule unloads (CPU/RAM-heavy ones; a
            GPU-only model costs agents little). null: every on-demand
            model. Memory pressure always takes every on-demand model.
          '';
        };
        agentCgroups = lib.mkOption {
          type = lib.types.listOf lib.types.str;
          default = ["user.slice" "system.slice/nix-daemon.service"];
          description = "Cgroups (under /sys/fs/cgroup) whose CPU use counts as agent work.";
        };
        thresholds = lib.mkOption {
          type = lib.types.attrsOf (lib.types.oneOf [lib.types.int lib.types.float]);
          default = {};
          example = {
            busyCores = 6;
            idleSeconds = 300;
          };
          description = ''
            Overrides for model_governor.py's DEFAULTS: minAvailableMiB (2048),
            criticalAvailableMiB (1024), psiSomeAvg10 (15), busyCores (4),
            busyWindowSeconds (60), idleSeconds (120), pressureIdleSeconds
            (20), cooldownSeconds (30), intervalSeconds (5).
          '';
        };
      };
    };

    config = lib.mkMerge [
      {
        systemd.slices.ai = {
          description = "Local AI model services (yield to agents)";
          sliceConfig = {
            CPUWeight = cfg.ai.cpuWeight;
            IOWeight = cfg.ai.cpuWeight;
            MemoryLow = cfg.ai.memoryLow;
            MemoryHigh = cfg.ai.memoryHigh;
            ManagedOOMMemoryPressure = "kill";
            ManagedOOMMemoryPressureLimit = "30%";
          };
        };

        systemd.services = lib.mkMerge [
          (lib.genAttrs cfg.modelServices (_: {serviceConfig.Slice = "ai.slice";}))
          {
            # The daemon runs agents' builds: oomd should pick a model first.
            nix-daemon.serviceConfig.ManagedOOMPreference = "avoid";
          }
          (lib.mkIf (lib.elem "llama-swap" cfg.modelServices) {
            # Kernel OOM: llama-server before agents (user units sit at 100).
            llama-swap.serviceConfig.OOMScoreAdjust = lib.mkDefault 300;
          })
        ];

        systemd.slices.user.sliceConfig.MemoryLow = cfg.agents.memoryLow;

        nix.settings = lib.mkMerge [
          (lib.mkIf (cfg.nix.maxJobs != null) {max-jobs = cfg.nix.maxJobs;})
          (lib.mkIf (cfg.nix.cores != null) {inherit (cfg.nix) cores;})
        ];
      }

      (lib.mkIf cfg.governor.enable {
        environment.etc."model-governor.json".source = governorConfig;
        environment.systemPackages = [governor];

        systemd.services.model-governor = {
          description = "Unload on-demand llama-swap models when agents need the box";
          after = ["llama-swap.service"];
          wantedBy = ["multi-user.target"];
          restartTriggers = [governorConfig];
          serviceConfig = {
            ExecStart = "${lib.getExe governor} run";
            Restart = "always";
            RestartSec = 10;
            DynamicUser = true;
            # Small and must keep running when the box is short of memory.
            MemoryMax = "64M";
            ManagedOOMPreference = "omit";
            OOMScoreAdjust = -500;
            CPUWeight = 200;
            ProtectSystem = "strict";
            ProtectHome = true;
            PrivateTmp = true;
            NoNewPrivileges = true;
            RestrictAddressFamilies = ["AF_INET" "AF_INET6"];
            IPAddressAllow = "localhost";
            IPAddressDeny = "any";
          };
        };
      })
    ];
  };

  perSystem = {pkgs, ...}: {
    checks.agent-scheduling = pkgs.runCommand "agent-scheduling-check" {nativeBuildInputs = [pkgs.python3];} ''
      cp -r ${./agent-scheduling} agent-scheduling
      python3 -m unittest discover -s agent-scheduling/tests -v
      touch $out
    '';
  };
}
