package io.github.kanhaiyamisra.jarvis.hardware

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CpuTopologyTest {

    // Poco M6 Plus 5G / SM4450: 6x Cortex-A55 @ 1.95 GHz (CPU 0-5) + 2x Cortex-A78 @ 2.30 GHz (CPU 6-7)
    private val sm4450Freqs = mapOf(
        0 to 1_950_000L,
        1 to 1_950_000L,
        2 to 1_950_000L,
        3 to 1_950_000L,
        4 to 1_950_000L,
        5 to 1_950_000L,
        6 to 2_300_000L,
        7 to 2_300_000L
    )

    @Test
    fun detectsSm4450BigLittleAndSkipsAdreno613Gpu() {
        val topology = CpuTopology.fromCoreFrequencies(
            freqByCore = sm4450Freqs,
            socModel = "SM4450",
            hardware = "qcom",
            gpuRenderer = "Adreno (TM) 613"
        )

        assertEquals(listOf(6, 7), topology.performanceCores)
        assertEquals(listOf(0, 1, 2, 3, 4, 5), topology.efficiencyCores)
        assertEquals(BackendMode.AUTO_CPU, topology.recommendedBackend)
        assertFalse(topology.gpuProbeEligible)
        assertTrue(topology.isPocoM6PlusBaseline)
        assertEquals("0xc0", topology.buildHexMask(listOf(6, 7)))
    }

    @Test
    fun nominalThreadPlanUses4DecodeAnd6BatchOnSm4450() {
        val topology = CpuTopology.fromCoreFrequencies(sm4450Freqs, socModel = "SM4450")
        val plan = topology.computeThreadPlan(thermalLevel = ThermalLevel.NOMINAL, batteryPercent = 80)

        assertEquals(4, plan.decodeThreads)
        assertEquals(6, plan.batchThreads)
        // CPUs 7,6 (A78) + 5,4 (A55) = bits 7,6,5,4 = 0xf0
        assertEquals("0xf0", plan.decodeMaskHex)
        // CPUs 7,6,5,4,3,2 = 0xfc
        assertEquals("0xfc", plan.batchMaskHex)
        assertFalse(plan.isThrottled)
    }

    @Test
    fun throttledAndLowBatteryStepDownToTwoBigCores() {
        val topology = CpuTopology.fromCoreFrequencies(sm4450Freqs, socModel = "SM4450")

        val hotPlan = topology.computeThreadPlan(thermalLevel = ThermalLevel.THROTTLED, batteryPercent = 70)
        assertEquals(2, hotPlan.decodeThreads)
        assertEquals(2, hotPlan.batchThreads)
        assertEquals("0xc0", hotPlan.decodeMaskHex)
        assertTrue(hotPlan.isThrottled)

        val batteryPlan = topology.computeThreadPlan(thermalLevel = ThermalLevel.NOMINAL, batteryPercent = 12)
        assertEquals(2, batteryPlan.decodeThreads)
        assertEquals("0xc0", batteryPlan.decodeMaskHex)
        assertTrue(batteryPlan.isThrottled)
    }

    @Test
    fun marksModernAdrenoFlagshipAsGpuProbeEligible() {
        val topology = CpuTopology.fromCoreFrequencies(
            freqByCore = sm4450Freqs,
            socModel = "SM8650",
            gpuRenderer = "Adreno (TM) 750"
        )
        assertTrue(topology.gpuProbeEligible)
        assertEquals(BackendMode.AUTO_CPU, topology.recommendedBackend)
    }
}
