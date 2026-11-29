#!/usr/bin/env bash
# A throwaway diary-brain on this machine, for Grove's sync: the dev server in
# modules/packages/diary-brain/dev/dev_brain.py (loopback only, fresh keys, a
# fake transcriber that never turns audio into text).
#
#   bash apps/phone/grove/tools/brain-dev.sh e2e
#       runs BrainE2ETest, Grove's real sync code against it (pairing, upload,
#       re-wrap, transcripts, hide, purge, revoke), with synthetic entries only.
#   bash apps/phone/grove/tools/brain-dev.sh phone
#       serves it until Ctrl-C, for a phone on the tailnet to pair with. Use
#       Grove α (the CI test build, its own entries), never the Grove holding
#       your diary: the dev key opens what is sent to it.
#   bash apps/phone/grove/tools/brain-dev.sh approve CODE | purge ENTRY_ID | status
#       the owner's commands, against the newest dev brain.
#
# Each run's keys, database and log live in apps/phone/grove/build/brain-dev/
# (throwaway: delete the directory, or `gradle clean`).
set -euo pipefail

root=$(git rev-parse --show-toplevel)
base=$root/apps/phone/grove/build/brain-dev
dev=$root/modules/packages/diary-brain/dev/dev_brain.py
mode=${1:-}

python3_env() {
  # The package's runtime dependencies, minus faster-whisper (the dev server's transcriber is fake),
  # from this flake's nixpkgs.
  nix build --no-link --print-out-paths --impure --expr \
    "(builtins.getFlake \"git+file://$root\").inputs.nixpkgs.legacyPackages.\${builtins.currentSystem}.python3.withPackages (p: with p; [cryptography sqlcipher3 numpy av])"
}

python() {
  "$(python3_env)/bin/python3" "$@"
}

start() {
  dir=$base/$(date +%Y%m%d-%H%M%S)
  mkdir -p "$base"
  python "$dev" serve --dir "$dir" --port "$1" >"$dir.log" 2>&1 &
  pid=$!
  trap 'kill "$pid" 2>/dev/null || true' EXIT
  for _ in $(seq 120); do
    [ -f "$dir/dev.json" ] && break
    kill -0 "$pid" 2>/dev/null || {
      cat "$dir.log" >&2
      exit 1
    }
    sleep 0.5
  done
  [ -f "$dir/dev.json" ] || {
    echo "dev brain did not start; see $dir.log" >&2
    exit 1
  }
  ln -sfn "$dir" "$base/latest"
  url=$(jq -r .url "$dir/dev.json")
  # The owner's commands for this dev brain, for BrainE2ETest: admin approve|purge|revoke ARG.
  admin=$dir/admin
  printf '#!/bin/sh\nexec %q %q "$@" --dir %q\n' "$(python3_env)/bin/python3" "$dev" "$dir" >"$admin"
  chmod +x "$admin"
}

case "$mode" in
  e2e)
    start 0
    echo "dev brain: $url (log: $dir.log)"
    DIARY_BRAIN_E2E_URL=$url DIARY_BRAIN_E2E_ADMIN=$admin nix run "$root#phone-app" -- test -- \
      -x :app:testDebugUnitTest -x :core:testDebugUnitTest -x :app:lintDebug -x :core:lintDebug -x :grove:lintDebug \
      :grove:testDebugUnitTest --rerun --tests nixconf.grove.sync.BrainE2ETest
    result=$root/apps/phone/grove/build/test-results/testDebugUnitTest/TEST-nixconf.grove.sync.BrainE2ETest.xml
    if grep -q '<skipped' "$result"; then
      echo "BrainE2ETest was skipped: the test JVM did not see DIARY_BRAIN_E2E_*" >&2
      exit 1
    fi
    echo "BrainE2ETest passed against $url"
    ;;
  phone)
    port=${PORT:-8765}
    https_port=${HTTPS_PORT:-8443}
    start "$port"
    host=$(tailscale status --json | jq -r '.Self.DNSName' | sed 's/\.$//')
    cat <<EOF
dev brain on $url ($(grep -m1 'brain fingerprint' "$dir.log"))
log: $dir.log

1. Publish it on the tailnet (another terminal; tailscale serve needs root):
     doas tailscale serve --bg --https=$https_port http://127.0.0.1:$port
2. On the phone, in Grove α: Settings > Sync, address
     https://$host:$https_port
3. Approve the code Grove shows:
     bash apps/phone/grove/tools/brain-dev.sh approve <CODE>
4. When done: Ctrl-C here, then
     doas tailscale serve --https=$https_port off
EOF
    wait "$pid"
    ;;
  approve | purge | status)
    [ -e "$base/latest" ] || {
      echo "no dev brain yet: run '$0 phone' first" >&2
      exit 1
    }
    python "$dev" "$mode" ${2:+"$2"} --dir "$base/latest"
    ;;
  *)
    sed -n '2,19p' "$0" | sed 's/^# \{0,1\}//'
    exit 2
    ;;
esac
