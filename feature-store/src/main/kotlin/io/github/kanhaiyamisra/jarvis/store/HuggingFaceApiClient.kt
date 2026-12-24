package io.github.kanhaiyamisra.jarvis.store

import io.github.kanhaiyamisra.jarvis.common.model.CuratedModelSpec
import io.github.kanhaiyamisra.jarvis.common.model.ModelCategory
import io.github.kanhaiyamisra.jarvis.common.model.Qwen4bVariant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

/**
 * Summary entry returned by Hugging Face's GGUF model search API.
 */
@Serializable
data class HfModelSummary(
    val repoId: String,
    val downloads: Long = 0L,
    val likes: Int = 0,
    val lastModified: String? = null,
    val tags: List<String> = emptyList(),
    val gated: Boolean = false,
    val libraryName: String? = null
) {
    val author: String get() = repoId.substringBefore('/', missingDelimiterValue = "community")
    val modelName: String get() = repoId.substringAfter('/', missingDelimiterValue = repoId)
}

/**
 * File entry returned by Hugging Face's `/tree/<revision>` API endpoint.
 */
@Serializable
data class HfRepoFile(
    val path: String,
    val sizeBytes: Long = 0L,
    val lfsSizeBytes: Long? = null,
    val type: String = "file"
) {
    val fileName: String get() = path.substringAfterLast('/')
    val exactSizeBytes: Long get() = lfsSizeBytes ?: sizeBytes
    val isFile: Boolean get() = type.equals("file", ignoreCase = true)
    val isGguf: Boolean get() = isFile && fileName.endsWith(".gguf", ignoreCase = true)
    val isMmproj: Boolean get() = isFile && HuggingFaceApiClient.MMProjRegex.containsMatchIn(fileName)
}

/**
 * Resolved download target handed to [ModelDownloadManager] and [ModelDownloadWorker].
 * Supports bundling a companion vision `mmproj` file in the same resumable job.
 */
@Serializable
data class DownloadTargetSpec(
    val modelId: String,
    val displayName: String,
    val hfRepoId: String,
    val fileName: String,
    val downloadUrl: String,
    val expectedSizeBytes: Long,
    val mmprojFileName: String? = null,
    val mmprojDownloadUrl: String? = null,
    val mmprojExpectedSizeBytes: Long = 0L,
    val category: ModelCategory = ModelCategory.CODING_EVERYDAY,
    val licenseLabel: String = "Hugging Face",
    val supportsVision: Boolean = false,
    val supportsMtp: Boolean = false
) {
    val totalExpectedBytes: Long get() = expectedSizeBytes + mmprojExpectedSizeBytes
    val hasMmproj: Boolean get() = !mmprojFileName.isNullOrBlank() && !mmprojDownloadUrl.isNullOrBlank()
}

/**
 * OkHttp client for live Hugging Face GGUF discovery, repo tree inspection,
 * and automatic `mmproj` companion matching.
 */
class HuggingFaceApiClient(
    private val okHttpClient: OkHttpClient = defaultHttpClient()
) {
    /**
     * Queries Hugging Face for GGUF models sorted by descending downloads.
     */
    suspend fun searchGgufModels(query: String, limit: Int = DEFAULT_SEARCH_LIMIT): Result<List<HfModelSummary>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val url = buildSearchUrl(query = query, limit = limit)
                val request = Request.Builder()
                    .url(url)
                    .header("Accept", "application/json")
                    .header("User-Agent", USER_AGENT)
                    .build()

                okHttpClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        throw IOException("Hugging Face search failed: HTTP ${response.code} ${response.message}")
                    }
                    val body = response.body?.string().orEmpty()
                    parseSearchResponse(body)
                }
            }
        }

    /**
     * Lists files in a Hugging Face repository branch including exact byte sizes (preferring LFS size).
     */
    suspend fun listRepoFiles(repoId: String, revision: String = "main"): Result<List<HfRepoFile>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val url = buildTreeUrl(repoId = repoId, revision = revision)
                val request = Request.Builder()
                    .url(url)
                    .header("Accept", "application/json")
                    .header("User-Agent", USER_AGENT)
                    .build()

                okHttpClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        throw IOException("Failed to inspect $repoId: HTTP ${response.code} ${response.message}")
                    }
                    val body = response.body?.string().orEmpty()
                    parseRepoTreeResponse(body)
                }
            }
        }

    companion object {
        const val API_BASE_URL = "https://huggingface.co/api/models"
        const val WEB_BASE_URL = "https://huggingface.co"
        const val DEFAULT_SEARCH_LIMIT = 20
        const val QWEN4B_ID = "qwen3.5-4b"
        const val QWEN4B_VISION_REPO = "unsloth/Qwen3.5-4B-GGUF"
        private const val USER_AGENT = "JarvisAndroid/1.0 (https://github.com/Kanhaiyamisra/Jarvis)"

        /**
         * Matches companion multimodal projector GGUF filenames across Hugging Face repos
         * (e.g., `mmproj-Q8_0.gguf`, `mmproj-LFM3-VL-2B-BF16.gguf`, `model-mmproj-f16.gguf`).
         */
        val MMProjRegex = Regex("[-_.]*mmproj[-_.].+\\.gguf$", RegexOption.IGNORE_CASE)

        private val json = Json { ignoreUnknownKeys = true }

        private val PREFERRED_QUANT_TOKENS = listOf(
            "Q4_K_M",
            "Q4_K_S",
            "Q4_0",
            "IQ4_XS",
            "Q5_K_M",
            "IQ3_S",
            "Q3_K_M",
            "Q8_0"
        )

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()

        fun buildSearchUrl(query: String, limit: Int = DEFAULT_SEARCH_LIMIT): String {
            val encodedQuery = URLEncoder.encode(query.trim(), StandardCharsets.UTF_8.name())
            val safeLimit = limit.coerceIn(1, 100)
            return "$API_BASE_URL?filter=gguf&sort=downloads&direction=-1&limit=$safeLimit&search=$encodedQuery"
        }

        fun buildTreeUrl(repoId: String, revision: String = "main"): String {
            val cleanRepo = repoId.trim().trim('/')
            val encodedRevision = encodePathSegment(revision.trim().ifBlank { "main" })
            return "$API_BASE_URL/$cleanRepo/tree/$encodedRevision"
        }

        fun buildResolveUrl(repoId: String, filePath: String, revision: String = "main"): String {
            val cleanRepo = repoId.trim().trim('/')
            val encodedRevision = encodePathSegment(revision.trim().ifBlank { "main" })
            val encodedFilePath = filePath
                .trim()
                .trimStart('/')
                .split('/')
                .joinToString("/") { encodePathSegment(it) }
            return "$WEB_BASE_URL/$cleanRepo/resolve/$encodedRevision/$encodedFilePath?download=true"
        }

        /**
         * Parses JSON returned by `/api/models?filter=gguf&...`.
         */
        fun parseSearchResponse(rawJson: String): List<HfModelSummary> {
            val trimmed = rawJson.trim()
            if (trimmed.isEmpty()) return emptyList()
            val array = json.parseToJsonElement(trimmed).jsonArray
            return array.mapNotNull { element ->
                val obj = element as? JsonObject ?: return@mapNotNull null
                val repoId = obj.stringOrNull("id") ?: obj.stringOrNull("modelId") ?: return@mapNotNull null
                val tags = (obj["tags"] as? JsonArray)
                    ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                    .orEmpty()
                val gatedValue = obj["gated"]
                val isGated = when (gatedValue) {
                    is JsonPrimitive -> gatedValue.booleanOrNull
                        ?: gatedValue.contentOrNull.let { !it.isNullOrBlank() && !it.equals("false", ignoreCase = true) }
                    else -> false
                }
                HfModelSummary(
                    repoId = repoId,
                    downloads = obj.longOrNull("downloads") ?: 0L,
                    likes = obj.intOrNull("likes") ?: 0,
                    lastModified = obj.stringOrNull("lastModified"),
                    tags = tags,
                    gated = isGated,
                    libraryName = obj.stringOrNull("library_name")
                )
            }
        }

        /**
         * Parses JSON returned by `/api/models/<repoId>/tree/<revision>`.
         * Extracts exact file size, preferring `lfs.size` when Git LFS metadata is present.
         */
        fun parseRepoTreeResponse(rawJson: String): List<HfRepoFile> {
            val trimmed = rawJson.trim()
            if (trimmed.isEmpty()) return emptyList()
            val array = json.parseToJsonElement(trimmed).jsonArray
            return array.mapNotNull { element ->
                val obj = element as? JsonObject ?: return@mapNotNull null
                val path = obj.stringOrNull("path") ?: return@mapNotNull null
                val type = obj.stringOrNull("type") ?: "file"
                val size = obj.longOrNull("size") ?: 0L
                val lfsSize = (obj["lfs"] as? JsonObject)?.longOrNull("size")
                HfRepoFile(
                    path = path,
                    sizeBytes = size,
                    lfsSizeBytes = lfsSize,
                    type = type
                )
            }
        }

        /**
         * Selects the best companion `mmproj` file from a repo file list.
         * Preference order: [preferredQuant] -> `Q8_0` -> `BF16` -> `F16` -> first match.
         */
        fun selectBestMmproj(
            files: List<HfRepoFile>,
            preferredQuant: String = "Q8_0"
        ): HfRepoFile? {
            val candidates = files.filter { it.isMmproj }
            if (candidates.isEmpty()) return null

            val normalizedPreferred = preferredQuant.trim().ifBlank { "Q8_0" }
            val priorityTokens = linkedSetOf(
                normalizedPreferred.uppercase(),
                "Q8_0",
                "BF16",
                "F16"
            )

            for (token in priorityTokens) {
                val match = candidates.firstOrNull { it.fileName.contains(token, ignoreCase = true) }
                if (match != null) return match
            }
            return candidates.first()
        }

        /**
         * Selects a sensible default non-mmproj GGUF quantization for mobile RAM.
         */
        fun selectBestQuantFile(files: List<HfRepoFile>): HfRepoFile? {
            val candidates = files.filter { it.isGguf && !it.isMmproj }
            if (candidates.isEmpty()) return null
            for (token in PREFERRED_QUANT_TOKENS) {
                val match = candidates.firstOrNull { it.fileName.contains(token, ignoreCase = true) }
                if (match != null) return match
            }
            return candidates.minByOrNull { if (it.exactSizeBytes > 0L) it.exactSizeBytes else Long.MAX_VALUE }
        }

        /**
         * Builds a concrete [DownloadTargetSpec] for a curated catalog model.
         *
         * For `Qwen3.5-4B`, strictly enforces mutual exclusion between:
         * - [Qwen4bVariant.MTP_SPEED]: `unsloth/Qwen3.5-4B-MTP-GGUF` / `Qwen3.5-4B-MTP-Q4_K_M.gguf` (NO mmproj).
         * - [Qwen4bVariant.VISION]: `unsloth/Qwen3.5-4B-GGUF` / `Qwen3.5-4B-Q4_K_M.gguf` + `mmproj-Q8_0.gguf` (MTP OFF).
         */
        fun buildCuratedDownloadTarget(
            spec: CuratedModelSpec,
            qwen4bVariant: Qwen4bVariant = Qwen4bVariant.MTP_SPEED,
            useAltQuant: Boolean = false,
            repoFiles: List<HfRepoFile>? = null
        ): DownloadTargetSpec {
            if (spec.id == QWEN4B_ID) {
                return when (qwen4bVariant) {
                    Qwen4bVariant.TEXT_ONLY -> {
                        val textFileName = spec.altFileName ?: spec.defaultFileName
                        val mainFile = repoFiles
                            ?.firstOrNull { it.fileName.equals(textFileName, ignoreCase = true) }
                        val resolvedMainPath = mainFile?.path ?: textFileName
                        val resolvedMainSize = mainFile?.exactSizeBytes?.takeIf { it > 0L }
                            ?: (2740L * 1024L * 1024L)
                        DownloadTargetSpec(
                            modelId = spec.id,
                            displayName = "${spec.displayName} (Text-Only)",
                            hfRepoId = QWEN4B_VISION_REPO,
                            fileName = resolvedMainPath.substringAfterLast('/'),
                            downloadUrl = buildResolveUrl(QWEN4B_VISION_REPO, resolvedMainPath),
                            expectedSizeBytes = resolvedMainSize,
                            mmprojFileName = null,
                            mmprojDownloadUrl = null,
                            mmprojExpectedSizeBytes = 0L,
                            category = spec.category,
                            licenseLabel = spec.licenseLabel,
                            supportsVision = false,
                            supportsMtp = false
                        )
                    }
                    Qwen4bVariant.MTP_SPEED -> {
                        val file = repoFiles
                            ?.firstOrNull { it.fileName.equals(spec.defaultFileName, ignoreCase = true) }
                        val fileName = file?.path ?: spec.defaultFileName
                        val expectedSize = file?.exactSizeBytes?.takeIf { it > 0L } ?: spec.approxSizeBytes
                        DownloadTargetSpec(
                            modelId = spec.id,
                            displayName = "${spec.displayName} (MTP Speed)",
                            hfRepoId = spec.hfRepoId,
                            fileName = fileName.substringAfterLast('/'),
                            downloadUrl = buildResolveUrl(spec.hfRepoId, fileName),
                            expectedSizeBytes = expectedSize,
                            mmprojFileName = null,
                            mmprojDownloadUrl = null,
                            mmprojExpectedSizeBytes = 0L,
                            category = spec.category,
                            licenseLabel = spec.licenseLabel,
                            supportsVision = false,
                            supportsMtp = true
                        )
                    }
                    Qwen4bVariant.VISION -> {
                        val visionFileName = spec.altFileName ?: spec.defaultFileName
                        val mainFile = repoFiles
                            ?.firstOrNull { it.fileName.equals(visionFileName, ignoreCase = true) }
                        val resolvedMainPath = mainFile?.path ?: visionFileName
                        val resolvedMainSize = mainFile?.exactSizeBytes?.takeIf { it > 0L }
                            ?: (2740L * 1024L * 1024L)

                        val matchedMmproj = repoFiles?.let { selectBestMmproj(it, spec.mmprojPreferredQuant) }
                        val mmprojPath = matchedMmproj?.path ?: spec.mmprojFileName
                        val mmprojSize = matchedMmproj?.exactSizeBytes?.takeIf { it > 0L } ?: spec.mmprojSizeBytes

                        DownloadTargetSpec(
                            modelId = spec.id,
                            displayName = "${spec.displayName} (Vision + mmproj)",
                            hfRepoId = QWEN4B_VISION_REPO,
                            fileName = resolvedMainPath.substringAfterLast('/'),
                            downloadUrl = buildResolveUrl(QWEN4B_VISION_REPO, resolvedMainPath),
                            expectedSizeBytes = resolvedMainSize,
                            mmprojFileName = mmprojPath?.substringAfterLast('/'),
                            mmprojDownloadUrl = mmprojPath?.let { buildResolveUrl(QWEN4B_VISION_REPO, it) },
                            mmprojExpectedSizeBytes = if (mmprojPath != null) mmprojSize else 0L,
                            category = spec.category,
                            licenseLabel = spec.licenseLabel,
                            supportsVision = true,
                            supportsMtp = false
                        )
                    }
                }
            }

            val chosenFileName = if (useAltQuant && !spec.altFileName.isNullOrBlank()) {
                spec.altFileName!!
            } else {
                spec.defaultFileName
            }
            val matchedMain = repoFiles?.firstOrNull { it.fileName.equals(chosenFileName, ignoreCase = true) }
            val resolvedMainPath = matchedMain?.path ?: chosenFileName
            val resolvedMainSize = matchedMain?.exactSizeBytes?.takeIf { it > 0L }
                ?: if (useAltQuant && spec.id == "nanbeige4.3-3b") 2570L * 1024L * 1024L else spec.approxSizeBytes

            val matchedMmproj = repoFiles?.let { selectBestMmproj(it, spec.mmprojPreferredQuant) }
            val mmprojPath = matchedMmproj?.path ?: spec.mmprojFileName
            val mmprojSize = matchedMmproj?.exactSizeBytes?.takeIf { it > 0L } ?: spec.mmprojSizeBytes

            return DownloadTargetSpec(
                modelId = spec.id,
                displayName = spec.displayName,
                hfRepoId = spec.hfRepoId,
                fileName = resolvedMainPath.substringAfterLast('/'),
                downloadUrl = buildResolveUrl(spec.hfRepoId, resolvedMainPath),
                expectedSizeBytes = resolvedMainSize,
                mmprojFileName = mmprojPath?.substringAfterLast('/'),
                mmprojDownloadUrl = mmprojPath?.let { buildResolveUrl(spec.hfRepoId, it) },
                mmprojExpectedSizeBytes = if (mmprojPath != null) mmprojSize else 0L,
                category = spec.category,
                licenseLabel = spec.licenseLabel,
                supportsVision = spec.supportsVision || mmprojPath != null,
                supportsMtp = spec.supportsMtp && mmprojPath == null
            )
        }

        /**
         * Builds a [DownloadTargetSpec] for an arbitrary Hugging Face search result.
         */
        fun buildHfDownloadTarget(
            repoId: String,
            mainFile: HfRepoFile,
            mmprojFile: HfRepoFile? = null,
            licenseLabel: String = "Hugging Face"
        ): DownloadTargetSpec {
            val safeId = ("hf_" + repoId + "_" + mainFile.fileName.removeSuffix(".gguf"))
                .lowercase()
                .replace(Regex("[^a-z0-9._-]+"), "_")
                .trim('_')
                .take(80)
            val displayBase = repoId.substringAfterLast('/')
                .removeSuffix("-GGUF")
                .removeSuffix("-gguf")
            return DownloadTargetSpec(
                modelId = safeId,
                displayName = displayBase,
                hfRepoId = repoId,
                fileName = mainFile.fileName,
                downloadUrl = buildResolveUrl(repoId, mainFile.path),
                expectedSizeBytes = mainFile.exactSizeBytes,
                mmprojFileName = mmprojFile?.fileName,
                mmprojDownloadUrl = mmprojFile?.let { buildResolveUrl(repoId, it.path) },
                mmprojExpectedSizeBytes = mmprojFile?.exactSizeBytes ?: 0L,
                category = ModelCategory.CODING_EVERYDAY,
                licenseLabel = licenseLabel,
                supportsVision = mmprojFile != null,
                supportsMtp = mmprojFile == null && mainFile.fileName.contains("MTP", ignoreCase = true)
            )
        }

        private fun encodePathSegment(segment: String): String =
            URLEncoder.encode(segment, StandardCharsets.UTF_8.name()).replace("+", "%20")

        private fun JsonObject.stringOrNull(key: String): String? =
            (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

        private fun JsonObject.longOrNull(key: String): Long? =
            (this[key] as? JsonPrimitive)?.longOrNull

        private fun JsonObject.intOrNull(key: String): Int? =
            (this[key] as? JsonPrimitive)?.intOrNull
    }
}
