#!/usr/bin/env bash
# diary-brain keys: the brain's RSA-3072 entry recipient and its database key,
# into secrets/<host>/diary-brain.yaml (design §11.6, features/diary-brain.nix).
#
#   bash scripts/diary-brain-key.sh [--host peacelily] [--host-key 'ssh-ed25519 …'] [--vault-recipient age1…]
#
#  1. reads the host's SSH host key (ssh-keyscan on port 7654) → its age recipient
#  2. the diary-vault age key: generated here (you store the private half in
#     KeePassXC), or --vault-recipient if you already have one
#  3. writes the .sops.yaml rule for the file: host key + vault key only, never
#     the primary key (it sits in your home on agent hosts; design §3.3)
#  4. generates the RSA-3072 key and a 32-byte database key and encrypts them
#     straight into the sops file (the plaintext never touches the disk)
#  5. prints the brain's recipient id and fingerprint, git adds the files
#
# If the sops file already exists it is NOT regenerated (a new brain key would
# orphan every entry sealed to the old one): only step 3 + `sops updatekeys`
# run, e.g. after the host was reinstalled with a new SSH host key.
set -euo pipefail

host=peacelily
host_key=
vault=
while [ $# -gt 0 ]; do
  case "$1" in
    --host) host=$2; shift ;;
    --host-key) host_key=$2; shift ;;
    --vault-recipient) vault=$2; shift ;;
    *) echo "unknown argument: $1" >&2; exit 2 ;;
  esac
  shift
done

repo=$(cd "$(dirname "$0")/.." && pwd)
cd "$repo"
file="secrets/$host/diary-brain.yaml"

if [ -z "$host_key" ]; then
  echo ">> reading $host's SSH host key (port 7654)"
  host_key=$(ssh-keyscan -T 5 -p 7654 -t ed25519 "$host" 2>/dev/null | awk '!/^#/ && $2 == "ssh-ed25519" {print $2 " " $3}' | head -n1)
  [ -n "$host_key" ] || { echo "ERROR: no ed25519 host key from $host:7654 (online? pass --host-key)" >&2; exit 1; }
fi
host_age=$(printf '%s\n' "$host_key" | nx ssh-to-age)
echo "   $host: $host_age"

if [ -z "$vault" ]; then
  d=$(mktemp -d)
  trap 'shred -u "$d"/* 2>/dev/null; rmdir "$d"' EXIT
  nx -p age age-keygen -o "$d/diary-vault.txt" 2>/dev/null
  vault=$(nx -p age age-keygen -y "$d/diary-vault.txt")
  echo
  echo "Diary vault age key (private half: attach or paste $d/diary-vault.txt"
  echo "into a KeePassXC entry 'Diary vault age key' now; it is shredded on exit):"
  echo "   public: $vault"
  read -r -p "Press Enter once it is in KeePassXC. "
fi
case "$vault" in age1*) ;; *) echo "ERROR: not an age recipient: $vault" >&2; exit 1 ;; esac

echo ">> .sops.yaml rule for $file"
python3 - "$host" "$host_age" "$vault" <<'EOF'
import re, sys
from pathlib import Path

host, host_age, vault = sys.argv[1:4]
for r in (host_age, vault):
    if not re.fullmatch(r"age1[0-9a-z]{58}", r):
        sys.exit(f"not an age recipient: {r!r}")
p = Path(".sops.yaml")
t = p.read_text()
begin, end = f"  # BEGIN diary-brain {host}", f"  # END diary-brain {host}"
block = f"""{begin} (scripts/diary-brain-key.sh; design §11.6)
  # The host's SSH host key and the offline diary-vault key ONLY: never the
  # primary key (it lives in the owner's home on agent hosts).
  - path_regex: secrets/{host}/diary-brain\\.yaml$
    key_groups:
    - age:
      - {host_age} # {host} host key
      - {vault} # diary-vault (KeePassXC)
{end}
"""
if begin in t:
    t = re.sub(re.escape(begin) + r".*?" + re.escape(end) + r"\n", lambda _: block, t, flags=re.S)
else:
    catch_all = "  - path_regex: secrets/.*\\.yaml$\n"
    if t.count(catch_all) != 1:
        sys.exit("could not find the catch-all rule in .sops.yaml")
    t = t.replace(catch_all, block + catch_all)
p.write_text(t)
EOF

if [ -e "$file" ]; then
  echo ">> $file exists: re-encrypting it for the rule above (keys unchanged)"
  echo "   (sops must decrypt it first: export SOPS_AGE_KEY_FILE=<the diary vault key, from KeePassXC>)"
  nx sops updatekeys -y "$file"
else
  echo ">> generating the brain key (RSA-3072) and the database key"
  mkdir -p "secrets/$host"
  pem=$(nx openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:3072 2>/dev/null)
  dbkey=$(nx openssl rand -hex 32)
  {
    echo "brain_key: |"
    printf '%s\n' "$pem" | sed 's/^/  /'
    echo "db_key: $dbkey"
  } | nx sops encrypt --filename-override "$file" --input-type yaml --output-type yaml /dev/stdin >"$file.new"
  mv "$file.new" "$file"
  fp=$(printf '%s\n' "$pem" | nx openssl pkey -pubout -outform DER 2>/dev/null | sha256sum | cut -c1-16)
  unset pem dbkey
  echo
  echo "Brain recipient: brain:$fp"
  echo "Fingerprint:     $(echo "$fp" | sed 's/..../& /g; s/ $//')   (Grove shows it when pairing)"
fi

git add .sops.yaml "$file"
echo
echo "Done. Next: just deploy $host, then pair Grove (doas diary-brain enrol approve <code> on $host)."
