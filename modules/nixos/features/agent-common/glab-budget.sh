# glab budget guard (features/agent-common.nix, preferences.agents.glabBudget).
#
# gitlab.com allows 100 API requests per minute per user, whatever the token.
# T3 Code's server alone used ~90/min on butternut (docs/plans/
# 2026-12-22-gitlab-api-budget.md), which starved CodeBuild's runner
# registration. This wrapper counts every glab call on the machine in a
# sliding 60 s window (per user, under $XDG_RUNTIME_DIR) and refuses calls
# made without a terminal (T3 Code, agents, scripts) once the window holds
# GLAB_BUDGET_CAP calls. Calls from a terminal are counted but never refused.
#
# The refusal reads "HTTP 429 Too Many Requests" so T3 Code classifies it as
# rate-limited and backs off (30 s, doubling to 15 min) instead of retrying.
# It counts invocations, not HTTP requests (a paginated `mr list` is one), and
# sees only this machine. Any local failure (no runtime dir, lock timeout)
# lets the call through: the guard must never break glab itself.
#
# Env (set by the Nix wrapper): GLAB_BUDGET_REAL (the real glab),
# GLAB_BUDGET_CAP (background calls per 60 s). `glab-budget` prints the window.

real=${GLAB_BUDGET_REAL:?}
cap=${GLAB_BUDGET_CAP:?}
window=60

# Local-only subcommands never reach the API.
case "${1-}" in
  "" | -h | --help | help | -v | --version | version | completion | config | alias | check-update)
    exec "$real" "$@"
    ;;
esac

dir="${XDG_RUNTIME_DIR:-/run/user/$(id -u)}/glab-budget"
mkdir -p "$dir" 2>/dev/null || exec "$real" "$@"
log="$dir/calls"

kind="bg"
if [ -t 0 ] || [ -t 1 ] || [ -t 2 ]; then kind="tty"; fi

exec 9>>"$dir/lock" || exec "$real" "$@"
flock -w 5 9 || {
  exec 9>&-
  exec "$real" "$@"
}

now=$(date +%s)
cutoff=$((now - window))
kept=()
used=0
oldest=$now
if [ -f "$log" ]; then
  while read -r t k; do
    [[ $t =~ ^[0-9]+$ ]] || continue
    ((t > cutoff)) || continue
    kept+=("$t $k")
    if [ "$k" != refused ]; then
      used=$((used + 1))
      ((t < oldest)) && oldest=$t
    fi
  done <"$log"
fi

refuse=0
if [ "$kind" = bg ] && ((used >= cap)); then
  refuse=1
  kept+=("$now refused")
else
  kept+=("$now $kind")
fi
printf '%s\n' "${kept[@]}" >"$log.tmp" && mv -f "$log.tmp" "$log"
exec 9>&-

if ((refuse)); then
  retry=$((oldest + window - now))
  ((retry < 1)) && retry=1
  echo "glab: HTTP 429 Too Many Requests (local glab budget on ${HOSTNAME:-this host}: $used calls in the last ${window}s, background cap $cap; retry in ${retry}s; see \`glab-budget\`)" >&2
  exit 1
fi

exec "$real" "$@"
