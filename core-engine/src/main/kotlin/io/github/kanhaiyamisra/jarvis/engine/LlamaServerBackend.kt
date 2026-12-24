package io.github.kanhaiyamisra.jarvis.engine

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.ArrayDeque

/**
 * Manages the `libllama-server.so` child process extracted inside Android's `nativeLibraryDir`.
 *
 * v1.0.2 guarantees ZERO silent hangs:
 * - Strict 25s startup timeout (extends up to 45s ONLY when stdout/stderr proves live loading progress).
 * - Live loading stages (`Starting engine → Mapping GGUF → Allocating KV cache → Warming KV → Checking /health → Ready`).
 * - Exact exit code & Unix signal decoding (`SIGILL`, `SIGKILL`, `SIGSEGV`, `SIGABRT`).
 * - Captures last 25 lines of logs for actionable Retry / Fallback 4096 / Copy Diagnostics UI.
 * - Exposes live `VmRSS` memory telemetry for the loaded model.
 */
class LlamaServerBackend(
    private val nativeLibraryDir: File,
    private val workDir: File,
    private val diskKvCacheManager: DiskKvCacheManager? = null
) : EngineBackend {

    override val backendId: String = "llama.cpp+jarvis-sm4450"
    override val engineVersionTag: String = LlamaServerArgsBuilder.PINNED_ENGINE_TAG

    private val _state = MutableStateFlow<EngineState>(EngineState.Idle)
    override val state: StateFlow<EngineState> = _state.asStateFlow()

    private val logBuffer = ArrayDeque<String>(MAX_LOG_LINES)
    override val recentLogs: List<String>
        get() = synchronized(logBuffer) { logBuffer.toList() }

    private val mutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var process: Process? = null
    private var processPid: Int = -1
    private var logJob: Job? = null
    private var activePort: Int = 18080
    private var lastConfig: ServerLaunchConfig? = null

    @Volatile
    private var lastLogTimestampMs: Long = 0L

    @Volatile
    private var currentStage: String = "Starting engine"

    override suspend fun start(config: ServerLaunchConfig): Result<String> = mutex.withLock {
        stopLocked("Restarting server")

        val serverBin = File(nativeLibraryDir, "libllama-server.so")
        if (!serverBin.exists()) {
            val msg = "libllama-server.so not found in ${nativeLibraryDir.absolutePath}"
            _state.value = EngineState.Error(msg, contextSize = config.contextSize, modelName = config.modelFile.name)
            return@withLock Result.failure(IllegalStateException(msg))
        }
        if (!serverBin.canExecute()) {
            val msg = "libllama-server.so is not executable (ensure extractNativeLibs=true)"
            _state.value = EngineState.Error(msg, contextSize = config.contextSize, modelName = config.modelFile.name)
            return@withLock Result.failure(IllegalStateException(msg))
        }
        if (!config.modelFile.exists() || config.modelFile.length() == 0L) {
            val msg = "Model file missing or empty: ${config.modelFile.name}"
            _state.value = EngineState.Error(msg, contextSize = config.contextSize, modelName = config.modelFile.name)
            return@withLock Result.failure(IllegalStateException(msg))
        }

        val resolvedConfig = if (diskKvCacheManager != null && config.cacheDiskDir == null) {
            diskKvCacheManager.prepareAndPrune()
            config.copy(
                cacheDiskDir = diskKvCacheManager.activeCacheDir,
                slotSaveDir = diskKvCacheManager.slotSaveDir
            )
        } else {
            config.cacheDiskDir?.mkdirs()
            config.slotSaveDir?.mkdirs()
            config
        }

        val args = try {
            LlamaServerArgsBuilder.build(serverBin.absolutePath, resolvedConfig)
        } catch (e: IllegalArgumentException) {
            _state.value = EngineState.Error(
                message = e.message ?: "Invalid llama-server config",
                contextSize = config.contextSize,
                modelName = config.modelFile.name
            )
            return@withLock Result.failure(e)
        }

        lastConfig = resolvedConfig
        activePort = resolvedConfig.port
        val baseUrl = "http://${resolvedConfig.host}:${resolvedConfig.port}"
        val startMs = System.currentTimeMillis()
        lastLogTimestampMs = startMs
        currentStage = "Starting engine"
        synchronized(logBuffer) { logBuffer.clear() }
        _state.value = EngineState.Starting(
            modelName = resolvedConfig.modelFile.name,
            port = resolvedConfig.port,
            stage = currentStage,
            elapsedMs = 0L,
            recentLogs = emptyList()
        )

        return@withLock withContext(Dispatchers.IO) {
            try {
                workDir.mkdirs()
                val pb = ProcessBuilder(args)
                    .directory(workDir)
                    .redirectErrorStream(true)
                val env = pb.environment()
                env["LD_LIBRARY_PATH"] = nativeLibraryDir.absolutePath
                env["HOME"] = workDir.absolutePath
                env["TMPDIR"] = workDir.absolutePath

                val proc = pb.start()
                process = proc
                processPid = extractPid(proc)
                appendLog("CMD: ${args.joinToString(" ")}")

                logJob = scope.launch {
                    runCatching {
                        BufferedReader(InputStreamReader(proc.inputStream)).use { reader ->
                            while (isActive) {
                                val line = reader.readLine() ?: break
                                lastLogTimestampMs = System.currentTimeMillis()
                                appendLog(line)
                                detectStage(line)?.let { newStage ->
                                    currentStage = newStage
                                }
                            }
                        }
                    }
                }

                val ready = waitForHealth(
                    baseUrl = baseUrl,
                    modelName = resolvedConfig.modelFile.name,
                    port = resolvedConfig.port,
                    proc = proc,
                    startMs = startMs,
                    baseTimeoutMs = resolvedConfig.startupTimeoutMs.coerceAtLeast(10_000L),
                    maxExtendedTimeoutMs = 45_000L
                )

                if (ready) {
                    val rssMb = refreshPidRssMb(processPid)
                    _state.value = EngineState.Ready(
                        modelName = resolvedConfig.modelFile.name,
                        baseUrl = baseUrl,
                        port = resolvedConfig.port,
                        contextSize = resolvedConfig.contextSize,
                        kvQuant = resolvedConfig.kvQuant.llamaFlag,
                        visionActive = resolvedConfig.mmprojFile != null,
                        mtpActive = resolvedConfig.speculativeMode == SpeculativeMode.DRAFT_MTP,
                        modelFilePath = resolvedConfig.modelFile.absolutePath,
                        loadedRssMb = rssMb,
                        telemetry = EngineTelemetry(
                            ctxMax = resolvedConfig.contextSize,
                            loadedRssMb = rssMb
                        )
                    )
                    Result.success(baseUrl)
                } else {
                    // Brief pause so stderr reader drains final lines before snapshot
                    delay(120L)
                    val alive = proc.isAlive
                    val exitCode = if (!alive) runCatching { proc.exitValue() }.getOrNull() else null
                    val sigName = exitCode?.let { JarvisNativeEngine.describeExitCode(it) }
                    val tailLogs = recentLogs.takeLast(ERROR_LOG_TAIL_LINES)
                    stopLocked("Health check failed")
                    val msg = if (exitCode != null) {
                        "Engine exited early ($sigName)"
                    } else {
                        "Engine startup timed out during \"$currentStage\" (try 4096 ctx or check diagnostics)"
                    }
                    _state.value = EngineState.Error(
                        message = msg,
                        recentLogs = tailLogs,
                        exitCode = exitCode,
                        signalName = sigName,
                        contextSize = resolvedConfig.contextSize,
                        modelName = resolvedConfig.modelFile.name
                    )
                    Result.failure(IllegalStateException(msg))
                }
            } catch (e: Exception) {
                val tailLogs = recentLogs.takeLast(ERROR_LOG_TAIL_LINES)
                stopLocked("Launch failure")
                val msg = e.message ?: "Failed to launch libllama-server.so"
                _state.value = EngineState.Error(
                    message = msg,
                    recentLogs = tailLogs,
                    contextSize = resolvedConfig.contextSize,
                    modelName = resolvedConfig.modelFile.name
                )
                Result.failure(e)
            }
        }
    }

    override suspend fun stop(reason: String) = mutex.withLock {
        stopLocked(reason)
    }

    private suspend fun stopLocked(reason: String) {
        val proc = process ?: run {
            _state.value = EngineState.Idle
            processPid = -1
            return
        }
        _state.value = EngineState.Stopping(reason)
        appendLog("Stopping llama-server: $reason")
        withContext(Dispatchers.IO) {
            if (processPid > 0) {
                JarvisNativeEngine.sendSignal(processPid, JarvisNativeEngine.SIGTERM)
            }
            runCatching { proc.destroy() }
            val deadline = System.currentTimeMillis() + 2_500L
            while (proc.isAlive && System.currentTimeMillis() < deadline) {
                delay(100L)
            }
            if (proc.isAlive) {
                if (processPid > 0) {
                    JarvisNativeEngine.sendSignal(processPid, JarvisNativeEngine.SIGKILL)
                }
                runCatching { proc.destroyForcibly() }
            }
        }
        logJob?.cancel()
        logJob = null
        process = null
        processPid = -1
        _state.value = EngineState.Idle
    }

    override suspend fun healthCheck(): Boolean = withContext(Dispatchers.IO) {
        val proc = process ?: return@withContext false
        if (!proc.isAlive) return@withContext false
        probeHealthUrl("http://127.0.0.1:$activePort/health")
    }

    override fun updateTelemetry(update: (EngineTelemetry) -> EngineTelemetry) {
        val cur = _state.value
        if (cur is EngineState.Ready) {
            val rss = if (processPid > 0) refreshPidRssMb(processPid) else cur.loadedRssMb
            val updated = update(cur.telemetry).copy(loadedRssMb = if (rss > 0L) rss else cur.telemetry.loadedRssMb)
            _state.value = cur.copy(loadedRssMb = updated.loadedRssMb, telemetry = updated)
        }
    }

    override fun refreshLoadedRssMb(): Long {
        val rss = refreshPidRssMb(processPid)
        val cur = _state.value
        if (cur is EngineState.Ready && rss > 0L && rss != cur.loadedRssMb) {
            _state.value = cur.copy(loadedRssMb = rss, telemetry = cur.telemetry.copy(loadedRssMb = rss))
        }
        return rss
    }

    fun lastLaunchConfig(): ServerLaunchConfig? = lastConfig

    private suspend fun waitForHealth(
        baseUrl: String,
        modelName: String,
        port: Int,
        proc: Process,
        startMs: Long,
        baseTimeoutMs: Long,
        maxExtendedTimeoutMs: Long
    ): Boolean {
        while (true) {
            val now = System.currentTimeMillis()
            val elapsed = now - startMs
            if (!proc.isAlive) return false
            if (probeHealthUrl("$baseUrl/health")) return true

            // Extend beyond 25s only up to 45s if server emitted active loading output within last 6s.
            val activeProgress = (now - lastLogTimestampMs) < 6_000L
            val effectiveTimeout = if (activeProgress) maxExtendedTimeoutMs else baseTimeoutMs
            if (elapsed >= effectiveTimeout) return false

            _state.value = EngineState.Starting(
                modelName = modelName,
                port = port,
                stage = currentStage,
                elapsedMs = elapsed,
                recentLogs = recentLogs.takeLast(10)
            )
            delay(250L)
        }
    }

    private fun detectStage(line: String): String? {
        val lower = line.lowercase()
        return when {
            "loading model" in lower || "load_tensors" in lower || "llama_model_load" in lower -> "Mapping GGUF"
            "kv_cache" in lower || "llama_kv_cache" in lower || "n_ctx" in lower -> "Allocating KV cache"
            "cache_disk" in lower || "prompt_cache" in lower || "warmup" in lower -> "Warming KV cache"
            "listening" in lower || "http server" in lower -> "Waiting for /health"
            "mmproj" in lower || "clip" in lower || "mtmd" in lower -> "Loading Vision mmproj"
            else -> null
        }
    }

    private fun probeHealthUrl(healthUrl: String): Boolean {
        return runCatching {
            val conn = (URL(healthUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 500
                readTimeout = 500
            }
            try {
                conn.responseCode == 200
            } finally {
                conn.disconnect()
            }
        }.getOrDefault(false)
    }

    private fun refreshPidRssMb(pid: Int): Long {
        if (pid <= 0) return 0L
        return JarvisNativeEngine.getProcessRssMb(pid)
    }

    private fun extractPid(proc: Process): Int {
        // Android ProcessImpl stores `pid` field; Java 9+ also exposes pid() via reflection if present.
        return runCatching {
            val m = proc.javaClass.getMethod("pid")
            (m.invoke(proc) as Number).toInt()
        }.getOrElse {
            runCatching {
                val f = proc.javaClass.getDeclaredField("pid")
                f.isAccessible = true
                f.getInt(proc)
            }.getOrDefault(-1)
        }
    }

    private fun appendLog(line: String) {
        synchronized(logBuffer) {
            if (logBuffer.size >= MAX_LOG_LINES) {
                logBuffer.removeFirst()
            }
            logBuffer.addLast(line)
        }
    }

    companion object {
        private const val MAX_LOG_LINES = 150
        private const val ERROR_LOG_TAIL_LINES = 25
    }
}
