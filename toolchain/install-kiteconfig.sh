#!/usr/bin/env bash
# Installs or updates the KiteConfig plugin module in a Kotlin Toolchain project.
# The Kotlin Toolchain loads plugins only from modules inside the project, so the
# module lives in ./kiteconfig and gets the KiteConfig jar from the Gradle Plugin Portal.
#
# Run it in the folder that holds project.yaml:
#   install-kiteconfig.sh            the latest release
#   install-kiteconfig.sh 3.0.0      one release
#
# KITECONFIG_PLUGIN_DIR=<folder> installs that plugin module folder instead of downloading
# the release. CI uses it to check the plugin module of a checkout. With the version
# 0.0.0-dev, the installed module keeps the jar of the local Maven repository, so CI can
# run the module of a checkout before a release exists.
set -euo pipefail

repo="https://github.com/yuroyami/KiteConfig"

fail() {
  echo "$1" >&2
  exit 1
}

[ -f project.yaml ] || fail "Run this script in the folder that holds project.yaml."

# Replace only a folder that this script installed before. The script writes this header line.
if { [ -e kiteconfig ] || [ -L kiteconfig ]; } && ! head -n 1 kiteconfig/module.yaml 2>/dev/null | grep -q "^# Installed by install-kiteconfig.sh"; then
  fail "./kiteconfig exists and this script did not install it. Move it, then run the script again."
fi

version="${1:-}"
if [ -z "$version" ]; then
  latest="$(curl -fsSLI -o /dev/null -w '%{url_effective}' "$repo/releases/latest")" ||
    fail "Could not find the latest KiteConfig release."
  version="${latest##*/}"
fi
version="${version#v}"
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+([.-][0-9A-Za-z.-]+)?$ ]] ||
  fail "\"$version\" is not a KiteConfig version, such as 3.0.0."

tmp="$(mktemp -d)"
staged="kiteconfig.new.$$"
retired="kiteconfig.old.$$"
# Runs on every exit. When the swap at the end stopped halfway, it puts the old folder back.
cleanup() {
  if { [ -e "$retired" ] || [ -L "$retired" ]; } && [ ! -e kiteconfig ] && [ ! -L kiteconfig ]; then
    if mv "$retired" kiteconfig; then
      echo "The install did not finish. The earlier ./kiteconfig is back in place." >&2
    else
      echo "The install did not finish. The earlier plugin module is in ./$retired. Rename it to ./kiteconfig." >&2
    fi
  fi
  rm -rf "$tmp" "$staged"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
module="$tmp/kiteconfig"

if [ -n "${KITECONFIG_PLUGIN_DIR:-}" ]; then
  cp -R "$KITECONFIG_PLUGIN_DIR" "$module"
else
  curl -fsSL "$repo/archive/refs/tags/v$version.tar.gz" |
    tar -xz -C "$tmp" "KiteConfig-$version/toolchain/kiteconfig" 2>/dev/null ||
    fail "Could not download the plugin module of KiteConfig $version. Check the version. Releases before 3.0.0 have no plugin module."
  mv "$tmp/KiteConfig-$version/toolchain/kiteconfig" "$module"
fi
rm -rf "$module/build" "$module/test" "$module/testResources"

# Succeeds when version $1 is older than version $2. A pre-release (0.15.0-rc1) is older than
# its release (0.15.0). `sort -V` alone puts it after the release.
is_older() {
  local left="${1%%[-+]*}" right="${2%%[-+]*}"
  if [ "$left" = "$right" ]; then
    [[ "$1" == *-* && "$2" != *-* ]]
    return
  fi
  [ "$(printf '%s\n%s\n' "$left" "$right" | sort -V | head -n 1)" = "$left" ]
}

# The plugin module names the oldest Kotlin Toolchain that it is tested with.
# Compare it with the wrapper of this project before anything is replaced.
if [ -f "$module/minimum-toolchain.txt" ]; then
  minimum="$(tr -d '[:space:]' < "$module/minimum-toolchain.txt")"
  wrapper=""
  for candidate in kotlin kotlin.bat; do
    if [ -f "$candidate" ]; then
      wrapper="$(sed -n 's/^\(set \)\{0,1\}kotlin_cli_version=\([A-Za-z0-9._+-]\{1,\}\).*$/\2/p' "$candidate" | head -n 1)"
      [ -n "$wrapper" ] && break
    fi
  done
  if [ -z "$wrapper" ]; then
    echo "Could not read the Kotlin Toolchain version of this project. KiteConfig $version needs $minimum or newer."
  elif is_older "$wrapper" "$minimum"; then
    fail "KiteConfig $version needs Kotlin Toolchain $minimum or newer. This project uses $wrapper. Run ./kotlin update, or install an older KiteConfig version. Nothing was changed."
  fi
fi

# The repository copy builds against a local dev jar. Point it at the released jar.
local_jar=0
if [ -n "${KITECONFIG_PLUGIN_DIR:-}" ] && [ "$version" = "0.0.0-dev" ]; then
  local_jar=1
fi
awk -v version="$version" -v local_jar="$local_jar" '
  BEGIN {
    print "# Installed by install-kiteconfig.sh from KiteConfig " version "."
    print "# Run the script again to update this folder. Do not edit the files in it."
    print ""
  }
  /^# / { next }
  local_jar == 1 { print; next }
  $0 == "  - mavenLocal" {
    print "  - id: gradlePluginPortal"
    print "    url: https://plugins.gradle.org/m2"
    next
  }
  $0 == "  - io.github.yuroyami:kiteconfig:0.0.0-dev" {
    print "  - io.github.yuroyami:kiteconfig:" version
    next
  }
  { print }
' "$module/module.yaml" > "$tmp/module.yaml"

if [ "$local_jar" = 1 ]; then
  if ! { grep -qxF "  - mavenLocal" "$tmp/module.yaml" && grep -qxF "  - io.github.yuroyami:kiteconfig:0.0.0-dev" "$tmp/module.yaml"; }; then
    fail "The plugin module has a module.yaml that this script does not know. Nothing was changed."
  fi
elif grep -qE "mavenLocal|0\.0\.0-dev" "$tmp/module.yaml" ||
  ! grep -qxF "  - io.github.yuroyami:kiteconfig:$version" "$tmp/module.yaml" ||
  ! grep -qxF "    url: https://plugins.gradle.org/m2" "$tmp/module.yaml"; then
  fail "The plugin module of KiteConfig $version has a module.yaml that this script does not know. Nothing was changed."
fi
mv "$tmp/module.yaml" "$module/module.yaml"

# Build the new folder next to the old one, then swap. A failed copy leaves the old folder in place.
rm -rf "$staged"
cp -R "$module" "$staged" || { fail "Could not copy the plugin module. Nothing was changed."; }
if [ -e kiteconfig ] || [ -L kiteconfig ]; then
  mv kiteconfig "$retired"
fi
mv "$staged" kiteconfig
rm -rf "$retired"
echo "Installed the plugin module of KiteConfig $version in ./kiteconfig."

# project.yaml must list the module under both modules and plugins.
if ! awk '
  /^[^[:space:]#-][^:]*:/ { section = $1 }
  section == "modules:" && /^[[:space:]]*-[[:space:]]*(\.\/)?kiteconfig[[:space:]]*$/ { listed = 1 }
  section == "plugins:" && /^[[:space:]]*-[[:space:]]*(\.\/|\/\/)kiteconfig[[:space:]]*$/ { registered = 1 }
  END { exit !(listed && registered) }
' project.yaml; then
  cat <<'HINT'

Add the module to project.yaml, under both modules and plugins:

modules:
  - kiteconfig

plugins:
  - ./kiteconfig
HINT
fi
