#!/usr/bin/env bash
# Stops unless the newest run of the CI workflow for a commit passed.
#
# The publish workflow builds only on Linux. The CI workflow also runs the macOS, Windows
# and JDK 17 jobs and the Kotlin Toolchain job. A release must not go out when one of them
# failed, did not run, or still runs.
#
# Usage: require-green-ci.sh <commit sha>
# Needs gh with a token that can read Actions, and jq.
set -euo pipefail

sha="$1"
runs="$(gh run list --workflow ci.yml --commit "$sha" --limit 20 --json status,conclusion,url)"
newest="$(jq -r 'if length == 0 then "none" else .[0] | "\(.status) \(.conclusion) \(.url)" end' <<< "$runs")"

case "$newest" in
  none)
    echo "The CI workflow has no run for commit $sha. Push the commit to main without [skip ci], wait for a green run, then run this workflow again." >&2
    exit 1
    ;;
  "completed success "*)
    echo "CI passed for commit $sha: ${newest#completed success }"
    ;;
  completed*)
    echo "CI did not pass for commit $sha: $newest. Fix the cause on main and release the new commit." >&2
    exit 1
    ;;
  *)
    echo "CI still runs for commit $sha: $newest. Wait for it to end, then run the failed jobs of this workflow again." >&2
    exit 1
    ;;
esac
