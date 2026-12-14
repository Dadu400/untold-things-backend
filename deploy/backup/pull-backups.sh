#!/usr/bin/env bash
# Run on your Mac: copies the server's encrypted backups to a local folder (never deletes anything).
#   deploy/backup/pull-backups.sh ops@<vps-ip> [~/Backups/racvergitxari]
# The files stay age-encrypted; decrypting needs your private key, which only lives on the Mac.
set -euo pipefail
host="${1:?usage: pull-backups.sh ops@<vps-ip> [local-dir]}"
dest="${2:-$HOME/Backups/racvergitxari}"
mkdir -p "$dest" && chmod 700 "$dest"
rsync -a --ignore-existing "$host:/var/backups/racvergitxari/*.dump.age" "$dest/"
for f in "$dest"/*.dump.age; do
  head -c 21 "$f" | grep -q "age-encryption.org/v1" || { echo "not an age file: $f" >&2; exit 1; }
done
ls -lt "$dest" | sed -n '1,6p'
