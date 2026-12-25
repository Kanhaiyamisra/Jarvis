package com.pocketpal.pi

import android.content.Intent
import android.system.Os
import androidx.core.content.FileProvider
import com.facebook.react.bridge.Arguments
import com.facebook.react.bridge.Promise
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.bridge.ReactContextBaseJavaModule
import com.facebook.react.bridge.ReactMethod
import com.facebook.react.bridge.ReadableMap
import com.facebook.react.bridge.WritableArray
import com.facebook.react.bridge.WritableMap
import com.facebook.react.modules.core.DeviceEventManagerModule
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors
import java.util.zip.GZIPInputStream

/**
 * React Native bridge for the official, unmodified `@earendil-works/pi-coding-agent` (v1.11.0)
 * and W^X-safe BusyBox PTY terminal.
 *
 * W^X GUARANTEE (Android 10-16):
 * - NEVER executes scripts or copied binaries from `/data/user/0/.../files/`.
 * - ALWAYS executes directly from `applicationInfo.nativeLibraryDir`
 *   (`libnode.so`, `libbusybox.so`, `libgit.so`, `librg.so`) with explicit `argv[0]`.
 * - Interactive shells receive commands via a non-executable `ENV` shell init file
 *   defining POSIX shell functions (`pi`, `node`, `git`, `rg`, `busybox`, coreutils).
 */
class JarvisPiModule(
  private val reactContext: ReactApplicationContext,
) : ReactContextBaseJavaModule(reactContext) {

  companion object {
    const val NAME = "JarvisPiModule"
    private const val PI_BUNDLE_ASSET = "pi-bundle/pi-agent.tgz.bin"
    private const val PI_EXTENSION_ASSET = "pi-extensions/jarvis-web/index.mjs"
    private const val CACERT_ASSET = "runtime/cacert.pem"
    private const val PI_BUNDLE_VERSION = "pi-agent@1.11.0-v2"
    private const val PI_CLI_REL = "node_modules/@earendil-works/pi-coding-agent/dist/cli.js"
    private const val EVENT_RPC = "JarvisPiRpcEvent"
    private const val EVENT_RPC_STDERR = "JarvisPiRpcStderr"
    private const val EVENT_RPC_EXIT = "JarvisPiRpcExit"
    private const val EVENT_TERM_DATA = "JarvisTerminalData"
    private const val EVENT_TERM_EXIT = "JarvisTerminalExit"
    private const val MAX_STDERR_LINES = 60

    private val BUSYBOX_APPLETS = listOf(
      "ls", "cat", "cp", "mv", "rm", "mkdir", "rmdir", "find", "grep", "egrep",
      "fgrep", "sed", "awk", "head", "tail", "wc", "sort", "uniq", "tr", "cut",
      "tar", "gzip", "gunzip", "zcat", "touch", "chmod", "chown", "ln", "which",
      "env", "stat", "du", "df", "uname", "whoami", "id", "date", "clear", "tee",
      "xargs", "dirname", "basename", "realpath", "readlink", "diff", "ps", "kill",
      "sleep", "mktemp", "sha256sum", "md5sum", "base64", "hexdump", "less", "more",
      "seq", "expr", "yes", "true", "false", "sh", "ash",
    )
  }

  private val ioExecutor = Executors.newCachedThreadPool()

  private val nativeLibDir: String
    get() = reactContext.applicationInfo.nativeLibraryDir

  private val filesDir: File
    get() = reactContext.filesDir

  private val piExtractDir: File
    get() = File(filesDir, "pi-agent")

  private val piCliFile: File
    get() = File(piExtractDir, PI_CLI_REL)

  private val piAgentConfigDir: File
    get() = File(File(filesDir, "home"), ".pi/agent")

  private val workspaceRootDir: File
    get() = File(filesDir, "workspace")

  private val runtimeDir: File
    get() = File(filesDir, "runtime")

  private val ashInitFile: File
    get() = File(runtimeDir, "ash-init.sh")

  private val caCertFile: File
    get() = File(runtimeDir, "cacert.pem")

  private val jarvisWebExtFile: File
    get() = File(filesDir, "pi-extensions/jarvis-web/index.mjs")

  // Active Pi RPC process state
  @Volatile private var piProcess: Process? = null
  @Volatile private var piStdinWriter: OutputStreamWriter? = null
  private val piStderrRing = ArrayDeque<String>()

  // Active PTY terminal state
  @Volatile private var ptyMasterFd: Int = -1
  @Volatile private var ptyPid: Int = -1

  override fun getName(): String = NAME

  // Required by RN NativeEventEmitter on Android
  @ReactMethod fun addListener(@Suppress("UNUSED_PARAMETER") eventName: String) {}
  @ReactMethod fun removeListeners(@Suppress("UNUSED_PARAMETER") count: Int) {}

  override fun invalidate() {
    stopPiRpcInternal()
    stopTerminalInternal()
    ioExecutor.shutdownNow()
    super.invalidate()
  }

  private fun emitEvent(eventName: String, payload: WritableMap) {
    if (!reactContext.hasActiveReactInstance()) return
    reactContext
      .getJSModule(DeviceEventManagerModule.RCTDeviceEventEmitter::class.java)
      .emit(eventName, payload)
  }

  private fun assertInNativeLibDir(executable: File) {
    val libCanon = File(nativeLibDir).canonicalPath
    val execCanon = executable.canonicalPath
    if (!execCanon.startsWith(libCanon + File.separator)) {
      throw SecurityException("W^X guard blocked exec outside nativeLibraryDir: $execCanon")
    }
    if (!executable.exists()) {
      throw IllegalStateException("Bundled binary missing: ${executable.name} in $nativeLibDir")
    }
  }

  private fun buildShellEnvMap(cwd: String, extra: Map<String, String> = emptyMap()): Map<String, String> {
    val homeDir = File(filesDir, "home").apply { mkdirs() }
    val tmpDir = File(reactContext.cacheDir, "tmp").apply { mkdirs() }
    val env = linkedMapOf(
      "HOME" to homeDir.absolutePath,
      "TMPDIR" to tmpDir.absolutePath,
      "TEMP" to tmpDir.absolutePath,
      "TMP" to tmpDir.absolutePath,
      "PWD" to cwd,
      "PATH" to "/system/bin:/system/xbin",
      "LD_LIBRARY_PATH" to nativeLibDir,
      "JARVIS_NATIVE_LIB" to nativeLibDir,
      "JARVIS_PI_CLI" to piCliFile.absolutePath,
      "JARVIS_PI_DIR" to piExtractDir.absolutePath,
      "JARVIS_ASH_INIT" to ashInitFile.absolutePath,
      "JARVIS_WEB_EXT" to jarvisWebExtFile.absolutePath,
      "ENV" to ashInitFile.absolutePath,
      "SHELL" to File(nativeLibDir, "libbusybox.so").absolutePath,
      "TERM" to "xterm-256color",
      "COLORTERM" to "truecolor",
      "LANG" to "C.UTF-8",
      "LC_ALL" to "C.UTF-8",
      "SSL_CERT_FILE" to caCertFile.absolutePath,
      "NODE_EXTRA_CA_CERTS" to caCertFile.absolutePath,
      "GIT_SSL_CAINFO" to caCertFile.absolutePath,
      "GIT_EXEC_PATH" to nativeLibDir,
      "PI_CODING_AGENT_DIR" to piAgentConfigDir.absolutePath,
      "PI_OFFLINE" to "0",
      "PS1" to "\\u@jarvis:\\w\\$ ",
    )
    env.putAll(extra)
    return env
  }

  private fun ensureSupportFiles() {
    runtimeDir.mkdirs()
    workspaceRootDir.mkdirs()
    piAgentConfigDir.mkdirs()
    File(piAgentConfigDir, "skills").mkdirs()
    File(piAgentConfigDir, "prompts").mkdirs()
    File(piAgentConfigDir, "extensions").mkdirs()

    val defaultProject = File(workspaceRootDir, "my-project")
    if (workspaceRootDir.listFiles().isNullOrEmpty()) {
      defaultProject.mkdirs()
      val readme = File(defaultProject, "README.md")
      if (!readme.exists()) {
        readme.writeText("# my-project\n\nCreated in Jarvis Pi Agent.\n")
      }
    }

    val globalAgents = File(piAgentConfigDir, "AGENTS.md")
    if (!globalAgents.exists()) {
      globalAgents.writeText(
        "# Jarvis Pi Coding Agent\n\n" +
          "You are running inside Jarvis on Android using the official unmodified Pi Coding Agent.\n" +
          "Shell tools (`node`, `pi`, `git`, `rg`, `ls`, `cat`, etc.) execute through W^X-safe nativeLibraryDir functions.\n"
      )
    }

    // Copy CA bundle
    if (!caCertFile.exists() || caCertFile.length() == 0L) {
      try {
        reactContext.assets.open(CACERT_ASSET).use { input ->
          FileOutputStream(caCertFile).use { output -> input.copyTo(output) }
        }
      } catch (_: Exception) {
        // Optional asset; system CAs may still work for plain local HTTP
      }
    }

    // Copy jarvis-web extension
    jarvisWebExtFile.parentFile?.mkdirs()
    try {
      reactContext.assets.open(PI_EXTENSION_ASSET).use { input ->
        FileOutputStream(jarvisWebExtFile).use { output -> input.copyTo(output) }
      }
    } catch (_: Exception) {
      // Extension copy failure shouldn't crash core Pi
    }

    // Write NON-EXECUTABLE shell init file defining W^X-safe POSIX functions.
    // This file is ONLY sourced via `ENV` / `. "$JARVIS_ASH_INIT"` — never execve()'d!
    val sb = StringBuilder()
    sb.append("# Jarvis W^X-safe shell functions (sourced via ENV, never executed directly)\n")
    sb.append("node() { \"\$JARVIS_NATIVE_LIB/libnode.so\" \"\$@\"; }\n")
    sb.append("pi() { \"\$JARVIS_NATIVE_LIB/libnode.so\" --max-old-space-size=256 \"\$JARVIS_PI_CLI\" \"\$@\"; }\n")
    sb.append("git() { \"\$JARVIS_NATIVE_LIB/libgit.so\" \"\$@\"; }\n")
    sb.append("rg() { \"\$JARVIS_NATIVE_LIB/librg.so\" \"\$@\"; }\n")
    sb.append("busybox() { \"\$JARVIS_NATIVE_LIB/libbusybox.so\" \"\$@\"; }\n")
    for (applet in BUSYBOX_APPLETS) {
      if (applet == "sh" || applet == "ash") {
        sb.append("$applet() { \"\$JARVIS_NATIVE_LIB/libbusybox.so\" $applet \"\$@\"; }\n")
      } else {
        sb.append("$applet() { \"\$JARVIS_NATIVE_LIB/libbusybox.so\" $applet \"\$@\"; }\n")
      }
    }
    ashInitFile.writeText(sb.toString())
  }

  private fun ensurePiBundleExtracted() {
    ensureSupportFiles()
    val stampFile = File(piExtractDir, ".jarvis-stamp")
    if (piCliFile.exists() && stampFile.exists() && stampFile.readText().trim() == PI_BUNDLE_VERSION) {
      return
    }

    val stagingDir = File(filesDir, "pi-agent-staging-${System.currentTimeMillis()}")
    stagingDir.mkdirs()
    try {
      reactContext.assets.open(PI_BUNDLE_ASSET).use { raw ->
        val buffered = BufferedInputStream(raw, 64 * 1024)
        buffered.mark(2)
        val b1 = buffered.read()
        val b2 = buffered.read()
        buffered.reset()
        val tarStream: InputStream = if (b1 == 0x1f && b2 == 0x8b) {
          GZIPInputStream(buffered, 64 * 1024)
        } else {
          // Handle aapt2 edge case where .gz was pre-decompressed
          buffered
        }
        extractTar(tarStream, stagingDir)
      }
      File(stagingDir, ".jarvis-stamp").writeText(PI_BUNDLE_VERSION)
      val stagedCli = File(stagingDir, PI_CLI_REL)
      if (!stagedCli.exists()) {
        throw IllegalStateException("Extracted Pi bundle missing $PI_CLI_REL")
      }
      if (piExtractDir.exists()) {
        val oldDir = File(filesDir, "pi-agent-old-${System.currentTimeMillis()}")
        if (piExtractDir.renameTo(oldDir)) {
          oldDir.deleteRecursively()
        } else {
          piExtractDir.deleteRecursively()
        }
      }
      if (!stagingDir.renameTo(piExtractDir)) {
        stagingDir.copyRecursively(piExtractDir, overwrite = true)
        stagingDir.deleteRecursively()
      }
    } catch (e: Exception) {
      stagingDir.deleteRecursively()
      throw e
    }
  }

  /**
   * Minimal, safe pure-Java POSIX/USTAR tar extractor supporting regular files,
   * directories, symlinks, GNU LongName ('L'), and PAX extended path headers ('x'/'g').
   */
  private fun extractTar(input: InputStream, destRoot: File) {
    val rootCanon = destRoot.canonicalPath
    val header = ByteArray(512)
    val copyBuf = ByteArray(64 * 1024)
    var nextLongName: String? = null
    var nextPaxPath: String? = null

    fun readFully(buf: ByteArray, offset: Int, len: Int): Int {
      var read = 0
      while (read < len) {
        val n = input.read(buf, offset + read, len - read)
        if (n <= 0) break
        read += n
      }
      return read
    }

    fun parseOctal(buf: ByteArray, off: Int, len: Int): Long {
      var end = off + len
      var start = off
      while (start < end && (buf[start].toInt() == 0x20 || buf[start].toInt() == 0)) start++
      while (end > start && (buf[end - 1].toInt() == 0x20 || buf[end - 1].toInt() == 0)) end--
      var value = 0L
      for (i in start until end) {
        val c = buf[i].toInt().toChar()
        if (c in '0'..'7') {
          value = (value shl 3) or (c - '0').toLong()
        } else {
          break
        }
      }
      return value
    }

    fun parseCString(buf: ByteArray, off: Int, len: Int): String {
      var end = off
      while (end < off + len && buf[end].toInt() != 0) end++
      return String(buf, off, end - off, StandardCharsets.UTF_8)
    }

    fun drainPadding(size: Long) {
      val rem = (512L - (size % 512L)) % 512L
      var left = rem
      while (left > 0) {
        val toRead = minOf(left, copyBuf.size.toLong()).toInt()
        val n = input.read(copyBuf, 0, toRead)
        if (n <= 0) break
        left -= n
      }
    }

    while (true) {
      val n = readFully(header, 0, 512)
      if (n < 512) break
      if (header.all { it.toInt() == 0 }) break

      val rawName = parseCString(header, 0, 100)
      val size = parseOctal(header, 124, 12)
      val typeFlag = header[156].toInt().toChar()
      val linkName = parseCString(header, 157, 100)
      val prefix = parseCString(header, 345, 155)

      if (typeFlag == 'L') {
        val data = ByteArray(size.toInt())
        readFully(data, 0, data.size)
        drainPadding(size)
        nextLongName = String(data, StandardCharsets.UTF_8).trimEnd('\u0000', '\n')
        continue
      }
      if (typeFlag == 'x' || typeFlag == 'g') {
        val data = ByteArray(size.toInt())
        readFully(data, 0, data.size)
        drainPadding(size)
        if (typeFlag == 'x') {
          val text = String(data, StandardCharsets.UTF_8)
          val match = Regex("\\d+ path=([^\\n]+)\\n").find(text)
          if (match != null) {
            nextPaxPath = match.groupValues[1]
          }
        }
        continue
      }

      val entryName = nextPaxPath ?: nextLongName ?: if (prefix.isNotEmpty()) "$prefix/$rawName" else rawName
      nextLongName = null
      nextPaxPath = null

      val cleanName = entryName.trimStart('/').removePrefix("./")
      if (cleanName.isEmpty() || cleanName == ".") {
        if (size > 0) drainPadding(size)
        continue
      }

      val target = File(destRoot, cleanName)
      val targetCanon = target.canonicalPath
      if (targetCanon != rootCanon && !targetCanon.startsWith(rootCanon + File.separator)) {
        if (size > 0) drainPadding(size)
        continue
      }

      when (typeFlag) {
        '5' -> target.mkdirs()
        '2' -> {
          target.parentFile?.mkdirs()
          if (target.exists()) target.delete()
          try {
            Os.symlink(linkName, target.absolutePath)
          } catch (_: Exception) {
            // Skip unsupported symlink cleanly
          }
          if (size > 0) drainPadding(size)
        }
        '0', '\u0000' -> {
          target.parentFile?.mkdirs()
          BufferedOutputStream(FileOutputStream(target), 64 * 1024).use { out ->
            var remaining = size
            while (remaining > 0) {
              val chunk = minOf(remaining, copyBuf.size.toLong()).toInt()
              val r = input.read(copyBuf, 0, chunk)
              if (r <= 0) break
              out.write(copyBuf, 0, r)
              remaining -= r
            }
          }
          drainPadding(size)
        }
        else -> {
          if (size > 0) drainPadding(size)
        }
      }
    }
  }

  @ReactMethod
  fun getRuntimeStatus(promise: Promise) {
    ioExecutor.execute {
      try {
        ensureSupportFiles()
        val libNode = File(nativeLibDir, "libnode.so")
        val libBusybox = File(nativeLibDir, "libbusybox.so")
        val libGit = File(nativeLibDir, "libgit.so")
        val libRg = File(nativeLibDir, "librg.so")
        val stampFile = File(piExtractDir, ".jarvis-stamp")
        val map = Arguments.createMap().apply {
          putString("nativeLibDir", nativeLibDir)
          putString("workspaceRoot", workspaceRootDir.absolutePath)
          putString("piConfigDir", piAgentConfigDir.absolutePath)
          putBoolean("piExtracted", piCliFile.exists())
          putString("piVersion", if (stampFile.exists()) stampFile.readText().trim() else "")
          putBoolean("hasNode", libNode.exists())
          putBoolean("hasBusybox", libBusybox.exists())
          putBoolean("hasGit", libGit.exists())
          putBoolean("hasRg", libRg.exists())
          putBoolean("hasJarvisWeb", jarvisWebExtFile.exists())
          putBoolean("rpcRunning", piProcess?.isAlive == true)
          putBoolean("terminalRunning", ptyMasterFd >= 0 && ptyPid > 0)
        }
        promise.resolve(map)
      } catch (e: Exception) {
        promise.reject("RUNTIME_STATUS_ERROR", e.message, e)
      }
    }
  }

  @ReactMethod
  fun ensureRuntime(promise: Promise) {
    ioExecutor.execute {
      try {
        ensurePiBundleExtracted()
        val map = Arguments.createMap().apply {
          putBoolean("ready", piCliFile.exists())
          putString("piCliPath", piCliFile.absolutePath)
          putString("workspaceRoot", workspaceRootDir.absolutePath)
          putString("piConfigDir", piAgentConfigDir.absolutePath)
        }
        promise.resolve(map)
      } catch (e: Exception) {
        promise.reject("RUNTIME_EXTRACT_ERROR", e.message, e)
      }
    }
  }

  /**
   * Executes real on-device W^X self-tests for ash, node, pi, git, and rg directly
   * from nativeLibraryDir without any executable files in /data/user/0/.../files/.
   */
  @ReactMethod
  fun runWxSelfTest(promise: Promise) {
    ioExecutor.execute {
      try {
        ensurePiBundleExtracted()
        val busybox = File(nativeLibDir, "libbusybox.so")
        assertInNativeLibDir(busybox)
        val cmd = ". \"\$JARVIS_ASH_INIT\" && " +
          "echo \"ash=OK\" && " +
          "echo \"node=\$(node -v)\" && " +
          "echo \"pi=\$(pi --version)\" && " +
          "echo \"git=\$(git --version)\" && " +
          "echo \"rg=\$(rg --version | head -n 1)\" && " +
          "echo \"ls=\$(ls -d .)\""
        val pb = ProcessBuilder(busybox.absolutePath, "ash", "-c", cmd)
        pb.directory(workspaceRootDir)
        pb.redirectErrorStream(true)
        pb.environment().putAll(buildShellEnvMap(workspaceRootDir.absolutePath))
        val proc = pb.start()
        val output = proc.inputStream.bufferedReader().readText()
        val exitCode = proc.waitFor()
        val res = Arguments.createMap().apply {
          putInt("exitCode", exitCode)
          putString("output", output.trim())
          putBoolean("ok", exitCode == 0)
        }
        promise.resolve(res)
      } catch (e: Exception) {
        promise.reject("WX_SELFTEST_ERROR", e.message, e)
      }
    }
  }

  private fun writeModelsJson(
    bridgeUrl: String,
    apiKey: String?,
    modelId: String,
    extraProvidersJson: String?,
  ) {
    val modelsFile = File(piAgentConfigDir, "models.json")
    val root = if (modelsFile.exists()) {
      try {
        JSONObject(modelsFile.readText())
      } catch (_: Exception) {
        JSONObject()
      }
    } else {
      JSONObject()
    }
    val providers = root.optJSONObject("providers") ?: JSONObject()

    // Always keep jarvis-local wired to PocketPal's active llama.rn bridge.
    val localProvider = JSONObject().apply {
      put("baseUrl", bridgeUrl)
      put("api", "openai-completions")
      put("apiKey", if (apiKey.isNullOrBlank()) "jarvis-local" else apiKey)
      put(
        "models",
        JSONArray().put(
          JSONObject().apply {
            put("id", modelId)
            put("name", "Jarvis Local ($modelId)")
            put("reasoning", true)
            put("input", JSONArray().put("text"))
            put(
              "cost",
              JSONObject().apply {
                put("input", 0)
                put("output", 0)
                put("cacheRead", 0)
                put("cacheWrite", 0)
              },
            )
            put("contextWindow", 16384)
            put("maxTokens", 4096)
          },
        ),
      )
    }
    providers.put("jarvis-local", localProvider)

    if (!extraProvidersJson.isNullOrBlank()) {
      try {
        val extras = JSONObject(extraProvidersJson)
        val keys = extras.keys()
        while (keys.hasNext()) {
          val k = keys.next()
          if (k != "jarvis-local") {
            providers.put(k, extras.get(k))
          }
        }
      } catch (_: Exception) {
        // Ignore malformed optional extra providers
      }
    }

    root.put("providers", providers)
    modelsFile.writeText(root.toString(2))
  }

  @ReactMethod
  fun startPiRpc(options: ReadableMap, promise: Promise) {
    ioExecutor.execute {
      try {
        ensurePiBundleExtracted()
        stopPiRpcInternal()

        val projectDirStr = if (options.hasKey("projectDir")) options.getString("projectDir") else null
        val projectDir = if (!projectDirStr.isNullOrBlank()) File(projectDirStr) else File(workspaceRootDir, "my-project")
        projectDir.mkdirs()

        val bridgeUrl = options.getString("bridgeUrl") ?: "http://127.0.0.1:8080/v1"
        val apiKey = if (options.hasKey("apiKey") && !options.isNull("apiKey")) options.getString("apiKey") else null
        val modelId = options.getString("modelId") ?: "jarvis-local"
        val provider = if (options.hasKey("provider") && !options.isNull("provider")) options.getString("provider")!! else "jarvis-local"
        val enableWeb = !options.hasKey("enableWeb") || options.getBoolean("enableWeb")
        val offlineOnly = options.hasKey("offlineOnly") && options.getBoolean("offlineOnly")
        val extraProviders = if (options.hasKey("extraProvidersJson") && !options.isNull("extraProvidersJson")) {
          options.getString("extraProvidersJson")
        } else {
          null
        }

        if (provider == "jarvis-local") {
          writeModelsJson(bridgeUrl, apiKey, modelId, extraProviders)
        }

        val nodeBin = File(nativeLibDir, "libnode.so")
        assertInNativeLibDir(nodeBin)

        val cmd = mutableListOf(
          nodeBin.absolutePath,
          "--max-old-space-size=256",
          piCliFile.absolutePath,
          "--mode", "rpc",
          "--provider", provider,
          "--model", modelId,
        )
        if (enableWeb && !offlineOnly && jarvisWebExtFile.exists()) {
          cmd.add("--extension")
          cmd.add(jarvisWebExtFile.absolutePath)
        }

        val pb = ProcessBuilder(cmd)
        pb.directory(projectDir)
        pb.environment().putAll(
          buildShellEnvMap(
            projectDir.absolutePath,
            mapOf(
              "PI_OFFLINE" to if (offlineOnly) "1" else "0",
              "JARVIS_WEB_ENABLED" to if (enableWeb && !offlineOnly) "1" else "0",
            ),
          ),
        )

        val proc = pb.start()
        piProcess = proc
        piStdinWriter = OutputStreamWriter(proc.outputStream, StandardCharsets.UTF_8)
        synchronized(piStderrRing) { piStderrRing.clear() }

        // Stdout JSONL reader thread
        ioExecutor.execute {
          try {
            BufferedReader(InputStreamReader(proc.inputStream, StandardCharsets.UTF_8), 32 * 1024).use { reader ->
              while (true) {
                val line = reader.readLine() ?: break
                if (line.isNotEmpty()) {
                  val evt = Arguments.createMap().apply { putString("line", line) }
                  emitEvent(EVENT_RPC, evt)
                }
              }
            }
          } catch (_: Exception) {
            // Stream closed on process exit
          }
        }

        // Stderr reader thread
        ioExecutor.execute {
          try {
            BufferedReader(InputStreamReader(proc.errorStream, StandardCharsets.UTF_8), 8 * 1024).use { reader ->
              while (true) {
                val line = reader.readLine() ?: break
                synchronized(piStderrRing) {
                  if (piStderrRing.size >= MAX_STDERR_LINES) piStderrRing.removeFirst()
                  piStderrRing.addLast(line)
                }
                val evt = Arguments.createMap().apply { putString("line", line) }
                emitEvent(EVENT_RPC_STDERR, evt)
              }
            }
          } catch (_: Exception) {
            // Ignore stream close
          }
        }

        // Exit watcher thread
        ioExecutor.execute {
          val code = try {
            proc.waitFor()
          } catch (_: InterruptedException) {
            -1
          }
          if (piProcess === proc) {
            piProcess = null
            piStdinWriter = null
          }
          val tail = synchronized(piStderrRing) { piStderrRing.joinToString("\n") }
          val evt = Arguments.createMap().apply {
            putInt("exitCode", code)
            putString("stderrTail", tail)
          }
          emitEvent(EVENT_RPC_EXIT, evt)
        }

        val res = Arguments.createMap().apply {
          putBoolean("started", true)
          putString("projectDir", projectDir.absolutePath)
          putString("provider", provider)
          putString("modelId", modelId)
        }
        promise.resolve(res)
      } catch (e: Exception) {
        promise.reject("PI_RPC_START_ERROR", e.message, e)
      }
    }
  }

  @ReactMethod
  fun sendPiRpc(jsonLine: String, promise: Promise) {
    ioExecutor.execute {
      try {
        val writer = piStdinWriter ?: throw IllegalStateException("Pi RPC is not running")
        synchronized(writer) {
          writer.write(jsonLine.replace("\r", ""))
          writer.write("\n")
          writer.flush()
        }
        promise.resolve(true)
      } catch (e: Exception) {
        promise.reject("PI_RPC_SEND_ERROR", e.message, e)
      }
    }
  }

  private fun stopPiRpcInternal() {
    val proc = piProcess
    piProcess = null
    try {
      piStdinWriter?.close()
    } catch (_: Exception) {}
    piStdinWriter = null
    if (proc != null && proc.isAlive) {
      proc.destroy()
      try {
        Thread.sleep(150)
      } catch (_: InterruptedException) {}
      if (proc.isAlive) {
        proc.destroyForcibly()
      }
    }
  }

  @ReactMethod
  fun stopPiRpc(promise: Promise) {
    ioExecutor.execute {
      stopPiRpcInternal()
      promise.resolve(true)
    }
  }

  // ---- Interactive POSIX PTY Terminal (W^X-safe BusyBox ash) ----

  @ReactMethod
  fun startTerminal(cwd: String?, rows: Int, cols: Int, promise: Promise) {
    ioExecutor.execute {
      try {
        ensurePiBundleExtracted()
        stopTerminalInternal()

        val busybox = File(nativeLibDir, "libbusybox.so")
        assertInNativeLibDir(busybox)

        val workDir = if (!cwd.isNullOrBlank() && File(cwd).isDirectory) {
          File(cwd)
        } else {
          workspaceRootDir.apply { mkdirs() }
        }

        val envMap = buildShellEnvMap(workDir.absolutePath)
        val envp = envMap.entries.map { "${it.key}=${it.value}" }.toTypedArray()
        val argv = arrayOf("ash", "-i")

        val spawned = JarvisPty.nativeSpawn(
          busybox.absolutePath,
          argv,
          envp,
          workDir.absolutePath,
          if (rows > 0) rows else 24,
          if (cols > 0) cols else 80,
        )
        val masterFd = spawned[0]
        val pid = spawned[1]
        ptyMasterFd = masterFd
        ptyPid = pid

        ioExecutor.execute {
          try {
            while (ptyMasterFd == masterFd) {
              val chunk = JarvisPty.nativeRead(masterFd, 8192) ?: break
              val text = String(chunk, StandardCharsets.UTF_8)
              val evt = Arguments.createMap().apply { putString("data", text) }
              emitEvent(EVENT_TERM_DATA, evt)
            }
          } catch (_: Exception) {
          } finally {
            val status = JarvisPty.nativeWaitPid(pid, false)
            if (ptyMasterFd == masterFd) {
              ptyMasterFd = -1
              ptyPid = -1
              JarvisPty.nativeClose(masterFd)
            }
            val evt = Arguments.createMap().apply { putInt("exitCode", status) }
            emitEvent(EVENT_TERM_EXIT, evt)
          }
        }

        val res = Arguments.createMap().apply {
          putBoolean("started", true)
          putInt("pid", pid)
          putString("cwd", workDir.absolutePath)
        }
        promise.resolve(res)
      } catch (e: Exception) {
        promise.reject("TERMINAL_START_ERROR", e.message, e)
      }
    }
  }

  @ReactMethod
  fun writeTerminal(data: String, promise: Promise) {
    val fd = ptyMasterFd
    if (fd < 0) {
      promise.resolve(false)
      return
    }
    ioExecutor.execute {
      try {
        JarvisPty.nativeWrite(fd, data.toByteArray(StandardCharsets.UTF_8))
        promise.resolve(true)
      } catch (e: Exception) {
        promise.reject("TERMINAL_WRITE_ERROR", e.message, e)
      }
    }
  }

  @ReactMethod
  fun resizeTerminal(rows: Int, cols: Int, promise: Promise) {
    val fd = ptyMasterFd
    if (fd < 0) {
      promise.resolve(false)
      return
    }
    promise.resolve(JarvisPty.nativeResize(fd, rows, cols))
  }

  private fun stopTerminalInternal() {
    val fd = ptyMasterFd
    val pid = ptyPid
    ptyMasterFd = -1
    ptyPid = -1
    if (pid > 0) {
      try {
        JarvisPty.nativeKill(pid, 15) // SIGTERM
      } catch (_: Exception) {}
    }
    if (fd >= 0) {
      try {
        JarvisPty.nativeClose(fd)
      } catch (_: Exception) {}
    }
  }

  @ReactMethod
  fun stopTerminal(promise: Promise) {
    ioExecutor.execute {
      stopTerminalInternal()
      promise.resolve(true)
    }
  }

  // ---- Project & File Explorer Helpers ----

  @ReactMethod
  fun listProjects(promise: Promise) {
    ioExecutor.execute {
      try {
        ensureSupportFiles()
        val arr: WritableArray = Arguments.createArray()
        workspaceRootDir.listFiles()
          ?.filter { it.isDirectory && !it.name.startsWith(".") }
          ?.sortedBy { it.name.lowercase() }
          ?.forEach { dir ->
            arr.pushMap(
              Arguments.createMap().apply {
                putString("name", dir.name)
                putString("path", dir.absolutePath)
                putDouble("lastModified", dir.lastModified().toDouble())
              },
            )
          }
        promise.resolve(arr)
      } catch (e: Exception) {
        promise.reject("LIST_PROJECTS_ERROR", e.message, e)
      }
    }
  }

  @ReactMethod
  fun createProject(name: String, promise: Promise) {
    ioExecutor.execute {
      try {
        ensureSupportFiles()
        val clean = name.trim().replace(Regex("[^a-zA-Z0-9._-]"), "-")
        if (clean.isEmpty() || clean == "." || clean == "..") {
          throw IllegalArgumentException("Invalid project name")
        }
        val dir = File(workspaceRootDir, clean)
        dir.mkdirs()
        val readme = File(dir, "README.md")
        if (!readme.exists()) {
          readme.writeText("# $clean\n")
        }
        promise.resolve(
          Arguments.createMap().apply {
            putString("name", dir.name)
            putString("path", dir.absolutePath)
          },
        )
      } catch (e: Exception) {
        promise.reject("CREATE_PROJECT_ERROR", e.message, e)
      }
    }
  }

  @ReactMethod
  fun listDirectory(path: String, maxDepth: Int, promise: Promise) {
    ioExecutor.execute {
      try {
        val root = File(path)
        val arr = Arguments.createArray()
        fun walk(dir: File, depth: Int) {
          if (depth > maxDepth || !dir.isDirectory) return
          val entries = dir.listFiles()
            ?.filter { it.name != "node_modules" && it.name != ".git" }
            ?.sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))
            ?: return
          for (entry in entries) {
            arr.pushMap(
              Arguments.createMap().apply {
                putString("name", entry.name)
                putString("path", entry.absolutePath)
                putString("relativePath", entry.relativeTo(root).path)
                putBoolean("isDirectory", entry.isDirectory)
                putDouble("size", if (entry.isFile) entry.length().toDouble() else 0.0)
                putInt("depth", depth)
              },
            )
            if (entry.isDirectory && depth < maxDepth) {
              walk(entry, depth + 1)
            }
          }
        }
        walk(root, 0)
        promise.resolve(arr)
      } catch (e: Exception) {
        promise.reject("LIST_DIR_ERROR", e.message, e)
      }
    }
  }

  @ReactMethod
  fun readFile(path: String, promise: Promise) {
    ioExecutor.execute {
      try {
        val file = File(path)
        if (!file.exists() || !file.isFile) {
          throw IllegalArgumentException("File not found: $path")
        }
        val content = if (file.length() > 512 * 1024) {
          FileInputStream(file).use { input ->
            val buf = ByteArray(512 * 1024)
            val n = input.read(buf)
            String(buf, 0, maxOf(0, n), StandardCharsets.UTF_8) + "\n\n... (truncated at 512 KB)"
          }
        } else {
          file.readText(StandardCharsets.UTF_8)
        }
        promise.resolve(content)
      } catch (e: Exception) {
        promise.reject("READ_FILE_ERROR", e.message, e)
      }
    }
  }

  @ReactMethod
  fun writeFile(path: String, content: String, promise: Promise) {
    ioExecutor.execute {
      try {
        val file = File(path)
        file.parentFile?.mkdirs()
        file.writeText(content, StandardCharsets.UTF_8)
        promise.resolve(true)
      } catch (e: Exception) {
        promise.reject("WRITE_FILE_ERROR", e.message, e)
      }
    }
  }

  @ReactMethod
  fun deleteEntry(path: String, promise: Promise) {
    ioExecutor.execute {
      try {
        val file = File(path)
        val ok = if (file.isDirectory) file.deleteRecursively() else file.delete()
        promise.resolve(ok)
      } catch (e: Exception) {
        promise.reject("DELETE_ENTRY_ERROR", e.message, e)
      }
    }
  }

  @ReactMethod
  fun searchFiles(projectDir: String, query: String, promise: Promise) {
    ioExecutor.execute {
      try {
        val rg = File(nativeLibDir, "librg.so")
        assertInNativeLibDir(rg)
        val dir = File(projectDir)
        val pb = ProcessBuilder(rg.absolutePath, "--files", "--hidden", "--glob", "!.git", "--glob", "!node_modules")
        pb.directory(dir)
        pb.environment()["LD_LIBRARY_PATH"] = nativeLibDir
        val proc = pb.start()
        val lines = proc.inputStream.bufferedReader().readLines()
        proc.waitFor()
        val q = query.trim().lowercase()
        val filtered = if (q.isEmpty()) lines.take(100) else lines.filter { it.lowercase().contains(q) }.take(100)
        val arr = Arguments.createArray()
        filtered.forEach { arr.pushString(it) }
        promise.resolve(arr)
      } catch (e: Exception) {
        promise.reject("SEARCH_FILES_ERROR", e.message, e)
      }
    }
  }

  @ReactMethod
  fun readConfigText(relPath: String, promise: Promise) {
    ioExecutor.execute {
      try {
        ensureSupportFiles()
        val clean = relPath.trimStart('/')
        val target = File(piAgentConfigDir, clean)
        if (!target.canonicalPath.startsWith(piAgentConfigDir.canonicalPath + File.separator)) {
          throw SecurityException("Config path escapes pi agent config dir")
        }
        promise.resolve(if (target.exists()) target.readText(StandardCharsets.UTF_8) else "")
      } catch (e: Exception) {
        promise.reject("READ_CONFIG_ERROR", e.message, e)
      }
    }
  }

  @ReactMethod
  fun writeConfigText(relPath: String, content: String, promise: Promise) {
    ioExecutor.execute {
      try {
        ensureSupportFiles()
        val clean = relPath.trimStart('/')
        val target = File(piAgentConfigDir, clean)
        if (!target.canonicalPath.startsWith(piAgentConfigDir.canonicalPath + File.separator)) {
          throw SecurityException("Config path escapes pi agent config dir")
        }
        target.parentFile?.mkdirs()
        target.writeText(content, StandardCharsets.UTF_8)
        promise.resolve(true)
      } catch (e: Exception) {
        promise.reject("WRITE_CONFIG_ERROR", e.message, e)
      }
    }
  }

  @ReactMethod
  fun listConfigEntries(subdir: String, promise: Promise) {
    ioExecutor.execute {
      try {
        ensureSupportFiles()
        val dir = File(piAgentConfigDir, subdir.trimStart('/'))
        val arr = Arguments.createArray()
        if (dir.isDirectory) {
          dir.listFiles()?.sortedBy { it.name.lowercase() }?.forEach {
            arr.pushMap(
              Arguments.createMap().apply {
                putString("name", it.name)
                putBoolean("isDirectory", it.isDirectory)
              },
            )
          }
        }
        promise.resolve(arr)
      } catch (e: Exception) {
        promise.reject("LIST_CONFIG_ERROR", e.message, e)
      }
    }
  }

  @ReactMethod
  fun exportAndShare(filename: String, content: String, mimeType: String, promise: Promise) {
    ioExecutor.execute {
      try {
        val exportDir = File(reactContext.cacheDir, "exports").apply { mkdirs() }
        val safeName = filename.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val outFile = File(exportDir, safeName)
        outFile.writeText(content, StandardCharsets.UTF_8)
        val uri = FileProvider.getUriForFile(
          reactContext,
          "${reactContext.packageName}.jarvis.fileprovider",
          outFile,
        )
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
          type = mimeType
          putExtra(Intent.EXTRA_STREAM, uri)
          addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val chooser = Intent.createChooser(shareIntent, "Export Jarvis Pi Session").apply {
          addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        reactContext.startActivity(chooser)
        promise.resolve(outFile.absolutePath)
      } catch (e: Exception) {
        promise.reject("EXPORT_ERROR", e.message, e)
      }
    }
  }
}
