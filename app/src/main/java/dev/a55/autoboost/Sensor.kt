package dev.a55.autoboost

import java.io.File

data class DeviceSample(
    val cpuLoad: Double?,
    val gpuLoad: Double?,
    val cpuFrequencyKhz: Long?,
    val gpuFrequencyKhz: Long?,
    val temperaturesC: Map<String, Double>,
    val sampledAtMs: Long = System.currentTimeMillis()
)

object Sensor {
    private var previousCpu: Pair<Long, Long>? = null

    fun sample(): DeviceSample {
        val cpu = File("/proc/stat").readTextOrNull()?.let(::cpuPercent)
        val gpuRaw = File("/sys/kernel/gpu/gpu_busy").readTextOrNull()
            ?: CpuGpu.read("/sys/kernel/gpu/gpu_busy")
        val gpu = gpuRaw?.trim()?.toDoubleOrNull()?.takeIf { it.isFinite() && it in 0.0..100.0 }
        val cpuFreq = (0..7).mapNotNull { policy ->
            File("/sys/devices/system/cpu/cpufreq/policy$policy/scaling_cur_freq").readTextOrNull()?.toLongOrNull()
        }.maxOrNull()
        val gpuFreqRaw = File("/sys/kernel/gpu/gpu_clock").readTextOrNull()
            ?: CpuGpu.read("/sys/kernel/gpu/gpu_clock")
        val gpuFreq = gpuFreqRaw?.toLongOrNull()
        val temps = temperatures().ifEmpty { CpuGpu.thermalReadings() }
        return DeviceSample(cpu, gpu, cpuFreq, gpuFreq, temps)
    }

    private fun cpuPercent(raw: String): Double? {
        val values = raw.lineSequence().firstOrNull { it.startsWith("cpu ") }
            ?.trim()?.split(Regex("\\s+"))?.drop(1)?.mapNotNull { it.toLongOrNull() } ?: return null
        if (values.size < 5) return null
        val idle = values[3] + values[4]
        val total = values.sum()
        val old = previousCpu
        previousCpu = total to idle
        if (old == null) return null
        val totalDelta = total - old.first
        val idleDelta = idle - old.second
        if (totalDelta <= 0 || idleDelta < 0 || idleDelta > totalDelta) return null
        return ((totalDelta - idleDelta) * 100.0 / totalDelta).coerceIn(0.0, 100.0)
    }

    private fun temperatures(): Map<String, Double> {
        val result = linkedMapOf<String, Double>()
        File("/sys/class/thermal").listFiles().orEmpty()
            .filter { it.name.matches(Regex("thermal_zone[0-9]+")) }
            .forEach { zone ->
                val type = File(zone, "type").readTextOrNull()?.trim()?.lowercase() ?: return@forEach
                val raw = File(zone, "temp").readTextOrNull()?.trim()?.toDoubleOrNull() ?: return@forEach
                val c = if (raw > 1000) raw / 1000.0 else raw
                if (c in 0.0..120.0) result[type.take(48)] = c
            }
        return result
    }

    private fun File.readTextOrNull(): String? = runCatching { readText() }.getOrNull()
}
