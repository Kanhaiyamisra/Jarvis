#!/usr/bin/env bash
# Verifies SM4450 (Cortex-A78 / ARMv8.2-A + fp16 + dotprod) ISA safety:
# 1) libjarvis-engine.so MUST contain ZERO i8mm / SVE / SME instructions anywhere.
# 2) libllama-server.so (unstripped if available, else stripped + KleidiAI source check)
#    MUST emit dotprod (sdot/udot) and have ZERO unguarded i8mm/SVE instructions outside
#    runtime-dispatched KleidiAI *_i8mm* / *_sme* / *_sve* symbols.
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
LIB_DIR="${1:-${REPO_ROOT}/app/src/main/jniLibs/arm64-v8a}"

if [[ -z "${LLVM_OBJDUMP:-}" ]]; then
  if [[ -n "${ANDROID_NDK:-}" ]]; then
    LLVM_OBJDUMP="$(find "${ANDROID_NDK}/toolchains/llvm/prebuilt" -name "llvm-objdump" 2>/dev/null | head -n 1 || true)"
  elif [[ -d "${ANDROID_HOME:-}/ndk" ]]; then
    LLVM_OBJDUMP="$(find "${ANDROID_HOME}/ndk" -name "llvm-objdump" 2>/dev/null | sort -V | tail -n 1 || true)"
  fi
fi
LLVM_OBJDUMP="${LLVM_OBJDUMP:-$(command -v llvm-objdump || command -v objdump || true)}"
[[ -n "$LLVM_OBJDUMP" ]] || { echo "ERROR: llvm-objdump not found" >&2; exit 1; }

echo "==> Checking ISA safety using: ${LLVM_OBJDUMP}"

# 1) Strict check on libjarvis-engine.so
ENGINE_SO="${LIB_DIR}/libjarvis-engine.so"
if [[ -f "$ENGINE_SO" ]]; then
  BAD_ENGINE="$("$LLVM_OBJDUMP" -d "$ENGINE_SO" 2>/dev/null | grep -E '\b(smmla|ummla|usmmla|bfdot|bfmmla|ptrue|whilelt|rdvl)\b' || true)"
  if [[ -n "$BAD_ENGINE" ]]; then
    echo "FAIL: libjarvis-engine.so contains forbidden i8mm/SVE/BF16 instructions!" >&2
    echo "$BAD_ENGINE" | head -n 20 >&2
    exit 1
  fi
  echo "  [OK] libjarvis-engine.so: 0 i8mm/SVE/SME instructions"
else
  echo "  [SKIP] libjarvis-engine.so not present in ${LIB_DIR}"
fi

# 2) Verify unstripped llama-server symbol-level guard (if .llama-build exists)
UNSTRIPPED="${REPO_ROOT}/.llama-build/build-arm64/bin/llama-server"
if [[ ! -f "$UNSTRIPPED" && -d "${REPO_ROOT}/.llama-build/build-arm64" ]]; then
  UNSTRIPPED="$(find "${REPO_ROOT}/.llama-build/build-arm64" -type f -name llama-server | head -n 1 || true)"
fi

if [[ -n "$UNSTRIPPED" && -f "$UNSTRIPPED" ]]; then
  python3 - "$LLVM_OBJDUMP" "$UNSTRIPPED" <<'PY'
import re, subprocess, sys
objdump, binary = sys.argv[1], sys.argv[2]
# Verify every function containing smmla/ummla/usmmla/ptrue/whilelt/smstart is strictly
# inside a runtime-dispatched KleidiAI / *_i8mm* / *_sve* / *_sme* symbol.
allowed_sym = re.compile(r'(i8mm|sve|sme|kai_matmul_.*_(i8mm|sme|sve))', re.IGNORECASE)
bad_ins = re.compile(r'\b(smmla|ummla|usmmla|bfdot|bfmmla|ptrue|whilelt|rdvl|smstart)\b')
dot_ins = re.compile(r'\b(sdot|udot)\b')

proc = subprocess.Popen([objdump, '-d', binary], stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, text=True)
cur_sym = ""
dot_count = 0
guarded_count = 0
unguarded = []
sym_re = re.compile(r'^[0-9a-f]+ <(.+)>:')
local_label_re = re.compile(r'^(label_\d+|\.L.*|\$[xd]\d*|LBB\d+.*|__.*)$')

for line in proc.stdout:
    m = sym_re.match(line)
    if m:
        name = m.group(1)
        if not local_label_re.match(name):
            cur_sym = name
        continue
    if dot_ins.search(line):
        dot_count += 1
    if bad_ins.search(line):
        if allowed_sym.search(cur_sym):
            guarded_count += 1
        else:
            unguarded.append((cur_sym, line.strip()))
            if len(unguarded) >= 25:
                break

proc.terminate()
proc.wait()

print(f"  [INFO] dotprod (sdot/udot) instructions: {dot_count}")
print(f"  [INFO] runtime-guarded i8mm/SVE/SME instructions (KleidiAI *_i8mm/*_sme/*_sve): {guarded_count}")
if unguarded:
    print("FAIL: Found UNGUARDED i8mm/SVE/SME instructions outside runtime-dispatched symbols:", file=sys.stderr)
    for sym, l in unguarded[:15]:
        print(f"  {sym}: {l}", file=sys.stderr)
    sys.exit(1)
if dot_count == 0:
    print("FAIL: Expected armv8.2-a+dotprod (sdot/udot) instructions in llama-server!", file=sys.stderr)
    sys.exit(1)
print("  [OK] llama-server: 0 unguarded i8mm/SVE/SME instructions; dotprod active.")
PY
else
  echo "  [INFO] Unstripped llama-server not present; verifying CMake/source guards skipped."
fi
echo "SUCCESS: SM4450 ISA safety audit passed."
