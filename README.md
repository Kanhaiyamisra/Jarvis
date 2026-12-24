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
| `:core-engine` | Custom C++ NDK `libjarvis-engine.so` (PTY, explicit `argv[0]`, ISA/RSS telemetry, JSON tool sanitizer), `LlamaServerArgsBuilder` (SM4450 tuned, `--mmproj`/MTP mutex), `EngineAutoTuner`, `--cache-disk` LRU, 2s `OomWatchdog` |
| `:core-runtime` | Bundled `nativeLibraryDir` executable shim/symlink manager (`libllama-server.so`, `libjarvis-engine.so`, `libnode.so`, `libbusybox.so`, `librg.so`, `libgit.so`), `bin/pi` wrapper, Termux-free environment, self-test runner |
| `:core-common` | Shared `JarvisTheme`, DataStore `PreferencesRepository`, `SecureApiKeyStore`, `GlobalLlmMutex`, `ApprovalBus`, `CuratedCatalog`, device/voice contracts |
| `:feature-store` | PocketPal-style Hugging Face GGUF Store, Load/Offload + live RAM residency, Vision Text-Only toggle, 3-mode `Qwen3.5-4B`, resumable downloader, SAF `.gguf` import, Voice Packs |
| `:feature-settings` | Material 3 `System \| Light \| Dark`, Onboarding, **Unlimited Context Input Box**, SM4450 Auto-Tuner & Speed Benchmark, Vision Settings, Pi Approval toggle, Cloud API keys, Offline-Only |
| `:feature-workspace` | Authentic unmodified `@earendil-works/pi-coding-agent@1.11.0` IDE (`Pi Agent \| Files \| Tree \| Live Pi \| Config`), persistent `--session-dir`, `/` & `@file`, Steer/Queue/Esc, `PiEcosystemManager`, ANSI PTY TUI, Free Web Search |
| `:feature-device-tools` | 100% offline `DeviceContextProvider` (date/time/battery/temp/RAM/storage), Open-Meteo optional weather, `DeterministicFastPath`, Tier 1 APIs + opt-in Tier 2 `AccessibilityService`, Bearer-auth loopback bridge |
| `:feature-assistant` | `VoiceInteractionService` (`ROLE_ASSISTANT`), Gemini-style bottom overlay, 3-phrase Sherpa-ONNX KWS + Voice Match test, strict 0 MB idle on-demand tiny model, Android offline STT/TTS + optional local packs |
| `:app` | Unified `Jarvis v1.0.2` app (`standard` Play-Protect-ready + optional `handsfree` Accessibility editions), Dual-Mode (`Assistant \| Workspace`), `ACTION_SEND` intake, Camera `FileProvider`, Navigation & DI |

## Release Status (`v1.0.2`)

- [x] **Phase 0 / 0.5:** Deep technical research, reality triage, and 7 approved UI mockups
- [x] **Phase 1:** Repo, NDK r28+ `llama.cpp` (`b13648` + KleidiAI), audited Bionic Node 24 LTS + CLI `jniLibs`, core Kotlin modules & 16 KB alignment gate
- [x] **Phase 2:** Compose Material 3 UI, `System \| Light \| Dark`, Onboarding, PocketPal HF Model Store + auto-`mmproj` + SAF `.gguf` import + Unlimited Context Box + Vision Settings
- [x] **Phase 3:** Official unmodified `@earendil-works/pi-coding-agent@1.11.0` RPC integration, File Explorer/Diff/Terminal, free keyless Web Search & Markdown reader extension
- [x] **Phase 4:** Offline `DeviceContextProvider` + shared `JarvisDeviceTools` bridge (Tier 1 always-on + optional `handsfree` Tier 2 AccessibilityService)
- [x] **Phase 5:** `VoiceInteractionService` Gemini bottom overlay, Sherpa-ONNX 3-phrase KWS + Voice Test, strict on-demand tiny model, built-in/optional STT & TTS
- [x] **Phase 6 (`v1.0.1`):** Play-Protect-ready `standard` APK + permanent RSA-2048 `v1+v2+v3` release signing
- [x] **Overhaul (`v1.0.2`):** Custom SM4450 C++ NDK engine (`libjarvis-engine.so`), `armv8.2-a+fp16+dotprod -O3 -flto=thin` `llama-server`, `EngineAutoTuner`, fixed `Loading LFM3-1.7B` hang & BusyBox `argv[0]` Exit 127, fixed `pi-agent.tar.gz` asset compression bug, Load/Offload + Vision Text-Only + 3-mode `Qwen3.5-4B`, and 5-tab Official Pi `v1.11.0` IDE (`Pi Agent \| Files \| Tree \| Live Pi \| Config`)

## Which APK Should I Download?

- **`Jarvis-v1.0.2-arm64.apk` (Recommended — Standard, Play-Protect Ready):** Omits `BIND_ACCESSIBILITY_SERVICE` so it installs cleanly even with Google Play Protect Enhanced Fraud Protection enabled. Upgrades cleanly in-place over `v1.0.1`.
- **`Jarvis-v1.0.2-arm64-handsfree.apk` (Optional — Hands-Free Edition):** Adds opt-in Tier 2 `AccessibilityService` UI-click automation (may require temporarily pausing Play Protect or installing via `adb install`).

*Tip:* Keep at least **~1 GB free internal storage** during installation.

## Building Locally

```bash
# 1. Fetch & patch Bionic Node 24 LTS + BusyBox + ripgrep + git + CA bundle (16 KB verified)
./scripts/fetch-or-build-runtime.sh

# 2. Fetch sherpa-onnx v2.0.4 (16 KB) + INT8 KWS + bundle unmodified Pi 1.11.0
./scripts/fetch-assistant-and-pi.sh

# 3. Build custom SM4450 C++ NDK engine (libjarvis-engine.so) & tuned llama.cpp b13648
./scripts/build-jarvis-engine.sh
./scripts/build-llama-android.sh

# 4. Verify SM4450 ISA safety (0 unguarded i8mm/SVE/SME) & 16 KB ELF alignment (28/28)
./scripts/verify-sm4450-isa.sh
./scripts/verify-16kb-alignment.sh

# 5. Run unit tests, lint, and build Standard + Hands-Free Release APKs
./gradlew testDebugUnitTest :app:testStandardDebugUnitTest :app:lintStandardDebug assembleStandardRelease assembleHandsfreeRelease
```

See [`docs/RUNTIME_BINARY_AUDIT.md`](docs/RUNTIME_BINARY_AUDIT.md) for exact pinned versions, SHA-256 digests, `DT_NEEDED` dependency audit, and Android 10–16 W^X / 16 KB compliance notes.

## License

Licensed under the [MIT License](LICENSE) © 2026 Kanhaiya Mishra. Third-party runtime components and optional downloadable models remain under their respective licenses — see [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md).
