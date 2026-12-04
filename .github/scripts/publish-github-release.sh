#!/usr/bin/env bash
# Attaches the release files to the GitHub release of a tag.
#
# Two flows end here:
#   - A tag push. No release exists, so this script creates it.
#   - A release that the owner published on GitHub first. The release exists, so this
#     script uploads the files to it and keeps the notes of the owner.
# A second run of the workflow takes the second path, so it does not fail.
#
# Usage: publish-github-release.sh <tag> <title> <file>...
# The notes come from .github/release-notes/<tag>.md when that file exists.
set -euo pipefail

tag="$1"
title="$2"
shift 2
notes=".github/release-notes/${tag}.md"

if gh release view "$tag" >/dev/null 2>&1; then
  echo "The release $tag exists. Uploading the files to it."
  gh release upload "$tag" "$@" --clobber
  body="$(gh release view "$tag" --json body --jq .body)"
  if [ -z "$body" ] && [ -f "$notes" ]; then
    echo "The release has no notes. Using $notes."
    gh release edit "$tag" --notes-file "$notes"
  fi
  exit 0
fi

if [ -f "$notes" ]; then
  echo "Using hand-written notes: $notes"
  notes_args=(--notes-file "$notes")
else
  echo "No notes file for $tag; generating notes."
  notes_args=(--generate-notes)
fi
gh release create "$tag" --title "$title" "$@" --verify-tag --latest "${notes_args[@]}"
