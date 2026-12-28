package dev.a55.autoboost

data class BoostPlan(val cpuMinKhz: Long, val gpuMinKhz: Long, val state: String)

/** Device-wide policy. CPU and GPU demand are evaluated independently. */
class Controller {
    private var cpuLevel = 0
    private var gpuLevel = 0
    private var cpuUp = 0
    private var cpuDown = 0
    private var gpuUp = 0
    private var gpuDown = 0

    fun decide(sample: DeviceSample, thermal: ThermalState): BoostPlan {
        if (thermal == ThermalState.CRITICAL || thermal == ThermalState.UNKNOWN || sample.cpuLoad == null) {
            reset()
            return BoostPlan(CPU_BASE, GPU_BASE, "SAFE")
        }
        if (thermal == ThermalState.HOT) {
            reset()
            return BoostPlan(CPU_BASE, GPU_BASE, "THERMAL")
        }

        cpuLevel = adjust(cpuLevel, levelFor(sample.cpuLoad), true)
        val gpuValue = sample.gpuLoad
        if (gpuValue != null) gpuLevel = adjust(gpuLevel, levelFor(gpuValue), false)
        else { gpuLevel = 0; gpuUp = 0; gpuDown = 0 }

        // At WARM, reduce CPU floor and step GPU down one level.
        val cpuThermalFactor = if (thermal == ThermalState.WARM) 0.5 else 1.0
        val cpuTarget = CPU_BASE + (cpuLevel * CPU_STEP * cpuThermalFactor).toLong()
        val gpuIndex = if (thermal == ThermalState.WARM) maxOf(0, gpuLevel - 1) else gpuLevel
        val gpuTarget = if (gpuValue == null) GPU_BASE else GPU_LEVELS[gpuIndex.coerceIn(GPU_LEVELS.indices)]
        return BoostPlan(cpuTarget, gpuTarget, if (thermal == ThermalState.WARM) "WARM" else "ACTIVE")
    }

    private fun adjust(current: Int, wanted: Int, cpu: Boolean): Int {
        if (wanted > current) {
            if (cpu) { cpuUp++; cpuDown = 0; if (cpuUp >= 2) { cpuUp = 0; return minOf(wanted, current + 1) } }
            else { gpuUp++; gpuDown = 0; if (gpuUp >= 2) { gpuUp = 0; return minOf(wanted, current + 1) } }
        } else if (wanted < current) {
            if (cpu) { cpuDown++; cpuUp = 0; if (cpuDown >= 4) { cpuDown = 0; return maxOf(wanted, current - 1) } }
            else { gpuDown++; gpuUp = 0; if (gpuDown >= 4) { gpuDown = 0; return maxOf(wanted, current - 1) } }
        } else if (cpu) { cpuUp = 0; cpuDown = 0 } else { gpuUp = 0; gpuDown = 0 }
        return current
    }

    private fun levelFor(load: Double): Int = when {
        load >= 88 -> 4
        load >= 75 -> 3
        load >= 58 -> 2
        load >= 38 -> 1
        else -> 0
    }

    private fun reset() {
        cpuLevel = 0; gpuLevel = 0
        cpuUp = 0; cpuDown = 0; gpuUp = 0; gpuDown = 0
    }

    companion object {
        const val CPU_BASE = 533_000L
        const val GPU_BASE = 450_000L
        // Top request is 2.75 GHz: policy0 clamps to its 2.05 GHz hardware max,
        // while policy4 can reach its verified 2.75 GHz maximum.
        private const val CPU_STEP = 554_250L
        private val GPU_LEVELS = listOf(
            GPU_BASE, 648_000L, 864_000L, 1_025_000L, 1_300_000L
        )
    }
}
