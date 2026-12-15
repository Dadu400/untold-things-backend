#!/usr/bin/env bash
# Backend deploys and rollbacks, run as the restricted "deploy" user.
#   CI:     printf '%s' "$GITHUB_TOKEN" | ssh deploy@server "deploy <git-sha>"
#   Manual: sudo -u deploy -H /opt/racvergitxari/deploy.sh rollback      # back to the previous tag
#           sudo -u deploy -H /opt/racvergitxari/deploy.sh deploy <sha>  # any tag still on the server
#           sudo -u deploy -H /opt/racvergitxari/deploy.sh status
# authorized_keys forces this script for the CI key, so that key can do nothing else.
# A GHCR token may arrive on stdin; it is only used for this one pull. Images already on
# the server are not pulled again, so rollbacks work without a registry login.
set -euo pipefail
cd "${APP_DIR:-/opt/racvergitxari}"

read -r -a args <<< "${SSH_ORIGINAL_COMMAND:-$*}"
current=$(grep -E '^BACKEND_TAG=' .env | cut -d= -f2-)
previous=$(grep -E '^BACKEND_PREVIOUS_TAG=' .env | cut -d= -f2- || true)

case "${args[0]:-}" in
  deploy)
    [[ "${args[1]:-}" =~ ^[0-9a-f]{40}$ ]] || { echo "usage: deploy <40-char git sha>" >&2; exit 2; } ;;
  rollback)
    [[ "$previous" =~ ^[0-9a-f]{40}$ ]] || { echo "no previous tag recorded" >&2; exit 1; }
    args=(deploy "$previous") ;;
  status)
    echo "current:  $current"; echo "previous: ${previous:-none}"
    docker compose ps backend --format '{{.Image}}  {{.Status}}'; exit 0 ;;
  *)
    echo "usage: deploy <sha> | rollback | status" >&2; exit 2 ;;
esac
tag="${args[1]}"
if [[ "$tag" == "$current" ]]; then echo "already at ${tag}"; exit 0; fi

image=$(grep -E '^BACKEND_IMAGE=' .env | cut -d= -f2-)
registry="${image%%/*}"
token=""
[[ -t 0 ]] || token=$(cat)

set_var() {  # set_var NAME VALUE: replace or append a line in .env
  if grep -qE "^$1=" .env; then sed -i.bak "s/^$1=.*/$1=$2/" .env && rm -f .env.bak; else printf '%s=%s\n' "$1" "$2" >> .env; fi
}
logout() { docker logout "$registry" >/dev/null 2>&1 || true; }

# Pull first (unless the image is already here): if it is missing nothing has changed yet.
if ! docker image inspect "$image:$tag" >/dev/null 2>&1; then
  [[ -n "$token" ]] && printf '%s' "$token" | docker login "$registry" -u deploy --password-stdin >/dev/null
  BACKEND_TAG="$tag" docker compose pull backend || { logout; exit 1; }
  logout
fi
BACKEND_TAG="$tag" docker compose up -d --remove-orphans

for _ in $(seq 1 45); do
  if curl -fsS -o /dev/null http://127.0.0.1:8080/v1/products; then
    set_var BACKEND_TAG "$tag"
    set_var BACKEND_PREVIOUS_TAG "$current"
    # Keep the current and previous images; drop older tags of this repository and dangling layers.
    docker images "$image" --format '{{.Tag}}' | grep -vxF -e "$tag" -e "$current" -e latest \
      | xargs -r -I{} docker rmi "$image:{}" >/dev/null 2>&1 || true
    docker image prune -f >/dev/null
    echo "deployed ${tag} (previous ${current})"
    exit 0
  fi
  sleep 2
done

echo "backend did not become healthy; rolling back to ${current}" >&2
docker compose logs --tail=80 backend >&2
BACKEND_TAG="$current" docker compose up -d
exit 1
