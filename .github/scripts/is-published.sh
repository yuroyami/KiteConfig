#!/usr/bin/env bash
# Tells a publish step whether its result already exists, so a second run of the
# workflow skips the step instead of failing on a duplicate version.
#
# Usage: is-published.sh <url of the published POM>
# Exit code 0: the file exists. Exit code 1: it does not exist.
# IS_PUBLISHED_TOKEN, when set, is sent as a bearer token (GitHub Packages needs one).
set -euo pipefail

url="$1"
auth=()
if [ -n "${IS_PUBLISHED_TOKEN:-}" ]; then
  auth=(-H "Authorization: Bearer ${IS_PUBLISHED_TOKEN}")
fi
if curl --fail --silent --location --head --output /dev/null ${auth[@]+"${auth[@]}"} "$url"; then
  echo "Already published: $url"
  exit 0
fi
echo "Not published yet: $url"
exit 1
