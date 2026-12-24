#!/usr/bin/env bash

set -Eeuo pipefail

repo_root=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
restore_script="$repo_root/ops/restore-rehearsal-postgres.sh"

fail() {
  echo "FAIL: $1" >&2
  exit 1
}

fixture=$(mktemp -d)
trap 'rm -rf "$fixture"' EXIT
mkdir -p "$fixture/bin" "$fixture/sys"

for tool in bash basename cat cp date find head mkdir mktemp od rm sleep stat tr wc grep chmod; do
  tool_path=$(command -v "$tool") || fail "test prerequisite missing: $tool"
  ln -s "$tool_path" "$fixture/sys/$tool"
done

# Fake Docker keeps containers and volumes as files labelled with their run token.
cat > "$fixture/bin/docker" <<'FAKE_DOCKER'
#!/usr/bin/env bash
set -Eeuo pipefail
printf 'docker %s\n' "$*" >> "$FAKE_LOG"
state=$FAKE_DOCKER_STATE
labels_of() {
  local token=''
  while (($# > 0)); do
    case $1 in
      --label)
        [[ $2 != cherryk.restore-rehearsal.run=* ]] || token=${2#*=}
        shift 2
        ;;
      *) shift ;;
    esac
  done
  printf '%s' "$token"
}
inspect() {
  local dir=$1
  shift
  local name=${*: -1}
  [[ -f "$state/$dir/$name" ]] || exit 1
  cat "$state/$dir/$name"
  printf '\n'
}
case $1 in
  container)
    [[ $2 == inspect ]] || exit 9
    inspect containers "${@:3}"
    ;;
  volume)
    case $2 in
      inspect) inspect volumes "${@:3}" ;;
      create)
        name=${*: -1}
        [[ ${FAKE_VOLUME_CREATE_FAIL:-0} != 1 ]] || exit 1
        [[ ${FAKE_VOLUME_RACE:-0} != 1 ]] || printf 'someone-else' > "$state/volumes/$name"
        # Real Docker returns an existing volume instead of failing.
        [[ -f "$state/volumes/$name" ]] || labels_of "${@:3}" > "$state/volumes/$name"
        ;;
      rm)
        [[ -f "$state/volumes/$3" ]] || exit 1
        [[ ! -f "$state/containers/$3" ]] || exit 1
        rm -f "$state/volumes/$3"
        ;;
      *) exit 9 ;;
    esac
    ;;
  run)
    shift
    name='' args=("$@")
    for ((i = 0; i < ${#args[@]}; i++)); do
      [[ ${args[i]} != --name ]] || name=${args[i + 1]}
    done
    [[ -n $name && ! -f "$state/containers/$name" ]] || exit 125
    labels_of "$@" > "$state/containers/$name"
    printf '%s\n' "$*" > "$state/run-args"
    [[ ${FAKE_RUN_FAIL:-0} != 1 ]] || exit 125
    ;;
  rm)
    name=${*: -1}
    [[ -f "$state/containers/$name" ]] || exit 1
    rm -f "$state/containers/$name"
    ;;
  exec)
    shift
    [[ $1 != -i ]] || shift
    [[ -f "$state/containers/$1" ]] || exit 1
    shift
    case $1 in
      pg_isready) [[ ${FAKE_NOT_READY:-0} != 1 ]] ;;
      pg_restore)
        cat > "$state/restored"
        [[ ${FAKE_RESTORE_FAIL:-0} != 1 ]] || { echo "COPY users line 1: $(cat "$state/restored")" >&2; exit 1; }
        ;;
      psql)
        if [[ $* == *flyway_schema_history* ]]; then
          printf '%s\n' "${FAKE_FLYWAY_VERSION-10}"
        else
          cat > /dev/null
          printf 'learning_activities\t3\nusers\t2\n'
        fi
        ;;
      *) exit 9 ;;
    esac
    ;;
  *) exit 9 ;;
esac
FAKE_DOCKER

cat > "$fixture/bin/age" <<'FAKE_AGE'
#!/usr/bin/env bash
set -Eeuo pipefail
identity='' output='' input='' decrypt=false
while (($# > 0)); do
  case $1 in
    -d) decrypt=true; shift ;;
    -i) identity=$2; shift 2 ;;
    -o) output=$2; shift 2 ;;
    *) input=$1; shift ;;
  esac
done
printf 'age-output %s\n' "$output" >> "$FAKE_LOG"
[[ $decrypt == true && -f $identity && -n $output && -f $input ]] || exit 2
if [[ ${FAKE_AGE_FAIL:-0} == 1 ]]; then
  printf 'partial plaintext' > "$output"
  exit 1
fi
printf 'decrypted dump of %s\n' "$(basename "$input")" > "$output"
FAKE_AGE
chmod +x "$fixture/bin/docker" "$fixture/bin/age"

reset_state() {
  rm -rf "${fixture:?}/state" "$fixture/tmp" "$fixture/input"
  mkdir -p "$fixture/state/containers" "$fixture/state/volumes" "$fixture/tmp" "$fixture/input"
  : > "$fixture/log"
  printf 'plain dump\n' > "$fixture/input/cherryk-20261224T183000Z.dump"
  printf 'age-encryption.org/v1\nciphertext\n' > "$fixture/input/cherryk-20261224T183000Z.dump.age"
  printf 'AGE-SECRET-KEY-FAKE\n' > "$fixture/input/identity.txt"
  chmod 600 "$fixture/input/identity.txt"
}

run_restore() {
  local -a settings=()
  while (($# > 0)) && [[ $1 == *=* && $1 != -* ]]; do
    settings+=("$1")
    shift
  done
  env -i \
    PATH="${TEST_PATH:-$fixture/bin:$fixture/sys}" \
    TMPDIR="$fixture/tmp" \
    FAKE_LOG="$fixture/log" \
    FAKE_DOCKER_STATE="$fixture/state" \
    CHERRYK_RESTORE_READY_TIMEOUT_SECONDS=2 \
    ${settings[@]+"${settings[@]}"} \
    "$fixture/sys/bash" "$restore_script" "$@" > "$fixture/out" 2>&1
}

assert_clean() {
  if [[ -n $(find "$fixture/state/containers" "$fixture/state/volumes" -type f) ]]; then
    fail "$1 left rehearsal containers or volumes"
  fi
  if [[ -n $(find "$fixture/tmp" -mindepth 1) ]]; then
    fail "$1 left decrypted temporary files"
  fi
}

assert_no_run() {
  if grep -q '^docker run ' "$fixture/log"; then
    fail "$1 started a container"
  fi
}

# Plaintext dump restores into an isolated, unpublished container.
reset_state
run_restore "$fixture/input/cherryk-20261224T183000Z.dump" \
  || { cat "$fixture/out" >&2; fail "plaintext restore rehearsal failed"; }
grep -q '^Flyway version: 10$' "$fixture/out" || fail "Flyway version was not reported"
grep -Eq '^  users +2$' "$fixture/out" || fail "row counts were not reported"
grep -Eq '^Restore elapsed: [0-9]+s \(pg_restore [0-9]+s\)$' "$fixture/out" || fail "elapsed time was not reported"
grep -qx 'plain dump' "$fixture/state/restored" || fail "dump was not streamed to pg_restore"
run_args=$(cat "$fixture/state/run-args")
for expected in '--network none' '--name cherryk-restore-rehearsal-' \
  '-v cherryk-restore-rehearsal-' 'postgres:18.6'; do
  [[ $run_args == *"$expected"* ]] || fail "container run is missing $expected"
done
if [[ $run_args =~ (^|[[:space:]])(-p|--publish|-P|--publish-all|--network[[:space:]]+host) ]]; then
  fail "rehearsal container publishes ports"
fi
if [[ $run_args == *cherryk_postgres18_data* || $run_args == *'--name cherryk-postgres '* ]]; then
  fail "rehearsal container references Production resources"
fi
grep -q 'pg_isready -q -h 127.0.0.1' "$fixture/log" || fail "readiness did not wait for TCP"
assert_clean "plaintext rehearsal"

# Encrypted dump is decrypted into a private temporary file that is removed.
reset_state
run_restore "$fixture/input/cherryk-20261224T183000Z.dump.age" --identity "$fixture/input/identity.txt" \
  || { cat "$fixture/out" >&2; fail "encrypted restore rehearsal failed"; }
grep -q 'decrypted dump of cherryk-20261224T183000Z.dump.age' "$fixture/state/restored" \
  || fail "decrypted dump was not restored"
decrypted_path=$(sed -n 's/^age-output //p' "$fixture/log")
[[ -n $decrypted_path && ! -e $decrypted_path ]] || fail "decrypted temporary file was not removed"
assert_clean "encrypted rehearsal"

# Input validation.
reset_state
if run_restore "$fixture/input/cherryk-20261224T183000Z.dump.age"; then
  fail "encrypted dump without identity was accepted"
fi
assert_no_run "missing identity"
reset_state
chmod 644 "$fixture/input/identity.txt"
if run_restore "$fixture/input/cherryk-20261224T183000Z.dump.age" --identity "$fixture/input/identity.txt"; then
  fail "group-readable identity was accepted"
fi
assert_no_run "group-readable identity"
reset_state
if run_restore "$fixture/input/cherryk-20261224T183000Z.dump" --identity "$fixture/input/identity.txt"; then
  fail "identity with plaintext dump was accepted"
fi
reset_state
if run_restore "$fixture/input/missing.dump"; then
  fail "missing dump was accepted"
fi
reset_state
printf 'x' > "$fixture/input/backup.sql"
if run_restore "$fixture/input/backup.sql"; then
  fail "unexpected backup extension was accepted"
fi
reset_state
if run_restore; then
  fail "missing argument was accepted"
fi
for invalid_id in '../escape' 'UPPER' 'a b' '-leading'; do
  reset_state
  if run_restore "CHERRYK_RESTORE_REHEARSAL_ID=$invalid_id" "$fixture/input/cherryk-20261224T183000Z.dump"; then
    fail "invalid rehearsal id $invalid_id was accepted"
  fi
  assert_no_run "invalid rehearsal id"
done
reset_state
if TEST_PATH="$fixture/sys" run_restore "$fixture/input/cherryk-20261224T183000Z.dump"; then
  fail "missing docker was accepted"
fi
reset_state
rm -rf "$fixture/docker-only"
mkdir "$fixture/docker-only"
ln -s "$fixture/bin/docker" "$fixture/docker-only/docker"
if TEST_PATH="$fixture/docker-only:$fixture/sys" run_restore \
  "$fixture/input/cherryk-20261224T183000Z.dump.age" --identity "$fixture/input/identity.txt"; then
  fail "missing age was accepted"
fi
assert_no_run "missing age"

# Existing resources with the target name are never reused or removed.
reset_state
printf 'someone-else\n' > "$fixture/state/containers/cherryk-restore-rehearsal-fixed"
if run_restore CHERRYK_RESTORE_REHEARSAL_ID=fixed "$fixture/input/cherryk-20261224T183000Z.dump"; then
  fail "existing container name was accepted"
fi
[[ -f "$fixture/state/containers/cherryk-restore-rehearsal-fixed" ]] || fail "existing container was removed"
assert_no_run "container name collision"
reset_state
printf 'someone-else\n' > "$fixture/state/volumes/cherryk-restore-rehearsal-fixed"
if run_restore CHERRYK_RESTORE_REHEARSAL_ID=fixed "$fixture/input/cherryk-20261224T183000Z.dump"; then
  fail "existing volume name was accepted"
fi
[[ -f "$fixture/state/volumes/cherryk-restore-rehearsal-fixed" ]] || fail "existing volume was removed"
assert_no_run "volume name collision"
reset_state
if run_restore CHERRYK_RESTORE_REHEARSAL_ID=fixed FAKE_VOLUME_RACE=1 \
  "$fixture/input/cherryk-20261224T183000Z.dump"; then
  fail "volume created concurrently was reused"
fi
[[ -f "$fixture/state/volumes/cherryk-restore-rehearsal-fixed" ]] || fail "concurrent volume was removed"
assert_no_run "concurrent volume creation"

# Failures after resources exist still remove them and any plaintext.
for failure in FAKE_RESTORE_FAIL=1 FAKE_NOT_READY=1 FAKE_RUN_FAIL=1 FAKE_FLYWAY_VERSION=; do
  reset_state
  if run_restore "$failure" "$fixture/input/cherryk-20261224T183000Z.dump.age" \
    --identity "$fixture/input/identity.txt"; then
    fail "$failure unexpectedly succeeded"
  fi
  assert_clean "$failure"
  if grep -q 'decrypted dump' "$fixture/out"; then
    fail "$failure printed restored data"
  fi
done
reset_state
if run_restore FAKE_AGE_FAIL=1 "$fixture/input/cherryk-20261224T183000Z.dump.age" \
  --identity "$fixture/input/identity.txt"; then
  fail "decryption failure unexpectedly succeeded"
fi
assert_clean "decryption failure"
assert_no_run "decryption failure"
reset_state
if run_restore FAKE_VOLUME_CREATE_FAIL=1 "$fixture/input/cherryk-20261224T183000Z.dump"; then
  fail "volume creation failure unexpectedly succeeded"
fi
assert_clean "volume creation failure"

echo "PostgreSQL restore rehearsal tests passed"
