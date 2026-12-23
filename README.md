# Jarvis for Android

**Created by Kanhaiya Mishra** · Repository: [`Kanhaiyamisra/Jarvis`](https://github.com/Kanhaiyamisra/Jarvis) · 100% free, offline-first, non-root consumer AI coding agent & voice assistant for Android.

Jarvis unifies two seamless local experiences in a normal APK (zero root, zero Shizuku, zero external Termux):

1. **Assistant Mode (Google Assistant / Gemini Bottom-Bar Overlay)** *(Phase 5)*
   - Registers as Android's Digital Assistant (`VoiceInteractionService` / `ROLE_ASSISTANT`).
   - Custom wake words (`"Hey Jarvis"`, `"Okay Jarvis"`, optional `"Jarvis"`) via Sherpa-ONNX KWS with Voice Match calibration.
   - **Zero 24/7 LLM RAM residency** — tiny optional model cold-loads strictly on demand and unloads immediately afterward.
2. **Workspace Mode (Offline Coding Agent)** *(Phases 2–4)*
   - Embeds the **official, unmodified `@earendil-works/pi-coding-agent` (`v1.11.0`, MIT)** over Bionic Node.js 24 LTS (`libnode.so`) + minimal CLI userland (`libbusybox.so`, `librg.so`, `libgit.so`).
   - Connects to a local hardware-optimized `llama.cpp` server (`libllama-server.so`, NDK r28+, KleidiAI, 16 KB ELF aligned).
   - Free keyless Web Search & Markdown reader, PocketPal-style Hugging Face Model Store with auto-`mmproj`, and per-model dynamic context calculation.

## Target Hardware Baseline

Tuned and stress-tested first for budget 8 GB Android phones:
- **Poco M6 Plus 5G** — Snapdragon 4 Gen 2 AE (`SM4450`: 2× Cortex-A78 + 6× Cortex-A55, ARMv8.2-a + `dotprod` + `fp16`, no `i8mm`), Adreno 613 GPU, 8 GB LPDDR4X-2133, 128 GB UFS 2.2, HyperOS.
- Runtime big.LITTLE CPU mask generation, thermal thread step-down (`4 → 2`), quantized KV (`q4_0` / `q8_0`) in RAM and flash (`--cache-disk` 2 GiB LRU), and strict `mmap` ON / `mlock` OFF safety policy.

## Design Reference

Approved Phase 0.5 mobile UI mockups live in [`docs/mockups/`](docs/mockups/):
- `01_onboarding_light.jpg` · `02_assistant_bottom_bar_dark.jpg` · `03_voice_wake_test_light.jpg`
- `04_main_chat_workspace_dark.jpg` · `05_workspace_files_steps_dark.jpg` · `06_model_store_light.jpg` · `07_settings_jarvis_dark.jpg`

## Repository Layout

| Module | Purpose |
|---|---|
| `:core-hardware` | big.LITTLE topology & CPU mask builder, live `/proc/meminfo` telemetry, pure-Kotlin GGUF v2/v3 header parser, Per-Model Safe/Hard Context calculator |
| `:core-engine` | Pluggable `EngineBackend`, `LlamaServerArgsBuilder` (with `--mmproj` / MTP mutual exclusion), version-tagged `--cache-disk` LRU manager, 2-second `OomWatchdog`, `specialUse` Foreground Service |
| `:core-runtime` | Bundled `nativeLibraryDir` executable shim/symlink manager (`libllama-server.so`, `libnode.so`, `libbusybox.so`, `librg.so`, `libgit.so`), Termux-free environment wiring, self-test runner |
| `:app` | Phase 1 Diagnostic & Engine Verification Shell (`System \| Light \| Dark` theme, live hardware scan, 1-tap runtime self-test) |

## Phase 1–6 Roadmap

- [x] **Phase 0 / 0.5:** Deep technical research, reality triage, and 7 approved UI mockups
- [x] **Phase 1 (current):** Repo, NDK r28+ `llama.cpp` (`b13648` + KleidiAI), audited Bionic Node 24 LTS + CLI `jniLibs`, core Kotlin modules & JVM tests, minimal diagnostic APK, 16 KB alignment gate & GitHub Actions CI
- [ ] **Phase 2:** Full Compose UI, Material 3 themes, Personal Onboarding, PocketPal HF Model Store + auto-`mmproj` + `.gguf` import
- [ ] **Phase 3:** Official unmodified `@earendil-works/pi-coding-agent@1.11.0` RPC integration, File Explorer/Diff/Terminal, free keyless Web Search extension
- [ ] **Phase 4:** Shared `JarvisDeviceTools` bridge (Tier 1 always-on APIs + opt-in Tier 2 AccessibilityService)
- [ ] **Phase 5:** `VoiceInteractionService` Gemini-style bottom overlay, Sherpa-ONNX 3-phrase KWS + Voice Test, on-demand tiny model, built-in/optional STT & TTS
- [ ] **Phase 6:** Poco M6 Plus stress testing, thermal/OOM tuning, signed release & documentation

## Building Locally

```bash
# 1. Fetch & patch Bionic Node 24 LTS + BusyBox + ripgrep + git + CA bundle (16 KB verified)
./scripts/fetch-or-build-runtime.sh

# 2. Cross-compile llama.cpp b13648 (requires ANDROID_NDK >= r28)
./scripts/build-llama-android.sh

# 3. Verify 16 KB ELF alignment & DT_NEEDED closure for every .so
./scripts/verify-16kb-alignment.sh

# 4. Run unit tests, lint, and build APK
./gradlew testDebugUnitTest lintDebug assembleDebug assembleRelease
```

See [`docs/RUNTIME_BINARY_AUDIT.md`](docs/RUNTIME_BINARY_AUDIT.md) for exact pinned versions, SHA-256 digests, `DT_NEEDED` dependency audit, and Android 10–16 W^X / 16 KB compliance notes.

## License

Licensed under the [MIT License](LICENSE) © 2026 Kanhaiya Mishra. Third-party runtime components and optional downloadable models remain under their respective licenses — see [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md).
