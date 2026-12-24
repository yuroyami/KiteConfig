#!/usr/bin/env bash
# Copies every file of the GitHub release into one folder and writes their checksums.
# The checksum list has plain file names, so `shasum -a 256 -c artifact-checksums.sha256`
# works in the folder that a user downloaded the files into.
#
# Run it after the signed release build. Usage: stage-release-files.sh <version> <output folder>
set -euo pipefail

version="$1"
out="$2"
rm -rf "$out"
"$(dirname "$0")/stage-install-script.sh" "$out"
cp "build/libs/kiteconfig-$version"*.jar "build/libs/kiteconfig-$version"*.jar.asc "$out/"
cp build/reports/cyclonedx/bom.json build/reports/cyclonedx/bom.xml "$out/"
(cd "$out" && shasum -a 256 -- * > ../artifact-checksums.tmp && mv ../artifact-checksums.tmp artifact-checksums.sha256)
