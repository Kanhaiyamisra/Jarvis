package io.github.kanhaiyamisra.jarvis.hardware

import android.os.Build
import java.io.File

/**
 * Thermal throttling tier used to step down inference threads cleanly.
 */
enum class ThermalLevel {
    NOMINAL,
    WARM,
    THROTTLED,
    CRITICAL
}

/**
 * Hardware backend selection exposed to the user in Settings.
 */
enum class BackendMode {
    AUTO_CPU,
    CPU,
    GPU
}

/**
 * Single logical CPU core with its reported maximum frequency in kHz.
 */
data class CpuCoreInfo(
    val index: Int,
    val maxFreqKhz: Long
)

/**
 * Detected big.LITTLE topology and SM4450-tuned thread/affinity recommendations.
 */
data class CpuTopology(
    val socModel: String,
    val hardware: String,
    val cores: List<CpuCoreInfo>,
    val performanceCores: List<Int>,
    val efficiencyCores: List<Int>,
    val recommendedBackend: BackendMode,
    val gpuProbeEligible: Boolean,
    val gpuNote: String
) {
    val totalCores: Int get() = cores.size

    /**
     * Generates a llama-server hex affinity mask from logical CPU indices.
     * Supports arbitrary core counts cleanly (e.g., CPUs 6 & 7 -> "0xc0").
     */
    fun buildHexMask(coreIndices: Collection<Int>): String {
        if (coreIndices.isEmpty()) return "0x0"
        var mask = 0L
        for (idx in coreIndices) {
            if (idx in 0..62) {
                mask = mask or (1L shl idx)
            }
        }
        return "0x" + mask.toString(16)
    }

    /**
     * Optimal decode and prefill/batch thread + mask plan.
     *
     * On Snapdragon 4 Gen 2 AE (SM4450: 2x Cortex-A78 + 6x Cortex-A55, LPDDR4X-2133):
     * - NOMINAL/WARM: 4 decode threads (2x A78 + 2x A55) avoids 8-core memory-bus thrashing;
     *   prefill uses up to 6 threads (2x A78 + 4x A55) for faster prompt processing.
     * - THROTTLED/CRITICAL or battery < 15%: steps down cleanly to 2 big-core-only threads.
     */
    fun computeThreadPlan(
        thermalLevel: ThermalLevel = ThermalLevel.NOMINAL,
        batteryPercent: Int = 100
    ): ThreadPlan {
        val throttled = thermalLevel == ThermalLevel.THROTTLED ||
            thermalLevel == ThermalLevel.CRITICAL ||
            batteryPercent in 0 until 15

        val orderedPerf = performanceCores.sortedDescending()
        val orderedEff = efficiencyCores.sortedDescending()

        if (totalCores <= 2) {
            val all = cores.map { it.index }.ifEmpty { listOf(0) }
            return ThreadPlan(
                decodeThreads = all.size,
                batchThreads = all.size,
                decodeMaskHex = buildHexMask(all),
                batchMaskHex = buildHexMask(all),
                isThrottled = throttled
            )
        }

        if (throttled) {
            val bigSelection = if (orderedPerf.size >= 2) {
                orderedPerf.take(2)
            } else {
                (orderedPerf + orderedEff).take(2)
            }
            return ThreadPlan(
                decodeThreads = bigSelection.size,
                batchThreads = bigSelection.size,
                decodeMaskHex = buildHexMask(bigSelection),
                batchMaskHex = buildHexMask(bigSelection),
                isThrottled = true
            )
        }

        val decodeTarget = when {
            orderedPerf.size >= 4 -> 4
            totalCores >= 6 -> 4
            else -> totalCores.coerceAtMost(4)
        }
        val decodeCores = (orderedPerf + orderedEff).take(decodeTarget)

        val batchTarget = when {
            thermalLevel == ThermalLevel.WARM -> decodeTarget
            totalCores >= 8 -> 6
            else -> totalCores
        }
        val batchCores = (orderedPerf + orderedEff).take(batchTarget)

        return ThreadPlan(
            decodeThreads = decodeCores.size,
            batchThreads = batchCores.size,
            decodeMaskHex = buildHexMask(decodeCores),
            batchMaskHex = buildHexMask(batchCores),
            isThrottled = false
        )
    }

    val isPocoM6PlusBaseline: Boolean
        get() = socModel.contains("SM4450", ignoreCase = true) ||
            socModel.contains("4450", ignoreCase = true) ||
            hardware.contains("SM4450", ignoreCase = true)

    data class ThreadPlan(
        val decodeThreads: Int,
        val batchThreads: Int,
        val decodeMaskHex: String,
        val batchMaskHex: String,
        val isThrottled: Boolean
    )

    companion object {
        private val ADRENO_MODERN_REGEX = Regex("""(SM8550|SM8650|SM8750|SM7550|SM7675|SM8475|SM8450|Adreno\s*(?:7[3-9]\d|8\d\d))""", RegexOption.IGNORE_CASE)
        private val ADRENO_6XX_REGEX = Regex("""(SM4450|SM4350|SM6375|SM6450|SM6225|Adreno\s*6\d\d)""", RegexOption.IGNORE_CASE)

        /**
         * Parses topology directly from frequency map (pure JVM — unit-testable).
         */
        fun fromCoreFrequencies(
            freqByCore: Map<Int, Long>,
            socModel: String = "",
            hardware: String = "",
            gpuRenderer: String = ""
        ): CpuTopology {
            val sortedCores = freqByCore.entries
                .sortedBy { it.key }
                .map { CpuCoreInfo(it.key, it.value) }

            val maxFreq = sortedCores.maxOfOrNull { it.maxFreqKhz } ?: 0L
            val minFreq = sortedCores.minOfOrNull { it.maxFreqKhz } ?: 0L

            val (perf, eff) = if (sortedCores.isEmpty() || maxFreq <= 0L || maxFreq == minFreq) {
                sortedCores.map { it.index } to emptyList()
            } else {
                // Any core within 5% of peak cluster frequency is treated as a performance/big core.
                val threshold = (maxFreq * 95L) / 100L
                val big = sortedCores.filter { it.maxFreqKhz >= threshold }.map { it.index }
                val little = sortedCores.filter { it.maxFreqKhz < threshold }.map { it.index }
                big to little
            }

            val descriptor = "$socModel $hardware $gpuRenderer"
            val isWeakAdreno = ADRENO_6XX_REGEX.containsMatchIn(descriptor)
            val isModernAdreno = !isWeakAdreno && ADRENO_MODERN_REGEX.containsMatchIn(descriptor)

            val gpuNote = when {
                isWeakAdreno -> "CPU Engine Optimized (Adreno 6xx OpenCL skipped)"
                isModernAdreno -> "Modern GPU detected; CPU default, GPU override available"
                else -> "CPU Engine Optimized (KleidiAI runtime dispatch)"
            }

            return CpuTopology(
                socModel = socModel.ifBlank { "Unknown SoC" },
                hardware = hardware.ifBlank { "arm64-v8a" },
                cores = sortedCores,
                performanceCores = perf,
                efficiencyCores = eff,
                recommendedBackend = BackendMode.AUTO_CPU,
                gpuProbeEligible = isModernAdreno,
                gpuNote = gpuNote
            )
        }

        /**
         * Reads real Linux sysfs CPU topology on Android devices.
         */
        fun detect(sysfsCpuRoot: File = File("/sys/devices/system/cpu")): CpuTopology {
            val freqMap = mutableMapOf<Int, Long>()
            val cpuDirs = sysfsCpuRoot.listFiles { f ->
                f.isDirectory && f.name.matches(Regex("^cpu\\d+$"))
            }.orEmpty()

            for (dir in cpuDirs) {
                val index = dir.name.removePrefix("cpu").toIntOrNull() ?: continue
                val maxFreqFile = File(dir, "cpufreq/cpuinfo_max_freq")
                val freq = runCatching {
                    if (maxFreqFile.canRead()) maxFreqFile.readText().trim().toLong() else 0L
                }.getOrDefault(0L)
                freqMap[index] = freq
            }

            if (freqMap.isEmpty()) {
                val fallbackCount = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
                for (i in 0 until fallbackCount) {
                    freqMap[i] = 0L
                }
            }

            val socModel = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Build.SOC_MODEL else ""
            }.getOrDefault("")
            val hw = runCatching { Build.HARDWARE ?: "" }.getOrDefault("")

            return fromCoreFrequencies(
                freqByCore = freqMap,
                socModel = socModel,
                hardware = hw
            )
        }
    }
}
