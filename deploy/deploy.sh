#!/usr/bin/env bash
# Called by GitHub Actions over SSH as the restricted "deploy" user:
#   printf '%s' "$GITHUB_TOKEN" | ssh deploy@server "deploy <git-sha>"
# authorized_keys forces this script, so the CI key can do nothing else.
# The GHCR token arrives on stdin and is only used for this one pull.
set -euo pipefail
cd "${APP_DIR:-/opt/racvergitxari}"

read -r -a args <<< "${SSH_ORIGINAL_COMMAND:-$*}"
if [[ "${args[0]:-}" != "deploy" || ! "${args[1]:-}" =~ ^[0-9a-f]{40}$ ]]; then
  echo "usage: deploy <40-char git sha>" >&2
  exit 2
fi
tag="${args[1]}"

image=$(grep -E '^BACKEND_IMAGE=' .env | cut -d= -f2-)
registry="${image%%/*}"
token=""
[[ -t 0 ]] || token=$(cat)
if [[ -n "$token" ]]; then
  printf '%s' "$token" | docker login "$registry" -u deploy --password-stdin >/dev/null
fi

previous=$(grep -E '^BACKEND_TAG=' .env | cut -d= -f2-)
set_tag() { sed -i.bak "s/^BACKEND_TAG=.*/BACKEND_TAG=$1/" .env && rm -f .env.bak; }
logout() { docker logout "$registry" >/dev/null 2>&1 || true; }

# Pull first: if the image is missing nothing has changed yet.
BACKEND_TAG="$tag" docker compose pull backend
logout
BACKEND_TAG="$tag" docker compose up -d --remove-orphans

for _ in $(seq 1 45); do
  if curl -fsS -o /dev/null http://127.0.0.1:8080/v1/products; then
    set_tag "$tag"
    docker image prune -f >/dev/null
    echo "deployed ${tag}"
    exit 0
  fi
  sleep 2
done

echo "backend did not become healthy; rolling back to ${previous}" >&2
docker compose logs --tail=80 backend >&2
BACKEND_TAG="$previous" docker compose up -d
exit 1
