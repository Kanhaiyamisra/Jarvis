package io.github.kanhaiyamisra.jarvis.engine

import android.content.ComponentCallbacks2
import io.github.kanhaiyamisra.jarvis.hardware.MemorySnapshot
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OomWatchdogTest {

    private fun snap(availableMiB: Long, lowMemory: Boolean = false): MemorySnapshot {
        val mib = MemorySnapshot.MIB
        return MemorySnapshot(
            totalBytes = 7600L * mib,
            availableBytes = availableMiB * mib,
            freeBytes = availableMiB * mib,
            cachedBytes = 0L,
            buffersBytes = 0L,
            swapTotalBytes = 0L,
            swapFreeBytes = 0L,
            isLowMemory = lowMemory
        )
    }

    @Suppress("DEPRECATION")
    @Test
    fun firesSoftAndCriticalCallbacksAtThresholdsAndOnTrimMemory() = runTest {
        var softCount = 0
        var criticalReason: String? = null
        var nextSnap = snap(1500)

        val watchdog = OomWatchdog(
            memoryProvider = { nextSnap },
            onSoftPressure = { softCount++ },
            onCriticalPressure = { _, reason -> criticalReason = reason }
        )

        assertEquals(PressureTier.NORMAL, watchdog.evaluateOnce(snap(1500)))
        assertEquals(0, softCount)
        assertEquals(null, criticalReason)

        assertEquals(PressureTier.SOFT, watchdog.evaluateOnce(snap(400)))
        assertEquals(1, softCount)
        // Re-evaluating in SOFT tier does not spam duplicate callback
        assertEquals(PressureTier.SOFT, watchdog.evaluateOnce(snap(380)))
        assertEquals(1, softCount)

        assertEquals(PressureTier.CRITICAL, watchdog.evaluateOnce(snap(250)))
        assertTrue(criticalReason?.contains("250 MiB") == true)

        criticalReason = null
        watchdog.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
        assertTrue(criticalReason?.contains("onTrimMemory") == true)
    }
}
