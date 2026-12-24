package io.github.kanhaiyamisra.jarvis.runtime

import android.content.Context
import android.system.Os
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Wires symlinks/shims inside `filesDir/bin` pointing to Android's extracted
 * `nativeLibraryDir/lib*.so` binaries, extracts the Mozilla CA bundle, and runs
 * live on-device self-tests against all bundled Phase 1 executables.
 */
class RuntimeManager(
    val nativeLibraryDir: File,
    val runtimeRootDir: File,
    private val caAssetCopier: ((File) -> Unit)? = null
) {
    val binDir: File get() = File(runtimeRootDir, "bin")
    val homeDir: File get() = File(runtimeRootDir, "home")
    val tmpDir: File get() = File(runtimeRootDir, "tmp")
    val etcTlsDir: File get() = File(runtimeRootDir, "etc/tls")
    val caCertFile: File get() = File(etcTlsDir, "cert.pem")
    val gitExecDir: File get() = File(runtimeRootDir, "libexec/git-core")

    /**
     * Creates writable app-private runtime dirs, extracts `cacert.pem`, and installs
     * clean symlinks to every `lib*.so` executable inside `nativeLibraryDir`.
     */
    fun installShims(): Result<Unit> = runCatching {
        binDir.mkdirs()
        homeDir.mkdirs()
        tmpDir.mkdirs()
        etcTlsDir.mkdirs()
        gitExecDir.mkdirs()

        caAssetCopier?.invoke(caCertFile)

        for (spec in RuntimeCatalog.PRIMARY_BINARIES) {
            val target = File(nativeLibraryDir, spec.libraryFileName)
            if (target.exists()) {
                replaceSymlink(target, File(binDir, spec.shimName))
            }
        }

        // BusyBox multi-call applet symlinks (sh, ash, ls, grep, ...)
        val busyboxTarget = File(nativeLibraryDir, "libbusybox.so")
        if (busyboxTarget.exists()) {
            for (applet in RuntimeCatalog.BUSYBOX_APPLETS) {
                replaceSymlink(busyboxTarget, File(binDir, applet))
            }
        }

        // git HTTPS/HTTP transport helpers inside GIT_EXEC_PATH
        val gitRemoteHttp = File(nativeLibraryDir, "libgit_remote_http.so")
        if (gitRemoteHttp.exists()) {
            replaceSymlink(gitRemoteHttp, File(gitExecDir, "git-remote-http"))
            replaceSymlink(gitRemoteHttp, File(gitExecDir, "git-remote-https"))
        }

        // Install `pi` CLI wrapper script so typing `pi` or `pi --version` works inside the shell.
        installPiWrapperScript()
    }

    fun installPiWrapperScript(
        piCliJsPath: String? = null,
        agentDirPath: String? = null,
        nodeModulesPath: String? = null
    ) {
        binDir.mkdirs()
        val filesDir = runtimeRootDir.parentFile ?: runtimeRootDir
        val resolvedCli = piCliJsPath
            ?: File(filesDir, "pi-agent/node_modules/@earendil-works/pi-coding-agent/dist/bundle/cli.js").absolutePath
        val resolvedNodeModules = nodeModulesPath
            ?: File(filesDir, "pi-agent/node_modules").absolutePath
        val resolvedAgentDir = agentDirPath
            ?: File(filesDir, "pi-agent-home").absolutePath
        val nodeBin = File(nativeLibraryDir, "libnode.so").absolutePath
        val ashBin = File(binDir, "ash").absolutePath
        val wrapper = File(binDir, "pi")
        val content = buildString {
            appendLine("#!$ashBin")
            appendLine("export LD_LIBRARY_PATH=\"${nativeLibraryDir.absolutePath}\"")
            appendLine("export NODE_PATH=\"$resolvedNodeModules\"")
            appendLine("export PI_CODING_AGENT_DIR=\"$resolvedAgentDir\"")
            appendLine("export PI_OFFLINE=\"\${PI_OFFLINE:-1}\"")
            appendLine("export PI_SKIP_VERSION_CHECK=1")
            appendLine("if [ ! -f \"$resolvedCli\" ]; then")
            appendLine("  echo \"Jarvis Pi bundle not extracted yet. Open Workspace -> Pi Agent first.\" >&2")
            appendLine("  exit 1")
            appendLine("fi")
            appendLine("exec \"$nodeBin\" --max-old-space-size=256 \"$resolvedCli\" \"\$@\"")
        }
        wrapper.writeText(content)
        wrapper.setExecutable(true, false)
    }

    fun environment(baseEnv: Map<String, String> = System.getenv()): Map<String, String> =
        RuntimeCatalog.buildEnvironment(
            nativeLibraryDir = nativeLibraryDir,
            binDir = binDir,
            homeDir = homeDir,
            tmpDir = tmpDir,
            gitExecDir = gitExecDir,
            caCertFile = caCertFile,
            baseEnv = baseEnv
        )

    /**
     * Runs live version/health checks for all bundled executables.
     */
    suspend fun runSelfTest(timeoutSeconds: Long = 10L): List<RuntimeCheckResult> =
        withContext(Dispatchers.IO) {
            installShims()
            val env = environment()
            RuntimeCatalog.PRIMARY_BINARIES.map { spec ->
                checkSingleBinary(spec, env, timeoutSeconds)
            }
        }

    private fun checkSingleBinary(
        spec: RuntimeBinarySpec,
        env: Map<String, String>,
        timeoutSeconds: Long
    ): RuntimeCheckResult {
        val binary = File(nativeLibraryDir, spec.libraryFileName)
        val exists = binary.exists()
        val executable = binary.canExecute()

        if (!exists || !executable) {
            return RuntimeCheckResult(
                spec = spec,
                exists = exists,
                executable = executable,
                exitCode = null,
                outputPreview = if (!exists) "Missing ${spec.libraryFileName}" else "Not executable (check extractNativeLibs=true)",
                durationMs = 0L,
                passed = false
            )
        }

        val startMs = System.currentTimeMillis()
        return try {
            // Invoke BusyBox via its `bin/busybox` symlink so argv[0] is "busybox" (never "libbusybox.so")!
            val execPath = if (spec.id == "busybox") {
                val shim = File(binDir, "busybox")
                if (shim.exists()) shim.absolutePath else binary.absolutePath
            } else {
                binary.absolutePath
            }
            val cmd = listOf(execPath) + spec.selfTestArgs
            val pb = ProcessBuilder(cmd)
                .directory(homeDir)
                .redirectErrorStream(true)
            pb.environment().putAll(env)

            val proc = pb.start()
            val output = proc.inputStream.bufferedReader().use { it.readText() }
            val finished = proc.waitFor(timeoutSeconds, TimeUnit.SECONDS)
            if (!finished) {
                proc.destroyForcibly()
            }
            val duration = System.currentTimeMillis() - startMs
            val exitCode = if (finished) proc.exitValue() else -1
            val preview = output.lineSequence()
                .map { it.trim() }
                .firstOrNull { it.isNotEmpty() }
                .orEmpty()
                .take(120)

            val matches = spec.expectedSubstring.isEmpty() ||
                output.contains(spec.expectedSubstring, ignoreCase = true)
            val passed = finished && exitCode == 0 && matches

            RuntimeCheckResult(
                spec = spec,
                exists = true,
                executable = true,
                exitCode = exitCode,
                outputPreview = preview.ifEmpty { if (finished) "(no output)" else "Timed out after ${timeoutSeconds}s" },
                durationMs = duration,
                passed = passed
            )
        } catch (e: Exception) {
            val duration = System.currentTimeMillis() - startMs
            RuntimeCheckResult(
                spec = spec,
                exists = true,
                executable = true,
                exitCode = null,
                outputPreview = (e.message ?: e.javaClass.simpleName).take(120),
                durationMs = duration,
                passed = false
            )
        }
    }

    private fun replaceSymlink(target: File, link: File) {
        if (link.exists() || isSymlink(link)) {
            link.delete()
        }
        Os.symlink(target.absolutePath, link.absolutePath)
    }

    private fun isSymlink(file: File): Boolean {
        return runCatching {
            java.nio.file.Files.isSymbolicLink(file.toPath())
        }.getOrElse {
            runCatching { file.canonicalPath != file.absolutePath }.getOrDefault(false)
        }
    }

    companion object {
        fun fromContext(context: Context): RuntimeManager {
            return RuntimeManager(
                nativeLibraryDir = File(context.applicationInfo.nativeLibraryDir),
                runtimeRootDir = File(context.filesDir, "runtime"),
                caAssetCopier = { dest ->
                    runCatching {
                        context.assets.open("runtime/cacert.pem").use { input ->
                            dest.outputStream().use { output -> input.copyTo(output) }
                        }
                    }
                }
            )
        }
    }
}
