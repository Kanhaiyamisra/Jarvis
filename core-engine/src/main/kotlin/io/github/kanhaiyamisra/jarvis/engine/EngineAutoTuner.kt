package io.github.kanhaiyamisra.jarvis.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets

/**
 * Result of a real on-device micro-benchmark run against the loaded local `llama-server`.
 */
data class BenchmarkResult(
    val ttftMs: Long,
    val prefillTps: Double,
    val decodeTps: Double,
    val promptTokens: Int,
    val predictedTokens: Int,
    val decodeThreads: Int,
    val batchThreads: Int,
    val ubatchSize: Int
) {
    fun toCompactSummary(): String =
        "Decode %.1f t/s · Prefill %.1f t/s · TTFT %d ms (t=%d, tb=%d, ub=%d)".format(
            java.util.Locale.US, decodeTps, prefillTps, ttftMs, decodeThreads, batchThreads, ubatchSize
        )
}

/**
 * Result of sweeping thread counts (`t = 2, 3, 4, 6`) to optimize for the exact device SoC.
 */
data class TuneProfileResult(
    val bestDecodeThreads: Int,
    val bestBatchThreads: Int,
    val bestUbatchSize: Int,
    val bestResult: BenchmarkResult,
    val allRuns: List<BenchmarkResult>
)

/**
 * Real on-device speed benchmarker & SM4450 thread-count auto-tuner hitting loopback `/completion`.
 * ZERO mocked numbers — reports exact `timings` returned by `llama-server`.
 */
object EngineAutoTuner {

    private const val BENCH_PROMPT =
        "Write a concise 3-line Python function that computes the Fibonacci sequence iteratively."

    suspend fun runSingleBenchmark(
        baseUrl: String,
        decodeThreads: Int,
        batchThreads: Int,
        ubatchSize: Int,
        nPredict: Int = 36
    ): Result<BenchmarkResult> = withContext(Dispatchers.IO) {
        runCatching {
            val payload = """{"prompt":"$BENCH_PROMPT","n_predict":$nPredict,"temperature":0.0,"cache_prompt":false,"stream":false}"""
            val t0 = System.nanoTime()
            val conn = (URL("${baseUrl.trimEnd('/')}/completion").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 5_000
                readTimeout = 60_000
                setRequestProperty("Content-Type", "application/json")
            }
            conn.outputStream.use { it.write(payload.toByteArray(StandardCharsets.UTF_8)) }
            val code = conn.responseCode
            val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()
            conn.disconnect()
            if (code !in 200..299) {
                throw IllegalStateException("Benchmark HTTP $code: ${body.take(180)}")
            }
            val elapsedMs = ((System.nanoTime() - t0) / 1_000_000L).coerceAtLeast(1L)
            val promptMs = extractDouble(body, "prompt_ms") ?: 0.0
            val promptPerSec = extractDouble(body, "prompt_per_second") ?: 0.0
            val predPerSec = extractDouble(body, "predicted_per_second") ?: 0.0
            val promptN = extractDouble(body, "prompt_n")?.toInt() ?: 0
            val predN = extractDouble(body, "predicted_n")?.toInt() ?: 0
            val ttft = if (promptMs > 0.0) promptMs.toLong() else elapsedMs

            BenchmarkResult(
                ttftMs = ttft,
                prefillTps = promptPerSec,
                decodeTps = predPerSec,
                promptTokens = promptN,
                predictedTokens = predN,
                decodeThreads = decodeThreads,
                batchThreads = batchThreads,
                ubatchSize = ubatchSize
            )
        }
    }

    /**
     * Sweeps candidate decode thread counts (`2, 3, 4, 6` bounded by device cores) by briefly
     * restarting the loaded server config and keeping the fastest measured profile.
     */
    suspend fun autoTune(
        backend: LlamaServerBackend,
        baseConfig: ServerLaunchConfig,
        onProgress: (String) -> Unit = {}
    ): Result<TuneProfileResult> {
        val maxCores = baseConfig.topology.totalCores.coerceAtLeast(2)
        val candidates = listOf(2, 3, 4, 6).filter { it <= maxCores }.distinct()
        val results = mutableListOf<BenchmarkResult>()
        val batchThreads = if (maxCores >= 8) 6 else maxCores
        val ubatch = baseConfig.ubatchSize.coerceIn(128, 512)

        for (t in candidates) {
            onProgress("Benchmarking t=$t decode threads…")
            val cfg = baseConfig.copy(
                overrideDecodeThreads = t,
                overrideBatchThreads = batchThreads,
                ubatchSize = ubatch,
                contextSize = minOf(baseConfig.contextSize, 4096)
            )
            val startRes = backend.start(cfg)
            if (startRes.isFailure) continue
            val bench = runSingleBenchmark(startRes.getOrThrow(), t, batchThreads, ubatch, nPredict = 28)
            bench.getOrNull()?.let { results += it }
        }

        if (results.isEmpty()) {
            return Result.failure(IllegalStateException("Auto-tune could not complete any benchmark pass."))
        }
        val best = results.maxByOrNull { it.decodeTps }!!
        onProgress("Optimal: t=${best.decodeThreads} (${String.format(java.util.Locale.US, "%.1f", best.decodeTps)} t/s). Restoring model…")
        backend.start(
            baseConfig.copy(
                overrideDecodeThreads = best.decodeThreads,
                overrideBatchThreads = best.batchThreads,
                ubatchSize = best.ubatchSize
            )
        )
        return Result.success(
            TuneProfileResult(
                bestDecodeThreads = best.decodeThreads,
                bestBatchThreads = best.batchThreads,
                bestUbatchSize = best.ubatchSize,
                bestResult = best,
                allRuns = results
            )
        )
    }

    private fun extractDouble(json: String, field: String): Double? {
        val regex = Regex("\"$field\"\\s*:\\s*([0-9]+(?:\\.[0-9]+)?)")
        return regex.find(json)?.groupValues?.getOrNull(1)?.toDoubleOrNull()
    }
}
