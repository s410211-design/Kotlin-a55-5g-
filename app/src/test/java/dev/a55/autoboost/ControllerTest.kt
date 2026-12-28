package dev.a55.autoboost

import org.junit.Assert.*
import org.junit.Test

class ControllerTest {
    private fun sample(cpu: Double?, gpu: Double?, temps: Map<String, Double> = mapOf("cpu" to 50.0)) =
        DeviceSample(cpu, gpu, null, null, temps)

    @Test fun criticalTemperatureRestoresStockMinimums() {
        val plan = Controller().decide(sample(99.0, 99.0), ThermalState.CRITICAL)
        assertEquals(Controller.CPU_BASE, plan.cpuMinKhz)
        assertEquals(Controller.GPU_BASE, plan.gpuMinKhz)
    }

    @Test fun sustainedHighLoadRaisesCpuTarget() {
        val controller = Controller()
        val input = sample(95.0, 20.0)
        controller.decide(input, ThermalState.NORMAL)
        val plan = controller.decide(input, ThermalState.NORMAL)
        assertTrue(plan.cpuMinKhz > Controller.CPU_BASE)
    }

    @Test fun gpuIsNotBoostedWithoutGpuTelemetry() {
        val plan = Controller().decide(sample(95.0, null), ThermalState.NORMAL)
        assertNull(plan.gpuMinKhz)
    }

    @Test fun missingThermalTelemetryFailsSafe() {
        val plan = Controller().decide(sample(90.0, 90.0, emptyMap()), ThermalState.UNKNOWN)
        assertEquals("SAFE", plan.state)
        assertEquals(Controller.CPU_BASE, plan.cpuMinKhz)
    }
}
