#!/usr/bin/env bash
# Diary recovery key: private half into KeePassXC, public half into Grove.
#
# The phone's own device key lives only in its Keystore (lost if the screen
# lock is removed or the Keystore invalidates it). This offline RSA-3072 key
# is the second recipient every diary entry is sealed to (design doc §5.15),
# so entries stay readable through apps/phone/grove/tools/diary_recover.py even
# if the device key is gone. Run it with: bash apps/phone/grove/tools/diary-recovery-key.sh
set -euo pipefail

d=$(mktemp -d)
trap 'shred -u "$d"/* 2>/dev/null; rmdir "$d"' EXIT

nx openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:3072 -out "$d/diary-recovery.pem"
nx openssl pkey -in "$d/diary-recovery.pem" -pubout -out "$d/diary-recovery.pub.pem"

echo "Attach $d/diary-recovery.pem to a KeePassXC entry 'Diary recovery key' now, then press Enter."
echo "(No KeePassXC window here? Ctrl-C and run apps/phone/grove/tools/vault-save-keys.sh instead:"
echo " it puts the key into the vault with keepassxc-cli. This copy is shredded when the script ends.)"
read -r

# Grouped in fours, as Grove's Settings -> Recovery key card shows it.
fingerprint=$(nx openssl pkey -pubin -in "$d/diary-recovery.pub.pem" -outform DER | sha256sum | cut -c1-16 | sed 's/..../& /g; s/ $//')
echo "Fingerprint: $fingerprint"
echo "Public key (paste into Grove -> Settings -> Recovery key):"
cat "$d/diary-recovery.pub.pem"
