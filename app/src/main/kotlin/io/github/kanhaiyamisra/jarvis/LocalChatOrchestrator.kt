package io.github.kanhaiyamisra.jarvis

import android.net.Uri
import io.github.kanhaiyamisra.jarvis.common.model.AppMode
import io.github.kanhaiyamisra.jarvis.common.model.CloudProviderType
import io.github.kanhaiyamisra.jarvis.common.model.InstalledModel
import io.github.kanhaiyamisra.jarvis.common.model.JarvisPreferences
import io.github.kanhaiyamisra.jarvis.common.model.Qwen4bVariant
import io.github.kanhaiyamisra.jarvis.common.runtime.GlobalLlmMutex
import io.github.kanhaiyamisra.jarvis.common.runtime.LlmOwner
import io.github.kanhaiyamisra.jarvis.devicetools.DeterministicFastPath
import io.github.kanhaiyamisra.jarvis.engine.ReasoningMode
import io.github.kanhaiyamisra.jarvis.engine.ServerLaunchConfig
import io.github.kanhaiyamisra.jarvis.engine.SpeculativeMode
import io.github.kanhaiyamisra.jarvis.hardware.ContextBudgetCalculator
import io.github.kanhaiyamisra.jarvis.hardware.MemoryTelemetry
import io.github.kanhaiyamisra.jarvis.hardware.RuntimeProfile
import io.github.kanhaiyamisra.jarvis.settings.ImagePreprocessor
import io.github.kanhaiyamisra.jarvis.store.StoreContextEstimator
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
import kotlinx.serialization.json.JsonObject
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
 * Unified runtime orchestrator driving:
 * - Instant zero-LLM offline `DeterministicFastPath` for local device commands & telemetry
 * - Workspace Mode via unmodified official `@earendil-works/pi-coding-agent@1.11.0` RPC
 * - Local `llama-server` (guarded by `GlobalLlmMutex` + unlimited user context override)
 * - Optional Cloud API providers (OpenAI / Anthropic / Gemini / OpenRouter / Custom)
 */
class LocalChatOrchestrator(private val container: AppContainer) {

    private val json = Json { ignoreUnknownKeys = true }
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .build()

    private val _state = MutableStateFlow(ChatUiState())
    val state: StateFlow<ChatUiState> = _state.asStateFlow()

    private var activeJob: Job? = null
    private var piCollectorJob: Job? = null
    private var currentAssistantMsgId: String? = null
    private var lastStartedLocalKey: String? = null

    init {
        observePiEvents()
        container.appScope.launch {
            container.preferencesRepository.preferencesFlow.collect { refreshHeaderLabels(it) }
        }
        container.appScope.launch {
            container.installedModels.collect { refreshHeaderLabels(container.latestPrefs.value) }
        }
    }

    private fun refreshHeaderLabels(prefs: JarvisPreferences) {
        val model = container.resolveCodingModel()
        val label = when {
            prefs.activeCloudProvider != CloudProviderType.LOCAL ->
                "${prefs.activeCloudProvider.displayName} · Cloud"
            model != null -> "${model.displayName} · Local"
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
                if (attachedImages.isEmpty() && prefs.appMode == AppMode.ASSISTANT) {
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

                // 2) Preprocess attached images honoring detailed Vision settings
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
                            text = "No local model is installed yet. Open the Model Store to download **Spark-X2.6-1.7B**, **LFM3-VL-2B**, or **Qwen3.5-4B** — or configure an optional Cloud API key in Settings.\n\nMeanwhile, offline commands like *\"what time is it\"*, *\"battery status\"*, *\"turn on flashlight\"*, and *\"set alarm 6:30 AM\"* already work instantly!"
                        )
                    }
                    finishGeneration()
                    return@launch
                }

                val resolvedCtx = resolveContextWindow(activeModel, prefs)
                val deviceLine = container.deviceContextProvider.snapshot().toCompactContextLine()

                if (prefs.appMode == AppMode.WORKSPACE) {
                    runViaOfficialPi(assistantMsgId, text, processedImages, activeModel, prefs, resolvedCtx, deviceLine)
                } else {
                    runAssistantTurn(assistantMsgId, text, processedImages, activeModel, prefs, resolvedCtx, deviceLine)
                }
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
        container.appScope.launch {
            runCatching { container.piRpcClient.newSession() }
            _state.update { it.copy(messages = emptyList(), statusNote = null) }
        }
    }

    private suspend fun ensureLocalServer(
        model: InstalledModel,
        prefs: JarvisPreferences,
        ctxTokens: Int
    ): Result<String> {
        val mmproj = effectiveMmproj(model, prefs)
        val specMode = if (mmproj == null && model.supportsMtp && prefs.qwen4bVariant == Qwen4bVariant.MTP_SPEED) {
            SpeculativeMode.DRAFT_MTP
        } else {
            SpeculativeMode.NONE
        }
        val key = "${model.id}|$ctxTokens|${prefs.kvQuant.name}|${mmproj?.absolutePath}|${specMode.name}|${prefs.deepThinkEnabled}|${prefs.backendMode.name}|${prefs.diskKvEnabled}"

        if (lastStartedLocalKey == key && container.workspaceLlamaBackend.healthCheck()) {
            return Result.success("http://127.0.0.1:18080")
        }

        _state.update { it.copy(statusNote = "Loading ${model.displayName} (${ctxTokens} ctx, ${prefs.kvQuant.llamaFlag})…") }

        val config = ServerLaunchConfig(
            modelFile = File(model.filePath),
            host = "127.0.0.1",
            port = 18080,
            contextSize = ctxTokens,
            kvQuant = prefs.kvQuant,
            mmprojFile = mmproj,
            speculativeMode = specMode,
            reasoningMode = if (prefs.deepThinkEnabled) ReasoningMode.ON else ReasoningMode.OFF,
            backendMode = prefs.backendMode,
            cacheDiskDir = if (prefs.diskKvEnabled) container.diskKvCacheManager.activeCacheDir else null,
            slotSaveDir = if (prefs.diskKvEnabled) container.diskKvCacheManager.slotSaveDir else null,
            topology = container.topology
        )

        val result = container.workspaceLlamaBackend.start(config)
        if (result.isSuccess) {
            lastStartedLocalKey = key
        }
        return result
    }

    private suspend fun runViaOfficialPi(
        assistantMsgId: String,
        text: String,
        images: List<PiPromptImage>,
        model: InstalledModel?,
        prefs: JarvisPreferences,
        ctxTokens: Int,
        deviceLine: String
    ) {
        val isCloud = prefs.activeCloudProvider != CloudProviderType.LOCAL
        if (!isCloud && model != null) {
            GlobalLlmMutex.withExclusiveOwner(LlmOwner.WORKSPACE, "Starting Workspace LLM") {
                val res = ensureLocalServer(model, prefs, ctxTokens)
                if (res.isFailure) {
                    updateAssistantMessage(assistantMsgId) {
                        it.copy(text = "Failed to start local llama-server: ${res.exceptionOrNull()?.message}")
                    }
                    finishGeneration()
                    return@withExclusiveOwner
                }
                launchAndPromptPi(assistantMsgId, text, images, model, prefs, ctxTokens, deviceLine)
            }
        } else {
            launchAndPromptPi(assistantMsgId, text, images, model, prefs, ctxTokens, deviceLine)
        }
    }

    private suspend fun launchAndPromptPi(
        assistantMsgId: String,
        text: String,
        images: List<PiPromptImage>,
        model: InstalledModel?,
        prefs: JarvisPreferences,
        ctxTokens: Int,
        deviceLine: String
    ) {
        _state.update { it.copy(statusNote = "Extracting / starting official Pi v1.11.0…") }
        val bundleRes = container.piBundleExtractor.ensureExtracted()
        if (bundleRes.isFailure) {
            updateAssistantMessage(assistantMsgId) {
                it.copy(text = "Failed to prepare official Pi runtime: ${bundleRes.exceptionOrNull()?.message}")
            }
            finishGeneration()
            return
        }
        val bundlePaths = bundleRes.getOrThrow()

        val project = container.projectManager.listProjects().firstOrNull { it.id == prefs.activeProjectId }
            ?: container.projectManager.ensureStarterProject()
        val projectRoot = File(project.rootDirPath)
        val agentDir = File(container.app.filesDir, "pi-agent-home").apply { mkdirs() }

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
                    cloudApiKey = apiKey
                )
            )
            if (startRes.isFailure) {
                updateAssistantMessage(assistantMsgId) {
                    it.copy(text = "Pi RPC startup error: ${startRes.exceptionOrNull()?.message}")
                }
                finishGeneration()
                return
            }
        }

        runCatching {
            container.piRpcClient.setThinkingLevel(if (prefs.deepThinkEnabled) "medium" else "off")
        }
        _state.update { it.copy(statusNote = "Pi v1.11.0 thinking…") }
        val promptRes = container.piRpcClient.prompt(text, images)
        if (promptRes.isFailure) {
            updateAssistantMessage(assistantMsgId) {
                it.copy(text = "Pi prompt error: ${promptRes.exceptionOrNull()?.message}")
            }
            finishGeneration()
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
        val reply = parsed["choices"]?.jsonArray?.firstOrNull()?.jsonObject
            ?.get("message")?.jsonObject?.get("content")?.jsonPrimitive?.contentOrNull
            .orEmpty().ifBlank { "(empty response)" }
        val completionTokens = parsed["usage"]?.jsonObject?.get("completion_tokens")
            ?.jsonPrimitive?.contentOrNull?.toDoubleOrNull()
        val elapsedSec = ((System.nanoTime() - startNs) / 1e9).coerceAtLeast(0.05)
        val tps = completionTokens?.let { it / elapsedSec }

        updateAssistantMessage(assistantMsgId) {
            it.copy(
                text = reply,
                tokensPerSec = tps,
                contextLabel = "${ctxTokens} ctx"
            )
        }
        _state.update { it.copy(lastTokensPerSec = tps) }
        finishGeneration()
    }

    private fun observePiEvents() {
        piCollectorJob?.cancel()
        piCollectorJob = container.appScope.launch {
            container.piRpcClient.events.collect { event ->
                val msgId = currentAssistantMsgId ?: return@collect
                when (event) {
                    is PiStreamEvent.TextDelta -> updateAssistantMessage(msgId) {
                        it.copy(text = it.text + event.delta)
                    }
                    is PiStreamEvent.ThinkingDelta -> updateAssistantMessage(msgId) {
                        it.copy(thinkingText = it.thinkingText + event.delta)
                    }
                    is PiStreamEvent.ToolStarted, is PiStreamEvent.ToolUpdated, is PiStreamEvent.ToolFinished -> {
                        updateAssistantMessage(msgId) {
                            it.copy(steps = container.piRpcClient.steps.value)
                        }
                    }
                    is PiStreamEvent.AgentSettled -> {
                        updateAssistantMessage(msgId) {
                            it.copy(steps = container.piRpcClient.steps.value)
                        }
                        finishGeneration()
                    }
                    is PiStreamEvent.ProcessError -> {
                        updateAssistantMessage(msgId) {
                            it.copy(text = (it.text + "\n\n⚠ ${event.message}").trim())
                        }
                        finishGeneration()
                    }
                    else -> Unit
                }
            }
        }
    }

    private fun resolveContextWindow(model: InstalledModel?, prefs: JarvisPreferences): Int {
        // Honor user's UNLIMITED typed numeric context window without clamping!
        prefs.customContextTokens?.let { if (it > 0) return it }
        if (model == null) return 4096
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
        if (model.supportsMtp && prefs.qwen4bVariant == Qwen4bVariant.MTP_SPEED) return null
        val p = model.mmprojPath ?: return null
        return File(p).takeIf { it.exists() }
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
