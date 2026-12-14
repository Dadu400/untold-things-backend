#!/usr/bin/env bash
# Decrypts a backup, restores it into a throwaway Postgres container and prints row counts.
# Never touches the live database. Needs the age PRIVATE key, which is not kept on the server:
# copy it to RAM for the test and remove it afterwards, e.g.
#   install -m 600 /dev/stdin /dev/shm/backup.key     # paste the key, then Ctrl-D
#   AGE_IDENTITY_FILE=/dev/shm/backup.key restore-test.sh            # newest offsite backup
#   AGE_IDENTITY_FILE=/dev/shm/backup.key restore-test.sh x.dump.age # a specific local file
#   shred -u /dev/shm/backup.key
set -euo pipefail
cd "${APP_DIR:-/opt/racvergitxari}"
set -a; . ./.env; set +a

: "${AGE_IDENTITY_FILE:?set AGE_IDENTITY_FILE to the age private key file}"
umask 077
work=$(mktemp -d)
trap 'docker rm -f restore-test >/dev/null 2>&1 || true; rm -rf "$work"' EXIT

if [[ $# -ge 1 ]]; then
  cp "$1" "$work/backup.dump.age"
else
  latest=$(rclone lsf --files-only --include '*.dump.age' "$BACKUP_RCLONE_REMOTE" | sort | tail -n 1)
  echo "restoring $latest"
  rclone copyto "$BACKUP_RCLONE_REMOTE/$latest" "$work/backup.dump.age"
fi
age -d -i "$AGE_IDENTITY_FILE" -o "$work/backup.dump" "$work/backup.dump.age"

docker run -d --name restore-test -e POSTGRES_PASSWORD=restore postgres:17-alpine >/dev/null
until docker exec restore-test pg_isready -U postgres >/dev/null 2>&1; do sleep 1; done
sleep 2
docker cp -q "$work/backup.dump" restore-test:/tmp/backup.dump
docker exec restore-test pg_restore -U postgres -d postgres --no-owner --exit-on-error /tmp/backup.dump
docker exec restore-test psql -U postgres -d postgres -c "
  SELECT 'untold_message' AS t, count(*), max(id) FROM untold_message
  UNION ALL SELECT 'product', count(*), max(id) FROM product
  UNION ALL SELECT 'orders', count(*), max(id) FROM orders;"
echo "restore test ok"
