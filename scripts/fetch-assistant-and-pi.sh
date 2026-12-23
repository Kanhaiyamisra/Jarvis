#!/usr/bin/env bash
# Reproducibly fetches and bundles:
#   1) sherpa-onnx v2.0.4 static-linked ONNXRuntime AAR -> libsherpa-onnx-jni.so (16 KB aligned) + jar
#   2) sherpa-onnx Gigaspeech 3.3M INT8 KWS model -> feature-assistant/src/main/assets/kws/
#   3) Unmodified @earendil-works/pi-coding-agent@1.11.0 + web extension deps -> pi-agent.tar.gz
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
SHERPA_VERSION="${SHERPA_VERSION:-2.0.4}"
PI_VERSION="${PI_VERSION:-1.11.0}"
CACHE_DIR="${REPO_ROOT}/.runtime-cache/v1"
mkdir -p "$CACHE_DIR" \
  "${REPO_ROOT}/app/src/main/jniLibs/arm64-v8a" \
  "${REPO_ROOT}/feature-assistant/libs" \
  "${REPO_ROOT}/feature-assistant/src/main/assets/kws" \
  "${REPO_ROOT}/feature-workspace/src/main/assets/pi-bundle"

AAR_FILE="${CACHE_DIR}/sherpa-onnx-static-${SHERPA_VERSION}.aar"
if [[ ! -s "$AAR_FILE" ]]; then
  echo "==> Downloading sherpa-onnx-static-link-onnxruntime-${SHERPA_VERSION}.aar"
  curl -fsSL -o "$AAR_FILE" \
    "https://github.com/k2-fsa/sherpa-onnx/releases/download/v${SHERPA_VERSION}/sherpa-onnx-static-link-onnxruntime-${SHERPA_VERSION}.aar"
fi

rm -rf "${CACHE_DIR}/sherpa_aar"
mkdir -p "${CACHE_DIR}/sherpa_aar"
unzip -q "$AAR_FILE" -d "${CACHE_DIR}/sherpa_aar"
cp -f "${CACHE_DIR}/sherpa_aar/jni/arm64-v8a/libsherpa-onnx-jni.so" \
  "${REPO_ROOT}/app/src/main/jniLibs/arm64-v8a/libsherpa-onnx-jni.so"
chmod 0755 "${REPO_ROOT}/app/src/main/jniLibs/arm64-v8a/libsherpa-onnx-jni.so"
cp -f "${CACHE_DIR}/sherpa_aar/classes.jar" \
  "${REPO_ROOT}/feature-assistant/libs/sherpa-onnx-${SHERPA_VERSION}.jar"

KWS_ARCHIVE="${CACHE_DIR}/kws-gigaspeech-3.3M-mobile.tar.bz2"
if [[ ! -s "$KWS_ARCHIVE" ]]; then
  echo "==> Downloading sherpa-onnx-kws-zipformer-gigaspeech-3.3M-2024-01-01-mobile.tar.bz2"
  curl -fsSL -o "$KWS_ARCHIVE" \
    "https://github.com/k2-fsa/sherpa-onnx/releases/download/kws-models/sherpa-onnx-kws-zipformer-gigaspeech-3.3M-2024-01-01-mobile.tar.bz2"
fi

rm -rf "${CACHE_DIR}/kws"
mkdir -p "${CACHE_DIR}/kws"
tar -xjf "$KWS_ARCHIVE" -C "${CACHE_DIR}/kws"
KWS_SRC="$(find "${CACHE_DIR}/kws" -maxdepth 1 -mindepth 1 -type d | head -n 1)"
cp -f \
  "${KWS_SRC}/encoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx" \
  "${KWS_SRC}/decoder-epoch-12-avg-2-chunk-16-left-64.onnx" \
  "${KWS_SRC}/joiner-epoch-12-avg-2-chunk-16-left-64.int8.onnx" \
  "${KWS_SRC}/tokens.txt" \
  "${KWS_SRC}/bpe.model" \
  "${REPO_ROOT}/feature-assistant/src/main/assets/kws/"

echo "==> Bundling unmodified @earendil-works/pi-coding-agent@${PI_VERSION} + web extension deps"
PI_WORK="${CACHE_DIR}/pi_pkg"
rm -rf "$PI_WORK"
mkdir -p "$PI_WORK"
cat > "${PI_WORK}/package.json" <<EOF
{
  "name": "jarvis-pi-bundle",
  "private": true,
  "dependencies": {
    "@earendil-works/pi-coding-agent": "${PI_VERSION}",
    "linkedom": "0.18.15",
    "@mozilla/readability": "0.6.0",
    "turndown": "7.2.5",
    "turndown-plugin-gfm": "1.0.2"
  }
}
EOF
npm --prefix "$PI_WORK" install --omit=dev --no-audit --no-fund --ignore-scripts
tar --exclude='*.map' --exclude='CHANGELOG.md' --exclude='*/docs/*' --exclude='*/examples/*' --exclude='*/test/*' --exclude='*/tests/*' \
  -czf "${REPO_ROOT}/feature-workspace/src/main/assets/pi-bundle/pi-agent.tar.gz" \
  -C "$PI_WORK" package.json node_modules

echo "==> Ready: libsherpa-onnx-jni.so, sherpa-onnx-${SHERPA_VERSION}.jar, INT8 KWS assets, and pi-agent.tar.gz"
