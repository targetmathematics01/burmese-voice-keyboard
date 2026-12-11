#!/usr/bin/env bash
set -euo pipefail

readonly repository=targetmathematics01/burmese-voice-keyboard
readonly asset_name=Burmese-Voice-Keyboard.apk

if [[ $# -ne 2 ]]; then
  echo "Usage: bash publish-release.sh path/to/$asset_name release-notes.md" >&2
  exit 1
fi

apk=$1
notes=$2
if [[ ! -f "$apk" || "$(basename "$apk")" != "$asset_name" || ! -f "$notes" ]]; then
  echo "Provide the signed $asset_name and a release notes file." >&2
  exit 1
fi

sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}}"
tools="$sdk/build-tools/36.0.0"
studio_jdk='/Applications/Android Studio.app/Contents/jbr/Contents/Home'
if [[ -z "${JAVA_HOME:-}" && -x "$studio_jdk/bin/java" ]]; then
  export JAVA_HOME="$studio_jdk"
fi
badging=$("$tools/aapt" dump badging "$apk")
package_line="${badging%%$'\n'*}"
package_pattern="^package: name='com\\.yadanar\\.burmesekeyboard' versionCode='([0-9]+)' versionName='([0-9]+\\.[0-9]+\\.[0-9]+)'"
if [[ ! "$package_line" =~ $package_pattern ]]; then
  echo "Expected a Burmese Voice Keyboard APK with a stable version number." >&2
  exit 1
fi
version_code="${BASH_REMATCH[1]}"
version="${BASH_REMATCH[2]}"
tag="v$version"
"$tools/apksigner" verify "$apk"

gradle_cfg=$(gh api -H 'Accept: application/vnd.github.raw+json' \
  "repos/$repository/contents/app/build.gradle?ref=$tag" 2>/dev/null || true)
manifest=$(gh api -H 'Accept: application/vnd.github.raw+json' \
  "repos/$repository/contents/app/src/main/AndroidManifest.xml?ref=$tag")
if [[ -n "$gradle_cfg" ]]; then
  if [[ ! "$gradle_cfg" =~ versionCode[[:space:]]+$version_code\b ||
        ! "$gradle_cfg" =~ versionName[[:space:]]+[\'\"]$version[\'\"] ]]; then
    echo "APK version does not match app/build.gradle at $tag." >&2
    exit 1
  fi
elif [[ "$manifest" != *"android:versionName=\"$version\""* ||
        "$manifest" != *"android:versionCode=\"$version_code\""* ]]; then
  echo "APK version does not match the Android manifest at $tag." >&2
  exit 1
fi

gh release create "$tag" "$apk" --repo "$repository" --verify-tag --latest \
  --title "Burmese Voice Keyboard $tag" --notes-file "$notes"
