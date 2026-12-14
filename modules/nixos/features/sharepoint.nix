# SharePoint / OneDrive for Business on Linux, through rclone (onedrive
# backend). Three layers, all systemd user services of the owner:
#
#   mounts  ~/sharepoint/<remote>      read-only FUSE mount per library, full
#                                      VFS cache: browse the tree, a file
#                                      downloads when opened (cache capped).
#                                      With `projectsDir`: <projectsDir>/
#                                      <project>/<Library>, one folder per
#                                      site (offline/ links to its copies,
#                                      drafts/, AGENTS.md for agents); the
#                                      old path becomes a symlink to it
#   syncs   ~/data/sharepoint/<name>   a mirror of chosen folders on a timer:
#                                      what agents and scripts read (grep,
#                                      pandas, duckdb on a mount would pull
#                                      every file through FUSE)
#
#   backups ~/backup/sharepoint/<name> whole libraries (or folders), daily:
#                                      current/ is the mirror, versions/<date>/
#                                      holds what was deleted or overwritten
#                                      upstream, kept `keepDays`, within an
#                                      optional size budget
#
# Declarative and ad hoc side by side: libraries/syncs/backups in Nix get
# their own units; `sharepoint mount <remote>` and `sharepoint copy <name>
# <remote>:<path>` start template units (sharepoint-mount@, sharepoint-copy@)
# at runtime, no deploy, kept across reboots until `unmount`/`uncopy`.
# `sharepoint ls` shows both, marked nix or ad hoc.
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
# State: `sharepoint-core` (Python, stdlib) owns ~/.local/state/sharepoint/
# status.json (every run, check and pause, written atomically under a lock)
# and remotes.json (site, library and web address of each `add`ed remote).
# Each copy gets a `.sharepoint.json` at its root (source, web link, last
# good run; excluded from the sync). For agents: `sharepoint where <path>`
# (source and web link), `fresh <copy> --within 2h` (exit code) and
# `status --json`. Copies removed (`uncopy`, or dropped from Nix) and the
# hidden account remote are left out of what readers see.
#
# Runs: files a copy deletes or replaces (local edits, an upstream rename
# tripping the delete guard) are set aside in $state/set-aside/<name>/<stamp>,
# kept 30 days. A stop or shutdown mid-run (exit 130/143, no errors) is not a
# failure. `--stats 24h` is deliberate: rclone logs the final stats line only
# with an interval set. Copies pause on metered links (`pauseOnMetered`) or
# while $state/paused exists; a fresh $state/once/<name> (a notification's or
# the launcher's "copy now anyway") lets one run past the pause.
#
# Logins die quietly (refresh token lifetime, the tenant's Conditional
# Access): `sharepoint-check` lists every remote hourly and records each in
# status.json, classed by the core (offline is not an expired sign-in).
# Notifications come from status.json (`sharepoint-core notify-scan`, run by
# sharepoint-notify after every run and on each change): one per problem
# with a button for the fix (sign in again, copy past the delete guard,
# show set-aside edits, copy on a metered link, open a backup near its
# budget), replaced rather than repeated, closed once the problem clears.
# Waybar shows a glyph (custom/sharepoint, refreshed by SIGRTMIN+14), quiet
# when all is well, with the problem count otherwise.
# Agents' sends (8B, sp_drafts.py): one that finds the file open in Word
# waits, then queues (sharepoint-send-queue.timer retries hourly; the
# owner is told through notify-scan); every send that went through is a
# line in $state/sent.jsonl, and a transient unit (sharepoint-sent-notify)
# shows one message per batch, with Review and Undo.
#
# `sharepoint snapshot <dest>` (sp_snapshot*.py) is a one-off, resumable
# offline copy of every site onto a plugged-in drive (exFAT): libraries via
# `rclone copy` (never sync, nothing deleted), lists as JSON/CSV, subsites
# under <Site>/_subsites. Everything it knows lives on the drive itself:
# <dest>/_snapshot/{state.json,plan.json,manifest.csv,lock,logs/} and
# <dest>/README.txt (complete or not, written after every run). It runs
# detached as the transient user unit `sharepoint-snapshot` (follow with
# `sharepoint snapshot-status <dest>`); a re-run carries on where it
# stopped. `--plan` only compares the size bound with the free space,
# `--auth app` uses the backup app (`snapshot-app-setup`). Exit codes are
# in sp_snapshot.run's docstring (0 complete, 1 incomplete, 3 full, 4 drive
# gone, 5 already running, 6 sign-in).
#
# The AWS route (office line on a data quota): `snapshot-job` copies in AWS
# and leaves tar+zstd parts of 1 GiB on S3 (sp_snapshot_pack.py, manifest.json
# last); `snapshot-fetch <dest> --bucket B --max-transfer 20G` brings whole,
# sha256-checked parts into <dest>/_snapshot/incoming/ in capped rounds (exit
# 7: budget reached, run again), and `snapshot-unpack <dest>` extracts them
# into the same layout, deleting only its own parts (sp_snapshot_fetch.py).
#
# Backups keep a journal per run (journal/<stamp>.txt: + added, * changed,
# - deleted): `sharepoint changes|versions|restore` (restore copies to
# ~/Restored/<backup>/, never overwriting). Over budget, a run prunes the
# oldest versions first and refuses only when upstream alone doesn't fit.
#
# The launcher (vicinae extension: SharePoint, Connect SharePoint Library,
# SharePoint Backups) reads `status --json`; its file search uses the daily
# `sharepoint-index` listings in ~/.cache/sharepoint/index.
#
# SharePoint rewrites Office files after upload (metadata), so their size and
# hash never match what was uploaded: syncs pass --ignore-size and
# --ignore-checksum and compare modification times. Mounts are read-only:
# write through the web UI, Teams, or the M365 connector.
#
# Round 2. Links: `sharepoint open <link|path|name>` maps a pasted link to
# the local file (offline for plain addresses, Graph /shares for sharing
# links; exit 3 = library not connected, 4 = no access), `search` asks
# Graph by name. Writing (agents): `edit` takes a working copy under
# drafts/, `send` uploads it through Graph with If-Match after re-checking
# the eTag/cTag (exit 3 = changed on SharePoint, 4 = folder not allowed,
# 5 = queued while open in Word, 6 = sign-in missing); no delete, no
# rename; `sent`/`undo` restore through SharePoint's version history.
# Uploads use a second, separate sign-in (`login --write`, remote
# `auth.writeRemote`); mounts, copies and backups keep the read-only one.
# Only folders in ~/.config/sharepoint/writable.json or `writable` accept
# a send (`allow-write`, from a terminal or the launcher only): a guard
# against mistakes, not a boundary. `doctor` probes the three tenant
# behaviours this relies on. Thunar gets a "SharePoint" submenu merged
# into uca.xml (it has no location condition, so the entries say "Not a
# SharePoint file" elsewhere).
{self, ...}: let
  # Python core: state (status.json), run classification, where/fresh/bar.
  # Paths and nix-declared mounts come in through the environment (`env`
  # sets defaults; the CLI and units export the same values).
  mkCore = pkgs: env: extraPath:
    pkgs.runCommand "sharepoint-core" {
      nativeBuildInputs = [pkgs.makeWrapper];
      meta.mainProgram = "sharepoint-core";
    } ''
      makeWrapper ${pkgs.python3}/bin/python3 $out/bin/sharepoint-core \
        --add-flags ${./sharepoint}/sharepoint_core.py \
        --set-default SHAREPOINT_CORE $out/bin/sharepoint-core \
        ${pkgs.lib.concatStringsSep " " (pkgs.lib.mapAttrsToList (k: v: "--set-default ${k} ${pkgs.lib.escapeShellArg v}") env)} \
        --suffix PATH : ${pkgs.lib.makeBinPath ([pkgs.rclone pkgs.util-linux pkgs.libnotify pkgs.systemd pkgs.xdg-utils pkgs.procps pkgs.wl-clipboard] ++ extraPath)}
    '';

  # One copy run (declared syncs and ad hoc copies): mirror the source into
  # <syncDir>/<name>, recording the run in status.json through the core
  # (record-start first, record-end last; rclone's exit code passes through).
  # The last run's rclone log is $state/logs/copy-<name>.jsonl. Files the run
  # deletes or replaces (local edits, an upstream rename tripping the delete
  # guard after it already deleted up to the limit) are set aside in
  # $state/set-aside/<name>/<stamp>, outside the copy, kept 30 days.
  # SHAREPOINT_COPY_KIND=adhoc marks an ad hoc copy (the template unit).
  # A fresh $state/once/<name> (written by a notification's "Copy anyway",
  # under an hour old) is used up by this run; `max-delete=none` in it drops
  # the delete guard for this one run.
  # Local edits: files in the copy newer than synced-<name> (the last good
  # run) that this run sets aside are counted into record-end --edits.
  # `--stats 24h`, not 0: rclone 1.76 logs the final stats line (what
  # record-end counts) only with a stats interval set or on error.
  mkSyncRun = pkgs: core: syncDir:
    pkgs.writeShellApplication {
      name = "sharepoint-sync-run";
      runtimeInputs = [pkgs.rclone pkgs.coreutils pkgs.findutils pkgs.jq core];
      text = ''
        name=$1 src=$2 maxdel=$3
        shift 3
        dest="''${SHAREPOINT_SYNC_DIR:-$HOME/${syncDir}}/$name"
        state="''${XDG_STATE_HOME:-$HOME/.local/state}/sharepoint"
        log="$state/logs/copy-$name.jsonl"
        aside="$state/set-aside/$name"
        stamp=$(date +%Y-%m-%dT%H%M%S)
        mkdir -p "$dest" "$state/logs"
        started=$(date +%s)
        once="$state/once/$name"
        if [ -n "$(find "$once" -maxdepth 0 -mmin -60 2>/dev/null)" ] && [[ $(<"$once") == *max-delete=none* ]]; then
          maxdel=none
        fi
        rm -f -- "$once"
        edited=()
        if [ -f "$state/synced-$name" ]; then
          mapfile -d "" -t edited < <(find "$dest" -type f -newer "$state/synced-$name" \
            ! -path "$dest/.sharepoint.json" -printf '%P\0' 2>/dev/null)
        fi
        # status.json trouble never blocks the copy itself.
        sharepoint-core record-start copy "$name" --source "$src" --dir "$dest" --kind "''${SHAREPOINT_COPY_KIND:-nix}" || true
        # record-end exactly once, however the run ends (an error, a stop or
        # timeout from systemd), so a copy is never left `running`.
        ended=0 child=""
        finish() {
          [ "$ended" = 0 ] || return 0
          ended=1
          local edits=0 f
          for f in "''${edited[@]}"; do
            if [ -e "$aside/$stamp/$f" ]; then edits=$((edits + 1)); fi
          done
          sharepoint-core record-end copy "$name" --log "$log" --exit "$1" --started "$started" --edits "$edits" || true
        }
        # shellcheck disable=SC2329 # called from the traps below
        stop() {
          if [ -n "$child" ]; then
            kill -TERM "$child" 2>/dev/null || true
            wait "$child" 2>/dev/null || true
          fi
          finish "$1"
          exit "$1"
        }
        trap 'finish "$?"' EXIT
        trap 'stop 143' TERM
        trap 'stop 130' INT
        : >"$log"
        args=(--ignore-size --ignore-checksum --transfers 4
          --log-level NOTICE --use-json-log --log-file "$log" --stats-log-level NOTICE --stats 24h
          --exclude /.sharepoint.json --backup-dir "$aside/$stamp")
        [ "$maxdel" = none ] || args+=(--max-delete "$maxdel")
        rc=0
        # In the background, so a TERM reaches the trap while rclone runs.
        rclone sync "$src" "$dest" "''${args[@]}" "$@" &
        child=$!
        wait "$child" || rc=$?
        child=""
        # The journal gets the errors; the full log stays in $log.
        jq -r 'select(.level == "error") | .msg' "$log" 2>/dev/null | tail -20 >&2 || true
        finish "$rc"
        cutoff=$(date -d "-30 days" +%Y-%m-%dT%H%M%S)
        shopt -s nullglob
        for d in "$aside"/*/; do
          b=$(basename "$d")
          if [[ $b < $cutoff ]]; then rm -rf -- "$d"; fi
        done
        exit "$rc"
      '';
    };

  # One backup run (<dest> = <backupDir>/<name>): mirror the source into
  # current/, files the run replaces or deletes moved to versions/<stamp>/,
  # and its changes (+ added, * changed, - deleted) kept in
  # journal/<stamp>.txt. Before syncing, `sharepoint-core budget-plan` drops
  # versions older than <keep> days, then the oldest versions until upstream
  # (`rclone size`) plus versions fit <budget>; when upstream alone doesn't
  # fit it exits 3 and the run fails with error class `budget`. Recorded in
  # status.json like copies (record-start first, record-end exactly once);
  # the last run's rclone log is $state/logs/backup-<name>.jsonl, and the
  # core writes the legacy $state/backup-<name> lines.
  mkBackupRun = pkgs: core:
    pkgs.writeShellApplication {
      name = "sharepoint-backup";
      runtimeInputs = [pkgs.rclone pkgs.jq pkgs.coreutils pkgs.gnugrep core];
      text = ''
        name=$1 src=$2 dest=$3 keep=$4 budget=$5
        shift 5
        state="''${XDG_STATE_HOME:-$HOME/.local/state}/sharepoint"
        log="$state/logs/backup-$name.jsonl"
        combined="$state/logs/backup-$name.combined"
        stamp=$(date +%Y-%m-%dT%H%M)
        journal="$dest/journal/$stamp.txt"
        mkdir -p "$state/logs" "$dest/current" "$dest/versions" "$dest/journal"
        started=$(date +%s)
        sharepoint-core record-start backup "$name" --source "$src" --dir "$dest" \
          --budget "$budget" --keep-days "$keep" || true
        ended=0 child="" why=()
        finish() {
          [ "$ended" = 0 ] || return 0
          ended=1
          # Only what changed: added, changed (*) and deleted lines.
          if [ -s "$combined" ]; then
            grep -E '^[-+*] ' "$combined" >>"$journal" || true
          fi
          rm -f -- "$combined"
          local j=()
          if [ -s "$journal" ]; then j=(--journal "$journal"); fi
          sharepoint-core record-end backup "$name" --log "$log" --exit "$1" --started "$started" \
            "''${j[@]}" "''${why[@]}" || true
        }
        # shellcheck disable=SC2329 # called from the traps below
        stop() {
          if [ -n "$child" ]; then
            kill -TERM "$child" 2>/dev/null || true
            wait "$child" 2>/dev/null || true
          fi
          finish "$1"
          exit "$1"
        }
        trap 'finish "$?"' EXIT
        trap 'stop 143' TERM
        trap 'stop 130' INT
        : >"$log"
        rm -f -- "$combined"
        logargs=(--log-level NOTICE --use-json-log --log-file "$log")
        upstream=0
        if [ "$budget" != none ]; then
          upstream=$(rclone size --json "$src" "''${logargs[@]}" | jq .bytes)
        fi
        rc=0
        plan=$(sharepoint-core budget-plan "$name" --upstream-bytes "$upstream" --dir "$dest" \
          --budget "$budget" --keep-days "$keep" 2>"$state/logs/backup-$name.budget") || rc=$?
        cat "$state/logs/backup-$name.budget" >&2
        if [ "$rc" = 3 ]; then
          why=(--error-class budget --error "$(<"$state/logs/backup-$name.budget")")
          exit 3
        elif [ "$rc" != 0 ]; then
          exit "$rc"
        fi
        if [ -n "$plan" ]; then echo "Pruned versions: $plan"; fi
        # In the background, so a TERM reaches the trap while rclone runs.
        rclone sync "$src" "$dest/current" --backup-dir "$dest/versions/$stamp" \
          --ignore-size --ignore-checksum --transfers 4 "''${logargs[@]}" \
          --stats-log-level NOTICE --stats 24h --combined "$combined" "$@" &
        child=$!
        wait "$child" || rc=$?
        child=""
        # The journal gets the errors; the full log stays in $log.
        jq -r 'select(.level == "error") | .msg' "$log" 2>/dev/null | tail -20 >&2 || true
        finish "$rc"
        exit "$rc"
      '';
    };
in {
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

    coreEnv = {
      SHAREPOINT_MOUNT_DIR = "${home}/${cfg.mountDir}";
      SHAREPOINT_SYNC_DIR = "${home}/${cfg.syncDir}";
      SHAREPOINT_BACKUP_DIR = cfg.backupDir;
      SHAREPOINT_NIX_MOUNTS = lib.concatStringsSep " " mountRemotes;
      SHAREPOINT_NIX_SYNCS = lib.concatStringsSep " " (lib.attrNames cfg.syncs);
      # One folder per site (sp_projects.py); "" keeps the <mountDir>/<remote> layout.
      SHAREPOINT_PROJECTS_DIR =
        if cfg.projectsDir == null
        then ""
        else "${home}/${cfg.projectsDir}";
      SHAREPOINT_DRAFTS_DIR = "${home}/${cfg.draftsDir}";
      # The sign-in's own remote: checked, but not a library (readers skip it).
      SHAREPOINT_ACCOUNT_REMOTE = cfg.auth.accountRemote;
      # The separate read-write sign-in, used only to send (sp_write, send).
      SHAREPOINT_WRITE_REMOTE = cfg.auth.writeRemote;
      # Folders agents may write in, from the host config (can't be denied by hand).
      SHAREPOINT_NIX_WRITABLE = lib.concatStringsSep "\n" cfg.writable;
      # waybar custom/sharepoint refresh: pkill -RTMIN+14 waybar after each status.json write.
      SHAREPOINT_BAR_SIGNAL = "14";
      SHAREPOINT_PAUSE_ON_METERED =
        if cfg.pauseOnMetered
        then "1"
        else "0";
    };
    core = mkCore pkgs coreEnv [self.packages.${pkgs.stdenv.hostPlatform.system}.agent-net pkgs.zstd pkgs.gnutar pkgs.awscli2];
    syncRun = mkSyncRun pkgs core cfg.syncDir;

    # Exit 0 when the remote exists in rclone.conf: an ExecCondition, so a
    # remote not set up yet leaves its units skipped instead of failed.
    hasRemote = pkgs.writeShellScript "sharepoint-has-remote" ''
      ${rclone} listremotes 2>/dev/null | ${lib.getExe' pkgs.gnugrep "grep"} -qxF "$1:"
    '';

    # ExecCondition of copies: skip (exit 1) while `sharepoint-core paused`
    # says to pause; anything else from it (a crash) lets the copy run.
    proceed = pkgs.writeShellScript "sharepoint-proceed" ''
      if ${lib.getExe core} paused --copy "$1"; then
        echo "SharePoint copies paused (metered link, or ~/.local/state/sharepoint/paused)."
        exit 1
      fi
      exit 0
    '';

    # Every run, check and mount ends by refreshing the notifications (the
    # path unit on status.json covers the rest). --no-block: the waiters
    # notify-scan leaves behind must live in sharepoint-notify's cgroup.
    notifyAfter = "-${lib.getExe' pkgs.systemd "systemctl"} --user start --no-block sharepoint-notify.service";

    # One mount, for both the Nix-declared units and the sharepoint-mount@
    # template. `start` asks the core where the library goes (its project
    # folder, else <mountDir>/<remote>; `--prepare` makes it, links the old
    # path to it and records it in $XDG_RUNTIME_DIR/sharepoint/mount-<remote>),
    # then execs rclone: it stays the main PID for Type=notify. `stop`
    # unmounts what `start` recorded, else both possible places.
    mountRun = pkgs.writeShellApplication {
      name = "sharepoint-mount-run";
      runtimeInputs = [pkgs.rclone pkgs.coreutils core];
      text = ''
        mode=''${1:-} remote=''${2:-}
        [ -n "$remote" ] || { echo "usage: sharepoint-mount-run start <remote> <size> <age> [extra...] | stop <remote>" >&2; exit 2; }
        rt="''${XDG_RUNTIME_DIR:-/run/user/$(id -u)}/sharepoint/mount-$remote"
        case "$mode" in
          start)
            size=$3 age=$4
            shift 4
            dir=$(sharepoint-core mount-dir --prepare "$remote")
            exec rclone mount "$remote:" "$dir" --read-only --vfs-cache-mode full \
              --vfs-cache-max-size "$size" --vfs-cache-max-age "$age" --dir-cache-time 15m \
              --poll-interval 1m --cache-dir "''${XDG_CACHE_HOME:-$HOME/.cache}/rclone-sharepoint" \
              --log-level NOTICE "$@"
            ;;
          stop)
            if [ -s "$rt" ]; then
              /run/wrappers/bin/fusermount3 -uz "$(<"$rt")" 2>/dev/null || true
              rm -f -- "$rt"
            else
              /run/wrappers/bin/fusermount3 -uz "$(sharepoint-core mount-dir "$remote")" 2>/dev/null || true
              /run/wrappers/bin/fusermount3 -uz "$HOME/${cfg.mountDir}/$remote" 2>/dev/null || true
            fi
            ;;
          *) echo "unknown mode '$mode'" >&2; exit 2 ;;
        esac
      '';
    };

    check = pkgs.writeShellApplication {
      name = "sharepoint-check";
      runtimeInputs = [pkgs.rclone pkgs.coreutils pkgs.gnugrep pkgs.jq core];
      text = ''
        state="''${XDG_STATE_HOME:-$HOME/.local/state}/sharepoint"
        mkdir -p "$state"
        # The legacy `status` lines, and each remote in status.json.
        record() { sharepoint-core record-remote "$@" || true; }
        out="$state/status.tmp"
        : >"$out"
        failed=0
        configured=$(rclone listremotes 2>/dev/null || true)
        declared=(${lib.escapeShellArgs allRemotes})
        mapfile -t remotes < <({
          printf '%s\n' "''${declared[@]}"
          rclone config dump 2>/dev/null | jq -r 'to_entries[] | select((.value.description // "") | startswith("sharepoint-nix")) | .key'
        } | grep . | sort -u)
        for r in "''${remotes[@]}"; do
          if ! grep -qxF "$r:" <<<"$configured"; then
            echo "unset $r: not connected; run: sharepoint add $r" >>"$out"
            record "$r" unset --error "not connected; run: sharepoint add $r"
            continue
          fi
          if err=$(timeout 90 rclone lsf --max-depth 1 "$r:" 2>&1 >/dev/null); then
            echo "ok $r $(date -Is)" >>"$out"
            record "$r" ok
          else
            failed=1
            # The core's classifier, so the check and the runs agree (being
            # offline mentions "token" too).
            if [ "$(sharepoint-core classify-text <<<"$err" || true)" = signin ]; then
              echo "login $r: sign-in expired; run: sharepoint login" >>"$out"
              record "$r" signin --error "sign-in expired; run: sharepoint login"
            else
              echo "error $r: $(tail -1 <<<"$err")" >>"$out"
              record "$r" error --error "$(tail -1 <<<"$err")"
            fi
          fi
        done
        mv "$out" "$state/status"
        cat "$state/status"
        # Project folders: offline/ links and AGENTS.md (hourly, with the check).
        sharepoint-core project-sync || true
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
    # Only `login` ever starts a sign-in; everything else exits 3 ("run
    # sharepoint login") without a valid one. For the launcher: `sites
    # --json` and `libraries <site> --json` list [{id, name, web_url}], and
    # `add <remote> <site> <library>` runs without a prompt.
    # `add` records the site, library and the library's web address in
    # ~/.local/state/sharepoint/remotes.json (for `sharepoint where`).
    login = pkgs.writeShellApplication {
      name = "sharepoint-login";
      runtimeInputs = [pkgs.rclone pkgs.jq pkgs.curl pkgs.coreutils pkgs.gnugrep pkgs.gnused pkgs.gawk pkgs.util-linux pkgs.fzf core];
      text = ''
        account=${lib.escapeShellArg cfg.auth.accountRemote}
        scopes=${lib.escapeShellArg cfg.auth.scopes}
        write_remote=${lib.escapeShellArg cfg.auth.writeRemote}
        write_scopes=${lib.escapeShellArg cfg.auth.writeScopes}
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

        # The second, read-write sign-in (9A): its own remote, never handed the
        # read token (its description isn't sharepoint-nix*), used only by
        # `sharepoint send`, `undo` and `doctor`'s probe.
        signin_write() {
          echo "A second sign-in, for sending agents' changes back to SharePoint."
          echo "It asks Microsoft for full access to your files (read and write);"
          echo "sharepoint uses it only to send a working copy to a folder you allowed"
          echo "(sharepoint allow-write). Mounts, copies and backups keep the read-only one."
          echo "Over SSH: reconnect with 'ssh -L 53682:localhost:53682 <host>' and open"
          echo "the http://127.0.0.1:53682/auth?... link it prints on your machine."
          if has "$write_remote"; then
            rclone config update "$write_remote" access_scopes="$write_scopes" config_refresh_token=true
          else
            # The account's app (client id/secret), as `add` does.
            extra=()
            for k in client_id client_secret; do
              v=$(conf "$account" "$k")
              [ -z "$v" ] || extra+=("$k=$v")
            done
            if [ "''${#extra[@]}" -eq 0 ] && [ "''${#auth[@]}" -gt 0 ]; then
              read -rsp "Client secret of the app registration (kept obscured in rclone.conf): " secret
              echo
              extra=("''${auth[@]}" client_secret="$secret")
              rclone config create "$write_remote" onedrive access_scopes="$write_scopes" \
                description=sharepoint-write "''${extra[@]}"
            else
              # Copied values are already obscured.
              rclone config create "$write_remote" onedrive access_scopes="$write_scopes" \
                description=sharepoint-write "''${extra[@]}" --no-obscure
            fi
          fi
          echo "Signed in for writing ($write_remote)."
        }

        # A current access token: listing the account refreshes it if needed.
        # Never signs in (only `login` does): exit 3 without a valid sign-in.
        token() {
          if ! has "$account" || ! rclone lsf --max-depth 1 "$account:" >/dev/null 2>&1; then
            echo "Not signed in: run \`sharepoint login\`" >&2
            exit 3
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
        sites_json() {
          graph "/sites?search=*&\$select=id,displayName,webUrl" | jq -s -f ${./sharepoint/graph-sites.jq}
        }

        resolve_site() { # a site id, or its https://<tenant>.sharepoint.com/sites/<site> URL -> id
          local host spath
          if [[ $1 == http* ]]; then
            host=$(sed -E 's#^https?://([^/]+).*#\1#' <<<"$1")
            spath=$(sed -nE 's#^https?://[^/]+(/(sites|teams)/[^/?]+).*#\1#p' <<<"$1")
            [ -n "$spath" ] || { echo "Expected https://<tenant>.sharepoint.com/sites/<site>; got $1" >&2; return 2; }
            curl -fsS -H "Authorization: Bearer $TOKEN" "https://graph.microsoft.com/v1.0/sites/$host:$spath?\$select=id" | jq -r .id
          else
            echo "$1"
          fi
        }

        drives_of() { # site (id, URL or onedrive) -> its drives, one JSON object per line
          local sid
          if [ "$1" = onedrive ]; then
            curl -fsS -H "Authorization: Bearer $TOKEN" "https://graph.microsoft.com/v1.0/me/drive?\$select=id,name,webUrl" | jq -c .
          else
            sid=$(resolve_site "$1")
            graph "/sites/$sid/drives?\$select=id,name,webUrl"
          fi
        }

        remember() { # remote site library web_url drive_id site_id site_url -> remotes.json (atomic, locked)
          sharepoint-core remember "$1" --site "$2" --library "$3" --web-url "$4" \
            --drive-id "$5" --site-id "$6" --site-url "$7"
        }

        add() {
          remote=''${1:-} site=''${2:-} library=''${3:-} siteid="" siteurl=""
          TOKEN=$(token)
          if [ -z "$site" ]; then
            site=$( { printf 'Your OneDrive\tonedrive\n'; sites | awk -F'\t' '{printf "%s  (%s)\t%s\n", $1, $2, $3}'; } |
              pick "Site") || true
            [ -n "$site" ] || { echo "No site picked." >&2; exit 1; }
          fi
          if [ "$site" = onedrive ]; then
            drive=$(drives_of onedrive)
            id=$(jq -r .id <<<"$drive"); type=business; sname=onedrive; library=OneDrive
            sdisplay="Your OneDrive"
            weburl=$(jq -r '.webUrl // empty' <<<"$drive")
          else
            site=$(resolve_site "$site")
            siteid=$site
            sinfo=$(curl -fsS -H "Authorization: Bearer $TOKEN" "https://graph.microsoft.com/v1.0/sites/$site?\$select=displayName,webUrl")
            sname=$(jq -r .displayName <<<"$sinfo")
            siteurl=$(jq -r '.webUrl // empty' <<<"$sinfo")
            sdisplay=$sname
            drives=$(drives_of "$site")
            if [ -z "$library" ]; then
              if [ "$(grep -c . <<<"$drives")" -eq 1 ]; then
                library=$(jq -r .name <<<"$drives")
              else
                library=$(jq -r '[.name, .name] | @tsv' <<<"$drives" | pick "Library in $sname") || true
              fi
            fi
            id=$(jq -r --arg n "$library" 'select(.name == $n) | .id' <<<"$drives")
            [ -n "$id" ] || { echo "No library '$library' in $sname." >&2; exit 1; }
            weburl=$(jq -r --arg n "$library" 'select(.name == $n) | .webUrl // empty' <<<"$drives" | head -1)
            type=documentLibrary
          fi
          # The same library again, under whatever name it was connected
          # (e.g. before remotes.json existed): refresh what remotes.json
          # knows of it. Not the sign-ins' own remotes.
          existing=$(rclone config dump | jq -r --arg id "$id" --arg a "$account" --arg w "$write_remote" \
            '[to_entries[] | select(.key != $a and .key != $w and (.value.drive_id // "") == $id) | .key][0] // empty')
          if [ -n "$existing" ]; then
            remember "$existing" "$sdisplay" "$library" "$weburl" "$id" "$siteid" "$siteurl"
            echo "$existing → $sname / $library (connected already; details refreshed)"
            return 0
          fi
          if [ -z "$remote" ]; then
            remote=$(slug "$sname")
            # A name without Latin letters (an Arabic site): the site's address.
            [ -n "$remote" ] || remote=$(slug "''${siteurl##*/}")
            [ -n "$remote" ] || remote=site
            case "$library" in Documents | "Shared Documents" | OneDrive) ;; *) remote="$remote-$(slug "$library")" ;; esac
            if [ -t 0 ]; then read -rei "$remote" -p "Name for it: " remote; fi
          fi
          if has "$remote" || [ "$remote" = "$account" ] || [ "$remote" = "$write_remote" ]; then
            echo "'$remote' exists already." >&2
            exit 1
          fi
          extra=()
          for k in client_id client_secret; do
            v=$(conf "$account" "$k")
            [ -z "$v" ] || extra+=("$k=$v")
          done
          rclone config create "$remote" onedrive token="$(conf "$account" token)" \
            drive_id="$id" drive_type="$type" access_scopes="$scopes" description="$marker" \
            "''${extra[@]}" config_refresh_token=false --non-interactive --no-obscure >/dev/null
          remember "$remote" "$sdisplay" "$library" "$weburl" "$id" "$siteid" "$siteurl"
          echo "$remote → $sname / $library"
          rclone lsf --max-depth 1 "$remote:" | head -10 | sed 's/^/  /'
          echo
          echo "Mount it, or copy a folder of it, in the host config, then deploy:"
          echo "  preferences.sharepoint.libraries.$remote = {};"
          echo "  preferences.sharepoint.syncs.<name> = {remote = \"$remote\"; path = \"<folder>\";};"
        }

        usage() { echo "usage: sharepoint-login login [--write] | add [remote] [site] [library] | sites [--json] | libraries <site> [--json]" >&2; exit 2; }
        case "''${1:-}" in
          login)
            case "''${2:-}" in
              "") signin ;;
              --write) signin_write ;;
              *) usage ;;
            esac
            ;;
          add) shift; add "$@" ;;
          sites)
            if [ "''${2:-}" = --json ]; then
              TOKEN=$(token)
              sites_json
            else
              TOKEN=$(token)
              sites | cut -f1,2 | column -t -s "$(printf '\t')"
            fi
            ;;
          libraries)
            [ $# -ge 2 ] || usage
            if [ "''${3:-}" = --json ]; then
              TOKEN=$(token)
              drives_of "$2" | jq -s -f ${./sharepoint/graph-drives.jq}
            else
              TOKEN=$(token)
              drives_of "$2" | jq -r '[.name, .webUrl] | @tsv' | column -t -s "$(printf '\t')"
            fi
            ;;
          *) usage ;;
        esac
      '';
    };

    backupRun = mkBackupRun pkgs core;

    # File-name index for the launcher's search: one `rclone lsf -R` listing
    # per signed-in remote (status.json, at run time, so ad hoc libraries
    # count too) in ~/.cache/sharepoint/index/<remote>.txt, replaced whole.
    # Skipped while copies are paused (metered link): listing a big library
    # is many Graph calls.
    index = pkgs.writeShellApplication {
      name = "sharepoint-index";
      runtimeInputs = [pkgs.rclone pkgs.coreutils pkgs.jq core];
      text = ''
        state="''${XDG_STATE_HOME:-$HOME/.local/state}/sharepoint"
        idx="''${XDG_CACHE_HOME:-$HOME/.cache}/sharepoint/index"
        mkdir -p "$idx"
        if sharepoint-core paused; then
          echo "SharePoint copies paused; index left as it is."
          exit 0
        fi
        # Not the account remote: it is the sign-in (a whole personal OneDrive), not a library.
        acct=${lib.escapeShellArg cfg.auth.accountRemote}
        rm -f -- "$idx/$acct.txt"
        mapfile -t remotes < <(jq -r --arg acct "$acct" \
          '.remotes // {} | to_entries[] | select(.value.state == "ok" and .key != $acct) | .key' "$state/status.json" 2>/dev/null || true)
        failed=0
        for r in "''${remotes[@]}"; do
          if rclone lsf -R --files-only "$r:" >"$idx/.$r.tmp"; then
            mv "$idx/.$r.tmp" "$idx/$r.txt"
            echo "$r: $(wc -l <"$idx/$r.txt") files"
          else
            rm -f "$idx/.$r.tmp"
            echo "$r: listing failed; the previous index stays" >&2
            failed=1
          fi
        done
        exit "$failed"
      '';
    };

    cli = pkgs.writeShellApplication {
      name = "sharepoint";
      runtimeInputs = [pkgs.rclone pkgs.systemd pkgs.coreutils pkgs.gnugrep pkgs.gnused pkgs.gawk pkgs.jq check login core];
      text = ''
        ${lib.concatStrings (lib.mapAttrsToList (k: v: "export ${k}=${lib.escapeShellArg v}\n") coreEnv)}
        # This CLI, for the core's `open --connect` (add, then mount).
        SHAREPOINT_CLI=$(realpath -e -- "$0" 2>/dev/null || echo sharepoint)
        export SHAREPOINT_CLI
        state="''${XDG_STATE_HOME:-$HOME/.local/state}/sharepoint"
        adhoc="$state/adhoc"
        units="''${XDG_CONFIG_HOME:-$HOME/.config}/systemd/user"
        nix_mounts=(${lib.escapeShellArgs mountRemotes})
        nix_syncs=(${lib.escapeShellArgs (lib.attrNames cfg.syncs)})
        nix_backups=(${lib.escapeShellArgs (lib.attrNames cfg.backups)})
        usage() {
          cat <<'EOF'
        sharepoint: SharePoint libraries as mounts, synced copies and backups

          status [--json]                 everything at a glance (default); --json:
                                          status.json plus live mounts
          where <path> [--offline]        the SharePoint source and web link of a file
                                          in a copy, mount or drafts folder, whether
                                          agents may write it, who changed it last
                                          (JSON; --offline: no SharePoint call)
          fresh <copy> --within <age>     exit 0 when the copy's last good run is
                                          within <age> (90s, 15m, 2h, 3d), 1 if not
          ls                              mounts and copies, nix or ad hoc
          login                           sign in (or again, when it expired): every
                                          library picks up the new sign-in
          login --write                   the second sign-in, read-write, used only
                                          to send agents' changes to allowed folders
          allow-write <path|remote:path>  let agents write in this folder (you only:
                                          from a terminal or the launcher)
          deny-write <path|remote:path>   stop agents writing there
          writable [--json]               folders agents may write in
          writable --check <remote:path|path> [--dir] [--json]
                                          may agents write there, through what entry
          writable --signed-in            exit 0 when the write sign-in exists, else 6
          edit <file> [--refresh] [--json]
                                          a working copy of a SharePoint file in an
                                          allowed folder, in the drafts folder
                                          (--refresh: SharePoint's version again,
                                          yours kept as <name>.mine)
          send <working copy> -m <note> [--as-copy] [--no-wait]
                                          send it back; exit 3 (nothing sent) when
                                          SharePoint's file changed meanwhile or the
                                          name is taken, 4 not allowed there, 5 open
                                          in Word, 6 no write sign-in
          drafts [--json]                 working copies and their state
          discard <working copy>          move a working copy aside and forget it
          sent [--json] [--since 7d]      what agents sent, newest first, and what
                                          waits for Word to close (--json: queued
                                          ones as {"waiting": true, ...})
          undo <id>                       put back the version an agent's send
                                          replaced (exit 3 when it changed since)
          doctor [--share-link <url>] [--probe-folder <path|remote:path>] [--word] [--json]
                                          probe the tenant once, after a deploy: sign-ins,
                                          whether sharing links resolve, whether If-Match
                                          is honoured (a probe file is created in an
                                          allowed folder and deleted), and --word, a save
                                          while the file is open in Word for the web
                                          (needs a terminal); results in doctor.json
          snapshot <dest> [--auth user|app] [--plan] [--only <site>] [--force-space]
                   [--allow-not-mount] [--foreground]
                                          copy every site onto a drive, resumable, as the
                                          unit sharepoint-snapshot (--plan: sizes and free
                                          space only; exit 3 when it won't fit, 5 when
                                          already running, 6 sign-in missing)
          snapshot-status <dest> [--json] counts per status, bytes, current row, last
                                          failures, whether the unit runs
          snapshot-fetch <dest> --bucket <b> [--max-transfer <20G>] [--restart]
                         [--allow-not-mount]
                                          fetch a snapshot job's parts from S3, whole parts
                                          within the budget (exit 7: run again later);
                                          a new job in the bucket needs --restart
          snapshot-unpack <dest> [--allow-not-mount]
                                          unpack the fetched parts into the snapshot layout
          snapshot-app-setup              store the app-only credentials (asks for the
                                          secret on a terminal) and test them
          add [remote] [site] [library]   pick a site, then a library, and connect it
          open <link|path|name> [--print|--json] [--connect]
                                          the local file of a pasted SharePoint link
                                          (mount, or an offline copy first); exit 3
                                          when its library isn't connected (--connect
                                          connects and mounts it), 4 no access
          search <text> [--json] [--limit <n>]
                                          find files by name across SharePoint,
                                          connected libraries first
          sites [--json]                  the SharePoint sites you can reach
          libraries <site> [--json]       a site's libraries (site id, URL or onedrive)
          mount <remote>                  mount a library now (ad hoc, kept until unmount)
          projects [--json]               project folders (one per site) and their libraries
          add-project <site link> [--library <name>]... [--all]
                                          connect a site's libraries (all but the
                                          system ones; --all: those too), mount them;
                                          the last line is "project <folder>"
          project-plan <site link> [--site-name <name>] [--json]
                                          the folder add-project would use (creates nothing)
          migrate-projects [--dry-run]    move every library into its project folder
                                          (the old paths become links), then remount
          unmount <remote>                stop an ad hoc mount
          copy <name> <remote>:<path> [--every <OnCalendar>] [--max-delete <n|none>]
                                          keep a synced copy in ~/${cfg.syncDir}/<name>
                                          (ad hoc, hourly by default, kept until uncopy)
          uncopy <name>                   stop an ad hoc copy (its files stay)
          sync [name]                     run a copy now (all without a name)
          backup [name]                   run a backup now (all without a name)
          changes --since <age> [--backup <name>] [--json]
                                          what backups saw added (+), changed (*)
                                          or deleted (-) upstream, e.g. --since 7d
          versions <backup> [text]        kept old versions of files (JSON), whose
                                          path contains <text> (any case)
          restore <backup> <path> [--version <stamp>]
                                          copy a file (current, or a kept version)
                                          to ~/Restored/<backup>/, never overwriting
          check                           test every library's sign-in now
          restart                         restart mounts after a config change

        Nix-declared mounts, syncs and backups (preferences.sharepoint) change
        through the host config and a deploy.
        EOF
        }
        valid() { [[ $1 =~ ^[a-z0-9][a-z0-9_-]*$ ]] || { echo "Use lowercase letters, digits, - and _ in '$1'." >&2; exit 2; }; }
        in_list() {
          local x=$1 y
          shift
          for y in "$@"; do [ "$x" = "$y" ] && return 0; done
          return 1
        }
        # Template instances are wired in by hand (want, below): home-manager
        # owns the templates, and an [Install] there makes it start the
        # bare template on every switch.
        adhoc_mounts() {
          local f
          for f in "$units"/default.target.wants/sharepoint-mount@*.service; do
            [ -e "$f" ] || [ -L "$f" ] || continue
            f=''${f##*/sharepoint-mount@}
            echo "''${f%.service}"
          done
        }
        adhoc_copies() {
          local f
          for f in "$adhoc"/copy-*.env; do
            [ -e "$f" ] || continue
            f=''${f##*/copy-}
            echo "''${f%.env}"
          done
        }
        has_remote() { rclone listremotes | grep -qxF "$1:"; }
        # The sign-ins' own remotes are not libraries: the read one is a whole
        # personal OneDrive, and the write one must never be mounted or copied.
        not_signin() {
          if [ "$1" = "$SHAREPOINT_WRITE_REMOTE" ]; then
            echo "'$1' is the write sign-in (sharepoint login --write), not a library: it is never mounted or copied." >&2
            exit 2
          fi
          if [ "$1" = "$SHAREPOINT_ACCOUNT_REMOTE" ]; then
            echo "'$1' is the sign-in's own remote, not a library. Connect a library: sharepoint add" >&2
            exit 2
          fi
        }
        # The relative link `systemctl enable` would make, to the template
        # home-manager keeps current. Not `systemctl add-wants`: it copies
        # the target and pins the instance to today's store path.
        want() {
          local template=''${2%%@*}@.''${2##*.}
          mkdir -p "$units/$1.wants"
          ln -sfn "../$template" "$units/$1.wants/$2"
          systemctl --user daemon-reload
        }
        drop_timer_override() {
          rm -f "$units/sharepoint-copy@$1.timer.d/every.conf"
          rmdir "$units/sharepoint-copy@$1.timer.d" 2>/dev/null || true
        }
        start_units() {
          systemctl --user daemon-reload
          for m in "''${nix_mounts[@]}"; do systemctl --user restart "sharepoint-mount-$m.service" || true; done
          while read -r m; do
            [ -z "$m" ] || systemctl --user restart "sharepoint-mount@$m.service" || true
          done < <(adhoc_mounts)
          systemctl --user start --no-block sharepoint-check.service || true
        }
        last() { cat "$state/synced-$1" 2>/dev/null || echo never; }
        list() {
          echo "Mounts (~/${cfg.mountDir}):"
          for m in "''${nix_mounts[@]}"; do
            printf '  %-28s nix     %s\n' "$m" "$(systemctl --user is-active "sharepoint-mount-$m.service" || true)"
          done
          while read -r m; do
            [ -z "$m" ] || printf '  %-28s ad hoc  %s\n' "$m" "$(systemctl --user is-active "sharepoint-mount@$m.service" || true)"
          done < <(adhoc_mounts)
          echo "Copies (~/${cfg.syncDir}):"
          for s in "''${nix_syncs[@]}"; do
            printf '  %-28s nix     last %s\n' "$s" "$(last "$s")"
          done
          while read -r s; do
            [ -n "$s" ] || continue
            src=$(sed -nE 's/^SRC="(.*)"$/\1/p' "$adhoc/copy-$s.env" | sed -E 's/\\(["\\])/\1/g')
            printf '  %-28s ad hoc  last %s  (%s)\n' "$s" "$(last "$s")" "$src"
          done < <(adhoc_copies)
          if [ "''${#nix_backups[@]}" -gt 0 ]; then
            echo "Backups (${cfg.backupDir}):"
            for b in "''${nix_backups[@]}"; do
              echo "  $b"
              sed 's/^/    /' "$state/backup-$b.error" 2>/dev/null || true
              sed 's/^/    /' "$state/backup-$b" 2>/dev/null || echo "    never"
            done
          fi
        }
        run_copy() {
          if in_list "$1" "''${nix_syncs[@]}"; then
            systemctl --user start --no-block "sharepoint-sync-$1.service"
          elif [ -f "$adhoc/copy-$1.env" ]; then
            systemctl --user start --no-block "sharepoint-copy@$1.service"
          else
            echo "No copy '$1'." >&2
            return 1
          fi
          echo "Copying $1 in the background (sharepoint ls shows when it finished)."
        }
        case "''${1:-status}" in
          status)
            if [ "''${2:-}" = --json ]; then exec sharepoint-core status --json; fi
            list
            echo
            echo "Sign-in check:"
            sed 's/^/  /' "$state/status" 2>/dev/null || echo "  (none yet: sharepoint check)"
            ;;
          ls) list ;;
          check) sharepoint-check ;;
          login | reconnect)
            if [ "''${2:-}" = --write ]; then
              exec sharepoint-login login --write
            fi
            [ $# -le 1 ] || { usage; exit 2; }
            sharepoint-login login
            start_units
            ;;
          add | setup)
            shift
            # Not `| tee /dev/stderr`: under the launcher stderr can't be
            # reopened, and pipefail turned that into a failed connect.
            out=$(sharepoint-login add "$@")
            printf '%s\n' "$out"
            remote=$(sed -nE '1s/^([^ ]+) → .*/\1/p' <<<"$out")
            if [ -n "$remote" ] && [ -t 0 ]; then
              read -rp "Mount $remote now (ad hoc)? [Y/n] " yn
              case "$yn" in n* | N*) ;; *) exec "$0" mount "$remote" ;; esac
            fi
            ;;
          sites) shift; sharepoint-login sites "$@" ;;
          libraries) shift; sharepoint-login libraries "$@" ;;
          where)
            shift
            [ $# -ge 1 ] || { usage; exit 2; }
            exec sharepoint-core where "$@"
            ;;
          allow-write | deny-write | writable)
            # The core refuses allow/deny without a terminal or
            # SHAREPOINT_FROM_LAUNCHER=1, and refreshes AGENTS.md after a change.
            exec sharepoint-core "$@"
            ;;
          edit | send | drafts | discard | sent | undo)
            # Working copies (sp_drafts.py): allow-list checked in the core.
            exec sharepoint-core "$@"
            ;;
          open | search | doctor | snapshot | snapshot-status | snapshot-fetch | snapshot-unpack | snapshot-app-setup)
            verb=$1
            shift
            exec sharepoint-core "$verb" "$@"
            ;;
          fresh)
            if [ $# -ne 4 ] || [ "$3" != --within ]; then usage; exit 2; fi
            exec sharepoint-core fresh "$2" --within "$4"
            ;;
          mount)
            [ $# -eq 2 ] || { usage; exit 2; }
            valid "$2"
            not_signin "$2"
            if in_list "$2" "''${nix_mounts[@]}"; then echo "$2 is mounted by the host config already." >&2; exit 1; fi
            has_remote "$2" || { echo "No library '$2'. Connect it first: sharepoint add $2" >&2; exit 1; }
            want default.target "sharepoint-mount@$2.service"
            systemctl --user start "sharepoint-mount@$2.service"
            echo "Mounted at $(sharepoint-core mount-dir "$2")"
            ;;
          projects | project-plan)
            verb=$1
            shift
            exec sharepoint-core "$verb" "$@"
            ;;
          migrate-projects)
            shift
            sharepoint-core migrate-projects "$@"
            if [ "''${1:-}" != --dry-run ]; then start_units; fi
            ;;
          add-project)
            [ $# -ge 2 ] || { usage; exit 2; }
            link=$2
            shift 2
            libs=() all=0
            while [ $# -gt 0 ]; do
              case "$1" in
                --library) [ $# -ge 2 ] || { usage; exit 2; }; libs+=("$2"); shift 2 ;;
                --all) all=1; shift ;;
                *) usage; exit 2 ;;
              esac
            done
            # SharePoint's own libraries, not a project's files.
            system_libs=("Site Assets" "Form Templates" "Style Library" "Site Pages" "Preservation Hold Library")
            if [ "''${#libs[@]}" -eq 0 ]; then
              names=$(sharepoint-login libraries "$link" --json | jq -r '.[].name')
              while IFS= read -r n; do
                [ -n "$n" ] || continue
                if [ "$all" = 1 ] || ! in_list "$n" "''${system_libs[@]}"; then libs+=("$n"); fi
              done <<<"$names"
            fi
            [ "''${#libs[@]}" -gt 0 ] || { echo "No libraries to connect in $link." >&2; exit 1; }
            dir="" failed=0 err=$(mktemp)
            for n in "''${libs[@]}"; do
              # remember assigns the project; no name prompt (stdin closed).
              # A library that fails is reported; the others still connect.
              if ! out=$(sharepoint-login add "" "$link" "$n" </dev/null 2>"$err"); then
                printf '%s: %s\n' "$n" "$(tr '\n' ' ' <"$err" | sed 's/ *$//')" >&2
                failed=1
                continue
              fi
              cat -- "$err" >&2
              printf '%s\n' "$out"
              remote=$(sed -nE '1s/^([^ ]+) → .*/\1/p' <<<"$out")
              [ -n "$remote" ] || continue
              if [ "$remote" = "$SHAREPOINT_WRITE_REMOTE" ] || [ "$remote" = "$SHAREPOINT_ACCOUNT_REMOTE" ]; then
                echo "$n: '$remote' is a sign-in, not a library; not mounted" >&2
                failed=1
                continue
              fi
              if ! in_list "$remote" "''${nix_mounts[@]}"; then
                want default.target "sharepoint-mount@$remote.service"
                systemctl --user start "sharepoint-mount@$remote.service" || true
              fi
              dir=$(dirname -- "$(sharepoint-core mount-dir "$remote")")
            done
            rm -f -- "$err"
            sharepoint-core project-sync || true
            # Machine-readable for the launcher: only when a library was connected.
            [ -z "$dir" ] || echo "project $dir"
            exit "$failed"
            ;;
          unmount)
            [ $# -eq 2 ] || { usage; exit 2; }
            if in_list "$2" "''${nix_mounts[@]}"; then echo "$2 comes from the host config: remove it there." >&2; exit 1; fi
            systemctl --user stop "sharepoint-mount@$2.service" || true
            rm -f "$units/default.target.wants/sharepoint-mount@$2.service"
            systemctl --user daemon-reload
            ;;
          copy)
            [ $# -ge 3 ] || { usage; exit 2; }
            name=$2 src=$3 every="" maxdel=${toString cfgDefaultMaxDelete}
            shift 3
            while [ $# -gt 0 ]; do
              case "$1" in
                --every) every=$2; shift 2 ;;
                --max-delete) maxdel=$2; shift 2 ;;
                *) usage; exit 2 ;;
              esac
            done
            valid "$name"
            if in_list "$name" "''${nix_syncs[@]}"; then echo "$name is a copy in the host config already." >&2; exit 1; fi
            [[ $src == *:* ]] || { echo "Source is <remote>:<path>, e.g. alex-survey:Field Data/2026" >&2; exit 2; }
            not_signin "''${src%%:*}"
            has_remote "''${src%%:*}" || { echo "No library ''${src%%:*}. Connect it first: sharepoint add" >&2; exit 1; }
            [[ $maxdel =~ ^([0-9]+|none)$ ]] || { echo "--max-delete takes a number or none." >&2; exit 2; }
            if [ -n "$every" ]; then systemd-analyze calendar "$every" >/dev/null || exit 2; fi
            mkdir -p "$adhoc"
            esc=''${src//\\/\\\\}
            esc=''${esc//\"/\\\"}
            printf 'SRC="%s"\nMAXDELETE=%s\n' "$esc" "$maxdel" >"$adhoc/copy-$name.env"
            if [ -n "$every" ]; then
              mkdir -p "$units/sharepoint-copy@$name.timer.d"
              printf '[Timer]\nOnCalendar=\nOnCalendar=%s\n' "$every" >"$units/sharepoint-copy@$name.timer.d/every.conf"
            else
              drop_timer_override "$name"
            fi
            systemctl --user daemon-reload
            want timers.target "sharepoint-copy@$name.timer"
            systemctl --user start "sharepoint-copy@$name.timer"
            run_copy "$name"
            ;;
          uncopy)
            [ $# -eq 2 ] || { usage; exit 2; }
            name=$2
            if in_list "$name" "''${nix_syncs[@]}"; then echo "$name comes from the host config: remove it there." >&2; exit 1; fi
            [ -f "$adhoc/copy-$name.env" ] || { echo "No ad hoc copy '$name'." >&2; exit 1; }
            systemctl --user stop "sharepoint-copy@$name.timer" || true
            rm -f "$units/timers.target.wants/sharepoint-copy@$name.timer"
            rm -f "$adhoc/copy-$name.env" "$state/synced-$name"
            sharepoint-core forget copy "$name" || true
            drop_timer_override "$name"
            systemctl --user daemon-reload
            echo "Stopped $name; its files stay in ~/${cfg.syncDir}/$name (delete them yourself if unneeded)."
            ;;
          sync)
            if [ $# -ge 2 ]; then
              run_copy "$2"
            else
              for s in "''${nix_syncs[@]}"; do run_copy "$s"; done
              while read -r s; do
                [ -z "$s" ] || run_copy "$s"
              done < <(adhoc_copies)
            fi
            ;;
          backup)
            if [ $# -ge 2 ]; then
              systemctl --user start --no-block "sharepoint-backup-$2.service"
            else
              for b in "''${nix_backups[@]}"; do systemctl --user start --no-block "sharepoint-backup-$b.service"; done
            fi
            ;;
          changes | versions | restore)
            cmd=$1
            shift
            exec sharepoint-core "$cmd" "$@"
            ;;
          restart) start_units ;;
          -h | --help | help) usage ;;
          *) usage; exit 2 ;;
        esac
      '';
    };

    # coreEnv as systemd Environment= entries (quoted: values may hold spaces).
    # Newlines (SHAREPOINT_NIX_WRITABLE) as C escapes: systemd unescapes
    # quoted Environment= values, and a raw newline would end the line.
    coreEnvUnit = lib.mapAttrsToList (k: v: ''"${k}=${lib.replaceStrings ["\n"] ["\\n"] v}"'') coreEnv;

    # rclone mount through sharepoint-mount-run (where it mounts comes from
    # the core: the project folder or <mountDir>/<remote>).
    mountStart = remote: size: age: extra:
      lib.concatStringsSep " " ([(lib.getExe mountRun) "start" remote size age] ++ extra);
    mountStop = remote: "-${lib.getExe mountRun} stop ${remote}";

    mountUnit = remote: let
      lib' = cfg.libraries.${remote};
    in {
      Unit = {
        Description = "SharePoint library ${remote} (rclone mount, read-only)";
        StartLimitIntervalSec = 600;
        StartLimitBurst = 5;
      };
      Service = {
        Type = "notify";
        Environment = [fusePath] ++ coreEnvUnit;
        ExecCondition = "${hasRemote} ${remote}";
        ExecStart = mountStart remote lib'.cacheMaxSize lib'.cacheMaxAge lib'.extraArgs;
        ExecStopPost = [(mountStop remote) notifyAfter];
        Restart = "on-failure";
        RestartSec = 30;
      };
      Install.WantedBy = ["default.target"];
    };

    syncUnit = name: s: {
      Unit.Description = "SharePoint copy ${name} (${s.remote}:${s.path})";
      Service = {
        Type = "oneshot";
        Environment = coreEnvUnit;
        ExecCondition = ["${hasRemote} ${s.remote}" "${proceed} ${name}"];
        ExecStopPost = notifyAfter;
        ExecStart = lib.escapeShellArgs ([
            (lib.getExe syncRun)
            name
            "${s.remote}:${s.path}"
            (
              if s.maxDelete == null
              then "none"
              else toString s.maxDelete
            )
          ]
          ++ s.extraArgs);
        Nice = 10;
        IOSchedulingClass = "idle";
        TimeoutStartSec = "6h";
      };
    };

    backupUnit = name: b: {
      Unit.Description = "SharePoint backup ${name} (${b.remote}:${b.path})";
      Service = {
        Type = "oneshot";
        ExecCondition = "${hasRemote} ${b.remote}";
        ExecStopPost = notifyAfter;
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

    cfgDefaultMaxDelete = 200;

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
        writeRemote = lib.mkOption {
          type = lib.types.str;
          default = "sharepoint-write";
          description = ''
            rclone remote of the second, read-write sign-in (`sharepoint
            login --write`), used only to send agents' working copies to
            folders allowed for writing. Never mounted or copied.
          '';
        };
        writeScopes = lib.mkOption {
          type = lib.types.str;
          default = "Files.ReadWrite.All Sites.Read.All offline_access";
          description = "Microsoft Graph scopes of the write sign-in (rclone access_scopes).";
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
          (or in its project folder, see `projectsDir`) unless `mount =
          false` (then it only feeds `syncs`).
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
              default = cfgDefaultMaxDelete;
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

      pauseOnMetered = lib.mkOption {
        type = lib.types.bool;
        default = true;
        description = ''
          Skip scheduled copies while `agent-net` reports a metered link
          (a notification offers to copy anyway). `touch
          ~/.local/state/sharepoint/paused` pauses them regardless.
        '';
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
      projectsDir = lib.mkOption {
        type = lib.types.nullOr lib.types.str;
        default = null;
        example = "work/tfc";
        description = ''
          Projects' root, relative to home: one folder per SharePoint site
          (named after it; never one that exists already), holding its
          libraries' mounts, offline/ links to its copies, drafts/ and an
          AGENTS.md. Libraries connected before it was set move there with
          `sharepoint migrate-projects`. null: mounts stay in `mountDir`.
        '';
      };
      writable = lib.mkOption {
        type = lib.types.listOf lib.types.str;
        default = [];
        example = ["tfc-proposals:Proposals" "wri-numo:Reports/2026"];
        description = ''
          Folders agents may write in (through `sharepoint edit` and `send`),
          as "remote:path in the library" ("remote:" for the whole library).
          Added to those allowed by hand (`sharepoint allow-write`); these
          can't be denied by hand.
        '';
      };
      draftsDir = lib.mkOption {
        type = lib.types.str;
        default = "sharepoint-drafts";
        description = "Working copies of libraries without a project, relative to home.";
      };
      bookmark = lib.mkOption {
        type = lib.types.nullOr lib.types.str;
        default = "SharePoint";
        example = "TfC projects";
        description = ''
          File-manager sidebar entry (GTK bookmarks: Thunar, Nautilus) for
          the projects root (`projectsDir`), else the mount root, under this
          name; null for none. Added to the existing bookmarks file, never
          replacing it.
        '';
      };
      syncDir = lib.mkOption {
        type = lib.types.str;
        default = "data/sharepoint";
        description = "Synced copies' root, relative to home.";
      };
    };

    config = {
      environment.systemPackages = [pkgs.rclone cli check login core index];

      home-manager.users.${user} = {
        # The launcher extension (commands SharePoint, Connect SharePoint
        # Library, SharePoint Backups), where vicinae is enabled; built like
        # the wallpaper one (vicinae-wallpapers.nix) from its package-lock.
        imports = [
          # Sidebar entry: one line in ~/.config/gtk-3.0/bookmarks, replaced
          # in place (the user's other bookmarks stay; home-manager's
          # gtk.gtk3.bookmarks would own the whole file).
          ({lib, ...}: {
            home.activation.sharepointBookmark = lib.mkIf (cfg.bookmark != null) (
              lib.hm.dag.entryAfter ["writeBoundary"] ''
                sp_dir="$HOME/${
                  if cfg.projectsDir != null
                  then cfg.projectsDir
                  else cfg.mountDir
                }"
                sp_old="$HOME/${cfg.mountDir}"
                sp_file="''${XDG_CONFIG_HOME:-$HOME/.config}/gtk-3.0/bookmarks"
                run mkdir -p "$sp_dir" "$(dirname "$sp_file")"
                sp_name=${lib.escapeShellArg cfg.bookmark}
                sp_tmp="$sp_file.sharepoint.tmp"
                # Drop this entry wherever it pointed before (same name, this
                # place, or the mount root it pointed at before projects),
                # keep every other line, then add it back.
                {
                  if [ -f "$sp_file" ]; then
                    while IFS= read -r sp_line || [ -n "$sp_line" ]; do
                      case "$sp_line" in
                        "file://$sp_dir" | "file://$sp_dir "*) ;;
                        "file://$sp_old" | "file://$sp_old "*) ;;
                        *" $sp_name") [ "''${sp_line#* }" = "$sp_name" ] || echo "$sp_line" ;;
                        *) echo "$sp_line" ;;
                      esac
                    done <"$sp_file"
                  fi
                  echo "file://$sp_dir $sp_name"
                } >"$sp_tmp"
                run mv "$sp_tmp" "$sp_file"
              ''
            );
            # Right-click entries in Thunar: our SharePoint submenu merged into
            # uca.xml, every other action kept. Never fails the activation.
            home.activation.sharepointThunar = lib.mkIf config.preferences.desktop.enable (
              lib.hm.dag.entryAfter ["writeBoundary"] ''
                run ${lib.getExe core} thunar-install || echo "sharepoint: could not update Thunar's uca.xml" >&2
              ''
            );
          })
          ({config, ...}: {
            programs.vicinae.extensions = lib.mkIf config.programs.vicinae.enable [
              (config.lib.vicinae.mkExtension {
                name = "sharepoint";
                src = ./vicinae/extensions/sharepoint;
              })
            ];
          })
        ];

        systemd.user.services =
          lib.listToAttrs (map (r: lib.nameValuePair "sharepoint-mount-${r}" (mountUnit r)) mountRemotes)
          // lib.mapAttrs' (n: s: lib.nameValuePair "sharepoint-sync-${n}" (syncUnit n s)) cfg.syncs
          // lib.mapAttrs' (n: b: lib.nameValuePair "sharepoint-backup-${n}" (backupUnit n b)) cfg.backups
          // {
            # Ad hoc: `sharepoint mount <remote>` / `sharepoint copy`.
            "sharepoint-mount@" = {
              Unit = {
                Description = "SharePoint library %i (ad hoc rclone mount, read-only)";
                StartLimitIntervalSec = 600;
                StartLimitBurst = 5;
              };
              Service = {
                Type = "notify";
                Environment = [fusePath] ++ coreEnvUnit;
                ExecCondition = "${hasRemote} %i";
                ExecStart = mountStart "%i" cfg.cacheMaxSize "720h" [];
                ExecStopPost = [(mountStop "%i") notifyAfter];
                Restart = "on-failure";
                RestartSec = 30;
              };
              # No [Install]: see adhoc_mounts in the CLI.
            };
            "sharepoint-copy@" = {
              Unit.Description = "SharePoint copy %i (ad hoc)";
              Service = {
                Type = "oneshot";
                Environment = coreEnvUnit ++ ["SHAREPOINT_COPY_KIND=adhoc"];
                EnvironmentFile = "%S/sharepoint/adhoc/copy-%i.env";
                ExecCondition = "${proceed} %i";
                ExecStopPost = notifyAfter;
                ExecStart = "${lib.getExe syncRun} %i \${SRC} \${MAXDELETE}";
                Nice = 10;
                IOSchedulingClass = "idle";
                TimeoutStartSec = "6h";
              };
            };
            # One notification per problem in status.json (notify-scan).
            # KillMode=process: the per-notification waiters (notify-send
            # --wait, then the clicked action) outlive the scan.
            sharepoint-notify = {
              Unit.Description = "SharePoint notifications (one per problem)";
              Service = {
                Type = "oneshot";
                Environment = coreEnvUnit ++ ["SHAREPOINT_CLI=${lib.getExe cli}"];
                ExecStart = "${lib.getExe core} notify-scan";
                KillMode = "process";
              };
            };
            sharepoint-index = {
              Unit.Description = "SharePoint: file-name index for the launcher";
              Service = {
                Type = "oneshot";
                Environment = coreEnvUnit;
                ExecStart = lib.getExe index;
                Nice = 15;
                IOSchedulingClass = "idle";
                TimeoutStartSec = "2h";
              };
            };
            sharepoint-check = {
              Unit.Description = "SharePoint: test every remote's login";
              Service = {
                Type = "oneshot";
                Environment = coreEnvUnit;
                ExecStart = lib.getExe check;
                ExecStopPost = notifyAfter;
              };
            };
            # Agents' sends that found the file open in Word (exit 5).
            sharepoint-send-queue = {
              Unit.Description = "SharePoint: send the working copies queued behind Word";
              Service = {
                Type = "oneshot";
                Environment = coreEnvUnit;
                ExecStart = "${lib.getExe core} send-queued";
                ExecStopPost = notifyAfter;
              };
            };
          };

        # status.json replaced (a run, a check, a pause) → notify-scan.
        systemd.user.paths.sharepoint-notify = {
          Unit.Description = "SharePoint status changes → notifications";
          Path.PathChanged = "%S/sharepoint/status.json";
          Install.WantedBy = ["default.target"];
        };

        systemd.user.timers =
          lib.mapAttrs' (n: s: lib.nameValuePair "sharepoint-sync-${n}" (timer "SharePoint copy ${n}" s.interval)) cfg.syncs
          // lib.mapAttrs' (n: b: lib.nameValuePair "sharepoint-backup-${n}" (timer "SharePoint backup ${n}" b.interval)) cfg.backups
          // {
            "sharepoint-copy@" = removeAttrs (timer "SharePoint copy %i (ad hoc)" "hourly") ["Install"];
            sharepoint-index = {
              Unit.Description = "SharePoint file-name index, daily";
              Timer = {
                OnCalendar = "daily";
                Persistent = true;
                RandomizedDelaySec = "30min";
              };
              Install.WantedBy = ["timers.target"];
            };
            sharepoint-send-queue = {
              Unit.Description = "SharePoint: queued sends, hourly";
              Timer = {
                OnCalendar = "hourly";
                Persistent = true;
              };
              Install.WantedBy = ["timers.target"];
            };
            sharepoint-check = {
              Unit.Description = "SharePoint login check";
              Timer = {
                OnCalendar = "hourly";
                OnStartupSec = "10min";
                Persistent = true;
              };
              Install.WantedBy = ["timers.target"];
            };
          };
      };
    };
  };
  perSystem = {pkgs, ...}: {
    # The one-off cloud snapshot (docs/plans/2026-12-14-sharepoint-snapshot-aws-design.md):
    # an EC2 box `nix run`s it as root; it snapshots, packs to S3 and powers off.
    packages.sharepoint-snapshot-job = pkgs.writeShellApplication {
      name = "sharepoint-snapshot-job";
      runtimeInputs = [(mkCore pkgs {} [pkgs.zstd pkgs.gnutar pkgs.awscli2 pkgs.coreutils])];
      text = ''exec sharepoint-core snapshot-job "$@"'';
    };
    checks.sharepoint = pkgs.runCommand "sharepoint-check" {nativeBuildInputs = [pkgs.python3 pkgs.rclone pkgs.jq pkgs.zstd pkgs.gnutar];} ''
      cp -r ${./sharepoint} sharepoint
      export HOME=$TMPDIR
      export SHAREPOINT_SYNC_RUN=${pkgs.lib.getExe (mkSyncRun pkgs (mkCore pkgs {} []) "data/sharepoint")}
      export SHAREPOINT_BACKUP_RUN=${pkgs.lib.getExe (mkBackupRun pkgs (mkCore pkgs {} []))}
      python3 -m unittest discover -s sharepoint/tests -v
      touch $out
    '';
    # The launcher extension's helpers (ago, slug, webLink); Node strips the types.
    checks.sharepoint-launcher = pkgs.runCommand "sharepoint-launcher-check" {nativeBuildInputs = [pkgs.nodejs];} ''
      cd ${./vicinae/extensions/sharepoint}
      node --test src/lib.test.ts
      touch $out
    '';
  };
}
