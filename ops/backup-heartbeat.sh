#!/usr/bin/env bash

# Reports the result of a backup unit to its Healthchecks.io check. Runs from
# ExecStopPost=, where systemd sets SERVICE_RESULT, so it also reports timeouts
# and killed runs. A run that never starts sends nothing, which the check itself
# reports once its grace time passes.

set -Eeuo pipefail

unit=${1:-}
case $unit in
  cherryk-postgres-backup) url=${CHERRYK_HEARTBEAT_LOCAL_BACKUP_URL:-} ;;
  cherryk-postgres-offsite-backup) url=${CHERRYK_HEARTBEAT_OFFSITE_BACKUP_URL:-} ;;
  *)
    echo "Unknown backup unit" >&2
    exit 1
    ;;
esac

# The URL is a secret: anyone who has it can report a false success.
if [[ ! $url =~ ^https://hc-ping\.com/[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$ ]]; then
  echo "Heartbeat URL for $unit is missing or invalid" >&2
  exit 1
fi

if [[ ${SERVICE_RESULT:-} != success ]]; then
  url+=/fail
fi

# --config keeps the URL out of the process list, and the time limits stay well
# below the unit's stop timeout. No output or unit log is attached to the ping.
# Healthchecks.io answers 200 for an unknown or rate-limited check as well, so
# only the exact "OK" body counts as delivered.
if ! response=$(
  printf 'url = "%s"\n' "$url" |
    curl --config - --fail --silent --max-time 10 --retry 2 --retry-max-time 25
) || [[ $response != OK ]]; then
  echo "Heartbeat for $unit was not accepted" >&2
  exit 1
fi
