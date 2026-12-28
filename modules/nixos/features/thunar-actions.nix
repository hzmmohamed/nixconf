# Thunar right-click entries, declared: `preferences.thunar.actions.<key>`
# becomes a custom action (unique-id `nixconf-<key>`) merged into
# ~/.config/Thunar/uca.xml at activation. uca.xml stays writable: entries
# added in Thunar's own dialog, and SharePoint's submenu, are kept as they
# are. Removing a key removes its entry on the next switch.
#
# Ships "Copy path" (full paths, one per line, on the Wayland clipboard) and
# "Copy repo path" (relative to the git repo). Other entries live with their
# tool: "Open terminal here" (desktop), "Open in VSCodium" (vscode).
{...}: {
  flake.nixosModules.thunar-actions = {
    config,
    lib,
    pkgs,
    ...
  }: let
    user = config.preferences.user.name;
    cfg = config.preferences.thunar;

    copyPath = pkgs.writeShellApplication {
      name = "thunar-copy-path";
      runtimeInputs = [pkgs.wl-clipboard];
      text = ''printf '%s\n' "$@" | wl-copy -n'';
    };

    # Relative to the git repo holding each path; outside a repo, absolute.
    copyRepoPath = pkgs.writeShellApplication {
      name = "thunar-copy-repo-path";
      runtimeInputs = [pkgs.wl-clipboard pkgs.git pkgs.coreutils];
      text = ''
        for p in "$@"; do
          d=$p
          [ -d "$d" ] || d=$(dirname -- "$d")
          if top=$(git -C "$d" rev-parse --show-toplevel 2>/dev/null); then
            realpath --relative-to="$top" -- "$p"
          else
            printf '%s\n' "$p"
          fi
        done | wl-copy -n
      '';
    };

    actionsJson = pkgs.writeText "thunar-actions.json" (builtins.toJSON cfg.actions);
  in {
    options.preferences.thunar.actions = lib.mkOption {
      description = "Thunar custom actions, by key. %f: one path, %F: every selected path.";
      default = {};
      type = lib.types.attrsOf (lib.types.submodule {
        options = {
          name = lib.mkOption {type = lib.types.str;};
          command = lib.mkOption {type = lib.types.str;};
          icon = lib.mkOption {
            type = lib.types.str;
            default = "";
          };
          description = lib.mkOption {
            type = lib.types.str;
            default = "";
          };
          submenu = lib.mkOption {
            type = lib.types.str;
            default = "";
          };
          patterns = lib.mkOption {
            type = lib.types.str;
            default = "*";
          };
          directories = lib.mkOption {
            type = lib.types.bool;
            default = true;
          };
          files = lib.mkOption {
            type = lib.types.bool;
            default = true;
          };
        };
      });
    };

    config = lib.mkIf config.programs.thunar.enable {
      preferences.thunar.actions.copy-path = {
        name = "Copy path";
        icon = "edit-copy";
        description = "Copy the full path of the selection";
        command = "${lib.getExe copyPath} %F";
      };
      preferences.thunar.actions.copy-repo-path = {
        name = "Copy repo path";
        icon = "edit-copy";
        description = "Copy the path relative to its git repository";
        command = "${lib.getExe copyRepoPath} %F";
      };

      home-manager.users.${user} = {lib, ...}: {
        home.activation.thunarActions = lib.hm.dag.entryAfter ["writeBoundary"] ''
          run ${pkgs.python3}/bin/python3 -I ${./thunar-actions/merge_uca.py} ${actionsJson} \
            || echo "thunar-actions: could not update Thunar's uca.xml" >&2
        '';
      };
    };
  };

  perSystem = {pkgs, ...}: {
    checks.thunar-actions = pkgs.runCommand "thunar-actions-check" {nativeBuildInputs = [pkgs.python3];} ''
      cp -r ${./thunar-actions} thunar-actions
      python3 -m unittest discover -s thunar-actions/tests -v
      touch $out
    '';
  };
}
