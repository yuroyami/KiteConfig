#!/usr/bin/env bash
# Tells a publish step whether its result already exists, so a second run of the
# workflow skips the step instead of failing on a duplicate version.
#
# Usage: is-published.sh <url of the published POM>
# Exit code 0: the file exists. Exit code 1: the server answers 404, so it does not exist.
# Exit code 2: the answer is unknown (no connection, a refused token, a server error).
# IS_PUBLISHED_TOKEN, when set, is sent as a bearer token (GitHub Packages needs one).
set -euo pipefail

url="$1"
auth=()
if [ -n "${IS_PUBLISHED_TOKEN:-}" ]; then
  auth=(-H "Authorization: Bearer ${IS_PUBLISHED_TOKEN}")
fi
failure=0
status="$(curl --silent --show-error --location --head --output /dev/null --write-out '%{http_code}' \
  ${auth[@]+"${auth[@]}"} "$url")" || failure=$?
if [ "$failure" -ne 0 ]; then
  echo "Could not ask whether $url is published: curl failed with exit code $failure." >&2
  exit 2
fi
case "$status" in
  200)
    echo "Already published: $url"
    ;;
  404)
    echo "Not published yet: $url"
    exit 1
    ;;
  *)
    echo "Could not ask whether $url is published: the server answered HTTP $status." >&2
    exit 2
    ;;
esac
