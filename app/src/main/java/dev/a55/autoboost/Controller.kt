package dev.a55.autoboost

data class BoostPlan(val cpuMinKhz: Long, val gpuMinKhz: Long?, val state: String)

class Controller {
    private var cpuLevel = 0
    private var gpuLevel = 0
    private var upSamples = 0
    private var downSamples = 0

    fun decide(sample: DeviceSample, thermal: ThermalState): BoostPlan {
        if (thermal == ThermalState.CRITICAL || thermal == ThermalState.UNKNOWN || sample.cpuLoad == null) {
            cpuLevel = 0; gpuLevel = 0; upSamples = 0; downSamples = 0
            return BoostPlan(CPU_BASE, GPU_BASE, "SAFE")
        }
        if (thermal == ThermalState.HOT) {
            cpuLevel = 0; gpuLevel = 0
            return BoostPlan(CPU_BASE, GPU_BASE, "THERMAL")
        }

        val load = maxOf(sample.cpuLoad, sample.gpuLoad ?: 0.0)
        val wanted = when {
            load >= 88 -> 4
            load >= 75 -> 3
            load >= 58 -> 2
            load >= 38 -> 1
            else -> 0
        }
        if (wanted > cpuLevel) {
            upSamples++
            downSamples = 0
            if (upSamples >= 2) { cpuLevel = minOf(wanted, cpuLevel + 1); gpuLevel = cpuLevel; upSamples = 0 }
        } else if (wanted < cpuLevel) {
            downSamples++
            upSamples = 0
            if (downSamples >= 4) { cpuLevel = maxOf(wanted, cpuLevel - 1); gpuLevel = cpuLevel; downSamples = 0 }
        } else {
            upSamples = 0; downSamples = 0
        }

        val thermalFactor = if (thermal == ThermalState.WARM) 0.5 else 1.0
        val cpu = CPU_BASE + (cpuLevel * CPU_STEP * thermalFactor).toLong()
        // GPU boost requires a valid GPU utilization sample; never infer it from CPU load.
        val gpu = sample.gpuLoad?.let { GPU_BASE + (gpuLevel * GPU_STEP * thermalFactor).toLong() }
        return BoostPlan(cpu, gpu, if (thermal == ThermalState.WARM) "WARM" else "ACTIVE")
    }

    companion object {
        const val CPU_BASE = 533_000L
        const val GPU_BASE = 450_000L
        const val CPU_STEP = 200_000L
        const val GPU_STEP = 100_000L
    }
}
