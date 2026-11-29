#!/usr/bin/env bash
# One-time: the signing keys for the phone apps' CI builds.
#
#   grove-release  signs Grove (nixconf.grove), the release CI builds from main.
#                  Android only installs an update signed with the same key, so
#                  losing it means uninstalling Grove, and its local entries, to
#                  install a new one: back it up in the vault.
#   alpha          signs Pollen α and Grove α (the per-branch test builds), so
#                  they update in place instead of needing an uninstall.
#
# Each key is written to ~/.config/phone-app/ (for local builds and the vault
# backup) and stored as two GitHub secrets on the repo. An existing key file is
# never replaced: it is uploaded again instead.
#
# usage: bash apps/phone/grove/tools/grove-signing-keys.sh
# needs: gh (logged in), nx (for openssl)
set -euo pipefail

repo=hzmmohamed/nixconf
dir=$HOME/.config/phone-app
mkdir -p "$dir"
chmod 700 "$dir"
gh auth status >/dev/null 2>&1 || {
  echo "gh is not logged in: run 'gh auth login' first" >&2
  exit 1
}

# key <keystore file> <properties file> <alias> <CN> <secret prefix>
key() {
  local jks=$dir/$1 props=$dir/$2 alias=$3 cn=$4 prefix=$5 pass tmp
  if [ -e "$jks" ] || [ -e "$props" ]; then
    [ -e "$jks" ] && [ -e "$props" ] || {
      echo "only one of $jks and $props exists: fix that by hand" >&2
      exit 1
    }
    echo "$1: already exists, uploading it again"
  else
    pass=$(head -c 24 /dev/urandom | base64 | tr -d '/+=')
    tmp=$(mktemp -d)
    nx openssl req -x509 -newkey rsa:4096 -nodes -days 36500 -subj "/CN=$cn" \
      -keyout "$tmp/key.pem" -out "$tmp/cert.pem" 2>/dev/null
    (umask 077 && nx openssl pkcs12 -export -name "$alias" \
      -inkey "$tmp/key.pem" -in "$tmp/cert.pem" -out "$jks" -passout "pass:$pass")
    rm -f "$tmp/key.pem" "$tmp/cert.pem"
    rmdir "$tmp"
    (umask 077 && printf 'storePassword=%s\nkeyAlias=%s\nkeyPassword=%s\n' \
      "$pass" "$alias" "$pass" >"$props")
    echo "$1: created"
  fi
  base64 -w0 "$jks" | gh secret set "${prefix}_KEYSTORE" -R "$repo"
  gh secret set "${prefix}_PROPERTIES" -R "$repo" <"$props"
}

key grove-release.jks grove-signing.properties grove "Grove" GROVE_RELEASE
key alpha.jks alpha.properties phone-alpha "Phone apps alpha" POLLEN_ALPHA

cat <<EOF

Done. GitHub secrets GROVE_RELEASE_* and POLLEN_ALPHA_* are set.
Back up these four files in KeePassXC (as attachments), then keep or delete them:
  $dir/grove-release.jks
  $dir/grove-signing.properties
  $dir/alpha.jks
  $dir/alpha.properties
The next push builds signed Grove and alpha APKs. Builds signed before this
used a throwaway key: uninstall Grove α / Pollen α once and install the new one.
EOF
