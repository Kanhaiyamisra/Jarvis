package io.github.kanhaiyamisra.jarvis.runtime

import java.io.File

/**
 * Specification of a single native executable packaged in `jniLibs/arm64-v8a/lib*.so`.
 */
data class RuntimeBinarySpec(
    val id: String,
    val displayName: String,
    val libraryFileName: String,
    val shimName: String,
    val selfTestArgs: List<String>,
    val expectedSubstring: String = ""
)

/**
 * Result of executing an individual binary's live health check on device.
 */
data class RuntimeCheckResult(
    val spec: RuntimeBinarySpec,
    val exists: Boolean,
    val executable: Boolean,
    val exitCode: Int?,
    val outputPreview: String,
    val durationMs: Long,
    val passed: Boolean
)

/**
 * Canonical inventory of Jarvis Phase 1 bundled executables and Termux-free environment wiring.
 */
object RuntimeCatalog {

    val PRIMARY_BINARIES: List<RuntimeBinarySpec> = listOf(
        RuntimeBinarySpec(
            id = "llama-server",
            displayName = "llama.cpp Server",
            libraryFileName = "libllama-server.so",
            shimName = "llama-server",
            selfTestArgs = listOf("--version")
        ),
        RuntimeBinarySpec(
            id = "node",
            displayName = "Node.js 24 LTS",
            libraryFileName = "libnode.so",
            shimName = "node",
            selfTestArgs = listOf("-v"),
            expectedSubstring = "v24"
        ),
        RuntimeBinarySpec(
            id = "busybox",
            displayName = "BusyBox",
            libraryFileName = "libbusybox.so",
            shimName = "busybox",
            selfTestArgs = listOf("sh", "-c", "echo jarvis-busybox-ok"),
            expectedSubstring = "jarvis-busybox-ok"
        ),
        RuntimeBinarySpec(
            id = "ripgrep",
            displayName = "ripgrep (rg)",
            libraryFileName = "librg.so",
            shimName = "rg",
            selfTestArgs = listOf("--version"),
            expectedSubstring = "ripgrep"
        ),
        RuntimeBinarySpec(
            id = "git",
            displayName = "Git",
            libraryFileName = "libgit.so",
            shimName = "git",
            selfTestArgs = listOf("--version"),
            expectedSubstring = "git version"
        )
    )

    val BUSYBOX_APPLETS: List<String> = listOf(
        "sh", "ash", "bash", "ls", "cat", "cp", "mv", "rm", "mkdir", "rmdir", "touch",
        "grep", "sed", "awk", "find", "head", "tail", "wc", "sort", "uniq",
        "cut", "tr", "echo", "printf", "pwd", "env", "chmod", "ln", "tar", "gzip",
        "uname", "which", "dirname", "basename", "readlink", "xargs", "true", "false",
        "ps", "kill", "sleep", "date", "whoami", "id", "clear", "less", "more", "tee",
        "diff", "stat", "du", "df", "touch", "mktemp", "seq", "expr", "test"
    ).distinct()

    /**
     * Builds a clean, Termux-free environment pointing exclusively to Jarvis app-private dirs
     * and Android's extracted `nativeLibraryDir`.
     */
    fun buildEnvironment(
        nativeLibraryDir: File,
        binDir: File,
        homeDir: File,
        tmpDir: File,
        gitExecDir: File,
        caCertFile: File,
        baseEnv: Map<String, String> = emptyMap()
    ): Map<String, String> {
        val env = LinkedHashMap<String, String>(baseEnv)
        val existingPath = env["PATH"].orEmpty()
        env["LD_LIBRARY_PATH"] = nativeLibraryDir.absolutePath
        env["PATH"] = if (existingPath.isNotBlank()) {
            "${binDir.absolutePath}:$existingPath"
        } else {
            "${binDir.absolutePath}:/system/bin"
        }
        env["HOME"] = homeDir.absolutePath
        env["TMPDIR"] = tmpDir.absolutePath
        env["TEMP"] = tmpDir.absolutePath
        env["TERM"] = "xterm-256color"
        env["SHELL"] = File(binDir, "ash").absolutePath
        env["COLORTERM"] = "truecolor"
        env["GIT_EXEC_PATH"] = gitExecDir.absolutePath
        env["GIT_CONFIG_NOSYSTEM"] = "1"
        env["GIT_ATTR_NOSYSTEM"] = "1"
        if (caCertFile.exists()) {
            env["SSL_CERT_FILE"] = caCertFile.absolutePath
            env["NODE_EXTRA_CA_CERTS"] = caCertFile.absolutePath
            env["GIT_SSL_CAINFO"] = caCertFile.absolutePath
        }
        return env
    }
}
