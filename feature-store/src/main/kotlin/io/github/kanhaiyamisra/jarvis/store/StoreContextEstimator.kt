package io.github.kanhaiyamisra.jarvis.store

import io.github.kanhaiyamisra.jarvis.common.model.CuratedModelSpec
import io.github.kanhaiyamisra.jarvis.common.model.InstalledModel
import io.github.kanhaiyamisra.jarvis.common.model.ModelCategory
import io.github.kanhaiyamisra.jarvis.common.model.Qwen4bVariant
import io.github.kanhaiyamisra.jarvis.hardware.ContextBudgetCalculator
import io.github.kanhaiyamisra.jarvis.hardware.ContextBudgetResult
import io.github.kanhaiyamisra.jarvis.hardware.GgufModelMetadata
import io.github.kanhaiyamisra.jarvis.hardware.KvCacheQuant
import io.github.kanhaiyamisra.jarvis.hardware.RuntimeProfile

/**
 * Builds accurate [GgufModelMetadata] estimates for catalog cards before download
 * and uses real parsed GGUF headers once a model is installed.
 */
object StoreContextEstimator {

    private const val MB = 1024L * 1024L

    fun estimateForCurated(
        spec: CuratedModelSpec,
        availableRamBytes: Long,
        kvQuant: KvCacheQuant = KvCacheQuant.Q4_0,
        qwen4bVariant: Qwen4bVariant = Qwen4bVariant.MTP_SPEED,
        useAltQuant: Boolean = false,
        installed: InstalledModel? = null
    ): ContextBudgetResult {
        val profile = if (spec.category == ModelCategory.FAST_ASSISTANT) {
            RuntimeProfile.ASSISTANT_OVERLAY
        } else {
            RuntimeProfile.WORKSPACE_WITH_PI
        }

        val (metadata, mmprojBytes) = if (installed != null && installed.blockCount > 0) {
            val activeMmproj = when {
                spec.id == HuggingFaceApiClient.QWEN4B_ID && qwen4bVariant == Qwen4bVariant.MTP_SPEED -> 0L
                spec.id == HuggingFaceApiClient.QWEN4B_ID && qwen4bVariant == Qwen4bVariant.VISION ->
                    installed.mmprojSizeBytes.takeIf { it > 0L } ?: spec.mmprojSizeBytes
                else -> installed.mmprojSizeBytes
            }
            installedToMetadata(installed) to activeMmproj
        } else {
            curatedToMetadata(spec, qwen4bVariant, useAltQuant) to when {
                spec.id == HuggingFaceApiClient.QWEN4B_ID && qwen4bVariant == Qwen4bVariant.MTP_SPEED -> 0L
                spec.id == HuggingFaceApiClient.QWEN4B_ID && qwen4bVariant == Qwen4bVariant.VISION -> spec.mmprojSizeBytes
                else -> spec.mmprojSizeBytes
            }
        }

        return ContextBudgetCalculator.calculate(
            metadata = metadata,
            availableRamBytes = availableRamBytes,
            selectedKvQuant = kvQuant,
            profile = profile,
            mmprojFileBytes = mmprojBytes,
            maxUiCap = 32768
        )
    }

    fun installedToMetadata(model: InstalledModel): GgufModelMetadata {
        val blocks = model.blockCount.coerceAtLeast(1)
        val full = model.fullAttentionLayers.coerceAtLeast(1)
        val kvHeads = model.kvHeadCount.coerceAtLeast(1)
        return GgufModelMetadata(
            version = 3,
            tensorCount = 0L,
            kvCount = 0L,
            architecture = model.architecture,
            modelName = model.displayName,
            blockCount = blocks,
            fullAttentionLayers = full,
            slidingWindowLayers = 0,
            recurrentOrConvLayers = (blocks - full).coerceAtLeast(0),
            contextLength = model.contextLength.coerceAtLeast(1024),
            embeddingLength = 0,
            attentionHeadCount = kvHeads,
            kvHeadCountPerFullLayer = kvHeads,
            keyLength = model.keyLength.coerceAtLeast(32),
            valueLength = model.valueLength.coerceAtLeast(32),
            slidingWindow = 0,
            loopCount = model.loopCount.coerceAtLeast(1),
            nextnPredictLayers = if (model.supportsMtp) 1 else 0,
            weightFileBytes = model.fileSizeBytes
        )
    }

    private fun curatedToMetadata(
        spec: CuratedModelSpec,
        qwen4bVariant: Qwen4bVariant,
        useAltQuant: Boolean
    ): GgufModelMetadata {
        val weightBytes = when {
            spec.id == HuggingFaceApiClient.QWEN4B_ID && qwen4bVariant == Qwen4bVariant.VISION -> 2740L * MB
            spec.id == "nanbeige4.3-3b" && useAltQuant -> 2570L * MB
            else -> spec.approxSizeBytes
        }

        return when (spec.id) {
            "spark-x2.6-1.7b" -> GgufModelMetadata(
                version = 3, tensorCount = 0, kvCount = 0,
                architecture = "spark", modelName = spec.displayName,
                blockCount = 28, fullAttentionLayers = 7, slidingWindowLayers = 21, recurrentOrConvLayers = 0,
                contextLength = 32768, embeddingLength = 2048, attentionHeadCount = 16,
                kvHeadCountPerFullLayer = 4, keyLength = 128, valueLength = 128,
                slidingWindow = 512, loopCount = 1, nextnPredictLayers = 0,
                weightFileBytes = weightBytes
            )
            "lfm3-vl-2b", "lfm3-1.7b" -> GgufModelMetadata(
                version = 3, tensorCount = 0, kvCount = 0,
                architecture = "lfm3", modelName = spec.displayName,
                blockCount = 24, fullAttentionLayers = 6, slidingWindowLayers = 5, recurrentOrConvLayers = 13,
                contextLength = 32768, embeddingLength = 2048, attentionHeadCount = 16,
                kvHeadCountPerFullLayer = 8, keyLength = 64, valueLength = 64,
                slidingWindow = 256, loopCount = 1, nextnPredictLayers = 0,
                weightFileBytes = weightBytes
            )
            "qwen3.5-2b" -> GgufModelMetadata(
                version = 3, tensorCount = 0, kvCount = 0,
                architecture = "qwen35", modelName = spec.displayName,
                blockCount = 24, fullAttentionLayers = 6, slidingWindowLayers = 0, recurrentOrConvLayers = 18,
                contextLength = 32768, embeddingLength = 2048, attentionHeadCount = 8,
                kvHeadCountPerFullLayer = 2, keyLength = 256, valueLength = 256,
                slidingWindow = 0, loopCount = 1, nextnPredictLayers = 0,
                weightFileBytes = weightBytes
            )
            HuggingFaceApiClient.QWEN4B_ID -> GgufModelMetadata(
                version = 3, tensorCount = 0, kvCount = 0,
                architecture = "qwen35", modelName = spec.displayName,
                blockCount = 32, fullAttentionLayers = 8, slidingWindowLayers = 0, recurrentOrConvLayers = 24,
                contextLength = 32768, embeddingLength = 2560, attentionHeadCount = 16,
                kvHeadCountPerFullLayer = 4, keyLength = 256, valueLength = 256,
                slidingWindow = 0, loopCount = 1,
                nextnPredictLayers = if (qwen4bVariant == Qwen4bVariant.MTP_SPEED) 1 else 0,
                weightFileBytes = weightBytes
            )
            "qwen3-0.6b" -> GgufModelMetadata(
                version = 3, tensorCount = 0, kvCount = 0,
                architecture = "qwen3", modelName = spec.displayName,
                blockCount = 28, fullAttentionLayers = 28, slidingWindowLayers = 0, recurrentOrConvLayers = 0,
                contextLength = 32768, embeddingLength = 1024, attentionHeadCount = 16,
                kvHeadCountPerFullLayer = 8, keyLength = 128, valueLength = 128,
                slidingWindow = 0, loopCount = 1, nextnPredictLayers = 0,
                weightFileBytes = weightBytes
            )
            "lfm2.5-350m" -> GgufModelMetadata(
                version = 3, tensorCount = 0, kvCount = 0,
                architecture = "lfm2", modelName = spec.displayName,
                blockCount = 16, fullAttentionLayers = 6, slidingWindowLayers = 0, recurrentOrConvLayers = 10,
                contextLength = 32768, embeddingLength = 1024, attentionHeadCount = 16,
                kvHeadCountPerFullLayer = 8, keyLength = 64, valueLength = 64,
                slidingWindow = 0, loopCount = 1, nextnPredictLayers = 0,
                weightFileBytes = weightBytes
            )
            "functiongemma-270m" -> GgufModelMetadata(
                version = 3, tensorCount = 0, kvCount = 0,
                architecture = "gemma3", modelName = spec.displayName,
                blockCount = 18, fullAttentionLayers = 3, slidingWindowLayers = 15, recurrentOrConvLayers = 0,
                contextLength = 32768, embeddingLength = 640, attentionHeadCount = 4,
                kvHeadCountPerFullLayer = 1, keyLength = 256, valueLength = 256,
                slidingWindow = 512, loopCount = 1, nextnPredictLayers = 0,
                weightFileBytes = weightBytes
            )
            "nanbeige4.3-3b" -> GgufModelMetadata(
                version = 3, tensorCount = 0, kvCount = 0,
                architecture = "nanbeige", modelName = spec.displayName,
                blockCount = 22, fullAttentionLayers = 22, slidingWindowLayers = 0, recurrentOrConvLayers = 0,
                contextLength = 32768, embeddingLength = 2560, attentionHeadCount = 32,
                kvHeadCountPerFullLayer = 8, keyLength = 128, valueLength = 128,
                slidingWindow = 0, loopCount = 2, nextnPredictLayers = 0,
                weightFileBytes = weightBytes
            )
            else -> GgufModelMetadata(
                version = 3, tensorCount = 0, kvCount = 0,
                architecture = "llama", modelName = spec.displayName,
                blockCount = 24, fullAttentionLayers = 24, slidingWindowLayers = 0, recurrentOrConvLayers = 0,
                contextLength = 32768, embeddingLength = 2048, attentionHeadCount = 16,
                kvHeadCountPerFullLayer = 4, keyLength = 128, valueLength = 128,
                slidingWindow = 0, loopCount = 1, nextnPredictLayers = 0,
                weightFileBytes = weightBytes
            )
        }
    }
}
