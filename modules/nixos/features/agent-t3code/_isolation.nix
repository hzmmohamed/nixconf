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
  ...
}: let
  t3ctl = "/run/current-system/sw/bin/t3ctl";
  t3sh = "/run/current-system/sw/bin/t3sh";
  projectPath = name: "${projectsRoot}/${name}";

  # `t3-pair <label>`: pairing link/QR, minted by the server user; on the
  # tailnet HTTPS name when there is a tailnet.
  t3Pair = pkgs.writeShellScriptBin "t3-pair" ''
    exec ${t3ctl} pair ${lib.optionalString (agents.tailnetDomain != null) "--tailscale --tailscale-serve-port 443"} \
      --label "''${1:-device}" "''${@:2}"
  '';

  # `t3-project-clone <name>`: the server user's clone of a configured
  # project into its pre-created (setgid, group-shared) directory, then the
  # project row in T3. Re-running on an existing clone only re-registers.
  projectClone = pkgs.writeShellApplication {
    name = "t3-project-clone";
    runtimeInputs = [pkgs.coreutils];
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
      if [ -e "$path/.git" ]; then
        echo "t3-project-clone: $path is already a clone"
      else
        # The directory exists (tmpfiles: 2770 t3:proj-<name>); git clones
        # into an empty one. Worktrees need the clone's own objects writable
        # by the group: sharedRepository=group comes from t3's gitconfig.
        ${t3sh} git clone "$remote" "$path"
      fi
      ${t3ctl} project add --title "$1" "$path" \
        || echo "t3-project-clone: $path not added (already registered?)"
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
      cd ${projectsRoot}/"$name" 2>/dev/null || cd "$home"
      exec /run/wrappers/bin/doas -u "$agent" env -i \
        HOME="$home" CLAUDE_CONFIG_DIR="$cfgdir" TERM="''${TERM:-xterm}" \
        PATH=/run/current-system/sw/bin \
        ${hmClaude}/bin/claude "$@"
    '';
  };

  # `t3-projects`: the server's project rows (the CLI has `project add` only).
  t3Projects = pkgs.writeShellApplication {
    name = "t3-projects";
    runtimeInputs = [pkgs.curl pkgs.jq];
    text = ''
      tok=$(${t3ctl} auth session issue --scope orchestration:read --ttl 2m --token-only)
      curl -fsS -H "Authorization: Bearer $tok" "http://127.0.0.1:${toString cfg.port}/api/projects" \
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
      sleep 5
      # An array, so a single project doesn't trip shellcheck SC2043.
      projects=(${lib.escapeShellArgs (map projectPath isoNames)})
      for p in "''${projects[@]}"; do
        if [ ! -e "$p/.git" ]; then
          echo "t3code-register-projects: skipping $p (not cloned yet: t3-project-clone $(basename "$p"))"
          continue
        fi
        ${lib.getExe' cfg.package "t3"} project add --title "$(basename "$p")" "$p" \
          || echo "t3code-register-projects: $p not added (already registered?)"
      done
    '';
  };
in {
  services.t3code = {
    enable = true;
    inherit (cfg) package port;
    tailscaleServe.enable = cfg.server.tailscaleServe;
    policy = serverPolicy;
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
          # No egress proxy yet (research doc §2, layer 4): the agent needs
          # the Anthropic API, so the unit keeps full network until the
          # allowlisting proxy lands. Everything else in the sandbox stands.
          network.allow = lib.mkDefault ["any"];
        }
        iso.projects.${n}.broker
      ]))
    isoNames);
  };

  # The owner reads and edits the clones and worktrees from the desktop too
  # (group rwx through the setgid dirs + default ACLs), and may talk to the
  # broker socket (t3 group) for debugging.
  users.users.${user}.extraGroups =
    [config.services.t3code.group]
    ++ map (n: broker.projects.${n}.group) isoNames;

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
    // {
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

  environment.systemPackages =
    [t3Pair t3Projects projectClone agentClaude agentLogin]
    ++ lib.optional (agents.tailnetDomain != null && remoteT3Hosts != {}) t3Link;

  # The owner's T3: the desktop app stays (agent-t3code's desktop branch;
  # its "local environment" is off, so it pairs with this server over
  # loopback like any remote: `t3-pair desktop`). No `t3` CLI in the owner's
  # profile: the server's state is reached with t3ctl, and HM's default
  # would be nixpkgs' old t3code.
  home-manager.users.${user}.programs.t3code.package = null;

  # preferences.agents.projects (the owner's checkouts) is ignored in this
  # mode: the projects are the clones above. Both can stay declared, so a
  # host flips between the modes with one line.
  warnings = lib.optional (agents.projects != []) "preferences.agents.projects is ignored in T3 isolation mode on ${hostName}; the projects are isolation.projects";
}
