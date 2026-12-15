#!/usr/bin/env bash
# Runs on your Mac from launchd (see install-mac-backups.sh); also fine to run by hand.
#   mac-backup-job.sh pull      # weekly: copy new encrypted backups from the server
#   mac-backup-job.sh restore   # monthly: pull, then restore the newest copy into a throwaway
#                               # Postgres container and check the letter count
# Shows a macOS notification with the result and appends to ~/Library/Logs/racvergitxari-backup.log.
set -uo pipefail
export PATH="/opt/homebrew/bin:/usr/local/bin:/Applications/Docker.app/Contents/Resources/bin:/usr/bin:/bin:/usr/sbin:/sbin"
here="$(cd "$(dirname "$0")" && pwd)"
host="${BACKUP_HOST:?set BACKUP_HOST=ops@<vps-ip> (install-mac-backups.sh does this)}"
dest="${BACKUP_DEST:-$HOME/Backups/racvergitxari}"
key="${AGE_IDENTITY_FILE:-$HOME/racvergitxari-backup.key}"
min_letters="${MIN_LETTERS:-9467}"   # letters at cutover; a restore with fewer is wrong
mode="${1:-pull}"

notify() { osascript -e "display notification \"$2\" with title \"racvergitxari backup\" subtitle \"$1\"" >/dev/null 2>&1 || true; }
fail() { echo "FAILED: $1"; notify "FAILED" "$1"; exit 1; }
echo "== $(date '+%Y-%m-%d %H:%M:%S') $mode"

# Pull. BatchMode: never wait for a password; ConnectTimeout: the Mac may have just woken up.
for attempt in 1 2 3; do
  RSYNC_RSH="ssh -o BatchMode=yes -o ConnectTimeout=20" "$here/pull-backups.sh" "$host" "$dest" && break
  [[ $attempt == 3 ]] && fail "could not copy backups from the server"
  sleep 60
done
newest=$(ls -1t "$dest"/*.dump.age 2>/dev/null | sed -n 1p)
[[ -n "$newest" ]] || fail "no backups in $dest"
age_days=$(( ( $(date +%s) - $(stat -f %m "$newest") ) / 86400 ))
# The server makes one every night: an old newest file means the nightly backup stopped.
(( age_days <= 2 )) || fail "newest backup is ${age_days} days old: check the server's backup timer"

if [[ "$mode" == "restore" ]]; then
  [[ -f "$key" ]] || fail "age key not found at $key"
  if ! docker info >/dev/null 2>&1; then
    open -a Docker
    for _ in $(seq 1 60); do docker info >/dev/null 2>&1 && break; sleep 3; done
    docker info >/dev/null 2>&1 || fail "Docker is not running; start it and run: $0 restore"
  fi
  out=$(AGE_IDENTITY_FILE="$key" APP_DIR=/nonexistent "$here/restore-test.sh" "$newest" 2>&1) || { echo "$out"; fail "restore test failed for $(basename "$newest")"; }
  echo "$out"
  letters=$(awk -F'|' '/untold_message/ {gsub(/ /,"",$2); print $2}' <<< "$out")
  [[ "$letters" =~ ^[0-9]+$ ]] && (( letters >= min_letters )) || fail "restore has ${letters:-no} letters (expected at least $min_letters)"
  notify "monthly restore test ok" "$(basename "$newest"): $letters letters restored"
  echo "restore test ok: $letters letters"
else
  notify "weekly copy ok" "newest: $(basename "$newest") ($(ls -1 "$dest"/*.dump.age | wc -l | tr -d ' ') files on this Mac)"
  echo "pull ok: newest $(basename "$newest")"
fi
