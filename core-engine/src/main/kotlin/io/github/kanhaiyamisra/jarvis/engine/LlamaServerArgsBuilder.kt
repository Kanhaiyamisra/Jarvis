package io.github.kanhaiyamisra.jarvis.engine

import io.github.kanhaiyamisra.jarvis.hardware.KvCacheQuant

/**
 * Pure Kotlin CLI builder for pinned `ggml-org/llama.cpp` b13648 `llama-server`.
 *
 * Enforces all Phase 0.5 / v1.0.2 safety & SM4450 performance invariants:
 * - Strictly NEVER emits `mlock` (always `-lm mmap` for Android LMKD safety).
 * - Strictly FORBIDS combining `--mmproj` with `--spec-type draft-mtp` (crashes upstream #30698).
 * - Forces `-np 1` for single high-speed persistent slot and MTP compatibility.
 * - Optimal SM4450 batching (`-b 512 -ub 256`), prefix reuse (`--cache-reuse 256`,
 *   `--slot-prompt-similarity 0.5`), raised priority (`--prio 2`), Flash Attention (`-fa on`).
 * - Smart KV quant helper: `q8_0` default on <=2.5B (<2.0 GB Q4) models below 16k ctx;
 *   `q4_0` on >=3B models or >=16k ctx.
 * - Requires `--cache-ram > 0` whenever `--cache-disk` is configured.
 */
object LlamaServerArgsBuilder {

    const val PINNED_ENGINE_TAG = "b13648"

    fun recommendedKvQuantFor(modelSizeBytes: Long, contextTokens: Int): KvCacheQuant {
        val twoGiB = 2_000L * 1024L * 1024L
        return if (modelSizeBytes in 1L..twoGiB && contextTokens < 16_384) {
            KvCacheQuant.Q8_0
        } else {
            KvCacheQuant.Q4_0
        }
    }

    fun build(executablePath: String, config: ServerLaunchConfig): List<String> {
        require(config.contextSize >= 512) {
            "Context size must be >= 512 tokens (got ${config.contextSize})"
        }
        require(config.host == "127.0.0.1" || config.host == "::1") {
            "Jarvis llama-server must bind to loopback only (got ${config.host})"
        }
        require(config.port in 1024..65535) {
            "Invalid loopback port: ${config.port}"
        }

        if (config.mmprojFile != null && config.speculativeMode == SpeculativeMode.DRAFT_MTP) {
            throw IllegalArgumentException(
                "Mutual exclusion violation: --mmproj cannot be combined with --spec-type draft-mtp. " +
                    "Select Text-Only (Fast), MTP Speed Mode (--mmproj off), or Vision Mode (MTP off)."
            )
        }

        if (config.speculativeMode == SpeculativeMode.DRAFT_DFLASH2 && config.draftModelFile == null) {
            throw IllegalArgumentException("DRAFT_DFLASH2 requires a companion draftModelFile (-md).")
        }

        val threadPlan = config.topology.computeThreadPlan(
            thermalLevel = config.thermalLevel,
            batteryPercent = config.batteryPercent
        )

        val effectiveDecodeThreads = if (config.overrideDecodeThreads > 0) {
            config.overrideDecodeThreads.coerceIn(1, config.topology.totalCores.coerceAtLeast(1))
        } else {
            threadPlan.decodeThreads
        }
        val effectiveBatchThreads = if (config.overrideBatchThreads > 0) {
            config.overrideBatchThreads.coerceIn(1, config.topology.totalCores.coerceAtLeast(1))
        } else {
            threadPlan.batchThreads
        }

        val orderedCores = (config.topology.performanceCores.sortedDescending() +
            config.topology.efficiencyCores.sortedDescending()).distinct()
        val decodeMaskHex = if (config.overrideDecodeThreads > 0 && orderedCores.isNotEmpty()) {
            config.topology.buildHexMask(orderedCores.take(effectiveDecodeThreads))
        } else {
            threadPlan.decodeMaskHex
        }
        val batchMaskHex = if (config.overrideBatchThreads > 0 && orderedCores.isNotEmpty()) {
            config.topology.buildHexMask(orderedCores.take(effectiveBatchThreads))
        } else {
            threadPlan.batchMaskHex
        }

        val effectiveSlots = if (config.speculativeMode == SpeculativeMode.DRAFT_MTP) {
            1
        } else {
            config.parallelSlots.coerceAtLeast(1)
        }

        val effBatch = config.batchSize.coerceIn(64, 2048)
        val effUbatch = config.ubatchSize.coerceIn(32, effBatch)

        val args = mutableListOf(
            executablePath,
            "-m", config.modelFile.absolutePath,
            "--host", config.host,
            "--port", config.port.toString(),
            "-c", config.contextSize.toString(),
            "-np", effectiveSlots.toString(),
            "-b", effBatch.toString(),
            "-ub", effUbatch.toString(),
            // Memory safety: mmap ON, mlock strictly OFF
            "-lm", "mmap",
            // Quantized KV + Flash Attention
            "-fa", "on",
            "-ctk", config.kvQuant.llamaFlag,
            "-ctv", config.kvQuant.llamaFlag,
            // Big.LITTLE asymmetric thread & affinity policy + raised decode priority
            "-t", effectiveDecodeThreads.toString(),
            "-tb", effectiveBatchThreads.toString(),
            "-C", decodeMaskHex,
            "-Cb", batchMaskHex,
            "--prio", config.priorityLevel.coerceIn(-1, 2).toString(),
            // Prefix reuse & single-slot prompt cache for near-instant Pi follow-up TTFT
            "--slot-prompt-similarity", String.format(java.util.Locale.US, "%.2f", config.slotPromptSimilarity.coerceIn(0f, 1f)),
            // Reasoning control (Non-Thinking default)
            "--reasoning", config.reasoningMode.llamaFlag
        )

        // Enable --cache-reuse for non-mmproj text/coding turns (KV shifting)
        if (config.cacheReuseTokens > 0 && config.mmprojFile == null && effectiveSlots == 1) {
            args += listOf("--cache-reuse", config.cacheReuseTokens.toString())
        }

        if (config.useJinja) {
            args += "--jinja"
        }

        config.mmprojFile?.let { mmproj ->
            args += listOf("--mmproj", mmproj.absolutePath)
        }

        if (config.speculativeMode != SpeculativeMode.NONE) {
            args += listOf("--spec-type", config.speculativeMode.llamaFlag)
            config.draftModelFile?.let { draft ->
                args += listOf("-md", draft.absolutePath)
            }
        }

        if (config.cacheDiskDir != null) {
            val ramMiB = config.cacheRamMiB.coerceAtLeast(128)
            args += listOf(
                "--cache-ram", ramMiB.toString(),
                "--cache-disk", config.cacheDiskDir.absolutePath,
                "--cache-disk-max-size", config.cacheDiskMaxMiB.coerceAtLeast(128).toString(),
                "--cache-disk-min-tokens", config.cacheDiskMinTokens.coerceAtLeast(64).toString()
            )
        } else {
            args += listOf("--cache-ram", config.cacheRamMiB.coerceAtLeast(0).toString())
        }

        config.slotSaveDir?.let { slotDir ->
            args += listOf("--slot-save-path", slotDir.absolutePath)
        }

        if (config.backendMode != io.github.kanhaiyamisra.jarvis.hardware.BackendMode.GPU) {
            args += listOf("-ngl", "0")
        }

        return args
    }
}
