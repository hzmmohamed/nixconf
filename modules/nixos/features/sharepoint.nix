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
#   backups ~/backup/sharepoint/<name> whole libraries (or folders), daily:
#                                      current/ is the mirror, versions/<date>/
#                                      holds what was deleted or overwritten
#                                      upstream, kept `keepDays`; a size budget
#                                      refuses runs that won't fit
#
# Each remote is an rclone remote in ~/.config/rclone/rclone.conf, one per
# document library (TfC: a SharePoint site per project). `sharepoint login`
# signs in once; `sharepoint add` picks a site, then a library, and makes
# its remote from that sign-in. The config holds the OAuth
# token and rclone rewrites it on every refresh, so it can't be a read-only
# sops file. Units of a remote that isn't configured yet are skipped, not
# failed.
#
# Auth: delegated OAuth as the user, read-only scopes by default (mounts are
# read-only, syncs download-only), so a leaked token can read but not change
# SharePoint. rclone's own Entra app is used unless `auth.clientId` names a
# TfC app registration (if the tenant blocks user consent to third-party
# apps). Anything running as the owner (agents too) can read the token.
#
# Logins die quietly (refresh token lifetime, the tenant's Conditional
# Access): `sharepoint-check` lists every remote daily, writes
# ~/.local/state/sharepoint/status, and a failed check, mount or sync raises
# a notification naming the fix (`sharepoint login`, which renews them all).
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

    home = config.users.users.${user}.home;

    mountRemotes = lib.attrNames (lib.filterAttrs (_: l: l.mount) cfg.libraries);
    allRemotes = lib.unique (lib.attrNames cfg.libraries
      ++ lib.mapAttrsToList (_: s: s.remote) cfg.syncs
      ++ lib.mapAttrsToList (_: b: b.remote) cfg.backups);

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
        msg="$unit failed. Details: journalctl --user -u $unit -n 30. If the sign-in expired: sharepoint login."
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
            echo "unset $r: not connected; run: sharepoint add $r" >>"$out"
            continue
          fi
          if err=$(timeout 90 rclone lsf --max-depth 1 "$r:" 2>&1 >/dev/null); then
            echo "ok $r $(date -Is)" >>"$out"
          else
            failed=1
            if grep -qiE 'invalid_grant|AADSTS|token|unauthori[sz]ed|401' <<<"$err"; then
              echo "login $r: sign-in expired; run: sharepoint login" >>"$out"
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

    # Sign in once, add libraries by picking them. `sharepoint login` signs
    # in the hidden account remote (rclone's browser flow; over SSH forward
    # its port: ssh -L 53682:localhost:53682 <host>) and hands the fresh
    # token to every library remote. `sharepoint add` lists the sites you can
    # reach (Graph /sites?search=*), then the site's libraries, and creates
    # the library remote from the account's token: no second browser login.
    # Microsoft refresh tokens survive being redeemed, so copies stay valid.
    login = pkgs.writeShellApplication {
      name = "sharepoint-login";
      runtimeInputs = [pkgs.rclone pkgs.jq pkgs.curl pkgs.coreutils pkgs.gnugrep pkgs.gnused pkgs.gawk pkgs.util-linux pkgs.fzf];
      text = ''
        account=${lib.escapeShellArg cfg.auth.accountRemote}
        scopes=${lib.escapeShellArg cfg.auth.scopes}
        marker=sharepoint-nix
        auth=()
        ${lib.optionalString (cfg.auth.clientId != null) ''
          auth+=(client_id=${lib.escapeShellArg cfg.auth.clientId})
        ''}

        has() { rclone listremotes | grep -qxF "$1:"; }
        conf() { rclone config dump | jq -r --arg r "$1" --arg k "$2" '.[$r][$k] // empty'; }

        signin() {
          echo "Sign in as yourself in the browser window rclone opens (read-only access)."
          echo "Over SSH: reconnect with 'ssh -L 53682:localhost:53682 <host>' and open"
          echo "the http://127.0.0.1:53682/auth?... link it prints on your machine."
          if has "$account"; then
            rclone config update "$account" access_scopes="$scopes" config_refresh_token=true
          else
            ${
          if cfg.auth.clientId != null
          then ''
            read -rsp "Client secret of the app registration (kept obscured in rclone.conf): " secret
            echo
            auth+=(client_secret="$secret")
          ''
          else ""
        }
            rclone config create "$account" onedrive access_scopes="$scopes" description="$marker-account" "''${auth[@]}"
          fi
          tok=$(conf "$account" token)
          n=0
          while read -r r; do
            rclone config update "$r" token="$tok" config_refresh_token=false --non-interactive >/dev/null
            n=$((n + 1))
          done < <(rclone config dump | jq -r --arg m "$marker" 'to_entries[] | select(.value.description == $m) | .key')
          echo "Signed in; $n libraries updated."
        }

        # A current access token: listing the account refreshes it if needed.
        token() {
          has "$account" || signin >&2
          if ! rclone lsf --max-depth 1 "$account:" >/dev/null 2>&1; then
            echo "Sign-in expired." >&2
            signin >&2
          fi
          conf "$account" token | jq -r .access_token
        }

        graph() {
          local url="https://graph.microsoft.com/v1.0$1"
          while [ -n "$url" ]; do
            page=$(curl -fsS -H "Authorization: Bearer $TOKEN" "$url")
            jq -c '.value[]' <<<"$page"
            url=$(jq -r '."@odata.nextLink" // empty' <<<"$page")
          done
        }

        pick() { # stdin: "label<TAB>value" lines; prints the value
          if [ -t 0 ] || [ -t 2 ]; then
            fzf --delimiter='\t' --with-nth=1 --prompt="$1 > " --height=60% --reverse | cut -f2
          else
            head -1 | cut -f2
          fi
        }

        slug() { tr '[:upper:]' '[:lower:]' <<<"$1" | sed -E 's/[^a-z0-9]+/-/g; s/^-+|-+$//g'; }

        sites() {
          graph "/sites?search=*&\$select=id,displayName,webUrl" |
            jq -r '[.displayName, .webUrl, .id] | @tsv' | sort -f
        }

        add() {
          remote=''${1:-} site=''${2:-} library=''${3:-}
          TOKEN=$(token)
          if [ -z "$site" ]; then
            site=$( { printf 'Your OneDrive\tonedrive\n'; sites | awk -F'\t' '{printf "%s  (%s)\t%s\n", $1, $2, $3}'; } |
              pick "Site") || true
            [ -n "$site" ] || { echo "No site picked." >&2; exit 1; }
          fi
          if [ "$site" = onedrive ]; then
            drive=$(curl -fsS -H "Authorization: Bearer $TOKEN" "https://graph.microsoft.com/v1.0/me/drive?\$select=id,name")
            id=$(jq -r .id <<<"$drive"); type=business; sname=onedrive; library=OneDrive
          else
            if [[ $site == http* ]]; then
              host=$(sed -E 's#^https?://([^/]+).*#\1#' <<<"$site")
              spath=$(sed -nE 's#^https?://[^/]+(/(sites|teams)/[^/?]+).*#\1#p' <<<"$site")
              [ -n "$spath" ] || { echo "Expected https://<tenant>.sharepoint.com/sites/<site>; got $site" >&2; exit 2; }
              site=$(curl -fsS -H "Authorization: Bearer $TOKEN" "https://graph.microsoft.com/v1.0/sites/$host:$spath?\$select=id" | jq -r .id)
            fi
            sinfo=$(curl -fsS -H "Authorization: Bearer $TOKEN" "https://graph.microsoft.com/v1.0/sites/$site?\$select=displayName,webUrl")
            sname=$(jq -r .displayName <<<"$sinfo")
            drives=$(graph "/sites/$site/drives?\$select=id,name,webUrl")
            if [ -z "$library" ]; then
              if [ "$(grep -c . <<<"$drives")" -eq 1 ]; then
                library=$(jq -r .name <<<"$drives")
              else
                library=$(jq -r '[.name, .name] | @tsv' <<<"$drives" | pick "Library in $sname") || true
              fi
            fi
            id=$(jq -r --arg n "$library" 'select(.name == $n) | .id' <<<"$drives")
            [ -n "$id" ] || { echo "No library '$library' in $sname." >&2; exit 1; }
            type=documentLibrary
          fi
          if [ -z "$remote" ]; then
            remote=$(slug "$sname")
            case "$library" in Documents | "Shared Documents" | OneDrive) ;; *) remote="$remote-$(slug "$library")" ;; esac
            if [ -t 0 ]; then read -rei "$remote" -p "Name for it: " remote; fi
          fi
          has "$remote" && { echo "'$remote' exists already." >&2; exit 1; }
          extra=()
          for k in client_id client_secret; do
            v=$(conf "$account" "$k")
            [ -z "$v" ] || extra+=("$k=$v")
          done
          rclone config create "$remote" onedrive token="$(conf "$account" token)" \
            drive_id="$id" drive_type="$type" access_scopes="$scopes" description="$marker" \
            "''${extra[@]}" config_refresh_token=false --non-interactive --no-obscure >/dev/null
          echo "$remote → $sname / $library"
          rclone lsf --max-depth 1 "$remote:" | head -10 | sed 's/^/  /'
          echo
          echo "Mount it, or copy a folder of it, in the host config, then deploy:"
          echo "  preferences.sharepoint.libraries.$remote = {};"
          echo "  preferences.sharepoint.syncs.<name> = {remote = \"$remote\"; path = \"<folder>\";};"
        }

        case "$1" in
          login) signin ;;
          add) shift; add "$@" ;;
          sites) TOKEN=$(token); sites | cut -f1,2 | column -t -s "$(printf '\t')" ;;
          *) echo "usage: sharepoint-login login|add [remote] [site] [library]|sites" >&2; exit 2 ;;
        esac
      '';
    };

    # One backup run: size budget check, mirror into current/ with replaced
    # and deleted files moved to versions/<stamp>/, prune old versions, write
    # ~/.local/state/sharepoint/backup-<name> for `sharepoint status`.
    backupRun = pkgs.writeShellApplication {
      name = "sharepoint-backup";
      runtimeInputs = [pkgs.rclone pkgs.jq pkgs.coreutils];
      text = ''
        name=$1 src=$2 dest=$3 keep=$4 budget=$5
        shift 5
        state="''${XDG_STATE_HOME:-$HOME/.local/state}/sharepoint"
        mkdir -p "$state" "$dest/current" "$dest/versions"
        if [ "$budget" != none ]; then
          limit=$(numfmt --from=iec "$budget")
          upstream=$(rclone size --json "$src" | jq .bytes)
          kept=$(du -sb "$dest/versions" | cut -f1)
          if [ $((upstream + kept)) -gt "$limit" ]; then
            echo "backup $name over budget: upstream $(numfmt --to=iec "$upstream") + versions $(numfmt --to=iec "$kept") > $budget" | tee "$state/backup-$name.error" >&2
            exit 1
          fi
        fi
        stamp=$(date +%Y-%m-%dT%H%M)
        rclone sync "$src" "$dest/current" --backup-dir "$dest/versions/$stamp" \
          --ignore-size --ignore-checksum --transfers 4 --log-level NOTICE "$@"
        cutoff=$(date -d "-$keep days" +%Y-%m-%dT%H%M)
        shopt -s nullglob
        for v in "$dest"/versions/*/; do
          b=$(basename "$v")
          if [[ $b < $cutoff ]]; then rm -rf -- "$v"; fi
        done
        versions=("$dest"/versions/*/)
        rm -f "$state/backup-$name.error"
        {
          echo "last=$(date -Is)"
          echo "current=$(du -sh "$dest/current" | cut -f1)"
          echo "versions=$(du -sh "$dest/versions" | cut -f1) in ''${#versions[@]} runs, kept $keep days"
          echo "budget=$budget"
        } >"$state/backup-$name"
      '';
    };

    cli = pkgs.writeShellApplication {
      name = "sharepoint";
      runtimeInputs = [pkgs.rclone pkgs.systemd pkgs.coreutils check login];
      text = ''
        state="''${XDG_STATE_HOME:-$HOME/.local/state}/sharepoint"
        mounts=(${lib.escapeShellArgs mountRemotes})
        syncs=(${lib.escapeShellArgs (lib.attrNames cfg.syncs)})
        backups=(${lib.escapeShellArgs (lib.attrNames cfg.backups)})
        usage() {
          cat <<'EOF'
        sharepoint: rclone mounts and synced copies of SharePoint libraries

          status                          units, last check, sync and backup state
          check                           test every remote's login now
          login                           sign in (or again, when it expired): every
                                          library picks up the new login
          add [remote] [site] [library]   pick a site, then a library, and connect
                                          it (no arguments: interactive pickers)
          sites                           the SharePoint sites you can reach
          sync [name]                     run a synced copy now (all without a name)
          backup [name]                   run a backup now (all without a name)
          restart                         restart mounts after a config change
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
            for s in "''${syncs[@]}"; do
              echo "sync $s: $(cat "$state/synced-$s" 2>/dev/null || echo never)"
            done
            for b in "''${backups[@]}"; do
              echo "backup $b:"
              cat "$state/backup-$b.error" 2>/dev/null || true
              sed 's/^/  /' "$state/backup-$b" 2>/dev/null || echo "  never"
            done
            ;;
          check) sharepoint-check ;;
          login | reconnect)
            sharepoint-login login
            start_units
            ;;
          add | setup)
            shift
            sharepoint-login add "$@"
            start_units
            ;;
          sites) sharepoint-login sites ;;
          sync)
            if [ $# -ge 2 ]; then
              systemctl --user start "sharepoint-sync-$2.service"
            else
              for s in "''${syncs[@]}"; do systemctl --user start "sharepoint-sync-$s.service"; done
            fi
            ;;
          backup)
            if [ $# -ge 2 ]; then
              systemctl --user start "sharepoint-backup-$2.service"
            else
              for b in "''${backups[@]}"; do systemctl --user start "sharepoint-backup-$b.service"; done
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

    backupUnit = name: b: {
      Unit =
        {
          Description = "SharePoint backup ${name} (${b.remote}:${b.path})";
        }
        // onFailure "sharepoint-backup-${name}";
      Service = {
        Type = "oneshot";
        ExecCondition = "${hasRemote} ${b.remote}";
        ExecStart = lib.escapeShellArgs ([
            (lib.getExe backupRun)
            name
            "${b.remote}:${b.path}"
            "${cfg.backupDir}/${name}"
            (toString b.keepDays)
            (
              if b.budget == null
              then "none"
              else b.budget
            )
          ]
          ++ b.extraArgs);
        Nice = 15;
        IOSchedulingClass = "idle";
        TimeoutStartSec = "infinity";
      };
    };

    timer = desc: interval: {
      Unit.Description = desc;
      Timer = {
        OnCalendar = interval;
        OnStartupSec = "5min";
        Persistent = true;
        RandomizedDelaySec = "5min";
      };
      Install.WantedBy = ["timers.target"];
    };
  in {
    options.preferences.sharepoint = {
      auth = {
        scopes = lib.mkOption {
          type = lib.types.str;
          default = "Files.Read Files.Read.All Sites.Read.All offline_access";
          description = ''
            Microsoft Graph scopes asked at login (rclone access_scopes). Read
            only by default; rclone's read-write set is "Files.Read
            Files.ReadWrite Files.Read.All Files.ReadWrite.All Sites.Read.All
            offline_access". A change applies at the next `sharepoint
            reconnect`.
          '';
        };
        accountRemote = lib.mkOption {
          type = lib.types.str;
          default = "sharepoint-account";
          description = ''
            rclone remote holding the sign-in (your OneDrive); library
            remotes get their tokens from it. Not mounted.
          '';
        };
        clientId = lib.mkOption {
          type = lib.types.nullOr lib.types.str;
          default = null;
          description = ''
            Application (client) ID of an Entra app registration to log in
            through instead of rclone's own (needed when the tenant blocks
            user consent to third-party apps). `sharepoint login` asks for
            its client secret and keeps it in rclone.conf. Not a secret.
          '';
        };
      };

      cacheMaxSize = lib.mkOption {
        type = lib.types.str;
        default = "50G";
        description = "Default VFS cache cap per mounted library (rclone size suffixes).";
      };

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
              default = cfg.cacheMaxSize;
              defaultText = lib.literalExpression "config.preferences.sharepoint.cacheMaxSize";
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

      backups = lib.mkOption {
        default = {};
        description = ''
          Libraries (or folders) backed up to <backupDir>/<name>: current/ is
          a mirror; files deleted or replaced upstream move to
          versions/<date>/ and are kept `keepDays`. Independent of `syncs`.
        '';
        example = lib.literalExpression ''
          { tfc-projects = { remote = "tfc-projects"; budget = "400G"; }; }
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
              default = "daily";
              description = "systemd OnCalendar expression.";
            };
            keepDays = lib.mkOption {
              type = lib.types.ints.positive;
              default = 90;
              description = "Keep deleted or replaced versions this many days.";
            };
            budget = lib.mkOption {
              type = lib.types.nullOr lib.types.str;
              default = null;
              example = "400G";
              description = ''
                Disk budget (IEC suffixes: 400G, 1T) for upstream size plus
                kept versions; a run that wouldn't fit fails and alerts
                instead of filling the disk. null: no limit.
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

      backupDir = lib.mkOption {
        type = lib.types.str;
        default = "${home}/backup/sharepoint";
        defaultText = lib.literalExpression ''"''${home}/backup/sharepoint"'';
        description = "Backups' root (absolute: may be another drive).";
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
      environment.systemPackages = [pkgs.rclone cli check login];

      home-manager.users.${user} = {
        systemd.user.services =
          lib.listToAttrs (map (r: lib.nameValuePair "sharepoint-mount-${r}" (mountUnit r)) mountRemotes)
          // lib.mapAttrs' (n: s: lib.nameValuePair "sharepoint-sync-${n}" (syncUnit n s)) cfg.syncs
          // lib.mapAttrs' (n: b: lib.nameValuePair "sharepoint-backup-${n}" (backupUnit n b)) cfg.backups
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
          lib.mapAttrs' (n: s: lib.nameValuePair "sharepoint-sync-${n}" (timer "SharePoint copy ${n}" s.interval)) cfg.syncs
          // lib.mapAttrs' (n: b: lib.nameValuePair "sharepoint-backup-${n}" (timer "SharePoint backup ${n}" b.interval)) cfg.backups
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
