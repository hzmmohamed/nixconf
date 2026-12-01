# Isolation mode of agent-t3code (imported from agent-t3code.nix under
# `cfg.server.enable && cfg.isolation.enable`; the underscore keeps
# import-tree from loading it as a flake-parts module): wires services.t3code and
# services.agent-broker from preferences.agents.t3code, and gives the owner
# the commands the runbook (docs/plans/2026-11-29-t3-isolation-cutover.md)
# relies on: t3ctl / t3sh (services.t3code), t3-pair, t3-project-clone,
# agent-claude.
{
  config,
  lib,
  pkgs,
  cfg,
  iso,
  agents,
  user,
  hostName,
  broker,
  serverHome,
  projectsRoot,
  isoNames,
  isoInstance,
  isoOpencode,
  opencodePort,
  opencodeHost,
  hmClaude,
  android,
  serverPolicy,
  browserLink,
  t3Link,
  remoteT3Hosts,
  desktopSettingsMerge,
  ...
}: let
  t3ctl = "/run/current-system/sw/bin/t3ctl";
  t3sh = "/run/current-system/sw/bin/t3sh";
  projectPath = name: "${projectsRoot}/${name}";
  # Alongside the owner's server: its own ports and command/profile names.
  serverPort =
    if iso.alongside
    then iso.port
    else cfg.port;
  tailscalePort =
    if iso.alongside
    then iso.tailscalePort
    else 443;
  pairName =
    if iso.alongside
    then "t3-pair-isolated"
    else "t3-pair";
  isoDesktopHome = "$HOME/.t3-isolated";

  # `t3-pair <label>`: pairing link/QR, minted by the server user; on the
  # tailnet HTTPS name when there is a tailnet.
  t3Pair = pkgs.writeShellScriptBin pairName ''
    exec ${t3ctl} pair ${lib.optionalString (agents.tailnetDomain != null) "--tailscale --tailscale-serve-port ${toString tailscalePort}"} \
      --label "''${1:-device}" "''${@:2}"
  '';

  # `t3-desktop-isolated [url]`: the desktop app on a second profile, so it
  # can be paired with the isolated server while the default app stays on
  # the owner's. Its state (desktop-settings, saved environments, logs)
  # lives in ~/.t3-isolated; Electron's own user data (the connection
  # catalog, the single-instance lock) under ~/.config/t3code-isolated.
  # The app hardcodes its title and Wayland app_id ("T3 Code (Beta)",
  # com.t3tools.T3Code), so on Sway the wrapper tags its own window by pid
  # once it appears: a title prefix, a thick border and a mark.
  t3DesktopIsolated = pkgs.writeShellScriptBin "t3-desktop-isolated" ''
    env T3CODE_HOME="${isoDesktopHome}" XDG_CONFIG_HOME="$HOME/.config/t3code-isolated" \
      ${lib.getExe' cfg.desktop.package "t3code-desktop"} "$@" &
    pid=$!
    if [ -n "''${SWAYSOCK:-}" ]; then
      (
        for _ in $(seq 60); do
          if ${pkgs.sway}/bin/swaymsg -t get_tree | ${lib.getExe pkgs.jq} -e --argjson p "$pid" '.. | objects | select(.pid? == $p)' >/dev/null 2>&1; then
            ${pkgs.sway}/bin/swaymsg "[pid=$pid] title_format \"ISOLATED · %title\", border pixel 4, mark --add t3-isolated" >/dev/null 2>&1
            break
          fi
          sleep 0.5
        done
      ) &
    fi
    wait "$pid"
  '';

  # `t3-project-clone <name>`: the server user's clone of a configured
  # project into its pre-created (setgid, group-shared) directory, then the
  # project row in T3. Re-running on an existing clone only re-registers.
  projectClone = pkgs.writeShellApplication {
    name = "t3-project-clone";
    runtimeInputs = [pkgs.coreutils pkgs.gnugrep];
    text = ''
      usage() {
        echo "usage: t3-project-clone <name>   (names: ${lib.concatStringsSep " " isoNames})" >&2
        exit 2
      }
      [ "$#" -eq 1 ] || usage
      case "$1" in
        ${lib.concatMapStringsSep "\n        " (n: ''${n}) remote=${lib.escapeShellArg iso.projects.${n}.remote} ;;'') isoNames}
        *) usage ;;
      esac
      path=${projectsRoot}/$1
      # The owner is not in the project group: look as the server user.
      pinned() { ${t3sh} ${pkgs.e2fsprogs}/bin/lsattr -d "$path/.git/config" 2>/dev/null | cut -d' ' -f1 | grep -q i; }
      if ${t3sh} test -e "$path/.git"; then
        echo "t3-project-clone: $path is already a clone"
      else
        # The directory exists (tmpfiles: 2770 t3:proj-<name>); git clones
        # into an empty one. Worktrees need the clone's own objects writable
        # by the group: sharedRepository=group comes from t3's gitconfig.
        ${t3sh} git clone "$remote" "$path"
      fi
      # agent-git-pin-<name>.path makes .git/config immutable once the
      # checkout exists (no agent-written remotes, filters or hooks path).
      for _ in $(seq 30); do
        if pinned; then break; fi
        sleep 1
      done
      pinned || echo "t3-project-clone: WARNING $path/.git/config is not pinned (systemctl status agent-git-pin-$1)" >&2
      # Right after a (re)start the server holds its state dir before it
      # listens; the CLI then tries to be the server and gets
      # ServerAlreadyRunningError. Retry that, as t3code-register-projects does.
      for _ in $(seq 60); do
        if out=$(${t3ctl} project add --title "$1" "$path" 2>&1); then
          echo "$out"; exit 0
        fi
        case "$out" in
          *ServerAlreadyRunningError*|*ECONNREFUSED*) sleep 2 ;;
          *) echo "$out"; echo "t3-project-clone: $path not added (already registered?)"; exit 0 ;;
        esac
      done
      echo "$out" >&2
      echo "t3-project-clone: $path not added: the server did not come up" >&2
      exit 1
    '';
  };

  # `agent-claude <name> [args…]`: Claude as that project's user, in its
  # config dir, from its clone: the way to log in (`agent-claude nixconf`,
  # then /login) or to poke at a project the way its agent sees it. Not
  # sandboxed (no broker): an interactive owner session.
  agentClaude = pkgs.writeShellApplication {
    name = "agent-claude";
    runtimeInputs = [pkgs.coreutils];
    text = ''
      usage() {
        echo "usage: agent-claude <project> [claude args…]   (projects: ${lib.concatStringsSep " " isoNames})" >&2
        exit 2
      }
      [ "$#" -ge 1 ] || usage
      case "$1" in
        ${lib.concatMapStringsSep "\n        " (n: let
        p = broker.projects.${n};
      in ''${n}) agent=${p.user} home=${p.home} cfgdir=${toString p.claudeConfigDir} ;;'')
      isoNames}
        *) usage ;;
      esac
      name=$1
      shift
      # The clone is the project group's (the owner is not in it): enter it
      # as the agent user, from its home when there is no clone yet.
      exec /run/wrappers/bin/doas -u "$agent" env -i \
        HOME="$home" CLAUDE_CONFIG_DIR="$cfgdir" TERM="''${TERM:-xterm}" \
        PATH=/run/current-system/sw/bin \
        sh -c 'cd "$1" 2>/dev/null || cd "$HOME"; shift; exec ${hmClaude}/bin/claude "$@"' sh ${projectsRoot}/"$name" "$@"
    '';
  };

  # `t3-projects`: the server's project rows (the CLI has `project add` only).
  t3Projects = pkgs.writeShellApplication {
    name = "t3-projects";
    runtimeInputs = [pkgs.curl pkgs.jq];
    text = ''
      tok=$(${t3ctl} auth session issue --scope orchestration:read --ttl 2m --token-only)
      curl -fsS -H "Authorization: Bearer $tok" "http://127.0.0.1:${toString serverPort}/api/projects" \
        | jq -r '(.projects // .)[] | "\(.title // .name // "-")\t\(.workspaceRoot // .path // .cwd // "-")"'
    '';
  };

  # `agent-login <project> gh|glab [args…]`: the project user's own forge
  # login (gh: token in its ~/.config/gh/hosts.yml; glab: its config), so
  # the agent pushes and opens PRs/MRs as itself. The clones are HTTPS and
  # /etc/gitconfig's credential helpers call gh/glab.
  agentLogin = pkgs.writeShellApplication {
    name = "agent-login";
    runtimeInputs = [pkgs.coreutils];
    text = ''
      usage() {
        echo "usage: agent-login <project> gh|glab [args…]   (projects: ${lib.concatStringsSep " " isoNames})" >&2
        exit 2
      }
      [ "$#" -ge 2 ] || usage
      case "$1" in
        ${lib.concatMapStringsSep "\n        " (n: let
        p = broker.projects.${n};
      in ''${n}) agent=${p.user} home=${p.home} ;;'')
      isoNames}
        *) usage ;;
      esac
      case "$2" in
        gh) cmd=(${lib.getExe pkgs.gh} auth login --web --git-protocol https --insecure-storage) ;;
        glab) cmd=(${lib.getExe pkgs.glab} auth login) ;;
        *) usage ;;
      esac
      shift 2
      exec /run/wrappers/bin/doas -u "$agent" env -i HOME="$home" TERM="''${TERM:-xterm}" \
        PATH=/run/current-system/sw/bin "''${cmd[@]}" "$@"
    '';
  };

  # Every skill the owner's Claude has, as one directory the project users'
  # config dirs link to.
  skillsDir = pkgs.linkFarm "agent-claude-skills" (lib.mapAttrsToList (name: path: {inherit name path;}) agents.skillDirs);

  # Per project, as its user: the managed hooks/allow rules merged into
  # <config dir>/settings.json and the guidelines import line in CLAUDE.md
  # (what the owner's ~/.claude gets from home-manager); the OpenCode
  # server password (0640, the project group: t3 reads it for its settings).
  opencodePasswordFile = n: "${broker.projects.${n}.home}/opencode-password";
  claudeSetup = n: let
    p = broker.projects.${n};
  in
    pkgs.writeShellApplication {
      name = "agent-claude-setup-${n}";
      runtimeInputs = [agents.claudeSettingsMerge agents.guidelinesImport pkgs.coreutils];
      text = ''
        export HOME=${p.home}
        mkdir -p "$HOME/.config/agents"
        ln -sfn ${agents.guidelinesFile} "$HOME/.config/agents/guidelines.md"
        ln -sfn ${skillsDir} ${p.claudeConfigDir}/skills
        claude-settings-merge ${lib.removePrefix "${p.home}/" p.claudeConfigDir}
        agent-guidelines-import ${lib.removePrefix "${p.home}/" p.claudeConfigDir}
        ${lib.optionalString (lib.elem n isoOpencode) ''
          if [ ! -s ${opencodePasswordFile n} ]; then
            (umask 027; head -c 24 /dev/urandom | base64 | tr -d '/+=' > ${opencodePasswordFile n})
          fi
        ''}
      '';
    };

  # `opencode serve` as the project user: password from its file (2.x reads
  # OPENCODE_PASSWORD, 1.x OPENCODE_SERVER_PASSWORD), loopback only.
  opencodeServe = n:
    pkgs.writeShellScript "opencode-serve-${n}" ''
      pw=$(cat ${opencodePasswordFile n})
      export OPENCODE_PASSWORD="$pw" OPENCODE_SERVER_PASSWORD="$pw"
      exec ${lib.getExe agents.opencode.package} serve --hostname ${opencodeHost n} --port ${toString (opencodePort n)}
    '';

  registerProjects = pkgs.writeShellApplication {
    name = "t3code-register-projects";
    runtimeInputs = [pkgs.coreutils];
    text = ''
      # Wait for the server to answer: the CLI otherwise starts its own
      # server and fails on the state dir's lock.
      for _ in $(seq 60); do
        ${lib.getExe' cfg.package "t3"} auth session list >/dev/null 2>&1 && break
        sleep 2
      done
      # An array, so a single project doesn't trip shellcheck SC2043.
      projects=(${lib.escapeShellArgs (map projectPath isoNames)})
      for p in "''${projects[@]}"; do
        if [ ! -e "$p/.git" ]; then
          echo "t3code-register-projects: skipping $p (not cloned yet: t3-project-clone $(basename "$p"))"
          continue
        fi
        for _ in $(seq 60); do
          if out=$(${lib.getExe' cfg.package "t3"} project add --title "$(basename "$p")" "$p" 2>&1); then
            echo "$out"; break
          fi
          case "$out" in
            *ServerAlreadyRunningError*|*ECONNREFUSED*) sleep 2 ;;
            *) echo "$out"; echo "t3code-register-projects: $p not added (already registered?)"; break ;;
          esac
        done
      done
    '';
  };
in {
  services.t3code = {
    enable = true;
    inherit (cfg) package;
    port = serverPort;
    tailscaleServe = {
      enable = cfg.server.tailscaleServe;
      port = tailscalePort;
    };
    policy = serverPolicy;
    etcPolicy = !iso.alongside;
    # Provider instances: one Claude per project (the broker refuses a run
    # whose CLAUDE_CONFIG_DIR is not that project's). The driver-level
    # `claudeAgent` instance the policy pin recreates stays disabled: its
    # homePath would be the server user's ~/.claude, which has no login.
    # (An instance entry without `driver` fails the schema and T3 drops the
    # whole settings file: keep the driver on the disabled one.)
    settings.providerInstances =
      {
        claudeAgent = {
          driver = "claudeAgent";
          enabled = false;
        };
      }
      // lib.listToAttrs (map (n:
        lib.nameValuePair (isoInstance n) {
          driver = "claudeAgent";
          enabled = true;
          displayName = "Claude (${n})";
          config.homePath = broker.projects.${n}.claudeConfigDir;
        })
      isoNames)
      // lib.listToAttrs (map (n:
        lib.nameValuePair "opencode-${n}" {
          driver = "opencode";
          enabled = true;
          displayName = "OpenCode (${n})";
          config.serverUrl = "http://${opencodeHost n}:${toString (opencodePort n)}";
        })
      isoOpencode);
    # OpenCode server passwords are generated at boot, not known to Nix.
    extraSettingsScript =
      lib.concatMapStrings (n: ''
        if [ -r ${opencodePasswordFile n} ]; then
          jq --arg pw "$(cat ${opencodePasswordFile n})" \
            '.providerInstances["opencode-${n}"].config.serverPassword = $pw' "$f" > "$f.tmp" && mv "$f.tmp" "$f"
        fi
      '')
      isoOpencode;
    extraGroups = lib.optional android.enable "kvm";
    environment =
      {
        # Thread terminals as the project user. 0.1.9 takes the shell from
        # $SHELL (its passwd shell otherwise: an unsandboxed bash as t3);
        # 0.1.13+ reads T3CODE_TERMINAL_SHELL first. Both are set.
        SHELL = "${broker.wrapperPackage}/bin/t3-terminal-shell";
        T3CODE_TERMINAL_SHELL = "${broker.wrapperPackage}/bin/t3-terminal-shell";
        # transcribe.cpp's libggml-vulkan dlopens libvulkan.so.1.
        LD_LIBRARY_PATH = "${pkgs.vulkan-loader}/lib";
      }
      // lib.optionalAttrs config.programs.direnv.enable {DIRENV_CONFIG = "/etc/direnv";}
      # The device hub (Android emulators) runs as the server user: SDK under
      # its home (`t3-android-sdk` fills it), AVDs where the host says.
      // lib.optionalAttrs android.enable ({
          ANDROID_HOME = android.sdk;
          EXPO_DEVICE_HUB_EMULATOR_EXTRA_ARGS = android.emulatorArgs;
        }
        // lib.optionalAttrs (android.avdHome != null) {ANDROID_AVD_HOME = android.avdHome;}
        // lib.optionalAttrs (android.userHome != null) {ANDROID_USER_HOME = android.userHome;});
    # tailscale/systemd come from the system profile; gh/glab are the
    # server's own logins (PR panel, fetches of private clones).
    path = [pkgs.gh pkgs.glab] ++ lib.optionals android.enable [pkgs.nodejs pkgs.ffmpeg-full];
    gitconfig = ''
      [credential "https://gitlab.com"]
      	helper = !${lib.getExe pkgs.glab} auth git-credential
    '';
    operators = [user];
    preStart = lib.optionalString cfg.browser.enable (lib.getExe browserLink);
  };

  services.agent-broker = {
    enable = true;
    # The HM-wrapped Claude (plugins + MCP flags baked in): a store path,
    # readable by every user.
    commands.claude = "${hmClaude}/bin/claude";
    # Inside the unit: start in the project's dev shell when cached (direnv
    # state belongs to the agent user's home).
    commandPrefix = [(lib.getExe agents.devshellWrapper)];
    packages = with pkgs; [coreutils git bashInteractive direnv python3 jq ripgrep gh glab];
    # T3's device launchers and tokens live under its 0700 state dir.
    stateDirBinds = lib.mkIf android.enable ["attachments" "browser-artifacts" "device"];
    # (needs agent-opencode imported: preferences.agents.opencode.package)
    services = lib.listToAttrs (map (n:
      lib.nameValuePair "${n}-opencode" {
        project = n;
        command = [(toString (opencodeServe n))];
        description = "OpenCode server for project ${n}";
      })
    isoOpencode);
    projects = lib.listToAttrs (map (n:
      lib.nameValuePair n (lib.mkMerge [
        {
          path = projectPath n;
          # The public internet (model APIs, forges, caches) but not the
          # LAN, the tailnet or other projects' loopback addresses. No
          # egress proxy yet (research doc §2, layer 4), so this is still
          # the exfiltration channel. A tailnet service a project needs is
          # named in its `broker.network.allow`.
          network.internet = lib.mkDefault true;
        }
        iso.projects.${n}.broker
      ]))
    isoNames);
  };

  # The owner is in the server's group (the Android SDK dir below, the
  # broker socket for debugging) but NOT in the project groups: a clone is
  # agent-written content, and group rwx on it would let an agent plant
  # what the owner's shell, direnv or git runs next (security review F1).
  # Read a clone as the server: `t3sh git -C /var/lib/t3code/projects/<n> …`.
  users.users.${user}.extraGroups = [config.services.t3code.group];

  # `t3-android-sdk` (run by the owner, inside the project's Android shell)
  # fills the SDK under the server's home.
  systemd.tmpfiles.rules = lib.optional android.enable "d ${serverHome}/android 2775 ${config.services.t3code.user} ${config.services.t3code.group} -";

  # Owner → project user, for `agent-claude` (login, inspection); same
  # password policy as the owner → t3 rule.
  security.doas.extraRules =
    map (n: {
      users = [user];
      runAs = broker.projects.${n}.user;
      persist = !config.services.t3code.operatorsNoPass;
      noPass = config.services.t3code.operatorsNoPass;
      keepEnv = false;
    })
    isoNames;

  systemd.services =
    lib.listToAttrs (map (n: let
      p = broker.projects.${n};
    in
      lib.nameValuePair "agent-claude-setup-${n}" {
        description = "Claude config for project ${n} (hooks, skills, guidelines)";
        wantedBy = ["multi-user.target"];
        before = ["t3code.service"];
        after = ["systemd-tmpfiles-setup.service"];
        serviceConfig = {
          Type = "oneshot";
          RemainAfterExit = true;
          User = p.user;
          Group = p.group;
          UMask = "0007";
          ExecStart = lib.getExe (claudeSetup n);
        };
      })
    isoNames)
    // lib.listToAttrs (map (n:
      # Immutable .git/config once the clone's checkout exists: the agent
      # user can write the clone (setgid + default ACL) but must not define
      # remotes, filters, diff drivers or a hooks path the server's git
      # would run as t3 (security review F2; named keys are pinned at
      # command level too: services.t3code.gitPins). Hooks stay the agent's
      # (dev shells install them; the server never runs them).
      # To change a remote: `doas chattr -i <clone>/.git/config`, edit as
      # t3, `doas systemctl restart agent-git-pin-<name>`.
        lib.nameValuePair "agent-git-pin-${n}" {
          description = "Pin ${projectPath n}/.git/config (immutable)";
          path = [pkgs.e2fsprogs pkgs.coreutils];
          serviceConfig = {
            Type = "oneshot";
            RemainAfterExit = true;
          };
          script = ''
            cfg=${projectPath n}/.git/config
            # The path unit fires on the index (written after clone's last
            # config write); a config.lock would be a write in flight.
            for _ in $(seq 20); do [ -e "$cfg.lock" ] || break; sleep 0.5; done
            chattr +i "$cfg"
            lsattr -d "$cfg"
          '';
        })
    isoNames)
    // {
      t3code = {
        # Fail closed: without the broker socket every run and terminal
        # would fail (the wrappers exit 126; T3 falls back to another shell
        # only when the spawn itself fails). Starting the server pulls the
        # socket in; if the socket cannot start, the server does not. A
        # socket restart does not stop the server (Wants, not Requires).
        wants = ["agent-broker.socket"];
        after = ["agent-broker.socket"];
        serviceConfig.ExecCondition = "${pkgs.systemd}/bin/systemctl is-active --quiet agent-broker.socket";
      };
      t3code-register-projects = lib.mkIf (isoNames != []) {
        description = "Register T3 Code projects (isolation mode)";
        after = ["t3code.service"];
        requires = ["t3code.service"];
        wantedBy = ["t3code.service"];
        environment = {
          HOME = serverHome;
          T3CODE_HOME = "${serverHome}/.t3";
        };
        serviceConfig = {
          Type = "oneshot";
          User = config.services.t3code.user;
          Group = config.services.t3code.group;
          ExecStart = lib.getExe registerProjects;
        };
      };
    };

  systemd.paths = lib.listToAttrs (map (n:
    lib.nameValuePair "agent-git-pin-${n}" {
      wantedBy = ["multi-user.target"];
      pathConfig.PathExists = "${projectPath n}/.git/index";
    })
  isoNames);

  environment.systemPackages =
    [t3Pair t3Projects projectClone agentClaude agentLogin]
    ++ lib.optional (agents.tailnetDomain != null && remoteT3Hosts != {}) t3Link;

  # The owner's T3: the desktop app stays (agent-t3code's desktop branch;
  # its "local environment" is off, so it pairs with this server over
  # loopback like any remote: `t3-pair desktop`). No `t3` CLI in the owner's
  # profile: the server's state is reached with t3ctl, and HM's default
  # would be nixpkgs' old t3code. (Alongside: the owner's server branch
  # keeps installing its CLI.)
  home-manager.users.${user} = lib.mkMerge [
    (lib.mkIf (!iso.alongside) {programs.t3code.package = null;})
    (lib.mkIf (iso.alongside && cfg.desktop.enable) {
      home.packages = [t3DesktopIsolated];
      xdg.desktopEntries.t3code-isolated = {
        name = "T3 Code (isolated)";
        genericName = "Coding agent inbox (isolated server)";
        comment = "T3 Code on the isolated server (${toString serverPort})";
        exec = "${lib.getExe t3DesktopIsolated} %U";
        icon = "t3code";
        categories = ["Development"];
        # Not the app's real app_id: launchers that focus a running instance
        # by class would otherwise raise the main app instead of starting this.
        settings.StartupWMClass = "t3code-isolated";
      };
      # Remote-only for this profile too: it must not spawn a server on ~/.t3-isolated.
      home.activation.t3codeIsolatedDesktopSettings = {
        after = ["writeBoundary"];
        before = [];
        data = "run ${lib.getExe desktopSettingsMerge} ${isoDesktopHome}/userdata/desktop-settings.json";
      };
    })
  ];

  # preferences.agents.projects (the owner's checkouts) is ignored in this
  # mode: the projects are the clones above. Both can stay declared, so a
  # host flips between the modes with one line.
  warnings = lib.optional (agents.projects != [] && !iso.alongside) "preferences.agents.projects is ignored in T3 isolation mode on ${hostName}; the projects are isolation.projects";
}
