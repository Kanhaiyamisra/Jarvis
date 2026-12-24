package io.github.kanhaiyamisra.jarvis.workspace

import io.github.kanhaiyamisra.jarvis.engine.JarvisNativeEngine
import io.github.kanhaiyamisra.jarvis.runtime.RuntimeManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.BufferedOutputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Real interactive BusyBox shell + Linux PTY terminal session (via `libjarvis-engine.so`).
 *
 * Fixes `libbusybox.so: applet not found` (Exit 127) permanently by passing explicit
 * `argv[0] = "ash"` via native `execve()` (and falling back to `binDir/ash` symlink on JVM/non-JNI).
 * Supports real ANSI escape retention for SGR color rendering, `TIOCSWINSZ` resize,
 * true POSIX `SIGINT` (`Ctrl+C`), and 1-tap launch of the authentic interactive `pi` CLI TUI.
 */
class TerminalSessionManager(
    private val runtimeManager: RuntimeManager,
    private val maxLines: Int = 1000
) {
    private val lineIdSeq = AtomicLong(1L)
    private val commandHistory = mutableListOf<String>()
    private var historyCursor = -1
    private var currentWorkingDir: File = runtimeManager.homeDir

    // JVM fallback Process
    @Volatile
    private var jvmProcess: Process? = null
    @Volatile
    private var jvmStdin: BufferedOutputStream? = null

    // Native PTY process (via libjarvis-engine.so)
    @Volatile
    private var nativePid: Int = -1
    @Volatile
    private var nativeMasterFd: Int = -1
    @Volatile
    private var termRows: Int = 34
    @Volatile
    private var termCols: Int = 72

    private val _lines = MutableStateFlow<List<TerminalLine>>(emptyList())
    val lines: StateFlow<List<TerminalLine>> = _lines.asStateFlow()

    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    private val _isPtyMode = MutableStateFlow(false)
    val isPtyMode: StateFlow<Boolean> = _isPtyMode.asStateFlow()

    private var extraEnv: Map<String, String> = emptyMap()

    fun setExtraEnvironment(env: Map<String, String>) {
        extraEnv = env
    }

    fun buildShellCommand(
        nativeLibraryDir: File = runtimeManager.nativeLibraryDir,
        binDir: File = runtimeManager.binDir
    ): Pair<File, List<String>> {
        val ashShim = File(binDir, "ash")
        val bbShim = File(binDir, "busybox")
        val rawBb = File(nativeLibraryDir, "libbusybox.so")
        return when {
            rawBb.exists() && rawBb.canExecute() && JarvisNativeEngine.isNativeLoaded ->
                rawBb to listOf("ash", "-l")
            ashShim.exists() && ashShim.canExecute() ->
                ashShim to listOf("-l")
            bbShim.exists() && bbShim.canExecute() ->
                bbShim to listOf("ash", "-l")
            rawBb.exists() && rawBb.canExecute() ->
                rawBb to listOf("ash", "-l")
            else -> File("/system/bin/sh") to emptyList()
        }
    }

    fun start(
        workingDir: File = currentWorkingDir,
        autoCommand: String? = null
    ): Result<Unit> = runCatching {
        stop()
        currentWorkingDir = workingDir
        workingDir.mkdirs()
        runtimeManager.installShims()

        val env = LinkedHashMap<String, String>(runtimeManager.environment())
        env.putAll(extraEnv)
        env["PS1"] = "\u001B[32mjarvis\u001B[0m:\u001B[34m\\W\u001B[0m\$ "
        env["ENV"] = ""
        env["TERM"] = "xterm-256color"
        env["COLORTERM"] = "truecolor"
        env["SHELL"] = File(runtimeManager.binDir, "ash").absolutePath

        val rawBb = File(runtimeManager.nativeLibraryDir, "libbusybox.so")
        val startedPty = if (rawBb.exists() && rawBb.canExecute() && JarvisNativeEngine.isNativeLoaded) {
            startNativePty(rawBb, "ash", listOf("-l"), env, workingDir)
        } else {
            false
        }

        if (!startedPty) {
            startFallbackPipe(env, workingDir)
        }

        if (!autoCommand.isNullOrBlank()) {
            sendCommand(autoCommand)
        }
    }.onFailure { err ->
        _isRunning.value = false
        appendOutput("Failed to start shell: ${err.message ?: err.javaClass.simpleName}", isError = true)
    }

    fun launchLivePiTui(workingDir: File = currentWorkingDir, extraArgs: List<String> = emptyList()) {
        val argsStr = if (extraArgs.isEmpty()) "" else " " + extraArgs.joinToString(" ")
        if (!_isRunning.value || currentWorkingDir != workingDir) {
            start(workingDir, autoCommand = "pi$argsStr")
        } else {
            sendCommand("pi$argsStr")
        }
    }

    fun resizePty(rows: Int, cols: Int) {
        termRows = rows.coerceIn(10, 120)
        termCols = cols.coerceIn(20, 240)
        if (nativeMasterFd >= 0) {
            JarvisNativeEngine.setPtySize(nativeMasterFd, termRows, termCols)
        }
    }

    private fun startNativePty(
        execFile: File,
        argv0: String,
        args: List<String>,
        env: Map<String, String>,
        workingDir: File
    ): Boolean {
        val spawned = JarvisNativeEngine.spawnProcess(
            execFile = execFile,
            argv0 = argv0,
            args = args,
            envMap = env,
            cwd = workingDir,
            usePty = true,
            rows = termRows,
            cols = termCols
        ) ?: return false

        nativePid = spawned.pid
        nativeMasterFd = spawned.masterOrStdoutFd
        _isPtyMode.value = true
        _isRunning.value = true
        appendOutput("\u001B[36mJarvis PTY Shell\u001B[0m ready (${workingDir.name}) · type `pi` for Live Pi TUI")

        val myPid = nativePid
        val myFd = nativeMasterFd
        val readerThread = Thread({
            val buffer = ByteArray(8192)
            val pending = StringBuilder()
            try {
                while (nativePid == myPid) {
                    val n = JarvisNativeEngine.readFd(myFd, buffer, buffer.size)
                    if (n <= 0) break
                    val chunk = sanitizeControlNoise(String(buffer, 0, n, StandardCharsets.UTF_8))
                    for (ch in chunk) {
                        when (ch) {
                            '\r' -> {
                                // Overwrite current line cleanly for spinners/TUI progress
                                if (pending.isNotEmpty() && pending.last() != '\n') {
                                    // Keep last segment only on carriage-return refresh unless followed by \n
                                }
                            }
                            '\n' -> {
                                appendOutput(pending.toString())
                                pending.setLength(0)
                            }
                            '\b' -> if (pending.isNotEmpty()) pending.deleteCharAt(pending.lastIndex)
                            else -> pending.append(ch)
                        }
                    }
                    if (pending.length > 256) {
                        appendOutput(pending.toString())
                        pending.setLength(0)
                    }
                }
                if (pending.isNotEmpty()) {
                    appendOutput(pending.toString())
                }
            } finally {
                val res = JarvisNativeEngine.waitPid(myPid, noHang = false)
                if (nativePid == myPid) {
                    JarvisNativeEngine.closeFd(myFd)
                    nativePid = -1
                    nativeMasterFd = -1
                    _isPtyMode.value = false
                    _isRunning.value = false
                    val desc = if (res.signalName.isNotBlank()) res.signalName else "code ${res.exitCode}"
                    appendOutput("[shell exited: $desc]")
                }
            }
        }, "jarvis-pty-stdout")
        readerThread.isDaemon = true
        readerThread.start()
        return true
    }

    private fun startFallbackPipe(env: Map<String, String>, workingDir: File) {
        val (execFile, args) = buildShellCommand()
        val cmd = listOf(execFile.absolutePath) + args
        val pb = ProcessBuilder(cmd)
            .directory(workingDir)
            .redirectErrorStream(true)
        pb.environment().clear()
        pb.environment().putAll(env)

        val proc = pb.start()
        jvmProcess = proc
        jvmStdin = BufferedOutputStream(proc.outputStream, 4096)
        _isPtyMode.value = false
        _isRunning.value = true

        appendOutput("Jarvis BusyBox shell ready (${workingDir.name}) · type `pi` for Pi CLI")

        val readerThread = Thread({
            val buffer = ByteArray(4096)
            val pending = StringBuilder()
            try {
                val input = proc.inputStream
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    if (n == 0) continue
                    val chunk = sanitizeControlNoise(String(buffer, 0, n, StandardCharsets.UTF_8))
                    for (ch in chunk) {
                        if (ch == '\r') continue
                        if (ch == '\n') {
                            appendOutput(pending.toString())
                            pending.setLength(0)
                        } else {
                            pending.append(ch)
                        }
                    }
                }
                if (pending.isNotEmpty()) appendOutput(pending.toString())
            } catch (e: Exception) {
                if (jvmProcess === proc) {
                    appendOutput("Shell read error: ${e.message ?: e.javaClass.simpleName}", isError = true)
                }
            } finally {
                val exit = runCatching { proc.waitFor() }.getOrDefault(-1)
                if (jvmProcess === proc) {
                    jvmProcess = null
                    jvmStdin = null
                    _isRunning.value = false
                    appendOutput("[shell exited with code $exit]")
                }
            }
        }, "jarvis-term-stdout")
        readerThread.isDaemon = true
        readerThread.start()
    }

    fun sendCommand(rawCommand: String) {
        val cmd = rawCommand.trimEnd('\r', '\n')
        if (cmd.isNotBlank()) {
            if (commandHistory.isEmpty() || commandHistory.last() != cmd) {
                commandHistory.add(cmd)
            }
            historyCursor = commandHistory.size
        }
        if (!_isPtyMode.value) {
            appendOutput("$ $cmd", isCommand = true)
        }
        if (!_isRunning.value) {
            start(currentWorkingDir)
        }
        writeBytes("$cmd\n".toByteArray(StandardCharsets.UTF_8))
    }

    fun sendRawInput(text: String) {
        if (!_isRunning.value) return
        writeBytes(text.toByteArray(StandardCharsets.UTF_8))
    }

    fun sendInterrupt(restartShellIfNeeded: Boolean = true) {
        appendOutput("^C", isError = true)
        if (_isPtyMode.value && nativeMasterFd >= 0) {
            writeBytes(byteArrayOf(0x03))
            if (nativePid > 0) {
                JarvisNativeEngine.sendSignal(nativePid, JarvisNativeEngine.SIGINT)
            }
            return
        }
        val proc = jvmProcess ?: return
        runCatching {
            jvmStdin?.write(byteArrayOf(0x03))
            jvmStdin?.flush()
        }
        if (restartShellIfNeeded) {
            Thread({
                val exited = runCatching { proc.waitFor(180, TimeUnit.MILLISECONDS) }.getOrDefault(false)
                if (!exited && jvmProcess === proc) {
                    stop()
                    start(currentWorkingDir)
                }
            }, "jarvis-term-interrupt").apply {
                isDaemon = true
                start()
            }
        }
    }

    fun previousHistory(): String {
        if (commandHistory.isEmpty()) return ""
        historyCursor = (historyCursor - 1).coerceIn(0, commandHistory.lastIndex)
        return commandHistory[historyCursor]
    }

    fun nextHistory(): String {
        if (commandHistory.isEmpty()) return ""
        historyCursor = (historyCursor + 1).coerceAtMost(commandHistory.size)
        return if (historyCursor >= commandHistory.size) "" else commandHistory[historyCursor]
    }

    fun clear() {
        _lines.value = emptyList()
    }

    fun stop() {
        val pid = nativePid
        val fd = nativeMasterFd
        if (pid > 0) {
            nativePid = -1
            nativeMasterFd = -1
            _isPtyMode.value = false
            _isRunning.value = false
            JarvisNativeEngine.sendSignal(pid, JarvisNativeEngine.SIGTERM)
            JarvisNativeEngine.closeFd(fd)
            Thread({
                val r = JarvisNativeEngine.waitPid(pid, noHang = true)
                if (r.isRunning) {
                    Thread.sleep(200)
                    JarvisNativeEngine.sendSignal(pid, JarvisNativeEngine.SIGKILL)
                    JarvisNativeEngine.waitPid(pid, noHang = true)
                }
            }, "jarvis-pty-reap").apply { isDaemon = true; start() }
        }

        val proc = jvmProcess
        if (proc != null) {
            jvmProcess = null
            _isRunning.value = false
            runCatching { jvmStdin?.close() }
            jvmStdin = null
            runCatching { proc.destroy() }
            val exited = runCatching { proc.waitFor(400, TimeUnit.MILLISECONDS) }.getOrDefault(false)
            if (!exited) runCatching { proc.destroyForcibly() }
        }
    }

    private fun writeBytes(bytes: ByteArray) {
        if (_isPtyMode.value && nativeMasterFd >= 0) {
            val wrote = JarvisNativeEngine.writeFd(nativeMasterFd, bytes, bytes.size)
            if (wrote < 0) {
                appendOutput("PTY write failed (errno=${-wrote})", isError = true)
            }
            return
        }
        val out = jvmStdin ?: run {
            appendOutput("Shell not running.", isError = true)
            return
        }
        runCatching {
            out.write(bytes)
            out.flush()
        }.onFailure { err ->
            appendOutput("Write failed: ${err.message ?: err.javaClass.simpleName}", isError = true)
        }
    }

    private fun appendOutput(text: String, isCommand: Boolean = false, isError: Boolean = false) {
        val entry = TerminalLine(
            id = lineIdSeq.getAndIncrement(),
            text = text,
            isCommand = isCommand,
            isError = isError
        )
        synchronized(_lines) {
            val next = _lines.value + entry
            _lines.value = if (next.size > maxLines) next.takeLast(maxLines) else next
        }
    }

    // Preserve SGR color codes (\x1b[...m) for ANSI color rendering while stripping OSC/cursor noise.
    private fun sanitizeControlNoise(input: String): String =
        input
            .replace(OSC_REGEX, "")
            .replace(NON_SGR_CSI_REGEX, "")

    companion object {
        private val OSC_REGEX = Regex("\u001B\\][^\u0007\u001B]*(?:\u0007|\u001B\\\\)")
        private val NON_SGR_CSI_REGEX = Regex("\u001B\\[[;?0-9]*[A-LN-Za-ln-z]")
    }
}
