package io.github.kanhaiyamisra.jarvis.store

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import io.github.kanhaiyamisra.jarvis.common.data.PreferencesRepository
import io.github.kanhaiyamisra.jarvis.common.model.InstalledModel
import io.github.kanhaiyamisra.jarvis.common.model.ModelCategory
import io.github.kanhaiyamisra.jarvis.hardware.GgufHeaderParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/**
 * Imports user-selected SAF `.gguf` files (plus optional companion `mmproj` file)
 * into `filesDir/models/imported/`, validates GGUF v2/v3 headers via [GgufHeaderParser],
 * and persists the resulting [InstalledModel] in DataStore.
 */
class LocalGgufImporter(
    private val context: Context,
    private val preferencesRepository: PreferencesRepository = PreferencesRepository(context.applicationContext)
) {
    /**
     * Copies [modelUri] (and optional [mmprojUri]) into app-private storage, parses the
     * GGUF header without loading tensor weights, and registers the model as installed.
     */
    suspend fun importLocalGguf(
        modelUri: Uri,
        mmprojUri: Uri? = null,
        displayNameOverride: String? = null,
        category: ModelCategory = ModelCategory.CODING_EVERYDAY,
        onProgress: (bytesCopied: Long, totalBytes: Long) -> Unit = { _, _ -> }
    ): Result<InstalledModel> = withContext(Dispatchers.IO) {
        var copiedMainFile: File? = null
        var copiedMmprojFile: File? = null

        runCatching {
            val importDir = File(File(context.filesDir, "models"), "imported").apply { mkdirs() }

            val (rawMainName, mainExpectedSize) = queryDisplayNameAndSize(modelUri)
            val safeMainName = ModelDownloadWorker.sanitizeFileName(
                rawMainName.ifBlank { "imported_${System.currentTimeMillis()}.gguf" }
            ).let { if (it.endsWith(".gguf", ignoreCase = true)) it else "$it.gguf" }

            val mainDest = uniqueFile(importDir, safeMainName)
            copiedMainFile = mainDest
            val mainBytes = copyUriAtomically(modelUri, mainDest, mainExpectedSize, onProgress)

            // Validate GGUF binary header strictly before keeping imported weights.
            val metadata = try {
                GgufHeaderParser.parse(mainDest)
            } catch (e: Exception) {
                mainDest.delete()
                throw IllegalArgumentException(
                    "Selected file is not a valid GGUF v2/v3 model: ${e.message}",
                    e
                )
            }

            var mmprojBytes = 0L
            var mmprojPath: String? = null
            if (mmprojUri != null) {
                val (rawMmName, mmExpectedSize) = queryDisplayNameAndSize(mmprojUri)
                val safeMmName = ModelDownloadWorker.sanitizeFileName(
                    rawMmName.ifBlank { "mmproj_${System.currentTimeMillis()}.gguf" }
                ).let { if (it.endsWith(".gguf", ignoreCase = true)) it else "$it.gguf" }

                val mmDest = uniqueFile(importDir, safeMmName)
                copiedMmprojFile = mmDest
                mmprojBytes = copyUriAtomically(mmprojUri, mmDest, mmExpectedSize) { copied, total ->
                    onProgress(mainBytes + copied, mainBytes + total)
                }
                mmprojPath = mmDest.absolutePath
            }

            val modelId = ("local_" + mainDest.nameWithoutExtension)
                .lowercase()
                .replace(Regex("[^a-z0-9._-]+"), "_")
                .trim('_')
                .take(72)
                .ifBlank { "local_${System.currentTimeMillis()}" }

            val displayName = displayNameOverride?.trim()?.takeIf { it.isNotBlank() }
                ?: metadata.modelName?.takeIf { it.isNotBlank() }
                ?: mainDest.nameWithoutExtension

            val installed = InstalledModel(
                id = modelId,
                displayName = displayName,
                filePath = mainDest.absolutePath,
                fileSizeBytes = mainBytes,
                mmprojPath = mmprojPath,
                mmprojSizeBytes = mmprojBytes,
                category = category,
                hfRepoId = "local/imported",
                architecture = metadata.architecture,
                blockCount = metadata.blockCount,
                fullAttentionLayers = metadata.fullAttentionLayers,
                kvHeadCount = metadata.kvHeadCountPerFullLayer,
                keyLength = metadata.keyLength,
                valueLength = metadata.valueLength,
                contextLength = metadata.contextLength,
                loopCount = metadata.loopCount,
                supportsVision = mmprojPath != null,
                supportsMtp = mmprojPath == null && metadata.isMtpCapable,
                licenseLabel = "User file",
                installedAtEpochMs = System.currentTimeMillis()
            )

            preferencesRepository.upsertInstalledModel(installed)
            val currentPrefs = preferencesRepository.preferencesFlow.first()
            if (currentPrefs.activeCodingModelId.isBlank() && category != ModelCategory.FAST_ASSISTANT) {
                preferencesRepository.update { it.activeCodingModelId(installed.id) }
            }
            installed
        }.onFailure {
            // Roll back partial files if import or GGUF header validation failed.
            copiedMainFile?.takeIf { it.exists() }?.delete()
            copiedMmprojFile?.takeIf { it.exists() }?.delete()
        }
    }

    private fun copyUriAtomically(
        uri: Uri,
        destination: File,
        expectedBytes: Long,
        onProgress: (Long, Long) -> Unit
    ): Long {
        val partFile = File(destination.parentFile, "${destination.name}.part")
        var copied = 0L
        val buffer = ByteArray(BUFFER_SIZE_BYTES)
        var lastEmitNs = 0L

        val input = context.contentResolver.openInputStream(uri)
            ?: throw IOException("Unable to open selected file stream.")

        input.use { stream ->
            FileOutputStream(partFile, false).use { out ->
                while (true) {
                    val read = stream.read(buffer)
                    if (read == -1) break
                    out.write(buffer, 0, read)
                    copied += read

                    val now = System.nanoTime()
                    if (now - lastEmitNs >= 150_000_000L) {
                        lastEmitNs = now
                        onProgress(copied, maxOf(expectedBytes, copied))
                    }
                }
                out.flush()
            }
        }

        if (copied == 0L) {
            partFile.delete()
            throw IOException("Selected file is empty (0 bytes).")
        }

        if (destination.exists()) destination.delete()
        if (!partFile.renameTo(destination)) {
            partFile.copyTo(destination, overwrite = true)
            partFile.delete()
        }
        onProgress(copied, copied)
        return destination.length()
    }

    private fun queryDisplayNameAndSize(uri: Uri): Pair<String, Long> {
        var name = ""
        var size = 0L
        runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0 && !cursor.isNull(nameIdx)) name = cursor.getString(nameIdx)
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) size = cursor.getLong(sizeIdx)
                }
            }
        }
        if (name.isBlank()) {
            name = uri.lastPathSegment?.substringAfterLast('/')?.substringAfterLast(':').orEmpty()
        }
        return name to size
    }

    private fun uniqueFile(dir: File, fileName: String): File {
        val candidate = File(dir, fileName)
        if (!candidate.exists()) return candidate
        val base = candidate.nameWithoutExtension
        val ext = candidate.extension.takeIf { it.isNotBlank() }?.let { ".$it" }.orEmpty()
        var index = 1
        while (true) {
            val next = File(dir, "${base}_$index$ext")
            if (!next.exists()) return next
            index++
        }
    }

    companion object {
        private const val BUFFER_SIZE_BYTES = 64 * 1024
    }
}
