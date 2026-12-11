#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
sdk="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
export JAVA_HOME="${JAVA_HOME:-/Applications/Android Studio.app/Contents/jbr/Contents/Home}"
platform="$sdk/platforms/android-35/android.jar"
tools="$sdk/build-tools/36.0.0"
source_dir=app/src/main
nara_assets=nara_pack/src/main/assets
runtime=third-party/onnxruntime-android-1.23.2.aar
out="${1:-$PWD/build/Burmese-Voice-Keyboard.apk}"
if [[ ! -f "$nara_assets/nara/acoustic.onnx" || ! -f "$nara_assets/nara/language.lm" ]]; then
  echo "Missing Nara model files in $nara_assets/nara/ (acoustic.onnx, language.lm)." >&2
  echo "Download them from GitHub Releases and place them in $nara_assets/nara/." >&2
  exit 1
fi
mkdir -p build
build="$(mktemp -d build/apk.XXXXXXXX)"
cleanup_build() {
  python3 -c 'from shutil import rmtree; from sys import argv; rmtree(argv[1])' "$build"
}
trap cleanup_build EXIT
mkdir -p "$build"/{generated,classes,dex}

python3 - "$source_dir/AndroidManifest.xml" "app/build.gradle" "$build/AndroidManifest.xml" <<'PY'
import re
from pathlib import Path
from sys import argv

manifest = Path(argv[1]).read_text(encoding="utf-8")
gradle = Path(argv[2]).read_text(encoding="utf-8")

def read_str(pattern: str) -> str:
    match = re.search(pattern, gradle)
    if not match:
        raise SystemExit(f"Missing Gradle setting matching {pattern}")
    return match.group(1)

app_id = read_str(r"applicationId\s+['\"]([^'\"]+)['\"]")
min_sdk = read_str(r"minSdk\s+(\d+)")
target_sdk = read_str(r"targetSdk\s+(\d+)")
version_code = read_str(r"versionCode\s+(\d+)")
version_name = read_str(r"versionName\s+['\"]([^'\"]+)['\"]")

header = (
    '<manifest xmlns:android="http://schemas.android.com/apk/res/android"\n'
    f'    package="{app_id}"\n'
    f'    android:versionCode="{version_code}"\n'
    f'    android:versionName="{version_name}">\n'
    f'    <uses-sdk android:minSdkVersion="{min_sdk}" android:targetSdkVersion="{target_sdk}" />'
)
updated = re.sub(r"<manifest\s+[^>]*>", header, manifest, count=1)
if "android:extractNativeLibs=" not in updated:
    updated = re.sub(
        r"<application\b",
        '<application\n        android:extractNativeLibs="false"',
        updated,
        count=1,
    )
Path(argv[3]).write_text(updated, encoding="utf-8")
PY

unzip -p "$runtime" classes.jar > "$build/onnxruntime.jar"
"$tools/aapt2" compile --dir "$source_dir/res" -o "$build/resources.zip"
"$tools/aapt2" link --manifest "$build/AndroidManifest.xml" -I "$platform" \
  -o "$build/unmerged.apk" --java "$build/generated" "$build/resources.zip"
find "$source_dir/java" "$build/generated" -name '*.java' -print > "$build/sources.txt"
"$JAVA_HOME/bin/javac" --release 11 -encoding UTF-8 \
  -classpath "$platform:$build/onnxruntime.jar" -d "$build/classes" @"$build/sources.txt"
find "$build/classes" -name '*.class' -print > "$build/classes.txt"
"$tools/d8" --release --lib "$platform" --min-api 26 --output "$build/dex" \
  "$build/onnxruntime.jar" @"$build/classes.txt"

python3 - "$runtime" "$build" "$nara_assets" <<'PY'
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
    for asset_root in (Path("app/src/main/assets"), Path(argv[3])):
        for asset in sorted(asset_root.rglob("*")):
            if asset.is_file():
                mode = ZIP_STORED if asset.suffix in (".onnx", ".lm") else ZIP_DEFLATED
                archive.write(asset, Path("assets") / asset.relative_to(asset_root), compress_type=mode)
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
