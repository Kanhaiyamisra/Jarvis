#!/usr/bin/env bash
# Fails CI if ANY .so in app/src/main/jniLibs/arm64-v8a/:
#   1) violates Android 15/16 16 KB ELF page alignment (PT_LOAD p_align < 0x4000)
#   2) has an unbundled non-system DT_NEEDED shared library
#   3) retains a hardcoded /data/data/com.termux RUNPATH/RPATH
#   4) uses an illegal versioned filename (must match lib*.so)
# Optional arg: path to APK to also run zipalign -c -P 16 -v 4.
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
LIB_DIR="${1:-${REPO_ROOT}/android/app/src/main/jniLibs/arm64-v8a}"
APK_PATH="${2:-}"

READELF_BIN="$(command -v llvm-readelf || command -v readelf || true)"
[[ -n "$READELF_BIN" ]] || { echo "ERROR: neither llvm-readelf nor readelf found" >&2; exit 1; }
[[ -d "$LIB_DIR" ]] || { echo "ERROR: directory not found: $LIB_DIR" >&2; exit 1; }

python3 - "$READELF_BIN" "$LIB_DIR" <<'PY'
import sys, os, re, subprocess

readelf, lib_dir = sys.argv[1], sys.argv[2]

# Android NDK bionic system libraries always provided by the OS linker
SYSTEM_LIBS = {
    "libc.so", "libm.so", "libdl.so", "liblog.so", "libz.so",
    "libandroid.so", "libmediandk.so", "libOpenSLES.so", "libaaudio.so",
    "libEGL.so", "libGLESv2.so", "libGLESv3.so", "libvulkan.so",
    "libjnigraphics.so", "libnativewindow.so", "libneuralnetworks.so",
    "libcamera2ndk.so", "libbinder_ndk.so", "libstdc++.so",
}

entries = sorted(f for f in os.listdir(lib_dir) if os.path.isfile(os.path.join(lib_dir, f)))
if not entries:
    raise SystemExit(f"ERROR: no files found in {lib_dir}")

bundled = set(entries)
errors = []

print(f"Auditing {len(entries)} files in {lib_dir} using {readelf}")
total_bytes = 0
for name in entries:
    fp = os.path.join(lib_dir, name)
    sz = os.path.getsize(fp)
    total_bytes += sz

    if not (name.startswith("lib") and name.endswith(".so")):
        errors.append(f"Illegal jniLibs filename (must match lib*.so): {name}")

    phdr = subprocess.check_output([readelf, "-lW", fp], text=True, stderr=subprocess.STDOUT)
    aligns = [int(a, 16) for a in re.findall(r"^\s*LOAD\s+.*\s+(0x[0-9a-fA-F]+)\s*$", phdr, re.M)]
    if not aligns:
        errors.append(f"{name}: no PT_LOAD segments found")
        min_align = 0
    else:
        min_align = min(aligns)
        if min_align < 0x4000:
            errors.append(f"{name}: PT_LOAD p_align {hex(min_align)} < 0x4000 (16 KB required)")

    dyn = subprocess.check_output([readelf, "-d", fp], text=True, stderr=subprocess.STDOUT)
    needed = re.findall(r"\(NEEDED\)\s+Shared library: \[(.+?)\]", dyn)
    runpaths = re.findall(r"\((?:RPATH|RUNPATH)\)\s+Library (?:rpath|runpath): \[(.+?)\]", dyn)
    soname = re.findall(r"\(SONAME\)\s+Library soname: \[(.+?)\]", dyn)

    for rp in runpaths:
        if "com.termux" in rp:
            errors.append(f"{name}: leftover Termux RUNPATH/RPATH: {rp}")

    missing = [n for n in needed if n not in SYSTEM_LIBS and n not in bundled]
    if missing:
        errors.append(f"{name}: missing DT_NEEDED libs in jniLibs: {missing}")

    status = "OK" if min_align >= 0x4000 and not missing else "FAIL"
    print(f"  [{status}] {name:<28} {sz/1024/1024:6.2f} MB  p_align={hex(min_align):<8} soname={soname} needed={needed}")

print(f"\nTotal uncompressed size: {total_bytes/1024/1024:.2f} MB across {len(entries)} files")
if errors:
    print("\nFAILURES:", file=sys.stderr)
    for e in errors:
        print(f"  - {e}", file=sys.stderr)
    raise SystemExit(1)

print("SUCCESS: All binaries pass 16 KB alignment, naming, RUNPATH, and DT_NEEDED closure checks.")
PY

if [[ -n "$APK_PATH" ]]; then
  [[ -f "$APK_PATH" ]] || { echo "ERROR: APK not found: $APK_PATH" >&2; exit 1; }
  ZIPALIGN_BIN="$(command -v zipalign || find "${ANDROID_HOME:-/opt/android-sdk}/build-tools" -name zipalign 2>/dev/null | sort -V | tail -n 1 || true)"
  [[ -n "$ZIPALIGN_BIN" ]] || { echo "ERROR: zipalign not found" >&2; exit 1; }
  echo "==> Verifying 16 KB APK zip alignment: ${APK_PATH}"
  "$ZIPALIGN_BIN" -c -P 16 -v 4 "$APK_PATH"
fi
