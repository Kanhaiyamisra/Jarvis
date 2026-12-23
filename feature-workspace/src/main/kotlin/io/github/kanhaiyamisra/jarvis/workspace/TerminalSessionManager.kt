package io.github.kanhaiyamisra.jarvis.workspace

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
 * Real interactive `libbusybox.so` shell session with clean Termux-free environment,
 * scrollable monospace output buffer, Ctrl+C interrupt handling, and command history.
 */
class TerminalSessionManager(
    private val runtimeManager: RuntimeManager,
    private val maxLines: Int = 800
) {
    private val lineIdSeq = AtomicLong(1L)
    private val commandHistory = mutableListOf<String>()
    private var historyCursor = -1
    private var currentWorkingDir: File = runtimeManager.homeDir

    @Volatile
    private var process: Process? = null

    @Volatile
    private var stdinStream: BufferedOutputStream? = null

    private val _lines = MutableStateFlow<List<TerminalLine>>(emptyList())
    val lines: StateFlow<List<TerminalLine>> = _lines.asStateFlow()

    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    fun start(workingDir: File = currentWorkingDir): Result<Unit> = runCatching {
        stop()
        currentWorkingDir = workingDir
        workingDir.mkdirs()
        runtimeManager.installShims()

        val busybox = File(runtimeManager.nativeLibraryDir, "libbusybox.so")
        val cmd = if (busybox.exists() && busybox.canExecute()) {
            listOf(busybox.absolutePath, "ash")
        } else {
            // Host JVM fallback only if BusyBox is unavailable on a test runner.
            listOf("/system/bin/sh")
        }

        val env = LinkedHashMap<String, String>(runtimeManager.environment())
        env["PS1"] = "$ "
        env["ENV"] = ""

        val pb = ProcessBuilder(cmd)
            .directory(workingDir)
            .redirectErrorStream(true)
        pb.environment().clear()
        pb.environment().putAll(env)

        val proc = pb.start()
        process = proc
        stdinStream = BufferedOutputStream(proc.outputStream, 4096)
        _isRunning.value = true

        appendOutput("Jarvis BusyBox shell ready (${workingDir.name})")

        val readerThread = Thread({
            val buffer = ByteArray(4096)
            val pending = StringBuilder()
            try {
                val input = proc.inputStream
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    if (n == 0) continue
                    val chunk = stripAnsi(String(buffer, 0, n, StandardCharsets.UTF_8))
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
                if (pending.isNotEmpty()) {
                    appendOutput(pending.toString())
                }
            } catch (e: Exception) {
                if (process === proc) {
                    appendOutput("Shell read error: ${e.message ?: e.javaClass.simpleName}", isError = true)
                }
            } finally {
                val exit = runCatching { proc.waitFor() }.getOrDefault(-1)
                if (process === proc) {
                    process = null
                    stdinStream = null
                    _isRunning.value = false
                    appendOutput("[shell exited with code $exit]")
                }
            }
        }, "jarvis-term-stdout")
        readerThread.isDaemon = true
        readerThread.start()
    }.onFailure { err ->
        _isRunning.value = false
        appendOutput("Failed to start shell: ${err.message ?: err.javaClass.simpleName}", isError = true)
    }

    fun sendCommand(rawCommand: String) {
        val cmd = rawCommand.trimEnd('\r', '\n')
        if (cmd.isNotBlank()) {
            if (commandHistory.isEmpty() || commandHistory.last() != cmd) {
                commandHistory.add(cmd)
            }
            historyCursor = commandHistory.size
        }
        appendOutput("$ $cmd", isCommand = true)

        if (process?.isAlive != true) {
            start(currentWorkingDir)
        }
        writeBytes("$cmd\n".toByteArray(StandardCharsets.UTF_8))
    }

    fun sendRawInput(text: String) {
        if (process?.isAlive != true) return
        writeBytes(text.toByteArray(StandardCharsets.UTF_8))
    }

    /**
     * Sends Ctrl+C (`\u0003`). Because Android non-PTY pipes do not deliver SIGINT from ETX,
     * falls back cleanly to restarting the shell if the process stays busy after a short grace window.
     */
    fun sendInterrupt(restartShellIfNeeded: Boolean = true) {
        appendOutput("^C", isError = true)
        val proc = process ?: return
        runCatching {
            stdinStream?.write(byteArrayOf(0x03))
            stdinStream?.flush()
        }
        if (restartShellIfNeeded) {
            Thread({
                val exited = runCatching { proc.waitFor(150, TimeUnit.MILLISECONDS) }.getOrDefault(false)
                if (!exited && process === proc) {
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
        val proc = process ?: run {
            _isRunning.value = false
            return
        }
        process = null
        _isRunning.value = false
        runCatching { stdinStream?.close() }
        stdinStream = null
        runCatching { proc.destroy() }
        val exited = runCatching { proc.waitFor(500, TimeUnit.MILLISECONDS) }.getOrDefault(false)
        if (!exited) {
            runCatching { proc.destroyForcibly() }
        }
    }

    private fun writeBytes(bytes: ByteArray) {
        val out = stdinStream ?: run {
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

    private fun stripAnsi(input: String): String =
        input.replace(ANSI_ESCAPE_REGEX, "")

    companion object {
        private val ANSI_ESCAPE_REGEX = Regex("\u001B\\[[;?0-9]*[a-zA-Z]")
    }
}
