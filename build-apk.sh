#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
sdk="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
export JAVA_HOME="${JAVA_HOME:-/Applications/Android Studio.app/Contents/jbr/Contents/Home}"
platform="$sdk/platforms/android-35/android.jar"
tools="$sdk/build-tools/36.0.0"
source_dir=app/src/main
runtime=third-party/onnxruntime-android-1.23.2.aar
out="${1:-$PWD/build/Burmese-Voice-Keyboard.apk}"
if [[ ! -f "$source_dir/assets/nara/acoustic.onnx" || ! -f "$source_dir/assets/nara/language.lm" ]]; then
  echo "Missing Nara model files in $source_dir/assets/nara/ (acoustic.onnx, language.lm)." >&2
  echo "Download them from GitHub Releases and place them in $source_dir/assets/nara/." >&2
  exit 1
fi
mkdir -p build
build="$(mktemp -d build/apk.XXXXXXXX)"
cleanup_build() {
  python3 -c 'from shutil import rmtree; from sys import argv; rmtree(argv[1])' "$build"
}
trap cleanup_build EXIT
mkdir -p "$build"/{generated,classes,dex}
unzip -p "$runtime" classes.jar > "$build/onnxruntime.jar"
"$tools/aapt2" compile --dir "$source_dir/res" -o "$build/resources.zip"
"$tools/aapt2" link --manifest "$source_dir/AndroidManifest.xml" -I "$platform" \
  -o "$build/unmerged.apk" --java "$build/generated" "$build/resources.zip"
find "$source_dir/java" "$build/generated" -name '*.java' -print > "$build/sources.txt"
"$JAVA_HOME/bin/javac" --release 11 -encoding UTF-8 \
  -classpath "$platform:$build/onnxruntime.jar" -d "$build/classes" @"$build/sources.txt"
find "$build/classes" -name '*.class' -print > "$build/classes.txt"
"$tools/d8" --release --lib "$platform" --min-api 26 --output "$build/dex" \
  "$build/onnxruntime.jar" @"$build/classes.txt"

python3 - "$runtime" "$build" <<'PY'
from pathlib import Path
from shutil import copyfile
from sys import argv
from zipfile import ZipFile, ZIP_STORED, ZIP_DEFLATED

build = Path(argv[2])
apk = build / "unaligned.apk"
copyfile(build / "unmerged.apk", apk)
with ZipFile(apk, "a") as archive, ZipFile(argv[1]) as runtime:
    for dex in sorted((build / "dex").glob("classes*.dex")):
        archive.write(dex, dex.name, compress_type=ZIP_DEFLATED)
    assets = Path("app/src/main/assets")
    for asset in sorted(assets.rglob("*")):
        if asset.is_file():
            mode = ZIP_STORED if asset.suffix in (".onnx", ".lm") else ZIP_DEFLATED
            archive.write(asset, Path("assets") / asset.relative_to(assets), compress_type=mode)
    for abi in ("arm64-v8a", "x86_64"):
        for lib in ("libonnxruntime.so", "libonnxruntime4j_jni.so"):
            binary = runtime.read(f"jni/{abi}/{lib}")
            archive.writestr(f"lib/{abi}/{lib}", binary, compress_type=ZIP_STORED)
    raj_so = Path("third-party/raj/arm64-v8a/librajruntime.so")
    if raj_so.is_file():
        archive.write(raj_so, "lib/arm64-v8a/librajruntime.so", compress_type=ZIP_STORED)
PY

if [[ ! -f build/signing.p12 ]]; then
  "$JAVA_HOME/bin/keytool" -genkeypair -storetype PKCS12 -keystore build/signing.p12 \
    -alias burmese-voice-keyboard -storepass android-local-testing \
    -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=targetmathematics"
fi
"$tools/zipalign" -f -P 16 4 "$build/unaligned.apk" "$build/aligned.apk"
"$tools/apksigner" sign --ks build/signing.p12 --ks-key-alias burmese-voice-keyboard \
  --ks-pass pass:android-local-testing --v4-signing-enabled false --out "$out" "$build/aligned.apk"
"$tools/apksigner" verify --verbose "$out"
"$tools/zipalign" -c -P 16 4 "$out"
ls -lh "$out"
