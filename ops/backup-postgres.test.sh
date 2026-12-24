#!/usr/bin/env bash

set -Eeuo pipefail

repo_root=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
backup_script="$repo_root/ops/backup-postgres.sh"

fail() {
  echo "FAIL: $1" >&2
  exit 1
}

fixture=$(mktemp -d)
trap 'rm -rf "$fixture"' EXIT
mkdir -p "$fixture/bin" "$fixture/backups"

cat > "$fixture/bin/docker" <<'FAKE_DOCKER'
#!/usr/bin/env bash
set -Eeuo pipefail

case "${1:-}" in
  exec)
    printf 'verified backup payload\n'
    ;;
  run)
    if [[ ${FAKE_VALIDATION_FAIL:-0} == 1 ]]; then
      exit 1
    fi
    ;;
  *)
    exit 1
    ;;
esac
FAKE_DOCKER
chmod +x "$fixture/bin/docker"

run_backup() {
  local selected_backup_dir=${1:-"$fixture/backups"}

  PATH="$fixture/bin:$PATH" \
    CHERRYK_POSTGRES_BACKUP_DIR="$selected_backup_dir" \
    CHERRYK_POSTGRES_CONTAINER=cherryk-postgres \
    "$backup_script"
}

run_backup
backup_file=$(find "$fixture/backups" -maxdepth 1 -type f -name 'cherryk-*.dump')
[[ -n $backup_file ]] || fail "verified backup was not retained"
backup_mode=$(stat -c '%a' "$backup_file" 2>/dev/null || stat -f '%Lp' "$backup_file")
[[ $backup_mode == 600 ]] || fail "backup mode is not 600"
grep -qx 'verified backup payload' "$backup_file" || fail "backup payload was not written"

old_backup="$fixture/backups/cherryk-20000101T000000Z.dump"
touch -t 200001010000 "$old_backup"
# With the default 7-day bound, archives older than 4.5 days (108 hours) are pruned,
# so one failed daily run still leaves every archive under 7 days old.
if date -v-1H '+%Y%m%d%H%M.%S' >/dev/null 2>&1; then
  over_prune_age=$(date -v-109H '+%Y%m%d%H%M.%S')
  four_days=$(date -v-96H '+%Y%m%d%H%M.%S')
else
  over_prune_age=$(date --date='109 hours ago' '+%Y%m%d%H%M.%S')
  four_days=$(date --date='96 hours ago' '+%Y%m%d%H%M.%S')
fi
pruned_backup="$fixture/backups/cherryk-over-prune-age.dump"
touch -t "$over_prune_age" "$pruned_backup"
kept_backup="$fixture/backups/cherryk-four-days-old.dump"
touch -t "$four_days" "$kept_backup"
run_backup
[[ ! -e $old_backup ]] || fail "expired backup was not pruned"
[[ ! -e $pruned_backup ]] || fail "backup older than four and a half days was not pruned"
[[ -e $kept_backup ]] || fail "four-day-old backup was pruned"
rm -f "$kept_backup"

# A bound below 3 days would leave no margin for a failed run.
for retention in 0 2 1000 7d; do
  if CHERRYK_POSTGRES_BACKUP_RETENTION_DAYS=$retention run_backup >/dev/null 2>&1; then
    fail "backup retention $retention was accepted"
  fi
done
if find "$fixture/backups" -maxdepth 1 -type f -name '*XXXXXX*' | grep -q .; then
  fail "backup collision suffix was not expanded"
fi

if FAKE_VALIDATION_FAIL=1 run_backup; then
  fail "unverified backup unexpectedly succeeded"
fi
if find "$fixture/backups" -maxdepth 1 -type f -name '.cherryk-postgres.*.dump' | grep -q .; then
  fail "failed validation left a temporary backup"
fi

if run_backup "$fixture/backups/.."; then
  fail "parent-resolving backup directory was accepted"
fi

echo "PostgreSQL backup safety tests passed"
