# Third-Party Notices

Jarvis (*Created by Kanhaiya Mishra*) is MIT-licensed. It builds upon or integrates the following open-source projects and optional user-downloaded models, each governed by its own license:

## Bundled / Planned Runtime Components

| Component | Source | License | Phase |
|---|---|---|---|
| **llama.cpp** (`b13648`) | https://github.com/ggml-org/llama.cpp | MIT | Phase 1 |
| **Arm KleidiAI** (`v1.32.0`, fetched by llama.cpp) | https://github.com/ARM-software/kleidiai | Apache-2.0 | Phase 1 |
| **Node.js** (Termux `nodejs-lts` `24.24.0-1` aarch64) | https://nodejs.org / https://github.com/termux/termux-packages | MIT | Phase 1 |
| **BusyBox** (Termux `1.38.0-1` aarch64) | https://busybox.net | GPL-2.0-only *(separate executable invoked via `execve`, not linked into Jarvis app code)* | Phase 1 |
| **ripgrep** (Termux `16.0.0` aarch64) | https://github.com/BurntSushi/ripgrep | MIT / Unlicense | Phase 1 |
| **Git** (Termux `2.98.0` aarch64) | https://git-scm.com | GPL-2.0-only *(separate executable invoked via `execve`)* | Phase 1 |
| **Termux Runtime Shared Libraries** (`openssl`, `libcurl`, `libicu`, `libc++`, `c-ares`, `libsqlite`, `zlib`, `zstd`, `pcre2`, `libiconv`, `libnghttp2/3`, `libngtcp2`, `libssh2`, `libandroid-selinux`) | https://packages-cf.termux.dev | Respective upstream licenses (Apache-2.0 / MIT / BSD / Unicode / curl / Public Domain) | Phase 1 |
| **CA Certificates** (`ca-certificates`, Mozilla root bundle) | https://packages-cf.termux.dev | MPL-2.0 | Phase 1 |
| **@earendil-works/pi-coding-agent** (`1.11.0`, unmodified) | https://github.com/earendil-works/pi | MIT | Phase 3 |
| **Sherpa-ONNX** (KWS / optional Whisper, Piper, Kokoro) | https://github.com/k2-fsa/sherpa-onnx | Apache-2.0 | Phase 5 |
| **AndroidX / Jetpack Compose / Kotlin Coroutines** | https://developer.android.com | Apache-2.0 | Phase 1 |

## Optional User-Downloaded Models (NOT bundled in APK)

Jarvis does **not** redistribute LLM weights inside the APK. When users choose to download models from Hugging Face or import local `.gguf` files, those weights remain subject to their upstream model licenses:

- **Spark-X2.6-1.7B** — Apache-2.0
- **Qwen3.5-4B / Qwen3.5-2B / Qwen3-0.6B** — Apache-2.0
- **Nanbeige4.3-3B** — Apache-2.0
- **LFM3-1.7B / LFM3-VL-2B / LFM2.5-350M** — LFM Open License v1.0 (commercial use free under US\$10M annual revenue threshold; non-commercial/research exempt)
- **FunctionGemma 270M** — Gemma Terms of Use & Prohibited Use Policy
- **User-imported local `.gguf` models** — governed by each model's respective license
