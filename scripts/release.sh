#!/usr/bin/env bash
# Publishes a signed release to GitHub, where the app's "Check for updates" finds it.
#
#   scripts/release.sh                 # uses versionName from app/build.gradle.kts
#   scripts/release.sh notes.md        # with release notes from a file (shown in the app)
#
# Before running: bump versionCode AND versionName in app/build.gradle.kts, commit, and
# push the commit to main. The app only installs versions with a higher versionCode that
# are signed with keystore/release.jks (the same key as the copy on the phone).
#
# What it does: tests, builds the signed release APK, copies it to dist/, writes its
# SHA-256 next to it, and creates the GitHub release "vX.Y.Z" with both files attached.
# The app checks the APK against that SHA-256 (and GitHub's own asset digest) before
# installing. The signing key never leaves this computer.
set -euo pipefail
cd "$(dirname "$0")/.."

notes_file="${1:-}"
version=$(sed -n 's/.*versionName = "\(.*\)".*/\1/p' app/build.gradle.kts | head -1)
[[ -n "$version" ]] || { echo "Couldn't read versionName from app/build.gradle.kts" >&2; exit 1; }
tag="v$version"

[[ -f keystore/keystore.properties ]] || { echo "keystore/keystore.properties missing: release builds must be signed" >&2; exit 1; }
if ! git diff --quiet || ! git diff --cached --quiet; then
  echo "Commit your changes first (the release is tagged from the pushed commit)." >&2; exit 1
fi
if gh release view "$tag" >/dev/null 2>&1; then
  echo "$tag already exists on GitHub. Bump versionName/versionCode first." >&2; exit 1
fi
head=$(git rev-parse HEAD)
git fetch -q origin
git merge-base --is-ancestor "$head" origin/main || { echo "Push this commit to origin/main first." >&2; exit 1; }

./gradlew -q testDebugUnitTest assembleRelease
apk="dist/VoiceTyping-$version.apk"
mkdir -p dist
cp app/build/outputs/apk/release/app-release.apk "$apk"
(cd dist && sha256sum "VoiceTyping-$version.apk" > "VoiceTyping-$version.apk.sha256")

args=(--title "Voice typing $version" --target "$head")
if [[ -n "$notes_file" ]]; then args+=(--notes-file "$notes_file"); else args+=(--notes ""); fi
gh release create "$tag" "$apk" "$apk.sha256" "${args[@]}"
echo "Published $tag. Phones see it under Settings → About → Check for updates."
