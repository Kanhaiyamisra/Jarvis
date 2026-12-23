package io.github.kanhaiyamisra.jarvis.engine

import android.content.ComponentCallbacks2
import io.github.kanhaiyamisra.jarvis.hardware.MemorySnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Memory pressure state emitted by the 2-second OOM Watchdog.
 */
enum class PressureTier {
    NORMAL,
    SOFT,
    CRITICAL
}

/**
 * Monitors live `/proc/meminfo` availability every 2 seconds and accepts
 * Android `ComponentCallbacks2.onTrimMemory` callbacks to prevent phone freezes
 * or abrupt HyperOS LMKD kills.
 */
class OomWatchdog(
    private val memoryProvider: () -> MemorySnapshot,
    private val onSoftPressure: suspend (MemorySnapshot) -> Unit,
    private val onCriticalPressure: suspend (MemorySnapshot, String) -> Unit,
    private val pollIntervalMs: Long = DEFAULT_POLL_INTERVAL_MS,
    private val softThresholdMiB: Long = DEFAULT_SOFT_THRESHOLD_MIB,
    private val criticalThresholdMiB: Long = DEFAULT_CRITICAL_THRESHOLD_MIB
) {
    private var job: Job? = null
    @Volatile
    private var lastTier: PressureTier = PressureTier.NORMAL

    val currentTier: PressureTier get() = lastTier

    fun start(scope: CoroutineScope) {
        stop()
        job = scope.launch {
            while (isActive) {
                evaluateOnce(memoryProvider())
                delay(pollIntervalMs)
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        lastTier = PressureTier.NORMAL
    }

    suspend fun evaluateOnce(snapshot: MemorySnapshot): PressureTier {
        if (snapshot.totalBytes <= 0L) return PressureTier.NORMAL

        val availMiB = snapshot.availableMiB
        val tier = when {
            snapshot.isLowMemory || availMiB <= criticalThresholdMiB -> PressureTier.CRITICAL
            availMiB <= softThresholdMiB -> PressureTier.SOFT
            else -> PressureTier.NORMAL
        }

        when (tier) {
            PressureTier.CRITICAL -> {
                lastTier = tier
                onCriticalPressure(
                    snapshot,
                    "Critical free RAM (${availMiB} MiB <= ${criticalThresholdMiB} MiB)"
                )
            }
            PressureTier.SOFT -> {
                if (lastTier != PressureTier.SOFT) {
                    onSoftPressure(snapshot)
                }
                lastTier = tier
            }
            PressureTier.NORMAL -> {
                lastTier = tier
            }
        }
        return tier
    }

    @Suppress("DEPRECATION")
    suspend fun onTrimMemory(level: Int) {
        val snap = memoryProvider()
        when (level) {
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL,
            ComponentCallbacks2.TRIM_MEMORY_COMPLETE -> {
                lastTier = PressureTier.CRITICAL
                onCriticalPressure(snap, "Android onTrimMemory critical signal (level=$level)")
            }
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW,
            ComponentCallbacks2.TRIM_MEMORY_MODERATE,
            ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> {
                if (lastTier != PressureTier.SOFT) {
                    onSoftPressure(snap)
                }
                lastTier = PressureTier.SOFT
            }
        }
    }

    companion object {
        const val DEFAULT_POLL_INTERVAL_MS: Long = 2_000L
        const val DEFAULT_SOFT_THRESHOLD_MIB: Long = 450L
        const val DEFAULT_CRITICAL_THRESHOLD_MIB: Long = 280L
    }
}
