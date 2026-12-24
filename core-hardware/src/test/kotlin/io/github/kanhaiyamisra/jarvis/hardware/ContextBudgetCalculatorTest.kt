package io.github.kanhaiyamisra.jarvis.hardware

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextBudgetCalculatorTest {

    private val mib = MemorySnapshot.MIB

    @Test
    fun qwen35_4bKvMathMatchesExactSpecAndDropsWithMmproj() {
        val meta = GgufModelMetadata(
            version = 3,
            tensorCount = 0,
            kvCount = 0,
            architecture = "qwen35",
            modelName = "Qwen3.5-4B",
            blockCount = 32,
            fullAttentionLayers = 8,
            slidingWindowLayers = 0,
            recurrentOrConvLayers = 24,
            contextLength = 262144,
            embeddingLength = 2560,
            attentionHeadCount = 16,
            kvHeadCountPerFullLayer = 4,
            keyLength = 256,
            valueLength = 256,
            slidingWindow = 0,
            loopCount = 1,
            nextnPredictLayers = 1,
            weightFileBytes = 2830L * mib // ~2.83 GB
        )

        // With 4.2 GiB reclaimed HyperOS budget, text-only fits 16k safely
        val textResult = ContextBudgetCalculator.calculate(
            metadata = meta,
            availableRamBytes = 4300L * mib,
            selectedKvQuant = KvCacheQuant.Q4_0
        )

        // 8 * 4 * (256+256) * 2 = 32,768 B/tok FP16 = 32 KiB/tok
        assertEquals(32_768.0, textResult.kvBytesPerTokenF16, 0.1)
        // 16k q4_0 linear KV = 144 MiB (+ 24 MiB DeltaNet state = 168 MiB)
        assertEquals(168L * mib, textResult.estimateKvBytes(16384, KvCacheQuant.Q4_0))
        // Default Auto-Safe cap protects 8 GB HyperOS phones from 32k hang
        assertEquals(ContextBudgetCalculator.DEFAULT_AUTO_SAFE_CAP, textResult.safeRecommendedContext)
        assertEquals(RamFitBadge.TIGHT_FIT, textResult.ramFitBadge)

        val uncappedText = ContextBudgetCalculator.calculate(
            metadata = meta,
            availableRamBytes = 4300L * mib,
            selectedKvQuant = KvCacheQuant.Q4_0,
            autoSafeCap = 32768
        )
        assertTrue(uncappedText.safeRecommendedContext >= 16384)

        // Adding 512 MiB mmproj reduces safe context ceiling and warns MTP off
        val visionResult = ContextBudgetCalculator.calculate(
            metadata = meta,
            availableRamBytes = 4300L * mib,
            selectedKvQuant = KvCacheQuant.Q4_0,
            mmprojFileBytes = 512L * mib,
            autoSafeCap = 32768
        )
        assertTrue(visionResult.safeRecommendedContext < uncappedText.safeRecommendedContext)
        assertTrue(visionResult.warnings.any { it.contains("MTP", ignoreCase = true) })
    }

    @Test
    fun nanbeige43LoopedTransformerComputes792MiBAt16kQ4() {
        val meta = GgufModelMetadata(
            version = 3,
            tensorCount = 0,
            kvCount = 0,
            architecture = "nanbeige",
            modelName = "Nanbeige4.3-3B",
            blockCount = 22,
            fullAttentionLayers = 22,
            slidingWindowLayers = 0,
            recurrentOrConvLayers = 0,
            contextLength = 524288,
            embeddingLength = 2560,
            attentionHeadCount = 32,
            kvHeadCountPerFullLayer = 8,
            keyLength = 128,
            valueLength = 128,
            slidingWindow = 0,
            loopCount = 2,
            nextnPredictLayers = 0,
            weightFileBytes = 2570L * mib
        )

        val result = ContextBudgetCalculator.calculate(
            metadata = meta,
            availableRamBytes = 4000L * mib,
            selectedKvQuant = KvCacheQuant.Q4_0
        )

        // 44 * 8 * 256 * 2 = 180,224 B/tok = 176 KiB/tok FP16 -> 792 MiB at 16k q4_0
        assertEquals(180_224.0, result.kvBytesPerTokenF16, 0.1)
        assertEquals(792L * mib, result.estimateKvBytes(16384, KvCacheQuant.Q4_0))
        assertTrue(result.warnings.any { it.contains("Looped transformer", ignoreCase = true) })
    }

    @Test
    fun lfm3Fits32kFastOn8GbBudgetAndFlagsOomUnderScarceRam() {
        val meta = GgufModelMetadata(
            version = 3,
            tensorCount = 0,
            kvCount = 0,
            architecture = "lfm3",
            modelName = "LFM3-1.7B",
            blockCount = 24,
            fullAttentionLayers = 6,
            slidingWindowLayers = 5,
            recurrentOrConvLayers = 13,
            contextLength = 262144,
            embeddingLength = 2048,
            attentionHeadCount = 16,
            kvHeadCountPerFullLayer = 4,
            keyLength = 128,
            valueLength = 128,
            slidingWindow = 256,
            loopCount = 1,
            nextnPredictLayers = 0,
            weightFileBytes = 1100L * mib
        )

        // Default Auto-Safe caps LFM3 at 8192 for safe, instant first launch on 8 GB HyperOS
        val healthyDefault = ContextBudgetCalculator.calculate(
            metadata = meta,
            availableRamBytes = 3200L * mib,
            selectedKvQuant = KvCacheQuant.Q4_0
        )
        assertEquals(12_288.0, healthyDefault.kvBytesPerTokenF16, 0.1)
        assertEquals(ContextBudgetCalculator.DEFAULT_AUTO_SAFE_CAP, healthyDefault.safeRecommendedContext)
        assertEquals(RamFitBadge.FAST_FIT, healthyDefault.ramFitBadge)

        val healthyUncapped = ContextBudgetCalculator.calculate(
            metadata = meta,
            availableRamBytes = 3200L * mib,
            selectedKvQuant = KvCacheQuant.Q4_0,
            autoSafeCap = 32768
        )
        assertEquals(32768, healthyUncapped.safeRecommendedContext)

        val starved = ContextBudgetCalculator.calculate(
            metadata = meta,
            availableRamBytes = 1200L * mib,
            selectedKvQuant = KvCacheQuant.Q4_0
        )
        assertEquals(RamFitBadge.OOM_RISK, starved.ramFitBadge)
        assertEquals(0, starved.hardCrashCeiling)
    }
}
