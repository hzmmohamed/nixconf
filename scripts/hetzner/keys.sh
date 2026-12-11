#!/usr/bin/env bash
# Keys for the VPN exit host yarrow (docs/plans/2026-12-11-vpn-exit-design.md §9).
# Run from the repo root, on hazel or butternut (needs the primary age key):
#
#   bash scripts/hetzner/keys.sh host-key DIR   # SSH host key into DIR/etc/ssh (for
#                                               # nixos-anywhere --extra-files); prints
#                                               # its age recipient and public key
#   bash scripts/hetzner/keys.sh server-wg      # secrets/yarrow/wireguard.yaml; prints
#                                               # the server's WireGuard public key
#   bash scripts/hetzner/keys.sh client-conf    # secrets/butternut/media-vpn.yaml (key
#                                               # wg_conf, a complete wg-quick config);
#                                               # prints the client's public key
#
# Private keys only ever go to DIR (yours, outside the repo) or into sops
# files; they are never printed. Never overwrites an existing secret file.
set -euo pipefail
# shellcheck source=scripts/fern/lib.sh
. "$(cd "$(dirname "${BASH_SOURCE[0]}")/../fern" && pwd)/lib.sh"

need wireguard-tools:wg sops:sops ssh-to-age:ssh-to-age -- "$@"
cd "$REPO"

# Must match modules/nixos/hosts/yarrow (preferences.vpn-exit) and the peer there.
CLIENT_ADDR="10.77.0.2/32, fd77::2/128"
WG_PORT=51820
DNS="9.9.9.9, 2620:fe::fe"
SERVER_FILE=secrets/yarrow/wireguard.yaml
CLIENT_FILE=secrets/butternut/media-vpn.yaml

# `encrypt_to <repo path>`: stdin (plain YAML) → sops file at that path,
# with the creation rule .sops.yaml has for it. Plaintext stays in /dev/shm.
encrypt_to() {
  local plain
  plain=$(mktemp -p /dev/shm)
  # shellcheck disable=SC2064
  trap "shred -u '$plain' 2>/dev/null || rm -f '$plain'" RETURN
  cat >"$plain"
  mkdir -p "$(dirname "$1")"
  sops encrypt --input-type yaml --output-type yaml --filename-override "$1" "$plain" >"$1.tmp"
  mv "$1.tmp" "$1"
  git add "$1"
}

case "${1:-}" in
  host-key)
    dir=${2:?usage: $0 host-key DIR}
    key="$dir/etc/ssh/ssh_host_ed25519_key"
    [ -e "$key" ] && die "$key exists"
    install -d -m 755 "$dir/etc/ssh"
    ssh-keygen -q -t ed25519 -N '' -C yarrow -f "$key"
    report_header
    echo "yarrow age recipient: $(ssh-to-age <"$key.pub")"
    echo "yarrow host key: $(cut -d' ' -f1-2 "$key.pub")"
    report_footer
    ;;
  server-wg)
    [ -e "$SERVER_FILE" ] && die "$SERVER_FILE exists"
    grep -q '^ *- path_regex: secrets/yarrow/' .sops.yaml ||
      die ".sops.yaml has no active secrets/yarrow/ rule yet (uncomment it with yarrow's age recipient first)"
    k=$(wg genkey)
    printf 'wireguard_private_key: %s\n' "$k" | encrypt_to "$SERVER_FILE"
    report_header
    echo "yarrow wg public key: $(printf '%s' "$k" | wg pubkey)"
    report_footer
    ;;
  client-conf)
    [ -e "$CLIENT_FILE" ] && die "$CLIENT_FILE exists"
    [ -e "$SERVER_FILE" ] || die "$SERVER_FILE is missing: run server-wg first"
    spub=$(sops decrypt --extract '["wireguard_private_key"]' "$SERVER_FILE" | wg pubkey)
    ip=$(bash scripts/hetzner/tofu.sh output -raw ipv4)
    [ -n "$ip" ] || die "no ipv4 from tofu output (apply infra/hetzner first)"
    k=$(wg genkey)
    {
      echo "wg_conf: |"
      sed 's/^/  /' <<CONF
[Interface]
PrivateKey = $k
Address = $CLIENT_ADDR
DNS = $DNS

[Peer]
PublicKey = $spub
Endpoint = $ip:$WG_PORT
AllowedIPs = 0.0.0.0/0, ::/0
PersistentKeepalive = 25
CONF
    } | encrypt_to "$CLIENT_FILE"
    report_header
    echo "butternut-media wg public key: $(printf '%s' "$k" | wg pubkey)"
    report_footer
    ;;
  *) die "usage: $0 host-key DIR | server-wg | client-conf" ;;
esac
