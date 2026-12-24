#!/usr/bin/env bash
# Cross-compiles upstream ggml-org/llama.cpp (pinned b13648) tuned specifically for
# Poco M6 Plus 5G / SM4450 (2x Cortex-A78 + 6x Cortex-A55, ARMv8.2-A + fp16 + dotprod, NO i8mm/sve)
# with thin LTO, ARM KleidiAI runtime-dispatched kernels, and 16 KB ELF page alignment.
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
LLAMA_TAG="${LLAMA_TAG:-b13648}"
LLAMA_COMMIT="${LLAMA_COMMIT:-4ad6576f7e67ee72ca812e6619a0333302aafc8f}"
WORK_DIR="${LLAMA_WORK_DIR:-${REPO_ROOT}/.llama-build}"
SRC_DIR="${WORK_DIR}/llama.cpp"
BUILD_DIR="${WORK_DIR}/build-arm64"
OUT_LIB_DIR="${REPO_ROOT}/app/src/main/jniLibs/arm64-v8a"

if [[ -z "${ANDROID_NDK:-}" ]]; then
  if [[ -n "${ANDROID_NDK_HOME:-}" ]]; then
    ANDROID_NDK="$ANDROID_NDK_HOME"
  elif [[ -d "${ANDROID_HOME:-}/ndk" ]]; then
    ANDROID_NDK="$(find "${ANDROID_HOME}/ndk" -maxdepth 1 -mindepth 1 -type d | sort -V | tail -n 1)"
  fi
fi

[[ -n "${ANDROID_NDK:-}" && -f "${ANDROID_NDK}/build/cmake/android.toolchain.cmake" ]] || {
  echo "ERROR: ANDROID_NDK (r28+) not found. Set ANDROID_NDK or install under ANDROID_HOME/ndk." >&2
  exit 1
}

echo "==> Using NDK: ${ANDROID_NDK}"
mkdir -p "$WORK_DIR" "$OUT_LIB_DIR"

if [[ ! -d "${SRC_DIR}/.git" ]]; then
  echo "==> Cloning ggml-org/llama.cpp @ ${LLAMA_COMMIT} (${LLAMA_TAG})"
  git init "$SRC_DIR"
  git -C "$SRC_DIR" remote add origin https://github.com/ggml-org/llama.cpp.git
  git -C "$SRC_DIR" fetch --depth 1 origin "$LLAMA_COMMIT"
  git -C "$SRC_DIR" checkout --detach FETCH_HEAD
fi

ACTUAL_SHA="$(git -C "$SRC_DIR" rev-parse HEAD)"
echo "==> llama.cpp HEAD: ${ACTUAL_SHA}"

# SM4450-EXACT BASELINE: armv8.2-a+fp16+dotprod (NO global +i8mm / +sve / +sme!).
# GGML_CPU_KLEIDIAI=ON retains getauxval(AT_HWCAP/AT_HWCAP2)-guarded runtime dispatch
# so modern Armv9 phones still get i8mm/sme while Cortex-A78 never hits SIGILL.
LINKER_16K="-Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384"
OPT_FLAGS="-O3 -fomit-frame-pointer -funroll-loops -DNDEBUG"
LTO_FLAG="${JARVIS_LLAMA_LTO:--flto=thin}"

cmake -S "$SRC_DIR" -B "$BUILD_DIR" \
  -DCMAKE_TOOLCHAIN_FILE="${ANDROID_NDK}/build/cmake/android.toolchain.cmake" \
  -DANDROID_ABI=arm64-v8a \
  -DANDROID_PLATFORM=android-28 \
  -DANDROID_STL=c++_static \
  -DCMAKE_BUILD_TYPE=Release \
  -DCMAKE_C_FLAGS_RELEASE="${OPT_FLAGS} ${LTO_FLAG}" \
  -DCMAKE_CXX_FLAGS_RELEASE="${OPT_FLAGS} ${LTO_FLAG}" \
  -DCMAKE_EXE_LINKER_FLAGS="${LINKER_16K} ${LTO_FLAG}" \
  -DCMAKE_SHARED_LINKER_FLAGS="${LINKER_16K} ${LTO_FLAG}" \
  -DBUILD_SHARED_LIBS=OFF \
  -DGGML_NATIVE=OFF \
  -DGGML_OPENMP=OFF \
  -DGGML_LLAMAFILE=OFF \
  -DGGML_CPU_AARCH64=ON \
  -DGGML_CPU_ARM_ARCH=armv8.2-a+fp16+dotprod \
  -DGGML_CPU_KLEIDIAI=ON \
  -DLLAMA_OPENSSL=OFF \
  -DLLAMA_BUILD_COMMON=ON \
  -DLLAMA_BUILD_TOOLS=ON \
  -DLLAMA_BUILD_SERVER=ON \
  -DLLAMA_BUILD_UI=OFF \
  -DLLAMA_BUILD_TESTS=OFF \
  -DLLAMA_BUILD_EXAMPLES=OFF \
  -DLLAMA_BUILD_APP=OFF \
  -DLLAMA_BUILD_NUMBER=13648 \
  -DLLAMA_BUILD_COMMIT="${ACTUAL_SHA:0:9}"

NPROC="$(nproc 2>/dev/null || echo 4)"
echo "==> Building SM4450-tuned llama-server target with -j${NPROC}"
cmake --build "$BUILD_DIR" --config Release --target llama-server -j"${NPROC}"

SERVER_BIN="$(find "$BUILD_DIR" -type f -name "llama-server" | head -n 1)"
[[ -n "$SERVER_BIN" && -f "$SERVER_BIN" ]] || {
  echo "ERROR: built llama-server binary not found under ${BUILD_DIR}" >&2
  exit 1
}

STRIP_BIN="$(find "${ANDROID_NDK}/toolchains/llvm/prebuilt" -name "llvm-strip" 2>/dev/null | head -n 1 || true)"
[[ -n "$STRIP_BIN" && -x "$STRIP_BIN" ]] || {
  echo "ERROR: llvm-strip not found under ${ANDROID_NDK}/toolchains/llvm/prebuilt" >&2
  exit 1
}
cp -f "$SERVER_BIN" "${OUT_LIB_DIR}/libllama-server.so"
"$STRIP_BIN" --strip-all "${OUT_LIB_DIR}/libllama-server.so"
chmod 0755 "${OUT_LIB_DIR}/libllama-server.so"

ls -lh "${OUT_LIB_DIR}/libllama-server.so"
echo "==> Built & stripped SM4450 libllama-server.so (armv8.2-a+fp16+dotprod, LTO, KleidiAI, 16 KB aligned)"
