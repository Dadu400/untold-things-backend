#!/usr/bin/env bash
# Daily Postgres backup: dump -> verify -> encrypt (age) -> keep locally
#   -> upload offsite (optional, BACKUP_RCLONE_REMOTE) -> ping healthchecks.io (optional).
# Runs from systemd (racvergitxari-backup.timer) as root on the VPS.
#
# Encryption uses age with a PUBLIC key (BACKUP_AGE_RECIPIENT). The matching private key is
# kept offline by you, never on the server: whoever gets the server or the bucket still
# cannot read the backups. Only the encrypted file is kept locally and uploaded.
set -euo pipefail
cd "${APP_DIR:-/opt/racvergitxari}"
set -a; . ./.env; set +a

hc() { [[ -n "${BACKUP_HEALTHCHECK_URL:-}" ]] && curl -fsS -m 10 --retry 3 "${BACKUP_HEALTHCHECK_URL}$1" >/dev/null || true; }
trap 'hc /fail' ERR
hc /start

if [[ ! "${BACKUP_AGE_RECIPIENT:-}" =~ ^age1[0-9a-z]{58}$ ]]; then
  echo "BACKUP_AGE_RECIPIENT is missing or not an age public key; refusing to back up unencrypted" >&2
  false
fi

local_dir="${BACKUP_LOCAL_DIR:-/var/backups/racvergitxari}"
keep="${BACKUP_KEEP:-14}"
mkdir -p "$local_dir"
chmod 700 "$local_dir"
# Optional: let one group (e.g. your admin user's) read the *encrypted* files, to copy them off the server.
if [[ -n "${BACKUP_READ_GROUP:-}" ]]; then chgrp "$BACKUP_READ_GROUP" "$local_dir" && chmod 750 "$local_dir"; fi
umask 077
file="$local_dir/untold_things-$(date -u +%Y%m%dT%H%M%SZ).dump.age"
plain=$(mktemp "$local_dir/.plain.XXXXXX")
trap 'rm -f "$plain" "$file.part"; hc /fail' ERR
trap 'rm -f "$plain" "$file.part"' EXIT

docker compose exec -T db pg_dump -U "$POSTGRES_USER" -d "$POSTGRES_DB" -Fc > "$plain"
# A dump that pg_restore can't list is not a backup.
docker compose exec -T db pg_restore --list < "$plain" | grep -q "TABLE DATA public untold_message"

age -r "$BACKUP_AGE_RECIPIENT" -o "$file.part" "$plain"
head -c 21 "$file.part" | grep -q "age-encryption.org/v1"
mv "$file.part" "$file"
if [[ -n "${BACKUP_READ_GROUP:-}" ]]; then chgrp "$BACKUP_READ_GROUP" "$file" && chmod 640 "$file"; fi

if [[ -n "${BACKUP_RCLONE_REMOTE:-}" ]]; then
  rclone copy --no-traverse "$file" "$BACKUP_RCLONE_REMOTE"
else
  echo "offsite upload skipped: BACKUP_RCLONE_REMOTE is empty (copy backups off the server yourself)"
fi

# Keep the newest $keep local copies; offsite retention is the bucket's lifecycle rule.
ls -1t "$local_dir"/*.dump.age | tail -n +$((keep + 1)) | xargs -r rm -f

echo "backup ok: $file ($(du -h "$file" | cut -f1), encrypted)"
hc ""
