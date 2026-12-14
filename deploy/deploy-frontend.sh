#!/usr/bin/env bash
# Receives a gzipped tar of the React build on stdin and switches to it atomically:
#   tar -C build -cz . | ssh deploy@server "frontend <git-sha>"
# Forced by the frontend CI key's line in authorized_keys. Keeps the last 5 releases.
set -euo pipefail
root="${FRONTEND_ROOT:-/var/www/racvergitxari}"

read -r -a args <<< "${SSH_ORIGINAL_COMMAND:-$*}"
if [[ "${args[0]:-}" != "frontend" || ! "${args[1]:-}" =~ ^[0-9a-f]{40}$ ]]; then
  echo "usage: frontend <40-char git sha>" >&2
  exit 2
fi
release="$root/releases/${args[1]}"

rm -rf "$release.part"
mkdir -p "$release.part"
# --warning=no-unknown-keyword: archives made on macOS carry Apple xattr headers GNU tar does not know.
tar -xz -C "$release.part" --no-same-owner --warning=no-unknown-keyword
[[ -f "$release.part/index.html" ]] || { echo "no index.html in upload" >&2; rm -rf "$release.part"; exit 1; }
rm -rf "$release"
mv "$release.part" "$release"

ln -sfn "$release" "$root/current.tmp"
mv -T "$root/current.tmp" "$root/current"

# Keep the live release plus the 4 newest others (for quick manual rollback).
# The live one is excluded explicitly: releases made in the same second sort unpredictably.
# `|| true`: grep exits 1 when the live release is the only one, which pipefail would turn into a failed deploy.
ls -1dt "$root"/releases/*/ | { grep -vxF "$release/" || true; } | tail -n +5 | xargs -r rm -rf
echo "frontend now at ${args[1]}"
