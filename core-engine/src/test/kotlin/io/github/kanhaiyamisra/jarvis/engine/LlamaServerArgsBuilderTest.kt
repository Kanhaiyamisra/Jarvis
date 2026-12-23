package io.github.kanhaiyamisra.jarvis.engine

import io.github.kanhaiyamisra.jarvis.hardware.CpuTopology
import io.github.kanhaiyamisra.jarvis.hardware.KvCacheQuant
import io.github.kanhaiyamisra.jarvis.hardware.ThermalLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class LlamaServerArgsBuilderTest {

    private val sm4450 = CpuTopology.fromCoreFrequencies(
        freqByCore = (0..5).associateWith { 1_950_000L } + (6..7).associateWith { 2_300_000L },
        socModel = "SM4450",
        gpuRenderer = "Adreno (TM) 613"
    )

    @Test(expected = IllegalArgumentException::class)
    fun forbidsCombiningMmprojWithDraftMtp() {
        val cfg = ServerLaunchConfig(
            modelFile = File("/models/Qwen3.5-4B-MTP-Q4_K_M.gguf"),
            mmprojFile = File("/models/mmproj-Q8_0.gguf"),
            speculativeMode = SpeculativeMode.DRAFT_MTP,
            topology = sm4450
        )
        LlamaServerArgsBuilder.build("/lib/libllama-server.so", cfg)
    }

    @Test
    fun emitsMmapQuantizedKvMasksAndVersionedDiskCacheWithoutMlock() {
        val cfg = ServerLaunchConfig(
            modelFile = File("/models/Spark-X2.6-1.7B-Q4_K_M.gguf"),
            contextSize = 16384,
            kvQuant = KvCacheQuant.Q4_0,
            cacheDiskDir = File("/cache/kv_vb13648"),
            slotSaveDir = File("/cache/slots_vb13648"),
            cacheRamMiB = 256,
            cacheDiskMaxMiB = 2048,
            cacheDiskMinTokens = 1024,
            thermalLevel = ThermalLevel.NOMINAL,
            topology = sm4450
        )

        val args = LlamaServerArgsBuilder.build("/lib/libllama-server.so", cfg)

        // Never lock weights into RAM on Android
        assertFalse(args.contains("--mlock"))
        assertFalse(args.contains("mlock"))
        assertEquals("mmap", argValue(args, "-lm"))
        assertEquals("on", argValue(args, "-fa"))
        assertEquals("q4_0", argValue(args, "-ctk"))
        assertEquals("q4_0", argValue(args, "-ctv"))
        assertEquals("4", argValue(args, "-t"))
        assertEquals("6", argValue(args, "-tb"))
        assertEquals("0xf0", argValue(args, "-C"))
        assertEquals("0xfc", argValue(args, "-Cb"))
        assertEquals("256", argValue(args, "--cache-ram"))
        assertEquals("/cache/kv_vb13648", argValue(args, "--cache-disk"))
        assertEquals("2048", argValue(args, "--cache-disk-max-size"))
        assertEquals("1024", argValue(args, "--cache-disk-min-tokens"))
        assertEquals("/cache/slots_vb13648", argValue(args, "--slot-save-path"))
        assertEquals("0", argValue(args, "-ngl"))
        assertTrue(args.contains("--jinja"))
    }

    @Test
    fun mtpModeForcesSingleSlotAndThermalFallbackUsesTwoThreads() {
        val cfg = ServerLaunchConfig(
            modelFile = File("/models/Qwen3.5-4B-MTP-Q4_K_M.gguf"),
            speculativeMode = SpeculativeMode.DRAFT_MTP,
            parallelSlots = 4,
            thermalLevel = ThermalLevel.THROTTLED,
            topology = sm4450
        )

        val args = LlamaServerArgsBuilder.build("/lib/libllama-server.so", cfg)
        assertEquals("1", argValue(args, "-np"))
        assertEquals("draft-mtp", argValue(args, "--spec-type"))
        assertEquals("2", argValue(args, "-t"))
        assertEquals("0xc0", argValue(args, "-C"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun refusesNonLoopbackBindAddress() {
        val cfg = ServerLaunchConfig(
            modelFile = File("/models/m.gguf"),
            host = "0.0.0.0",
            topology = sm4450
        )
        LlamaServerArgsBuilder.build("/lib/libllama-server.so", cfg)
    }

    private fun argValue(args: List<String>, flag: String): String {
        val idx = args.indexOf(flag)
        assertTrue("Expected flag $flag in $args", idx >= 0 && idx + 1 < args.size)
        return args[idx + 1]
    }
}
