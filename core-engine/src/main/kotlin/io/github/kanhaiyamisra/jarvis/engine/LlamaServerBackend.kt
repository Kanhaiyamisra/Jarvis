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
 * Runs strictly on loopback (`127.0.0.1`) with safe teardown and bounded log ring buffer.
 */
class LlamaServerBackend(
    private val nativeLibraryDir: File,
    private val workDir: File,
    private val diskKvCacheManager: DiskKvCacheManager? = null
) : EngineBackend {

    override val backendId: String = "llama.cpp"
    override val engineVersionTag: String = LlamaServerArgsBuilder.PINNED_ENGINE_TAG

    private val _state = MutableStateFlow<EngineState>(EngineState.Idle)
    override val state: StateFlow<EngineState> = _state.asStateFlow()

    private val logBuffer = ArrayDeque<String>(MAX_LOG_LINES)
    override val recentLogs: List<String>
        get() = synchronized(logBuffer) { logBuffer.toList() }

    private val mutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var process: Process? = null
    private var logJob: Job? = null
    private var activePort: Int = 18080

    override suspend fun start(config: ServerLaunchConfig): Result<String> = mutex.withLock {
        stopLocked("Restarting server")

        val serverBin = File(nativeLibraryDir, "libllama-server.so")
        if (!serverBin.exists()) {
            val msg = "libllama-server.so not found in ${nativeLibraryDir.absolutePath}"
            _state.value = EngineState.Error(msg)
            return@withLock Result.failure(IllegalStateException(msg))
        }
        if (!serverBin.canExecute()) {
            val msg = "libllama-server.so is not executable (ensure extractNativeLibs=true)"
            _state.value = EngineState.Error(msg)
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
            _state.value = EngineState.Error(e.message ?: "Invalid llama-server config")
            return@withLock Result.failure(e)
        }

        activePort = resolvedConfig.port
        val baseUrl = "http://${resolvedConfig.host}:${resolvedConfig.port}"
        _state.value = EngineState.Starting(resolvedConfig.modelFile.name, resolvedConfig.port)
        synchronized(logBuffer) { logBuffer.clear() }

        return@withLock withContext(Dispatchers.IO) {
            try {
                workDir.mkdirs()
                val pb = ProcessBuilder(args)
                    .directory(workDir)
                    .redirectErrorStream(true)
                pb.environment()["LD_LIBRARY_PATH"] = nativeLibraryDir.absolutePath
                pb.environment()["HOME"] = workDir.absolutePath

                val proc = pb.start()
                process = proc
                appendLog("Started PID (llama-server): ${args.joinToString(" ")}")

                logJob = scope.launch {
                    runCatching {
                        BufferedReader(InputStreamReader(proc.inputStream)).use { reader ->
                            while (isActive) {
                                val line = reader.readLine() ?: break
                                appendLog(line)
                            }
                        }
                    }
                }

                // Wait up to 90s for model mmap + warmup (large 4B models on UFS 2.2)
                val ready = waitForHealth(baseUrl, proc, timeoutMs = 90_000L)
                if (ready) {
                    _state.value = EngineState.Ready(
                        modelName = resolvedConfig.modelFile.name,
                        baseUrl = baseUrl,
                        port = resolvedConfig.port
                    )
                    Result.success(baseUrl)
                } else {
                    val alive = proc.isAlive
                    val exitCode = if (!alive) proc.exitValue() else null
                    stopLocked("Health check failed")
                    val msg = if (exitCode != null) {
                        "llama-server exited early with code $exitCode"
                    } else {
                        "llama-server failed health check within 90s"
                    }
                    _state.value = EngineState.Error(msg, recentLogs)
                    Result.failure(IllegalStateException(msg))
                }
            } catch (e: Exception) {
                stopLocked("Launch failure")
                val msg = e.message ?: "Failed to launch libllama-server.so"
                _state.value = EngineState.Error(msg, recentLogs)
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
            return
        }
        _state.value = EngineState.Stopping(reason)
        appendLog("Stopping llama-server: $reason")
        withContext(Dispatchers.IO) {
            runCatching { proc.destroy() }
            val deadline = System.currentTimeMillis() + 3_000L
            while (proc.isAlive && System.currentTimeMillis() < deadline) {
                delay(100L)
            }
            if (proc.isAlive) {
                runCatching { proc.destroyForcibly() }
            }
        }
        logJob?.cancel()
        logJob = null
        process = null
        _state.value = EngineState.Idle
    }

    override suspend fun healthCheck(): Boolean = withContext(Dispatchers.IO) {
        val proc = process ?: return@withContext false
        if (!proc.isAlive) return@withContext false
        probeHealthUrl("http://127.0.0.1:$activePort/health")
    }

    private suspend fun waitForHealth(baseUrl: String, proc: Process, timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (!proc.isAlive) return false
            if (probeHealthUrl("$baseUrl/health")) return true
            delay(250L)
        }
        return false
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
    }
}
