package io.github.kanhaiyamisra.jarvis.common.model

import io.github.kanhaiyamisra.jarvis.hardware.BackendMode
import io.github.kanhaiyamisra.jarvis.hardware.KvCacheQuant
import kotlinx.serialization.Serializable

@Serializable
enum class AppMode(val label: String) {
    ASSISTANT("Assistant"),
    WORKSPACE("Workspace")
}

@Serializable
enum class Qwen4bVariant(val label: String) {
    TEXT_ONLY("Text-Only (Fast)"),
    MTP_SPEED("MTP Speed"),
    VISION("Vision + mmproj")
}

@Serializable
enum class ImageMaxResolution(val maxPixels: Int, val label: String) {
    PX_512(512, "512px (Fastest)"),
    PX_768(768, "768px (Balanced)"),
    PX_1024(1024, "1024px (Sharp)"),
    ORIGINAL(0, "Original (Full)")
}

@Serializable
enum class CloudProviderType(val displayName: String, val defaultBaseUrl: String, val defaultModel: String, val piApi: String) {
    LOCAL("Local GGUF", "http://127.0.0.1:18080/v1", "local", "openai-completions"),
    OPENAI("OpenAI", "https://api.openai.com/v1", "gpt-4o-mini", "openai-completions"),
    ANTHROPIC("Anthropic", "https://api.anthropic.com", "claude-sonnet-4-20250514", "anthropic-messages"),
    GEMINI("Google Gemini", "https://generativelanguage.googleapis.com/v1beta", "gemini-2.5-flash", "google-generative-ai"),
    OPENROUTER("OpenRouter", "https://openrouter.ai/api/v1", "openai/gpt-4o-mini", "openai-completions"),
    CUSTOM("Custom OpenAI-Compatible", "", "", "openai-completions")
}

@Serializable
enum class ModelCategory(val label: String) {
    CODING_EVERYDAY("Coding & Everyday"),
    FAST_ASSISTANT("Fast Assistant"),
    VOICE_PACKS("Voice Packs"),
    OPTIONAL_ADVANCED("Optional / Advanced")
}

@Serializable
data class CuratedModelSpec(
    val id: String,
    val displayName: String,
    val subtitle: String,
    val category: ModelCategory,
    val hfRepoId: String,
    val defaultFileName: String,
    val altFileName: String? = null,
    val approxSizeBytes: Long,
    val mmprojFileName: String? = null,
    val mmprojSizeBytes: Long = 0L,
    val mmprojPreferredQuant: String = "Q8_0",
    val licenseLabel: String,
    val estimatedContextLabel: String,
    val supportsVision: Boolean = false,
    val supportsMtp: Boolean = false,
    val requiresModeChoice: Boolean = false,
    val defaultKvQuant: String = "q4_0",
    val defaultAssistantCtx: Int = 2048,
    val highKvWarning: Boolean = false,
    val notes: String = ""
)

@Serializable
data class InstalledModel(
    val id: String,
    val displayName: String,
    val filePath: String,
    val fileSizeBytes: Long,
    val mmprojPath: String? = null,
    val mmprojSizeBytes: Long = 0L,
    val category: ModelCategory = ModelCategory.CODING_EVERYDAY,
    val hfRepoId: String = "local/imported",
    val architecture: String = "unknown",
    val blockCount: Int = 0,
    val fullAttentionLayers: Int = 0,
    val kvHeadCount: Int = 0,
    val keyLength: Int = 128,
    val valueLength: Int = 128,
    val contextLength: Int = 32768,
    val loopCount: Int = 1,
    val supportsVision: Boolean = false,
    val supportsMtp: Boolean = false,
    val licenseLabel: String = "User file",
    val installedAtEpochMs: Long = 0L
)

@Serializable
data class VoicePackSpec(
    val id: String,
    val displayName: String,
    val type: String, // "STT" or "TTS"
    val engine: String, // "whisper", "piper", "kokoro"
    val sizeLabel: String,
    val downloadUrl: String,
    val approxSizeBytes: Long,
    val archiveType: String = "tar.bz2",
    val description: String
)

object CuratedCatalog {
    private const val MB = 1024L * 1024L
    private const val GB = 1024L * MB

    val MODELS: List<CuratedModelSpec> = listOf(
        // --- Coding & Everyday ---
        CuratedModelSpec(
            id = "spark-x2.6-1.7b",
            displayName = "Spark-X2.6-1.7B",
            subtitle = "1.09 GB · Q4_K_M · SWA Hybrid",
            category = ModelCategory.CODING_EVERYDAY,
            hfRepoId = "bartowski/Spark-X2.6-1.7B-GGUF",
            defaultFileName = "Spark-X2.6-1.7B-Q4_K_M.gguf",
            approxSizeBytes = 1090L * MB,
            licenseLabel = "Apache 2.0",
            estimatedContextLabel = "Up to 32k ctx",
            notes = "Fast coding, tool-calling, 3 thinking levels (none/low/high). Exact KV read from GGUF header."
        ),
        CuratedModelSpec(
            id = "lfm3-vl-2b",
            displayName = "LFM3-VL-2B",
            subtitle = "1.12 GB + 0.38 GB BF16 mmproj · Auto-Vision",
            category = ModelCategory.CODING_EVERYDAY,
            hfRepoId = "LiquidAI/LFM3-VL-2B-GGUF",
            defaultFileName = "LFM3-VL-2B-Q4_K_M.gguf",
            mmprojFileName = "mmproj-LFM3-VL-2B-BF16.gguf",
            mmprojSizeBytes = 379L * MB,
            mmprojPreferredQuant = "BF16",
            approxSizeBytes = 1120L * MB,
            supportsVision = true,
            licenseLabel = "LFM Open v1.0 (< US$10M rev)",
            estimatedContextLabel = "Up to 32k ctx",
            notes = "Auto-bundles official 379 MB BF16 mmproj (~1.50 GB total). Great vision + 16 langs incl. Hindi."
        ),
        CuratedModelSpec(
            id = "lfm3-1.7b",
            displayName = "LFM3-1.7B",
            subtitle = "1.10 GB · Q4_K_M · Text-only",
            category = ModelCategory.CODING_EVERYDAY,
            hfRepoId = "LiquidAI/LFM3-1.7B-GGUF",
            defaultFileName = "LFM3-1.7B-Q4_K_M.gguf",
            approxSizeBytes = 1100L * MB,
            licenseLabel = "LFM Open v1.0 (< US$10M rev)",
            estimatedContextLabel = "Up to 32k ctx",
            notes = "Post-trained for Pi/agent tools & Hindi. Liquid cautions against complex multi-step coding."
        ),
        CuratedModelSpec(
            id = "qwen3.5-2b",
            displayName = "Qwen3.5-2B",
            subtitle = "1.28 GB · Q4_K_M · 201 Languages",
            category = ModelCategory.CODING_EVERYDAY,
            hfRepoId = "unsloth/Qwen3.5-2B-GGUF",
            defaultFileName = "Qwen3.5-2B-Q4_K_M.gguf",
            approxSizeBytes = 1280L * MB,
            supportsVision = true,
            licenseLabel = "Apache 2.0",
            estimatedContextLabel = "Up to 32k ctx",
            notes = "Balanced multilingual model (auto-detects optional mmproj from HF repo)."
        ),
        CuratedModelSpec(
            id = "qwen3.5-4b",
            displayName = "Qwen3.5-4B",
            subtitle = "2.74–2.83 GB · Q4_K_M · Flagship Local Coder",
            category = ModelCategory.CODING_EVERYDAY,
            hfRepoId = "unsloth/Qwen3.5-4B-MTP-GGUF",
            defaultFileName = "Qwen3.5-4B-MTP-Q4_K_M.gguf",
            altFileName = "Qwen3.5-4B-Q4_K_M.gguf",
            approxSizeBytes = 2830L * MB,
            mmprojFileName = "mmproj-Q8_0.gguf",
            mmprojSizeBytes = 512L * MB,
            supportsVision = true,
            supportsMtp = true,
            requiresModeChoice = true,
            licenseLabel = "Apache 2.0",
            estimatedContextLabel = "Up to 16k ctx",
            notes = "Choose ONE mode: MTP Speed (text-only) OR Vision + mmproj (MTP off). Tight fit on 8 GB RAM."
        ),
        // --- Fast Assistant (Strictly On-Demand, 0 MB Idle!) ---
        CuratedModelSpec(
            id = "qwen3-0.6b",
            displayName = "Qwen3-0.6B (Assistant)",
            subtitle = "409 MB · Q4_K_M · Recommended Hindi/English",
            category = ModelCategory.FAST_ASSISTANT,
            hfRepoId = "unsloth/Qwen3-0.6B-GGUF",
            defaultFileName = "Qwen3-0.6B-Q4_K_M.gguf",
            approxSizeBytes = 409L * MB,
            defaultAssistantCtx = 2048,
            licenseLabel = "Apache 2.0",
            estimatedContextLabel = "2k–4k On-Demand",
            notes = "Best out-of-box Hindi/English + tool calling. Cold-loads in ~1.0–1.6s, unloads immediately."
        ),
        CuratedModelSpec(
            id = "lfm2.5-350m",
            displayName = "LFM2.5-350M (Assistant)",
            subtitle = "229 MB · Q4_K_M · Ultra-Fast",
            category = ModelCategory.FAST_ASSISTANT,
            hfRepoId = "LiquidAI/LFM2.5-350M-GGUF",
            defaultFileName = "LFM2.5-350M-Q4_K_M.gguf",
            approxSizeBytes = 229L * MB,
            defaultAssistantCtx = 2048,
            licenseLabel = "LFM Open v1.0 (< US$10M rev)",
            estimatedContextLabel = "2k–4k On-Demand",
            notes = "Hybrid short-conv, 16 langs incl. Hindi. Cold-loads in ~0.6–1.1s."
        ),
        CuratedModelSpec(
            id = "functiongemma-270m",
            displayName = "FunctionGemma 270M",
            subtitle = "250 MB · Q4_K_M · Tool-Calling Only",
            category = ModelCategory.FAST_ASSISTANT,
            hfRepoId = "bartowski/google_functiongemma-270m-it-GGUF",
            defaultFileName = "google_functiongemma-270m-it-Q4_K_M.gguf",
            approxSizeBytes = 250L * MB,
            defaultAssistantCtx = 2048,
            licenseLabel = "Gemma Terms",
            estimatedContextLabel = "2k On-Demand",
            notes = "Single-turn device action router (~0.7–1.2s cold load). Not for open chat or Hindi."
        ),
        // --- Optional / Advanced ---
        CuratedModelSpec(
            id = "nanbeige4.3-3b",
            displayName = "Nanbeige4.3-3B",
            subtitle = "2.07 GB (IQ3_S) / 2.57 GB (Q4_K_M) · Looped 22×2",
            category = ModelCategory.OPTIONAL_ADVANCED,
            hfRepoId = "Me-Daniel/Nanbeige4.3-3B-GGUF",
            defaultFileName = "Nanbeige4.3-3B-2.07G-IQ3_S.gguf",
            altFileName = "Nanbeige4.3-3B-2.46G-Q4_K_M.gguf",
            approxSizeBytes = 2070L * MB,
            licenseLabel = "Apache 2.0",
            estimatedContextLabel = "8k q4_0 (High KV!)",
            highKvWarning = true,
            notes = "Looped transformer = 44 KV passes (792 MiB at 16k q4_0). Recommended 8k q4_0 on 8 GB phones."
        )
    )

    val VOICE_PACKS: List<VoicePackSpec> = listOf(
        VoicePackSpec(
            id = "whisper-tiny-int8",
            displayName = "Whisper Tiny (Multilingual STT)",
            type = "STT",
            engine = "whisper",
            sizeLabel = "~105 MB",
            downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/sherpa-onnx-whisper-tiny.tar.bz2",
            approxSizeBytes = 105L * MB,
            description = "Offline multilingual speech-to-text (English, Hindi & more) via Sherpa-ONNX."
        ),
        VoicePackSpec(
            id = "piper-en-lessac-medium",
            displayName = "Piper EN Lessac (Fast TTS)",
            type = "TTS",
            engine = "piper",
            sizeLabel = "~63 MB",
            downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vits-piper-en_US-lessac-medium.tar.bz2",
            approxSizeBytes = 63L * MB,
            description = "Lightweight natural offline voice — fastest CPU synthesis on Poco M6 Plus."
        ),
        VoicePackSpec(
            id = "kokoro-multi-lang-v1",
            displayName = "Kokoro-82M (High-Quality TTS)",
            type = "TTS",
            engine = "kokoro",
            sizeLabel = "~92 MB (int8)",
            downloadUrl = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/kokoro-int8-en-v0_19.tar.bz2",
            approxSizeBytes = 92L * MB,
            description = "Studio-quality offline TTS. Heavier on Snapdragon 4 Gen 2 AE CPU than Piper."
        )
    )
}

/**
 * Full immutable snapshot of persisted Jarvis preferences.
 */
data class JarvisPreferences(
    val themeMode: String = "SYSTEM",
    val onboardingCompleted: Boolean = false,
    val userName: String = "",
    val language: String = "English",
    val goals: Set<String> = setOf("Daily Assistant", "Web Dev"),
    val codingStack: Set<String> = setOf("Python", "JavaScript"),
    val assistantTone: String = "Calm & Concise",
    val appMode: AppMode = AppMode.ASSISTANT,
    val backendMode: BackendMode = BackendMode.AUTO_CPU,
    val kvQuant: KvCacheQuant = KvCacheQuant.Q4_0,
    val diskKvEnabled: Boolean = true,
    // NULL = Auto Safe Max. Non-null = user-typed UNLIMITED positive integer context size!
    val customContextTokens: Int? = null,
    val webSearchEnabled: Boolean = true,
    val offlineOnlyMode: Boolean = false,
    val customSearxngUrl: String = "",
    val deepThinkEnabled: Boolean = false,
    val visionEnabled: Boolean = true,
    val qwen4bVariant: Qwen4bVariant = Qwen4bVariant.MTP_SPEED,
    val imageMaxResolution: ImageMaxResolution = ImageMaxResolution.PX_768,
    val imageJpegQuality: Int = 75,
    val activeCodingModelId: String = "",
    val activeAssistantModelId: String = "",
    val activeCloudProvider: CloudProviderType = CloudProviderType.LOCAL,
    val cloudCustomBaseUrl: String = "",
    val cloudModelId: String = "",
    val wakeHeyJarvis: Boolean = true,
    val wakeOkayJarvis: Boolean = true,
    val wakeJarvis: Boolean = false, // Default OFF due to single-word false-trigger risk
    val wakeSensitivity: Float = 0.65f,
    val wakeSecondPassVerify: Boolean = true,
    val tier2AccessibilityEnabled: Boolean = false,
    val voiceSttEngine: String = "builtin", // "builtin" or installed pack id
    val voiceTtsEngine: String = "builtin",
    val activeProjectId: String = "default-workspace",
    val safFolderUri: String = "",
    // v1.0.2: per-model Vision toggle (when ID is in set, run Text-Only without --mmproj)
    val visionDisabledModelIds: Set<String> = emptySet(),
    // v1.0.2: on-device C++ auto-tuner saved profile (0 = use SM4450 default topology plan)
    val tunedDecodeThreads: Int = 0,
    val tunedBatchThreads: Int = 0,
    val tunedUbatchSize: Int = 256,
    val lastBenchSummary: String = "",
    val piApprovalMode: Boolean = false
) {
    /**
     * Generates Pi's personal AGENTS.md profile synced seamlessly with onboarding choices.
     */
    fun toAgentsMarkdown(deviceSummary: String): String = buildString {
        appendLine("# Jarvis User Profile")
        appendLine()
        appendLine("- **User Name:** ${userName.ifBlank { "Friend" }}")
        appendLine("- **Preferred Language:** $language")
        appendLine("- **Tone:** $assistantTone")
        appendLine("- **Goals:** ${goals.joinToString(", ").ifBlank { "General coding & daily assistance" }}")
        appendLine("- **Coding Stack:** ${codingStack.joinToString(", ").ifBlank { "Polyglot" }}")
        appendLine("- **Device Baseline:** $deviceSummary")
        appendLine()
        appendLine("## Rules")
        appendLine("- Never guess local date, time, battery, temperature, or storage — call `get_device_status` instead.")
        appendLine("- When Web Search is disabled or Offline-Only is active, rely strictly on local context and tools.")
        appendLine("- Keep responses concise, practical, and tailored for mobile reading.")
        appendLine("- Created by Kanhaiya Mishra (Jarvis Android).")
    }
}
