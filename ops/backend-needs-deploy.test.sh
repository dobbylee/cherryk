#!/usr/bin/env bash

set -Eeuo pipefail

repo_root=$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
script="$repo_root/ops/backend-needs-deploy.sh"
fixture=$(mktemp -d)
trap 'rm -rf "$fixture"' EXIT

fail_test() {
  echo "FAIL: $1" >&2
  exit 1
}

# Do not let the caller's Git environment or configuration reach the fixture.
unset GIT_DIR GIT_WORK_TREE GIT_INDEX_FILE
# A re-run of CI sets this for the whole gate.
unset GITHUB_RUN_ATTEMPT
export GIT_CONFIG_GLOBAL=/dev/null GIT_CONFIG_SYSTEM=/dev/null

mkdir -p "$fixture/bin" "$fixture/origin"
cat > "$fixture/bin/gh" <<'GH'
#!/usr/bin/env bash
printf '%s\n' "$*" >> "$GH_LOG"
[[ ${GH_FAILS:-0} == 0 ]] || exit 1
while [[ $1 != --jq ]]; do shift; done
jq -r "$2" <<< "$RUNS"
GH
chmod +x "$fixture/bin/gh"

cd "$fixture/origin"
git init --quiet
git config user.name test
git config user.email test@example.invalid
git config uploadpack.allowAnySHA1InWant true

commit() {
  mkdir -p "$(dirname "$1")"
  printf '%s\n' "$2" > "$1"
  git add -A
  git commit --quiet -m "$1"
  git rev-parse HEAD
}

base=$(commit backend/src/main/App.kt one)
frontend=$(commit src/app/page.tsx two)
documents=$(commit backend/README.md three)
tests=$(commit backend/src/test/AppTest.kt four)
backend=$(commit backend/src/main/App.kt five)
later_frontend=$(commit src/app/page.tsx six)
build_file=$(commit backend/build.gradle.kts seven)
migration=$(commit backend/src/main/resources/db/migration/V1__a.sql eight)
git rm --quiet backend/src/main/resources/db/migration/V1__a.sql
git commit --quiet -m removed
removed=$(git rev-parse HEAD)

# The workflow checks out only the commit to deploy, so the script has to fetch the other.
decide() {
  local sha=$1 clone="$fixture/clone"
  rm -rf "$clone"
  git init --quiet "$clone"
  git -C "$clone" remote add origin "file://$fixture/origin"
  git -C "$clone" fetch --quiet --depth=1 origin "$sha"
  git -C "$clone" checkout --quiet FETCH_HEAD
  (
    cd "$clone"
    PATH="$fixture/bin:$PATH" GH_LOG="$fixture/gh.log" GITHUB_REPOSITORY=owner/repo \
      GITHUB_RUN_NUMBER=10 DEPLOY_SHA=$sha bash "$script" 2> "$fixture/stderr"
  )
}

# Prints the answer of GitHub for runs given as "number conclusion sha", newest first. The
# first one is the run that asks.
runs() {
  printf '10 null current\n%s\n' "$1" | jq -Rn '{workflow_runs: [inputs | select(test("[^ ]"))
    | split(" ") | {run_number: (.[0] | tonumber), head_sha: .[2],
      conclusion: (if .[1] == "null" then null else .[1] end)}]}'
}

expect() {
  local expected=$1 deployed=$2 sha=$3 name=$4 list actual
  if [[ $deployed != *" "* ]]; then
    deployed="9 success $deployed"
  fi
  list=$(runs "$deployed") || fail_test "$name has an unusable fixture"
  actual=$(RUNS=$list decide "$sha") || fail_test "$name exited with an error"
  [[ $actual == "$expected" ]] || fail_test "$name printed '$actual' instead of '$expected'"
}

expect false "$base" "$base" "the same commit"
expect false "$base" "$frontend" "a frontend change"
expect false "$base" "$documents" "a documentation change"
expect false "$base" "$tests" "a test change"
expect true "$tests" "$backend" "a backend change"
expect true "$base" "$later_frontend" "a frontend change after an undeployed backend change"
expect true "$later_frontend" "$build_file" "a build file change"
expect true "$build_file" "$migration" "a new migration"
expect true "$migration" "$removed" "a removed file"
expect true "$backend" "$tests" "a return to earlier backend files"

# A deployment that did not succeed may still have replaced the running backend, so a return
# to the files of the last success must be deployed.
for result in failure cancelled timed_out skipped null; do
  expect true "9 $result $backend
8 success $tests" "$tests" "a revert after a run that ended as $result"
done
expect false "9 success $frontend
8 failure $backend" "$tests" "a frontend change after a repaired failure"
expect false "11 success $backend
9 success $base" "$frontend" "a later run"

expect true " " "$frontend" "a missing earlier deployment"
expect true "not-a-sha" "$frontend" "an unusable answer"
expect true 1111111111111111111111111111111111111111 "$frontend" "an unknown commit"
success=$(runs "9 success $base")
[[ $(GH_FAILS=1 RUNS=$success decide "$frontend") == true ]] ||
  fail_test "a failed lookup did not deploy"
[[ $(GITHUB_RUN_ATTEMPT=2 RUNS=$success decide "$base") == true ]] ||
  fail_test "a re-run did not deploy"

grep -q 'repos/owner/repo/actions/workflows/deploy-backend.yml/runs .*branch=main ' \
  "$fixture/gh.log" || fail_test "the lookup does not ask for main runs"

echo "backend change detection tests passed"
