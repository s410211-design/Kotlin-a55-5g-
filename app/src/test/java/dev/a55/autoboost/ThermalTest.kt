package dev.a55.autoboost

import org.junit.Assert.assertEquals
import org.junit.Test

class ThermalTest {
    private fun sample(vararg values: Pair<String, Double>) =
        DeviceSample(50.0, 50.0, null, null, mapOf(*values))

    @Test fun noTemperatureDataIsUnknown() {
        assertEquals(ThermalState.UNKNOWN, Thermal.state(sample()))
    }

    @Test fun warmInternalTemperatureLimitsBoost() {
        assertEquals(ThermalState.WARM, Thermal.state(sample("ap-therm" to 71.0)))
    }

    @Test fun skinTemperatureCanTriggerHotState() {
        assertEquals(ThermalState.HOT, Thermal.state(sample("skin-therm" to 42.0)))
    }

    @Test fun criticalInternalTemperatureOverridesLoad() {
        assertEquals(ThermalState.CRITICAL, Thermal.state(sample("gpu-therm" to 86.0)))
    }
}
