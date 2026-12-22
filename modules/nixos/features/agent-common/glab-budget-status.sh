# `glab-budget`: what the glab budget guard (glab-budget.sh) saw in the last
# 60 s on this machine. Local only: makes no API call.
cap=${GLAB_BUDGET_CAP:?}
log="${XDG_RUNTIME_DIR:-/run/user/$(id -u)}/glab-budget/calls"
now=$(date +%s)
bg=0 tty=0 refused=0
if [ -f "$log" ]; then
  while read -r t k; do
    [[ $t =~ ^[0-9]+$ ]] || continue
    ((t > now - 60)) || continue
    case "$k" in
      bg) bg=$((bg + 1)) ;;
      tty) tty=$((tty + 1)) ;;
      refused) refused=$((refused + 1)) ;;
    esac
  done <"$log"
fi
echo "last 60 s: $((bg + tty)) glab calls ($bg background, $tty terminal), $refused refused; background cap $cap/min"
