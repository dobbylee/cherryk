#!/usr/bin/env bash

set -Eeuo pipefail

repo_root=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
offsite_script="$repo_root/ops/offsite-backup-postgres.sh"

fail() {
  echo "FAIL: $1" >&2
  exit 1
}

fixture=$(mktemp -d)
trap 'rm -rf "$fixture"' EXIT
mkdir -p "$fixture/bin" "$fixture/sys" "$fixture/backups" "$fixture/tmp" "$fixture/store"

# Hermetic PATH: system tools are linked individually so real age/oci/docker
# installations can never satisfy or bypass a missing-tool check.
for tool in bash cat cp date dirname basename find head mkdir mktemp openssl rm sed \
  sleep stat tr wc grep chmod touch od; do
  tool_path=$(command -v "$tool") || fail "test prerequisite missing: $tool"
  ln -s "$tool_path" "$fixture/sys/$tool"
done

cat > "$fixture/bin/docker" <<'FAKE_DOCKER'
#!/usr/bin/env bash
set -Eeuo pipefail
printf 'docker %s\n' "$*" >> "$FAKE_LOG"
case "${1:-}" in
  run)
    [[ ${FAKE_VALIDATION_FAIL:-0} != 1 ]]
    ;;
  *)
    exit 1
    ;;
esac
FAKE_DOCKER

cat > "$fixture/bin/age" <<'FAKE_AGE'
#!/usr/bin/env bash
set -Eeuo pipefail
recipient='' output='' input=''
while (($# > 0)); do
  case $1 in
    -r) recipient=$2; shift 2 ;;
    -o) output=$2; shift 2 ;;
    *) input=$1; shift ;;
  esac
done
printf 'age-output %s\n' "$output" >> "$FAKE_LOG"
[[ -n $recipient && -n $output && -f $input ]] || exit 2
case ${FAKE_AGE_MODE:-ok} in
  fail) printf 'partial' > "$output"; exit 1 ;;
  empty) : > "$output" ;;
  plaintext) cat "$input" > "$output" ;;
  *) { printf 'age-encryption.org/v1\n-> X25519 fake\n'; od -An -tx1 "$input"; } > "$output" ;;
esac
FAKE_AGE

cat > "$fixture/bin/oci" <<'FAKE_OCI'
#!/usr/bin/env bash
set -Eeuo pipefail
printf 'oci %s\n' "$*" >> "$FAKE_LOG"
args=("$@")
[[ ${args[0]} == --auth && ${args[1]} == instance_principal ]] || exit 3
[[ ${args[2]} == --region ]] || exit 3
[[ ${args[4]} == os && ${args[5]} == object ]] || exit 3
action=${args[6]}
name='' file='' query='' prefix='' fields='' content_md5='' all=false no_overwrite=false
for ((i = 7; i < ${#args[@]}; i++)); do
  case ${args[i]} in
    --name) name=${args[i + 1]} ;;
    --file) file=${args[i + 1]} ;;
    --query) query=${args[i + 1]} ;;
    --prefix) prefix=${args[i + 1]} ;;
    --fields) fields=${args[i + 1]} ;;
    --content-md5) content_md5=${args[i + 1]} ;;
    --all) all=true ;;
    --no-overwrite) no_overwrite=true ;;
  esac
done
store_path() {
  printf '%s/%s' "$FAKE_OCI_STORE" "$(printf '%s' "$1" | tr '/' '_')"
}
case $action in
  put)
    [[ ${FAKE_OCI_PUT_FAIL:-0} != 1 ]] || exit 1
    [[ $no_overwrite == true ]] || exit 6
    # Object Storage rejects a body whose MD5 differs from Content-MD5.
    [[ $content_md5 == "$(openssl dgst -md5 -binary "$file" | openssl base64 -A)" ]] || exit 7
    [[ ! -e $(store_path "$name") ]] || exit 8
    [[ ${FAKE_OCI_PUT_NOOP:-0} == 1 ]] || cp "$file" "$(store_path "$name")"
    ;;
  list)
    if [[ $query == "sort_by(data, &\"time-created\")[0].\"time-created\"" ]]; then
      [[ $all == true && $prefix == postgres/ && $fields == *timeCreated* ]] || exit 4
      printf '%s\n' "${FAKE_OCI_OLDEST:-$(date -u '+%Y-%m-%dT%H:%M:%S').123000+00:00}"
      exit 0
    fi
    [[ $fields == *size* && $fields == *md5* ]] || exit 4
    [[ $query =~ ^data\[\?name==\'([^\']+)\'\]\ \|\ \[0\]\.(size|md5)$ ]] || exit 4
    queried=${BASH_REMATCH[1]}
    field=${BASH_REMATCH[2]}
    [[ $prefix == "$queried" ]] || exit 4
    stored=$(store_path "$queried")
    # A missing object yields "null" or, depending on the CLI version, no output.
    [[ -f $stored ]] || { [[ ${FAKE_OCI_MISSING:-null} == empty ]] || printf 'null\n'; exit 0; }
    case $field in
      size) printf '%s\n' "${FAKE_OCI_SIZE:-$(wc -c < "$stored" | tr -d ' ')}" ;;
      md5) printf '%s\n' "${FAKE_OCI_MD5:-$(openssl dgst -md5 -binary "$stored" | openssl base64 -A)}" ;;
    esac
    ;;
  *)
    exit 5
    ;;
esac
FAKE_OCI
chmod +x "$fixture/bin/docker" "$fixture/bin/age" "$fixture/bin/oci"

recipient="age1$(printf 'q%.0s' {1..58})"
readonly recipient
readonly payload='private learner payload marker'

reset_state() {
  rm -rf "${fixture:?}/backups" "$fixture/store" "$fixture/tmp"
  mkdir -p "$fixture/backups" "$fixture/store" "$fixture/tmp"
  : > "$fixture/log"
}

new_backup() {
  local name=$1
  printf '%s %s\n' "$payload" "$name" > "$fixture/backups/$name"
  chmod 600 "$fixture/backups/$name"
}

run_offsite() {
  env -i \
    PATH="${TEST_PATH:-$fixture/bin:$fixture/sys}" \
    TMPDIR="$fixture/tmp" \
    FAKE_LOG="$fixture/log" \
    FAKE_OCI_STORE="$fixture/store" \
    CHERRYK_POSTGRES_BACKUP_DIR="$fixture/backups" \
    CHERRYK_OFFSITE_OCI_NAMESPACE=cherryktenancy \
    CHERRYK_OFFSITE_OCI_BUCKET=cherryk-postgres-offsite \
    CHERRYK_OFFSITE_OCI_REGION=ap-chuncheon-1 \
    CHERRYK_OFFSITE_AGE_RECIPIENT="$recipient" \
    "$@" \
    "$fixture/sys/bash" "$offsite_script" > "$fixture/out" 2>&1
}

expect_failure() {
  local description=$1
  shift
  if run_offsite "$@"; then
    fail "$description unexpectedly succeeded"
  fi
  if grep -q "$payload" "$fixture/out"; then
    fail "$description printed backup content"
  fi
  if [[ -n $(find "$fixture/tmp" -mindepth 1) ]]; then
    fail "$description left encrypted temporary files"
  fi
}

hours_ago() {
  if date -v-"$1"H '+%Y%m%d%H%M.%S' >/dev/null 2>&1; then
    date -v-"$1"H '+%Y%m%d%H%M.%S'
  else
    date --date="$1 hours ago" '+%Y%m%d%H%M.%S'
  fi
}

iso_hours_ago() {
  if date -u -v-"$1"H '+%Y-%m-%dT%H:%M:%S' >/dev/null 2>&1; then
    date -u -v-"$1"H '+%Y-%m-%dT%H:%M:%S.000000+00:00'
  else
    date -u --date="$1 hours ago" '+%Y-%m-%dT%H:%M:%S.000000+00:00'
  fi
}

assert_no_upload() {
  if grep -q ' os object put ' "$fixture/log"; then
    fail "$1 attempted an upload"
  fi
}

# Success: newest verified backup is encrypted, uploaded once, and verified.
reset_state
new_backup cherryk-20261223T183000Z.dump
touch -t "$(hours_ago 2)" "$fixture/backups/cherryk-20261223T183000Z.dump"
new_backup cherryk-20261224T183000Z.dump
new_backup cherryk-notatimestamp.dump
touch -t "$(hours_ago 1)" "$fixture/backups/cherryk-20261224T183000Z.dump"
run_offsite || { cat "$fixture/out" >&2; fail "off-host backup failed"; }
grep -Eq '^Off-host PostgreSQL backup verified: oci://cherryk-postgres-offsite@cherryktenancy/postgres/[0-9]{8}T[0-9]{6}Z-[0-9a-f]{8}/cherryk-20261224T183000Z\.dump\.age \([0-9]+ bytes\)$' "$fixture/out" \
  || fail "newest backup was not reported as verified"
[[ $(find "$fixture/store" -type f | wc -l | tr -d ' ') == 1 ]] || fail "unexpected number of uploads"
stored=$(find "$fixture/store" -type f -name 'postgres_*Z-*_cherryk-20261224T183000Z.dump.age')
[[ -n $stored ]] || fail "newest backup was not uploaded"
[[ $(head -n 1 "$stored") == age-encryption.org/v1 ]] || fail "uploaded object is not age encrypted"
if grep -q "$payload" "$stored"; then
  fail "uploaded object contains plaintext"
fi
put_line=$(grep ' os object put ' "$fixture/log")
for expected in '--auth instance_principal' '--region ap-chuncheon-1' '--namespace cherryktenancy' \
  '--bucket-name cherryk-postgres-offsite' '--no-multipart' '--no-overwrite' '--content-md5 '; do
  [[ $put_line == *"$expected"* ]] || fail "upload is missing $expected"
done
grep -Eq "^docker run --rm --user 0:0 --network none -v /[^ ]*/backups:/backups:ro postgres:18\.6 pg_restore --list /backups/cherryk-20261224T183000Z\.dump$" "$fixture/log" \
  || fail "selected backup was not revalidated"
if grep -Eq ' (delete|bulk-delete|rm) ' "$fixture/log"; then
  fail "off-host backup attempted a deletion"
fi
encrypted_path=$(sed -n 's/^age-output //p' "$fixture/log")
[[ -n $encrypted_path && ! -e $encrypted_path ]] || fail "encrypted temporary file was not removed"
if [[ -n $(find "$fixture/tmp" -mindepth 1) ]]; then
  fail "successful run left temporary files"
fi
[[ -f "$fixture/backups/cherryk-20261224T183000Z.dump" ]] || fail "local backup was modified"
if grep -q "$payload" "$fixture/out"; then
  fail "successful run printed backup content"
fi

# Missing or invalid configuration fails before any tool is used.
for variable in CHERRYK_OFFSITE_OCI_NAMESPACE CHERRYK_OFFSITE_OCI_BUCKET CHERRYK_OFFSITE_OCI_REGION \
  CHERRYK_OFFSITE_AGE_RECIPIENT; do
  reset_state
  new_backup cherryk-20261224T183000Z.dump
  expect_failure "missing $variable" "$variable="
  grep -q '^Missing ' "$fixture/out" || fail "missing $variable was not reported"
  [[ ! -s "$fixture/log" ]] || fail "missing $variable invoked tools"
done
for invalid in \
  'CHERRYK_OFFSITE_OCI_NAMESPACE=Upper' \
  'CHERRYK_OFFSITE_OCI_NAMESPACE=name space' \
  'CHERRYK_OFFSITE_OCI_BUCKET=bucket/other' \
  'CHERRYK_OFFSITE_OCI_BUCKET=-bucket' \
  "CHERRYK_OFFSITE_OCI_BUCKET=bucket'quote" \
  'CHERRYK_OFFSITE_OCI_REGION=ap-chuncheon' \
  'CHERRYK_OFFSITE_AGE_RECIPIENT=age1short' \
  "CHERRYK_OFFSITE_AGE_RECIPIENT=age1$(printf 'b%.0s' {1..58})" \
  'CHERRYK_OFFSITE_AGE_RECIPIENT=ssh-ed25519 AAAA' \
  'CHERRYK_OFFSITE_MAX_BACKUP_AGE_HOURS=0' \
  'CHERRYK_OFFSITE_MAX_BACKUP_AGE_HOURS=1h' \
  'CHERRYK_OFFSITE_MAX_BACKUP_AGE_HOURS=37' \
  "CHERRYK_POSTGRES_BACKUP_DIR=$fixture/backups/.." \
  "CHERRYK_POSTGRES_BACKUP_DIR=$fixture/backups/." \
  'CHERRYK_POSTGRES_BACKUP_DIR=relative/backups' \
  'CHERRYK_POSTGRES_BACKUP_DIR=/'; do
  reset_state
  new_backup cherryk-20261224T183000Z.dump
  expect_failure "invalid ${invalid%%=*}" "$invalid"
  [[ ! -s "$fixture/log" ]] || fail "invalid ${invalid%%=*} invoked tools"
done

# Missing tools fail closed.
for tool in age oci docker; do
  reset_state
  new_backup cherryk-20261224T183000Z.dump
  rm -rf "$fixture/partial-bin"
  mkdir "$fixture/partial-bin"
  for fake in docker age oci; do
    [[ $fake == "$tool" ]] || ln -s "$fixture/bin/$fake" "$fixture/partial-bin/$fake"
  done
  TEST_PATH="$fixture/partial-bin:$fixture/sys" expect_failure "missing $tool"
  grep -q "Missing off-host backup tools: $tool" "$fixture/out" || fail "missing $tool was not reported"
  assert_no_upload "missing $tool"
done
reset_state
new_backup cherryk-20261224T183000Z.dump
rm -rf "$fixture/sys-no-openssl"
mkdir -p "$fixture/sys-no-openssl"
for linked in "$fixture/sys"/*; do
  [[ $(basename "$linked") == openssl ]] || ln -s "$(readlink "$linked")" "$fixture/sys-no-openssl/$(basename "$linked")"
done
TEST_PATH="$fixture/bin:$fixture/sys-no-openssl" expect_failure "missing openssl"
assert_no_upload "missing openssl"

# Missing, stale, and unverified local backups fail before upload.
reset_state
expect_failure "empty backup directory"
grep -q 'No verified PostgreSQL backup is available' "$fixture/out" || fail "missing backup was not reported"
reset_state
new_backup cherryk-20261224T183000Z.dump
expect_failure "missing backup directory" "CHERRYK_POSTGRES_BACKUP_DIR=$fixture/does-not-exist"
reset_state
new_backup cherryk-20261224T183000Z.dump
touch -t "$(hours_ago 27)" "$fixture/backups/cherryk-20261224T183000Z.dump"
expect_failure "stale backup"
grep -q 'older than 26 hours' "$fixture/out" || fail "stale backup was not reported"
assert_no_upload "stale backup"
reset_state
ln -s /dev/null "$fixture/backups/cherryk-20261224T183000Z.dump"
expect_failure "symlinked backup"
assert_no_upload "symlinked backup"
reset_state
: > "$fixture/backups/cherryk-20261224T183000Z.dump"
expect_failure "empty backup file"
assert_no_upload "empty backup file"
reset_state
new_backup cherryk-20261224T183000Z.dump
expect_failure "unverifiable backup" FAKE_VALIDATION_FAIL=1
assert_no_upload "unverifiable backup"

# Encryption failures never upload and always remove the temporary output.
for mode in fail empty plaintext; do
  reset_state
  new_backup cherryk-20261224T183000Z.dump
  expect_failure "encryption $mode" "FAKE_AGE_MODE=$mode"
  assert_no_upload "encryption $mode"
done

# Upload and verification failures are reported and clean up.
reset_state
new_backup cherryk-20261224T183000Z.dump
expect_failure "upload failure" FAKE_OCI_PUT_FAIL=1
grep -q 'upload failed' "$fixture/out" || fail "upload failure was not reported"
reset_state
new_backup cherryk-20261224T183000Z.dump
expect_failure "missing remote object" FAKE_OCI_PUT_NOOP=1
grep -q 'object was not found' "$fixture/out" || fail "missing remote object was not reported"
reset_state
new_backup cherryk-20261224T183000Z.dump
expect_failure "missing remote object without output" FAKE_OCI_PUT_NOOP=1 FAKE_OCI_MISSING=empty
grep -q 'object was not found' "$fixture/out" || fail "missing remote object without output was not reported"
reset_state
new_backup cherryk-20261224T183000Z.dump
expect_failure "size mismatch" FAKE_OCI_SIZE=1
grep -q 'size mismatch' "$fixture/out" || fail "size mismatch was not reported"
reset_state
new_backup cherryk-20261224T183000Z.dump
expect_failure "checksum mismatch" 'FAKE_OCI_MD5=AAAAAAAAAAAAAAAAAAAAAA=='
grep -q 'checksum mismatch' "$fixture/out" || fail "checksum mismatch was not reported"
[[ -f "$fixture/backups/cherryk-20261224T183000Z.dump" ]] || fail "failed upload removed the local backup"

# A retry uploads a fresh object instead of colliding with the earlier upload.
reset_state
new_backup cherryk-20261224T183000Z.dump
run_offsite || fail "first upload failed"
run_offsite || { cat "$fixture/out" >&2; fail "retry after an earlier upload failed"; }
[[ $(find "$fixture/store" -type f | wc -l | tr -d ' ') == 2 ]] || fail "retry did not create a separate object"

# Lifecycle failures surface as unit failures.
reset_state
new_backup cherryk-20261224T183000Z.dump
expect_failure "expired remote object" 'FAKE_OCI_OLDEST=2000-01-01T00:00:00.000000+00:00'
grep -q 'check the bucket lifecycle rule' "$fixture/out" || fail "expired remote object was not reported"
for bad_time in null '2026-12-24 00:00:00' '2026-12-24T00:00:00+09:00'; do
  reset_state
  new_backup cherryk-20261224T183000Z.dump
  expect_failure "unexpected remote time $bad_time" "FAKE_OCI_OLDEST=$bad_time"
done
# The daily check must fail on day 6, a day before the published 7-day expiry.
reset_state
new_backup cherryk-20261224T183000Z.dump
expect_failure "six-day-old remote object" "FAKE_OCI_OLDEST=$(iso_hours_ago 144)"
grep -q 'check the bucket lifecycle rule' "$fixture/out" || fail "six-day-old remote object was not reported"
reset_state
new_backup cherryk-20261224T183000Z.dump
run_offsite "FAKE_OCI_OLDEST=$(iso_hours_ago 120)" \
  || { cat "$fixture/out" >&2; fail "five-day-old remote object failed the retention check"; }
reset_state
new_backup cherryk-20261224T183000Z.dump
expect_failure "remote age limit of six days or more" CHERRYK_OFFSITE_MAX_REMOTE_AGE_HOURS=144
assert_no_upload "remote age limit of six days or more"

echo "Off-host PostgreSQL backup tests passed"
