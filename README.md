# Jarvis (`v2.0.0`)

**Created by Kanhaiya Mishra**

Offline-first consumer Android AI assistant and coding agent unifying:
1. **PocketPal AI (`v1.25.1`, MIT)** — proven React Native + `llama.rn` (`llama.cpp`, GGUF-only) engine, chat, Pals, Hugging Face model store, vision `mmproj`, context window controls, and benchmarks — **100% unlocked (zero paywall / zero billing / zero `react-native-iap`)**.
2. **Official Unmodified `@earendil-works/pi-coding-agent` (`v1.11.0`, MIT)** — integrated natively as the **Pi Agent** screen, reusing PocketPal's **already loaded in-process `llama.rn` model** via an upgraded loopback OpenAI-compatible bridge with full **`tools` / `tool_choice` / `role: "tool"` / SSE `delta.tool_calls` support** (zero duplicate `llama-server` process!).
3. **Android 10–16 W^X-Safe Embedded Toolchain** — `libnode.so`, `libbusybox.so` (`ash`), `libgit.so`, and `librg.so` executed **directly from `nativeLibraryDir`** with explicit `argv[0]` via a native POSIX PTY (`jarvis_pty.cpp`) and non-executable `ENV` shell functions (**zero executable files in `/data/user/0/.../files/`**).
4. **Chrome-Style Default Digital Assistant (`ROLE_ASSISTANT`)** — first-launch native `RoleManager` prompt with fallback to Voice Input Settings and Android's built-in offline `SpeechRecognizer` (**zero Sherpa-ONNX KWS binaries**).

## Key Guarantees
- **Package ID:** `io.github.kanhaiyamisra.jarvis` (`arm64-v8a`, `minSdk 24`, `targetSdk 36`, `versionName 2.0.0`)
- **Play-Protect Clean:** Zero `BIND_ACCESSIBILITY_SERVICE`, zero `com.android.vending.BILLING`
- **16 KB Page Aligned:** Every bundled `.so` passes `p_align >= 0x4000` and `zipalign -c -P 16 4`
- **Permanent Release Signing:** `v1 + v2 + v3` APK signing via GitHub Actions `JARVIS_KEYSTORE_*` secrets

## Credits & License
- **Created by Kanhaiya Mishra** — [MIT License](LICENSE)
- Built on upstream [a-ghorbani/pocketpal-ai](https://github.com/a-ghorbani/pocketpal-ai) (`v1.25.1`, commit `f83a9095fc24439153e404aecff66a3828b1d0d2`, MIT)
- Bundles unmodified [Pi Coding Agent](https://www.npmjs.com/package/@earendil-works/pi-coding-agent) (`v1.11.0`, MIT)
- See [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) for complete component attributions.
