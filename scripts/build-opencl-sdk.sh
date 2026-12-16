#!/usr/bin/env bash
# Builds the OpenCL headers + arm64 libOpenCL.so link stub used only at build time for the Adreno GPU backend.
# The stub is never packaged (see packaging.jniLibs.excludes); on the phone the vendor driver is used.
# Usage: scripts/build-opencl-sdk.sh <out-dir>   then add  locus.openclSdk=<out-dir>  to local.properties.
set -euo pipefail
OUT=${1:?out dir}; NDK=${ANDROID_NDK:?set ANDROID_NDK}; CMAKE=${CMAKE:-cmake}; NINJA=${NINJA:-ninja}
WORK=$(mktemp -d)
git clone -q --depth 1 https://github.com/KhronosGroup/OpenCL-Headers.git "$WORK/h"
git clone -q --depth 1 https://github.com/KhronosGroup/OpenCL-ICD-Loader.git "$WORK/icd"
mkdir -p "$OUT/include" "$OUT/lib/arm64-v8a"
cp -r "$WORK/h/CL" "$OUT/include/"
"$CMAKE" -G Ninja -S "$WORK/icd" -B "$WORK/b" -DCMAKE_MAKE_PROGRAM="$NINJA" -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
  -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=29 -DOPENCL_ICD_LOADER_HEADERS_DIR="$OUT/include" -DCMAKE_BUILD_TYPE=Release -DBUILD_TESTING=OFF
"$CMAKE" --build "$WORK/b"
cp "$WORK/b/libOpenCL.so" "$OUT/lib/arm64-v8a/"
echo "OpenCL SDK ready in $OUT"
