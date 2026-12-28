package dev.a55.autoboost

import org.junit.Assert.*
import org.junit.Test

class ControllerTest {
    private fun sample(cpu: Double?, gpu: Double?, temps: Map<String, Double> = mapOf("cpu" to 50.0)) =
        DeviceSample(cpu, gpu, null, null, temps)

    @Test fun criticalTemperatureReturnsStockMinimums() {
        val plan = Controller().decide(sample(99.0, 99.0), ThermalState.CRITICAL)
        assertEquals(Controller.CPU_BASE, plan.cpuMinKhz)
        assertEquals(Controller.GPU_BASE, plan.gpuMinKhz)
    }

    @Test fun sustainedHighCpuLoadRaisesCpuWithoutRaisingIdleGpu() {
        val controller = Controller()
        val input = sample(95.0, 10.0)
        controller.decide(input, ThermalState.NORMAL)
        val plan = controller.decide(input, ThermalState.NORMAL)
        assertTrue(plan.cpuMinKhz > Controller.CPU_BASE)
        assertEquals(Controller.GPU_BASE, plan.gpuMinKhz)
    }

    @Test fun sustainedHighGpuLoadRaisesGpuWithoutRaisingIdleCpu() {
        val controller = Controller()
        val input = sample(10.0, 95.0)
        controller.decide(input, ThermalState.NORMAL)
        val plan = controller.decide(input, ThermalState.NORMAL)
        assertEquals(Controller.CPU_BASE, plan.cpuMinKhz)
        assertTrue(plan.gpuMinKhz > Controller.GPU_BASE)
    }

    @Test fun sustainedMaximumLoadRequestsVerifiedHardwareMaximums() {
        val controller = Controller()
        val input = sample(99.0, 99.0)
        repeat(8) { controller.decide(input, ThermalState.NORMAL) }
        val plan = controller.decide(input, ThermalState.NORMAL)
        assertEquals(2_750_000L, plan.cpuMinKhz)
        assertEquals(1_300_000L, plan.gpuMinKhz)
    }

    @Test fun warmTemperatureReducesBoostTargets() {
        val controller = Controller()
        val input = sample(99.0, 99.0)
        repeat(8) { controller.decide(input, ThermalState.NORMAL) }
        val plan = controller.decide(input, ThermalState.WARM)
        assertEquals("WARM", plan.state)
        assertTrue(plan.cpuMinKhz < 2_750_000L)
        assertTrue(plan.gpuMinKhz < 1_300_000L)
    }

    @Test fun missingGpuTelemetryReturnsGpuToBase() {
        val plan = Controller().decide(sample(95.0, null), ThermalState.NORMAL)
        assertEquals(Controller.GPU_BASE, plan.gpuMinKhz)
    }

    @Test fun missingThermalTelemetryFailsSafe() {
        val plan = Controller().decide(sample(90.0, 90.0, emptyMap()), ThermalState.UNKNOWN)
        assertEquals("SAFE", plan.state)
        assertEquals(Controller.CPU_BASE, plan.cpuMinKhz)
    }
}
