#!/usr/bin/env bash
# Frontend releases, run as the restricted "deploy" user.
#   CI:     tar -C build -cz . | ssh deploy@server "frontend <git-sha>"
#   Manual: sudo -u deploy -H /opt/racvergitxari/deploy-frontend.sh rollback          # previous release
#           sudo -u deploy -H /opt/racvergitxari/deploy-frontend.sh activate <sha>    # any kept release
#           sudo -u deploy -H /opt/racvergitxari/deploy-frontend.sh status
# Forced by the frontend CI key's line in authorized_keys. Keeps the live release plus 4 others.
set -euo pipefail
root="${FRONTEND_ROOT:-/var/www/racvergitxari}"

read -r -a args <<< "${SSH_ORIGINAL_COMMAND:-$*}"
link_name() { [[ -L "$1" ]] && basename "$(readlink -f "$1")" || true; }  # release a symlink points at
live=$(link_name "$root/current")
previous=$(link_name "$root/previous")

# switch_to <sha>: atomically point current at an existing release and remember the old one.
switch_to() {
  local target="$root/releases/$1"
  [[ -f "$target/index.html" ]] || { echo "release $1 not found" >&2; exit 1; }
  if [[ -n "$live" && "$live" != "$1" && -d "$root/releases/$live" ]]; then
    ln -sfn "$root/releases/$live" "$root/previous.tmp" && mv -T "$root/previous.tmp" "$root/previous"
  fi
  ln -sfn "$target" "$root/current.tmp"
  mv -T "$root/current.tmp" "$root/current"
  echo "frontend now at $1${live:+ (previous $live)}"
}

case "${args[0]:-}" in
  frontend)
    [[ "${args[1]:-}" =~ ^[0-9a-f]{40}$ ]] || { echo "usage: frontend <40-char git sha>" >&2; exit 2; } ;;
  rollback)
    [[ -n "$previous" ]] || { echo "no previous release recorded" >&2; exit 1; }
    switch_to "$previous"; exit 0 ;;
  activate)
    [[ "${args[1]:-}" =~ ^[0-9a-f]{40}$ ]] || { echo "usage: activate <40-char git sha>" >&2; exit 2; }
    switch_to "${args[1]}"; exit 0 ;;
  status)
    echo "current:  ${live:-none}"; echo "previous: ${previous:-none}"; echo "kept:"
    ls -1t "$root/releases"; exit 0 ;;
  *)
    echo "usage: frontend <sha> | rollback | activate <sha> | status" >&2; exit 2 ;;
esac

sha="${args[1]}"
release="$root/releases/$sha"
rm -rf "$release.part"
mkdir -p "$release.part"
# --warning=no-unknown-keyword: archives made on macOS carry Apple xattr headers GNU tar does not know.
tar -xz -C "$release.part" --no-same-owner --warning=no-unknown-keyword

# Refuse a broken upload before it goes live: index.html must exist and every script and
# stylesheet it references must be in the release.
fail() { echo "$1" >&2; rm -rf "$release.part"; exit 1; }
[[ -f "$release.part/index.html" ]] || fail "no index.html in upload"
assets=$(grep -oE '(src|href)="/static/[^"]+"' "$release.part/index.html" | sed -E 's/^[a-z]+="\/(.*)"$/\1/' || true)
[[ -n "$assets" ]] || fail "index.html references no /static assets"
while read -r a; do [[ -s "$release.part/$a" ]] || fail "missing asset: $a"; done <<< "$assets"

rm -rf "$release"
mv "$release.part" "$release"
touch "$release"   # tar restored the build's own mtime; retention below sorts by deploy time
switch_to "$sha"

# Keep the live and previous releases plus the 3 newest others (for quick manual rollback).
# `|| true`: grep exits 1 when nothing is left to filter, which pipefail would turn into a failed deploy.
prev_now=$(link_name "$root/previous")
ls -1dt "$root"/releases/*/ | { grep -vxF -e "$release/" -e "$root/releases/$prev_now/" || true; } \
  | tail -n +4 | xargs -r rm -rf
