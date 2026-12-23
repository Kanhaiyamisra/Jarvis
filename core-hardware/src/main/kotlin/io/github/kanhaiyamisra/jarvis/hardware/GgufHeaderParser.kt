package io.github.kanhaiyamisra.jarvis.hardware

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

/**
 * Parsed GGUF v2/v3 header metadata extracted without loading tensor weights.
 */
data class GgufModelMetadata(
    val version: Int,
    val tensorCount: Long,
    val kvCount: Long,
    val architecture: String,
    val modelName: String?,
    val blockCount: Int,
    val fullAttentionLayers: Int,
    val slidingWindowLayers: Int,
    val recurrentOrConvLayers: Int,
    val contextLength: Int,
    val embeddingLength: Int,
    val attentionHeadCount: Int,
    val kvHeadCountPerFullLayer: Int,
    val keyLength: Int,
    val valueLength: Int,
    val slidingWindow: Int,
    val loopCount: Int,
    val nextnPredictLayers: Int,
    val weightFileBytes: Long,
    val rawMetadata: Map<String, Any?> = emptyMap()
) {
    /** True if the model advertises built-in Multi-Token Prediction (MTP) layers. */
    val isMtpCapable: Boolean get() = nextnPredictLayers > 0

    /** True for looped transformers (e.g. Nanbeige4.3-3B: 22 physical layers x 2 loops = 44 KV passes). */
    val isLoopedTransformer: Boolean get() = loopCount > 1

    /** Effective number of KV cache passes per token across full-attention layers. */
    val effectiveKvLayers: Int get() = fullAttentionLayers * loopCount.coerceAtLeast(1)
}

/**
 * Pure Kotlin little-endian GGUF v2/v3 binary header parser.
 * Uses FileChannel seeking to skip large tokenizer string arrays safely with minimal heap allocation.
 */
object GgufHeaderParser {

    private const val GGUF_MAGIC = 0x46554747 // "GGUF" in little-endian
    private const val MAX_STRING_BYTES = 1024 * 1024 // 1 MiB safety limit per single metadata string
    private const val MAX_STORED_ARRAY_LEN = 256 // Store small per-layer arrays; skip huge vocab arrays

    // GGUF metadata value type IDs (upstream ggml spec)
    private const val TYPE_UINT8 = 0
    private const val TYPE_INT8 = 1
    private const val TYPE_UINT16 = 2
    private const val TYPE_INT16 = 3
    private const val TYPE_UINT32 = 4
    private const val TYPE_INT32 = 5
    private const val TYPE_FLOAT32 = 6
    private const val TYPE_BOOL = 7
    private const val TYPE_STRING = 8
    private const val TYPE_ARRAY = 9
    private const val TYPE_UINT64 = 10
    private const val TYPE_INT64 = 11
    private const val TYPE_FLOAT64 = 12

    fun parse(file: File): GgufModelMetadata {
        require(file.exists() && file.isFile) { "GGUF file does not exist: ${file.absolutePath}" }
        RandomAccessFile(file, "r").use { raf ->
            return parse(raf.channel, file.length())
        }
    }

    fun parse(channel: FileChannel, fileSizeBytes: Long = channel.size()): GgufModelMetadata {
        channel.position(0)
        val magic = readInt(channel)
        require(magic == GGUF_MAGIC) {
            "Invalid GGUF magic: 0x${magic.toUInt().toString(16)}"
        }

        val version = readInt(channel)
        require(version == 2 || version == 3) {
            "Unsupported GGUF version: $version (expected 2 or 3)"
        }

        val tensorCount = readLong(channel)
        val kvCount = readLong(channel)
        require(kvCount in 0..100_000L) { "Invalid GGUF kv_count: $kvCount" }

        val meta = LinkedHashMap<String, Any?>()
        for (i in 0 until kvCount.toInt()) {
            val key = readString(channel)
            val valueType = readInt(channel)
            val keepValue = !key.startsWith("tokenizer.ggml.tokens") &&
                !key.startsWith("tokenizer.ggml.merges") &&
                !key.startsWith("tokenizer.ggml.scores") &&
                !key.startsWith("tokenizer.ggml.token_type")
            val value = readValue(channel, valueType, keepValue)
            if (keepValue && value != null) {
                meta[key] = value
            }
        }

        return buildMetadata(
            version = version,
            tensorCount = tensorCount,
            kvCount = kvCount,
            weightFileBytes = fileSizeBytes,
            meta = meta
        )
    }

    private fun buildMetadata(
        version: Int,
        tensorCount: Long,
        kvCount: Long,
        weightFileBytes: Long,
        meta: Map<String, Any?>
    ): GgufModelMetadata {
        val arch = (meta["general.architecture"] as? String)?.trim().orEmpty().ifBlank { "unknown" }
        val modelName = (meta["general.name"] as? String)?.trim()

        fun intKey(suffix: String): Int? = meta["$arch.$suffix"].asIntOrNull()
        fun intArrayKey(suffix: String): List<Int>? = (meta["$arch.$suffix"] as? List<*>)?.mapNotNull { it.asIntOrNull() }

        val blockCount = intKey("block_count") ?: 0
        val contextLength = intKey("context_length") ?: 4096
        val embeddingLength = intKey("embedding_length") ?: 0
        val headCount = intKey("attention.head_count") ?: 0

        val kvHeadsRaw = meta["$arch.attention.head_count_kv"]
        val kvHeadArray = (kvHeadsRaw as? List<*>)?.mapNotNull { it.asIntOrNull() }
        val kvHeadScalar = kvHeadsRaw.asIntOrNull()

        val keyLength = intKey("attention.key_length")
            ?: if (headCount > 0 && embeddingLength > 0) embeddingLength / headCount else 128
        val valueLength = intKey("attention.value_length") ?: keyLength
        val slidingWindow = intKey("attention.sliding_window") ?: 0

        // Hybrid layer classification:
        // 1) Explicit per-layer head_count_kv array (0 = conv/DeltaNet/non-KV layer)
        // 2) Full attention interval (e.g., Qwen3.5: 3 DeltaNet + 1 Gated Attention = interval 4)
        // 3) Explicit sliding-window pattern metadata if available
        val fullAttnInterval = intKey("full_attention_interval") ?: 0
        val layerTypes = (meta["$arch.layer_types"] as? List<*>)?.mapNotNull { it as? String }
        val swaPattern = (meta["$arch.attention.sliding_window_pattern"] as? List<*>)?.mapNotNull { it as? Boolean }
        val explicitFullAttnCount = intKey("full_attention_layer_count")

        val kvHeadsPerFull: Int
        val fullLayers: Int
        val swaLayers: Int
        val recurrentLayers: Int

        when {
            kvHeadArray != null && kvHeadArray.isNotEmpty() -> {
                val activeIndices = kvHeadArray.mapIndexedNotNull { idx, h -> if (h > 0) idx else null }
                kvHeadsPerFull = activeIndices.maxOfOrNull { kvHeadArray[it] } ?: 0
                recurrentLayers = (blockCount - activeIndices.size).coerceAtLeast(0)
                if (swaPattern != null && swaPattern.size == kvHeadArray.size && slidingWindow > 0) {
                    swaLayers = activeIndices.count { swaPattern[it] }
                    fullLayers = activeIndices.size - swaLayers
                } else {
                    swaLayers = 0
                    fullLayers = activeIndices.size
                }
            }
            layerTypes != null && layerTypes.isNotEmpty() -> {
                kvHeadsPerFull = kvHeadScalar ?: headCount
                fullLayers = layerTypes.count { it.contains("full", true) || it.equals("global", true) }
                swaLayers = layerTypes.count { it.contains("sliding", true) || it.contains("swa", true) }
                recurrentLayers = (blockCount - fullLayers - swaLayers).coerceAtLeast(0)
            }
            explicitFullAttnCount != null -> {
                kvHeadsPerFull = kvHeadScalar ?: headCount
                fullLayers = explicitFullAttnCount.coerceIn(0, blockCount)
                val remaining = (blockCount - fullLayers).coerceAtLeast(0)
                if (slidingWindow > 0) {
                    swaLayers = remaining
                    recurrentLayers = 0
                } else {
                    swaLayers = 0
                    recurrentLayers = remaining
                }
            }
            fullAttnInterval > 1 && blockCount > 0 -> {
                kvHeadsPerFull = kvHeadScalar ?: headCount
                fullLayers = (blockCount / fullAttnInterval).coerceAtLeast(1)
                swaLayers = 0
                recurrentLayers = (blockCount - fullLayers).coerceAtLeast(0)
            }
            else -> {
                kvHeadsPerFull = kvHeadScalar ?: headCount
                if (arch.contains("lfm3", ignoreCase = true) && blockCount == 24) {
                    // LFM3-1.7B / LFM3-VL-2B fallback when array metadata is omitted:
                    // 13 gated short convolutions + 5 SWA (256) + 6 global attention layers
                    fullLayers = 6
                    swaLayers = 5
                    recurrentLayers = 13
                } else {
                    fullLayers = blockCount
                    swaLayers = 0
                    recurrentLayers = 0
                }
            }
        }

        val nextnPredictLayers = intKey("nextn_predict_layers")
            ?: intKey("mtp.num_layers")
            ?: 0

        val explicitLoops = intKey("loop_count")
            ?: intKey("n_loops")
            ?: intKey("num_loops")
            ?: intKey("recurrent_loops")
        val loopCount = when {
            explicitLoops != null && explicitLoops >= 1 -> explicitLoops
            arch.contains("nanbeige", ignoreCase = true) && blockCount == 22 -> 2
            else -> 1
        }

        return GgufModelMetadata(
            version = version,
            tensorCount = tensorCount,
            kvCount = kvCount,
            architecture = arch,
            modelName = modelName,
            blockCount = blockCount,
            fullAttentionLayers = fullLayers,
            slidingWindowLayers = swaLayers,
            recurrentOrConvLayers = recurrentLayers,
            contextLength = contextLength,
            embeddingLength = embeddingLength,
            attentionHeadCount = headCount,
            kvHeadCountPerFullLayer = kvHeadsPerFull,
            keyLength = keyLength,
            valueLength = valueLength,
            slidingWindow = slidingWindow,
            loopCount = loopCount,
            nextnPredictLayers = nextnPredictLayers,
            weightFileBytes = weightFileBytes,
            rawMetadata = meta
        )
    }

    private fun readValue(channel: FileChannel, type: Int, keep: Boolean): Any? {
        return when (type) {
            TYPE_UINT8 -> readByte(channel).toUByte().toInt()
            TYPE_INT8 -> readByte(channel).toInt()
            TYPE_UINT16 -> readShort(channel).toUShort().toInt()
            TYPE_INT16 -> readShort(channel).toInt()
            TYPE_UINT32 -> readInt(channel).toUInt().toLong()
            TYPE_INT32 -> readInt(channel)
            TYPE_FLOAT32 -> Float.fromBits(readInt(channel))
            TYPE_BOOL -> readByte(channel) != 0.toByte()
            TYPE_STRING -> if (keep) readString(channel) else { skipString(channel); null }
            TYPE_UINT64 -> readLong(channel)
            TYPE_INT64 -> readLong(channel)
            TYPE_FLOAT64 -> Double.fromBits(readLong(channel))
            TYPE_ARRAY -> {
                val elemType = readInt(channel)
                val count = readLong(channel)
                require(count in 0..10_000_000L) { "Invalid GGUF array length: $count" }
                if (!keep || count > MAX_STORED_ARRAY_LEN) {
                    skipArray(channel, elemType, count)
                    null
                } else {
                    val list = ArrayList<Any?>(count.toInt())
                    for (i in 0 until count.toInt()) {
                        list.add(readValue(channel, elemType, keep = true))
                    }
                    list
                }
            }
            else -> throw IllegalArgumentException("Unknown GGUF value type: $type")
        }
    }

    private fun skipArray(channel: FileChannel, elemType: Int, count: Long) {
        val fixedSize = fixedElementSize(elemType)
        if (fixedSize != null) {
            channel.position(channel.position() + fixedSize * count)
            return
        }
        for (i in 0 until count) {
            if (elemType == TYPE_STRING) {
                skipString(channel)
            } else {
                readValue(channel, elemType, keep = false)
            }
        }
    }

    private fun fixedElementSize(type: Int): Long? = when (type) {
        TYPE_UINT8, TYPE_INT8, TYPE_BOOL -> 1L
        TYPE_UINT16, TYPE_INT16 -> 2L
        TYPE_UINT32, TYPE_INT32, TYPE_FLOAT32 -> 4L
        TYPE_UINT64, TYPE_INT64, TYPE_FLOAT64 -> 8L
        else -> null
    }

    private fun readString(channel: FileChannel): String {
        val len = readLong(channel)
        require(len in 0..MAX_STRING_BYTES) { "GGUF string length out of bounds: $len" }
        val buf = ByteBuffer.allocate(len.toInt())
        readFully(channel, buf)
        return String(buf.array(), Charsets.UTF_8)
    }

    private fun skipString(channel: FileChannel) {
        val len = readLong(channel)
        require(len >= 0) { "Negative GGUF string length: $len" }
        channel.position(channel.position() + len)
    }

    private fun readByte(channel: FileChannel): Byte {
        val buf = ByteBuffer.allocate(1)
        readFully(channel, buf)
        return buf.array()[0]
    }

    private fun readShort(channel: FileChannel): Short {
        val buf = ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN)
        readFully(channel, buf)
        buf.flip()
        return buf.short
    }

    private fun readInt(channel: FileChannel): Int {
        val buf = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
        readFully(channel, buf)
        buf.flip()
        return buf.int
    }

    private fun readLong(channel: FileChannel): Long {
        val buf = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
        readFully(channel, buf)
        buf.flip()
        return buf.long
    }

    private fun readFully(channel: FileChannel, buffer: ByteBuffer) {
        while (buffer.hasRemaining()) {
            val read = channel.read(buffer)
            if (read < 0) {
                throw IllegalStateException("Unexpected EOF while reading GGUF header at pos ${channel.position()}")
            }
        }
    }

    private fun Any?.asIntOrNull(): Int? = when (this) {
        is Int -> this
        is Long -> this.toInt()
        is Short -> this.toInt()
        is Byte -> this.toInt()
        else -> null
    }
}
