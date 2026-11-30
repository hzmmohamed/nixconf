# agent-broker: run agent commands as per-project Unix users
# (docs/plans/2026-11-28-t3-separate-user-spike.md §3). Reusable module
# `services.agent-broker`; nixconf wires it from `agent-t3code` later.
#
# Pieces:
#   - a root broker behind /run/agent-broker/sock (socket activation,
#     Accept=yes, mode 0660 root:<socketGroup>): validates a request against
#     /etc/agent-broker/projects.json and runs `systemd-run --pipe --wait
#     --uid=agent-<project> -p <sandbox…>` with the caller's stdio;
#   - `agent-brokered <cmd> …`, the client, and one `<name>-brokered`
#     wrapper per `commands.<name>` (what T3's `binaryPath` points at);
#   - `t3-terminal-shell` (T3CODE_TERMINAL_SHELL): a brokered shell, so a
#     T3 terminal in a thread is a shell as that project's user;
#   - per project: user `agent-<p>`, group `proj-<p>` (caller + agent),
#     slice `agents-<p>.slice`, tmpfiles for the home, the Claude config dir,
#     the clone root and the worktrees subdir (setgid + default ACLs, so the
#     caller's T3 and the agent can both write), a gitconfig with
#     `safe.directory` for the caller-owned repos.
#
# Network: loopback 127.0.0.1/::1 only by default; `network.internet` adds
# the public address space (everything but RFC 1918, CGNAT/tailnet, link-
# local, multicast, other loopback addresses), `network.allow` named
# extras. "any" is refused: IPAddressAllow= is a union and allow wins, so
# one `any` would reopen every other project's loopback address and the
# whole tailnet. Devices: a private minimal /dev unless `devices` lists
# DeviceAllow= entries.
{...}: {
  flake.nixosModules.agent-broker = {
    config,
    lib,
    pkgs,
    ...
  }: let
    cfg = config.services.agent-broker;
    python = pkgs.python3;

    mkTool = name: script:
      pkgs.runCommand name {
        nativeBuildInputs = [pkgs.makeWrapper];
        meta.mainProgram = name;
      } ''
        makeWrapper ${python}/bin/python3 $out/bin/${name} --add-flags ${script}
      '';
    broker = mkTool "agent-broker" ./agent-broker/broker.py;
    brokered = mkTool "agent-brokered" ./agent-broker/brokered.py;

    # <name>-brokered wrappers + the terminal shell, one package (its store
    # path is what policies/settings reference: cfg.wrapperPackage).
    wrappers = pkgs.runCommand "agent-broker-wrappers" {} (''
        mkdir -p $out/bin
      ''
      + lib.concatStrings (lib.mapAttrsToList (name: command: ''
          cat > $out/bin/${name}-brokered <<EOF
          #!${pkgs.runtimeShell}
          exec ${lib.getExe brokered} ${command} "\$@"
          EOF
          chmod 755 $out/bin/${name}-brokered
        '')
        cfg.commands)
      + lib.optionalString (cfg.terminalShell != null) ''
        cat > $out/bin/t3-terminal-shell <<EOF
        #!${pkgs.runtimeShell}
        exec ${lib.getExe brokered} ${lib.getExe cfg.terminalShell} "\$@"
        EOF
        chmod 755 $out/bin/t3-terminal-shell
      '');

    allCommands =
      lib.attrValues cfg.commands
      ++ lib.optional (cfg.terminalShell != null) (lib.getExe cfg.terminalShell);

    worktreesSubdir = p: "${cfg.worktreesDir}/${baseNameOf p.path}";

    # The public address space: 0.0.0.0/0 minus 0/8, 10/8, 100.64/10 (CGNAT,
    # the tailnet), 127/8, 169.254/16, 172.16/12, 192.168/16, 224/4, 240/4;
    # ::/0 is just 2000::/3 (global unicast). Generated with python's
    # ipaddress.address_exclude (51 + 1 entries).
    internetCidrs = [
      "1.0.0.0/8"
      "2.0.0.0/7"
      "4.0.0.0/6"
      "8.0.0.0/7"
      "11.0.0.0/8"
      "12.0.0.0/6"
      "16.0.0.0/4"
      "32.0.0.0/3"
      "64.0.0.0/3"
      "96.0.0.0/6"
      "100.0.0.0/10"
      "100.128.0.0/9"
      "101.0.0.0/8"
      "102.0.0.0/7"
      "104.0.0.0/5"
      "112.0.0.0/5"
      "120.0.0.0/6"
      "124.0.0.0/7"
      "126.0.0.0/8"
      "128.0.0.0/3"
      "160.0.0.0/5"
      "168.0.0.0/8"
      "169.0.0.0/9"
      "169.128.0.0/10"
      "169.192.0.0/11"
      "169.224.0.0/12"
      "169.240.0.0/13"
      "169.248.0.0/14"
      "169.252.0.0/15"
      "169.255.0.0/16"
      "170.0.0.0/7"
      "172.0.0.0/12"
      "172.32.0.0/11"
      "172.64.0.0/10"
      "172.128.0.0/9"
      "173.0.0.0/8"
      "174.0.0.0/7"
      "176.0.0.0/4"
      "192.0.0.0/9"
      "192.128.0.0/11"
      "192.160.0.0/13"
      "192.169.0.0/16"
      "192.170.0.0/15"
      "192.172.0.0/14"
      "192.176.0.0/12"
      "192.192.0.0/10"
      "193.0.0.0/8"
      "194.0.0.0/7"
      "196.0.0.0/6"
      "200.0.0.0/5"
      "208.0.0.0/4"
      "2000::/3"
    ];

    sandboxProperties = p:
      [
        "UMask=0002"
        "NoNewPrivileges=yes"
        "RestrictSUIDSGID=yes"
        "CapabilityBoundingSet="
        "ProtectSystem=strict"
        "ProtectHome=tmpfs"
        "PrivateTmp=yes"
        "ProtectProc=invisible"
        "ProtectKernelTunables=yes"
        "ProtectKernelModules=yes"
        "ProtectKernelLogs=yes"
        "ProtectControlGroups=yes"
        "ProtectClock=yes"
        "RestrictNamespaces=yes"
        "RestrictRealtime=yes"
        "LockPersonality=yes"
        "SystemCallArchitectures=native"
        "RuntimeMaxSec=${p.runtimeMax}"
        "TimeoutStopSec=15"
        "KillMode=control-group"
        "MemoryMax=${p.limits.memoryMax}"
        "TasksMax=${toString p.limits.tasksMax}"
        # Loopback is 127.0.0.1 and ::1 only: other loopback addresses host
        # other projects' servers (e.g. their OpenCode on 127.1.0.<n>).
        "IPAddressDeny=any"
        "IPAddressAllow=127.0.0.1/32"
        "IPAddressAllow=::1/128"
      ]
      ++ lib.optionals p.network.internet (map (a: "IPAddressAllow=${a}") internetCidrs)
      # No device nodes beyond systemd's minimal set (/dev/null, zero, random,
      # pts…): /dev/kvm and GPU nodes are world-rw on desktops.
      ++ (
        if p.devices == []
        then ["PrivateDevices=yes"]
        else ["DevicePolicy=closed"] ++ map (d: "DeviceAllow=${d}") p.devices
      )
      ++ [
        # The agent's writable world: its home, the clone, its worktrees.
        "BindPaths=${p.home}"
        "BindPaths=${p.path}"
        "BindPaths=${worktreesSubdir p}"
        "ReadWritePaths=${p.home} ${p.path} ${worktreesSubdir p} /nix/var/nix/daemon-socket"
        # T3 hands the agent paths under its 0700 state dir (attachments,
        # screenshots): an empty tmpfs there with just those subtrees bound.
        "TemporaryFileSystem=${cfg.stateDir}:ro"
      ]
      ++ map (d: "BindReadOnlyPaths=-${cfg.stateDir}/${d}") cfg.stateDirBinds
      ++ map (b: "BindPaths=${b}") p.extraBinds
      ++ map (b: "ReadWritePaths=${b}") p.extraBinds
      ++ map (a: "IPAddressAllow=${a}") p.network.allow
      ++ p.extraProperties;

    registry = {
      inherit (cfg) envAllow commandPrefix scratchCwdPrefixes;
      systemdRun = "${pkgs.systemd}/bin/systemd-run";
      systemctl = "${pkgs.systemd}/bin/systemctl";
      projects =
        lib.mapAttrs (_: p: {
          inherit (p) user group home path claudeConfigDir env envAllow;
          worktreesDir = worktreesSubdir p;
          allowedCommands = allCommands ++ p.allowedCommands;
          path_env = lib.makeBinPath (p.packages ++ cfg.packages) + ":/run/current-system/sw/bin";
          properties = sandboxProperties p;
          commandPrefix = [];
        })
        cfg.projects;
    };
    registryFile = pkgs.writeText "agent-broker-projects.json" (builtins.toJSON registry);

    # systemd-run --property strings → serviceConfig (repeated keys become
    # lists); RuntimeMaxSec is a backstop for runs, not for services.
    propertiesToServiceConfig = props:
      lib.foldl (acc: s: let
        k = lib.head (lib.splitString "=" s);
        v = lib.removePrefix "${k}=" s;
      in
        if k == "RuntimeMaxSec"
        then acc
        else acc // {${k} = (acc.${k} or []) ++ [v];}) {}
      props;

    agentGitconfig = p:
      pkgs.writeText "agent-${p.name}-gitconfig" ''
        # Managed by services.agent-broker: the clone and worktrees are owned
        # by ${cfg.callerUser}; git refuses them without this.
        [safe]
        	directory = ${p.path}
        	directory = ${worktreesSubdir p}/*
        [core]
        	sharedRepository = group
        [user]
        	name = ${p.git.name}
        	email = ${p.git.email}
        ${p.git.extraConfig}
      '';

    projectModule = {name, ...}: {
      options = {
        name = lib.mkOption {
          type = lib.types.str;
          default = name;
          readOnly = true;
        };
        path = lib.mkOption {
          type = lib.types.path;
          description = "The orchestrator's clone of the project (owned by callerUser, group-shared).";
        };
        user = lib.mkOption {
          type = lib.types.str;
          default = "agent-${name}";
        };
        group = lib.mkOption {
          type = lib.types.str;
          default = "proj-${name}";
        };
        home = lib.mkOption {
          type = lib.types.path;
          default = "/var/lib/agents/${name}";
        };
        claudeConfigDir = lib.mkOption {
          type = lib.types.nullOr lib.types.path;
          default = "/var/lib/agents/${name}/claude";
          description = ''
            CLAUDE_CONFIG_DIR for this project (the T3 instance's homePath must
            equal it; a run claiming another is refused). null: no Claude here.
          '';
        };
        allowedCommands = lib.mkOption {
          type = lib.types.listOf lib.types.str;
          default = [];
          description = "Extra argv[0] paths this project may run (commands.* and the terminal shell are always allowed).";
        };
        packages = lib.mkOption {
          type = lib.types.listOf lib.types.package;
          default = [];
          description = "On the agent's PATH, in addition to services.agent-broker.packages and the system profile.";
        };
        env = lib.mkOption {
          type = lib.types.attrsOf lib.types.str;
          default = {};
          description = "Fixed environment for every run (wins over the caller's).";
        };
        envAllow = lib.mkOption {
          type = lib.types.listOf lib.types.str;
          default = [];
          description = "Caller variables forwarded for this project, beyond the base allow-list.";
        };
        network.internet = lib.mkOption {
          type = lib.types.bool;
          default = false;
          description = ''
            Allow the public address space (model APIs, forges, caches). Not
            the LAN, the tailnet (100.64.0.0/10), link-local or loopback
            addresses other than 127.0.0.1/::1: other projects' servers live
            there. Until an egress proxy exists this is also the exfiltration
            channel; the research doc's layer 4 narrows it.
          '';
        };
        network.allow = lib.mkOption {
          type = lib.types.listOf lib.types.str;
          default = [];
          example = ["100.64.0.5/32"];
          description = "IPAddressAllow= entries beyond loopback and `internet` (named tailnet services, an egress proxy). \"any\" is refused.";
        };
        devices = lib.mkOption {
          type = lib.types.listOf lib.types.str;
          default = [];
          example = ["/dev/nvidia0 rw" "/dev/nvidiactl rw" "/dev/nvidia-uvm rw"];
          description = "DeviceAllow= entries for this project; empty means PrivateDevices=yes (a minimal /dev, no KVM, no GPU).";
        };
        limits = {
          memoryMax = lib.mkOption {
            type = lib.types.str;
            default = "40%";
          };
          cpuWeight = lib.mkOption {
            type = lib.types.int;
            default = 50;
          };
          tasksMax = lib.mkOption {
            type = lib.types.int;
            default = 2048;
          };
        };
        runtimeMax = lib.mkOption {
          type = lib.types.str;
          default = "12h";
          description = "RuntimeMaxSec= backstop for a run whose broker died.";
        };
        extraBinds = lib.mkOption {
          type = lib.types.listOf lib.types.path;
          default = [];
          description = "Extra writable paths (e.g. an AVD directory).";
        };
        extraProperties = lib.mkOption {
          type = lib.types.listOf lib.types.str;
          default = [];
          description = "Extra systemd-run --property= values.";
        };
        git = {
          name = lib.mkOption {
            type = lib.types.str;
            default = "agent-${name}";
          };
          email = lib.mkOption {
            type = lib.types.str;
            default = "agent-${name}@localhost";
          };
          extraConfig = lib.mkOption {
            type = lib.types.lines;
            default = "";
          };
        };
      };
    };
  in {
    options.services.agent-broker = {
      enable = lib.mkEnableOption "the per-project agent broker";

      callerUser = lib.mkOption {
        type = lib.types.str;
        default = "t3";
        description = "The orchestrator user: may connect to the socket, owns the clones, member of every project group.";
      };
      socketGroup = lib.mkOption {
        type = lib.types.str;
        default = "t3";
        description = "Group allowed to connect to the broker socket.";
      };
      socketPath = lib.mkOption {
        type = lib.types.path;
        default = "/run/agent-broker/sock";
        readOnly = true;
      };
      stateDir = lib.mkOption {
        type = lib.types.path;
        default = "/var/lib/t3code/.t3/userdata";
        description = "The orchestrator's T3 state dir (0700); only `stateDirBinds` of it are visible to agents.";
      };
      stateDirBinds = lib.mkOption {
        type = lib.types.listOf lib.types.str;
        default = ["attachments" "browser-artifacts"];
      };
      worktreesDir = lib.mkOption {
        type = lib.types.path;
        default = "/var/lib/t3code/.t3/worktrees";
        description = "T3's worktrees root; each project's `<basename path>` subdir is pre-created group-shared.";
      };
      commands = lib.mkOption {
        type = lib.types.attrsOf lib.types.str;
        default = {};
        example = lib.literalExpression ''{ claude = "''${pkgs.claude-code}/bin/claude"; }'';
        description = "`<name>-brokered` wrappers: run <command> through the broker. Allowed for every project.";
      };
      terminalShell = lib.mkOption {
        type = lib.types.nullOr lib.types.package;
        default = pkgs.bashInteractive;
        description = "Shell behind `t3-terminal-shell` (T3CODE_TERMINAL_SHELL); null disables it.";
      };
      commandPrefix = lib.mkOption {
        type = lib.types.listOf lib.types.str;
        default = [];
        example = lib.literalExpression ''[ "''${lib.getExe agentDevshell}" ]'';
        description = "Prepended to every command inside the unit (e.g. a dev-shell launcher).";
      };
      packages = lib.mkOption {
        type = lib.types.listOf lib.types.package;
        default = [pkgs.coreutils pkgs.git pkgs.bashInteractive];
        description = "On every agent's PATH.";
      };
      envAllow = lib.mkOption {
        type = lib.types.listOf lib.types.str;
        default = [];
        description = "Caller variables forwarded to every project, beyond the broker's base allow-list.";
      };
      scratchCwdPrefixes = lib.mkOption {
        type = lib.types.listOf lib.types.str;
        default = ["/tmp/t3code-claude-"];
        description = ''
          cwd prefixes outside every project that are still served: T3 runs
          its text generation (titles, branch names) in such a scratch dir.
          The run goes to the project whose Claude config dir the request
          names, from that user's home.
        '';
      };
      projects = lib.mkOption {
        type = lib.types.attrsOf (lib.types.submodule projectModule);
        default = {};
      };
      services = lib.mkOption {
        type = lib.types.attrsOf (lib.types.submodule {
          options = {
            project = lib.mkOption {
              type = lib.types.str;
              description = "The project (services.agent-broker.projects.<name>) whose user and sandbox this service runs with.";
            };
            command = lib.mkOption {
              type = lib.types.listOf lib.types.str;
              description = "argv; the first element is an absolute path. Runs in the project's clone.";
            };
            environment = lib.mkOption {
              type = lib.types.attrsOf lib.types.str;
              default = {};
            };
            description = lib.mkOption {
              type = lib.types.str;
              default = "";
            };
          };
        });
        default = {};
        description = ''
          Long-running processes as a project's user in the same sandbox as
          its runs (e.g. an `opencode serve` per project): systemd service
          `agent-<name>` in the project's slice, started at boot.
        '';
      };
      wrapperPackage = lib.mkOption {
        type = lib.types.package;
        default = wrappers;
        readOnly = true;
        description = "The `<name>-brokered` and `t3-terminal-shell` wrappers (for binaryPath settings).";
      };
    };

    config = lib.mkIf cfg.enable {
      assertions = let
        basenames = map (p: baseNameOf p.path) (lib.attrValues cfg.projects);
      in [
        {
          assertion = lib.length basenames == lib.length (lib.unique basenames);
          message = "services.agent-broker: project paths must have distinct basenames (T3 keys worktree dirs by basename): ${toString basenames}";
        }
        {
          assertion = cfg.projects == {} || config.users.users ? ${cfg.callerUser};
          message = "services.agent-broker.callerUser (${cfg.callerUser}) is not a declared user";
        }
        {
          assertion = lib.all (p: !(lib.elem "any" p.network.allow)) (lib.attrValues cfg.projects);
          message = "services.agent-broker: network.allow = [\"any\"] would override the loopback fence (allow wins over deny); use network.internet = true and name the rest";
        }
      ];

      environment.systemPackages = [brokered wrappers];
      environment.etc."agent-broker/projects.json".source = registryFile;

      systemd.sockets.agent-broker = {
        description = "agent broker socket";
        wantedBy = ["sockets.target"];
        socketConfig = {
          ListenStream = cfg.socketPath;
          Accept = true;
          SocketMode = "0660";
          SocketUser = "root";
          SocketGroup = cfg.socketGroup;
          DirectoryMode = "0755";
          MaxConnections = 256;
        };
      };

      systemd.services =
        {
          "agent-broker@" = {
            description = "agent broker connection %i";
            # Restart-triggers: the registry is read per connection, nothing to restart.
            serviceConfig = {
              ExecStart = lib.getExe broker;
              StandardInput = "socket";
              StandardOutput = "journal";
              StandardError = "journal";
              Environment = ["AGENT_BROKER_REGISTRY=/etc/agent-broker/projects.json"];
              # systemd-run talks to the manager; the unit itself runs as the target user.
              KillMode = "process";
              TimeoutStopSec = 60;
            };
            path = [pkgs.systemd];
          };
        }
        // lib.mapAttrs' (name: svc: let
          p = cfg.projects.${svc.project};
        in
          lib.nameValuePair "agent-${name}" {
            description =
              if svc.description != ""
              then svc.description
              else "${name} for project ${svc.project} (as ${p.user})";
            wantedBy = ["multi-user.target"];
            after = ["systemd-tmpfiles-setup.service" "network.target"];
            path = p.packages ++ cfg.packages ++ ["/run/current-system/sw"];
            environment = {HOME = p.home;} // p.env // svc.environment;
            serviceConfig =
              propertiesToServiceConfig (sandboxProperties p)
              // {
                User = p.user;
                Group = p.group;
                Slice = "agents-${p.name}.slice";
                WorkingDirectory = p.path;
                ExecStart = lib.escapeShellArgs svc.command;
                Restart = "on-failure";
                RestartSec = 5;
              };
          })
        cfg.services;

      users.users = lib.mapAttrs' (_: p:
        lib.nameValuePair p.user {
          isSystemUser = true;
          inherit (p) group home;
          createHome = true;
          homeMode = "0750";
          shell = pkgs.bashInteractive;
          description = "agent user for project ${p.name}";
        })
      cfg.projects;
      users.groups = lib.mapAttrs' (_: p:
        lib.nameValuePair p.group {
          members = [cfg.callerUser p.user];
        })
      cfg.projects;

      systemd.slices = lib.mapAttrs' (_: p:
        lib.nameValuePair "agents-${p.name}" {
          description = "agent runs for project ${p.name}";
          sliceConfig = {
            MemoryMax = p.limits.memoryMax;
            MemoryHigh = p.limits.memoryMax;
            CPUWeight = p.limits.cpuWeight;
            TasksMax = p.limits.tasksMax;
            ManagedOOMMemoryPressure = "kill";
            ManagedOOMMemoryPressureLimit = "50%";
          };
        })
      cfg.projects;

      # Group-shared trees: setgid so new entries carry the project group, a
      # default ACL so the group gets rwx regardless of the creator's umask
      # (T3 runs with UMask=0002 too, see services.t3code). `a+` is
      # non-recursive: existing content is the clone's business.
      systemd.tmpfiles.rules = lib.concatMap (p: let
        shared = dir: owner: [
          "d ${dir} 2770 ${owner} ${p.group} -"
          "a+ ${dir} - - - - default:group:${p.group}:rwx,group:${p.group}:rwx"
        ];
      in
        shared p.home p.user
        ++ shared "${p.home}/tmp" p.user
        ++ lib.optionals (p.claudeConfigDir != null) (shared p.claudeConfigDir p.user)
        ++ ["d ${dirOf p.path} 0755 ${cfg.callerUser} ${cfg.callerUser} -"]
        ++ shared p.path cfg.callerUser
        ++ ["d ${cfg.worktreesDir} 0755 ${cfg.callerUser} ${cfg.callerUser} -"]
        ++ shared (worktreesSubdir p) cfg.callerUser
        ++ ["L+ ${p.home}/.gitconfig - - - - ${agentGitconfig p}"]) (lib.attrValues cfg.projects);
    };
  };

  perSystem = {pkgs, ...}: {
    checks.agent-broker = pkgs.runCommand "agent-broker-check" {nativeBuildInputs = [pkgs.python3];} ''
      cp -r ${./agent-broker} agent-broker
      export HOME=$TMPDIR
      python3 -m unittest discover -s agent-broker/tests -v
      touch $out
    '';
  };
}
