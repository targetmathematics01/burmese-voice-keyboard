#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
export JAVA_HOME="${JAVA_HOME:-/Applications/Android Studio.app/Contents/jbr/Contents/Home}"
nara_assets=nara_pack/src/main/assets
out="${1:-$PWD/build/Burmese-Voice-Keyboard.aab}"

if [[ ! -f "$nara_assets/nara/acoustic.onnx" || ! -f "$nara_assets/nara/language.lm" ]]; then
  echo "Missing Nara model files in $nara_assets/nara/ (acoustic.onnx, language.lm)." >&2
  echo "Download them from GitHub Releases and place them in $nara_assets/nara/." >&2
  exit 1
fi

mkdir -p build
if [[ ! -f keystore.properties && -z "${ANDROID_KEYSTORE_PATH:-}" && ! -f build/signing.p12 ]]; then
  "$JAVA_HOME/bin/keytool" -genkeypair -storetype PKCS12 -keystore build/signing.p12 \
    -alias burmese-voice-keyboard -storepass android-local-testing \
    -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=targetmathematics"
fi

./gradlew :app:bundleRelease --no-daemon
cp -f app/build/outputs/bundle/release/app-release.aab "$out"
ls -lh "$out"
