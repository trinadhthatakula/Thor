#!/usr/bin/env bash
# GitHub's PR checkout is a merge commit. Its first parent is the base used
# for this run, and its tree is what CI would build.
set -euo pipefail

# Keep Android checks enabled if checkout did not provide both merge parents.
if ! git rev-parse --verify --quiet 'HEAD^1' >/dev/null ||
   ! git rev-parse --verify --quiet 'HEAD^2' >/dev/null; then
  echo "PR merge parents unavailable. Running Android checks." >&2
  echo false
  exit 0
fi

# Disable rename detection so moving a file across the web boundary counts
# both paths. Read NUL-delimited paths so unusual names cannot affect the result.
if ! git diff --name-only -z --no-renames --ignore-submodules=none HEAD^1 HEAD -- |
  (
    web_only=false
    outside_web=false
    while IFS= read -r -d '' path; do
      case "$path" in
        web/*) web_only=true ;;
        *) outside_web=true ;;
      esac
    done

    if [[ "$web_only" == true && "$outside_web" == false ]]; then
      echo true
    else
      echo false
    fi
  ); then
  echo "Could not compare the PR merge result to its base. Running Android checks." >&2
  exit 1
fi
