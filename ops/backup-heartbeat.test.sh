#!/usr/bin/env bash

set -Eeuo pipefail

script_dir=$(cd "$(dirname "$0")" && pwd)
work_dir=$(mktemp -d)
trap 'rm -rf "$work_dir"' EXIT

mkdir "$work_dir/bin"
cat >"$work_dir/bin/curl" <<'FAKE'
#!/usr/bin/env bash
printf '%s\n' "$*" >"$FAKE_CURL_DIR/args"
cat >"$FAKE_CURL_DIR/config"
printf '%s' "${FAKE_CURL_BODY-OK}"
exit "${FAKE_CURL_STATUS:-0}"
FAKE
chmod +x "$work_dir/bin/curl"

local_url=https://hc-ping.com/11111111-1111-4111-8111-111111111111
offsite_url=https://hc-ping.com/22222222-2222-4222-8222-222222222222

fail() {
  echo "$1" >&2
  exit 1
}

run_heartbeat() {
  rm -f "$work_dir/args" "$work_dir/config"
  env -i PATH="$work_dir/bin:$PATH" FAKE_CURL_DIR="$work_dir" \
    CHERRYK_HEARTBEAT_LOCAL_BACKUP_URL="$local_url" \
    CHERRYK_HEARTBEAT_OFFSITE_BACKUP_URL="$offsite_url" \
    "$@" >"$work_dir/output" 2>&1
}

expect_url() {
  [[ $(<"$work_dir/config") == "url = \"$1\"" ]] || fail "Expected a ping to $1"
  if grep -q 'hc-ping' "$work_dir/args" "$work_dir/output"; then
    fail "The heartbeat URL leaked into arguments or logs"
  fi
}

heartbeat=$script_dir/backup-heartbeat.sh

run_heartbeat SERVICE_RESULT=success "$heartbeat" cherryk-postgres-backup
expect_url "$local_url"
# Without these limits a hanging ping would hit the unit's stop timeout, which the
# "-" prefix in the drop-in does not ignore.
for option in '--fail' '--max-time 10' '--retry-max-time 25'; do
  grep -qF -- "$option" "$work_dir/args" || fail "The ping must use $option"
done

run_heartbeat SERVICE_RESULT=success "$heartbeat" cherryk-postgres-offsite-backup
expect_url "$offsite_url"

# Anything other than an explicit success is a failure.
for result in exit-code timeout signal ""; do
  run_heartbeat SERVICE_RESULT="$result" "$heartbeat" cherryk-postgres-backup
  expect_url "$local_url/fail"
done
run_heartbeat "$heartbeat" cherryk-postgres-backup
expect_url "$local_url/fail"

if run_heartbeat SERVICE_RESULT=success FAKE_CURL_STATUS=22 "$heartbeat" cherryk-postgres-backup; then
  fail "An undelivered ping must be reported"
fi
expect_url "$local_url"

for body in "OK (not found)" "OK (rate limited)" ""; do
  if run_heartbeat SERVICE_RESULT=success FAKE_CURL_BODY="$body" "$heartbeat" cherryk-postgres-backup; then
    fail "A ping that no check accepted must be reported"
  fi
  expect_url "$local_url"
done

for bad_url in "" "http://hc-ping.com/11111111-1111-4111-8111-111111111111" \
  "https://example.com/11111111-1111-4111-8111-111111111111" "$local_url/start" \
  "$local_url"$'"\noutput = "/tmp/x'; do
  if run_heartbeat CHERRYK_HEARTBEAT_LOCAL_BACKUP_URL="$bad_url" SERVICE_RESULT=success \
    "$heartbeat" cherryk-postgres-backup; then
    fail "An invalid heartbeat URL must be rejected"
  fi
  [[ ! -e $work_dir/config ]] || fail "An invalid heartbeat URL must not be called"
done

if run_heartbeat SERVICE_RESULT=success "$heartbeat" other-unit; then
  fail "An unknown unit must be rejected"
fi

# A failed ping or a missing URL must never fail the backup itself.
drop_in=$script_dir/cherryk-backup-heartbeat.conf
grep -qFx 'EnvironmentFile=-/opt/cherryk/backup-heartbeat.env' "$drop_in" ||
  fail "The heartbeat environment file must stay optional"
grep -qFx 'ExecStopPost=-/usr/local/sbin/cherryk-backup-heartbeat %p' "$drop_in" ||
  fail "The heartbeat result must stay ignored"

echo "backup heartbeat tests passed"
