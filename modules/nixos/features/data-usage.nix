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
  #                         over-pace / 80 % / 95 % notifications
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
    py = pkgs.python3;
    docker = config.virtualisation.docker;
    phoneIps =
      lib.filter (ip: ip != null) (lib.mapAttrsToList (_: h: h.ts4 or null)
        (lib.filterAttrs (_: h: lib.elem "phone" (h.roles or [])) self.hosts));
    tailscale = config.services.tailscale;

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
          --suffix PATH : ${lib.makeBinPath ([pkgs.git pkgs.libnotify pkgs.xdg-utils pkgs.bash pkgs.systemd] ++ lib.optional tailscale.enable tailscale.package)}
      '';
    exe = lib.getExe cli;
    # Refresh, then open the report (optionally at a tab anchor). A script, so
    # the launcher's Exec= stays a bare path (desktop entries forbid ; ' $).
    openScript = pkgs.writeShellScript "data-usage-open" ''
      ${exe} refresh || true
      exec ${pkgs.xdg-utils}/bin/xdg-open "file://$HOME/.local/state/data-usage/report.html''${1:-}"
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
      environment.systemPackages = [cli];

      systemd.services.data-usage-collector = {
        description = "Data usage: per-process, per-thread quota accounting";
        wantedBy = ["multi-user.target"];
        after = ["network.target" "NetworkManager.service"] ++ lib.optional docker.enable "docker.service";
        path = toolPath;
        serviceConfig = {
          ExecStart =
            lib.escapeShellArgs [
              "${py}/bin/python3"
              "${src}/collector.py"
              "--probe"
              "${src}/probe.bt"
              "--bpftrace"
              "${pkgs.bpftrace}/bin/bpftrace"
              "--routes-port"
              (toString cfg.routesPort)
            ]
            # Today's GB in /routes only for the phones (hosts registry); every
            # other client, agent hosts included, gets routes without figures.
            + lib.concatMapStrings (ip: " --figures-for ${ip}") phoneIps;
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

      # Chart colours for the report, rendered per mode (light/dark).
      preferences.theme.files."data-usage.json" = p:
        builtins.toJSON {
          inherit (p) surface fg fgMuted fgFaint hairline hairlineSoft accent warning error success;
          inherit (p) series1 series2 series3 series4 seriesOther;
          surfaceLow = p.surfaceContainerLow;
        };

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
      python3 -m unittest discover -s data-usage/tests -v
      touch $out
    '';
  };
}
