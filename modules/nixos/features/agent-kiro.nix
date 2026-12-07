# Kiro (Amazon's agent CLI), one or more accounts side by side.
# Design: docs/superpowers/specs/2026-12-07-t3-kiro-design.md.
#
# Kiro keeps its config in $KIRO_HOME (default ~/.kiro) and its sign-in in
# $XDG_DATA_HOME/kiro-cli. The default account uses both defaults
# (`kiro-cli`); every other account gets a wrapper command (`kiro-work`)
# with its own KIRO_HOME and an XDG_DATA_HOME link farm (kiro_account.py).
# Each account also gets a `*-devshell` variant (agent-devshell) that T3's
# Kiro instances use as binaryPath; agent-t3code adds those instances when
# `preferences.agents.kiro.enable` is set.
#
# Log in once per account (device flow works over SSH):
#   kiro-cli login --use-device-flow
#   kiro-work login --license pro --identity-provider <url> --region <r> --use-device-flow
#
# Mutable by design: <homeDir>/settings/cli.json (Kiro rewrites it; the
# managed keys are merged on activation) and the sign-in data.
{inputs, ...}: {
  flake.nixosModules.agent-kiro = {
    config,
    lib,
    pkgs,
    ...
  }: let
    cfg = config.preferences.agents.kiro;
    user = config.preferences.user.name;
    userBin = "/etc/profiles/per-user/${user}/bin";
    system = pkgs.stdenv.hostPlatform.system;

    # 26.05 has kiro-cli 2.3.0; T3's driver needs ≥ 2.27 (ACP v3 engine).
    kiroPkg =
      (import inputs.nixpkgs-unstable {
        inherit system;
        config.allowUnfree = true;
      })
      .kiro-cli;
    kiroBin = lib.getExe' kiroPkg "kiro-cli";

    kiroAccount =
      pkgs.runCommand "kiro-account" {
        nativeBuildInputs = [pkgs.makeWrapper];
        meta.mainProgram = "kiro-account";
      } ''
        makeWrapper ${pkgs.python3}/bin/python3 $out/bin/kiro-account \
          --add-flags ${./agent-kiro/kiro_account.py}
      '';

    managedSettings = {
      "telemetry.enabled" = false;
      "app.disableAutoupdates" = true;
      "codeWhisperer.shareCodeWhispererContentWithAWS" = false;
    };

    accounts = lib.attrValues cfg.accounts;
    extraAccounts = lib.filter (a: a.homeDir != ".kiro") accounts;
    devshellName = a:
      if a.command == "kiro-cli"
      then "kiro-devshell"
      else "${a.command}-devshell";

    accountCommand = a:
      pkgs.writeShellScriptBin a.command ''
        exec ${lib.getExe kiroAccount} --home-dir ${lib.escapeShellArg a.homeDir} ${
          lib.optionalString (a.dataDir != null) "--data-dir ${lib.escapeShellArg a.dataDir}"
        } -- ${kiroBin} "$@"
      '';
    accountDevshell = a:
      pkgs.writeShellScriptBin (devshellName a) ''
        exec ${lib.getExe config.preferences.agents.devshellWrapper} ${userBin}/${a.command} "$@"
      '';

    # `kiro-settings-merge DIR...` (dirs relative to $HOME): the managed keys
    # over each <dir>/settings/cli.json; invalid JSON is left alone.
    settingsMerge = pkgs.writeShellApplication {
      name = "kiro-settings-merge";
      runtimeInputs = [pkgs.jq pkgs.coreutils];
      text = ''
        for d in "$@"; do
          f="$HOME/$d/settings/cli.json"
          mkdir -p "$(dirname "$f")"
          if [ -e "$f" ]; then
            if ! cur=$(jq -e . "$f" 2>/dev/null); then
              echo "kiro-settings-merge: $f is not valid JSON, leaving it untouched" >&2
              continue
            fi
          else
            cur='{}'
          fi
          jq -n --argjson cur "$cur" --argjson m ${lib.escapeShellArg (builtins.toJSON managedSettings)} \
            '$cur + $m' > "$f.tmp"
          mv "$f.tmp" "$f"
        done
      '';
    };
  in {
    options.preferences.agents.kiro = {
      enable = lib.mkEnableOption "Kiro CLI accounts (and their T3 Code instances via agent-t3code)";
      package = lib.mkOption {
        type = lib.types.package;
        readOnly = true;
        default = kiroPkg;
        description = "kiro-cli from nixpkgs-unstable (unfree).";
      };
      settingsMerge = lib.mkOption {
        type = lib.types.package;
        readOnly = true;
        default = settingsMerge;
        description = "`kiro-settings-merge <dir…>`: merges the managed cli.json keys.";
      };
      accounts = lib.mkOption {
        type = lib.types.attrsOf (lib.types.submodule {
          options = {
            instanceId = lib.mkOption {
              type = lib.types.str;
              description = "T3 Code provider instance id (kiro driver).";
            };
            displayName = lib.mkOption {
              type = lib.types.str;
              description = "Name shown in T3 Code's model picker.";
            };
            command = lib.mkOption {
              type = lib.types.str;
              description = "Command running kiro-cli as this account (`kiro-cli` for the default one).";
            };
            homeDir = lib.mkOption {
              type = lib.types.str;
              description = "KIRO_HOME relative to $HOME (`.kiro` is Kiro's default).";
            };
            dataDir = lib.mkOption {
              type = lib.types.nullOr lib.types.str;
              default = null;
              description = "XDG_DATA_HOME link farm relative to $HOME (null: the real one).";
            };
          };
        });
        default = {
          personal = {
            instanceId = "kiro";
            displayName = "Kiro (personal)";
            command = "kiro-cli";
            homeDir = ".kiro";
          };
          work = {
            instanceId = "kiroWork";
            displayName = "Kiro (work)";
            command = "kiro-work";
            homeDir = ".kiro-work";
            dataDir = ".local/share/kiro-work";
          };
        };
        description = "Kiro accounts; the one with homeDir `.kiro` uses Kiro's defaults.";
      };
      devshellCommands = lib.mkOption {
        type = lib.types.attrsOf lib.types.str;
        readOnly = true;
        default = lib.listToAttrs (map (a: lib.nameValuePair a.instanceId "${userBin}/${devshellName a}") accounts);
        description = "T3 instance id → binaryPath (the account's agent-devshell wrapper).";
      };
    };

    config = lib.mkIf cfg.enable {
      assertions = [
        {
          assertion = lib.all (a: a.homeDir == ".kiro" || a.command != "kiro-cli") accounts;
          message = "preferences.agents.kiro.accounts: only the `.kiro` account may use the command `kiro-cli`.";
        }
      ];

      home-manager.users.${user} = {
        home.packages = [kiroPkg] ++ map accountCommand extraAccounts ++ map accountDevshell accounts;

        # Kiro reads every file in <KIRO_HOME>/steering as global steering.
        home.file = lib.listToAttrs (map (a:
          lib.nameValuePair "${a.homeDir}/steering/agent-guidelines.md" {
            source = config.preferences.agents.guidelinesFile;
          })
        accounts);

        # (NixOS lib has no lib.hm: spell out the DAG entry.)
        home.activation.kiroSettings = {
          after = ["writeBoundary"];
          before = [];
          data = ''
            run ${lib.getExe settingsMerge} ${lib.escapeShellArgs (lib.unique (map (a: a.homeDir) accounts))}
          '';
        };
      };
    };
  };

  perSystem = {pkgs, ...}: {
    checks.agent-kiro = pkgs.runCommand "agent-kiro-check" {nativeBuildInputs = [pkgs.python3];} ''
      cp -r ${./agent-kiro} agent-kiro
      export HOME=$TMPDIR
      python3 -m unittest discover -s agent-kiro/tests -v
      touch $out
    '';
  };
}
