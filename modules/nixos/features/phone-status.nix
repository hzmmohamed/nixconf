# phone-status: the counts the phone launcher (Moss) shows as hints, for
# data-usage's GET /routes to pass on (routes.py read_extras):
#
#   /run/phone-status/status.json  {"waiting": n, "working": n, "server_mode": bool, "verdict": "…"}
#     waiting      agent sessions waiting for the user's input, over every
#                  user's agent-status files (agent-common hooks; T3's threads
#                  run through them); counts only
#     working      agent sessions working now (Moss's one-line T3 summary)
#     server_mode  the primary user's server-mode.service is active
#     verdict      the quota verdict of `data-usage today` (on_track,
#                  over_pace, used_up, unset), run as the primary user (their
#                  settings); routes.py hands it only to the registry's phones
#
# Root timer every minute (reads /run/user/*, as idle-stop does). Counts and
# one word, no titles or projects. The file is root:data-usage 0640: the
# verdict is usage data, so other local accounts (agents) can't read it; the
# routes unit reads it through its data-usage supplementary group.
{...}: {
  flake.nixosModules.phone-status = {
    config,
    lib,
    pkgs,
    ...
  }: let
    user = config.preferences.user.name;
    export = pkgs.writeShellApplication {
      name = "phone-status-export";
      runtimeInputs = with pkgs; [coreutils findutils gnugrep jq systemd util-linux];
      text = ''
        out=/run/phone-status
        waiting=0
        working=0
        for dir in /run/user/*/agent-status; do
          [ -d "$dir" ] || continue
          # A session waiting for you stays counted however long it waits; "working" older
          # than 12 h is a crashed session (agent-status rewrites only on a state change).
          states=$(find "$dir" -maxdepth 1 -type f ! -name '*.tmp' ! -name '*.start' -exec head -n1 {} \; 2>/dev/null || true)
          fresh=$(find "$dir" -maxdepth 1 -type f ! -name '*.tmp' ! -name '*.start' -mmin -720 -exec head -n1 {} \; 2>/dev/null || true)
          n=$(grep -cx input <<<"$states" || true)
          w=$(grep -cx working <<<"$fresh" || true)
          waiting=$((waiting + ''${n:-0}))
          working=$((working + ''${w:-0}))
        done
        server=false
        if systemctl --machine=${lib.escapeShellArg user}@.host --user is-active --quiet server-mode.service 2>/dev/null; then
          server=true
        fi
        verdict=""
        if command -v data-usage >/dev/null; then
          verdict=$(runuser -u ${lib.escapeShellArg user} -- env HOME=${lib.escapeShellArg config.users.users.${user}.home} \
            data-usage today --json 2>/dev/null | jq -r '.verdict // empty' 2>/dev/null || true)
        fi
        tmp=$(mktemp "$out/.status.XXXXXX")
        jq -cn --argjson w "$waiting" --argjson k "$working" --argjson s "$server" --arg v "$verdict" \
          '{waiting: $w, working: $k, server_mode: $s} + (if $v == "" then {} else {verdict: $v} end)' >"$tmp"
        ${
          if config.users.groups ? data-usage
          then ''
            chgrp data-usage "$tmp"
            chmod 0640 "$tmp"
          ''
          else ''chmod 0600 "$tmp"''
        }
        mv -f "$tmp" "$out/status.json"
      '';
    };
  in {
    systemd.tmpfiles.rules = ["d /run/phone-status 0755 root root -"];
    systemd.services.phone-status = {
      description = "Phone status: agents waiting, server mode, quota verdict (for /routes)";
      path = ["/run/current-system/sw"]; # data-usage, when the host has it
      serviceConfig = {
        Type = "oneshot";
        ExecStart = lib.getExe export;
        TimeoutStartSec = "30s"; # a hung data-usage must not stop the timer; routes.py ignores a stale file
      };
    };
    systemd.timers.phone-status = {
      wantedBy = ["timers.target"];
      timerConfig = {
        OnBootSec = "1min";
        OnUnitActiveSec = "1min";
        AccuracySec = "10s";
      };
    };
  };
}
