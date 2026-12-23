package io.github.kanhaiyamisra.jarvis.hardware

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class GgufHeaderParserTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun parsesLfm3HybridPerLayerKvArrayAndSkipsTokenizer() {
        val perLayerKv = List(24) { idx -> if (idx < 13) 0 else 4 }
        val swaPattern = List(24) { idx -> idx in 13..17 }

        val file = writeSyntheticGguf(
            name = "lfm3.gguf",
            entries = listOf(
                kvStr("general.architecture", "lfm3"),
                kvStr("general.name", "LFM3-1.7B"),
                kvU32("lfm3.block_count", 24),
                kvU32("lfm3.context_length", 262144),
                kvU32("lfm3.embedding_length", 2048),
                kvU32("lfm3.attention.head_count", 16),
                kvU32Array("lfm3.attention.head_count_kv", perLayerKv),
                kvBoolArray("lfm3.attention.sliding_window_pattern", swaPattern),
                kvU32("lfm3.attention.key_length", 128),
                kvU32("lfm3.attention.value_length", 128),
                kvU32("lfm3.attention.sliding_window", 256),
                kvStrArray("tokenizer.ggml.tokens", listOf("<s>", "hello", "world", "</s>"))
            )
        )

        val meta = GgufHeaderParser.parse(file)
        assertEquals(3, meta.version)
        assertEquals("lfm3", meta.architecture)
        assertEquals("LFM3-1.7B", meta.modelName)
        assertEquals(6, meta.fullAttentionLayers)
        assertEquals(5, meta.slidingWindowLayers)
        assertEquals(13, meta.recurrentOrConvLayers)
        assertEquals(4, meta.kvHeadCountPerFullLayer)
        assertEquals(128, meta.keyLength)
        assertEquals(256, meta.slidingWindow)
        assertEquals(1, meta.loopCount)
        assertFalse(meta.isMtpCapable)
        assertFalse(meta.rawMetadata.containsKey("tokenizer.ggml.tokens"))
    }

    @Test
    fun parsesQwen35MtpWithFullAttentionInterval() {
        val file = writeSyntheticGguf(
            name = "qwen35-4b-mtp.gguf",
            entries = listOf(
                kvStr("general.architecture", "qwen35"),
                kvU32("qwen35.block_count", 32),
                kvU32("qwen35.full_attention_interval", 4),
                kvU32("qwen35.context_length", 262144),
                kvU32("qwen35.embedding_length", 2560),
                kvU32("qwen35.attention.head_count", 16),
                kvU32("qwen35.attention.head_count_kv", 4),
                kvU32("qwen35.attention.key_length", 256),
                kvU32("qwen35.attention.value_length", 256),
                kvU32("qwen35.nextn_predict_layers", 1)
            )
        )

        val meta = GgufHeaderParser.parse(file)
        assertEquals("qwen35", meta.architecture)
        assertEquals(8, meta.fullAttentionLayers)
        assertEquals(24, meta.recurrentOrConvLayers)
        assertEquals(1, meta.nextnPredictLayers)
        assertTrue(meta.isMtpCapable)
    }

    @Test
    fun parsesSparkX26SlidingWindowHybrid() {
        val file = writeSyntheticGguf(
            name = "spark-x26.gguf",
            entries = listOf(
                kvStr("general.architecture", "spark2_5"),
                kvU32("spark2_5.block_count", 28),
                kvU32("spark2_5.full_attention_layer_count", 7),
                kvU32("spark2_5.context_length", 131072),
                kvU32("spark2_5.attention.head_count", 16),
                kvU32("spark2_5.attention.head_count_kv", 4),
                kvU32("spark2_5.attention.key_length", 128),
                kvU32("spark2_5.attention.value_length", 128),
                kvU32("spark2_5.attention.sliding_window", 1024)
            )
        )

        val meta = GgufHeaderParser.parse(file)
        assertEquals("spark2_5", meta.architecture)
        assertEquals(7, meta.fullAttentionLayers)
        assertEquals(21, meta.slidingWindowLayers)
        assertEquals(1024, meta.slidingWindow)
    }

    @Test
    fun parsesNanbeige43LoopedTransformerDoublingKvPasses() {
        val file = writeSyntheticGguf(
            name = "nanbeige43.gguf",
            entries = listOf(
                kvStr("general.architecture", "nanbeige"),
                kvU32("nanbeige.block_count", 22),
                kvU32("nanbeige.loop_count", 2),
                kvU32("nanbeige.context_length", 524288),
                kvU32("nanbeige.attention.head_count", 32),
                kvU32("nanbeige.attention.head_count_kv", 8),
                kvU32("nanbeige.attention.key_length", 128),
                kvU32("nanbeige.attention.value_length", 128)
            )
        )

        val meta = GgufHeaderParser.parse(file)
        assertTrue(meta.isLoopedTransformer)
        assertEquals(2, meta.loopCount)
        assertEquals(22, meta.fullAttentionLayers)
        assertEquals(44, meta.effectiveKvLayers)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsInvalidMagicBytes() {
        val bad = tempFolder.newFile("bad.gguf")
        bad.writeBytes("NOTG\u0003\u0000\u0000\u0000".toByteArray())
        GgufHeaderParser.parse(bad)
    }

    // --- Minimal little-endian synthetic GGUF v3 writer ---

    private fun writeSyntheticGguf(name: String, entries: List<ByteArray>): File {
        val out = ByteArrayOutputStream()
        out.write(intLE(0x46554747)) // "GGUF"
        out.write(intLE(3))          // version 3
        out.write(longLE(0L))        // tensor_count
        out.write(longLE(entries.size.toLong()))
        entries.forEach { out.write(it) }
        val file = tempFolder.newFile(name)
        file.writeBytes(out.toByteArray())
        return file
    }

    private fun kvStr(key: String, value: String): ByteArray = ByteArrayOutputStream().apply {
        write(ggufStr(key))
        write(intLE(8))
        write(ggufStr(value))
    }.toByteArray()

    private fun kvU32(key: String, value: Int): ByteArray = ByteArrayOutputStream().apply {
        write(ggufStr(key))
        write(intLE(4))
        write(intLE(value))
    }.toByteArray()

    private fun kvU32Array(key: String, values: List<Int>): ByteArray = ByteArrayOutputStream().apply {
        write(ggufStr(key))
        write(intLE(9))
        write(intLE(4))
        write(longLE(values.size.toLong()))
        values.forEach { write(intLE(it)) }
    }.toByteArray()

    private fun kvBoolArray(key: String, values: List<Boolean>): ByteArray = ByteArrayOutputStream().apply {
        write(ggufStr(key))
        write(intLE(9))
        write(intLE(7))
        write(longLE(values.size.toLong()))
        values.forEach { write(if (it) 1 else 0) }
    }.toByteArray()

    private fun kvStrArray(key: String, values: List<String>): ByteArray = ByteArrayOutputStream().apply {
        write(ggufStr(key))
        write(intLE(9))
        write(intLE(8))
        write(longLE(values.size.toLong()))
        values.forEach { write(ggufStr(it)) }
    }.toByteArray()

    private fun ggufStr(s: String): ByteArray {
        val bytes = s.toByteArray(Charsets.UTF_8)
        return longLE(bytes.size.toLong()) + bytes
    }

    private fun intLE(v: Int): ByteArray =
        ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array()

    private fun longLE(v: Long): ByteArray =
        ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(v).array()
}
