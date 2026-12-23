package io.github.kanhaiyamisra.jarvis.hardware

import android.app.ActivityManager
import android.content.Context
import java.io.File

/**
 * Honest live RAM snapshot parsed directly from /proc/meminfo (+ ActivityManager fallback).
 * Never reports fake "boostable" memory or kills background apps.
 */
data class MemorySnapshot(
    val totalBytes: Long,
    val availableBytes: Long,
    val freeBytes: Long,
    val cachedBytes: Long,
    val buffersBytes: Long,
    val swapTotalBytes: Long,
    val swapFreeBytes: Long,
    val isLowMemory: Boolean = false
) {
    val usedBytes: Long get() = (totalBytes - availableBytes).coerceAtLeast(0L)
    val totalMiB: Long get() = totalBytes / MIB
    val availableMiB: Long get() = availableBytes / MIB
    val usedMiB: Long get() = usedBytes / MIB
    val usedFraction: Float
        get() = if (totalBytes > 0L) (usedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f

    companion object {
        const val MIB: Long = 1024L * 1024L
        const val GIB: Long = 1024L * MIB
    }
}

object MemoryTelemetry {

    private val MEMINFO_LINE_REGEX = Regex("""^([A-Za-z0-9_()]+):\s+(\d+)\s*kB""")

    /**
     * Parses raw Linux `/proc/meminfo` text (pure JVM — unit-testable).
     */
    fun parseProcMemInfo(content: String, isLowMemory: Boolean = false): MemorySnapshot {
        val values = mutableMapOf<String, Long>()
        for (line in content.lineSequence()) {
            val match = MEMINFO_LINE_REGEX.find(line.trim()) ?: continue
            val key = match.groupValues[1]
            val kb = match.groupValues[2].toLongOrNull() ?: continue
            values[key] = kb * 1024L
        }

        val total = values["MemTotal"] ?: 0L
        val free = values["MemFree"] ?: 0L
        val buffers = values["Buffers"] ?: 0L
        val cached = values["Cached"] ?: 0L
        // Fallback if MemAvailable is absent on older kernels
        val available = values["MemAvailable"] ?: (free + buffers + cached).coerceAtMost(total)

        return MemorySnapshot(
            totalBytes = total,
            availableBytes = available,
            freeBytes = free,
            cachedBytes = cached,
            buffersBytes = buffers,
            swapTotalBytes = values["SwapTotal"] ?: 0L,
            swapFreeBytes = values["SwapFree"] ?: 0L,
            isLowMemory = isLowMemory
        )
    }

    /**
     * Reads `/proc/meminfo` directly (works reliably without Context on Android/Linux).
     */
    fun readProcMemInfo(
        memInfoFile: File = File("/proc/meminfo"),
        isLowMemory: Boolean = false
    ): MemorySnapshot {
        return runCatching {
            parseProcMemInfo(memInfoFile.readText(), isLowMemory = isLowMemory)
        }.getOrElse {
            MemorySnapshot(
                totalBytes = 0L,
                availableBytes = 0L,
                freeBytes = 0L,
                cachedBytes = 0L,
                buffersBytes = 0L,
                swapTotalBytes = 0L,
                swapFreeBytes = 0L,
                isLowMemory = isLowMemory
            )
        }
    }

    /**
     * Combines `/proc/meminfo` with `ActivityManager.MemoryInfo` for live Android monitoring.
     */
    fun snapshot(context: Context): MemorySnapshot {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val mi = ActivityManager.MemoryInfo()
        am?.getMemoryInfo(mi)

        val proc = readProcMemInfo(isLowMemory = mi.lowMemory)
        if (proc.totalBytes > 0L) return proc

        return MemorySnapshot(
            totalBytes = mi.totalMem,
            availableBytes = mi.availMem,
            freeBytes = mi.availMem,
            cachedBytes = 0L,
            buffersBytes = 0L,
            swapTotalBytes = 0L,
            swapFreeBytes = 0L,
            isLowMemory = mi.lowMemory
        )
    }
}
