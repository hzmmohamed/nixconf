#!/usr/bin/env bash
# Save Grove's keys into the KeePassXC vault from a terminal (headless hosts
# such as butternut), with keepassxc-cli:
#
#   Grove/Phone app signing keys  the files grove-signing-keys.sh wrote to
#                                 ~/.config/phone-app/ (Grove release, alpha,
#                                 and Pollen's release key if present)
#   Grove/Diary recovery key      a NEW recovery key, generated here; its
#                                 private half goes only into the vault, and
#                                 the public half is printed for Grove ->
#                                 Settings -> Recovery key (replace the old one)
#
# usage: bash apps/phone/grove/tools/vault-save-keys.sh [--no-recovery]
# env:   VAULT_DB (default ~/Vault/vault.kdbx), VAULT_KEYFILE (if the vault uses one)
set -euo pipefail

db=${VAULT_DB:-$HOME/Vault/vault.kdbx}
recovery=1
[ "${1:-}" = --no-recovery ] && recovery=0
[ -f "$db" ] || {
  echo "no vault at $db (set VAULT_DB)" >&2
  exit 1
}
kargs=(-q)
[ -n "${VAULT_KEYFILE:-}" ] && kargs+=(-k "$VAULT_KEYFILE")

read -rsp "Vault password for $db: " pw
echo
# keepassxc-cli <command> [options] <db> [args]: the password goes on stdin.
kx() {
  local cmd=$1
  shift
  printf '%s\n' "$pw" | keepassxc-cli "$cmd" "${kargs[@]}" "$@"
}
kx ls "$db" >/dev/null || {
  echo "could not open the vault (wrong password, or set VAULT_KEYFILE)" >&2
  exit 1
}

kx mkdir "$db" Grove >/dev/null 2>&1 || true
# entry <path> <notes>: create it unless it exists.
entry() {
  kx show "$db" "$1" >/dev/null 2>&1 && return
  kx add --notes "$2" "$db" "$1" >/dev/null
  echo "created entry $1"
}
attach() {
  kx attachment-import -f "$db" "$1" "$2" "$3" >/dev/null
  echo "  attached $2"
}

# 1. Signing keys.
dir=$HOME/.config/phone-app
sig="Grove/Phone app signing keys"
entry "$sig" "Android signing keys for the phone apps (apps/phone). Restore into ~/.config/phone-app/. grove-release signs Grove; alpha signs Pollen α and Grove α; release signs Pollen. Losing a release key means uninstalling that app to update it."
for f in grove-release.jks grove-signing.properties alpha.jks alpha.properties release.jks signing.properties; do
  [ -f "$dir/$f" ] && attach "$sig" "$f" "$dir/$f"
done

# 2. A new recovery key, private half straight into the vault.
if [ "$recovery" = 1 ]; then
  d=$(mktemp -d)
  trap 'shred -u "$d"/* 2>/dev/null; rmdir "$d"' EXIT
  nx openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:3072 -out "$d/diary-recovery.pem" 2>/dev/null
  nx openssl pkey -in "$d/diary-recovery.pem" -pubout -out "$d/diary-recovery.pub.pem"
  fingerprint=$(nx openssl pkey -pubin -in "$d/diary-recovery.pub.pem" -outform DER | sha256sum | cut -c1-16)
  rec="Grove/Diary recovery key $fingerprint"
  entry "$rec" "Diary recovery key (RSA-3072), fingerprint $fingerprint. Opens Grove exports with apps/phone/grove/tools/diary_recover.py if the phone's key is lost. Made $(date -I)."
  attach "$rec" diary-recovery.pem "$d/diary-recovery.pem"
  attach "$rec" diary-recovery.pub.pem "$d/diary-recovery.pub.pem"
  # Read it back before the local copy is shredded.
  kx attachment-export --stdout "$db" "$rec" diary-recovery.pem | cmp -s - "$d/diary-recovery.pem" || {
    echo "the vault copy of the recovery key does not match: not using it" >&2
    exit 1
  }
  echo
  echo "Saved and verified. Fingerprint: $fingerprint"
  echo "Grove -> Settings -> Recovery key: remove the old key, then paste this:"
  echo
  cat "$d/diary-recovery.pub.pem"
fi
echo
echo "Done. Syncthing carries the vault to hazel and maple."
