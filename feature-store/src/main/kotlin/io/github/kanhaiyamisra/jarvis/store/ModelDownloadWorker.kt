package io.github.kanhaiyamisra.jarvis.store

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import io.github.kanhaiyamisra.jarvis.common.data.PreferencesRepository
import io.github.kanhaiyamisra.jarvis.common.model.InstalledModel
import io.github.kanhaiyamisra.jarvis.common.model.ModelCategory
import io.github.kanhaiyamisra.jarvis.common.model.VoicePackSpec
import io.github.kanhaiyamisra.jarvis.hardware.GgufHeaderParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Snapshot of an active, paused, completed, or failed download tracked by [ModelDownloadManager].
 */
data class ActiveDownloadState(
    val targetId: String,
    val displayName: String,
    val fileName: String,
    val jobType: String,
    val status: String, // "QUEUED", "DOWNLOADING", "DOWNLOADING_MMPROJ", "EXTRACTING", "PAUSED", "COMPLETED", "FAILED"
    val bytesDownloaded: Long,
    val totalBytes: Long,
    val speedMbPerSec: Double,
    val etaSeconds: Long,
    val message: String
) {
    val progressFraction: Float
        get() = if (totalBytes > 0L) (bytesDownloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f

    val progressPercent: Int get() = (progressFraction * 100f).toInt()

    val isRunning: Boolean
        get() = status == ModelDownloadWorker.STATUS_QUEUED ||
            status == ModelDownloadWorker.STATUS_DOWNLOADING ||
            status == ModelDownloadWorker.STATUS_DOWNLOADING_MMPROJ ||
            status == ModelDownloadWorker.STATUS_EXTRACTING
}

/**
 * Persisted metadata written next to downloaded Sherpa-ONNX voice pack archives.
 */
@kotlinx.serialization.Serializable
data class InstalledVoicePackMeta(
    val id: String,
    val displayName: String,
    val type: String,
    val engine: String,
    val archiveFileName: String,
    val sizeBytes: Long,
    val extracted: Boolean,
    val statusMessage: String,
    val downloadedAtEpochMs: Long
)

/**
 * WorkManager [CoroutineWorker] performing resumable HTTP `Range` downloads for:
 * - GGUF models (+ optional companion `mmproj` file in the same job) into `filesDir/models/<modelId>/`
 * - Optional Sherpa-ONNX Voice Packs (`tar.bz2`) into `filesDir/voice_packs/<id>/`
 *
 * Cancellation/pause leaves `.part` files intact so the next run resumes seamlessly from disk.
 */
class ModelDownloadWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private val prefsRepo = PreferencesRepository(appContext)
    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val jobType = inputData.getString(KEY_JOB_TYPE) ?: JOB_TYPE_MODEL
        val targetId = inputData.getString(KEY_TARGET_ID).orEmpty()
        val displayName = inputData.getString(KEY_DISPLAY_NAME).orEmpty().ifBlank { targetId }
        val fileName = sanitizeFileName(inputData.getString(KEY_FILE_NAME).orEmpty())

        if (targetId.isBlank() || fileName.isBlank()) {
            return@withContext Result.failure(
                workDataOf(
                    KEY_TARGET_ID to targetId,
                    KEY_STATUS to STATUS_FAILED,
                    KEY_MESSAGE to "Invalid download parameters."
                )
            )
        }

        try {
            if (jobType == JOB_TYPE_VOICE_PACK) {
                runVoicePackDownload(targetId, displayName, fileName)
            } else {
                runModelDownload(targetId, displayName, fileName)
            }
        } catch (ce: CancellationException) {
            // Preserve .part files on pause/cancel for lossless resume!
            setProgress(
                workDataOf(
                    KEY_TARGET_ID to targetId,
                    KEY_DISPLAY_NAME to displayName,
                    KEY_FILE_NAME to fileName,
                    KEY_JOB_TYPE to jobType,
                    KEY_STATUS to STATUS_PAUSED,
                    KEY_MESSAGE to "Paused — partial download saved for resume."
                )
            )
            throw ce
        } catch (t: Throwable) {
            Result.failure(
                workDataOf(
                    KEY_TARGET_ID to targetId,
                    KEY_DISPLAY_NAME to displayName,
                    KEY_FILE_NAME to fileName,
                    KEY_JOB_TYPE to jobType,
                    KEY_STATUS to STATUS_FAILED,
                    KEY_MESSAGE to (t.message ?: "Download failed.")
                )
            )
        }
    }

    private suspend fun runModelDownload(
        modelId: String,
        displayName: String,
        fileName: String
    ): Result {
        val downloadUrl = inputData.getString(KEY_DOWNLOAD_URL).orEmpty()
        val expectedMainBytes = inputData.getLong(KEY_EXPECTED_BYTES, 0L)
        val mmprojFileName = inputData.getString(KEY_MMPROJ_FILE_NAME)?.let(::sanitizeFileName)?.takeIf { it.isNotBlank() }
        val mmprojUrl = inputData.getString(KEY_MMPROJ_URL)?.takeIf { it.isNotBlank() }
        val expectedMmprojBytes = inputData.getLong(KEY_MMPROJ_EXPECTED_BYTES, 0L)
        val hfRepoId = inputData.getString(KEY_HF_REPO_ID).orEmpty().ifBlank { "huggingface/gguf" }
        val licenseLabel = inputData.getString(KEY_LICENSE_LABEL).orEmpty().ifBlank { "Hugging Face" }
        val categoryName = inputData.getString(KEY_CATEGORY).orEmpty()
        val category = ModelCategory.entries.firstOrNull { it.name == categoryName } ?: ModelCategory.CODING_EVERYDAY
        val supportsVisionFlag = inputData.getBoolean(KEY_SUPPORTS_VISION, false)
        val supportsMtpFlag = inputData.getBoolean(KEY_SUPPORTS_MTP, false)

        if (downloadUrl.isBlank()) {
            return Result.failure(workDataOf(KEY_TARGET_ID to modelId, KEY_STATUS to STATUS_FAILED, KEY_MESSAGE to "Missing download URL."))
        }

        val modelDir = ModelDownloadManager.modelDir(applicationContext, modelId).apply { mkdirs() }
        val mainFile = File(modelDir, fileName)
        val mmprojFile = mmprojFileName?.let { File(modelDir, it) }

        val combinedExpected = expectedMainBytes + if (mmprojUrl != null && mmprojFile != null) expectedMmprojBytes else 0L

        val actualMainBytes = downloadFileResumable(
            url = downloadUrl,
            destination = mainFile,
            expectedFileBytes = expectedMainBytes,
            bytesOffsetBeforeFile = 0L,
            totalCombinedBytes = combinedExpected,
            targetId = modelId,
            displayName = displayName,
            activeFileName = fileName,
            jobType = JOB_TYPE_MODEL,
            statusLabel = STATUS_DOWNLOADING
        )

        var actualMmprojBytes = 0L
        var finalMmprojPath: String? = null
        if (mmprojUrl != null && mmprojFile != null) {
            actualMmprojBytes = downloadFileResumable(
                url = mmprojUrl,
                destination = mmprojFile,
                expectedFileBytes = expectedMmprojBytes,
                bytesOffsetBeforeFile = actualMainBytes,
                totalCombinedBytes = maxOf(combinedExpected, actualMainBytes + expectedMmprojBytes),
                targetId = modelId,
                displayName = displayName,
                activeFileName = mmprojFile.name,
                jobType = JOB_TYPE_MODEL,
                statusLabel = STATUS_DOWNLOADING_MMPROJ
            )
            finalMmprojPath = mmprojFile.absolutePath
        }

        val parsed = runCatching { GgufHeaderParser.parse(mainFile) }.getOrNull()
        val installed = InstalledModel(
            id = modelId,
            displayName = displayName,
            filePath = mainFile.absolutePath,
            fileSizeBytes = actualMainBytes,
            mmprojPath = finalMmprojPath,
            mmprojSizeBytes = actualMmprojBytes,
            category = category,
            hfRepoId = hfRepoId,
            architecture = parsed?.architecture ?: "unknown",
            blockCount = parsed?.blockCount ?: 0,
            fullAttentionLayers = parsed?.fullAttentionLayers ?: 0,
            kvHeadCount = parsed?.kvHeadCountPerFullLayer ?: 0,
            keyLength = parsed?.keyLength ?: 128,
            valueLength = parsed?.valueLength ?: 128,
            contextLength = parsed?.contextLength ?: 32768,
            loopCount = parsed?.loopCount ?: 1,
            supportsVision = finalMmprojPath != null || supportsVisionFlag,
            supportsMtp = finalMmprojPath == null && (supportsMtpFlag || parsed?.isMtpCapable == true),
            licenseLabel = licenseLabel,
            installedAtEpochMs = System.currentTimeMillis()
        )

        prefsRepo.upsertInstalledModel(installed)
        val currentPrefs = prefsRepo.preferencesFlow.first()
        prefsRepo.update { editor ->
            if (category == ModelCategory.FAST_ASSISTANT && currentPrefs.activeAssistantModelId.isBlank()) {
                editor.activeAssistantModelId(installed.id)
            } else if (category != ModelCategory.FAST_ASSISTANT && currentPrefs.activeCodingModelId.isBlank()) {
                editor.activeCodingModelId(installed.id)
            }
        }

        return Result.success(
            workDataOf(
                KEY_TARGET_ID to modelId,
                KEY_DISPLAY_NAME to displayName,
                KEY_FILE_NAME to fileName,
                KEY_JOB_TYPE to JOB_TYPE_MODEL,
                KEY_STATUS to STATUS_COMPLETED,
                KEY_BYTES_DOWNLOADED to (actualMainBytes + actualMmprojBytes),
                KEY_TOTAL_BYTES to (actualMainBytes + actualMmprojBytes),
                KEY_SPEED_MB_PER_SEC to 0.0,
                KEY_ETA_SECONDS to 0L,
                KEY_MESSAGE to if (finalMmprojPath != null) "Installed with companion mmproj." else "Installed and ready."
            )
        )
    }

    private suspend fun runVoicePackDownload(
        packId: String,
        displayName: String,
        archiveName: String
    ): Result {
        val downloadUrl = inputData.getString(KEY_DOWNLOAD_URL).orEmpty()
        val expectedBytes = inputData.getLong(KEY_EXPECTED_BYTES, 0L)
        val packType = inputData.getString(KEY_PACK_TYPE).orEmpty().ifBlank { "TTS" }
        val packEngine = inputData.getString(KEY_PACK_ENGINE).orEmpty().ifBlank { "piper" }

        if (downloadUrl.isBlank()) {
            return Result.failure(workDataOf(KEY_TARGET_ID to packId, KEY_STATUS to STATUS_FAILED, KEY_MESSAGE to "Missing voice pack URL."))
        }

        val packDir = ModelDownloadManager.voicePackDir(applicationContext, packId).apply { mkdirs() }
        val archiveFile = File(packDir, archiveName)

        val actualBytes = downloadFileResumable(
            url = downloadUrl,
            destination = archiveFile,
            expectedFileBytes = expectedBytes,
            bytesOffsetBeforeFile = 0L,
            totalCombinedBytes = expectedBytes,
            targetId = packId,
            displayName = displayName,
            activeFileName = archiveName,
            jobType = JOB_TYPE_VOICE_PACK,
            statusLabel = STATUS_DOWNLOADING
        )

        setProgress(
            workDataOf(
                KEY_TARGET_ID to packId,
                KEY_DISPLAY_NAME to displayName,
                KEY_FILE_NAME to archiveName,
                KEY_JOB_TYPE to JOB_TYPE_VOICE_PACK,
                KEY_STATUS to STATUS_EXTRACTING,
                KEY_BYTES_DOWNLOADED to actualBytes,
                KEY_TOTAL_BYTES to actualBytes,
                KEY_SPEED_MB_PER_SEC to 0.0,
                KEY_ETA_SECONDS to 0L,
                KEY_MESSAGE to "Verifying & unpacking voice pack archive…"
            )
        )

        val (extracted, statusMessage) = tryExtractTarBz2Safely(archiveFile, packDir)
        val meta = InstalledVoicePackMeta(
            id = packId,
            displayName = displayName,
            type = packType,
            engine = packEngine,
            archiveFileName = archiveFile.name,
            sizeBytes = actualBytes,
            extracted = extracted,
            statusMessage = statusMessage,
            downloadedAtEpochMs = System.currentTimeMillis()
        )
        File(packDir, "pack_meta.json").writeText(json.encodeToString(meta))
        prefsRepo.markVoicePackInstalled(packId, true)

        return Result.success(
            workDataOf(
                KEY_TARGET_ID to packId,
                KEY_DISPLAY_NAME to displayName,
                KEY_FILE_NAME to archiveName,
                KEY_JOB_TYPE to JOB_TYPE_VOICE_PACK,
                KEY_STATUS to STATUS_COMPLETED,
                KEY_BYTES_DOWNLOADED to actualBytes,
                KEY_TOTAL_BYTES to actualBytes,
                KEY_SPEED_MB_PER_SEC to 0.0,
                KEY_ETA_SECONDS to 0L,
                KEY_MESSAGE to statusMessage
            )
        )
    }

    /**
     * Downloads [url] to `<destination>.part` using HTTP `Range` resume and renames atomically upon completion.
     * Leaves `.part` intact if interrupted/cancelled so work resumes seamlessly.
     */
    private suspend fun downloadFileResumable(
        url: String,
        destination: File,
        expectedFileBytes: Long,
        bytesOffsetBeforeFile: Long,
        totalCombinedBytes: Long,
        targetId: String,
        displayName: String,
        activeFileName: String,
        jobType: String,
        statusLabel: String
    ): Long {
        if (destination.exists() && destination.length() > 0L &&
            (expectedFileBytes <= 0L || destination.length() >= expectedFileBytes)
        ) {
            return destination.length()
        }

        val partFile = File(destination.parentFile, "${destination.name}.part")
        var existingBytes = if (partFile.exists()) partFile.length() else 0L

        val requestBuilder = Request.Builder()
            .url(url)
            .header("User-Agent", "JarvisAndroid/1.0 (https://github.com/Kanhaiyamisra/Jarvis)")
        if (existingBytes > 0L) {
            requestBuilder.header("Range", "bytes=$existingBytes-")
        }

        client.newCall(requestBuilder.build()).execute().use { response ->
            // 416 Range Not Satisfiable usually means .part already reached full EOF.
            if (response.code == 416 && existingBytes > 0L) {
                atomicMove(partFile, destination)
                return destination.length()
            }
            if (!response.isSuccessful) {
                throw IOException("Download failed ($activeFileName): HTTP ${response.code} ${response.message}")
            }

            val body = response.body ?: throw IOException("Empty response body for $activeFileName")
            val isPartial = response.code == 206
            val append = isPartial && existingBytes > 0L
            if (!append) {
                existingBytes = 0L
            }

            val contentLength = body.contentLength()
            val fileTotalBytes = when {
                isPartial && contentLength > 0L -> existingBytes + contentLength
                !isPartial && contentLength > 0L -> contentLength
                expectedFileBytes > 0L -> expectedFileBytes
                else -> 0L
            }
            val effectiveCombinedTotal = maxOf(totalCombinedBytes, bytesOffsetBeforeFile + fileTotalBytes)

            val buffer = ByteArray(BUFFER_SIZE_BYTES)
            var fileDownloaded = existingBytes
            var sessionBytes = 0L
            val startedNs = System.nanoTime()
            var lastEmitNs = 0L

            FileOutputStream(partFile, append).use { out ->
                body.byteStream().use { input ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        if (isStopped) throw CancellationException("Download paused by user.")

                        val read = input.read(buffer)
                        if (read == -1) break

                        out.write(buffer, 0, read)
                        fileDownloaded += read
                        sessionBytes += read

                        val nowNs = System.nanoTime()
                        if (nowNs - lastEmitNs >= PROGRESS_THROTTLE_NS) {
                            lastEmitNs = nowNs
                            val elapsedSec = ((nowNs - startedNs) / 1_000_000_000.0).coerceAtLeast(0.05)
                            val speedMb = (sessionBytes / (1024.0 * 1024.0)) / elapsedSec
                            val overallDownloaded = bytesOffsetBeforeFile + fileDownloaded
                            val remainingBytes = (effectiveCombinedTotal - overallDownloaded).coerceAtLeast(0L)
                            val etaSec = if (effectiveCombinedTotal > 0L && speedMb > 0.01) {
                                ((remainingBytes / (1024.0 * 1024.0)) / speedMb).toLong()
                            } else {
                                -1L
                            }
                            setProgress(
                                workDataOf(
                                    KEY_TARGET_ID to targetId,
                                    KEY_DISPLAY_NAME to displayName,
                                    KEY_FILE_NAME to activeFileName,
                                    KEY_JOB_TYPE to jobType,
                                    KEY_STATUS to statusLabel,
                                    KEY_BYTES_DOWNLOADED to overallDownloaded,
                                    KEY_TOTAL_BYTES to effectiveCombinedTotal,
                                    KEY_SPEED_MB_PER_SEC to speedMb,
                                    KEY_ETA_SECONDS to etaSec,
                                    KEY_MESSAGE to if (statusLabel == STATUS_DOWNLOADING_MMPROJ) {
                                        "Downloading companion vision mmproj…"
                                    } else {
                                        "Resumable download active"
                                    }
                                )
                            )
                        }
                    }
                    out.flush()
                }
            }
        }

        atomicMove(partFile, destination)
        return destination.length()
    }

    private fun atomicMove(partFile: File, destination: File) {
        if (destination.exists()) {
            destination.delete()
        }
        if (!partFile.renameTo(destination)) {
            partFile.inputStream().use { input ->
                FileOutputStream(destination).use { output ->
                    input.copyTo(output, BUFFER_SIZE_BYTES)
                }
            }
            partFile.delete()
        }
    }

    /**
     * Attempts safe extraction via system `tar` only after verifying archive paths contain
     * no traversal segments (`..` or leading `/`). Falls back honestly to keeping the
     * verified `.tar.bz2` archive intact when `bzip2`/`tar` isn't bundled on the ROM.
     */
    private fun tryExtractTarBz2Safely(archiveFile: File, destDir: File): Pair<Boolean, String> {
        val sizeMb = "%.1f".format(archiveFile.length() / (1024.0 * 1024.0))
        val tarBin = listOf("/system/bin/tar", "/system/xbin/tar", "tar")
            .firstOrNull { path -> path == "tar" || File(path).canExecute() }
            ?: return false to "Archive verified ($sizeMb MB) — saved in voice_packs/${destDir.name}/ (ready for unpack)."

        val listed = runCatching {
            val proc = ProcessBuilder(tarBin, "-tjf", archiveFile.absolutePath)
                .redirectErrorStream(true)
                .start()
            val out = proc.inputStream.bufferedReader().readText()
            val code = proc.waitFor()
            code to out
        }.getOrNull() ?: return false to "Archive verified ($sizeMb MB) — unpack on first voice engine init."

        if (listed.first != 0) {
            return false to "Archive verified ($sizeMb MB) — device tar lacks bzip2; ready for runtime unpack."
        }

        val entries = listed.second.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }
        val hasUnsafeEntry = entries.any { entry ->
            entry.startsWith("/") || entry.split('/').any { it == ".." }
        }
        if (hasUnsafeEntry) {
            return false to "Archive saved ($sizeMb MB) — skipped automatic unpack due to unsafe path entry."
        }

        val extractedOk = runCatching {
            val proc = ProcessBuilder(tarBin, "-xjf", archiveFile.absolutePath, "-C", destDir.absolutePath)
                .redirectErrorStream(true)
                .start()
            proc.waitFor() == 0
        }.getOrDefault(false)

        return if (extractedOk) {
            true to "Extracted & ready in voice_packs/${destDir.name}/"
        } else {
            false to "Archive verified ($sizeMb MB) — saved for unpack on voice engine init."
        }
    }

    companion object {
        const val TAG_JARVIS_DOWNLOAD = "jarvis_model_download"

        const val JOB_TYPE_MODEL = "model"
        const val JOB_TYPE_VOICE_PACK = "voice_pack"

        const val KEY_JOB_TYPE = "job_type"
        const val KEY_TARGET_ID = "target_id"
        const val KEY_DISPLAY_NAME = "display_name"
        const val KEY_FILE_NAME = "file_name"
        const val KEY_DOWNLOAD_URL = "download_url"
        const val KEY_EXPECTED_BYTES = "expected_bytes"
        const val KEY_MMPROJ_FILE_NAME = "mmproj_file_name"
        const val KEY_MMPROJ_URL = "mmproj_url"
        const val KEY_MMPROJ_EXPECTED_BYTES = "mmproj_expected_bytes"
        const val KEY_HF_REPO_ID = "hf_repo_id"
        const val KEY_LICENSE_LABEL = "license_label"
        const val KEY_CATEGORY = "category"
        const val KEY_SUPPORTS_VISION = "supports_vision"
        const val KEY_SUPPORTS_MTP = "supports_mtp"
        const val KEY_PACK_TYPE = "pack_type"
        const val KEY_PACK_ENGINE = "pack_engine"

        const val KEY_STATUS = "status"
        const val KEY_BYTES_DOWNLOADED = "bytes_downloaded"
        const val KEY_TOTAL_BYTES = "total_bytes"
        const val KEY_SPEED_MB_PER_SEC = "speed_mb_per_sec"
        const val KEY_ETA_SECONDS = "eta_seconds"
        const val KEY_MESSAGE = "message"

        const val STATUS_QUEUED = "QUEUED"
        const val STATUS_DOWNLOADING = "DOWNLOADING"
        const val STATUS_DOWNLOADING_MMPROJ = "DOWNLOADING_MMPROJ"
        const val STATUS_EXTRACTING = "EXTRACTING"
        const val STATUS_PAUSED = "PAUSED"
        const val STATUS_COMPLETED = "COMPLETED"
        const val STATUS_FAILED = "FAILED"

        private const val BUFFER_SIZE_BYTES = 64 * 1024
        private const val PROGRESS_THROTTLE_NS = 250_000_000L

        internal fun sanitizeFileName(raw: String): String =
            raw.substringAfterLast('/')
                .substringAfterLast('\\')
                .replace(Regex("[\\r\\n\\t:*?\"<>|]"), "_")
                .trim()
                .trim('.')
    }
}

/**
 * Coordinates WorkManager download tasks, exposes live [activeDownloads] state,
 * handles pause/resume/cancel, and performs clean deletion of models and voice packs.
 */
class ModelDownloadManager(
    context: Context,
    private val preferencesRepository: PreferencesRepository = PreferencesRepository(context.applicationContext)
) {
    private val appContext = context.applicationContext
    private val workManager = WorkManager.getInstance(appContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _activeDownloads = MutableStateFlow<Map<String, ActiveDownloadState>>(emptyMap())
    val activeDownloads: StateFlow<Map<String, ActiveDownloadState>> = _activeDownloads.asStateFlow()

    private val metaByWorkName = mutableMapOf<String, Pair<DownloadTargetSpec?, VoicePackSpec?>>()
    private val pausedStates = mutableMapOf<String, ActiveDownloadState>()

    init {
        scope.launch {
            workManager.getWorkInfosByTagFlow(ModelDownloadWorker.TAG_JARVIS_DOWNLOAD)
                .collect { infos ->
                    val next = LinkedHashMap<String, ActiveDownloadState>()
                    synchronized(pausedStates) {
                        for ((id, paused) in pausedStates) {
                            next[id] = paused
                        }
                    }

                    for (info in infos) {
                        val state = mapWorkInfo(info) ?: continue
                        if (info.state == WorkInfo.State.CANCELLED) {
                            // Keep paused entry if user hit Pause (partial .part retained).
                            val existingPaused = synchronized(pausedStates) { pausedStates[state.targetId] }
                            if (existingPaused != null) {
                                next[state.targetId] = existingPaused
                            }
                            continue
                        }
                        if (info.state == WorkInfo.State.RUNNING || info.state == WorkInfo.State.ENQUEUED) {
                            synchronized(pausedStates) { pausedStates.remove(state.targetId) }
                        }
                        if (info.state == WorkInfo.State.SUCCEEDED) {
                            synchronized(pausedStates) { pausedStates.remove(state.targetId) }
                        }
                        next[state.targetId] = state
                    }
                    _activeDownloads.value = next
                }
        }
    }

    /**
     * Enqueues or resumes a GGUF model download (+ optional companion `mmproj`).
     */
    fun enqueueModelDownload(target: DownloadTargetSpec) {
        val uniqueName = uniqueWorkName(target.modelId)
        synchronized(metaByWorkName) { metaByWorkName[uniqueName] = target to null }
        synchronized(pausedStates) { pausedStates.remove(target.modelId) }

        val data = workDataOf(
            ModelDownloadWorker.KEY_JOB_TYPE to ModelDownloadWorker.JOB_TYPE_MODEL,
            ModelDownloadWorker.KEY_TARGET_ID to target.modelId,
            ModelDownloadWorker.KEY_DISPLAY_NAME to target.displayName,
            ModelDownloadWorker.KEY_FILE_NAME to target.fileName,
            ModelDownloadWorker.KEY_DOWNLOAD_URL to target.downloadUrl,
            ModelDownloadWorker.KEY_EXPECTED_BYTES to target.expectedSizeBytes,
            ModelDownloadWorker.KEY_MMPROJ_FILE_NAME to (target.mmprojFileName ?: ""),
            ModelDownloadWorker.KEY_MMPROJ_URL to (target.mmprojDownloadUrl ?: ""),
            ModelDownloadWorker.KEY_MMPROJ_EXPECTED_BYTES to target.mmprojExpectedSizeBytes,
            ModelDownloadWorker.KEY_HF_REPO_ID to target.hfRepoId,
            ModelDownloadWorker.KEY_LICENSE_LABEL to target.licenseLabel,
            ModelDownloadWorker.KEY_CATEGORY to target.category.name,
            ModelDownloadWorker.KEY_SUPPORTS_VISION to target.supportsVision,
            ModelDownloadWorker.KEY_SUPPORTS_MTP to target.supportsMtp
        )

        enqueueUnique(
            uniqueName = uniqueName,
            targetTag = targetTag(target.modelId),
            data = data
        )

        val partial = getPartialBytes(target.modelId, target.fileName, target.mmprojFileName)
        emitOptimisticQueued(
            targetId = target.modelId,
            displayName = target.displayName,
            fileName = target.fileName,
            jobType = ModelDownloadWorker.JOB_TYPE_MODEL,
            partialBytes = partial,
            totalBytes = target.totalExpectedBytes
        )
    }

    /**
     * Enqueues or resumes a Sherpa-ONNX Voice Pack `.tar.bz2` download.
     */
    fun enqueueVoicePackDownload(pack: VoicePackSpec) {
        val archiveName = pack.downloadUrl.substringAfterLast('/').substringBefore('?').ifBlank { "${pack.id}.${pack.archiveType}" }
        val uniqueName = uniqueWorkName(pack.id)
        synchronized(metaByWorkName) { metaByWorkName[uniqueName] = null to pack }
        synchronized(pausedStates) { pausedStates.remove(pack.id) }

        val data = workDataOf(
            ModelDownloadWorker.KEY_JOB_TYPE to ModelDownloadWorker.JOB_TYPE_VOICE_PACK,
            ModelDownloadWorker.KEY_TARGET_ID to pack.id,
            ModelDownloadWorker.KEY_DISPLAY_NAME to pack.displayName,
            ModelDownloadWorker.KEY_FILE_NAME to archiveName,
            ModelDownloadWorker.KEY_DOWNLOAD_URL to pack.downloadUrl,
            ModelDownloadWorker.KEY_EXPECTED_BYTES to pack.approxSizeBytes,
            ModelDownloadWorker.KEY_PACK_TYPE to pack.type,
            ModelDownloadWorker.KEY_PACK_ENGINE to pack.engine
        )

        enqueueUnique(
            uniqueName = uniqueName,
            targetTag = targetTag(pack.id),
            data = data
        )

        val partialFile = File(voicePackDir(appContext, pack.id), "$archiveName.part")
        emitOptimisticQueued(
            targetId = pack.id,
            displayName = pack.displayName,
            fileName = archiveName,
            jobType = ModelDownloadWorker.JOB_TYPE_VOICE_PACK,
            partialBytes = if (partialFile.exists()) partialFile.length() else 0L,
            totalBytes = pack.approxSizeBytes
        )
    }

    /**
     * Pauses an active download, keeping `.part` bytes intact on disk for instant HTTP `Range` resume.
     */
    fun pauseDownload(targetId: String) {
        val current = _activeDownloads.value[targetId]
        if (current != null) {
            val paused = current.copy(
                status = ModelDownloadWorker.STATUS_PAUSED,
                speedMbPerSec = 0.0,
                etaSeconds = -1L,
                message = "Paused — tap Resume to continue."
            )
            synchronized(pausedStates) { pausedStates[targetId] = paused }
            _activeDownloads.value = _activeDownloads.value + (targetId to paused)
        }
        workManager.cancelUniqueWork(uniqueWorkName(targetId))
    }

    /**
     * Resumes a previously paused model or voice pack download if its spec is known.
     */
    fun resumeDownload(targetId: String) {
        val known = synchronized(metaByWorkName) { metaByWorkName[uniqueWorkName(targetId)] }
        known?.first?.let { enqueueModelDownload(it) }
        known?.second?.let { enqueueVoicePackDownload(it) }
    }

    /**
     * Cancels a download and optionally removes its `.part` files from disk.
     */
    fun cancelDownload(targetId: String, deletePartial: Boolean = true) {
        synchronized(pausedStates) { pausedStates.remove(targetId) }
        synchronized(metaByWorkName) { metaByWorkName.remove(uniqueWorkName(targetId)) }
        workManager.cancelUniqueWork(uniqueWorkName(targetId))
        if (deletePartial) {
            scope.launch {
                val mDir = modelDir(appContext, targetId)
                mDir.listFiles()?.filter { it.name.endsWith(".part") }?.forEach { it.delete() }
                if (mDir.exists() && mDir.listFiles().isNullOrEmpty()) mDir.delete()

                val vDir = voicePackDir(appContext, targetId)
                vDir.listFiles()?.filter { it.name.endsWith(".part") }?.forEach { it.delete() }
                if (vDir.exists() && vDir.listFiles().isNullOrEmpty()) vDir.delete()
            }
        }
        _activeDownloads.value = _activeDownloads.value - targetId
    }

    fun dismissDownloadState(targetId: String) {
        synchronized(pausedStates) { pausedStates.remove(targetId) }
        _activeDownloads.value = _activeDownloads.value - targetId
    }

    /**
     * Deletes an installed model's GGUF file, companion `mmproj` file, empty directory, and DataStore record.
     */
    suspend fun deleteInstalledModel(model: InstalledModel) = withContext(Dispatchers.IO) {
        val mainFile = File(model.filePath)
        if (mainFile.exists()) mainFile.delete()
        File(mainFile.parentFile, "${mainFile.name}.part").takeIf { it.exists() }?.delete()

        model.mmprojPath?.takeIf { it.isNotBlank() }?.let { mmPath ->
            val mmFile = File(mmPath)
            if (mmFile.exists()) mmFile.delete()
            File(mmFile.parentFile, "${mmFile.name}.part").takeIf { it.exists() }?.delete()
        }

        val modelsRoot = File(appContext.filesDir, "models").canonicalPath
        val parent = mainFile.parentFile
        if (parent != null && parent.canonicalPath.startsWith(modelsRoot) &&
            parent.name != "imported" && parent.listFiles().isNullOrEmpty()
        ) {
            parent.delete()
        }

        preferencesRepository.removeInstalledModel(model.id)
        dismissDownloadState(model.id)
    }

    /**
     * Deletes a downloaded voice pack directory and updates DataStore installation state.
     */
    suspend fun deleteVoicePack(packId: String) = withContext(Dispatchers.IO) {
        val dir = voicePackDir(appContext, packId)
        if (dir.exists()) {
            dir.deleteRecursively()
        }
        preferencesRepository.markVoicePackInstalled(packId, false)
        val prefs = preferencesRepository.preferencesFlow.first()
        preferencesRepository.update { editor ->
            if (prefs.voiceSttEngine == packId) editor.voiceSttEngine("builtin")
            if (prefs.voiceTtsEngine == packId) editor.voiceTtsEngine("builtin")
        }
        dismissDownloadState(packId)
    }

    fun getPartialBytes(modelId: String, fileName: String, mmprojFileName: String? = null): Long {
        val dir = modelDir(appContext, modelId)
        val mainFinal = File(dir, fileName)
        val mainPart = File(dir, "$fileName.part")
        var total = if (mainFinal.exists()) mainFinal.length() else if (mainPart.exists()) mainPart.length() else 0L
        if (!mmprojFileName.isNullOrBlank()) {
            val mmFinal = File(dir, mmprojFileName)
            val mmPart = File(dir, "$mmprojFileName.part")
            total += if (mmFinal.exists()) mmFinal.length() else if (mmPart.exists()) mmPart.length() else 0L
        }
        return total
    }

    private fun enqueueUnique(uniqueName: String, targetTag: String, data: Data) {
        val request = OneTimeWorkRequestBuilder<ModelDownloadWorker>()
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
            )
            .setInputData(data)
            .addTag(ModelDownloadWorker.TAG_JARVIS_DOWNLOAD)
            .addTag(targetTag)
            .build()

        workManager.enqueueUniqueWork(uniqueName, ExistingWorkPolicy.REPLACE, request)
    }

    private fun emitOptimisticQueued(
        targetId: String,
        displayName: String,
        fileName: String,
        jobType: String,
        partialBytes: Long,
        totalBytes: Long
    ) {
        _activeDownloads.value = _activeDownloads.value + (
            targetId to ActiveDownloadState(
                targetId = targetId,
                displayName = displayName,
                fileName = fileName,
                jobType = jobType,
                status = ModelDownloadWorker.STATUS_QUEUED,
                bytesDownloaded = partialBytes,
                totalBytes = totalBytes,
                speedMbPerSec = 0.0,
                etaSeconds = -1L,
                message = if (partialBytes > 0L) "Resuming from saved partial file…" else "Queued…"
            )
        )
    }

    private fun mapWorkInfo(info: WorkInfo): ActiveDownloadState? {
        val targetTag = info.tags.firstOrNull { it.startsWith("target:") } ?: return null
        val fallbackId = targetTag.removePrefix("target:")
        val sourceData = if (info.state == WorkInfo.State.SUCCEEDED || info.state == WorkInfo.State.FAILED) {
            info.outputData
        } else {
            info.progress
        }

        val targetId = sourceData.getString(ModelDownloadWorker.KEY_TARGET_ID).orEmpty().ifBlank { fallbackId }
        val known = synchronized(metaByWorkName) { metaByWorkName[uniqueWorkName(targetId)] }
        val fallbackDisplay = known?.first?.displayName ?: known?.second?.displayName ?: targetId
        val fallbackFile = known?.first?.fileName ?: known?.second?.downloadUrl?.substringAfterLast('/') ?: targetId
        val fallbackTotal = known?.first?.totalExpectedBytes ?: known?.second?.approxSizeBytes ?: 0L
        val fallbackJobType = if (known?.second != null) ModelDownloadWorker.JOB_TYPE_VOICE_PACK else ModelDownloadWorker.JOB_TYPE_MODEL

        val status = when (info.state) {
            WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED -> ModelDownloadWorker.STATUS_QUEUED
            WorkInfo.State.RUNNING -> sourceData.getString(ModelDownloadWorker.KEY_STATUS) ?: ModelDownloadWorker.STATUS_DOWNLOADING
            WorkInfo.State.SUCCEEDED -> ModelDownloadWorker.STATUS_COMPLETED
            WorkInfo.State.FAILED -> ModelDownloadWorker.STATUS_FAILED
            WorkInfo.State.CANCELLED -> ModelDownloadWorker.STATUS_PAUSED
        }

        return ActiveDownloadState(
            targetId = targetId,
            displayName = sourceData.getString(ModelDownloadWorker.KEY_DISPLAY_NAME).orEmpty().ifBlank { fallbackDisplay },
            fileName = sourceData.getString(ModelDownloadWorker.KEY_FILE_NAME).orEmpty().ifBlank { fallbackFile },
            jobType = sourceData.getString(ModelDownloadWorker.KEY_JOB_TYPE).orEmpty().ifBlank { fallbackJobType },
            status = status,
            bytesDownloaded = sourceData.getLong(ModelDownloadWorker.KEY_BYTES_DOWNLOADED, 0L),
            totalBytes = sourceData.getLong(ModelDownloadWorker.KEY_TOTAL_BYTES, fallbackTotal),
            speedMbPerSec = sourceData.getDouble(ModelDownloadWorker.KEY_SPEED_MB_PER_SEC, 0.0),
            etaSeconds = sourceData.getLong(ModelDownloadWorker.KEY_ETA_SECONDS, -1L),
            message = sourceData.getString(ModelDownloadWorker.KEY_MESSAGE).orEmpty().ifBlank {
                when (status) {
                    ModelDownloadWorker.STATUS_QUEUED -> "Waiting for network…"
                    ModelDownloadWorker.STATUS_COMPLETED -> "Installed"
                    ModelDownloadWorker.STATUS_FAILED -> "Download failed"
                    else -> "Resumable"
                }
            }
        )
    }

    private fun uniqueWorkName(targetId: String): String = "jarvis_dl_$targetId"
    private fun targetTag(targetId: String): String = "target:$targetId"

    companion object {
        fun modelDir(context: Context, modelId: String): File =
            File(File(context.filesDir, "models"), modelId.replace(Regex("[^a-zA-Z0-9._-]"), "_"))

        fun voicePackDir(context: Context, packId: String): File =
            File(File(context.filesDir, "voice_packs"), packId.replace(Regex("[^a-zA-Z0-9._-]"), "_"))
    }
}
