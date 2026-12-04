#!/usr/bin/env bash
# Copies the install script of the Kotlin Toolchain plugin into a folder and writes its
# SHA-256 next to it. The publish workflow uploads both files to the GitHub release, so a
# user can download the script of one release and check it before the first run.
#
# Usage: stage-install-script.sh <output folder>
set -euo pipefail

out="$1"
mkdir -p "$out"
cp toolchain/install-kiteconfig.sh "$out/install-kiteconfig.sh"
# The checksum line names the file without a folder, so `shasum -c` works next to the download.
(cd "$out" && shasum -a 256 install-kiteconfig.sh > install-kiteconfig.sh.sha256)
