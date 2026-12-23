# Runtime Binary Audit — Jarvis Phase 1

**Created by Kanhaiya Mishra** · Audited on **2026-12-23** · Target ABI: **`arm64-v8a`** (`minSdk 28`, `targetSdk 36`, Android 10–16 W^X compliant)

---

## 1. Inference Engine (`libllama-server.so`)

| Property | Value |
|---|---|
| **Upstream Repo** | [`ggml-org/llama.cpp`](https://github.com/ggml-org/llama.cpp) |
| **Pinned Tag / Commit** | `b13648` (`4ad6576f7e67ee72ca812e6619a0333302aafc8f`, 2026-12-23) |
| **Toolchain** | Android NDK r28+ (16 KB ELF page alignment default + explicit `-Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384`) |
| **STL** | `c++_static` *(avoids collision with Termux `libc++_shared.so` r30 required by `libnode.so`)* |
| **CMake Flags** | `-DBUILD_SHARED_LIBS=OFF -DGGML_NATIVE=OFF -DGGML_OPENMP=OFF -DGGML_LLAMAFILE=OFF -DGGML_CPU_KLEIDIAI=ON -DLLAMA_OPENSSL=OFF -DLLAMA_BUILD_COMMON=ON -DLLAMA_BUILD_TOOLS=ON -DLLAMA_BUILD_SERVER=ON -DLLAMA_BUILD_UI=OFF` |
| **KleidiAI** | `ARM-software/kleidiai` **`v1.32.0`** (auto-fetched by CMake `FetchContent` with MD5 check; runtime-dispatched — safe for SM4450 Cortex-A78/A55 without `+i8mm`!) |
| **Multimodal (`mtmd`)** | Enabled (`--mmproj` supported; mutually exclusive with `--spec-type draft-mtp`) |
| **Verified `b13648` Flags** | `-lm mmap` (never `mlock`), `-fa on`, `-ctk/-ctv`, `-t/-tb`, `-C/--cpu-mask`, `-Cb/--cpu-mask-batch`, `--cache-ram`, `--cache-disk`, `--cache-disk-max-size`, `--cache-disk-min-tokens`, `--slot-save-path`, `--jinja`, `--reasoning`, `--spec-type` |

---

## 2. Bundled Bionic Node.js 24 LTS & Minimal CLI Userland (`jniLibs/arm64-v8a/`)

All binaries originate from Termux `aarch64` stable repository (`packages-cf.termux.dev`, built with **NDK r29 / clang 21** — natively **`p_align=0x4000`**!).

### Primary Pinned Packages (SHA-256 Verified)
| Package | Version | SHA-256 |
|---|---|---|
| `nodejs-lts` | `24.24.0-1` | `b7c171b8f490714933be33d522877fd933c49383e75646bb362019b2154a8678` |
| `busybox` | `1.38.0-1` | `1bb7f1d4c00cadd0e1117b6dd7110311b8bf749ef00b486e96cfdc11c98f8fd9` |
| `ripgrep` | `16.0.0` | `b24d44fd66baf62aeee78c12fabe9dcac6424add0daa271645312d4276be9f59` |
| `git` | `2.98.0` | `0ee2a62781abe2e85e2268d3eeae3d9478b60ebdf9639447b731c7b4ec3b8fe7` |
| `ca-certificates` | `1:2026.12.03` | `88f0589eed0543064cf74b3c327e5dfe17a83dd00081e285c778872fddce7540` |

### Why `patchelf` Rewriting Is Required (Key Finding!)
1. **Android `jniLibs` rejects versioned filenames** (`libz.so.1`, `libcrypto.so.4`, `libicui18n.so.79`, `libbusybox.so.1.38.0`). Only `lib*.so` files are extracted into `nativeLibraryDir`.
2. **Termux binaries embed `RUNPATH=/data/data/com.termux/files/usr/lib`**, which does not exist in Jarvis's sandbox.
3. **`scripts/fetch-or-build-runtime.sh` rewrites the exact closure via `patchelf 0.18.0`**:
   - Versioned `SONAME`/`DT_NEEDED` → Android-legal names: `libbusybox_core.so`, `libz_t.so` (avoids shadowing system `libz.so`), `libzstd_1.so`, `libcrypto_4.so`, `libssl_4.so`, `libicudata_79.so`, `libicuuc_79.so`, `libicui18n_79.so`.
   - Replaces Termux `RUNPATH` with `$ORIGIN` (plus `RuntimeManager` explicitly exports `LD_LIBRARY_PATH=$nativeLibraryDir`).
   - Bundles `cert.pem` inside `assets/runtime/cacert.pem`, extracted to `filesDir/runtime/etc/tls/cert.pem`, and exports `SSL_CERT_FILE`, `NODE_EXTRA_CA_CERTS`, and `GIT_SSL_CAINFO`.
   - Termux `busybox` binary is a thin launcher calling `lbb_main` in `libbusybox_core.so`; `RuntimeManager` creates applet symlinks (`sh`, `ash`, `ls`, `grep`, etc.) in `filesDir/runtime/bin/` pointing to `nativeLibraryDir/libbusybox.so`.
   - `git-remote-https` and `git-remote-http` symlinks inside `GIT_EXEC_PATH` (`filesDir/runtime/libexec/git-core/`) point to `nativeLibraryDir/libgit_remote_http.so`.

### Audited `jniLibs/arm64-v8a/` Closure (25 files — Excl. `libllama-server.so`)
| File | Size | `p_align` | `SONAME` | Non-System `DT_NEEDED` |
|---|---|---|---|---|
| `libnode.so` | 54.31 MB *(44.31 MB pre-patchelf)* | `0x4000` (OK) | — | `libz_t`, `libcares`, `libsqlite3`, `libcrypto_4`, `libssl_4`, `libicui18n_79`, `libicuuc_79`, `libc++_shared` |
| `libicudata_79.so` | 32.06 MB | `0x4000` (OK) | `libicudata_79.so` | *(none)* |
| `libcrypto_4.so` | 5.18 MB | `0x4000` (OK) | `libcrypto_4.so` | *(system only)* |
| `librg.so` | 4.78 MB | `0x4000` (OK) | — | `libpcre2-8` |
| `libicui18n_79.so` | 4.76 MB | `0x4000` (OK) | `libicui18n_79.so` | `libicuuc_79`, `libc++_shared` |
| `libgit.so` | 3.57 MB | `0x4000` (OK) | — | `libpcre2-8`, `libz_t`, `libiconv`, `libcrypto_4` |
| `libicuuc_79.so` | 2.47 MB | `0x4000` (OK) | `libicuuc_79.so` | `libicudata_79`, `libc++_shared` |
| `libgit_remote_http.so` | 2.13 MB | `0x4000` (OK) | — | `libcurl`, `libpcre2-8`, `libz_t`, `libiconv`, `libcrypto_4` |
| `libc++_shared.so` | 1.55 MB | `0x4000` (OK) | `libc++_shared.so` | *(system only)* |
| `libsqlite3.so` | 1.33 MB | `0x4000` (OK) | `libsqlite3.so` | `libz_t` |
| `libcurl.so` | 1.20 MB | `0x4000` (OK) | `libcurl.so` | `libnghttp3`, `libngtcp2_crypto_ossl`, `libngtcp2`, `libnghttp2`, `libssh2`, `libssl_4`, `libcrypto_4`, `libzstd_1`, `libz_t` |
| `libssl_4.so` | 1.12 MB | `0x4000` (OK) | `libssl_4.so` | `libcrypto_4` |
| `libiconv.so` | 1.03 MB | `0x4000` (OK) | `libiconv.so` | *(system only)* |
| `libbusybox_core.so` | 0.88 MB | `0x4000` (OK) | `libbusybox_core.so` | `libandroid-selinux` |
| `libzstd_1.so` | 0.63 MB | `0x4000` (OK) | `libzstd_1.so` | *(system only)* |
| `libpcre2-8.so` | 0.45 MB | `0x4000` (OK) | `libpcre2-8.so` | *(system only)* |
| `libssh2.so` | 0.38 MB | `0x4000` (OK) | `libssh2.so` | `libssl_4`, `libcrypto_4`, `libz_t` |
| `libngtcp2.so` | 0.34 MB | `0x4000` (OK) | `libngtcp2.so` | *(system only)* |
| `libcares.so` | 0.25 MB | `0x4000` (OK) | `libcares.so` | *(system only)* |
| `libandroid-selinux.so` | 0.19 MB | `0x4000` (OK) | `libandroid-selinux.so` | `libpcre2-8` |
| `libllama-server.so` | **16.33 MB** *(8.61 MB compressed; stripped from 224.97 MB DWARF)* | `0x4000` (OK) | — | *(system only: `libm`, `libdl`, `libc`)* |
| `libsherpa-onnx-jni.so` | **25.30 MB** *(v2.0.4 static-linked ONNXRuntime)* | `0x4000` (OK) | `libsherpa-onnx-jni.so` | *(system only: `libandroid`, `liblog`, `libm`, `libdl`, `libc`)* |
| `libnghttp2.so` | 0.16 MB | `0x4000` (OK) | `libnghttp2.so` | *(system only)* |
| `libnghttp3.so` | 0.16 MB | `0x4000` (OK) | `libnghttp3.so` | *(system only)* |
| `libngtcp2_crypto_ossl.so` | 0.13 MB | `0x4000` (OK) | `libngtcp2_crypto_ossl.so` | `libngtcp2`, `libssl_4`, `libcrypto_4` |
| `libz_t.so` | 0.13 MB | `0x4000` (OK) | `libz_t.so` | *(system only)* |
| `libbusybox.so` | 0.06 MB | `0x4000` (OK) | — | `libbusybox_core` |

- **Total uncompressed (`jniLibs/arm64-v8a`):** `160.86 MB` across **27 files** (plus Compose's `libandroidx.graphics.path.so`, also verified `p_align=0x4000`)
- **Automated Gate (`scripts/verify-16kb-alignment.sh` with NDK r28 `llvm-readelf`):** **PASS** (27/27 `p_align=0x4000`, 0 missing `DT_NEEDED`, 0 Termux `RUNPATH`s, 0 versioned filenames)
- **Bundled Non-ELF Assets (reproducible via `scripts/fetch-assistant-and-pi.sh`):**
  - Unmodified `@earendil-works/pi-coding-agent@1.11.0` + `linkedom` + `@mozilla/readability` + `turndown` + `turndown-plugin-gfm` (`assets/pi-bundle/pi-agent.tar.gz`, `~19 MB`)
  - Sherpa-ONNX Gigaspeech 3.3M INT8 KWS model (`assets/kws/`, `~5.3 MB`)
  - Mozilla CA bundle (`assets/runtime/cacert.pem`)
- **APK Zip Alignment (`build-tools 36.0.0`, `zipalign -c -P 16 -v 4`):** **Verification successful** on final `Jarvis-v1.0.0-arm64.apk`

---

## 3. Known Hardcoded Termux Path Strings & Mitigations

| Binary | Notable Termux Strings | Runtime Mitigation |
|---|---|---|
| `node` | `/data/data/com.termux/files/usr/tmp`, `.../bin/sh`, `.../home`, `node_prefix` | `RuntimeManager` exports `HOME`, `TMPDIR`, `TEMP`, `PATH` (`filesDir/runtime/bin` containing `sh -> libbusybox.so`), and `NODE_EXTRA_CA_CERTS`. `node` never needs `/data/data/com.termux` for JS execution or Pi RPC mode. |
| `git` | `.../etc/gitconfig`, `.../etc/gitattributes`, `.../libexec/git-core`, `.../tmp` | `GIT_CONFIG_NOSYSTEM=1`, `GIT_ATTR_NOSYSTEM=1`, `GIT_EXEC_PATH=filesDir/runtime/libexec/git-core`, `GIT_SSL_CAINFO`, `HOME`, `TMPDIR`. |
| `libcrypto_4.so` | `OPENSSLDIR: /data/data/com.termux/files/usr/etc/tls` | Overridden by `SSL_CERT_FILE`, `NODE_EXTRA_CA_CERTS`, `GIT_SSL_CAINFO` pointing to bundled Mozilla `cacert.pem`. |
| `rg` | Only `RUNPATH` | Fully stripped/rewritten to `$ORIGIN`. |
| `libbusybox_core.so` | Fallback `/bin/sh`, `.../tmp`, `.../home` | Overridden via `PATH`, `HOME`, `TMPDIR`; multi-call `argv[0]` dispatch works via symlinks in `filesDir/runtime/bin`. |

## 4. Real-World Caveats & Future Size Optimization
- **`patchelf` padding on `libnode.so`:** Rewriting `DT_NEEDED` and `RPATH` expanded `libnode.so` from `44.31 MB` → `54.31 MB` uncompressed (zero-filled alignment gap compresses tightly in APK). On-device extraction size can be reduced in a future phase by building Node.js statically with NDK r28+ and `--with-intl=small-icu` (eliminating the 32 MB full `libicudata_79.so`).
- **On-device smoke test required:** Verify `libnode.so -v`, `libbusybox.so sh`, `librg.so --version`, `libgit.so --version`, and `libllama-server.so --version` on Poco M6 Plus 5G (HyperOS) via the Phase 1 Diagnostic Shell's 1-tap Self-Test button.
