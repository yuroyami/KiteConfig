#!/usr/bin/env bash
# Checks the built release files of one version and stages the unsigned Maven candidate.
# It uploads nothing.
#
# The publish workflow runs it for a tag. release-dry-run.sh runs it in CI on main, so a
# defect in these steps shows before a release.
#
# Run it after this build:
#   ./gradlew build verifyReleaseMetadata cyclonedxBom \
#     -PkiteConfig.version=<version> -PkiteConfig.releaseTag=v<version>
#
# Usage: stage-release-candidate.sh <version>
set -euo pipefail

version="$1"
# The release check of the build reads the tag from this variable first.
export GITHUB_REF_NAME="v$version"

unzip -l "build/libs/kiteconfig-$version.jar" | grep 'META-INF/LICENSE'
unzip -l "build/libs/kiteconfig-$version.jar" | grep -F 'io/github/yuroyami/kiteconfig/core/KiteConfigException.class'
unzip -l "build/libs/kiteconfig-$version-javadoc.jar" | grep -E '\.html$' >/dev/null
test -s build/reports/cyclonedx/bom.json
test -s build/reports/cyclonedx/bom.xml
jq -e --arg version "$version" \
  '.bomFormat == "CycloneDX" and .specVersion == "1.6" and .metadata.component.version == $version and ((.components // []) | length == 0)' \
  build/reports/cyclonedx/bom.json >/dev/null

./gradlew stageUnsignedReleaseCandidate \
  -PkiteConfig.version="$version" \
  -PkiteConfig.releaseTag="v$version" \
  --no-build-cache --no-configuration-cache --no-daemon --stacktrace
test -z "$(find build/unsigned-release-candidate -type f -name '*.asc' -print -quit)"
test "$(find build/unsigned-release-candidate -type f \
  \( -name '*.jar' -o -name '*.pom' -o -name '*.module' \) | wc -l)" -eq 6
main_pom="build/unsigned-release-candidate/io/github/yuroyami/kiteconfig/$version/kiteconfig-$version.pom"
grep -F '<name>The Apache License, Version 2.0</name>' "$main_pom" >/dev/null
grep -F "<tag>v$version</tag>" "$main_pom" >/dev/null
# The core classes ship inside the plugin jar, so no published file may name the core.
main_module="${main_pom%.pom}.module"
if grep -F 'kiteconfig-core' "$main_pom" "$main_module"; then
  echo 'The published metadata names kiteconfig-core.' >&2
  exit 1
fi
(cd build/unsigned-release-candidate &&
  find . -type f \( -name '*.jar' -o -name '*.pom' -o -name '*.module' \) -print0 |
    sort -z |
    xargs -0 shasum -a 256) > build/unsigned-publication-checksums.sha256
echo "The unsigned release candidate of $version is staged and checked."
