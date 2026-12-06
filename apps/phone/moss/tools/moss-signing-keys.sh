#!/usr/bin/env bash
# One-time: Moss's release signing key (nixconf.moss), for the release CI builds
# from main (.github/workflows/phone.yml: moss-release). Android only installs an
# update signed with the same key, so losing it means uninstalling Moss (its
# favourites, gestures and settings) to install a new one: back it up in the vault.
# Moss α is signed with the shared alpha key (apps/phone/grove/tools/grove-signing-keys.sh).
#
# Writes ~/.config/phone-app/moss-release.jks + moss-signing.properties (local
# `phone-app build --release moss` uses them) and stores both as the GitHub
# secrets MOSS_RELEASE_KEYSTORE / MOSS_RELEASE_PROPERTIES. An existing key is
# never replaced: it is uploaded again instead.
#
# usage: bash apps/phone/moss/tools/moss-signing-keys.sh
# needs: gh (logged in), nx (for openssl)
set -euo pipefail

repo=hzmmohamed/nixconf
dir=$HOME/.config/phone-app
jks=$dir/moss-release.jks
props=$dir/moss-signing.properties
mkdir -p "$dir"
chmod 700 "$dir"
gh auth status >/dev/null 2>&1 || {
  echo "gh is not logged in: run 'gh auth login' first" >&2
  exit 1
}

if [ -e "$jks" ] || [ -e "$props" ]; then
  [ -e "$jks" ] && [ -e "$props" ] || {
    echo "only one of $jks and $props exists: fix that by hand" >&2
    exit 1
  }
  echo "moss-release.jks: already exists, uploading it again"
else
  pass=$(head -c 24 /dev/urandom | base64 | tr -d '/+=')
  tmp=$(mktemp -d)
  nx openssl req -x509 -newkey rsa:4096 -nodes -days 36500 -subj "/CN=Moss" \
    -keyout "$tmp/key.pem" -out "$tmp/cert.pem" 2>/dev/null
  (umask 077 && nx openssl pkcs12 -export -name moss \
    -inkey "$tmp/key.pem" -in "$tmp/cert.pem" -out "$jks" -passout "pass:$pass")
  rm -f "$tmp/key.pem" "$tmp/cert.pem"
  rmdir "$tmp"
  (umask 077 && printf 'storePassword=%s\nkeyAlias=moss\nkeyPassword=%s\n' "$pass" "$pass" >"$props")
  echo "moss-release.jks: created"
fi
base64 -w0 "$jks" | gh secret set MOSS_RELEASE_KEYSTORE -R "$repo"
gh secret set MOSS_RELEASE_PROPERTIES -R "$repo" <"$props"

cat <<EOT

Done. GitHub secrets MOSS_RELEASE_* are set; the next push to main publishes a
moss-v<version> release. Back up both files in KeePassXC (as attachments):
  $jks
  $props
EOT
