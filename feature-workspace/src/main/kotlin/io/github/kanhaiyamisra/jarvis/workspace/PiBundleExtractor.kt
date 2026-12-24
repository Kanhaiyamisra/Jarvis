package io.github.kanhaiyamisra.jarvis.workspace

import android.content.Context
import android.content.res.AssetManager
import android.system.Os
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

data class PiBundlePaths(
    val piAgentDir: File,
    val piCliJs: File,
    val nodeModulesDir: File,
    val extensionsDir: File,
    val webExtensionEntry: File,
    val deviceToolsExtensionEntry: File
)

/**
 * Atomically extracts the bundled unmodified `@earendil-works/pi-coding-agent` archive
 * and copies official Jarvis Pi extensions into app-private storage, version-stamped.
 */
class PiBundleExtractor(
    private val filesDir: File,
    private val openBundleAsset: () -> InputStream,
    private val extensionAssetCopier: (File) -> Unit,
    private val busyBoxBinary: File? = null
) {
    val piAgentDir: File get() = File(filesDir, "pi-agent")
    val extensionsDir: File get() = File(filesDir, "pi-extensions")
    private val piVersionFile: File get() = File(piAgentDir, VERSION_STAMP_FILE)
    private val extVersionFile: File get() = File(extensionsDir, EXT_VERSION_STAMP_FILE)

    fun resolvePaths(): PiBundlePaths {
        val cliBundle = File(piAgentDir, "node_modules/@earendil-works/pi-coding-agent/dist/bundle/cli.js")
        val cliFallback = File(piAgentDir, "node_modules/@earendil-works/pi-coding-agent/dist/cli.js")
        return PiBundlePaths(
            piAgentDir = piAgentDir,
            piCliJs = if (cliBundle.exists()) cliBundle else cliFallback,
            nodeModulesDir = File(piAgentDir, "node_modules"),
            extensionsDir = extensionsDir,
            webExtensionEntry = File(extensionsDir, "jarvis-web/index.mjs"),
            deviceToolsExtensionEntry = File(extensionsDir, "jarvis-device-tools/index.mjs")
        )
    }

    fun isUpToDate(): Boolean {
        val piReady = piVersionFile.exists() &&
            piVersionFile.readText(StandardCharsets.UTF_8).trim() == PI_VERSION &&
            File(piAgentDir, "node_modules/@earendil-works/pi-coding-agent/dist/bundle/cli.js").exists()
        val extReady = extVersionFile.exists() &&
            extVersionFile.readText(StandardCharsets.UTF_8).trim() == EXTENSIONS_VERSION &&
            File(extensionsDir, "jarvis-web/index.mjs").exists() &&
            File(extensionsDir, "jarvis-device-tools/index.mjs").exists()
        return piReady && extReady
    }

    suspend fun ensureExtracted(force: Boolean = false): Result<PiBundlePaths> =
        withContext(Dispatchers.IO) {
            runCatching {
                if (!force && isUpToDate()) {
                    return@runCatching resolvePaths()
                }
                extractPiArchiveAtomic()
                copyExtensionsAtomic()
                resolvePaths()
            }
        }

    private fun extractPiArchiveAtomic() {
        val parent = piAgentDir.parentFile ?: filesDir
        parent.mkdirs()
        val staging = File(parent, "pi-agent.staging-${System.currentTimeMillis()}")
        val backup = File(parent, "pi-agent.backup-${System.currentTimeMillis()}")
        staging.deleteRecursively()
        staging.mkdirs()

        try {
            val extractedWithBusyBox = tryExtractWithBusyBox(staging)
            if (!extractedWithBusyBox) {
                openBundleAsset().use { raw ->
                    val buffered = BufferedInputStream(raw, 16 * 1024)
                    buffered.mark(4)
                    val b0 = buffered.read()
                    val b1 = buffered.read()
                    buffered.reset()
                    val isGzip = (b0 == 0x1F && b1 == 0x8B)
                    if (isGzip) {
                        extractTarGz(buffered, staging)
                    } else {
                        extractRawTar(buffered, staging)
                    }
                }
            }
            File(staging, VERSION_STAMP_FILE).writeText(PI_VERSION, StandardCharsets.UTF_8)

            val cliCheck = File(
                staging,
                "node_modules/@earendil-works/pi-coding-agent/dist/bundle/cli.js"
            )
            val cliFallback = File(
                staging,
                "node_modules/@earendil-works/pi-coding-agent/dist/cli.js"
            )
            if (!cliCheck.exists() && !cliFallback.exists()) {
                throw IllegalStateException("Extracted Pi archive is missing cli.js entry point")
            }

            if (piAgentDir.exists() && !piAgentDir.renameTo(backup)) {
                piAgentDir.deleteRecursively()
            }
            if (!staging.renameTo(piAgentDir)) {
                // Roll back backup if rename failed
                if (backup.exists() && !piAgentDir.exists()) {
                    backup.renameTo(piAgentDir)
                }
                throw IllegalStateException("Failed to move staged pi-agent into place")
            }
            backup.deleteRecursively()
        } catch (e: Exception) {
            staging.deleteRecursively()
            throw e
        }
    }

    private fun tryExtractWithBusyBox(stagingDir: File): Boolean {
        val bb = busyBoxBinary ?: return false
        if (!bb.exists() || !bb.canExecute()) return false

        // Always invoke BusyBox via a `busybox` or `tar` symlink (or C++ explicit argv[0]) — never `libbusybox.so`!
        val binShim = File(filesDir, "runtime/bin/busybox")
        val tarExec = if (binShim.exists()) binShim else return false

        val tempTar = File(filesDir, ".pi-agent-tmp-${System.currentTimeMillis()}.tar.gz")
        return try {
            val isGzip: Boolean
            openBundleAsset().use { input ->
                val bis = BufferedInputStream(input, 16 * 1024)
                bis.mark(4)
                val b0 = bis.read()
                val b1 = bis.read()
                bis.reset()
                isGzip = (b0 == 0x1F && b1 == 0x8B)
                tempTar.outputStream().use { output -> bis.copyTo(output) }
            }
            val tarFlag = if (isGzip) "-xzf" else "-xf"
            val proc = ProcessBuilder(
                tarExec.absolutePath,
                "tar",
                tarFlag,
                tempTar.absolutePath,
                "-C",
                stagingDir.absolutePath
            )
                .redirectErrorStream(true)
                .start()
            val finished = proc.waitFor(120, TimeUnit.SECONDS)
            if (!finished) {
                proc.destroyForcibly()
                false
            } else {
                val ok = proc.exitValue() == 0
                if (!ok) {
                    stagingDir.deleteRecursively()
                    stagingDir.mkdirs()
                }
                ok
            }
        } catch (_: Exception) {
            stagingDir.deleteRecursively()
            stagingDir.mkdirs()
            false
        } finally {
            tempTar.delete()
        }
    }

    private fun copyExtensionsAtomic() {
        val parent = extensionsDir.parentFile ?: filesDir
        parent.mkdirs()
        val staging = File(parent, "pi-extensions.staging-${System.currentTimeMillis()}")
        val backup = File(parent, "pi-extensions.backup-${System.currentTimeMillis()}")
        staging.deleteRecursively()
        staging.mkdirs()

        try {
            extensionAssetCopier(staging)
            File(staging, EXT_VERSION_STAMP_FILE).writeText(EXTENSIONS_VERSION, StandardCharsets.UTF_8)
            if (extensionsDir.exists() && !extensionsDir.renameTo(backup)) {
                extensionsDir.deleteRecursively()
            }
            if (!staging.renameTo(extensionsDir)) {
                if (backup.exists() && !extensionsDir.exists()) {
                    backup.renameTo(extensionsDir)
                }
                throw IllegalStateException("Failed to move staged pi-extensions into place")
            }
            backup.deleteRecursively()
        } catch (e: Exception) {
            staging.deleteRecursively()
            throw e
        }
    }

    companion object {
        const val PI_VERSION = "1.11.0"
        const val EXTENSIONS_VERSION = "1.11.0-jarvis-ext-1"
        const val BUNDLE_ASSET_PATH = "pi-bundle/pi-agent.tar.gz"
        const val BUNDLE_ASSET_FALLBACK_PATH = "pi-bundle/pi-agent.tar"
        const val EXTENSIONS_ASSET_DIR = "pi-extensions"
        private const val VERSION_STAMP_FILE = ".jarvis-pi-version"
        private const val EXT_VERSION_STAMP_FILE = ".jarvis-ext-version"
        private const val TAR_BLOCK_SIZE = 512

        fun fromContext(context: Context, busyBoxBinary: File? = null): PiBundleExtractor {
            val assets = context.assets
            val defaultBb = busyBoxBinary
                ?: File(context.applicationInfo.nativeLibraryDir, "libbusybox.so").takeIf { it.exists() }
            return PiBundleExtractor(
                filesDir = context.filesDir,
                openBundleAsset = {
                    runCatching { assets.open(BUNDLE_ASSET_PATH) }
                        .getOrElse { assets.open(BUNDLE_ASSET_FALLBACK_PATH) }
                },
                extensionAssetCopier = { destRoot ->
                    copyAssetTree(assets, EXTENSIONS_ASSET_DIR, destRoot)
                },
                busyBoxBinary = defaultBb
            )
        }

        private fun copyAssetTree(assets: AssetManager, assetPath: String, dest: File) {
            val children = assets.list(assetPath).orEmpty()
            if (children.isEmpty()) {
                dest.parentFile?.mkdirs()
                assets.open(assetPath).use { input ->
                    dest.outputStream().use { output -> input.copyTo(output) }
                }
            } else {
                dest.mkdirs()
                for (child in children) {
                    copyAssetTree(assets, "$assetPath/$child", File(dest, child))
                }
            }
        }

        /**
         * Pure-Java streaming `.tar.gz` extractor supporting POSIX/USTAR prefix,
         * GNU LongName/LongLink, PAX headers, symlinks, executable mode bits, and strict zip-slip checks.
         */
        fun extractTarGz(gzipInputStream: InputStream, targetDir: File) {
            GZIPInputStream(BufferedInputStream(gzipInputStream)).use { tar ->
                extractRawTar(tar, targetDir)
            }
        }

        fun extractRawTar(tarInputStream: InputStream, targetDir: File) {
            targetDir.mkdirs()
            val canonicalRoot = targetDir.canonicalFile.toPath().normalize()
            val header = ByteArray(TAR_BLOCK_SIZE)
            val buffer = ByteArray(16 * 1024)

            var gnuLongName: String? = null
            var gnuLongLink: String? = null
            var paxPath: String? = null
            var paxLinkPath: String? = null

            BufferedInputStream(tarInputStream).use { tar ->
                while (true) {
                    val read = readFullyOrEof(tar, header, TAR_BLOCK_SIZE)
                    if (read == 0 || isAllZero(header)) break
                    if (read < TAR_BLOCK_SIZE) {
                        throw IllegalStateException("Truncated tar header ($read bytes)")
                    }

                    val rawName = readTarString(header, 0, 100)
                    val mode = readTarOctal(header, 100, 8).toInt()
                    val size = readTarOctal(header, 124, 12)
                    val typeFlag = header[156].toInt().toChar()
                    val rawLinkName = readTarString(header, 157, 100)
                    val magic = readTarString(header, 257, 6)
                    val prefix = if (magic.startsWith("ustar")) readTarString(header, 345, 155) else ""

                    val computedName = when {
                        paxPath != null -> paxPath!!
                        gnuLongName != null -> gnuLongName!!
                        prefix.isNotEmpty() -> "$prefix/$rawName"
                        else -> rawName
                    }
                    val computedLink = paxLinkPath ?: gnuLongLink ?: rawLinkName

                    when (typeFlag) {
                        'L' -> {
                            gnuLongName = readEntryBytes(tar, size).toString(StandardCharsets.UTF_8).trimEnd('\u0000', '\n')
                            skipPadding(tar, size)
                            continue
                        }
                        'K' -> {
                            gnuLongLink = readEntryBytes(tar, size).toString(StandardCharsets.UTF_8).trimEnd('\u0000', '\n')
                            skipPadding(tar, size)
                            continue
                        }
                        'x', 'g' -> {
                            val paxText = readEntryBytes(tar, size).toString(StandardCharsets.UTF_8)
                            skipPadding(tar, size)
                            val paxMap = parsePaxRecords(paxText)
                            if (typeFlag == 'x') {
                                paxPath = paxMap["path"] ?: paxPath
                                paxLinkPath = paxMap["linkpath"] ?: paxLinkPath
                            }
                            continue
                        }
                    }

                    // Consume per-entry overrides
                    gnuLongName = null
                    gnuLongLink = null
                    paxPath = null
                    paxLinkPath = null

                    var normalizedRel = computedName.replace('\\', '/').trimEnd('/')
                    while (normalizedRel.startsWith("./")) {
                        normalizedRel = normalizedRel.removePrefix("./")
                    }
                    normalizedRel = normalizedRel.trimStart('/')
                    if (normalizedRel.isEmpty() || normalizedRel == ".") {
                        skipBytesExact(tar, size)
                        skipPadding(tar, size)
                        continue
                    }

                    if (normalizedRel.split('/').any { it == ".." }) {
                        skipBytesExact(tar, size)
                        skipPadding(tar, size)
                        throw SecurityException("Blocked zip-slip tar entry: $computedName")
                    }

                    val outFile = File(targetDir, normalizedRel)
                    val resolvedPath = outFile.canonicalFile.toPath().normalize()
                    if (!resolvedPath.startsWith(canonicalRoot)) {
                        skipBytesExact(tar, size)
                        skipPadding(tar, size)
                        throw SecurityException("Blocked zip-slip tar entry: $computedName")
                    }

                    when (typeFlag) {
                        '5' -> {
                            outFile.mkdirs()
                            skipBytesExact(tar, size)
                            skipPadding(tar, size)
                        }
                        '2' -> {
                            outFile.parentFile?.mkdirs()
                            if (outFile.exists() || isSymlink(outFile)) outFile.delete()
                            createSymlinkSafe(computedLink, outFile)
                            skipBytesExact(tar, size)
                            skipPadding(tar, size)
                        }
                        '\u0000', '0' -> {
                            outFile.parentFile?.mkdirs()
                            outFile.outputStream().use { output ->
                                var remaining = size
                                while (remaining > 0L) {
                                    val toRead = minOf(remaining, buffer.size.toLong()).toInt()
                                    val n = tar.read(buffer, 0, toRead)
                                    if (n <= 0) throw IllegalStateException("Unexpected EOF in tar entry: $computedName")
                                    output.write(buffer, 0, n)
                                    remaining -= n
                                }
                            }
                            skipPadding(tar, size)
                            if ((mode and 0b001_001_001) != 0) {
                                outFile.setExecutable(true, false)
                            }
                        }
                        else -> {
                            skipBytesExact(tar, size)
                            skipPadding(tar, size)
                        }
                    }
                }
            }
        }

        private fun createSymlinkSafe(target: String, link: File) {
            try {
                Os.symlink(target, link.absolutePath)
            } catch (_: Throwable) {
                runCatching {
                    Files.createSymbolicLink(link.toPath(), java.nio.file.Paths.get(target))
                }
            }
        }

        private fun isSymlink(file: File): Boolean =
            runCatching { Files.isSymbolicLink(file.toPath()) }.getOrDefault(false)

        private fun parsePaxRecords(text: String): Map<String, String> {
            val map = mutableMapOf<String, String>()
            for (line in text.lineSequence()) {
                val spaceIdx = line.indexOf(' ')
                if (spaceIdx <= 0) continue
                val kv = line.substring(spaceIdx + 1)
                val eqIdx = kv.indexOf('=')
                if (eqIdx > 0) {
                    map[kv.substring(0, eqIdx)] = kv.substring(eqIdx + 1)
                }
            }
            return map
        }

        private fun readTarString(buf: ByteArray, offset: Int, len: Int): String {
            var end = offset
            val limit = offset + len
            while (end < limit && buf[end] != 0.toByte()) end++
            return String(buf, offset, end - offset, StandardCharsets.UTF_8).trim()
        }

        private fun readTarOctal(buf: ByteArray, offset: Int, len: Int): Long {
            val s = readTarString(buf, offset, len).trim()
            if (s.isEmpty()) return 0L
            return s.toLongOrNull(8) ?: 0L
        }

        private fun readFullyOrEof(input: InputStream, dst: ByteArray, count: Int): Int {
            var total = 0
            while (total < count) {
                val n = input.read(dst, total, count - total)
                if (n < 0) return total
                total += n
            }
            return total
        }

        private fun readEntryBytes(input: InputStream, size: Long): ByteArray {
            val out = ByteArrayOutputStream()
            val buf = ByteArray(4096)
            var rem = size
            while (rem > 0L) {
                val n = input.read(buf, 0, minOf(rem, buf.size.toLong()).toInt())
                if (n <= 0) break
                out.write(buf, 0, n)
                rem -= n
            }
            return out.toByteArray()
        }

        private fun skipPadding(input: InputStream, size: Long) {
            val remainder = (size % TAR_BLOCK_SIZE).toInt()
            if (remainder != 0) {
                skipBytesExact(input, (TAR_BLOCK_SIZE - remainder).toLong())
            }
        }

        private fun skipBytesExact(input: InputStream, count: Long) {
            var rem = count
            val discard = ByteArray(4096)
            while (rem > 0L) {
                val n = input.read(discard, 0, minOf(rem, discard.size.toLong()).toInt())
                if (n <= 0) break
                rem -= n
            }
        }

        private fun isAllZero(buf: ByteArray): Boolean {
            for (b in buf) if (b != 0.toByte()) return false
            return true
        }
    }
}
