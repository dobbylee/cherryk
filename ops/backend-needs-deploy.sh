#!/usr/bin/env bash
# Prints "false" only when the backend image would be built from the same files as the one
# that Production runs. Every doubt, such as a failed lookup, prints "true".
#
# Only the run right before this one can tell what Production runs. If it succeeded, it either
# deployed its commit or found it equal to the one before, so its files are the running ones.
# After any other result, such as a failed rollback or a cancelled job, that is not certain.

set -Eeuo pipefail

# A re-run is how an operator deploys on purpose, for example after a manual rollback.
if [[ ${GITHUB_RUN_ATTEMPT:-1} != 1 ]]; then
  echo "Deploying: this is a re-run" >&2
  echo true
  exit 0
fi

sha=${DEPLOY_SHA:?DEPLOY_SHA is required}
run_number=${GITHUB_RUN_NUMBER:?GITHUB_RUN_NUMBER is required}
[[ $run_number =~ ^[0-9]+$ ]]

if ! deployed=$(
  gh api --method GET \
    "repos/${GITHUB_REPOSITORY}/actions/workflows/deploy-backend.yml/runs" \
    -f branch=main -f per_page=20 \
    --jq "[.workflow_runs[] | select(.run_number < $run_number)]
      | max_by(.run_number) | select(.conclusion == \"success\") | .head_sha"
) || [[ ! $deployed =~ ^[0-9a-f]{40}$ ]]; then
  echo "Deploying: the previous run did not succeed or is unknown" >&2
  echo true
  exit 0
fi

if ! git fetch --quiet --depth=1 origin "$deployed"; then
  echo "Deploying: $deployed could not be fetched" >&2
  echo true
  exit 0
fi

# Documentation and tests are not part of the image.
if git diff --quiet "$deployed" "$sha" -- \
  backend ':(exclude)backend/*.md' ':(exclude)backend/src/test'; then
  echo "Skipping: the backend is the same as in $deployed" >&2
  echo false
else
  echo "Deploying: the backend differs from $deployed" >&2
  echo true
fi
