package io.github.kanhaiyamisra.jarvis

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import io.github.kanhaiyamisra.jarvis.common.model.AppMode
import io.github.kanhaiyamisra.jarvis.common.model.CloudProviderType
import io.github.kanhaiyamisra.jarvis.common.model.InstalledModel
import io.github.kanhaiyamisra.jarvis.common.model.JarvisPreferences
import io.github.kanhaiyamisra.jarvis.common.model.Qwen4bVariant
import io.github.kanhaiyamisra.jarvis.common.runtime.GlobalLlmMutex
import io.github.kanhaiyamisra.jarvis.common.runtime.LlmOwner
import io.github.kanhaiyamisra.jarvis.devicetools.DeterministicFastPath
import io.github.kanhaiyamisra.jarvis.engine.BenchmarkResult
import io.github.kanhaiyamisra.jarvis.engine.EngineAutoTuner
import io.github.kanhaiyamisra.jarvis.engine.EngineState
import io.github.kanhaiyamisra.jarvis.engine.EngineTelemetry
import io.github.kanhaiyamisra.jarvis.engine.JarvisNativeEngine
import io.github.kanhaiyamisra.jarvis.engine.ReasoningMode
import io.github.kanhaiyamisra.jarvis.engine.ServerLaunchConfig
import io.github.kanhaiyamisra.jarvis.engine.SpeculativeMode
import io.github.kanhaiyamisra.jarvis.hardware.ContextBudgetCalculator
import io.github.kanhaiyamisra.jarvis.hardware.MemoryTelemetry
import io.github.kanhaiyamisra.jarvis.hardware.RuntimeProfile
import io.github.kanhaiyamisra.jarvis.settings.ImagePreprocessor
import io.github.kanhaiyamisra.jarvis.store.StoreContextEstimator
import io.github.kanhaiyamisra.jarvis.workspace.PiChatTurn
import io.github.kanhaiyamisra.jarvis.workspace.PiClientConfig
import io.github.kanhaiyamisra.jarvis.workspace.PiModelsConfigWriter
import io.github.kanhaiyamisra.jarvis.workspace.PiPromptImage
import io.github.kanhaiyamisra.jarvis.workspace.PiStreamEvent
import io.github.kanhaiyamisra.jarvis.workspace.WorkspaceStep
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

data class ChatMessageUi(
    val id: String = UUID.randomUUID().toString(),
    val isUser: Boolean,
    val text: String,
    val thinkingText: String = "",
    val imageUris: List<Uri> = emptyList(),
    val steps: List<WorkspaceStep> = emptyList(),
    val tokensPerSec: Double? = null,
    val ttftMs: Long? = null,
    val prefillTps: Double? = null,
    val contextLabel: String? = null
)

data class ChatUiState(
    val messages: List<ChatMessageUi> = emptyList(),
    val isGenerating: Boolean = false,
    val statusNote: String? = null,
    val activeModelLabel: String = "No model loaded · Fast-Path ready",
    val activeContextLabel: String = "Auto Safe",
    val lastTokensPerSec: Double? = null
)

/**
 * Unified Jarvis v1.0.2 runtime orchestrator driving:
 * - Instant zero-LLM offline `DeterministicFastPath` for local device commands & telemetry
 * - Explicit PocketPal-style **Load / Offload / Retry / Fallback 4096** engine controls
 * - SM4450 hardware-optimized `llama-server` (KleidiAI dotprod, big.LITTLE mask, `-b 512 -ub 256`,
 *   `--cache-reuse 256`, `--slot-prompt-similarity 0.5`, `--prio 2`, persistent warm residency)
 * - Real on-device `EngineAutoTuner` & 1-tap Speed Benchmark
 * - 100% Authentic unmodified Official Pi Coding Agent `v1.11.0` RPC Workspace IDE
 *   (persistent `--session-dir`, `/tree`, `/fork`, `/compact`, `/resume`, `/name`, `/new`, `/reload`,
 *   `/export`, Steer, Queue Follow-up, Abort/Esc)
 */
class LocalChatOrchestrator(private val container: AppContainer) {

    private val json = Json { ignoreUnknownKeys = true }
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .build()

    private val _state = MutableStateFlow(ChatUiState())
    val state: StateFlow<ChatUiState> = _state.asStateFlow()

    val engineState: StateFlow<EngineState> get() = container.workspaceLlamaBackend.state

    private val _piTurns = MutableStateFlow<List<PiChatTurn>>(emptyList())
    val piTurns: StateFlow<List<PiChatTurn>> = _piTurns.asStateFlow()

    private val _piStatusNote = MutableStateFlow<String?>(null)
    val piStatusNote: StateFlow<String?> = _piStatusNote.asStateFlow()

    private val _piContextUsed = MutableStateFlow(0)
    val piContextUsed: StateFlow<Int> = _piContextUsed.asStateFlow()

    private val _piContextMax = MutableStateFlow(8192)
    val piContextMax: StateFlow<Int> = _piContextMax.asStateFlow()

    private val _piThinkingLevel = MutableStateFlow("off")
    val piThinkingLevel: StateFlow<String> = _piThinkingLevel.asStateFlow()

    private val _piIsRunning = MutableStateFlow(false)
    val piIsRunning: StateFlow<Boolean> = _piIsRunning.asStateFlow()

    private var activeJob: Job? = null
    private var piCollectorJob: Job? = null
    private var currentAssistantMsgId: String? = null
    private var currentPiTurnId: String? = null
    private var lastStartedLocalKey: String? = null
    private var lastFailedCtxTokens: Int = 8192

    init {
        observePiEvents()
        container.appScope.launch {
            container.preferencesRepository.preferencesFlow.collect { prefs ->
                refreshHeaderLabels(prefs)
                _piThinkingLevel.value = if (prefs.deepThinkEnabled) "medium" else "off"
            }
        }
        container.appScope.launch {
            container.installedModels.collect { refreshHeaderLabels(container.latestPrefs.value) }
        }
        container.appScope.launch {
            container.workspaceLlamaBackend.state.collect { eng ->
                when (eng) {
                    is EngineState.Starting -> {
                        val note = "${eng.stage}… (${eng.elapsedMs / 1000}s)"
                        _state.update { it.copy(statusNote = note) }
                        _piStatusNote.value = note
                    }
                    is EngineState.Ready -> {
                        _piContextMax.value = eng.contextSize.coerceAtLeast(1024)
                        if (!_state.value.isGenerating) {
                            _state.update { it.copy(statusNote = null) }
                        }
                        if (!_piIsRunning.value) {
                            _piStatusNote.value = null
                        }
                    }
                    is EngineState.Error -> {
                        _state.update { it.copy(statusNote = null, isGenerating = false) }
                        _piStatusNote.value = null
                        _piIsRunning.value = false
                    }
                    else -> Unit
                }
            }
        }
    }

    private fun refreshHeaderLabels(prefs: JarvisPreferences) {
        val model = container.resolveCodingModel()
        val label = when {
            prefs.activeCloudProvider != CloudProviderType.LOCAL ->
                "${prefs.activeCloudProvider.displayName} · Cloud"
            model != null -> model.displayName
            else -> "Fast-Path · 0 MB LLM"
        }
        val ctx = when {
            prefs.activeCloudProvider != CloudProviderType.LOCAL ->
                prefs.customContextTokens?.let { "${it / 1024}k" } ?: "Cloud"
            prefs.customContextTokens != null -> "${prefs.customContextTokens} ctx"
            model != null -> {
                val mem = MemoryTelemetry.snapshot(container.app)
                val est = ContextBudgetCalculator.calculate(
                    metadata = StoreContextEstimator.installedToMetadata(model),
                    availableRamBytes = mem.availableBytes,
                    selectedKvQuant = prefs.kvQuant,
                    profile = if (prefs.appMode == AppMode.WORKSPACE) RuntimeProfile.WORKSPACE_WITH_PI else RuntimeProfile.ASSISTANT_OVERLAY,
                    mmprojFileBytes = if (effectiveMmproj(model, prefs) != null) model.mmprojSizeBytes else 0L
                )
                if (est.safeRecommendedContext > 0) "${est.safeRecommendedContext / 1024}k safe" else "Auto"
            }
            else -> "Auto Safe"
        }
        _state.update { it.copy(activeModelLabel = label, activeContextLabel = ctx) }
    }

    /**
     * Explicit PocketPal-style model pre-load into RAM (persistent residency).
     */
    fun loadModelExplicit(model: InstalledModel, overrideCtxTokens: Int? = null) {
        container.appScope.launch {
            container.preferencesRepository.update { it.activeCodingModelId(model.id) }
            val prefs = container.latestPrefs.value
            val ctx = overrideCtxTokens ?: resolveContextWindow(model, prefs)
            lastFailedCtxTokens = ctx
            GlobalLlmMutex.withExclusiveOwner(LlmOwner.WORKSPACE, "Pre-loading ${model.displayName}") {
                val res = ensureLocalServer(model, prefs, ctx)
                if (res.isSuccess) {
                    container.workspaceLlamaBackend.refreshLoadedRssMb()
                }
            }
        }
    }

    /**
     * Explicit PocketPal-style Offload / Unload freeing 100% of model RAM immediately.
     */
    fun offloadEngine() {
        container.appScope.launch {
            runCatching { container.piRpcClient.stop() }
            container.workspaceLlamaBackend.stop("Offloaded by user")
            lastStartedLocalKey = null
            _piIsRunning.value = false
            _piStatusNote.value = null
            _state.update { it.copy(isGenerating = false, statusNote = null) }
        }
    }

    fun retryEngine() {
        val model = container.resolveCodingModel() ?: return
        loadModelExplicit(model, overrideCtxTokens = lastFailedCtxTokens.coerceAtLeast(1024))
    }

    fun fallback4096() {
        val model = container.resolveCodingModel() ?: return
        loadModelExplicit(model, overrideCtxTokens = 4096)
    }

    suspend fun runSpeedBenchmark(): Result<BenchmarkResult> {
        val ready = container.workspaceLlamaBackend.state.value as? EngineState.Ready
            ?: return Result.failure(IllegalStateException("Load a local model first before running benchmark."))
        val cfg = container.workspaceLlamaBackend.lastLaunchConfig()
        val t = cfg?.overrideDecodeThreads?.takeIf { it > 0 } ?: 4
        val tb = cfg?.overrideBatchThreads?.takeIf { it > 0 } ?: 6
        val ub = cfg?.ubatchSize ?: 256
        val res = EngineAutoTuner.runSingleBenchmark(ready.baseUrl, t, tb, ub)
        res.onSuccess { b ->
            container.workspaceLlamaBackend.updateTelemetry {
                it.copy(ttftMs = b.ttftMs, prefillTps = b.prefillTps, decodeTps = b.decodeTps)
            }
            _state.update { it.copy(lastTokensPerSec = b.decodeTps) }
            container.preferencesRepository.update { it.lastBenchSummary(b.toCompactSummary()) }
        }
        return res
    }

    suspend fun runAutoTune(onProgress: (String) -> Unit): Result<String> {
        val model = container.resolveCodingModel()
            ?: return Result.failure(IllegalStateException("Install and select a local model first."))
        val prefs = container.latestPrefs.value
        val ctx = resolveContextWindow(model, prefs)
        val baseCfg = buildServerConfig(model, prefs, ctx)
        return GlobalLlmMutex.withExclusiveOwner(LlmOwner.WORKSPACE, "Auto-tuning threads") {
            val tune = EngineAutoTuner.autoTune(container.workspaceLlamaBackend, baseCfg, onProgress)
            tune.map { res ->
                val summary = res.bestResult.toCompactSummary()
                container.preferencesRepository.update { ed ->
                    ed.tunedDecodeThreads(res.bestDecodeThreads)
                    ed.tunedBatchThreads(res.bestBatchThreads)
                    ed.tunedUbatchSize(res.bestUbatchSize)
                    ed.lastBenchSummary(summary)
                }
                lastStartedLocalKey = null
                summary
            }
        }
    }

    // -------------------------------------------------------------------------
    // Assistant Mode chat (lightweight everyday chat + instant Fast-Path)
    // -------------------------------------------------------------------------

    fun sendMessage(rawText: String, attachedImages: List<Uri>) {
        val text = rawText.trim()
        if (text.isEmpty() && attachedImages.isEmpty()) return
        if (_state.value.isGenerating) return

        val prefs = container.latestPrefs.value
        val userMsg = ChatMessageUi(isUser = true, text = text, imageUris = attachedImages)
        val assistantMsgId = UUID.randomUUID().toString()
        currentAssistantMsgId = assistantMsgId

        _state.update {
            it.copy(
                messages = it.messages + userMsg + ChatMessageUi(id = assistantMsgId, isUser = false, text = ""),
                isGenerating = true,
                statusNote = null
            )
        }

        activeJob = container.appScope.launch {
            try {
                // 1) Instant zero-LLM offline fast-path for device status/date/time/torch/alarms/apps
                if (attachedImages.isEmpty()) {
                    val fastMatch = DeterministicFastPath.match(text)
                    if (fastMatch != null) {
                        val toolRes = container.deviceToolsExecutor.execute(fastMatch.toolName, fastMatch.args)
                        updateAssistantMessage(assistantMsgId) {
                            it.copy(text = toolRes.summary, contextLabel = "Offline Fast-Path · 0 MB LLM")
                        }
                        finishGeneration()
                        return@launch
                    }
                }

                val processedImages = withContext(Dispatchers.IO) {
                    attachedImages.mapNotNull { uri ->
                        ImagePreprocessor.preprocess(
                            context = container.app,
                            uri = uri,
                            maxResolution = prefs.imageMaxResolution,
                            jpegQuality = prefs.imageJpegQuality
                        ).getOrNull()?.let { img ->
                            PiPromptImage(
                                base64Data = img.base64DataUri.substringAfter("base64,", img.base64DataUri),
                                mimeType = "image/jpeg"
                            )
                        }
                    }
                }

                val activeModel = container.resolveCodingModel()
                if (prefs.activeCloudProvider == CloudProviderType.LOCAL && activeModel == null) {
                    updateAssistantMessage(assistantMsgId) {
                        it.copy(
                            text = "No local model is installed yet. Open the **Model Store** to download **Spark-X2.6-1.7B**, **LFM3-VL-2B**, or **Qwen3.5-4B** — or configure a Cloud API key in Settings.\n\nMeanwhile, offline commands like *\"what time is it\"*, *\"battery status\"*, *\"turn on flashlight\"*, and *\"set alarm 6:30 AM\"* already work instantly!"
                        )
                    }
                    finishGeneration()
                    return@launch
                }

                val resolvedCtx = resolveContextWindow(activeModel, prefs)
                val deviceLine = container.deviceContextProvider.snapshot().toCompactContextLine()
                runAssistantTurn(assistantMsgId, text, processedImages, activeModel, prefs, resolvedCtx, deviceLine)
            } catch (e: Exception) {
                updateAssistantMessage(assistantMsgId) {
                    it.copy(text = "Error: ${e.message ?: e.javaClass.simpleName}")
                }
                finishGeneration()
            }
        }
    }

    fun stopGeneration() {
        container.appScope.launch {
            runCatching { container.piRpcClient.abort() }
            activeJob?.cancel()
            activeJob = null
            finishGeneration()
        }
    }

    fun clearConversation() {
        _state.update { it.copy(messages = emptyList(), statusNote = null) }
    }

    // -------------------------------------------------------------------------
    // Authentic Official Pi Coding Agent v1.11.0 RPC Workspace Controls
    // -------------------------------------------------------------------------

    fun sendPiPrompt(rawText: String, images: List<PiPromptImage> = emptyList()) {
        val text = rawText.trim()
        if (text.isEmpty() && images.isEmpty()) return
        if (text.startsWith("/")) {
            runPiSlashCommand(text)
            return
        }
        val userTurn = PiChatTurn(id = UUID.randomUUID().toString(), isUser = true, text = text)
        val assistantTurnId = UUID.randomUUID().toString()
        currentPiTurnId = assistantTurnId
        _piTurns.update {
            it + userTurn + PiChatTurn(id = assistantTurnId, isUser = false, text = "", isStreaming = true)
        }
        _piIsRunning.value = true

        container.appScope.launch {
            val prefs = container.latestPrefs.value
            val model = container.resolveCodingModel()
            val isCloud = prefs.activeCloudProvider != CloudProviderType.LOCAL
            if (!isCloud && model == null) {
                updatePiTurn(assistantTurnId) {
                    it.copy(
                        text = "No local model installed. Tap Models to download Spark-X2.6-1.7B, LFM3-VL-2B, or Qwen3.5-4B — or switch to a Cloud API provider in Config -> MODELS.",
                        isStreaming = false
                    )
                }
                _piIsRunning.value = false
                return@launch
            }
            val ctxTokens = resolveContextWindow(model, prefs)
            _piContextMax.value = ctxTokens
            val deviceLine = container.deviceContextProvider.snapshot().toCompactContextLine()

            val ready = if (!isCloud && model != null) {
                GlobalLlmMutex.withExclusiveOwner(LlmOwner.WORKSPACE, "Official Pi Workspace") {
                    ensureLocalServer(model, prefs, ctxTokens)
                }
            } else {
                Result.success("cloud")
            }
            if (ready.isFailure) {
                val msg = ready.exceptionOrNull()?.message ?: "Failed to start local engine"
                updatePiTurn(assistantTurnId) {
                    it.copy(text = "Engine error: $msg", isStreaming = false)
                }
                _piIsRunning.value = false
                return@launch
            }

            val started = ensurePiRpcRunning(model, prefs, ctxTokens, deviceLine)
            if (started.isFailure) {
                updatePiTurn(assistantTurnId) {
                    it.copy(text = "Pi RPC startup error: ${started.exceptionOrNull()?.message}", isStreaming = false)
                }
                _piIsRunning.value = false
                return@launch
            }

            _piStatusNote.value = "Official Pi v1.11.0 running…"
            val res = container.piRpcClient.prompt(text, images)
            if (res.isFailure) {
                updatePiTurn(assistantTurnId) {
                    it.copy(text = "Pi prompt error: ${res.exceptionOrNull()?.message}", isStreaming = false)
                }
                _piIsRunning.value = false
                _piStatusNote.value = null
            } else {
                refreshPiStatsQuietly()
            }
        }
    }

    fun steerPi(message: String) {
        container.appScope.launch {
            _piTurns.update {
                it + PiChatTurn(UUID.randomUUID().toString(), isUser = true, text = "[Steer] $message")
            }
            container.piRpcClient.steer(message)
        }
    }

    fun followUpPi(message: String) {
        container.appScope.launch {
            _piTurns.update {
                it + PiChatTurn(UUID.randomUUID().toString(), isUser = true, text = "[Queued] $message")
            }
            container.piRpcClient.followUp(message)
        }
    }

    fun abortPi() {
        container.appScope.launch {
            runCatching { container.piRpcClient.abort() }
            _piIsRunning.value = false
            _piStatusNote.value = null
            currentPiTurnId?.let { id -> updatePiTurn(id) { it.copy(isStreaming = false) } }
        }
    }

    fun setPiThinkingLevel(level: String) {
        _piThinkingLevel.value = level
        container.appScope.launch {
            container.preferencesRepository.update { it.deepThinkEnabled(level != "off") }
            if (container.piRpcClient.isAlive) {
                container.piRpcClient.setThinkingLevel(level)
            }
        }
    }

    fun runPiSlashCommand(rawCmd: String) {
        val parts = rawCmd.trim().split(Regex("\\s+"), limit = 2)
        val cmd = parts[0].lowercase()
        val arg = parts.getOrNull(1)?.trim().orEmpty()
        container.appScope.launch {
            when (cmd) {
                "/new" -> {
                    container.piRpcClient.newSession()
                    _piTurns.value = emptyList()
                    _piContextUsed.value = 0
                    appendPiSystemNote("Started a fresh official Pi session.")
                }
                "/compact" -> {
                    _piStatusNote.value = "Compacting context…"
                    val res = container.piRpcClient.compact(arg.ifBlank { null })
                    _piStatusNote.value = null
                    appendPiSystemNote(if (res.isSuccess) "Context compacted cleanly." else "Compact failed: ${res.exceptionOrNull()?.message}")
                    refreshPiStatsQuietly()
                }
                "/name" -> {
                    if (arg.isNotBlank()) {
                        val res = container.piRpcClient.setSessionName(arg)
                        appendPiSystemNote(if (res.isSuccess) "Session renamed to \"$arg\"." else "Rename failed: ${res.exceptionOrNull()?.message}")
                    } else {
                        appendPiSystemNote("Usage: /name <session title>")
                    }
                }
                "/thinking" -> {
                    val lvl = arg.ifBlank { "medium" }
                    setPiThinkingLevel(lvl)
                    appendPiSystemNote("Thinking level set to `$lvl`.")
                }
                "/reload" -> reloadPiEcosystem()
                "/tree", "/sessions", "/resume" -> {
                    appendPiSystemNote("Open the **Tree** tab to inspect branches, fork nodes, or resume saved JSONL sessions.")
                }
                "/fork" -> {
                    if (arg.isNotBlank()) forkPiFromEntry(arg)
                    else appendPiSystemNote("Open the **Tree** tab and tap **Fork** on any branch node.")
                }
                "/export" -> exportPiSessionHtml(container.app)
                "/model" -> {
                    val model = container.resolveCodingModel()
                    appendPiSystemNote("Active model: ${model?.displayName ?: container.latestPrefs.value.activeCloudProvider.displayName}. Change models in **Model Store** or **Config → MODELS**.")
                }
                else -> {
                    if (container.piRpcClient.isAlive) {
                        val userTurn = PiChatTurn(UUID.randomUUID().toString(), isUser = true, text = rawCmd)
                        val asstId = UUID.randomUUID().toString()
                        currentPiTurnId = asstId
                        _piTurns.update {
                            it + userTurn + PiChatTurn(asstId, isUser = false, text = "", isStreaming = true)
                        }
                        _piIsRunning.value = true
                        container.piRpcClient.prompt(rawCmd)
                    } else {
                        appendPiSystemNote("Start a prompt first so Pi RPC can handle `$cmd`.")
                    }
                }
            }
        }
    }

    fun forkPiFromEntry(entryId: String) {
        container.appScope.launch {
            val res = container.piRpcClient.fork(entryId)
            appendPiSystemNote(
                if (res.isSuccess) "Forked session from node `${entryId.take(10)}`."
                else "Fork failed: ${res.exceptionOrNull()?.message}"
            )
        }
    }

    fun switchPiSession(sessionPath: String) {
        container.appScope.launch {
            val res = container.piRpcClient.switchSession(sessionPath)
            appendPiSystemNote(
                if (res.isSuccess) "Resumed session `${File(sessionPath).name}`."
                else "Resume failed: ${res.exceptionOrNull()?.message}"
            )
            refreshPiStatsQuietly()
        }
    }

    fun reloadPiEcosystem() {
        container.appScope.launch {
            _piStatusNote.value = "Reloading Pi extensions, skills & AGENTS.md…"
            val customExts = container.piEcosystemManager.enabledCustomExtensionPaths()
            val res = container.piRpcClient.reloadWithCurrentConfig(customExts)
            _piStatusNote.value = null
            if (res.isSuccess) {
                runCatching { container.piRpcClient.getCommands() }
                appendPiSystemNote("Reloaded official Pi extensions, skills, prompts, and AGENTS.md.")
            } else {
                appendPiSystemNote("Reload note: ${res.exceptionOrNull()?.message}")
            }
        }
    }

    fun exportPiSessionHtml(context: Context) {
        container.appScope.launch {
            val outDir = File(context.cacheDir, "exports").apply { mkdirs() }
            val outFile = File(outDir, "jarvis-pi-session-${System.currentTimeMillis()}.html")
            val res = container.piRpcClient.exportHtml(outFile.absolutePath)
            if (res.isSuccess && outFile.exists()) {
                val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", outFile)
                val share = Intent(Intent.ACTION_SEND).apply {
                    type = "text/html"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                runCatching {
                    context.startActivity(Intent.createChooser(share, "Share Pi Session HTML").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
                appendPiSystemNote("Exported session HTML (${outFile.length() / 1024} KB).")
            } else {
                appendPiSystemNote("Export failed: ${res.exceptionOrNull()?.message ?: "Start a Pi session first."}")
            }
        }
    }

    // -------------------------------------------------------------------------
    // Internal server & Pi RPC helpers
    // -------------------------------------------------------------------------

    private fun buildServerConfig(model: InstalledModel, prefs: JarvisPreferences, ctxTokens: Int): ServerLaunchConfig {
        val mmproj = effectiveMmproj(model, prefs)
        val specMode = if (mmproj == null && model.supportsMtp && prefs.qwen4bVariant == Qwen4bVariant.MTP_SPEED) {
            SpeculativeMode.DRAFT_MTP
        } else {
            SpeculativeMode.NONE
        }
        return ServerLaunchConfig(
            modelFile = File(model.filePath),
            host = "127.0.0.1",
            port = 18080,
            contextSize = ctxTokens,
            kvQuant = prefs.kvQuant,
            mmprojFile = mmproj,
            speculativeMode = specMode,
            reasoningMode = if (prefs.deepThinkEnabled) ReasoningMode.ON else ReasoningMode.OFF,
            backendMode = prefs.backendMode,
            parallelSlots = 1,
            batchSize = 512,
            ubatchSize = prefs.tunedUbatchSize.coerceIn(128, 512),
            overrideDecodeThreads = prefs.tunedDecodeThreads,
            overrideBatchThreads = prefs.tunedBatchThreads,
            cacheReuseTokens = 256,
            slotPromptSimilarity = 0.5f,
            priorityLevel = 2,
            cacheDiskDir = if (prefs.diskKvEnabled) container.diskKvCacheManager.activeCacheDir else null,
            slotSaveDir = if (prefs.diskKvEnabled) container.diskKvCacheManager.slotSaveDir else null,
            startupTimeoutMs = 25_000L,
            topology = container.topology
        )
    }

    private suspend fun ensureLocalServer(
        model: InstalledModel,
        prefs: JarvisPreferences,
        ctxTokens: Int
    ): Result<String> {
        val config = buildServerConfig(model, prefs, ctxTokens)
        val key = "${model.id}|$ctxTokens|${prefs.kvQuant.name}|${config.mmprojFile?.absolutePath}|" +
            "${config.speculativeMode.name}|${prefs.deepThinkEnabled}|${prefs.backendMode.name}|" +
            "${prefs.diskKvEnabled}|${config.overrideDecodeThreads}|${config.ubatchSize}"

        if (lastStartedLocalKey == key && container.workspaceLlamaBackend.healthCheck()) {
            return Result.success("http://127.0.0.1:18080")
        }
        lastFailedCtxTokens = ctxTokens
        val result = container.workspaceLlamaBackend.start(config)
        if (result.isSuccess) {
            lastStartedLocalKey = key
        }
        return result
    }

    private suspend fun ensurePiRpcRunning(
        model: InstalledModel?,
        prefs: JarvisPreferences,
        ctxTokens: Int,
        deviceLine: String
    ): Result<Unit> {
        _piStatusNote.value = "Preparing official Pi v1.11.0…"
        val bundleRes = container.piBundleExtractor.ensureExtracted()
        if (bundleRes.isFailure) return Result.failure(bundleRes.exceptionOrNull()!!)
        val bundlePaths = bundleRes.getOrThrow()

        // Ensure `pi` CLI wrapper points directly at the extracted bundle for Live Pi TUI tab!
        container.runtimeManager.installPiWrapperScript(
            piCliJsPath = bundlePaths.piCliJs.absolutePath,
            agentDirPath = container.piEcosystemManager.agentDir.absolutePath,
            nodeModulesPath = bundlePaths.nodeModulesDir.absolutePath
        )

        val project = container.projectManager.listProjects().firstOrNull { it.id == prefs.activeProjectId }
            ?: container.projectManager.ensureStarterProject()
        val projectRoot = File(project.rootDirPath)
        val agentDir = container.piEcosystemManager.agentDir.apply { mkdirs() }
        val sessionDir = container.piEcosystemManager.projectSessionsDir(projectRoot)

        PiModelsConfigWriter.writeAgentsMd(projectRoot, prefs, deviceLine)
        val (_, target) = PiModelsConfigWriter.writeModelsConfig(
            agentDir = agentDir,
            preferences = prefs,
            localServerPort = 18080,
            localModelId = model?.id ?: "local",
            localContextTokens = ctxTokens,
            localSupportsVision = prefs.visionEnabled && (model?.let { effectiveMmproj(it, prefs) != null } == true)
        )

        val apiKey = if (prefs.activeCloudProvider != CloudProviderType.LOCAL) {
            container.secureApiKeyStore.getKey(prefs.activeCloudProvider)
        } else ""

        if (!container.piRpcClient.isAlive) {
            if (!container.deviceBridgeServer.isRunning) {
                runCatching { container.deviceBridgeServer.start() }
            }
            val startRes = container.piRpcClient.start(
                PiClientConfig(
                    bundlePaths = bundlePaths,
                    workingDir = projectRoot,
                    agentDir = agentDir,
                    preferences = prefs,
                    modelTarget = target,
                    deviceBridgeUrl = container.deviceBridgeServer.baseUrl,
                    deviceBridgeToken = container.deviceBridgeServer.bearerToken,
                    cloudApiKey = apiKey,
                    sessionDir = sessionDir,
                    continueSession = sessionDir.listFiles()?.any { it.name.endsWith(".jsonl") } == true,
                    customExtensions = container.piEcosystemManager.enabledCustomExtensionPaths()
                )
            )
            if (startRes.isFailure) return startRes
            runCatching { container.piRpcClient.getCommands() }
        }
        runCatching { container.piRpcClient.setThinkingLevel(_piThinkingLevel.value) }
        return Result.success(Unit)
    }

    private suspend fun refreshPiStatsQuietly() {
        runCatching {
            val resp = container.piRpcClient.getSessionStats().getOrNull()
            val raw = resp?.data?.toString().orEmpty()
            Regex("\"contextTokens\"\\s*:\\s*(\\d+)").find(raw)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let {
                _piContextUsed.value = it
                container.workspaceLlamaBackend.updateTelemetry { t -> t.copy(ctxUsed = it) }
            }
        }
    }

    private suspend fun runAssistantTurn(
        assistantMsgId: String,
        text: String,
        images: List<PiPromptImage>,
        model: InstalledModel?,
        prefs: JarvisPreferences,
        ctxTokens: Int,
        deviceLine: String
    ) {
        val isCloud = prefs.activeCloudProvider != CloudProviderType.LOCAL
        val startNs = System.nanoTime()

        val baseUrl: String
        val apiKey: String
        val modelId: String

        if (!isCloud && model != null) {
            val loaded = GlobalLlmMutex.withExclusiveOwner(LlmOwner.WORKSPACE, "Assistant chat") {
                ensureLocalServer(model, prefs, ctxTokens)
            }
            if (loaded.isFailure) {
                updateAssistantMessage(assistantMsgId) {
                    it.copy(text = "Local server failed: ${loaded.exceptionOrNull()?.message}")
                }
                finishGeneration()
                return
            }
            baseUrl = "http://127.0.0.1:18080/v1"
            apiKey = "local-unused"
            modelId = model.id
        } else {
            val provider = prefs.activeCloudProvider
            apiKey = container.secureApiKeyStore.getKey(provider)
            if (apiKey.isBlank()) {
                updateAssistantMessage(assistantMsgId) {
                    it.copy(text = "No API key saved for ${provider.displayName}. Add it in Settings → Cloud API Providers.")
                }
                finishGeneration()
                return
            }
            baseUrl = if (provider == CloudProviderType.CUSTOM) {
                prefs.cloudCustomBaseUrl.trimEnd('/')
            } else provider.defaultBaseUrl.trimEnd('/')
            modelId = prefs.cloudModelId.ifBlank { provider.defaultModel }
        }

        _state.update { it.copy(statusNote = "Generating…") }
        val systemPrompt = buildString {
            appendLine("You are Jarvis (Created by Kanhaiya Mishra), a helpful, concise offline-first Android assistant.")
            appendLine("User: ${prefs.userName.ifBlank { "Friend" }} | Language: ${prefs.language} | Tone: ${prefs.assistantTone}")
            appendLine(deviceLine)
            appendLine("Answer directly from the device context above for date, time, battery, temperature, RAM, and storage.")
        }

        val userContent = if (images.isEmpty()) {
            buildJsonObject { put("text", text) }["text"]!!
        } else {
            buildJsonArray {
                add(buildJsonObject { put("type", "text"); put("text", text.ifBlank { "Describe this image." }) })
                images.forEach { img ->
                    add(buildJsonObject {
                        put("type", "image_url")
                        put("image_url", buildJsonObject {
                            put("url", "data:${img.mimeType};base64,${img.base64Data}")
                        })
                    })
                }
            }
        }

        val body = buildJsonObject {
            put("model", modelId)
            put("stream", false)
            put("cache_prompt", true)
            put("messages", buildJsonArray {
                add(buildJsonObject { put("role", "system"); put("content", systemPrompt) })
                add(buildJsonObject { put("role", "user"); put("content", userContent) })
            })
        }

        val req = Request.Builder()
            .url("$baseUrl/chat/completions")
            .header("Authorization", "Bearer $apiKey")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()

        val respText = withContext(Dispatchers.IO) {
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IllegalStateException("HTTP ${resp.code}: ${resp.body?.string()?.take(200)}")
                }
                resp.body?.string().orEmpty()
            }
        }

        val parsed = json.parseToJsonElement(respText).jsonObject
        val rawReply = parsed["choices"]?.jsonArray?.firstOrNull()?.jsonObject
            ?.get("message")?.jsonObject?.get("content")?.jsonPrimitive?.contentOrNull
            .orEmpty().ifBlank { "(empty response)" }
        val trimmedReply = rawReply.trim()
        val reply = if (trimmedReply.startsWith("{") || trimmedReply.startsWith("```json")) {
            JarvisNativeEngine.sanitizeToolCallJson(trimmedReply).ifBlank { rawReply }
        } else {
            rawReply
        }
        val timings = parsed["timings"]?.jsonObject
        val promptMs = timings?.get("prompt_ms")?.jsonPrimitive?.contentOrNull?.toDoubleOrNull()?.toLong()
        val prefillTps = timings?.get("prompt_per_second")?.jsonPrimitive?.contentOrNull?.toDoubleOrNull()
        val predTps = timings?.get("predicted_per_second")?.jsonPrimitive?.contentOrNull?.toDoubleOrNull()
        val completionTokens = parsed["usage"]?.jsonObject?.get("completion_tokens")
            ?.jsonPrimitive?.contentOrNull?.toDoubleOrNull()
        val promptTokens = parsed["usage"]?.jsonObject?.get("prompt_tokens")
            ?.jsonPrimitive?.contentOrNull?.toIntOrNull() ?: 0
        val elapsedSec = ((System.nanoTime() - startNs) / 1e9).coerceAtLeast(0.05)
        val tps = predTps ?: completionTokens?.let { it / elapsedSec }

        container.workspaceLlamaBackend.updateTelemetry {
            it.copy(
                ttftMs = promptMs ?: (elapsedSec * 1000).toLong(),
                prefillTps = prefillTps,
                decodeTps = tps,
                ctxUsed = promptTokens + (completionTokens?.toInt() ?: 0),
                ctxMax = ctxTokens
            )
        }

        updateAssistantMessage(assistantMsgId) {
            it.copy(
                text = reply,
                tokensPerSec = tps,
                ttftMs = promptMs,
                prefillTps = prefillTps,
                contextLabel = "${promptTokens}/$ctxTokens ctx"
            )
        }
        _state.update { it.copy(lastTokensPerSec = tps) }
        finishGeneration()
    }

    private fun observePiEvents() {
        piCollectorJob?.cancel()
        piCollectorJob = container.appScope.launch {
            container.piRpcClient.events.collect { event ->
                val piId = currentPiTurnId
                when (event) {
                    is PiStreamEvent.TextDelta -> {
                        piId?.let { id -> updatePiTurn(id) { it.copy(text = it.text + event.delta) } }
                    }
                    is PiStreamEvent.ThinkingDelta -> {
                        piId?.let { id -> updatePiTurn(id) { it.copy(thinkingText = it.thinkingText + event.delta) } }
                    }
                    is PiStreamEvent.ToolStarted, is PiStreamEvent.ToolUpdated, is PiStreamEvent.ToolFinished -> {
                        val snap = container.piRpcClient.steps.value
                        piId?.let { id -> updatePiTurn(id) { it.copy(steps = snap) } }
                    }
                    is PiStreamEvent.CompactionEvent -> {
                        _piStatusNote.value = if (event.running) "Auto-compacting Pi context…" else null
                    }
                    is PiStreamEvent.AgentSettled -> {
                        val snap = container.piRpcClient.steps.value
                        piId?.let { id -> updatePiTurn(id) { it.copy(steps = snap, isStreaming = false) } }
                        _piIsRunning.value = false
                        _piStatusNote.value = null
                        refreshPiStatsQuietly()
                    }
                    is PiStreamEvent.ProcessError -> {
                        piId?.let { id ->
                            updatePiTurn(id) {
                                it.copy(text = (it.text + "\n\n⚠ ${event.message}").trim(), isStreaming = false)
                            }
                        }
                        _piIsRunning.value = false
                        _piStatusNote.value = null
                    }
                    else -> Unit
                }
            }
        }
    }

    private fun resolveContextWindow(model: InstalledModel?, prefs: JarvisPreferences): Int {
        // Honor user's UNLIMITED typed numeric context window without clamping!
        prefs.customContextTokens?.let { if (it > 0) return it }
        if (model == null) return ContextBudgetCalculator.DEFAULT_AUTO_SAFE_CAP
        val mem = MemoryTelemetry.snapshot(container.app)
        val est = ContextBudgetCalculator.calculate(
            metadata = StoreContextEstimator.installedToMetadata(model),
            availableRamBytes = mem.availableBytes,
            selectedKvQuant = prefs.kvQuant,
            profile = if (prefs.appMode == AppMode.WORKSPACE) RuntimeProfile.WORKSPACE_WITH_PI else RuntimeProfile.ASSISTANT_OVERLAY,
            mmprojFileBytes = if (effectiveMmproj(model, prefs) != null) model.mmprojSizeBytes else 0L
        )
        return est.safeRecommendedContext.takeIf { it >= 1024 } ?: 4096
    }

    private fun effectiveMmproj(model: InstalledModel, prefs: JarvisPreferences): File? {
        if (!prefs.visionEnabled) return null
        if (model.id in prefs.visionDisabledModelIds) return null
        if (model.supportsMtp && prefs.qwen4bVariant != Qwen4bVariant.VISION) return null
        if (model.id == "qwen3.5-4b" && prefs.qwen4bVariant != Qwen4bVariant.VISION) return null
        val p = model.mmprojPath ?: return null
        return File(p).takeIf { it.exists() }
    }

    private fun appendPiSystemNote(msg: String) {
        _piTurns.update {
            it + PiChatTurn(id = UUID.randomUUID().toString(), isUser = false, text = msg, contextNote = "Pi RPC")
        }
    }

    private fun updatePiTurn(id: String, transform: (PiChatTurn) -> PiChatTurn) {
        _piTurns.update { list -> list.map { if (it.id == id) transform(it) else it } }
    }

    private fun updateAssistantMessage(id: String, transform: (ChatMessageUi) -> ChatMessageUi) {
        _state.update { s ->
            s.copy(messages = s.messages.map { if (it.id == id) transform(it) else it })
        }
    }

    private fun finishGeneration() {
        _state.update { it.copy(isGenerating = false, statusNote = null) }
    }
}
