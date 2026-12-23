package io.github.kanhaiyamisra.jarvis.assistant

import io.github.kanhaiyamisra.jarvis.common.contracts.DeviceToolExecutor
import io.github.kanhaiyamisra.jarvis.common.runtime.GlobalLlmMutex
import io.github.kanhaiyamisra.jarvis.common.runtime.LlmOwner
import io.github.kanhaiyamisra.jarvis.engine.LlamaServerBackend
import io.github.kanhaiyamisra.jarvis.engine.ReasoningMode
import io.github.kanhaiyamisra.jarvis.engine.ServerLaunchConfig
import io.github.kanhaiyamisra.jarvis.engine.SpeculativeMode
import io.github.kanhaiyamisra.jarvis.hardware.BackendMode
import io.github.kanhaiyamisra.jarvis.hardware.CpuTopology
import io.github.kanhaiyamisra.jarvis.hardware.KvCacheQuant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Result returned by the injected `DeterministicFastPath` adapter from `:app`.
 * Allows <20ms instant offline execution even when no Assistant GGUF model is installed.
 */
data class FastPathCommand(
    val toolName: String,
    val args: JsonObject = JsonObject(emptyMap()),
    val displayTitle: String = toolName,
    val directReply: String? = null,
    val requiresConfirmation: Boolean = false
)

data class AssistantModelSpec(
    val id: String,
    val displayName: String,
    val ggufFile: File,
    val contextSize: Int = OnDemandAssistantController.DEFAULT_CTX_TOKENS
)

enum class AssistantStatus {
    IDLE,
    LISTENING,
    FAST_PATH,
    LOADING_MODEL,
    THINKING,
    SPEAKING,
    ERROR
}

enum class ActionCardStatus {
    EXECUTED,
    PENDING_CONFIRMATION,
    CANCELLED,
    FAILED
}

enum class ActionIconKind {
    ALARM,
    MESSAGE,
    FLASHLIGHT,
    DEVICE,
    APP,
    MEDIA,
    CALENDAR,
    STATUS
}

data class AssistantActionCard(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val subtitle: String,
    val toolName: String,
    val args: JsonObject = JsonObject(emptyMap()),
    val status: ActionCardStatus,
    val iconKind: ActionIconKind = ActionIconKind.DEVICE
)

data class AssistantUiState(
    val transcript: String = "",
    val partialTranscript: String = "",
    val status: AssistantStatus = AssistantStatus.IDLE,
    val activeModelPill: String = OnDemandAssistantController.IDLE_MODEL_PILL,
    val isLlmLoaded: Boolean = false,
    val residentLlmMb: Int = 0,
    val actionCards: List<AssistantActionCard> = emptyList(),
    val replyText: String = "",
    val coldLoadLatencyMs: Long? = null,
    val errorMessage: String? = null,
    val missingModelHint: String? = null,
    val voiceAmplitude: Float = 0f,
    val languageTag: String = "en-IN",
    val initiatedByVoice: Boolean = false
)

data class LlmToolCall(
    val id: String,
    val name: String,
    val arguments: JsonObject
)

data class LlmChatCompletion(
    val content: String,
    val toolCalls: List<LlmToolCall> = emptyList()
)

interface AssistantEngineDriver {
    val isRunning: Boolean
    suspend fun start(config: ServerLaunchConfig): Result<String>
    suspend fun stop(reason: String = "Idle unload")
}

class LlamaServerAssistantDriver(
    private val backend: LlamaServerBackend
) : AssistantEngineDriver {
    @Volatile
    private var runningFlag = false

    override val isRunning: Boolean
        get() = runningFlag

    override suspend fun start(config: ServerLaunchConfig): Result<String> {
        val result = backend.start(config)
        runningFlag = result.isSuccess
        return result
    }

    override suspend fun stop(reason: String) {
        runningFlag = false
        backend.stop(reason)
    }
}

interface AssistantChatClient {
    suspend fun complete(
        baseUrl: String,
        systemPrompt: String,
        userQuery: String,
        toolsJson: String
    ): Result<LlmChatCompletion>
}

class OkHttpAssistantChatClient(
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()
) : AssistantChatClient {

    private val json = Json { ignoreUnknownKeys = true }
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    override suspend fun complete(
        baseUrl: String,
        systemPrompt: String,
        userQuery: String,
        toolsJson: String
    ): Result<LlmChatCompletion> = withContext(Dispatchers.IO) {
        runCatching {
            val toolsElement = toolsJson.takeIf { it.isNotBlank() }?.let {
                runCatching { json.parseToJsonElement(it).jsonArray }.getOrNull()
            }

            val payload = buildJsonObject {
                put("model", JsonPrimitive("local"))
                put("temperature", JsonPrimitive(0.2))
                put("max_tokens", JsonPrimitive(384))
                put("messages", buildJsonArray {
                    add(buildJsonObject {
                        put("role", JsonPrimitive("system"))
                        put("content", JsonPrimitive(systemPrompt))
                    })
                    add(buildJsonObject {
                        put("role", JsonPrimitive("user"))
                        put("content", JsonPrimitive(userQuery))
                    })
                })
                if (toolsElement != null && toolsElement.isNotEmpty()) {
                    put("tools", toolsElement)
                    put("tool_choice", JsonPrimitive("auto"))
                }
            }

            val req = Request.Builder()
                .url("${baseUrl.trimEnd('/')}/v1/chat/completions")
                .post(payload.toString().toRequestBody(jsonMediaType))
                .build()

            httpClient.newCall(req).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    error("Assistant inference failed (HTTP ${resp.code}): ${body.take(240)}")
                }
                parseCompletion(body)
            }
        }
    }

    internal fun parseCompletion(rawJson: String): LlmChatCompletion {
        val root = json.parseToJsonElement(rawJson).jsonObject
        val firstChoice = root["choices"]?.jsonArray?.firstOrNull()?.jsonObject
            ?: return LlmChatCompletion("")
        val message = firstChoice["message"]?.jsonObject ?: return LlmChatCompletion("")
        val rawContent = message["content"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val content = stripThinkBlocks(rawContent)

        val toolCallsArray: JsonArray? = message["tool_calls"]?.jsonArray
        val toolCalls = toolCallsArray.orEmpty().mapNotNull { elem ->
            val obj = elem.jsonObject
            val fn = obj["function"]?.jsonObject ?: return@mapNotNull null
            val name = fn["name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: UUID.randomUUID().toString()
            val argsRaw = fn["arguments"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val parsedArgs = runCatching {
                if (argsRaw.isBlank()) JsonObject(emptyMap())
                else json.parseToJsonElement(argsRaw).jsonObject
            }.getOrDefault(JsonObject(emptyMap()))
            LlmToolCall(id = id, name = name, arguments = parsedArgs)
        }

        return LlmChatCompletion(content = content, toolCalls = toolCalls)
    }

    private fun stripThinkBlocks(text: String): String =
        text.replace(THINK_BLOCK_REGEX, "").trim()

    companion object {
        private val THINK_BLOCK_REGEX = Regex("(?s)<think>.*?</think>")
    }
}

/**
 * Strictly on-demand Assistant query orchestrator enforcing **0 MB idle LLM residency**.
 *
 * Execution order:
 * 1. Injected `fastPathHandler` (<20 ms deterministic offline execution, zero LLM load).
 * 2. Installed tiny assistant GGUF loaded on `127.0.0.1:18082` (`n_ctx = 2048`, `q4_0`) under
 *    `GlobalLlmMutex.withExclusiveOwner(LlmOwner.ASSISTANT)`.
 * 3. Immediate unload + `GlobalLlmMutex.releaseOwner(LlmOwner.ASSISTANT)` on `dismiss()`,
 *    eviction (e.g., switching to Workspace), or 30 s idle timeout.
 */
class OnDemandAssistantController(
    private val deviceToolExecutor: DeviceToolExecutor?,
    private val fastPathHandler: ((String) -> FastPathCommand?)?,
    private val installedAssistantModelProvider: () -> AssistantModelSpec?,
    private val engineDriver: AssistantEngineDriver,
    private val chatClient: AssistantChatClient = OkHttpAssistantChatClient(),
    private val topologyProvider: () -> CpuTopology = { CpuTopology.detect() },
    private val speakCallback: ((text: String, languageTag: String) -> Unit)? = null,
    private val stopVoiceCallback: (() -> Unit)? = null,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val idleUnloadDelayMs: Long = DEFAULT_IDLE_UNLOAD_MS,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private val _state = MutableStateFlow(AssistantUiState())
    val state: StateFlow<AssistantUiState> = _state.asStateFlow()

    @Volatile
    private var loadedBaseUrl: String? = null

    @Volatile
    private var loadedModelSpec: AssistantModelSpec? = null

    private var idleUnloadJob: Job? = null
    private var activeQueryJob: Job? = null

    init {
        GlobalLlmMutex.registerEvictCallback(LlmOwner.ASSISTANT) { reason ->
            unloadEngineInternal(reason = reason, releaseMutex = false)
        }
    }

    fun onListeningStarted(languageTag: String = _state.value.languageTag) {
        cancelIdleTimer()
        _state.update {
            it.copy(
                status = AssistantStatus.LISTENING,
                partialTranscript = "",
                errorMessage = null,
                missingModelHint = null,
                languageTag = languageTag,
                initiatedByVoice = true
            )
        }
    }

    fun onPartialTranscript(partial: String) {
        _state.update {
            it.copy(
                status = AssistantStatus.LISTENING,
                partialTranscript = partial,
                transcript = if (partial.isNotBlank()) partial else it.transcript
            )
        }
    }

    fun onVoiceAmplitude(amplitude: Float) {
        _state.update { it.copy(voiceAmplitude = amplitude.coerceIn(0f, 1f)) }
    }

    fun onVoiceError(message: String) {
        _state.update {
            it.copy(
                status = if (it.isLlmLoaded) AssistantStatus.IDLE else AssistantStatus.ERROR,
                voiceAmplitude = 0f,
                errorMessage = message
            )
        }
    }

    fun submitQuery(query: String, initiatedByVoice: Boolean = false): Job {
        val clean = query.trim()
        if (clean.isEmpty()) {
            return scope.launch { }
        }
        activeQueryJob?.cancel()
        cancelIdleTimer()

        val job = scope.launch {
            handleQueryInternal(clean, initiatedByVoice)
        }
        activeQueryJob = job
        return job
    }

    fun confirmPendingAction(cardId: String): Job = scope.launch {
        val card = _state.value.actionCards.firstOrNull { it.id == cardId } ?: return@launch
        if (card.status != ActionCardStatus.PENDING_CONFIRMATION) return@launch

        val executor = deviceToolExecutor
        if (executor == null) {
            updateCard(cardId) { it.copy(status = ActionCardStatus.FAILED, subtitle = "Device tools unavailable") }
            return@launch
        }

        val confirmedArgs = buildJsonObject {
            card.args.forEach { (k, v) -> put(k, v) }
            put("confirmed", JsonPrimitive(true))
        }
        val result = runCatching { executor.execute(card.toolName, confirmedArgs) }
            .getOrElse { e ->
                updateCard(cardId) {
                    it.copy(
                        status = ActionCardStatus.FAILED,
                        subtitle = e.message ?: "Action failed"
                    )
                }
                return@launch
            }

        updateCard(cardId) {
            it.copy(
                status = if (result.ok) ActionCardStatus.EXECUTED else ActionCardStatus.FAILED,
                subtitle = result.summary
            )
        }
    }

    fun cancelPendingAction(cardId: String) {
        updateCard(cardId) {
            if (it.status == ActionCardStatus.PENDING_CONFIRMATION) {
                it.copy(status = ActionCardStatus.CANCELLED, subtitle = "Cancelled")
            } else {
                it
            }
        }
    }

    /**
     * Immediately halts listening/generation, unloads any resident tiny LLM, and releases [LlmOwner.ASSISTANT].
     */
    suspend fun dismiss() {
        activeQueryJob?.cancel()
        activeQueryJob = null
        cancelIdleTimer()
        stopVoiceCallback?.invoke()
        unloadEngineInternal(reason = "Assistant overlay dismissed", releaseMutex = true)
        _state.value = AssistantUiState(languageTag = _state.value.languageTag)
    }

    fun clearQueryError() {
        _state.update { it.copy(errorMessage = null) }
    }

    private suspend fun handleQueryInternal(query: String, initiatedByVoice: Boolean) {
        _state.update {
            it.copy(
                transcript = query,
                partialTranscript = "",
                voiceAmplitude = 0f,
                errorMessage = null,
                missingModelHint = null,
                replyText = "",
                initiatedByVoice = initiatedByVoice
            )
        }

        // Step 1: Deterministic fast-path (<20 ms, zero LLM load even if no model downloaded)
        val fastPath = runCatching { fastPathHandler?.invoke(query) }.getOrNull()
        if (fastPath != null) {
            _state.update { it.copy(status = AssistantStatus.FAST_PATH) }
            executeFastPath(fastPath, initiatedByVoice)
            return
        }

        // Step 2: Check whether a Fast Assistant GGUF model is installed
        val modelSpec = installedAssistantModelProvider()
        if (modelSpec == null || !modelSpec.ggufFile.exists()) {
            val hint = "No fast assistant model installed yet. Open Store → Fast Assistant to download Qwen3-0.6B (409 MB) or LFM2.5-350M (229 MB)."
            _state.update {
                it.copy(
                    status = AssistantStatus.IDLE,
                    activeModelPill = IDLE_MODEL_PILL,
                    isLlmLoaded = false,
                    residentLlmMb = 0,
                    replyText = hint,
                    missingModelHint = "Open Store → Fast Assistant"
                )
            }
            if (initiatedByVoice) {
                speakCallback?.invoke("Install a fast assistant model from Store to handle open queries.", _state.value.languageTag)
            }
            return
        }

        // Step 3: Load on-demand inside GlobalLlmMutex (automatically evicting Workspace LLM if running)
        var shouldReleaseAfterFailure = false
        val completionResult = GlobalLlmMutex.withExclusiveOwner(
            owner = LlmOwner.ASSISTANT,
            reason = "Loading on-demand Assistant (${modelSpec.displayName})"
        ) {
            val baseUrl = ensureModelLoadedLocked(modelSpec)
            if (baseUrl == null) {
                shouldReleaseAfterFailure = true
                return@withExclusiveOwner Result.failure<LlmChatCompletion>(
                    IllegalStateException(_state.value.errorMessage ?: "Failed to cold-load ${modelSpec.displayName}")
                )
            }

            _state.update { it.copy(status = AssistantStatus.THINKING) }
            val contextLine = runCatching {
                deviceToolExecutor?.getDeviceContextSnapshot()?.toCompactContextLine()
            }.getOrNull().orEmpty()
            val toolsJson = runCatching {
                deviceToolExecutor?.listToolDefinitionsJson()
            }.getOrNull().orEmpty()

            val systemPrompt = buildSystemPrompt(contextLine)
            chatClient.complete(
                baseUrl = baseUrl,
                systemPrompt = systemPrompt,
                userQuery = query,
                toolsJson = toolsJson
            )
        }

        if (shouldReleaseAfterFailure) {
            // Release strictly OUTSIDE withExclusiveOwner to avoid Mutex re-entrancy deadlock.
            unloadEngineInternal(reason = "Assistant load failure", releaseMutex = true)
            return
        }

        completionResult.onSuccess { completion ->
            val cards = mutableListOf<AssistantActionCard>()
            for (call in completion.toolCalls) {
                cards += executeOrStageToolCall(call.name, call.arguments, forceConfirm = false)
            }

            val finalReply = completion.content.ifBlank {
                when {
                    cards.any { it.status == ActionCardStatus.PENDING_CONFIRMATION } ->
                        "Ready to send — tap Send to confirm."
                    cards.isNotEmpty() -> cards.joinToString(" · ") { "${it.title}: ${it.subtitle}" }
                    else -> "Done."
                }
            }

            _state.update {
                it.copy(
                    status = if (initiatedByVoice) AssistantStatus.SPEAKING else AssistantStatus.IDLE,
                    replyText = finalReply,
                    actionCards = cards
                )
            }

            if (initiatedByVoice) {
                speakCallback?.invoke(finalReply, _state.value.languageTag)
            }
            scheduleIdleUnloadTimer()
        }.onFailure { err ->
            val msg = err.message ?: "Assistant query failed."
            unloadEngineInternal(reason = "Assistant completion error", releaseMutex = true)
            _state.update {
                it.copy(
                    status = AssistantStatus.ERROR,
                    errorMessage = msg,
                    replyText = msg
                )
            }
        }
    }

    private suspend fun executeFastPath(cmd: FastPathCommand, initiatedByVoice: Boolean) {
        val card = if (cmd.requiresConfirmation) {
            AssistantActionCard(
                title = cmd.displayTitle,
                subtitle = cmd.directReply ?: "Tap Send to confirm",
                toolName = cmd.toolName,
                args = cmd.args,
                status = ActionCardStatus.PENDING_CONFIRMATION,
                iconKind = inferIconKind(cmd.toolName)
            )
        } else {
            val exec = deviceToolExecutor?.let { executor ->
                runCatching { executor.execute(cmd.toolName, cmd.args) }.getOrNull()
            }
            if (exec != null) {
                AssistantActionCard(
                    title = cmd.displayTitle,
                    subtitle = exec.summary,
                    toolName = cmd.toolName,
                    args = cmd.args,
                    status = when {
                        exec.requiresConfirmation -> ActionCardStatus.PENDING_CONFIRMATION
                        exec.ok -> ActionCardStatus.EXECUTED
                        else -> ActionCardStatus.FAILED
                    },
                    iconKind = inferIconKind(cmd.toolName)
                )
            } else {
                AssistantActionCard(
                    title = cmd.displayTitle,
                    subtitle = cmd.directReply ?: "Executed offline fast-path",
                    toolName = cmd.toolName,
                    args = cmd.args,
                    status = ActionCardStatus.EXECUTED,
                    iconKind = inferIconKind(cmd.toolName)
                )
            }
        }

        val reply = cmd.directReply ?: card.subtitle
        _state.update {
            it.copy(
                status = if (initiatedByVoice) AssistantStatus.SPEAKING else AssistantStatus.IDLE,
                activeModelPill = if (it.isLlmLoaded) it.activeModelPill else IDLE_MODEL_PILL,
                actionCards = listOf(card),
                replyText = reply
            )
        }
        if (initiatedByVoice) {
            speakCallback?.invoke(reply, _state.value.languageTag)
        }
    }

    private suspend fun ensureModelLoadedLocked(modelSpec: AssistantModelSpec): String? {
        val existingUrl = loadedBaseUrl
        if (existingUrl != null && engineDriver.isRunning && loadedModelSpec?.id == modelSpec.id) {
            return existingUrl
        }

        if (engineDriver.isRunning) {
            engineDriver.stop("Switching assistant model")
            loadedBaseUrl = null
            loadedModelSpec = null
        }

        val shortName = modelSpec.displayName.substringBefore(" (").trim()
        _state.update {
            it.copy(
                status = AssistantStatus.LOADING_MODEL,
                activeModelPill = "$shortName · Loading…",
                errorMessage = null
            )
        }

        val launchConfig = ServerLaunchConfig(
            modelFile = modelSpec.ggufFile,
            host = "127.0.0.1",
            port = ASSISTANT_LOOPBACK_PORT,
            contextSize = modelSpec.contextSize.coerceAtLeast(512),
            kvQuant = KvCacheQuant.Q4_0,
            mmprojFile = null,
            speculativeMode = SpeculativeMode.NONE,
            reasoningMode = ReasoningMode.OFF,
            backendMode = BackendMode.AUTO_CPU,
            parallelSlots = 1,
            cacheRamMiB = 64,
            cacheDiskDir = null,
            topology = topologyProvider()
        )

        val startMs = clockMs()
        val startResult = engineDriver.start(launchConfig)
        val latencyMs = (clockMs() - startMs).coerceAtLeast(0L)

        return startResult.fold(
            onSuccess = { baseUrl ->
                loadedBaseUrl = baseUrl
                loadedModelSpec = modelSpec
                val approxMb = estimateResidentMb(modelSpec.ggufFile.length())
                _state.update {
                    it.copy(
                        isLlmLoaded = true,
                        residentLlmMb = approxMb,
                        activeModelPill = "$shortName · On-Demand",
                        coldLoadLatencyMs = latencyMs
                    )
                }
                baseUrl
            },
            onFailure = { err ->
                loadedBaseUrl = null
                loadedModelSpec = null
                _state.update {
                    it.copy(
                        status = AssistantStatus.ERROR,
                        isLlmLoaded = false,
                        residentLlmMb = 0,
                        activeModelPill = IDLE_MODEL_PILL,
                        errorMessage = err.message ?: "Failed to load ${modelSpec.displayName}"
                    )
                }
                null
            }
        )
    }

    private suspend fun executeOrStageToolCall(
        toolName: String,
        args: JsonObject,
        forceConfirm: Boolean
    ): AssistantActionCard {
        val icon = inferIconKind(toolName)
        val displayTitle = formatToolTitle(toolName, args)
        val needsConfirm = forceConfirm || isMessagingTool(toolName)
        if (needsConfirm) {
            return AssistantActionCard(
                title = displayTitle,
                subtitle = formatConfirmationSubtitle(args),
                toolName = toolName,
                args = args,
                status = ActionCardStatus.PENDING_CONFIRMATION,
                iconKind = icon
            )
        }

        val executor = deviceToolExecutor ?: return AssistantActionCard(
            title = displayTitle,
            subtitle = "Device tool executor unavailable",
            toolName = toolName,
            args = args,
            status = ActionCardStatus.FAILED,
            iconKind = icon
        )

        val result = runCatching { executor.execute(toolName, args) }.getOrNull()
        return if (result == null) {
            AssistantActionCard(
                title = displayTitle,
                subtitle = "Tool execution failed",
                toolName = toolName,
                args = args,
                status = ActionCardStatus.FAILED,
                iconKind = icon
            )
        } else {
            AssistantActionCard(
                title = displayTitle,
                subtitle = result.summary,
                toolName = toolName,
                args = args,
                status = when {
                    result.requiresConfirmation -> ActionCardStatus.PENDING_CONFIRMATION
                    result.ok -> ActionCardStatus.EXECUTED
                    else -> ActionCardStatus.FAILED
                },
                iconKind = icon
            )
        }
    }

    private fun scheduleIdleUnloadTimer() {
        cancelIdleTimer()
        if (idleUnloadDelayMs <= 0L) return
        idleUnloadJob = scope.launch {
            delay(idleUnloadDelayMs)
            unloadEngineInternal(reason = "30s assistant idle timeout", releaseMutex = true)
        }
    }

    private fun cancelIdleTimer() {
        idleUnloadJob?.cancel()
        idleUnloadJob = null
    }

    private suspend fun unloadEngineInternal(reason: String, releaseMutex: Boolean) {
        cancelIdleTimer()
        val wasRunning = engineDriver.isRunning || loadedBaseUrl != null
        loadedBaseUrl = null
        loadedModelSpec = null
        if (wasRunning) {
            engineDriver.stop(reason)
        }
        if (releaseMutex) {
            GlobalLlmMutex.releaseOwner(LlmOwner.ASSISTANT)
        }
        _state.update {
            it.copy(
                isLlmLoaded = false,
                residentLlmMb = 0,
                activeModelPill = IDLE_MODEL_PILL,
                status = if (it.status == AssistantStatus.LOADING_MODEL || it.status == AssistantStatus.THINKING) {
                    AssistantStatus.IDLE
                } else {
                    it.status
                }
            )
        }
    }

    private fun updateCard(cardId: String, transform: (AssistantActionCard) -> AssistantActionCard) {
        _state.update { current ->
            current.copy(
                actionCards = current.actionCards.map { card ->
                    if (card.id == cardId) transform(card) else card
                }
            )
        }
    }

    private fun buildSystemPrompt(compactContextLine: String): String = buildString {
        appendLine("You are Jarvis, a concise offline mobile assistant on Android (Created by Kanhaiya Mishra).")
        appendLine("Reply briefly for a compact bottom overlay. Prefer calling device tools for alarms, flashlight, apps, messages, or status.")
        appendLine("Never invent date, time, battery, temperature, or storage values.")
        if (compactContextLine.isNotBlank()) {
            appendLine(compactContextLine)
        }
    }

    private fun estimateResidentMb(fileSizeBytes: Long): Int {
        if (fileSizeBytes <= 0L) return 320
        return ((fileSizeBytes / (1024L * 1024L)).toInt() + 96).coerceAtLeast(128)
    }

    private fun isMessagingTool(toolName: String): Boolean {
        val lower = toolName.lowercase()
        return lower.contains("whatsapp") || lower.contains("telegram") || lower.contains("sms") || lower.contains("message")
    }

    private fun inferIconKind(toolName: String): ActionIconKind {
        val lower = toolName.lowercase()
        return when {
            lower.contains("alarm") || lower.contains("timer") -> ActionIconKind.ALARM
            isMessagingTool(lower) -> ActionIconKind.MESSAGE
            lower.contains("flash") || lower.contains("torch") -> ActionIconKind.FLASHLIGHT
            lower.contains("status") || lower.contains("battery") -> ActionIconKind.STATUS
            lower.contains("calendar") || lower.contains("event") -> ActionIconKind.CALENDAR
            lower.contains("media") || lower.contains("music") || lower.contains("volume") -> ActionIconKind.MEDIA
            lower.contains("open_app") || lower.contains("launch") -> ActionIconKind.APP
            else -> ActionIconKind.DEVICE
        }
    }

    private fun formatToolTitle(toolName: String, args: JsonObject): String {
        val recipient = args["recipient"]?.jsonPrimitive?.contentOrNull
            ?: args["contact"]?.jsonPrimitive?.contentOrNull
        return when {
            toolName.contains("alarm", ignoreCase = true) -> {
                val time = args["time"]?.jsonPrimitive?.contentOrNull
                    ?: listOfNotNull(
                        args["hour"]?.jsonPrimitive?.contentOrNull,
                        args["minute"]?.jsonPrimitive?.contentOrNull?.padStart(2, '0')
                    ).takeIf { it.size == 2 }?.joinToString(":")
                if (time != null) "Alarm $time" else "Set Alarm"
            }
            isMessagingTool(toolName) && !recipient.isNullOrBlank() -> "Message to $recipient"
            else -> toolName.split('_').joinToString(" ") { part ->
                part.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
            }
        }
    }

    private fun formatConfirmationSubtitle(args: JsonObject): String {
        val message = args["message"]?.jsonPrimitive?.contentOrNull
            ?: args["text"]?.jsonPrimitive?.contentOrNull
            ?: args["body"]?.jsonPrimitive?.contentOrNull
        return if (!message.isNullOrBlank()) message else "Tap Send to confirm"
    }

    companion object {
        const val ASSISTANT_LOOPBACK_PORT = 18082
        const val DEFAULT_CTX_TOKENS = 2048
        const val DEFAULT_IDLE_UNLOAD_MS = 30_000L
        const val IDLE_MODEL_PILL = "Fast-Path · 0 MB LLM"
    }
}
