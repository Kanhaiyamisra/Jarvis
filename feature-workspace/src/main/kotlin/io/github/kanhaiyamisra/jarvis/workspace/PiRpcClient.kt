package io.github.kanhaiyamisra.jarvis.workspace

import io.github.kanhaiyamisra.jarvis.common.model.CloudProviderType
import io.github.kanhaiyamisra.jarvis.common.model.JarvisPreferences
import io.github.kanhaiyamisra.jarvis.common.runtime.ApprovalBus
import io.github.kanhaiyamisra.jarvis.common.runtime.ApprovalDecision
import io.github.kanhaiyamisra.jarvis.common.runtime.PendingApproval
import io.github.kanhaiyamisra.jarvis.runtime.RuntimeManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.BufferedOutputStream
import java.io.File
import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

data class PiClientConfig(
    val bundlePaths: PiBundlePaths,
    val workingDir: File,
    val agentDir: File,
    val preferences: JarvisPreferences,
    val modelTarget: PiModelTarget,
    val deviceBridgeUrl: String = "",
    val deviceBridgeToken: String = "",
    val cloudApiKey: String = "",
    val sessionDir: File? = null,
    val continueSession: Boolean = false,
    val customExtensions: List<File> = emptyList()
)

/**
 * Long-lived RPC client hosting unmodified `@earendil-works/pi-coding-agent` v1.11.0
 * on Android's bundled `libnode.so` with strict LF-only UTF-8 byte-stream framing.
 */
class PiRpcClient(
    private val runtimeManager: RuntimeManager,
    private val onExtensionDialog: (suspend (PiRpcRecord.ExtensionUiRequest) -> JsonObject?)? = null
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val writeMutex = Mutex()
    private val lifecycleMutex = Mutex()
    private val reqSeq = AtomicLong(1L)
    private val pendingResponses = ConcurrentHashMap<String, CompletableDeferred<PiRpcRecord.Response>>()
    private val activeStepsMap = ConcurrentHashMap<String, WorkspaceStep>()

    @Volatile
    private var process: Process? = null

    @Volatile
    private var stdinStream: BufferedOutputStream? = null

    @Volatile
    private var lastStderrSnippet: String = ""

    @Volatile
    private var lastConfig: PiClientConfig? = null

    private val _connectionState = MutableStateFlow(PiConnectionState.STOPPED)
    val connectionState: StateFlow<PiConnectionState> = _connectionState.asStateFlow()

    private val _events = MutableSharedFlow<PiStreamEvent>(extraBufferCapacity = 256)
    val events: SharedFlow<PiStreamEvent> = _events.asSharedFlow()

    private val _streamingText = MutableStateFlow("")
    val streamingText: StateFlow<String> = _streamingText.asStateFlow()

    private val _streamingThinking = MutableStateFlow("")
    val streamingThinking: StateFlow<String> = _streamingThinking.asStateFlow()

    private val _steps = MutableStateFlow<List<WorkspaceStep>>(emptyList())
    val steps: StateFlow<List<WorkspaceStep>> = _steps.asStateFlow()

    private val _isCompacting = MutableStateFlow(false)
    val isCompacting: StateFlow<Boolean> = _isCompacting.asStateFlow()

    private val _sessionName = MutableStateFlow("")
    val sessionName: StateFlow<String> = _sessionName.asStateFlow()

    private val _slashCommands = MutableStateFlow<List<PiSlashCommandInfo>>(BUILTIN_SLASH_COMMANDS)
    val slashCommands: StateFlow<List<PiSlashCommandInfo>> = _slashCommands.asStateFlow()

    val isAlive: Boolean
        get() = process?.isAlive == true

    /**
     * Launches Pi RPC mode under `libnode.so --max-old-space-size=256`.
     */
    suspend fun start(config: PiClientConfig): Result<Unit> = lifecycleMutex.withLock {
        withContext(Dispatchers.IO) {
            runCatching {
                stopInternal()
                _connectionState.value = PiConnectionState.STARTING
                lastStderrSnippet = ""

                runtimeManager.installShims()
                config.workingDir.mkdirs()
                config.agentDir.mkdirs()

                val nodeBinary = File(runtimeManager.nativeLibraryDir, "libnode.so")
                if (!nodeBinary.exists() || !nodeBinary.canExecute()) {
                    throw IllegalStateException("Bundled libnode.so is missing or not executable")
                }
                if (!config.bundlePaths.piCliJs.exists()) {
                    throw IllegalStateException("Pi cli.js not extracted: ${config.bundlePaths.piCliJs.absolutePath}")
                }

                val cmd = buildList {
                    add(nodeBinary.absolutePath)
                    add("--max-old-space-size=256")
                    add(config.bundlePaths.piCliJs.absolutePath)
                    add("--mode")
                    add("rpc")
                    if (config.sessionDir != null) {
                        config.sessionDir.mkdirs()
                        add("--session-dir")
                        add(config.sessionDir.absolutePath)
                        if (config.continueSession) {
                            add("--continue")
                        }
                    } else {
                        add("--no-session")
                    }
                    if (config.bundlePaths.webExtensionEntry.exists()) {
                        add("-e")
                        add(config.bundlePaths.webExtensionEntry.absolutePath)
                    }
                    if (config.bundlePaths.deviceToolsExtensionEntry.exists()) {
                        add("-e")
                        add(config.bundlePaths.deviceToolsExtensionEntry.absolutePath)
                    }
                    for (ext in config.customExtensions) {
                        if (ext.exists()) {
                            add("-e")
                            add(ext.absolutePath)
                        }
                    }
                    if (config.modelTarget.providerId.isNotBlank()) {
                        add("--provider")
                        add(config.modelTarget.providerId)
                    }
                    if (config.modelTarget.modelId.isNotBlank()) {
                        add("--model")
                        add(config.modelTarget.modelId)
                    }
                }
                lastConfig = config

                val env = buildProcessEnvironment(runtimeManager, config)
                val pb = ProcessBuilder(cmd)
                    .directory(config.workingDir)
                    .redirectErrorStream(false)
                pb.environment().clear()
                pb.environment().putAll(env)

                val proc = pb.start()
                process = proc
                stdinStream = BufferedOutputStream(proc.outputStream, 8192)
                _connectionState.value = PiConnectionState.READY

                // Continuous stderr drainer so pipe never stalls; never parsed as JSONL.
                val stderrThread = Thread({
                    runCatching {
                        proc.errorStream.bufferedReader(StandardCharsets.UTF_8).useLines { lines ->
                            val tail = ArrayDeque<String>()
                            for (line in lines) {
                                tail.addLast(line)
                                if (tail.size > 20) tail.removeFirst()
                                lastStderrSnippet = tail.joinToString("\n").take(1000)
                            }
                        }
                    }
                }, "jarvis-pi-stderr")
                stderrThread.isDaemon = true
                stderrThread.start()

                // Strict LF-only raw byte-stream stdout reader (preserves U+2028/U+2029 inside JSON).
                val stdoutThread = Thread({
                    try {
                        LfOnlyJsonlSplitter.readStream(proc.inputStream) { rawLine ->
                            handleProtocolLine(rawLine)
                        }
                    } catch (e: Exception) {
                        if (process === proc) {
                            _events.tryEmit(
                                PiStreamEvent.ProcessError(
                                    "Pi stdout read error: ${e.message ?: e.javaClass.simpleName}"
                                )
                            )
                        }
                    } finally {
                        val exitCode = runCatching { proc.waitFor() }.getOrDefault(-1)
                        failAllPending("Pi process exited (code=$exitCode)")
                        if (process === proc) {
                            process = null
                            stdinStream = null
                            if (_connectionState.value != PiConnectionState.STOPPED) {
                                _connectionState.value = if (exitCode == 0) {
                                    PiConnectionState.STOPPED
                                } else {
                                    PiConnectionState.ERROR
                                }
                                if (exitCode != 0) {
                                    val detail = lastStderrSnippet.ifBlank { "Exit code $exitCode" }
                                    _events.tryEmit(PiStreamEvent.ProcessError("Pi stopped: $detail"))
                                }
                            }
                        }
                    }
                }, "jarvis-pi-stdout")
                stdoutThread.isDaemon = true
                stdoutThread.start()
            }.onFailure { err ->
                _connectionState.value = PiConnectionState.ERROR
                _events.tryEmit(PiStreamEvent.ProcessError(err.message ?: err.javaClass.simpleName))
            }
        }
    }

    suspend fun prompt(
        message: String,
        images: List<PiPromptImage> = emptyList(),
        streamingBehavior: String? = null,
        timeoutMs: Long = 30_000L
    ): Result<PiRpcRecord.Response> = runCatching {
        _streamingText.value = ""
        _streamingThinking.value = ""
        _connectionState.value = PiConnectionState.RUNNING
        val payload = buildJsonObject {
            put("type", "prompt")
            put("message", message)
            if (!streamingBehavior.isNullOrBlank()) {
                put("streamingBehavior", streamingBehavior)
            }
            if (images.isNotEmpty()) {
                put("images", buildJsonArray {
                    for (img in images) {
                        add(buildJsonObject {
                            put("type", "image")
                            put("data", img.base64Data)
                            put("mimeType", img.mimeType)
                        })
                    }
                })
            }
        }
        sendCommand(payload, timeoutMs)
    }

    suspend fun steer(message: String, timeoutMs: Long = 15_000L): Result<PiRpcRecord.Response> =
        runCatching {
            sendCommand(
                buildJsonObject {
                    put("type", "steer")
                    put("message", message)
                },
                timeoutMs
            )
        }

    suspend fun followUp(message: String, timeoutMs: Long = 15_000L): Result<PiRpcRecord.Response> =
        runCatching {
            sendCommand(
                buildJsonObject {
                    put("type", "follow_up")
                    put("message", message)
                },
                timeoutMs
            )
        }

    suspend fun abort(timeoutMs: Long = 15_000L): Result<PiRpcRecord.Response> = runCatching {
        sendCommand(buildJsonObject { put("type", "abort") }, timeoutMs)
    }

    suspend fun setThinkingLevel(level: String, timeoutMs: Long = 10_000L): Result<PiRpcRecord.Response> =
        runCatching {
            sendCommand(
                buildJsonObject {
                    put("type", "set_thinking_level")
                    put("level", level)
                },
                timeoutMs
            )
        }

    suspend fun setModel(
        providerId: String,
        modelId: String,
        timeoutMs: Long = 15_000L
    ): Result<PiRpcRecord.Response> = runCatching {
        sendCommand(
            buildJsonObject {
                put("type", "set_model")
                put("provider", providerId)
                put("modelId", modelId)
            },
            timeoutMs
        )
    }

    suspend fun newSession(timeoutMs: Long = 15_000L): Result<PiRpcRecord.Response> = runCatching {
        _streamingText.value = ""
        _streamingThinking.value = ""
        clearSteps()
        sendCommand(buildJsonObject { put("type", "new_session") }, timeoutMs)
    }

    suspend fun getState(timeoutMs: Long = 10_000L): Result<PiRpcRecord.Response> = runCatching {
        sendCommand(buildJsonObject { put("type", "get_state") }, timeoutMs)
    }

    suspend fun compact(customInstructions: String? = null, timeoutMs: Long = 60_000L): Result<PiRpcRecord.Response> = runCatching {
        _isCompacting.value = true
        try {
            sendCommand(
                buildJsonObject {
                    put("type", "compact")
                    if (!customInstructions.isNullOrBlank()) {
                        put("customInstructions", customInstructions.trim())
                    }
                },
                timeoutMs
            )
        } finally {
            _isCompacting.value = false
        }
    }

    suspend fun getTree(timeoutMs: Long = 15_000L): Result<PiRpcRecord.Response> = runCatching {
        sendCommand(buildJsonObject { put("type", "get_tree") }, timeoutMs)
    }

    suspend fun fork(entryId: String, timeoutMs: Long = 15_000L): Result<PiRpcRecord.Response> = runCatching {
        sendCommand(
            buildJsonObject {
                put("type", "fork")
                put("entryId", entryId)
            },
            timeoutMs
        )
    }

    suspend fun getSessionStats(timeoutMs: Long = 10_000L): Result<PiRpcRecord.Response> = runCatching {
        sendCommand(buildJsonObject { put("type", "get_session_stats") }, timeoutMs)
    }

    suspend fun setSessionName(name: String, timeoutMs: Long = 10_000L): Result<PiRpcRecord.Response> = runCatching {
        val resp = sendCommand(
            buildJsonObject {
                put("type", "set_session_name")
                put("name", name.trim())
            },
            timeoutMs
        )
        if (resp.success) _sessionName.value = name.trim()
        resp
    }

    suspend fun switchSession(sessionPath: String, timeoutMs: Long = 15_000L): Result<PiRpcRecord.Response> = runCatching {
        clearSteps()
        sendCommand(
            buildJsonObject {
                put("type", "switch_session")
                put("sessionPath", sessionPath)
            },
            timeoutMs
        )
    }

    suspend fun exportHtml(outputPath: String? = null, timeoutMs: Long = 20_000L): Result<PiRpcRecord.Response> = runCatching {
        sendCommand(
            buildJsonObject {
                put("type", "export_html")
                if (!outputPath.isNullOrBlank()) put("outputPath", outputPath)
            },
            timeoutMs
        )
    }

    suspend fun getCommands(timeoutMs: Long = 10_000L): Result<List<PiSlashCommandInfo>> = runCatching {
        val resp = sendCommand(buildJsonObject { put("type", "get_commands") }, timeoutMs)
        val merged = BUILTIN_SLASH_COMMANDS.toMutableList()
        val arr = resp.data?.let {
            runCatching { (it as? JsonObject)?.get("commands") as? kotlinx.serialization.json.JsonArray }.getOrNull()
        }
        arr?.forEach { el ->
            val o = runCatching { el as? JsonObject }.getOrNull() ?: return@forEach
            val n = o["name"]?.jsonPrimitive?.contentOrNull ?: return@forEach
            val d = o["description"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val src = o["source"]?.jsonPrimitive?.contentOrNull ?: "extension"
            if (merged.none { it.name == n }) {
                merged += PiSlashCommandInfo(n, d.ifBlank { "$src command" }, src)
            }
        }
        _slashCommands.value = merged
        merged
    }

    suspend fun clearQueue(timeoutMs: Long = 10_000L): Result<PiRpcRecord.Response> = runCatching {
        sendCommand(buildJsonObject { put("type", "clear_queue") }, timeoutMs)
    }

    suspend fun bash(command: String, excludeFromContext: Boolean = false, timeoutMs: Long = 60_000L): Result<PiRpcRecord.Response> = runCatching {
        sendCommand(
            buildJsonObject {
                put("type", "bash")
                put("command", command)
                put("excludeFromContext", excludeFromContext)
            },
            timeoutMs
        )
    }

    suspend fun abortBash(timeoutMs: Long = 10_000L): Result<PiRpcRecord.Response> = runCatching {
        sendCommand(buildJsonObject { put("type", "abort_bash") }, timeoutMs)
    }

    suspend fun reloadWithCurrentConfig(updatedExtensions: List<File>? = null): Result<Unit> {
        val cfg = lastConfig ?: return Result.failure(IllegalStateException("Pi is not configured yet"))
        val next = cfg.copy(
            continueSession = cfg.sessionDir != null,
            customExtensions = updatedExtensions ?: cfg.customExtensions
        )
        return start(next)
    }

    fun clearSteps() {
        activeStepsMap.clear()
        _steps.value = emptyList()
    }

    suspend fun stop() = lifecycleMutex.withLock {
        withContext(Dispatchers.IO) {
            stopInternal()
        }
    }

    fun dispose() {
        stopInternal()
        scope.cancel()
    }

    private fun stopInternal() {
        val proc = process ?: run {
            _connectionState.value = PiConnectionState.STOPPED
            return
        }
        process = null
        _connectionState.value = PiConnectionState.STOPPED

        runCatching { stdinStream?.close() }
        stdinStream = null

        val exitedCleanly = runCatching {
            proc.waitFor(2, TimeUnit.SECONDS)
        }.getOrDefault(false)
        if (!exitedCleanly) {
            runCatching { proc.destroy() }
            val terminated = runCatching { proc.waitFor(1, TimeUnit.SECONDS) }.getOrDefault(false)
            if (!terminated) {
                runCatching { proc.destroyForcibly() }
            }
        }
        failAllPending("Pi client stopped")
    }

    private suspend fun sendCommand(base: JsonObject, timeoutMs: Long): PiRpcRecord.Response {
        val id = "jarvis-${reqSeq.getAndIncrement()}"
        val withId = buildJsonObject {
            put("id", id)
            for ((k, v) in base) {
                if (k != "id") put(k, v)
            }
        }
        val deferred = CompletableDeferred<PiRpcRecord.Response>()
        pendingResponses[id] = deferred
        try {
            writeRecord(withId)
            return withTimeout(timeoutMs) { deferred.await() }
        } finally {
            pendingResponses.remove(id)
        }
    }

    private suspend fun writeRecord(obj: JsonObject) = writeMutex.withLock {
        val out = stdinStream ?: throw IllegalStateException("Pi RPC process is not running")
        val bytes = (json.encodeToString(JsonObject.serializer(), obj) + "\n")
            .toByteArray(StandardCharsets.UTF_8)
        withContext(Dispatchers.IO) {
            out.write(bytes)
            out.flush()
        }
    }

    private fun handleProtocolLine(rawLine: String) {
        val record = runCatching { PiRpcParser.parse(rawLine) }.getOrElse { err ->
            _events.tryEmit(PiStreamEvent.ProcessError("Malformed RPC JSONL: ${err.message}"))
            return
        }

        when (record) {
            is PiRpcRecord.Response -> {
                record.id?.let { id ->
                    pendingResponses.remove(id)?.complete(record)
                }
            }
            is PiRpcRecord.AgentStart -> {
                _connectionState.value = PiConnectionState.RUNNING
                _events.tryEmit(PiStreamEvent.AgentStart)
            }
            is PiRpcRecord.MessageUpdate -> {
                when (record.eventType) {
                    "text_delta" -> {
                        _streamingText.value += record.delta
                        _events.tryEmit(PiStreamEvent.TextDelta(record.contentIndex, record.delta))
                    }
                    "text_end" -> {
                        if (record.content.isNotEmpty()) _streamingText.value = record.content
                        _events.tryEmit(PiStreamEvent.TextEnd(record.contentIndex, record.content))
                    }
                    "thinking_delta" -> {
                        _streamingThinking.value += record.delta
                        _events.tryEmit(PiStreamEvent.ThinkingDelta(record.contentIndex, record.delta))
                    }
                    "thinking_end" -> {
                        if (record.content.isNotEmpty()) _streamingThinking.value = record.content
                        _events.tryEmit(PiStreamEvent.ThinkingEnd(record.contentIndex, record.content))
                    }
                }
            }
            is PiRpcRecord.ToolExecutionStart -> {
                val argsSummary = summarizeArgs(record.args)
                val synthesizedDiff = synthesizeEditDiff(record.toolName, record.args)
                val step = WorkspaceStep(
                    id = record.toolCallId,
                    toolName = record.toolName,
                    title = formatStepTitle(record.toolName, record.args, isError = false),
                    argsSummary = argsSummary,
                    status = WorkspaceStepStatus.RUNNING,
                    diffText = synthesizedDiff,
                    startedAtMs = System.currentTimeMillis()
                )
                upsertStep(step)
                _events.tryEmit(PiStreamEvent.ToolStarted(step))
            }
            is PiRpcRecord.ToolExecutionUpdate -> {
                val existing = activeStepsMap[record.toolCallId]
                val updated = (existing ?: WorkspaceStep(
                    id = record.toolCallId,
                    toolName = record.toolName,
                    title = formatStepTitle(record.toolName, record.args, isError = false),
                    argsSummary = summarizeArgs(record.args),
                    startedAtMs = System.currentTimeMillis()
                )).copy(
                    detailText = record.partialText.take(2000)
                )
                upsertStep(updated)
                _events.tryEmit(PiStreamEvent.ToolUpdated(updated))
            }
            is PiRpcRecord.ToolExecutionEnd -> {
                val existing = activeStepsMap[record.toolCallId]
                val elapsed = record.durationMs ?: existing?.startedAtMs?.takeIf { it > 0L }?.let {
                    (System.currentTimeMillis() - it).coerceAtLeast(0L)
                }
                val finalStep = (existing ?: WorkspaceStep(
                    id = record.toolCallId,
                    toolName = record.toolName,
                    title = formatStepTitle(record.toolName, JsonObject(emptyMap()), record.isError),
                    argsSummary = ""
                )).copy(
                    status = if (record.isError) WorkspaceStepStatus.ERROR else WorkspaceStepStatus.SUCCEEDED,
                    durationMs = elapsed,
                    detailText = record.resultText.take(4000),
                    diffText = record.diffText ?: existing?.diffText,
                    isError = record.isError
                )
                upsertStep(finalStep)
                _events.tryEmit(PiStreamEvent.ToolFinished(finalStep))
            }
            is PiRpcRecord.ThinkingLevelChanged -> {
                _events.tryEmit(PiStreamEvent.ThinkingLevelChanged(record.level))
            }
            is PiRpcRecord.ExtensionUiRequest -> {
                handleExtensionUiRequest(record)
            }
            is PiRpcRecord.ExtensionError -> {
                _events.tryEmit(
                    PiStreamEvent.ExtensionError(record.extensionPath, record.eventName, record.error)
                )
            }
            is PiRpcRecord.CompactionEvent -> {
                _isCompacting.value = record.running
                _events.tryEmit(PiStreamEvent.CompactionEvent(record.running, record.summary))
            }
            is PiRpcRecord.AgentEnd -> {
                _events.tryEmit(PiStreamEvent.AgentEnd(record.willRetry))
            }
            is PiRpcRecord.AgentSettled -> {
                _connectionState.value = PiConnectionState.READY
                _events.tryEmit(PiStreamEvent.AgentSettled(record.aborted))
            }
            is PiRpcRecord.Unknown -> Unit
        }
    }

    private fun handleExtensionUiRequest(req: PiRpcRecord.ExtensionUiRequest) {
        when (req.method) {
            "notify" -> {
                _events.tryEmit(
                    PiStreamEvent.Notification(
                        message = req.message.orEmpty(),
                        notifyType = req.notifyType ?: "info"
                    )
                )
            }
            "setStatus" -> {
                _events.tryEmit(
                    PiStreamEvent.StatusUpdate(
                        key = req.statusKey.orEmpty(),
                        text = req.statusText
                    )
                )
            }
            "confirm", "select", "input", "editor" -> {
                scope.launch {
                    val customReply = onExtensionDialog?.invoke(req)
                    val responseObj = customReply ?: defaultUiDialogResponse(req)
                    runCatching { writeRecord(responseObj) }
                }
            }
            else -> Unit // setWidget, setTitle, set_editor_text are fire-and-forget
        }
    }

    private suspend fun defaultUiDialogResponse(req: PiRpcRecord.ExtensionUiRequest): JsonObject {
        if (req.method == "confirm") {
            val decision = ApprovalBus.requestApproval(
                PendingApproval(
                    title = req.title ?: "Confirm Pi Action",
                    detail = req.message ?: "Pi requested confirmation.",
                    scopeKey = "pi-ext:${req.title.orEmpty().take(40)}",
                    primaryActionLabel = "Allow once",
                    isDeviceAction = false
                )
            )
            return if (decision == ApprovalDecision.DENY) {
                buildJsonObject {
                    put("type", "extension_ui_response")
                    put("id", req.id)
                    put("confirmed", false)
                }
            } else {
                buildJsonObject {
                    put("type", "extension_ui_response")
                    put("id", req.id)
                    put("confirmed", true)
                }
            }
        }
        return buildJsonObject {
            put("type", "extension_ui_response")
            put("id", req.id)
            put("cancelled", true)
        }
    }

    private fun upsertStep(step: WorkspaceStep) {
        activeStepsMap[step.id] = step
        val current = _steps.value.toMutableList()
        val idx = current.indexOfFirst { it.id == step.id }
        if (idx >= 0) current[idx] = step else current.add(step)
        _steps.value = current
    }

    private fun failAllPending(reason: String) {
        val errorResp = PiRpcRecord.Response(
            id = null,
            command = "disconnect",
            success = false,
            data = null,
            error = reason
        )
        for ((id, deferred) in pendingResponses) {
            pendingResponses.remove(id)
            deferred.complete(errorResp.copy(id = id))
        }
    }

    companion object {
        val BUILTIN_SLASH_COMMANDS: List<PiSlashCommandInfo> = listOf(
            PiSlashCommandInfo("tree", "Open visual Session Branch Tree & jump to any node", "builtin"),
            PiSlashCommandInfo("fork", "Fork session from a prior message", "builtin"),
            PiSlashCommandInfo("compact", "Compact session context to free tokens", "builtin"),
            PiSlashCommandInfo("resume", "List and resume past JSONL Pi sessions", "builtin"),
            PiSlashCommandInfo("sessions", "Browse, rename, or switch project sessions", "builtin"),
            PiSlashCommandInfo("name", "Rename the active Pi session", "builtin"),
            PiSlashCommandInfo("new", "Start a fresh Pi session", "builtin"),
            PiSlashCommandInfo("model", "Switch active local or cloud model/provider", "builtin"),
            PiSlashCommandInfo("thinking", "Set thinking level (off/minimal/low/medium/high)", "builtin"),
            PiSlashCommandInfo("reload", "Hot-reload extensions, skills, prompts & AGENTS.md", "builtin"),
            PiSlashCommandInfo("export", "Export current Pi session to shareable HTML", "builtin")
        )

        fun buildProcessEnvironment(
            runtimeManager: RuntimeManager,
            config: PiClientConfig
        ): Map<String, String> {
            val env = LinkedHashMap<String, String>(runtimeManager.environment())
            env["PI_CODING_AGENT_DIR"] = config.agentDir.absolutePath
            env["PI_OFFLINE"] = "1"
            env["PI_SKIP_VERSION_CHECK"] = "1"
            env["NODE_PATH"] = config.bundlePaths.nodeModulesDir.absolutePath
            env["JARVIS_WEB_SEARCH_ENABLED"] = if (config.preferences.webSearchEnabled) "1" else "0"
            env["JARVIS_OFFLINE_ONLY"] = if (config.preferences.offlineOnlyMode) "1" else "0"
            if (config.preferences.customSearxngUrl.isNotBlank()) {
                env["JARVIS_CUSTOM_SEARXNG_URL"] = config.preferences.customSearxngUrl.trim()
            }
            if (config.deviceBridgeUrl.isNotBlank()) {
                env["JARVIS_DEVICE_BRIDGE_URL"] = config.deviceBridgeUrl.trim()
            }
            if (config.deviceBridgeToken.isNotBlank()) {
                env["JARVIS_DEVICE_BRIDGE_TOKEN"] = config.deviceBridgeToken.trim()
            }
            val apiKeyEnvVar = config.modelTarget.apiKeyEnvVar
            if (!apiKeyEnvVar.isNullOrBlank() &&
                config.modelTarget.providerType != CloudProviderType.LOCAL &&
                config.cloudApiKey.isNotBlank()
            ) {
                env[apiKeyEnvVar] = config.cloudApiKey
            }
            return env
        }

        fun formatStepTitle(toolName: String, args: JsonObject, isError: Boolean): String {
            val path = args.stringArg("path") ?: args.stringArg("filePath")
            val query = args.stringArg("query")
            val url = args.stringArg("url")
            val command = args.stringArg("command")

            val base = when (toolName.lowercase()) {
                "read" -> "Read ${path ?: "file"}"
                "write" -> "Wrote ${path ?: "file"}"
                "edit" -> {
                    val oldText = args.stringArg("oldText")
                    val newText = args.stringArg("newText")
                    if (oldText != null || newText != null) {
                        val deltaLines = maxOf(
                            oldText?.lines()?.size ?: 0,
                            newText?.lines()?.size ?: 0
                        )
                        "Edited $deltaLines lines${path?.let { " in $it" } ?: ""}"
                    } else {
                        "Edited ${path ?: "file"}"
                    }
                }
                "bash" -> "Ran ${command?.lineSequence()?.firstOrNull()?.take(36) ?: "command"}"
                "web_search" -> "Searched ${query?.take(36) ?: "the web"}"
                "web_fetch" -> {
                    val host = url?.let { runCatching { URI(it).host }.getOrNull() }
                    "Fetched ${host ?: url?.take(32) ?: "page"}"
                }
                "get_device_status" -> "Checked device status"
                "get_weather" -> "Checked weather"
                else -> toolName.replace('_', ' ').replaceFirstChar { it.uppercaseChar() }
            }
            return if (isError) "$base (failed)" else base
        }

        private fun JsonObject.stringArg(key: String): String? =
            runCatching { this[key]?.jsonPrimitive?.contentOrNull }.getOrNull()

        private fun summarizeArgs(args: JsonObject): String {
            if (args.isEmpty()) return ""
            return args.entries.take(3).joinToString(", ") { (k, v) ->
                val raw = runCatching { v.jsonPrimitive.contentOrNull }.getOrNull() ?: v.toString()
                "$k=${raw.replace('\n', ' ').take(40)}"
            }
        }

        private fun synthesizeEditDiff(toolName: String, args: JsonObject): String? {
            if (!toolName.equals("edit", ignoreCase = true)) return null
            val oldText = args.stringArg("oldText") ?: return null
            val newText = args.stringArg("newText") ?: return null
            val path = args.stringArg("path") ?: "file"
            val diff = ProjectManager.computeUnifiedDiff(oldText, newText, path, contextLines = 2)
            return if (diff.hasChanges) diff.toPlainText() else null
        }
    }
}
