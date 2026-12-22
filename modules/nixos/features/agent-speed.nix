# Agent speed: hooks that stop agents waiting blind, a machine-wide slot
# wrapper for heavy commands, and a nightly report of where agents' time
# went. Design: routelab docs/plans/2026-12-22-agent-speed-design.md §3, §6–§8;
# here: docs/plans/2026-12-22-agent-speed.md. Contributes to
# `flake.nixosModules.agent-common` (like agent-env.nix).
#
#   agent-guard pre|post   Claude Code hooks (both accounts): PreToolUse on
#                          Bash blocks foreground sleeps > 5 s, self-matching
#                          `pgrep -f` loops and CI watching, warns on the rest;
#                          PostToolUse flags slow commands (against their usual
#                          duration) and fixed waits written into scripts
#   heavy <cmd>            counting semaphore over flock'd slots in
#                          /run/agent-heavy (half the cores, HEAVY_SLOTS)
#   agent-svc              supporting servers as transient user units with
#                          readiness, leases and session-bound lifetime
#                          (docs/plans/2026-12-22-agent-svc.md); SessionEnd
#                          hook + 5-minute idle reaper
#   agent-time             transcript scan/report/usual durations; nightly
#                          user timer; pushes daily rows to GreptimeDB when
#                          `preferences.agents.time.greptimeUrl` is set
#
# Claude Code's own OpenTelemetry export (`preferences.agents.claudeTelemetry`)
# is off by default.
_: {
  flake.nixosModules.agent-common = {
    config,
    lib,
    pkgs,
    ...
  }: let
    cfg = config.preferences.agents;
    user = config.preferences.user.name;
    src = ./agent-speed;

    # One store dir with the modules byte-compiled (a hook pays interpreter
    # start on every tool call: no compile on top) and a tiny entry stub
    # per tool. -E: a dev shell's PYTHONPATH never reaches the hook.
    agentSpeed =
      pkgs.runCommand "agent-speed" {
        # A compiled wrapper: no bash start in front of every hook call.
        nativeBuildInputs = [pkgs.makeBinaryWrapper];
        meta.mainProgram = "agent-time";
      } ''
        lib=$out/lib/agent-speed
        mkdir -p $lib $out/bin $out/share/agent-time
        cp ${src}/speedlib.py ${src}/agent_guard.py ${src}/heavy.py ${src}/agent_time.py ${src}/agent_svc.py $lib/
        cp ${src}/grafana/agent-time.json $out/share/agent-time/
        for t in agent_guard:agent-guard heavy:heavy agent_time:agent-time agent_svc:agent-svc; do
          mod=''${t%%:*} name=''${t#*:}
          printf 'import sys, %s\nif __name__ == "__main__":\n    sys.exit(%s.main(sys.argv))\n' "$mod" "$mod" > $lib/main-$name.py
          makeWrapper ${pkgs.python3}/bin/python3 $out/bin/$name \
            --add-flags "-E -S $lib/main-$name.py" \
            --set-default AGENT_TIME_DASHBOARD $out/share/agent-time/agent-time.json
        done
        ${pkgs.python3}/bin/python3 -m compileall -q --invalidation-mode unchecked-hash $lib
      '';
    guard = mode: "${agentSpeed}/bin/agent-guard ${mode}";

    otelKeys = [
      "CLAUDE_CODE_ENABLE_TELEMETRY"
      "CLAUDE_CODE_ENHANCED_TELEMETRY_BETA"
      "CLAUDE_CODE_OTEL_SHUTDOWN_TIMEOUT_MS"
      "OTEL_METRICS_EXPORTER"
      "OTEL_LOGS_EXPORTER"
      "OTEL_TRACES_EXPORTER"
      "OTEL_EXPORTER_OTLP_PROTOCOL"
      "OTEL_EXPORTER_OTLP_ENDPOINT"
      "OTEL_EXPORTER_OTLP_TIMEOUT"
      "OTEL_EXPORTER_OTLP_LOGS_HEADERS"
      "OTEL_EXPORTER_OTLP_TRACES_HEADERS"
      "OTEL_METRIC_EXPORT_INTERVAL"
    ];
    tel = cfg.claudeTelemetry;
  in {
    options.preferences.agents = {
      time.greptimeUrl = lib.mkOption {
        type = lib.types.nullOr lib.types.str;
        default = null;
        example = "http://127.0.0.1:4000";
        description = ''
          GreptimeDB HTTP endpoint the nightly `agent-time scan` pushes its
          daily rows to (InfluxDB line protocol, db `public`). Down or null =
          skipped quietly. Only per-day aggregates leave the state dir, never
          command text.
        '';
      };
      claudeTelemetry = {
        enable = lib.mkEnableOption ''
          Claude Code's OpenTelemetry export (metrics, events and the beta
          traces) for every account, into an OTLP/HTTP receiver such as the
          routelab dev stack's GreptimeDB (`docker compose up greptimedb`).
          Prompts and tool arguments are not exported (OTEL_LOG_USER_PROMPTS /
          OTEL_LOG_TOOL_DETAILS stay unset). Export failures stay out of the
          session; a down receiver costs at most the 1 s shutdown flush'';
        endpoint = lib.mkOption {
          type = lib.types.str;
          default = "http://127.0.0.1:4000/v1/otlp";
          description = "OTLP/HTTP base URL (the SDK appends /v1/metrics, /v1/logs, /v1/traces).";
        };
      };
    };

    config = {
      preferences.agents.claudeToolHooks = {
        PreToolUse.Bash = [(guard "pre")];
        PostToolUse."Bash|Write|Edit|MultiEdit" = [(guard "post")];
      };

      # Stop fires at every turn end, so only SessionEnd ends a session's
      # services (leases taken for multi-turn use must survive turns).
      preferences.agents.claudeHooks.SessionEnd = ["${agentSpeed}/bin/agent-svc hook session-end"];

      preferences.agents.claudeEnvRemove = otelKeys;
      preferences.agents.claudeEnv = lib.mkIf tel.enable {
        CLAUDE_CODE_ENABLE_TELEMETRY = "1";
        CLAUDE_CODE_ENHANCED_TELEMETRY_BETA = "1";
        CLAUDE_CODE_OTEL_SHUTDOWN_TIMEOUT_MS = "1000";
        OTEL_METRICS_EXPORTER = "otlp";
        OTEL_LOGS_EXPORTER = "otlp";
        OTEL_TRACES_EXPORTER = "otlp";
        OTEL_EXPORTER_OTLP_PROTOCOL = "http/protobuf";
        OTEL_EXPORTER_OTLP_ENDPOINT = tel.endpoint;
        OTEL_EXPORTER_OTLP_TIMEOUT = "2000";
        # GreptimeDB: events into their own table; traces need its pipeline.
        OTEL_EXPORTER_OTLP_LOGS_HEADERS = "x-greptime-log-table-name=claude_code_events";
        OTEL_EXPORTER_OTLP_TRACES_HEADERS = "x-greptime-pipeline-name=greptime_trace_v1";
        OTEL_METRIC_EXPORT_INTERVAL = "60000";
      };

      # heavy's slots, shared by every user's agents (sticky, world-writable
      # like /tmp: the slot files are only ever opened for flock).
      systemd.tmpfiles.rules = ["d /run/agent-heavy 1777 root root -"];

      home-manager.users.${user} = {
        home.packages = [agentSpeed];

        systemd.user.services.agent-time = {
          Unit.Description = "agent-time: scan agent transcripts (state in ~/.local/state/agent-time)";
          Service = {
            Type = "oneshot";
            Nice = 15;
            IOSchedulingClass = "idle";
            ExecStart = "${agentSpeed}/bin/agent-time scan 3";
            Environment = lib.optional (cfg.time.greptimeUrl != null) "AGENT_TIME_GREPTIME_URL=${cfg.time.greptimeUrl}";
          };
        };
        systemd.user.services.agent-svc-reap = {
          Unit.Description = "agent-svc: stop idle and orphaned agent services";
          Service = {
            Type = "oneshot";
            ExecStart = "${agentSpeed}/bin/agent-svc reap";
          };
        };
        systemd.user.timers.agent-svc-reap = {
          Unit.Description = "agent-svc idle reaper";
          Timer = {
            OnActiveSec = "5min";
            OnUnitActiveSec = "5min";
          };
          Install.WantedBy = ["timers.target"];
        };
        systemd.user.timers.agent-time = {
          Unit.Description = "Nightly agent-time scan";
          Timer = {
            OnCalendar = "*-*-* 03:30";
            Persistent = true;
            RandomizedDelaySec = 600;
          };
          Install.WantedBy = ["timers.target"];
        };
      };
    };
  };

  perSystem = {pkgs, ...}: {
    checks.agent-speed = pkgs.runCommand "agent-speed-check" {nativeBuildInputs = [pkgs.python3 pkgs.bash pkgs.coreutils];} ''
      cp -r ${./agent-speed} agent-speed
      export HOME=$TMPDIR
      python3 -m unittest discover -s agent-speed/tests -v
      python3 -c 'import json,sys; json.load(open(sys.argv[1]))' agent-speed/grafana/agent-time.json
      touch $out
    '';
  };
}
