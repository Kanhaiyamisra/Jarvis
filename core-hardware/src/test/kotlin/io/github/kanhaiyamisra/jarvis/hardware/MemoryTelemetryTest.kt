package io.github.kanhaiyamisra.jarvis.hardware

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryTelemetryTest {

    @Test
    fun parsesStandardAndroidProcMemInfo() {
        val sample = """
            MemTotal:        7782400 kB
            MemFree:          409600 kB
            MemAvailable:    3686400 kB
            Buffers:          102400 kB
            Cached:          2150400 kB
            SwapTotal:       4194304 kB
            SwapFree:        3145728 kB
        """.trimIndent()

        val snap = MemoryTelemetry.parseProcMemInfo(sample)
        assertEquals(7600L, snap.totalMiB)
        assertEquals(3600L, snap.availableMiB)
        assertEquals(4000L, snap.usedMiB)
        assertEquals(4096L, snap.swapTotalBytes / MemorySnapshot.MIB)
        assertTrue(snap.usedFraction in 0.52f..0.53f)
    }

    @Test
    fun fallsBackWhenMemAvailableMissing() {
        val sample = """
            MemTotal:        2097152 kB
            MemFree:          524288 kB
            Buffers:           65536 kB
            Cached:           458752 kB
        """.trimIndent()

        val snap = MemoryTelemetry.parseProcMemInfo(sample, isLowMemory = true)
        assertEquals(1024L, snap.availableMiB)
        assertTrue(snap.isLowMemory)
    }
}
