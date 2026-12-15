#!/usr/bin/env bash
# Run once on your Mac (and again after changing the backup scripts):
#   deploy/backup/install-mac-backups.sh ops@<vps-ip>
# Schedules two launchd jobs for your user (no sudo):
#   ge.racvergitxari.backup-pull     Sundays 12:00   copy new encrypted backups from the server
#   ge.racvergitxari.backup-restore  1st of month 12:30   pull + restore test of the newest copy
# A job whose time passes while the Mac sleeps runs when it wakes. Results: macOS notification
# and ~/Library/Logs/racvergitxari-backup.log. Remove: deploy/backup/install-mac-backups.sh --uninstall
set -euo pipefail
src="$(cd "$(dirname "$0")" && pwd)"
dir="$HOME/.local/share/racvergitxari-backup"
agents="$HOME/Library/LaunchAgents"
log="$HOME/Library/Logs/racvergitxari-backup.log"
uid=$(id -u)
host="${1:-}"

for label in ge.racvergitxari.backup-pull ge.racvergitxari.backup-restore; do
  launchctl bootout "gui/$uid/$label" 2>/dev/null || true
  rm -f "$agents/$label.plist"
done
if [[ "${1:-}" == "--uninstall" ]]; then rm -rf "$dir"; echo "removed"; exit 0; fi
[[ "$host" =~ ^[a-z_][a-z0-9_-]*@[A-Za-z0-9.:-]+$ ]] || { echo "usage: install-mac-backups.sh ops@<vps-ip> | --uninstall" >&2; exit 2; }

mkdir -p "$dir" "$agents" "$(dirname "$log")"
install -m 755 "$src/mac-backup-job.sh" "$src/pull-backups.sh" "$src/restore-test.sh" "$dir/"

plist() {  # plist LABEL MODE CALENDAR_XML
  cat > "$agents/$1.plist" <<EOF
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
  <key>Label</key><string>$1</string>
  <key>ProgramArguments</key>
  <array><string>/bin/bash</string><string>$dir/mac-backup-job.sh</string><string>$2</string></array>
  <key>EnvironmentVariables</key>
  <dict><key>BACKUP_HOST</key><string>$host</string></dict>
  <key>StartCalendarInterval</key>
  <dict>$3</dict>
  <key>StandardOutPath</key><string>$log</string>
  <key>StandardErrorPath</key><string>$log</string>
  <key>ProcessType</key><string>Background</string>
</dict>
</plist>
EOF
  plutil -lint -s "$agents/$1.plist"
  launchctl bootstrap "gui/$uid" "$agents/$1.plist"
}
plist ge.racvergitxari.backup-pull pull \
  "<key>Weekday</key><integer>0</integer><key>Hour</key><integer>12</integer><key>Minute</key><integer>0</integer>"
plist ge.racvergitxari.backup-restore restore \
  "<key>Day</key><integer>1</integer><key>Hour</key><integer>12</integer><key>Minute</key><integer>30</integer>"
launchctl list | grep ge.racvergitxari || true
echo "installed; log: $log"
