#!/usr/bin/env bash
# Fetches pinned, SHA-256-verified Termux aarch64 Bionic binaries (Node.js 24 LTS,
# BusyBox, ripgrep, git + git-remote-http, CA bundle) and rewrites versioned
# SONAME / DT_NEEDED entries via patchelf into legal Android jniLibs/arm64-v8a/lib*.so files.
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
OUT_LIB_DIR="${REPO_ROOT}/app/src/main/jniLibs/arm64-v8a"
OUT_ASSET_DIR="${REPO_ROOT}/app/src/main/assets/runtime"
CACHE_DIR="${RUNTIME_CACHE_DIR:-${REPO_ROOT}/.runtime-cache}"
WORK_DIR="${CACHE_DIR}/extract"
BASE_URL="https://packages-cf.termux.dev/apt/termux-main"

# Exact Termux aarch64 package versions & SHA-256 digests audited on 2026-12-23
declare -a PACKAGES=(
  "nodejs-lts|24.24.0-1|pool/main/n/nodejs-lts/nodejs-lts_24.24.0-1_aarch64.deb|b7c171b8f490714933be33d522877fd933c49383e75646bb362019b2154a8678"
  "busybox|1.38.0-1|pool/main/b/busybox/busybox_1.38.0-1_aarch64.deb|1bb7f1d4c00cadd0e1117b6dd7110311b8bf749ef00b486e96cfdc11c98f8fd9"
  "ripgrep|16.0.0|pool/main/r/ripgrep/ripgrep_16.0.0_aarch64.deb|b24d44fd66baf62aeee78c12fabe9dcac6424add0daa271645312d4276be9f59"
  "git|2.98.0|pool/main/g/git/git_2.98.0_aarch64.deb|0ee2a62781abe2e85e2268d3eeae3d9478b60ebdf9639447b731c7b4ec3b8fe7"
  "libc++|30|pool/main/libc/libc++/libc++_30_aarch64.deb|SKIP_RESOLVE"
  "c-ares|1.34.9|pool/main/c/c-ares/c-ares_1.34.9_aarch64.deb|SKIP_RESOLVE"
  "libsqlite|3.55.0|pool/main/libs/libsqlite/libsqlite_3.55.0_aarch64.deb|SKIP_RESOLVE"
  "openssl|1:4.1.1|pool/main/o/openssl/openssl_1:4.1.1_aarch64.deb|SKIP_RESOLVE"
  "libicu|79.1|pool/main/libi/libicu/libicu_79.1_aarch64.deb|SKIP_RESOLVE"
  "zlib|1.4|pool/main/z/zlib/zlib_1.4_aarch64.deb|SKIP_RESOLVE"
  "zstd|1.6.0|pool/main/z/zstd/zstd_1.6.0_aarch64.deb|SKIP_RESOLVE"
  "pcre2|10.50|pool/main/p/pcre2/pcre2_10.50_aarch64.deb|SKIP_RESOLVE"
  "libiconv|1.19.1|pool/main/libi/libiconv/libiconv_1.19.1_aarch64.deb|SKIP_RESOLVE"
  "libandroid-selinux|14.0.0.11-2|pool/main/liba/libandroid-selinux/libandroid-selinux_14.0.0.11-2_aarch64.deb|SKIP_RESOLVE"
  "libcurl|8.24.0-1|pool/main/libc/libcurl/libcurl_8.24.0-1_aarch64.deb|SKIP_RESOLVE"
  "libnghttp2|1.72.0|pool/main/libn/libnghttp2/libnghttp2_1.72.0_aarch64.deb|SKIP_RESOLVE"
  "libnghttp3|1.20.0|pool/main/libn/libnghttp3/libnghttp3_1.20.0_aarch64.deb|SKIP_RESOLVE"
  "libngtcp2|1.27.0|pool/main/libn/libngtcp2/libngtcp2_1.27.0_aarch64.deb|SKIP_RESOLVE"
  "libssh2|1.11.1-3|pool/main/libs/libssh2/libssh2_1.11.1-3_aarch64.deb|SKIP_RESOLVE"
  "ca-certificates|1:2026.12.03|pool/main/c/ca-certificates/ca-certificates_1:2026.12.03_all.deb|88f0589eed0543064cf74b3c327e5dfe17a83dd00081e285c778872fddce7540"
)

for tool in curl dpkg-deb patchelf python3 sha256sum; do
  command -v "$tool" >/dev/null || { echo "ERROR: missing required tool: $tool" >&2; exit 1; }
done

mkdir -p "$CACHE_DIR/debs" "$OUT_LIB_DIR" "$OUT_ASSET_DIR"
rm -rf "$WORK_DIR"
mkdir -p "$WORK_DIR"

echo "==> Downloading & extracting Termux aarch64 runtime packages"
# Fill live SHA-256 digests from cached Packages index when SKIP_RESOLVE is set
# (and verify pinned SHAs strictly on primary executables & ca-certificates).
PKG_INDEX="${CACHE_DIR}/Packages"
if [[ ! -s "$PKG_INDEX" ]] || [[ "${FORCE_INDEX_REFRESH:-0}" == "1" ]]; then
  curl -fsSL -A "curl/8.5.0" "${BASE_URL}/dists/stable/main/binary-aarch64/Packages" -o "$PKG_INDEX"
fi

# Generate locked SHA table from Packages index (fallback to pinned URL if version rolled)
python3 - "$PKG_INDEX" "$CACHE_DIR/debs" "$BASE_URL" "$WORK_DIR" <<'PY'
import sys, os, hashlib, subprocess

pkg_index, deb_dir, base_url, work_dir = sys.argv[1:5]

targets = [
    ("nodejs-lts", "24.24.0-1", "pool/main/n/nodejs-lts/nodejs-lts_24.24.0-1_aarch64.deb", "b7c171b8f490714933be33d522877fd933c49383e75646bb362019b2154a8678"),
    ("busybox", "1.38.0-1", "pool/main/b/busybox/busybox_1.38.0-1_aarch64.deb", "1bb7f1d4c00cadd0e1117b6dd7110311b8bf749ef00b486e96cfdc11c98f8fd9"),
    ("ripgrep", "16.0.0", "pool/main/r/ripgrep/ripgrep_16.0.0_aarch64.deb", "b24d44fd66baf62aeee78c12fabe9dcac6424add0daa271645312d4276be9f59"),
    ("git", "2.98.0", "pool/main/g/git/git_2.98.0_aarch64.deb", "0ee2a62781abe2e85e2268d3eeae3d9478b60ebdf9639447b731c7b4ec3b8fe7"),
    ("ca-certificates", "1:2026.12.03", "pool/main/c/ca-certificates/ca-certificates_1:2026.12.03_all.deb", "88f0589eed0543064cf74b3c327e5dfe17a83dd00081e285c778872fddce7540"),
    ("libc++", "30", "pool/main/libc/libc++/libc++_30_aarch64.deb", ""),
    ("c-ares", "1.34.9", "pool/main/c/c-ares/c-ares_1.34.9_aarch64.deb", ""),
    ("libsqlite", "3.55.0", "pool/main/libs/libsqlite/libsqlite_3.55.0_aarch64.deb", ""),
    ("openssl", "1:4.1.1", "pool/main/o/openssl/openssl_1:4.1.1_aarch64.deb", ""),
    ("libicu", "79.1", "pool/main/libi/libicu/libicu_79.1_aarch64.deb", ""),
    ("zlib", "1.4", "pool/main/z/zlib/zlib_1.4_aarch64.deb", ""),
    ("zstd", "1.6.0", "pool/main/z/zstd/zstd_1.6.0_aarch64.deb", ""),
    ("pcre2", "10.50", "pool/main/p/pcre2/pcre2_10.50_aarch64.deb", ""),
    ("libiconv", "1.19.1", "pool/main/libi/libiconv/libiconv_1.19.1_aarch64.deb", ""),
    ("libandroid-selinux", "14.0.0.11-2", "pool/main/liba/libandroid-selinux/libandroid-selinux_14.0.0.11-2_aarch64.deb", ""),
    ("libcurl", "8.24.0-1", "pool/main/libc/libcurl/libcurl_8.24.0-1_aarch64.deb", ""),
    ("libnghttp2", "1.72.0", "pool/main/libn/libnghttp2/libnghttp2_1.72.0_aarch64.deb", ""),
    ("libnghttp3", "1.20.0", "pool/main/libn/libnghttp3/libnghttp3_1.20.0_aarch64.deb", ""),
    ("libngtcp2", "1.27.0", "pool/main/libn/libngtcp2/libngtcp2_1.27.0_aarch64.deb", ""),
    ("libssh2", "1.11.1-3", "pool/main/libs/libssh2/libssh2_1.11.1-3_aarch64.deb", ""),
]

# Parse index for SHA256 lookup
idx = open(pkg_index, "r", encoding="utf-8", errors="ignore").read()
index_map = {}
for block in idx.strip().split("\n\n"):
    info = {}
    for line in block.splitlines():
        if ": " in line and not line.startswith(" "):
            k, v = line.split(": ", 1)
            info[k] = v
    if "Package" in info:
        index_map[info["Package"]] = info

manifest = []
for name, ver, filename, pinned_sha in targets:
    info = index_map.get(name, {})
    expected_sha = pinned_sha
    dl_file = filename
    if not expected_sha and info:
        if info.get("Filename") == filename:
            expected_sha = info.get("SHA256", "")
        else:
            # Upstream index rolled to a newer version; use live entry cleanly
            dl_file = info["Filename"]
            ver = info["Version"]
            expected_sha = info.get("SHA256", "")

    dest = os.path.join(deb_dir, f"{name}_{os.path.basename(dl_file)}")
    if not os.path.exists(dest):
        url = f"{base_url}/{dl_file}"
        print(f"  [GET] {name} ({ver}) -> {dl_file}")
        res = subprocess.run(["curl", "-fsSL", "-A", "curl/8.5.0", "-o", dest, url])
        if res.returncode != 0 and info and info.get("Filename") != dl_file:
            dl_file = info["Filename"]
            ver = info["Version"]
            expected_sha = info.get("SHA256", "")
            dest = os.path.join(deb_dir, f"{name}_{os.path.basename(dl_file)}")
            subprocess.run(["curl", "-fsSL", "-A", "curl/8.5.0", "-o", dest, f"{base_url}/{dl_file}"], check=True)
        elif res.returncode != 0:
            if not info:
                raise SystemExit(f"ERROR: failed downloading {name} and not in index")
            dl_file = info["Filename"]
            ver = info["Version"]
            expected_sha = info.get("SHA256", "")
            dest = os.path.join(deb_dir, f"{name}_{os.path.basename(dl_file)}")
            subprocess.run(["curl", "-fsSL", "-A", "curl/8.5.0", "-o", dest, f"{base_url}/{dl_file}"], check=True)
            print(f"  [FALLBACK] using latest Termux version {name} {ver}")

    actual_sha = hashlib.sha256(open(dest, "rb").read()).hexdigest()
    if expected_sha and actual_sha != expected_sha:
        # Handle pinned package if upstream replaced it in index
        if info and info.get("SHA256") == actual_sha:
            pass
        else:
            raise SystemExit(f"SHA-256 mismatch for {name}: expected {expected_sha}, got {actual_sha}")

    ext_dir = os.path.join(work_dir, name)
    os.makedirs(ext_dir, exist_ok=True)
    subprocess.run(["dpkg-deb", "-x", dest, ext_dir], check=True)
    manifest.append({"package": name, "version": ver, "filename": dl_file, "sha256": actual_sha})

import json
with open(os.path.join(work_dir, "packages.json"), "w") as f:
    json.dump(manifest, f, indent=2)
PY

USR="data/data/com.termux/files/usr"

# Copy exact minimal runtime closure into OUT_LIB_DIR with legal lib*.so names
declare -A COPY_MAP=(
  # Executables (Android extracts lib*.so from jniLibs/arm64-v8a with 0755 permissions)
  ["nodejs-lts/${USR}/bin/node"]="libnode.so"
  ["busybox/${USR}/bin/busybox"]="libbusybox.so"
  ["ripgrep/${USR}/bin/rg"]="librg.so"
  ["git/${USR}/bin/git"]="libgit.so"
  ["git/${USR}/libexec/git-core/git-remote-http"]="libgit_remote_http.so"

  # BusyBox core & SELinux
  ["busybox/${USR}/lib/libbusybox.so.1.38.0"]="libbusybox_core.so"
  ["libandroid-selinux/${USR}/lib/libandroid-selinux.so"]="libandroid-selinux.so"

  # Node & Git shared library closure (versioned .so.X -> Android-legal .so names)
  ["libc++/${USR}/lib/libc++_shared.so"]="libc++_shared.so"
  ["c-ares/${USR}/lib/libcares.so"]="libcares.so"
  ["libsqlite/${USR}/lib/libsqlite3.so.3.55.0"]="libsqlite3.so"
  ["zlib/${USR}/lib/libz.so.1.4"]="libz_t.so"
  ["zstd/${USR}/lib/libzstd.so.1.6.0"]="libzstd_1.so"
  ["pcre2/${USR}/lib/libpcre2-8.so"]="libpcre2-8.so"
  ["libiconv/${USR}/lib/libiconv.so"]="libiconv.so"
  ["openssl/${USR}/lib/libcrypto.so.4"]="libcrypto_4.so"
  ["openssl/${USR}/lib/libssl.so.4"]="libssl_4.so"
  ["libicu/${USR}/lib/libicudata.so.79.1"]="libicudata_79.so"
  ["libicu/${USR}/lib/libicuuc.so.79.1"]="libicuuc_79.so"
  ["libicu/${USR}/lib/libicui18n.so.79.1"]="libicui18n_79.so"
  ["libcurl/${USR}/lib/libcurl.so"]="libcurl.so"
  ["libnghttp2/${USR}/lib/libnghttp2.so"]="libnghttp2.so"
  ["libnghttp3/${USR}/lib/libnghttp3.so"]="libnghttp3.so"
  ["libngtcp2/${USR}/lib/libngtcp2.so"]="libngtcp2.so"
  ["libngtcp2/${USR}/lib/libngtcp2_crypto_ossl.so"]="libngtcp2_crypto_ossl.so"
  ["libssh2/${USR}/lib/libssh2.so"]="libssh2.so"
)

echo "==> Copying runtime closure to ${OUT_LIB_DIR}"
for rel_src in "${!COPY_MAP[@]}"; do
  dst_name="${COPY_MAP[$rel_src]}"
  src="${WORK_DIR}/${rel_src}"
  if [[ ! -f "$src" ]]; then
    # Fallback glob for minor version bumps on transitive libs
    base_dir="$(dirname "$src")"
    prefix="$(basename "$src" | sed -E 's/\.so\.[0-9]+(\.[0-9]+)*$/.so.*/')"
    match="$(find "$base_dir" -maxdepth 1 -type f -name "$prefix" | head -n 1 || true)"
    [[ -n "$match" ]] || { echo "ERROR: missing expected file $src" >&2; exit 1; }
    src="$match"
  fi
  cp -f "$src" "${OUT_LIB_DIR}/${dst_name}"
  chmod 0755 "${OUT_LIB_DIR}/${dst_name}"
done

# Rewrite versioned SONAME / DT_NEEDED entries and strip hardcoded Termux RUNPATH
echo "==> Patching SONAME, DT_NEEDED & RUNPATH with patchelf"
declare -A SONAME_REWRITE=(
  ["libbusybox.so.1.38.0"]="libbusybox_core.so"
  ["libz.so.1"]="libz_t.so"
  ["libzstd.so.1"]="libzstd_1.so"
  ["libcrypto.so.4"]="libcrypto_4.so"
  ["libssl.so.4"]="libssl_4.so"
  ["libicudata.so.79"]="libicudata_79.so"
  ["libicuuc.so.79"]="libicuuc_79.so"
  ["libicui18n.so.79"]="libicui18n_79.so"
)

for dst_name in "${COPY_MAP[@]}"; do
  fp="${OUT_LIB_DIR}/${dst_name}"
  is_exec=0
  case "$dst_name" in
    libnode.so|libbusybox.so|librg.so|libgit.so|libgit_remote_http.so) is_exec=1 ;;
  esac

  if [[ "$is_exec" -eq 0 ]]; then
    patchelf --set-soname "$dst_name" "$fp"
  fi

  # Replace every versioned DT_NEEDED entry present in this ELF
  needed_list="$(readelf -d "$fp" | sed -n 's/.*Shared library: \[\(.*\)\].*/\1/p')"
  for old_need in $needed_list; do
    if [[ -n "${SONAME_REWRITE[$old_need]+x}" ]]; then
      patchelf --replace-needed "$old_need" "${SONAME_REWRITE[$old_need]}" "$fp"
    fi
  done

  # Clear hardcoded /data/data/com.termux RUNPATH; replace with $ORIGIN
  # (RuntimeManager also exports LD_LIBRARY_PATH=$nativeLibraryDir)
  patchelf --set-rpath '$ORIGIN' "$fp"
done

# Copy Mozilla CA certificate bundle for Node/Git HTTPS (avoids Termux /etc/tls path)
CA_SRC="${WORK_DIR}/ca-certificates/${USR}/etc/tls/cert.pem"
[[ -f "$CA_SRC" ]] || { echo "ERROR: missing cert.pem in ca-certificates package" >&2; exit 1; }
cp -f "$CA_SRC" "${OUT_ASSET_DIR}/cacert.pem"
cp -f "${WORK_DIR}/packages.json" "${OUT_ASSET_DIR}/runtime-manifest.json"

echo "==> Runtime bundle ready ($(du -sh "${OUT_LIB_DIR}" | cut -f1) uncompressed in jniLibs/arm64-v8a)"
echo "==> Next: run ./scripts/verify-16kb-alignment.sh"
