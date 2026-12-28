package dev.a55.autoboost

enum class ThermalState { NORMAL, WARM, HOT, CRITICAL, UNKNOWN }

object Thermal {
    fun state(sample: DeviceSample): ThermalState {
        val values = sample.temperaturesC
        if (values.isEmpty()) return ThermalState.UNKNOWN
        val skin = values.filterKeys { it.contains("skin") }.values.maxOrNull()
        val battery = values.filterKeys { it.contains("battery") || it.contains("batt") }.values.maxOrNull()
        val internal = values.filterKeys { name ->
            listOf("cpu", "gpu", "soc", "ap", "junction", "big", "little").any { key -> name.contains(key) }
        }.values.maxOrNull()
        val hottest = internal ?: values.values.maxOrNull() ?: return ThermalState.UNKNOWN
        if ((skin ?: 0.0) >= 44.0 || (battery ?: 0.0) >= 44.0 || hottest >= 85.0) return ThermalState.CRITICAL
        if ((skin ?: 0.0) >= 42.0 || (battery ?: 0.0) >= 42.0 || hottest >= 78.0) return ThermalState.HOT
        if ((skin ?: 0.0) >= 39.0 || (battery ?: 0.0) >= 40.0 || hottest >= 70.0) return ThermalState.WARM
        return ThermalState.NORMAL
    }
}
