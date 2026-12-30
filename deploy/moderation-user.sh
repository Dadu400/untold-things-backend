#!/usr/bin/env bash
# Creates (or updates) the "moderator" database login used from DataGrip for letter moderation.
# It can read untold_message and change only its message_status and
# new_year_edition columns; nothing else. Needs the V3 schema, so deploy the backend first.
#   sudo bash /opt/racvergitxari/moderation-user.sh           # create; keeps an existing password
#   sudo bash /opt/racvergitxari/moderation-user.sh --reset   # new password
# Re-run after restoring a backup into a fresh database: restores skip privileges.
# The password goes to /home/ops/moderator-password.txt (ops only); it is never printed.
set -euo pipefail
cd "${APP_DIR:-/opt/racvergitxari}"
db=$(grep -E '^POSTGRES_DB=' .env | cut -d= -f2-)
owner=$(grep -E '^POSTGRES_USER=' .env | cut -d= -f2-)
pwfile="${MODERATOR_PASSWORD_FILE:-/home/ops/moderator-password.txt}"
psql() { docker compose exec -T db psql -v ON_ERROR_STOP=1 -qAt -U "$owner" -d "$db" "$@"; }

exists=$(psql -c "SELECT 1 FROM pg_roles WHERE rolname = 'moderator'")
password=""
if [[ -z "$exists" || "${1:-}" == "--reset" || ! -s "$pwfile" ]]; then
  password=$(openssl rand -base64 33 | tr -d '/+=' | cut -c1-32)
fi

{
  if [[ -z "$exists" ]]; then echo "CREATE ROLE moderator LOGIN;"; fi
  if [[ -n "$password" ]]; then echo "ALTER ROLE moderator PASSWORD :'pw';"; fi
  cat <<SQL
ALTER ROLE moderator NOSUPERUSER NOCREATEDB NOCREATEROLE NOINHERIT NOREPLICATION NOBYPASSRLS CONNECTION LIMIT 3;
ALTER ROLE moderator SET statement_timeout = '30s';
ALTER ROLE moderator SET idle_in_transaction_session_timeout = '5min';
ALTER ROLE moderator SET lock_timeout = '5s';
REVOKE ALL ON ALL TABLES IN SCHEMA public FROM moderator;
REVOKE ALL ON ALL SEQUENCES IN SCHEMA public FROM moderator;
REVOKE CREATE ON SCHEMA public FROM moderator;
GRANT CONNECT ON DATABASE "$db" TO moderator;
GRANT USAGE ON SCHEMA public TO moderator;
GRANT SELECT ON untold_message TO moderator;
GRANT UPDATE (message_status, new_year_edition) ON untold_message TO moderator;
SQL
} | psql -v pw="$password" -f -

if [[ -n "$password" ]]; then
  umask 077
  printf '%s\n' "$password" > "$pwfile"
  if id ops >/dev/null 2>&1; then chown ops:ops "$pwfile"; fi; chmod 600 "$pwfile"
  echo "moderator password written to $pwfile (readable by ops only)"
fi

# Prove the limits: it can read, change a status or the New Year choice, and nothing else.
check() { local r; r=$(docker compose exec -T -e PGPASSWORD="$(cat "$pwfile")" db \
  psql -h 127.0.0.1 -U moderator -d "$db" -qAt -c "$1" >/dev/null 2>&1 && echo allowed || echo denied); \
  printf '  %-48s %s\n' "$2" "$r"; [[ "$r" == "$3" ]]; }
echo "moderator checks:"
check "SELECT count(*) FROM untold_message" "read letters" allowed
check "BEGIN; UPDATE untold_message SET message_status = message_status WHERE id = (SELECT max(id) FROM untold_message); ROLLBACK;" "change message_status (rolled back)" allowed
check "BEGIN; UPDATE untold_message SET new_year_edition = true WHERE false; ROLLBACK;" "change new_year_edition" allowed
check "BEGIN; UPDATE untold_message SET message = message WHERE false; ROLLBACK;" "change letter text" denied
check "BEGIN; DELETE FROM untold_message WHERE false; ROLLBACK;" "delete letters" denied
check "BEGIN; INSERT INTO untold_message (id) VALUES (-1); ROLLBACK;" "insert letters" denied
check "SELECT count(*) FROM flyway_schema_history" "read other tables" denied
check "BEGIN; CREATE TABLE x (i int); ROLLBACK;" "create tables" denied
echo "moderator ok"
