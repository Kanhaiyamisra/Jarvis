package io.github.kanhaiyamisra.jarvis.engine

import java.io.File

/**
 * Manages the version-tagged quantized disk KV cache directory (`kv_v<llamaTag>`)
 * and session slot storage directory.
 *
 * Per upstream llama.cpp (`tools/server/server-context.cpp`), `--cache-disk` is
 * experimental and its binary layout can change across llama.cpp releases.
 * Whenever [engineVersionTag] bumps, all older `kv_v*` directories are wiped
 * automatically to prevent stale/corrupt reloads and reclaim flash storage.
 */
class DiskKvCacheManager(
    private val cacheRootDir: File,
    val engineVersionTag: String = LlamaServerArgsBuilder.PINNED_ENGINE_TAG,
    val maxBytes: Long = DEFAULT_MAX_BYTES
) {
    val activeCacheDir: File
        get() = File(cacheRootDir, "kv_v$engineVersionTag")

    val slotSaveDir: File
        get() = File(cacheRootDir, "slots_v$engineVersionTag")

    /**
     * Ensures active directories exist, removes stale `kv_v*` / `slots_v*` directories
     * from prior engine versions, and enforces LRU byte cap.
     *
     * @return total bytes reclaimed during cleanup.
     */
    fun prepareAndPrune(): Long {
        if (!cacheRootDir.exists()) {
            cacheRootDir.mkdirs()
        }

        var reclaimed = 0L
        val activeNames = setOf(activeCacheDir.name, slotSaveDir.name)

        // Wipe incompatible directories from older llama.cpp versions
        cacheRootDir.listFiles()?.forEach { child ->
            if (child.isDirectory &&
                (child.name.startsWith("kv_v") || child.name.startsWith("slots_v")) &&
                child.name !in activeNames
            ) {
                reclaimed += directorySizeBytes(child)
                child.deleteRecursively()
            }
        }

        activeCacheDir.mkdirs()
        slotSaveDir.mkdirs()

        reclaimed += enforceLruCap(activeCacheDir, maxBytes)
        return reclaimed
    }

    /**
     * Current bytes used by the active quantized disk KV directory.
     */
    fun activeUsageBytes(): Long = directorySizeBytes(activeCacheDir)

    /**
     * Deletes oldest files (by lastModified) until directory fits within [capBytes].
     */
    internal fun enforceLruCap(dir: File, capBytes: Long): Long {
        val files = dir.listFiles()?.filter { it.isFile }?.sortedBy { it.lastModified() } ?: return 0L
        var total = files.sumOf { it.length() }
        var reclaimed = 0L

        for (file in files) {
            if (total <= capBytes) break
            val len = file.length()
            if (file.delete()) {
                total -= len
                reclaimed += len
            }
        }
        return reclaimed
    }

    fun clearAll(): Long {
        val bytes = directorySizeBytes(activeCacheDir) + directorySizeBytes(slotSaveDir)
        activeCacheDir.deleteRecursively()
        slotSaveDir.deleteRecursively()
        activeCacheDir.mkdirs()
        slotSaveDir.mkdirs()
        return bytes
    }

    private fun directorySizeBytes(dir: File): Long {
        if (!dir.exists()) return 0L
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    companion object {
        const val DEFAULT_MAX_MIB: Int = 2048
        const val DEFAULT_MAX_BYTES: Long = 2048L * 1024L * 1024L // 2 GiB
    }
}
