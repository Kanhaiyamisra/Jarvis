package io.github.kanhaiyamisra.jarvis.engine

import java.io.File

/**
 * JNI wrapper over custom SM4450-optimized `libjarvis-engine.so`.
 *
 * Provides:
 * - Real C++ CPU big.LITTLE topology + `getauxval(AT_HWCAP/AT_HWCAP2)` ISA detection
 * - `fork` + optional Linux `openpty` + `execve` with EXPLICIT `argv[0]`
 *   (permanently eliminating BusyBox `libbusybox.so: applet not found`!)
 * - Real `TIOCSWINSZ` PTY resizing and POSIX signal delivery (`SIGINT`, `SIGTERM`, `SIGKILL`)
 * - Signal decoding (`SIGILL`, `SIGKILL`, `SIGSEGV`, `SIGABRT`)
 * - Live `/proc/<pid>/status` `VmRSS` memory telemetry
 * - Strict C++ JSON sanitizer/validator for small local model tool-call payloads
 *
 * Safe on host JVM unit tests: [isNativeLoaded] is `false` when running outside Android.
 */
object JarvisNativeEngine {

    val isNativeLoaded: Boolean by lazy {
        runCatching {
            System.loadLibrary("jarvis-engine")
            true
        }.getOrDefault(false)
    }

    data class SpawnedProcess(
        val pid: Int,
        val masterOrStdoutFd: Int,
        val stdinFd: Int,
        val stderrFd: Int
    )

    data class WaitResult(
        val state: String,
        val exitCode: Int,
        val signal: Int,
        val signalName: String
    ) {
        val isRunning: Boolean get() = state == "running"
    }

    fun detectCpuInfoJson(): String? =
        if (isNativeLoaded) runCatching { nativeDetectCpuInfo() }.getOrNull() else null

    fun spawnProcess(
        execFile: File,
        argv0: String,
        args: List<String>,
        envMap: Map<String, String>,
        cwd: File,
        usePty: Boolean = false,
        rows: Int = 36,
        cols: Int = 80,
        nicePriority: Int = 0
    ): SpawnedProcess? {
        if (!isNativeLoaded) return null
        val envArr = envMap.entries.map { "${it.key}=${it.value}" }.toTypedArray()
        val fds = nativeSpawnProcess(
            execFile.absolutePath,
            argv0,
            args.toTypedArray(),
            envArr,
            cwd.absolutePath,
            usePty,
            rows,
            cols,
            nicePriority
        ) ?: return null
        if (fds.size < 4 || fds[0] <= 0) return null
        return SpawnedProcess(
            pid = fds[0],
            masterOrStdoutFd = fds[1],
            stdinFd = fds[2],
            stderrFd = fds[3]
        )
    }

    fun readFd(fd: Int, buffer: ByteArray, maxBytes: Int = buffer.size): Int =
        if (isNativeLoaded && fd >= 0) nativeReadFd(fd, buffer, maxBytes) else -1

    fun writeFd(fd: Int, data: ByteArray, length: Int = data.size): Int =
        if (isNativeLoaded && fd >= 0) nativeWriteFd(fd, data, length) else -1

    fun closeFd(fd: Int) {
        if (isNativeLoaded && fd >= 0) nativeCloseFd(fd)
    }

    fun setPtySize(masterFd: Int, rows: Int, cols: Int): Boolean =
        if (isNativeLoaded && masterFd >= 0) nativeSetPtySize(masterFd, rows, cols) else false

    fun sendSignal(pid: Int, signal: Int): Boolean =
        if (isNativeLoaded && pid > 0) nativeSendSignal(pid, signal) else false

    fun waitPid(pid: Int, noHang: Boolean = true): WaitResult {
        if (!isNativeLoaded || pid <= 0) return WaitResult("error", -1, 0, "")
        val raw = runCatching { nativeWaitPid(pid, noHang) }.getOrNull().orEmpty()
        return parseWaitJson(raw)
    }

    fun getProcessRssMb(pid: Int): Long =
        if (isNativeLoaded && pid > 0) runCatching { nativeGetProcessRssMb(pid) }.getOrDefault(0L) else 0L

    fun sanitizeToolCallJson(raw: String): String {
        if (raw.isBlank()) return ""
        return if (isNativeLoaded) {
            runCatching { nativeSanitizeToolCallJson(raw) }.getOrElse { sanitizeToolCallJsonJvm(raw) }
        } else {
            sanitizeToolCallJsonJvm(raw)
        }
    }

    /**
     * Maps Unix exit codes (`128 + signal`) to human-readable diagnostics.
     */
    fun describeExitCode(exitCode: Int): String = when (exitCode) {
        0 -> "Exit 0 (OK)"
        126 -> "Exit 126 (Permission denied / cannot execute)"
        127 -> "Exit 127 (Binary/applet/library not found)"
        132 -> "Exit 132 — SIGILL (Illegal CPU instruction; check ARMv8.2-A compatibility)"
        134 -> "Exit 134 — SIGABRT (Assertion / abort inside engine)"
        135 -> "Exit 135 — SIGBUS (Memory mapping / alignment fault)"
        137 -> "Exit 137 — SIGKILL (Out of memory or HyperOS killed process)"
        139 -> "Exit 139 — SIGSEGV (Segmentation fault)"
        143 -> "Exit 143 — SIGTERM (Stopped)"
        else -> if (exitCode > 128) "Exit $exitCode (Signal ${exitCode - 128})" else "Exit $exitCode"
    }

    /**
     * Pure-JVM mirror of C++ sanitizer so unit tests run on host without Android NDK.
     */
    internal fun sanitizeToolCallJsonJvm(rawInput: String): String {
        var s = rawInput.trim()
        if (s.isEmpty()) return ""
        if (s.startsWith("```")) {
            val nl = s.indexOf('\n')
            if (nl >= 0) {
                s = s.substring(nl + 1)
                val end = s.lastIndexOf("```")
                if (end >= 0) s = s.substring(0, end)
                s = s.trim()
            }
        }
        val fb = s.indexOf('{')
        val fa = s.indexOf('[')
        val start = when {
            fb >= 0 && fa >= 0 -> minOf(fb, fa)
            fb >= 0 -> fb
            fa >= 0 -> fa
            else -> return ""
        }
        s = s.substring(start)

        val fixed = StringBuilder(s.length + 16)
        val stack = ArrayDeque<Char>()
        var inString = false
        var escaped = false
        var complete = false
        for (c in s) {
            if (inString) {
                when {
                    escaped -> { fixed.append(c); escaped = false }
                    c == '\\' -> { fixed.append(c); escaped = true }
                    c == '"' -> { fixed.append(c); inString = false }
                    c == '\n' -> fixed.append("\\n")
                    c == '\r' -> fixed.append("\\r")
                    c == '\t' -> fixed.append("\\t")
                    c.code < 0x20 -> fixed.append(String.format("\\u%04x", c.code))
                    else -> fixed.append(c)
                }
            } else {
                when (c) {
                    '"' -> { fixed.append(c); inString = true }
                    '{' -> { stack.addLast('}'); fixed.append(c) }
                    '[' -> { stack.addLast(']'); fixed.append(c) }
                    '}', ']' -> {
                        if (stack.isEmpty() || stack.last() != c) return ""
                        stack.removeLast()
                        fixed.append(c)
                        if (stack.isEmpty()) { complete = true; break }
                    }
                    else -> fixed.append(c)
                }
            }
        }
        if (!complete || inString || stack.isNotEmpty()) return ""

        val f = fixed.toString()
        val cleaned = StringBuilder(f.length)
        inString = false
        escaped = false
        for (i in f.indices) {
            val c = f[i]
            if (inString) {
                cleaned.append(c)
                if (escaped) escaped = false
                else if (c == '\\') escaped = true
                else if (c == '"') inString = false
            } else if (c == '"') {
                cleaned.append(c)
                inString = true
            } else if (c == ',') {
                var j = i + 1
                while (j < f.length && (f[j] == ' ' || f[j] == '\t' || f[j] == '\n' || f[j] == '\r')) j++
                if (j < f.length && (f[j] == '}' || f[j] == ']')) continue
                cleaned.append(c)
            } else {
                cleaned.append(c)
            }
        }
        return cleaned.toString()
    }

    private fun parseWaitJson(raw: String): WaitResult {
        val state = Regex("\"state\":\"([^\"]+)\"").find(raw)?.groupValues?.getOrNull(1) ?: "unknown"
        val exitCode = Regex("\"exitCode\":(-?\\d+)").find(raw)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: -1
        val signal = Regex("\"signal\":(\\d+)").find(raw)?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
        val signalName = Regex("\"signalName\":\"([^\"]*)\"").find(raw)?.groupValues?.getOrNull(1).orEmpty()
        return WaitResult(state, exitCode, signal, signalName)
    }

    const val SIGINT = 2
    const val SIGKILL = 9
    const val SIGTERM = 15

    private external fun nativeDetectCpuInfo(): String
    private external fun nativeSpawnProcess(
        execPath: String,
        argv0: String,
        args: Array<String>,
        env: Array<String>,
        cwd: String,
        usePty: Boolean,
        rows: Int,
        cols: Int,
        nicePriority: Int
    ): IntArray?
    private external fun nativeReadFd(fd: Int, buffer: ByteArray, maxBytes: Int): Int
    private external fun nativeWriteFd(fd: Int, data: ByteArray, length: Int): Int
    private external fun nativeCloseFd(fd: Int)
    private external fun nativeSetPtySize(masterFd: Int, rows: Int, cols: Int): Boolean
    private external fun nativeSendSignal(pid: Int, sig: Int): Boolean
    private external fun nativeWaitPid(pid: Int, noHang: Boolean): String
    private external fun nativeGetProcessRssMb(pid: Int): Long
    private external fun nativeSanitizeToolCallJson(raw: String): String
}
