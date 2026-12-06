#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"

sdk="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
ndk="${ANDROID_NDK_HOME:-$sdk/ndk/28.2.13676358}"
cmake_bin="${CMAKE_BIN:-$sdk/cmake/3.22.1/bin/cmake}"
ninja_bin="${NINJA_BIN:-$sdk/cmake/3.22.1/bin/ninja}"
rev="fb34fc262c1b43f1832c7472429fb2247d650493"
llama_dir="${LLAMA_SRC_DIR:-/Users/thureinminn/.gemini/antigravity/brain/f970082e-9369-4613-a277-5c01d0e8d569/scratch/raj_build/llama.cpp-$rev}"
build_dir="build/raj-arm64"
out_dir="third-party/raj/arm64-v8a"

if [[ ! -d "$llama_dir" ]]; then
  echo "Missing llama.cpp source at $llama_dir" >&2
  exit 1
fi

rm -rf "$build_dir"
"$cmake_bin" -S native -B "$build_dir" -G Ninja \
  -DCMAKE_MAKE_PROGRAM="$ninja_bin" \
  -DCMAKE_TOOLCHAIN_FILE="$ndk/build/cmake/android.toolchain.cmake" \
  -DANDROID_ABI=arm64-v8a \
  -DANDROID_PLATFORM=android-26 \
  -DANDROID_STL=c++_static \
  -DCMAKE_BUILD_TYPE=Release \
  -DLLAMA_SRC_DIR="$llama_dir" \
  -DGGML_CPU_ARM_ARCH=armv8.2-a+dotprod+fp16

"$cmake_bin" --build "$build_dir" --target rajruntime -j "${JOBS:-8}"

mkdir -p "$out_dir"
cp -f "$build_dir/librajruntime.so" "$out_dir/librajruntime.so"
"$ndk/toolchains/llvm/prebuilt/darwin-x86_64/bin/llvm-strip" --strip-unneeded "$out_dir/librajruntime.so"
ls -lh "$out_dir/librajruntime.so"
