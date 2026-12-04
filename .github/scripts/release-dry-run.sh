#!/usr/bin/env bash
# Runs the release-only build steps without a release. It uploads nothing and needs no secret.
#
# The release check needs a version that has a heading in CHANGELOG.md. The dry run uses the
# newest released version there, so it works on every commit of main.
#
# Usage: release-dry-run.sh
set -euo pipefail

version="$(sed -n 's/^##[[:space:]]\{1,\}\[\{0,1\}\([0-9][0-9A-Za-z.+-]*\)\]\{0,1\}[[:space:]]*$/\1/p' CHANGELOG.md | head -n 1)"
[ -n "$version" ] || { echo "CHANGELOG.md has no version heading." >&2; exit 1; }
echo "Dry run of the release steps with version $version."
export GITHUB_REF_NAME="v$version"

./gradlew assemble verifyReleaseMetadata cyclonedxBom \
  -PkiteConfig.version="$version" \
  -PkiteConfig.releaseTag="v$version" \
  --no-configuration-cache --stacktrace
"$(dirname "$0")/stage-release-candidate.sh" "$version"
