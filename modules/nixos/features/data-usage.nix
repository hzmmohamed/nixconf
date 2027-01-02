{self, ...}: {
  # Data usage: who used the household quota, by program, container (CI
  # job) and T3 thread, kept as history (design:
  # docs/superpowers/specs/2026-12-03-data-usage-design.md; UI decisions:
  # design/data-usage/decision.md).
  #
  #   data-usage-collector  root service: bpftrace counts socket bytes per
  #                         cgroup, Python labels and stores them in
  #                         /var/lib/data-usage (root:data-usage, 0640);
  #                         serves GET /routes (tailnet route per peer) on
  #                         the trusted networks for the phone's tile
  #   data-usage-refresh    user timer (5 min): Claude tokens, T3 thread
  #                         titles, ~/.local/state/data-usage/report.html,
  #                         over-pace / 80 % / 95 % notifications, and a
  #                         sample of each Claude login's 5-hour / weekly
  #                         usage % (limits.py: the account's usage endpoint,
  #                         with Claude Code's own OAuth token, never stored)
  #   data-usage            CLI and the waybar cell (GB today + verdict)
  #
  # Private settings (reset day, quota, butternut's share, top-ups) live only
  # in ~/.config/data-usage/settings.json: `data-usage set reset-day N`.
  # Usage data never reaches an agent: the CLI refuses inside agent
  # sessions and agent users are not in the data-usage group.
  flake.nixosModules.data-usage = {
    config,
    lib,
    pkgs,
    ...
  }: let
    cfg = config.preferences.data-usage;
    user = config.preferences.user.name;
    src = ./data-usage;
    # The report's colours: the system design tokens (Linen), inlined whole
    # into the page by report.py; fixed, not the desktop palette.
    tokensCss = ../../../design/tokens/system/tokens.css;
    py = pkgs.python3;
    docker = config.virtualisation.docker;
    phoneIps =
      lib.filter (ip: ip != null) (lib.mapAttrsToList (_: h: h.ts4 or null)
        (lib.filterAttrs (_: h: lib.elem "phone" (h.roles or [])) self.hosts));
    tailscale = config.services.tailscale;
    # POST /wake/<host> for the phones, where this host sends magic packets
    # (imports features/wake-on-lan.nix): registry hosts with a mac, not itself.
    wakeArgs = lib.optionals (config.preferences ? wakeOnLan) (
      ["--wake-cmd" (lib.getExe config.preferences.wakeOnLan.package)]
      ++ lib.concatMap (n: ["--wake-host" n]) (lib.attrNames (lib.filterAttrs
        (n: h: (h.mac or null) != null && n != config.networking.hostName)
        self.hosts))
    );

    toolPath =
      [pkgs.iproute2 config.networking.networkmanager.package pkgs.vnstat]
      ++ lib.optional docker.enable docker.package
      ++ lib.optional tailscale.enable tailscale.package;

    cli =
      pkgs.runCommand "data-usage" {
        nativeBuildInputs = [pkgs.makeWrapper];
        meta.mainProgram = "data-usage";
      } ''
        makeWrapper ${py}/bin/python3 $out/bin/data-usage \
          --add-flags ${src}/cli.py \
          --set DATA_USAGE_TOKENS_CSS ${tokensCss} \
          --suffix PATH : /etc/profiles/per-user/${user}/bin:${lib.makeBinPath ([pkgs.git pkgs.libnotify pkgs.xdg-utils pkgs.bash pkgs.systemd] ++ lib.optional tailscale.enable tailscale.package)}
      '';
    exe = lib.getExe cli;
    # Open the report (optionally at a tab anchor) at once: the refresh timer
    # keeps it at most 5 minutes old, and a refresh takes 10-30 s. Only when
    # there is no report yet, refresh first. A script, so the launcher's Exec=
    # stays a bare path (desktop entries forbid ; ' $).
    openScript = pkgs.writeShellScript "data-usage-open" ''
      report="$HOME/.local/state/data-usage/report.html"
      [ -e "$report" ] || err=$(${exe} refresh 2>&1 >/dev/null) || true
      if [ ! -e "$report" ]; then
        # Never fail silently: say why there is nothing to open.
        ${pkgs.libnotify}/bin/notify-send -a "Data usage" -i network-transmit-receive "No report yet" \
          "''${err:-The collector has not written any data yet; try again in a few minutes.}"
        exit 0
      fi
      exec ${pkgs.xdg-utils}/bin/xdg-open "file://$report''${1:-}"
    '';
    openReport = anchor: "${openScript} ${anchor}";
  in {
    options.preferences.data-usage = {
      routesPort = lib.mkOption {
        type = lib.types.port;
        default = 8193;
        description = "Port of GET /routes (tailnet route per peer), open on the trusted networks only.";
      };
    };

    config = {
      users.groups.data-usage.members = [user];
      # Read access for the user by ACL as well as the group: a new group only
      # reaches processes started after the next login, and with lingering the
      # user manager (waybar, the refresh timer) outlives logins. `A+` is
      # recursive; the default entry covers files the collector creates later.
      systemd.tmpfiles.rules = [
        "d /var/lib/data-usage 0750 root data-usage -"
        "A+ /var/lib/data-usage - - - - u:${user}:r-x,d:u:${user}:r--"
      ];
      environment.systemPackages = [cli];

      systemd.services.data-usage-collector = {
        description = "Data usage: per-process, per-thread quota accounting";
        wantedBy = ["multi-user.target"];
        after = ["network.target" "NetworkManager.service"] ++ lib.optional docker.enable "docker.service";
        path = toolPath;
        serviceConfig = {
          ExecStart = lib.escapeShellArgs [
            "${py}/bin/python3"
            "${src}/collector.py"
            "--probe"
            "${src}/probe.bt"
            "--bpftrace"
            "${pkgs.bpftrace}/bin/bpftrace"
          ];
          Group = "data-usage";
          UMask = "0027";
          StateDirectory = "data-usage";
          StateDirectoryMode = "0750";
          Restart = "always";
          RestartSec = 10;
          Nice = 10;
          MemoryMax = "512M";
          ProtectSystem = "strict";
          ProtectHome = "read-only";
          PrivateTmp = true;
          NoNewPrivileges = true;
          # SIGTERM to the collector only: it stops bpftrace itself, so the
          # probe's END block flushes the last partial minute.
          KillMode = "mixed";
          LimitNOFILE = 8192;
          # Root, but only what the probe and the labelling need: BPF and
          # perf for bpftrace, ptrace + DAC read for other users' /proc and
          # the isolated agents' transcripts.
          CapabilityBoundingSet = [
            "CAP_SYS_ADMIN"
            "CAP_BPF"
            "CAP_PERFMON"
            "CAP_SYS_PTRACE"
            "CAP_DAC_READ_SEARCH"
            "CAP_DAC_OVERRIDE"
            "CAP_SYS_RESOURCE"
            "CAP_IPC_LOCK"
          ];
          RestrictAddressFamilies = ["AF_UNIX" "AF_NETLINK" "AF_INET" "AF_INET6"];
          ProtectKernelModules = true;
          ProtectControlGroups = true;
          ProtectClock = true;
          ProtectHostname = true;
          RestrictRealtime = true;
          RestrictSUIDSGID = true;
          LockPersonality = true;
        };
      };

      # GET /routes for the phone's tile: its own unprivileged unit (a network
      # listener doesn't share the collector's root). Reads the store through
      # the data-usage group; today's GB only for the registry's phones, and
      # only about themselves. POST /wake/<host> for the same phones (wakeArgs).
      systemd.services.data-usage-routes = {
        description = "Data usage: tailnet route per peer (GET /routes)";
        wantedBy = ["multi-user.target"];
        after = ["network.target" "data-usage-collector.service"] ++ lib.optional tailscale.enable "tailscaled.service";
        path = lib.optional tailscale.enable tailscale.package;
        serviceConfig = {
          ExecStart =
            lib.escapeShellArgs (["${py}/bin/python3" "${src}/routes.py" "--port" (toString cfg.routesPort)] ++ wakeArgs)
            + lib.concatMapStrings (ip: " --figures-for ${ip}") phoneIps;
          DynamicUser = true;
          SupplementaryGroups = ["data-usage"];
          Restart = "always";
          RestartSec = 10;
          MemoryMax = "128M";
          LimitNOFILE = 256;
          CapabilityBoundingSet = "";
          RestrictAddressFamilies = ["AF_UNIX" "AF_INET" "AF_INET6"];
          SystemCallFilter = ["@system-service"];
          ProtectHome = true;
          PrivateTmp = true;
          PrivateDevices = true;
          ProtectKernelTunables = true;
          ProtectKernelModules = true;
          ProtectControlGroups = true;
          RestrictNamespaces = true;
          LockPersonality = true;
          MemoryDenyWriteExecute = true;
        };
      };

      # vnstat keeps its own per-interface history; the tailnet joins it.
      systemd.services.vnstat-tailnet = lib.mkIf (config.services.vnstat.enable && tailscale.enable) {
        description = "vnstat: track tailscale0";
        after = ["vnstat.service" "tailscaled.service"];
        wantedBy = ["multi-user.target"];
        serviceConfig = {
          Type = "oneshot";
          RemainAfterExit = true;
          ExecStart = "${pkgs.bash}/bin/bash -c '${pkgs.vnstat}/bin/vnstat --dbiflist | grep -qw tailscale0 || ${pkgs.vnstat}/bin/vnstat --add -i tailscale0'";
        };
      };

      preferences.trustedNetworks.allowedTCPPorts = [cfg.routesPort];

      home-manager.users.${user} = {
        systemd.user.services.data-usage-refresh = {
          Unit.Description = "Data usage: tokens, threads, report page, warnings";
          Service = {
            Type = "oneshot";
            ExecStart = "${exe} refresh";
            Nice = 10;
          };
        };
        systemd.user.timers.data-usage-refresh = {
          Unit.Description = "Data usage: refresh every 5 minutes";
          Timer = {
            OnStartupSec = "1min";
            OnUnitActiveSec = "5min";
          };
          Install.WantedBy = ["timers.target"];
        };

        xdg.desktopEntries.data-usage = lib.mkIf config.preferences.desktop.enable {
          name = "Data usage";
          comment = "Quota use by day, program and thread";
          exec = "${openScript}";
          icon = "network-transmit-receive";
          categories = ["Network" "Monitor"];
          terminal = false;
        };

        # The cell's place in the bar (by the disk) and its colours: waybar.nix.
        programs.waybar.settings.mainBar = lib.mkIf (config.preferences.desktopShell == "waybar") {
          "custom/data-usage" = {
            exec = "${exe} bar";
            return-type = "json";
            format = "󰓡\n<span size='${toString (self.design.type.size.caption * 768)}'>{}</span>";
            justify = "center";
            interval = 60;
            signal = 16;
            on-click = openReport "";
            on-click-right = openReport "'#threads'";
          };
        };
      };
    };
  };

  perSystem = {pkgs, ...}: {
    checks.data-usage = pkgs.runCommand "data-usage-check" {nativeBuildInputs = [pkgs.python3];} ''
      cp -r ${./data-usage} data-usage
      export HOME=$TMPDIR
      export DATA_USAGE_TOKENS_CSS=${../../../design/tokens/system/tokens.css}
      export DATA_USAGE_TOKENS_JSON=${../../../design/tokens/system/tokens.json}
      export DATA_USAGE_DDC_PY=${../../packages/design-data-check.py}
      python3 -m unittest discover -s data-usage/tests -v
      touch $out
    '';
  };
}
