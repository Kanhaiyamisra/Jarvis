package io.github.kanhaiyamisra.jarvis.hardware

import kotlin.math.ceil

/**
 * KV cache element quantization supported by llama.cpp.
 */
enum class KvCacheQuant(val llamaFlag: String, val bytesPerElement: Double) {
    F16("f16", 2.0),
    Q8_0("q8_0", 34.0 / 32.0), // 1.0625 B/elem (34-byte block per 32 weights)
    Q4_0("q4_0", 18.0 / 32.0)  // 0.5625 B/elem (18-byte block per 32 weights)
}

/**
 * RAM compatibility badge displayed in Model Store & Settings.
 */
enum class RamFitBadge {
    FAST_FIT,
    SAFE_FIT,
    TIGHT_FIT,
    OOM_RISK
}

/**
 * Profile mode affecting runtime overhead (Workspace Pi vs On-Demand Assistant Overlay).
 */
enum class RuntimeProfile(val overheadBytes: Long) {
    WORKSPACE_WITH_PI(380L * MemorySnapshot.MIB),
    ASSISTANT_OVERLAY(160L * MemorySnapshot.MIB)
}

/**
 * Output of the Per-Model Safe/Hard Context calculator.
 */
data class ContextBudgetResult(
    val kvBytesPerTokenF16: Double,
    val kvBytesPerTokenQ8: Double,
    val kvBytesPerTokenQ4: Double,
    val fixedStateBytes: Long,
    val selectedKvQuant: KvCacheQuant,
    val safeRecommendedContext: Int,
    val hardCrashCeiling: Int,
    val estimatedRssAtSafeBytes: Long,
    val ramFitBadge: RamFitBadge,
    val warnings: List<String>
) {
    fun estimateKvBytes(contextTokens: Int, quant: KvCacheQuant = selectedKvQuant): Long {
        val perToken = when (quant) {
            KvCacheQuant.F16 -> kvBytesPerTokenF16
            KvCacheQuant.Q8_0 -> kvBytesPerTokenQ8
            KvCacheQuant.Q4_0 -> kvBytesPerTokenQ4
        }
        return fixedStateBytes + ceil(perToken * contextTokens.coerceAtLeast(0)).toLong()
    }
}

/**
 * Calculates exact per-model KV memory and dynamic safe/hard context limits
 * using GGUF metadata + live `/proc/meminfo` MemAvailable.
 */
object ContextBudgetCalculator {

    private val CONTEXT_STEPS = listOf(1024, 2048, 4096, 6144, 8192, 12288, 16384, 24576, 32768, 49152, 65536)

    // Safety reserves kept free for HyperOS / Android LMKD headroom
    const val DEFAULT_SOFT_RESERVE_BYTES: Long = 520L * MemorySnapshot.MIB
    const val DEFAULT_HARD_RESERVE_BYTES: Long = 280L * MemorySnapshot.MIB
    // Prevent first-run auto-loading of 32k ctx on 8 GB phones; user can always type ANY value manually.
    const val DEFAULT_AUTO_SAFE_CAP: Int = 8192

    fun calculate(
        metadata: GgufModelMetadata,
        availableRamBytes: Long,
        selectedKvQuant: KvCacheQuant = KvCacheQuant.Q4_0,
        profile: RuntimeProfile = RuntimeProfile.WORKSPACE_WITH_PI,
        mmprojFileBytes: Long = 0L,
        softReserveBytes: Long = DEFAULT_SOFT_RESERVE_BYTES,
        hardReserveBytes: Long = DEFAULT_HARD_RESERVE_BYTES,
        maxUiCap: Int = 32768,
        autoSafeCap: Int = DEFAULT_AUTO_SAFE_CAP
    ): ContextBudgetResult {
        val warnings = mutableListOf<String>()

        val effectiveKvLayers = metadata.effectiveKvLayers.coerceAtLeast(1)
        val kvElemsPerToken = effectiveKvLayers.toDouble() *
            metadata.kvHeadCountPerFullLayer.coerceAtLeast(1).toDouble() *
            (metadata.keyLength + metadata.valueLength).toDouble()

        val f16PerTok = kvElemsPerToken * KvCacheQuant.F16.bytesPerElement
        val q8PerTok = kvElemsPerToken * KvCacheQuant.Q8_0.bytesPerElement
        val q4PerTok = kvElemsPerToken * KvCacheQuant.Q4_0.bytesPerElement

        // Fixed state for SWA layers + DeltaNet / gated short-conv recurrent layers
        val swaStateBytes = if (metadata.slidingWindowLayers > 0 && metadata.slidingWindow > 0) {
            val swaPerTok = metadata.slidingWindowLayers.toDouble() *
                metadata.kvHeadCountPerFullLayer.coerceAtLeast(1).toDouble() *
                (metadata.keyLength + metadata.valueLength).toDouble() *
                selectedKvQuant.bytesPerElement
            ceil(swaPerTok * metadata.slidingWindow).toLong()
        } else 0L

        val recurrentStateBytes = if (metadata.recurrentOrConvLayers > 0) {
            // Conservative bound (~1 MiB per DeltaNet/conv layer at FP32/FP16 state)
            metadata.recurrentOrConvLayers.toLong() * MemorySnapshot.MIB
        } else 0L

        val fixedStateBytes = swaStateBytes + recurrentStateBytes

        val baseRssBytes = metadata.weightFileBytes +
            mmprojFileBytes +
            profile.overheadBytes +
            fixedStateBytes

        val selectedPerTok = when (selectedKvQuant) {
            KvCacheQuant.F16 -> f16PerTok
            KvCacheQuant.Q8_0 -> q8PerTok
            KvCacheQuant.Q4_0 -> q4PerTok
        }

        val nativeCap = metadata.contextLength.coerceAtLeast(1024).coerceAtMost(maxUiCap)
        val candidateSteps = CONTEXT_STEPS.filter { it <= nativeCap }.ifEmpty { listOf(nativeCap) }

        val safeBudgetForKv = (availableRamBytes - softReserveBytes - baseRssBytes).coerceAtLeast(0L)
        val hardBudgetForKv = (availableRamBytes - hardReserveBytes - baseRssBytes).coerceAtLeast(0L)

        val rawSafeCtx = candidateSteps.lastOrNull { step ->
            ceil(selectedPerTok * step).toLong() <= safeBudgetForKv
        } ?: 0
        val safeCtx = if (autoSafeCap > 0) rawSafeCtx.coerceAtMost(autoSafeCap) else rawSafeCtx

        val hardCtx = candidateSteps.lastOrNull { step ->
            ceil(selectedPerTok * step).toLong() <= hardBudgetForKv
        } ?: 0

        if (metadata.isLoopedTransformer) {
            warnings += "Looped transformer detected (${metadata.blockCount}×${metadata.loopCount} = ${metadata.effectiveKvLayers} KV passes) — high KV memory usage."
        }
        if (mmprojFileBytes > 0L) {
            warnings += "Vision mmproj adds ~${mmprojFileBytes / MemorySnapshot.MIB} MiB; MTP speed mode must stay OFF."
        }
        if (metadata.architecture.contains("nanbeige", ignoreCase = true) && selectedKvQuant != KvCacheQuant.Q4_0) {
            warnings += "Nanbeige4.3-3B recommended with q4_0 KV and 8k context on 8 GB RAM."
        }

        val badge = when {
            hardCtx == 0 || rawSafeCtx == 0 && hardCtx < 2048 -> {
                warnings += "Insufficient free RAM for safe loading at current settings."
                RamFitBadge.OOM_RISK
            }
            rawSafeCtx >= 16384 && baseRssBytes <= 2100L * MemorySnapshot.MIB -> RamFitBadge.FAST_FIT
            rawSafeCtx >= 8192 && baseRssBytes <= 3100L * MemorySnapshot.MIB -> RamFitBadge.SAFE_FIT
            else -> {
                warnings += "Tight RAM fit — close heavy apps and keep quantized disk KV enabled."
                RamFitBadge.TIGHT_FIT
            }
        }

        val rssAtSafe = if (safeCtx > 0) {
            baseRssBytes + ceil(selectedPerTok * safeCtx).toLong()
        } else {
            baseRssBytes
        }

        return ContextBudgetResult(
            kvBytesPerTokenF16 = f16PerTok,
            kvBytesPerTokenQ8 = q8PerTok,
            kvBytesPerTokenQ4 = q4PerTok,
            fixedStateBytes = fixedStateBytes,
            selectedKvQuant = selectedKvQuant,
            safeRecommendedContext = safeCtx,
            hardCrashCeiling = hardCtx,
            estimatedRssAtSafeBytes = rssAtSafe,
            ramFitBadge = badge,
            warnings = warnings
        )
    }
}
