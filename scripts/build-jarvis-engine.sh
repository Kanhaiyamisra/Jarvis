#!/usr/bin/env bash
# Builds the custom SM4450-optimized C++ NDK native engine (libjarvis-engine.so).
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
SRC_DIR="${REPO_ROOT}/core-engine/src/main/cpp"
BUILD_DIR="${JARVIS_ENGINE_BUILD_DIR:-${REPO_ROOT}/.jarvis-engine-build}"
OUT_LIB_DIR="${REPO_ROOT}/app/src/main/jniLibs/arm64-v8a"

if [[ -z "${ANDROID_NDK:-}" ]]; then
  if [[ -n "${ANDROID_NDK_HOME:-}" ]]; then
    ANDROID_NDK="$ANDROID_NDK_HOME"
  elif [[ -d "${ANDROID_HOME:-}/ndk" ]]; then
    ANDROID_NDK="$(find "${ANDROID_HOME}/ndk" -maxdepth 1 -mindepth 1 -type d | sort -V | tail -n 1)"
  fi
fi

[[ -n "${ANDROID_NDK:-}" && -f "${ANDROID_NDK}/build/cmake/android.toolchain.cmake" ]] || {
  echo "ERROR: ANDROID_NDK (r28+) not found." >&2
  exit 1
}

echo "==> Building libjarvis-engine.so with NDK: ${ANDROID_NDK}"
mkdir -p "$BUILD_DIR" "$OUT_LIB_DIR"

cmake -S "$SRC_DIR" -B "$BUILD_DIR" -G Ninja \
  -DCMAKE_TOOLCHAIN_FILE="${ANDROID_NDK}/build/cmake/android.toolchain.cmake" \
  -DANDROID_ABI=arm64-v8a \
  -DANDROID_PLATFORM=android-28 \
  -DANDROID_STL=c++_static \
  -DCMAKE_BUILD_TYPE=Release

cmake --build "$BUILD_DIR" --config Release

SO_FILE="${BUILD_DIR}/libjarvis-engine.so"
[[ -f "$SO_FILE" ]] || { echo "ERROR: libjarvis-engine.so not produced" >&2; exit 1; }

STRIP_BIN="$(find "${ANDROID_NDK}/toolchains/llvm/prebuilt" -name "llvm-strip" 2>/dev/null | head -n 1 || true)"
[[ -n "$STRIP_BIN" && -x "$STRIP_BIN" ]] || { echo "ERROR: llvm-strip not found" >&2; exit 1; }

cp -f "$SO_FILE" "${OUT_LIB_DIR}/libjarvis-engine.so"
"$STRIP_BIN" --strip-all "${OUT_LIB_DIR}/libjarvis-engine.so"
chmod 0755 "${OUT_LIB_DIR}/libjarvis-engine.so"

ls -lh "${OUT_LIB_DIR}/libjarvis-engine.so"
echo "==> Built & stripped libjarvis-engine.so (armv8.2-a+fp16+dotprod, LTO, 16 KB aligned)"
