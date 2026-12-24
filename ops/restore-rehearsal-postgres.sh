#!/usr/bin/env bash

# Restores a CherryK PostgreSQL backup into a disposable postgres:18.6 container
# with no network, reports the Flyway version and table row counts, and removes
# the container, its volume, and any decrypted temporary file.
#
# Usage:
#   restore-rehearsal-postgres.sh <backup.dump>
#   restore-rehearsal-postgres.sh <backup.dump.age> --identity <age-identity-file>

set -Eeuo pipefail

readonly postgres_image='postgres:18.6'
readonly name_prefix='cherryk-restore-rehearsal-'
readonly rehearsal_user='cherryk_rehearsal'
readonly rehearsal_db='cherryk'
ready_timeout=${CHERRYK_RESTORE_READY_TIMEOUT_SECONDS:-120}
started_at=$SECONDS

usage() {
  echo "Usage: $0 <backup.dump> | <backup.dump.age> --identity <age-identity-file>" >&2
  exit 2
}

fail() {
  echo "$1" >&2
  exit 1
}

backup_file=''
identity_file=''
while (($# > 0)); do
  case $1 in
    --identity)
      (($# >= 2)) || usage
      identity_file=$2
      shift 2
      ;;
    -*)
      usage
      ;;
    *)
      [[ -z $backup_file ]] || usage
      backup_file=$1
      shift
      ;;
  esac
done
[[ -n $backup_file ]] || usage

if [[ ! $ready_timeout =~ ^[1-9][0-9]{0,3}$ ]]; then
  fail "Invalid restore readiness timeout"
fi
if [[ -L $backup_file || ! -f $backup_file || ! -s $backup_file ]]; then
  fail "Backup file is not a non-empty regular file"
fi

encrypted=false
case $backup_file in
  *.dump.age) encrypted=true ;;
  *.dump) ;;
  *) fail "Backup file must end in .dump or .dump.age" ;;
esac

file_mode() {
  stat -c '%a' "$1" 2>/dev/null || stat -f '%Lp' "$1"
}

if [[ $encrypted == true ]]; then
  [[ -n $identity_file ]] || fail "Encrypted backup requires --identity"
  if [[ -L $identity_file || ! -f $identity_file || ! -r $identity_file ]]; then
    fail "Identity file is not a readable regular file"
  fi
  identity_mode=$(file_mode "$identity_file")
  if [[ ! $identity_mode =~ ^[4-7]00$ ]]; then
    fail "Identity file must not be accessible by group or others"
  fi
elif [[ -n $identity_file ]]; then
  fail "--identity is only valid for .dump.age backups"
fi

required_tools=(docker)
[[ $encrypted == false ]] || required_tools+=(age)
for tool in "${required_tools[@]}"; do
  command -v "$tool" >/dev/null 2>&1 || fail "Missing restore rehearsal tool: $tool"
done

if [[ -n ${CHERRYK_RESTORE_REHEARSAL_ID:-} ]]; then
  rehearsal_id=$CHERRYK_RESTORE_REHEARSAL_ID
else
  rehearsal_id="$(date -u +%Y%m%dt%H%M%Sz)-$(od -An -N4 -tx1 /dev/urandom | tr -d ' \n')"
fi
if [[ ! $rehearsal_id =~ ^[a-z0-9][a-z0-9-]{0,40}$ ]]; then
  fail "Invalid restore rehearsal id"
fi
container_name="$name_prefix$rehearsal_id"
volume_name="$name_prefix$rehearsal_id"
# Resources carry this run's token; cleanup removes only resources whose label
# matches it, so a concurrently created resource with the same name is never touched.
run_token=$(od -An -N16 -tx1 /dev/urandom | tr -d ' \n')
if [[ ! $run_token =~ ^[0-9a-f]{32}$ ]]; then
  fail "Could not generate restore rehearsal token"
fi
readonly token_label='cherryk.restore-rehearsal.run'

work_dir=''

owned_by_run() {
  local kind=$1 name=$2 labels_field label
  if [[ $kind == container ]]; then
    labels_field='.Config.Labels'
  else
    labels_field='.Labels'
  fi
  label=$(docker "$kind" inspect --format "{{ index $labels_field \"$token_label\" }}" "$name" 2>/dev/null) \
    || return 1
  [[ $label == "$run_token" ]]
}

cleanup() {
  local status=$?
  local cleanup_failed=false
  trap - EXIT
  # A second signal must not interrupt the removal of restored data.
  trap '' INT TERM
  if owned_by_run container "$container_name"; then
    docker rm -f -v "$container_name" >/dev/null 2>&1 || cleanup_failed=true
  fi
  if owned_by_run volume "$volume_name"; then
    docker volume rm "$volume_name" >/dev/null 2>&1 || cleanup_failed=true
  fi
  if [[ -n $work_dir ]]; then
    rm -rf "$work_dir" || cleanup_failed=true
  fi
  if [[ $cleanup_failed == true ]]; then
    echo "Restore rehearsal cleanup failed; remove container and volume $container_name and ${work_dir:-any decrypted temporary directory} manually" >&2
    ((status != 0)) || status=1
  fi
  exit "$status"
}
trap cleanup EXIT
trap 'exit 130' INT TERM

# Never reuse or replace an existing container or volume.
if docker container inspect "$container_name" >/dev/null 2>&1; then
  fail "Restore rehearsal container already exists"
fi
if docker volume inspect "$volume_name" >/dev/null 2>&1; then
  fail "Restore rehearsal volume already exists"
fi

restore_input=$backup_file
if [[ $encrypted == true ]]; then
  work_dir=$(mktemp -d "${TMPDIR:-/tmp}/cherryk-restore.XXXXXX")
  chmod 700 "$work_dir"
  restore_input="$work_dir/restore.dump"
  (umask 077 && age -d -i "$identity_file" -o "$restore_input" "$backup_file") \
    || fail "Backup decryption failed"
  [[ -s $restore_input ]] || fail "Backup decryption produced no output"
fi

docker volume create \
  --label cherryk.restore-rehearsal=true \
  --label "$token_label=$run_token" \
  "$volume_name" >/dev/null \
  || fail "Could not create restore rehearsal volume"
# docker volume create returns an existing volume with the same name.
owned_by_run volume "$volume_name" || fail "Restore rehearsal volume already exists"
docker run -d \
  --name "$container_name" \
  --label cherryk.restore-rehearsal=true \
  --label "$token_label=$run_token" \
  --network none \
  -e POSTGRES_USER="$rehearsal_user" \
  -e POSTGRES_DB="$rehearsal_db" \
  -e POSTGRES_HOST_AUTH_METHOD=trust \
  -v "$volume_name":/var/lib/postgresql \
  "$postgres_image" >/dev/null \
  || fail "Could not start restore rehearsal container"

# The image's init server listens only on the Unix socket, so a TCP check on
# loopback waits for the final server.
ready_deadline=$((SECONDS + ready_timeout))
until docker exec "$container_name" \
  pg_isready -q -h 127.0.0.1 -U "$rehearsal_user" -d "$rehearsal_db" >/dev/null 2>&1; do
  if ((SECONDS >= ready_deadline)); then
    fail "Restore rehearsal database did not become ready"
  fi
  sleep 1
done

restore_started_at=$SECONDS
# pg_restore diagnostics can quote row data, so they are not printed.
if ! docker exec -i "$container_name" \
  pg_restore -U "$rehearsal_user" -d "$rehearsal_db" \
  --no-owner --no-acl --exit-on-error --single-transaction \
  < "$restore_input" >/dev/null 2>&1; then
  fail "pg_restore failed; repeat in an isolated environment to inspect diagnostics"
fi
restore_seconds=$((SECONDS - restore_started_at))

flyway_version=$(docker exec "$container_name" \
  psql -X -At -v ON_ERROR_STOP=1 -U "$rehearsal_user" -d "$rehearsal_db" \
  -c "SELECT version FROM public.flyway_schema_history WHERE success AND version IS NOT NULL ORDER BY installed_rank DESC LIMIT 1") \
  || fail "Could not read Flyway history from restored database"
flyway_version=$(printf '%s' "$flyway_version" | tr -d '[:space:]')
if [[ ! $flyway_version =~ ^[0-9][0-9._]*$ ]]; then
  fail "Restored database has no successful Flyway migration"
fi

table_counts=$(docker exec -i "$container_name" \
  psql -X -At -F $'\t' -v ON_ERROR_STOP=1 -U "$rehearsal_user" -d "$rehearsal_db" <<'SQL'
SELECT format('SELECT %L, count(*) FROM %I.%I', table_name, table_schema, table_name)
FROM information_schema.tables
WHERE table_schema = 'public' AND table_type = 'BASE TABLE'
ORDER BY table_name
\gexec
SQL
) || fail "Could not count restored table rows"
if [[ -z $table_counts ]]; then
  fail "Restored database has no tables"
fi

printf 'Restore rehearsal succeeded for %s\n' "$(basename "$backup_file")"
printf 'Flyway version: %s\n' "$flyway_version"
printf 'Table row counts:\n'
while IFS=$'\t' read -r table_name row_count; do
  printf '  %-32s %s\n' "$table_name" "$row_count"
done <<< "$table_counts"
printf 'Restore elapsed: %ss (pg_restore %ss)\n' "$((SECONDS - started_at))" "$restore_seconds"
