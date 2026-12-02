# SharePoint / OneDrive for Business on Linux, through rclone (onedrive
# backend). Two layers, both systemd user services of the owner:
#
#   mounts  ~/sharepoint/<remote>      read-only FUSE mount per library, full
#                                      VFS cache: browse the tree, a file
#                                      downloads when opened (cache capped)
#   syncs   ~/data/sharepoint/<name>   a mirror of chosen folders on a timer:
#                                      what agents and scripts read (grep,
#                                      pandas, duckdb on a mount would pull
#                                      every file through FUSE)
#
# Each remote is an rclone remote in ~/.config/rclone/rclone.conf, made once
# by hand (`sharepoint setup`): the config holds the OAuth token and rclone
# rewrites it on every refresh, so it can't be a read-only sops file. Units
# of a remote that isn't configured yet are skipped, not failed.
#
# Logins die quietly (refresh token lifetime, the tenant's Conditional
# Access): `sharepoint-check` lists every remote daily, writes
# ~/.local/state/sharepoint/status, and a failed check, mount or sync raises
# a notification naming the fix (`sharepoint reconnect <remote>`).
#
# SharePoint rewrites Office files after upload (metadata), so their size and
# hash never match what was uploaded: syncs pass --ignore-size and
# --ignore-checksum and compare modification times. Mounts are read-only:
# write through the web UI, Teams, or the M365 connector.
{...}: {
  flake.nixosModules.sharepoint = {
    config,
    lib,
    pkgs,
    ...
  }: let
    user = config.preferences.user.name;
    cfg = config.preferences.sharepoint;

    mountRemotes = lib.attrNames (lib.filterAttrs (_: l: l.mount) cfg.libraries);
    syncRemotes = lib.unique (lib.mapAttrsToList (_: s: s.remote) cfg.syncs);
    allRemotes = lib.unique (lib.attrNames cfg.libraries ++ syncRemotes);

    rclone = lib.getExe pkgs.rclone;
    # rclone finds fusermount3 on PATH; the setuid one is a wrapper.
    fusePath = "PATH=/run/wrappers/bin:${lib.makeBinPath [pkgs.coreutils]}";

    # Exit 0 when the remote exists in rclone.conf: an ExecCondition, so a
    # remote not set up yet leaves its units skipped instead of failed.
    hasRemote = pkgs.writeShellScript "sharepoint-has-remote" ''
      ${rclone} listremotes 2>/dev/null | ${lib.getExe' pkgs.gnugrep "grep"} -qxF "$1:"
    '';

    alert = pkgs.writeShellApplication {
      name = "sharepoint-alert";
      runtimeInputs = [pkgs.libnotify pkgs.coreutils pkgs.gnugrep];
      text = ''
        unit="''${1:-sharepoint}"
        msg="$unit failed. Details: journalctl --user -u $unit -n 30. If the login expired: sharepoint reconnect <remote>."
        if [ -f "''${XDG_STATE_HOME:-$HOME/.local/state}/sharepoint/status" ]; then
          msg="$msg $(grep -v '^ok ' "''${XDG_STATE_HOME:-$HOME/.local/state}/sharepoint/status" | head -3 | tr '\n' ' ')"
        fi
        echo "$msg" >&2
        notify-send -a SharePoint -u critical "SharePoint" "$msg" 2>/dev/null || true
      '';
    };

    check = pkgs.writeShellApplication {
      name = "sharepoint-check";
      runtimeInputs = [pkgs.rclone pkgs.coreutils pkgs.gnugrep];
      text = ''
        state="''${XDG_STATE_HOME:-$HOME/.local/state}/sharepoint"
        mkdir -p "$state"
        out="$state/status.tmp"
        : >"$out"
        failed=0
        configured=$(rclone listremotes 2>/dev/null || true)
        for r in ${lib.escapeShellArgs allRemotes}; do
          if ! grep -qxF "$r:" <<<"$configured"; then
            echo "unset $r: not configured; run: sharepoint setup $r" >>"$out"
            continue
          fi
          if err=$(timeout 90 rclone lsf --max-depth 1 "$r:" 2>&1 >/dev/null); then
            echo "ok $r $(date -Is)" >>"$out"
          else
            failed=1
            if grep -qiE 'invalid_grant|AADSTS|token|unauthori[sz]ed|401' <<<"$err"; then
              echo "login $r: login expired; run: sharepoint reconnect $r" >>"$out"
            else
              echo "error $r: $(tail -1 <<<"$err")" >>"$out"
            fi
          fi
        done
        mv "$out" "$state/status"
        cat "$state/status"
        exit "$failed"
      '';
    };

    cli = pkgs.writeShellApplication {
      name = "sharepoint";
      runtimeInputs = [pkgs.rclone pkgs.systemd pkgs.coreutils check];
      text = ''
        state="''${XDG_STATE_HOME:-$HOME/.local/state}/sharepoint"
        mounts=(${lib.escapeShellArgs mountRemotes})
        syncs=(${lib.escapeShellArgs (lib.attrNames cfg.syncs)})
        usage() {
          cat <<'EOF'
        sharepoint: rclone mounts and synced copies of SharePoint libraries

          status              units, last check, last sync per copy
          check               test every remote's login now
          setup <remote>      create an rclone remote (interactive: storage
                              "onedrive", then the SharePoint site URL), then
                              start its units
          reconnect <remote>  log in again (token expired or revoked)
          sync [name]         run one synced copy now (all without a name)
          restart             restart mounts after a config change
        EOF
        }
        start_units() {
          systemctl --user daemon-reload
          for m in "''${mounts[@]}"; do systemctl --user restart "sharepoint-mount-$m.service" || true; done
          systemctl --user start sharepoint-check.service || true
        }
        case "''${1:-status}" in
          status)
            systemctl --user list-units --all --no-pager 'sharepoint-*' || true
            echo
            systemctl --user list-timers --all --no-pager 'sharepoint-*' || true
            echo
            echo "Last check:"
            cat "$state/status" 2>/dev/null || echo "  (none yet: sharepoint check)"
            ;;
          check) sharepoint-check ;;
          setup)
            [ $# -eq 2 ] || { usage; exit 2; }
            echo "rclone config: n (new remote) → name '$2' → storage 'onedrive' →"
            echo "defaults → log in in the browser → type 'url' → the site URL"
            echo "(https://<tenant>.sharepoint.com/sites/<site>) → pick the library."
            echo "Over SSH without a browser: answer 'n' to auto config and run"
            echo "'rclone authorize onedrive' on a machine with one."
            rclone config
            start_units
            ;;
          reconnect)
            [ $# -eq 2 ] || { usage; exit 2; }
            rclone config reconnect "$2:"
            start_units
            ;;
          sync)
            if [ $# -ge 2 ]; then
              systemctl --user start "sharepoint-sync-$2.service"
            else
              for s in "''${syncs[@]}"; do systemctl --user start "sharepoint-sync-$s.service"; done
            fi
            ;;
          restart) start_units ;;
          -h | --help | help) usage ;;
          *) usage; exit 2 ;;
        esac
      '';
    };

    onFailure = unit: {OnFailure = ["sharepoint-alert@${unit}.service"];};

    mountUnit = remote: let
      dir = "%h/${cfg.mountDir}/${remote}";
      lib' = cfg.libraries.${remote};
    in {
      Unit =
        {
          Description = "SharePoint library ${remote} (rclone mount, read-only)";
          StartLimitIntervalSec = 600;
          StartLimitBurst = 5;
        }
        // onFailure "sharepoint-mount-${remote}";
      Service = {
        Type = "notify";
        Environment = [fusePath];
        ExecCondition = "${hasRemote} ${remote}";
        ExecStartPre = "${lib.getExe' pkgs.coreutils "mkdir"} -p ${dir}";
        ExecStart = lib.concatStringsSep " " ([
            rclone
            "mount"
            "${remote}:"
            dir
            "--read-only"
            "--vfs-cache-mode full"
            "--vfs-cache-max-size ${lib'.cacheMaxSize}"
            "--vfs-cache-max-age ${lib'.cacheMaxAge}"
            "--dir-cache-time 15m"
            "--poll-interval 1m"
            "--cache-dir %C/rclone-sharepoint"
            "--log-level NOTICE"
          ]
          ++ lib'.extraArgs);
        ExecStopPost = "-/run/wrappers/bin/fusermount3 -uz ${dir}";
        Restart = "on-failure";
        RestartSec = 30;
      };
      Install.WantedBy = ["default.target"];
    };

    syncUnit = name: s: {
      Unit =
        {
          Description = "SharePoint copy ${name} (${s.remote}:${s.path})";
        }
        // onFailure "sharepoint-sync-${name}";
      Service = {
        Type = "oneshot";
        ExecCondition = "${hasRemote} ${s.remote}";
        ExecStartPre = "${lib.getExe' pkgs.coreutils "mkdir"} -p %h/${cfg.syncDir}/${name}";
        ExecStart = lib.concatStringsSep " " ([
            rclone
            "sync"
            (lib.escapeShellArg "${s.remote}:${s.path}")
            "%h/${cfg.syncDir}/${name}"
            "--ignore-size"
            "--ignore-checksum"
            "--transfers 4"
            "--log-level NOTICE"
            "--stats-one-line"
            "--stats 0"
          ]
          ++ lib.optionals (s.maxDelete != null) ["--max-delete ${toString s.maxDelete}"]
          ++ s.extraArgs);
        # A stamp agents can read: when this copy was last current.
        ExecStartPost = "${pkgs.writeShellScript "sharepoint-stamp" ''
          d="''${XDG_STATE_HOME:-$HOME/.local/state}/sharepoint"
          ${lib.getExe' pkgs.coreutils "mkdir"} -p "$d"
          ${lib.getExe' pkgs.coreutils "date"} -Is >"$d/synced-$1"
        ''} ${name}";
        Nice = 10;
        IOSchedulingClass = "idle";
        TimeoutStartSec = "6h";
      };
    };
  in {
    options.preferences.sharepoint = {
      libraries = lib.mkOption {
        default = {};
        description = ''
          rclone remotes (one per SharePoint document library or OneDrive),
          by remote name. Each is mounted read-only at ~/<mountDir>/<name>
          unless `mount = false` (then it only feeds `syncs`).
        '';
        example = lib.literalExpression ''
          { tfc-projects = {}; tfc-data = { mount = false; }; }
        '';
        type = lib.types.attrsOf (lib.types.submodule {
          options = {
            mount = lib.mkOption {
              type = lib.types.bool;
              default = true;
              description = "Mount this library read-only.";
            };
            cacheMaxSize = lib.mkOption {
              type = lib.types.str;
              default = "50G";
              description = "VFS cache cap; least recently used files are evicted past it.";
            };
            cacheMaxAge = lib.mkOption {
              type = lib.types.str;
              default = "720h";
              description = "Evict cached files not opened for this long.";
            };
            extraArgs = lib.mkOption {
              type = lib.types.listOf lib.types.str;
              default = [];
              description = "Extra `rclone mount` arguments.";
            };
          };
        });
      };

      syncs = lib.mkOption {
        default = {};
        description = ''
          Folders mirrored to ~/<syncDir>/<name> on a timer (download only:
          local edits are overwritten, files removed upstream are removed
          here). The copy agents and scripts work on.
        '';
        example = lib.literalExpression ''
          { d_abm-inputs = { remote = "tfc-data"; path = "Projects/ABM/inputs"; }; }
        '';
        type = lib.types.attrsOf (lib.types.submodule {
          options = {
            remote = lib.mkOption {
              type = lib.types.str;
              description = "rclone remote name.";
            };
            path = lib.mkOption {
              type = lib.types.str;
              default = "";
              description = "Folder inside the remote (\"\" = the whole library).";
            };
            interval = lib.mkOption {
              type = lib.types.str;
              default = "hourly";
              description = "systemd OnCalendar expression.";
            };
            maxDelete = lib.mkOption {
              type = lib.types.nullOr lib.types.ints.unsigned;
              default = 200;
              description = ''
                Abort a run that would delete more local files than this (a
                renamed or moved folder upstream); null for no limit.
              '';
            };
            extraArgs = lib.mkOption {
              type = lib.types.listOf lib.types.str;
              default = [];
              description = "Extra `rclone sync` arguments (e.g. --exclude).";
            };
          };
        });
      };

      mountDir = lib.mkOption {
        type = lib.types.str;
        default = "sharepoint";
        description = "Mount root, relative to home.";
      };
      syncDir = lib.mkOption {
        type = lib.types.str;
        default = "data/sharepoint";
        description = "Synced copies' root, relative to home.";
      };
    };

    config = {
      environment.systemPackages = [pkgs.rclone cli check];

      home-manager.users.${user} = {
        systemd.user.services =
          lib.listToAttrs (map (r: lib.nameValuePair "sharepoint-mount-${r}" (mountUnit r)) mountRemotes)
          // lib.mapAttrs' (n: s: lib.nameValuePair "sharepoint-sync-${n}" (syncUnit n s)) cfg.syncs
          // {
            "sharepoint-alert@" = {
              Unit.Description = "SharePoint failure notification for %i";
              Service = {
                Type = "oneshot";
                ExecStart = "${lib.getExe alert} %i";
              };
            };
            sharepoint-check = {
              Unit =
                {
                  Description = "SharePoint: test every remote's login";
                }
                // onFailure "sharepoint-check";
              Service = {
                Type = "oneshot";
                ExecStart = lib.getExe check;
              };
            };
          };

        systemd.user.timers =
          lib.mapAttrs' (n: s:
            lib.nameValuePair "sharepoint-sync-${n}" {
              Unit.Description = "SharePoint copy ${n}";
              Timer = {
                OnCalendar = s.interval;
                OnStartupSec = "5min";
                Persistent = true;
                RandomizedDelaySec = "5min";
              };
              Install.WantedBy = ["timers.target"];
            })
          cfg.syncs
          // lib.optionalAttrs (allRemotes != []) {
            sharepoint-check = {
              Unit.Description = "SharePoint login check";
              Timer = {
                OnCalendar = "daily";
                OnStartupSec = "10min";
                Persistent = true;
              };
              Install.WantedBy = ["timers.target"];
            };
          };
      };
    };
  };
}
