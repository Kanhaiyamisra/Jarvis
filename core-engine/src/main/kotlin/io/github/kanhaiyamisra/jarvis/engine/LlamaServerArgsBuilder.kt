package io.github.kanhaiyamisra.jarvis.engine

/**
 * Pure Kotlin CLI builder for pinned `ggml-org/llama.cpp` b13648 `llama-server`.
 *
 * Enforces all Phase 0.5 / Phase 1 safety invariants:
 * - Strictly NEVER emits `mlock` (always `-lm mmap` for Android LMKD safety).
 * - Strictly FORBIDS combining `--mmproj` with `--spec-type draft-mtp` (crashes upstream #30698).
 * - Forces `-np 1` when `DRAFT_MTP` is active (Unsloth requirement).
 * - Keeps `-fa on` and quantized KV (`q4_0`/`q8_0`) explicit.
 * - Requires `--cache-ram > 0` whenever `--cache-disk` is configured.
 */
object LlamaServerArgsBuilder {

    const val PINNED_ENGINE_TAG = "b13648"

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

        // CRITICAL MUTUAL-EXCLUSION GUARD:
        // Unsloth Qwen3.5-4B-MTP-GGUF explicitly rejects --mmproj with MTP, and
        // upstream llama.cpp hits GGML_ASSERT(ubatch->embd_state) (#30698).
        if (config.mmprojFile != null && config.speculativeMode == SpeculativeMode.DRAFT_MTP) {
            throw IllegalArgumentException(
                "Mutual exclusion violation: --mmproj cannot be combined with --spec-type draft-mtp. " +
                    "Select either Vision Mode (--mmproj, MTP off) or MTP Speed Mode (--mmproj off)."
            )
        }

        if (config.speculativeMode == SpeculativeMode.DRAFT_DFLASH2 && config.draftModelFile == null) {
            throw IllegalArgumentException("DRAFT_DFLASH2 requires a companion draftModelFile (-md).")
        }

        val threadPlan = config.topology.computeThreadPlan(
            thermalLevel = config.thermalLevel,
            batteryPercent = config.batteryPercent
        )

        val effectiveSlots = if (config.speculativeMode == SpeculativeMode.DRAFT_MTP) {
            1 // Unsloth MTP requires -np 1
        } else {
            config.parallelSlots.coerceAtLeast(1)
        }

        val args = mutableListOf(
            executablePath,
            "-m", config.modelFile.absolutePath,
            "--host", config.host,
            "--port", config.port.toString(),
            "-c", config.contextSize.toString(),
            "-np", effectiveSlots.toString(),
            // Memory safety: mmap ON, mlock strictly OFF
            "-lm", "mmap",
            // Quantized KV + Flash Attention
            "-fa", "on",
            "-ctk", config.kvQuant.llamaFlag,
            "-ctv", config.kvQuant.llamaFlag,
            // Big.LITTLE thread & affinity policy
            "-t", threadPlan.decodeThreads.toString(),
            "-tb", threadPlan.batchThreads.toString(),
            "-C", threadPlan.decodeMaskHex,
            "-Cb", threadPlan.batchMaskHex,
            // Reasoning control (Non-Thinking default)
            "--reasoning", config.reasoningMode.llamaFlag
        )

        if (config.useJinja) {
            args += "--jinja"
        }

        // Vision multimodal projector (mutually exclusive with DRAFT_MTP)
        config.mmprojFile?.let { mmproj ->
            args += listOf("--mmproj", mmproj.absolutePath)
        }

        // Speculative decoding flags
        if (config.speculativeMode != SpeculativeMode.NONE) {
            args += listOf("--spec-type", config.speculativeMode.llamaFlag)
            config.draftModelFile?.let { draft ->
                args += listOf("-md", draft.absolutePath)
            }
        }

        // Disk-backed quantized KV prompt cache (requires --cache-ram enabled!)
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

        // Explicitly skip GPU offloading unless user opted into GPU mode on an eligible device
        if (config.backendMode != io.github.kanhaiyamisra.jarvis.hardware.BackendMode.GPU) {
            args += listOf("-ngl", "0")
        }

        return args
    }
}
