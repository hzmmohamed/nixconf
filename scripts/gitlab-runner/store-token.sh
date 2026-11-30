#!/usr/bin/env bash
# Create (or reconcile) butternut's GitLab runner for RouteLab CI and store its
# authentication token with sops in secrets/<host>/gitlab-runner.yaml.
#   bash scripts/gitlab-runner/store-token.sh [--trusted] [--rotate] [--dry-run]
#
# Runs on the owner's machine (glab signed in, sops + the primary age key);
# agents may not run sops. The token goes from GitLab's API response straight
# into `sops encrypt`/`sops set` through pipes and a shell variable: never
# printed, never in argv, never in a plaintext file.
#
#   (default)  runner "butternut": project runner, not protected (merge
#              requests run on it), untagged jobs + tag `butternut`, locked
#              to the project. Key `token`.
#   --trusted  runner "butternut-trusted": protected refs only, tag
#              `butternut-trusted`, no untagged jobs. Key `trusted_token`.
#              Pair with preferences.gitlab-runner.trusted.enable.
#   --rotate   reset the token of an existing runner (otherwise an existing
#              runner whose token is already stored only gets its settings
#              reconciled). The running runner stops working until the
#              rebuild deploys the new token.
#
# features/gitlab-runner.nix consumes the file; rebuild butternut afterwards.
# Don't run it under `bash -x` or with glab's debug variables: they would echo
# the token.
set -euo pipefail

REPO=$(git -C "$(dirname "$0")" rev-parse --show-toplevel)
cd "$REPO" # sops finds .sops.yaml from here (--filename-override is relative)
PROJECT="transportforcairo/software/route-lab/routelab-monorepo"
ENC=${PROJECT//\//%2F}
HOST=${GITLAB_RUNNER_HOST:-butternut}
REL="secrets/$HOST/gitlab-runner.yaml"
FILE="$REPO/$REL"

TRUSTED=0 ROTATE=0 DRY=0
for a in "$@"; do
  case "$a" in
    --trusted) TRUSTED=1 ;;
    --rotate) ROTATE=1 ;;
    --dry-run) DRY=1 ;;
    *) echo "unknown flag $a" >&2; exit 2 ;;
  esac
done

if [ "$TRUSTED" = 1 ]; then
  NAME="$HOST-trusted" KEY=trusted_token TAGS="$HOST-trusted" UNTAGGED=false ACCESS=ref_protected
else
  NAME="$HOST" KEY=token TAGS="$HOST" UNTAGGED=true ACCESS=not_protected
fi

die() { echo "store-token: $*" >&2; exit 1; }
for t in glab jq sops git; do command -v "$t" >/dev/null || die "$t not on PATH (nix develop --impure)"; done
glab auth status --hostname gitlab.com >/dev/null 2>&1 || die "glab is not signed in"

pid=$(glab api "projects/$ENC" | jq -r .id)
[ -n "$pid" ] && [ "$pid" != null ] || die "project $PROJECT not found"
rid=$(glab api "projects/$ENC/runners?type=project_type&per_page=100" |
  jq -r --arg d "$NAME" '[.[] | select(.description == $d)][0].id // empty')

stored=0
if [ -e "$FILE" ] && sops decrypt --extract "[\"$KEY\"]" "$FILE" >/dev/null 2>&1; then stored=1; fi

settings=(-f "tag_list=$TAGS" -F "run_untagged=$UNTAGGED" -f "access_level=$ACCESS" -F locked=true -f "description=$NAME")

if [ "$DRY" = 1 ]; then
  echo "project $pid; runner \"$NAME\": ${rid:-absent}; $KEY stored: $stored"
  if [ -z "$rid" ]; then echo "would: create it (${settings[*]}) and store its token"
  elif [ "$stored" = 0 ] || [ "$ROTATE" = 1 ]; then echo "would: reconcile settings, reset its token and store it"
  else echo "would: reconcile settings only"; fi
  exit 0
fi

token=
if [ -z "$rid" ]; then
  resp=$(glab api --method POST user/runners -f runner_type=project_type -F "project_id=$pid" "${settings[@]}")
  rid=$(jq -r .id <<<"$resp")
  token=$(jq -r .token <<<"$resp")
  unset resp
  state=created
else
  glab api --method PUT "runners/$rid" "${settings[@]}" >/dev/null
  state=reconciled
  if [ "$stored" = 0 ] || [ "$ROTATE" = 1 ]; then
    token=$(glab api --method POST "runners/$rid/reset_authentication_token" | jq -r .token)
    state="reconciled, token reset"
  fi
fi

if [ -n "$token" ]; then
  case "$token" in glrt-*) ;; *) unset token; die "GitLab returned no runner token (runner $rid)" ;; esac
  mkdir -p "$(dirname "$FILE")"
  if [ -e "$FILE" ]; then
    printf '"%s"' "$token" | sops set --value-stdin "$FILE" "[\"$KEY\"]"
  else
    tmp=$(mktemp "$FILE.XXXXXX")
    if ! printf '%s: %s\n' "$KEY" "$token" |
      sops encrypt --filename-override "$REL" --input-type yaml --output-type yaml >"$tmp"; then
      rm -f "$tmp"
      unset token
      die "sops encrypt failed"
    fi
    mv "$tmp" "$FILE"
  fi
  unset token
  git -C "$REPO" add "$REL"
fi

recipients=$(grep -cE '^ *-? *recipient: age1' "$FILE" || true)
echo "runner \"$NAME\" (id $rid): $state; $REL key $KEY; age recipients=$recipients"
echo "next: commit $REL, rebuild $HOST, then check: glab api runners/$rid | jq '{status, paused}'"
