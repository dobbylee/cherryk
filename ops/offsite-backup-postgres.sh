#!/usr/bin/env bash

# Encrypts the newest verified local PostgreSQL backup with an age public key and
# uploads it to OCI Object Storage with instance principal authentication. The
# script never deletes remote objects: the bucket lifecycle rule owns retention.

set -Eeuo pipefail

readonly postgres_image='postgres:18.6'
readonly object_prefix='postgres/'
readonly age_header='age-encryption.org/v1'
backup_dir=${CHERRYK_POSTGRES_BACKUP_DIR:-/opt/cherryk/backups/postgres}
oci_namespace=${CHERRYK_OFFSITE_OCI_NAMESPACE:-}
oci_bucket=${CHERRYK_OFFSITE_OCI_BUCKET:-}
oci_region=${CHERRYK_OFFSITE_OCI_REGION:-}
age_recipient=${CHERRYK_OFFSITE_AGE_RECIPIENT:-}
max_age_hours=${CHERRYK_OFFSITE_MAX_BACKUP_AGE_HOURS:-26}
# The 3-day lifecycle rule should delete a copy within about 5 days. This check runs
# once a day, so the limit must stay below 144 hours to fail on day 6, one day
# before the published 7-day expiry.
max_remote_age_hours=${CHERRYK_OFFSITE_MAX_REMOTE_AGE_HOURS:-132}

fail() {
  echo "$1" >&2
  exit 1
}

if [[ $backup_dir != /* || $backup_dir == / || $backup_dir == *"//"* || $backup_dir == *"/../"* || $backup_dir == */.. || $backup_dir == *"/./"* || $backup_dir == */. ]]; then
  fail "Invalid PostgreSQL backup directory"
fi
if [[ -z $oci_namespace ]]; then
  fail "Missing off-host backup Object Storage namespace"
fi
if [[ ! $oci_namespace =~ ^[a-z0-9]{1,64}$ ]]; then
  fail "Invalid off-host backup Object Storage namespace"
fi
if [[ -z $oci_bucket ]]; then
  fail "Missing off-host backup bucket"
fi
if [[ ! $oci_bucket =~ ^[A-Za-z0-9][A-Za-z0-9_.-]{0,255}$ ]]; then
  fail "Invalid off-host backup bucket"
fi
if [[ -z $oci_region ]]; then
  fail "Missing off-host backup region"
fi
if [[ ! $oci_region =~ ^[a-z]{2,}-[a-z]+-[0-9]{1,2}$ ]]; then
  fail "Invalid off-host backup region"
fi
if [[ -z $age_recipient ]]; then
  fail "Missing off-host backup age recipient"
fi
# Only native X25519 age recipients (Bech32, 62 characters) are accepted.
if [[ ! $age_recipient =~ ^age1[02-9ac-hj-np-z]{58}$ ]]; then
  fail "Invalid off-host backup age recipient"
fi
# An older archive plus the lifecycle delay would reach the 7-day expiry.
if [[ ! $max_age_hours =~ ^[1-9][0-9]?$ ]] || ((max_age_hours > 36)); then
  fail "Invalid off-host backup maximum age"
fi
if [[ ! $max_remote_age_hours =~ ^[1-9][0-9]{0,2}$ ]] || ((max_remote_age_hours > 143)); then
  fail "Invalid off-host backup maximum remote age"
fi

missing_tools=()
for tool in age oci docker openssl; do
  if ! command -v "$tool" >/dev/null 2>&1; then
    missing_tools+=("$tool")
  fi
done
if ((${#missing_tools[@]} > 0)); then
  fail "Missing off-host backup tools: ${missing_tools[*]}"
fi

if [[ ! -d $backup_dir || -L $backup_dir ]]; then
  fail "PostgreSQL backup directory does not exist"
fi
backup_dir=$(cd "$backup_dir" && pwd -P)
if [[ $backup_dir == / ]]; then
  fail "Invalid PostgreSQL backup directory"
fi

file_mtime() {
  stat -c '%Y' "$1" 2>/dev/null || stat -f '%m' "$1"
}

# Only names produced by backup-postgres.sh after pg_restore validation qualify.
selected_backup=''
selected_mtime=0
shopt -s nullglob
for candidate in "$backup_dir"/cherryk-*.dump; do
  candidate_name=$(basename "$candidate")
  if [[ ! $candidate_name =~ ^cherryk-[0-9]{8}T[0-9]{6}Z(\.[A-Za-z0-9]+)?\.dump$ ]]; then
    continue
  fi
  if [[ -L $candidate || ! -f $candidate || ! -s $candidate ]]; then
    continue
  fi
  candidate_mtime=$(file_mtime "$candidate")
  if [[ ! $candidate_mtime =~ ^[0-9]+$ ]]; then
    fail "Could not read PostgreSQL backup modification time"
  fi
  if ((candidate_mtime > selected_mtime)); then
    selected_backup=$candidate
    selected_mtime=$candidate_mtime
  fi
done
shopt -u nullglob

if [[ -z $selected_backup ]]; then
  fail "No verified PostgreSQL backup is available"
fi
now=$(date +%s)
if ((now - selected_mtime > max_age_hours * 3600)); then
  fail "Newest PostgreSQL backup is older than ${max_age_hours} hours"
fi

backup_name=$(basename "$selected_backup")
docker run --rm --user 0:0 --network none \
  -v "$backup_dir":/backups:ro \
  "$postgres_image" \
  pg_restore --list "/backups/$backup_name" >/dev/null \
  || fail "PostgreSQL backup failed archive validation"

work_dir=$(mktemp -d "${TMPDIR:-/tmp}/cherryk-offsite.XXXXXX")
cleanup() {
  rm -rf "$work_dir"
}
trap cleanup EXIT
chmod 700 "$work_dir"
encrypted_file="$work_dir/$backup_name.age"

if ! age -r "$age_recipient" -o "$encrypted_file" "$selected_backup"; then
  fail "PostgreSQL backup encryption failed"
fi
if [[ ! -s $encrypted_file ]]; then
  fail "PostgreSQL backup encryption produced no output"
fi
first_line=$(head -n 1 "$encrypted_file" | tr -d '\r')
if [[ $first_line != "$age_header" ]]; then
  fail "PostgreSQL backup encryption produced an unexpected format"
fi

local_size=$(wc -c < "$encrypted_file" | tr -d '[:space:]')
local_md5=$(openssl dgst -md5 -binary "$encrypted_file" | openssl base64 -A)
if [[ ! $local_size =~ ^[1-9][0-9]*$ || ! $local_md5 =~ ^[A-Za-z0-9+/]{22}==$ ]]; then
  fail "Could not measure encrypted PostgreSQL backup"
fi

# Each run gets its own upload prefix: age output is not deterministic, so a retry
# after a partial failure uploads a new object instead of colliding with --no-overwrite.
upload_stamp="$(date -u +%Y%m%dT%H%M%SZ)-$(od -An -N4 -tx1 /dev/urandom | tr -d ' \n')"
if [[ ! $upload_stamp =~ ^[0-9]{8}T[0-9]{6}Z-[0-9a-f]{8}$ ]]; then
  fail "Could not generate off-host backup upload prefix"
fi
object_name="$object_prefix$upload_stamp/$backup_name.age"
oci_common=(--auth instance_principal --region "$oci_region")

# A single-part upload keeps the server-side Content-MD5 check and needs only
# OBJECT_CREATE; --no-overwrite and the missing OBJECT_OVERWRITE grant protect
# existing objects.
if ! oci "${oci_common[@]}" os object put \
  --namespace "$oci_namespace" \
  --bucket-name "$oci_bucket" \
  --name "$object_name" \
  --file "$encrypted_file" \
  --content-md5 "$local_md5" \
  --no-multipart \
  --no-overwrite >/dev/null; then
  fail "Off-host PostgreSQL backup upload failed"
fi

remote_field() {
  oci "${oci_common[@]}" os object list \
    --namespace "$oci_namespace" \
    --bucket-name "$oci_bucket" \
    --prefix "$object_name" \
    --fields name,size,md5 \
    --query "data[?name=='$object_name'] | [0].$1" \
    --raw-output
}

remote_size=$(remote_field size) || fail "Off-host PostgreSQL backup verification failed"
remote_md5=$(remote_field md5) || fail "Off-host PostgreSQL backup verification failed"
remote_size=$(printf '%s' "$remote_size" | tr -d '[:space:]')
remote_md5=$(printf '%s' "$remote_md5" | tr -d '[:space:]')

if [[ -z $remote_size || $remote_size == null ]]; then
  fail "Off-host PostgreSQL backup object was not found"
fi
if [[ $remote_size != "$local_size" ]]; then
  fail "Off-host PostgreSQL backup size mismatch"
fi
if [[ $remote_md5 != "$local_md5" ]]; then
  fail "Off-host PostgreSQL backup checksum mismatch"
fi

# Retention is enforced by the bucket lifecycle rule; fail loudly if it stops working.
oldest_created=$(oci "${oci_common[@]}" os object list \
  --namespace "$oci_namespace" \
  --bucket-name "$oci_bucket" \
  --prefix "$object_prefix" \
  --all \
  --fields name,timeCreated \
  --query 'sort_by(data, &"time-created")[0]."time-created"' \
  --raw-output) || fail "Off-host PostgreSQL backup retention check failed"
oldest_created=$(printf '%s' "$oldest_created" | tr -d '[:space:]')
if [[ ! $oldest_created =~ ^([0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2})(\.[0-9]+)?\+00:00$ ]]; then
  fail "Off-host PostgreSQL backup retention check returned an unexpected time"
fi
oldest_utc=${BASH_REMATCH[1]}
oldest_epoch=$(date -u -d "$oldest_utc" +%s 2>/dev/null \
  || date -j -u -f '%Y-%m-%dT%H:%M:%S' "$oldest_utc" +%s 2>/dev/null) \
  || fail "Off-host PostgreSQL backup retention check returned an unexpected time"
if (($(date +%s) - oldest_epoch > max_remote_age_hours * 3600)); then
  fail "Off-host PostgreSQL backup older than ${max_remote_age_hours} hours remains; check the bucket lifecycle rule"
fi

printf 'Off-host PostgreSQL backup verified: oci://%s@%s/%s (%s bytes)\n' \
  "$oci_bucket" "$oci_namespace" "$object_name" "$local_size"
