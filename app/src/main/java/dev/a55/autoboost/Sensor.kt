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

    @Synchronized
    fun sample(): DeviceSample {
        val cpu = File("/proc/stat").readTextOrNull()?.let(::cpuPercent)
        val cpuFreq = (0..7).mapNotNull { policy ->
            CpuGpu.read("/sys/devices/system/cpu/cpufreq/policy$policy/scaling_cur_freq")
                ?.toLongOrNull()
        }.maxOrNull()

        // The retail A55's devfreq current_utilization raw unit has not been validated.
        // Keep GPU load unavailable rather than mislabeling an unknown counter as percent.
        val gpuLoad: Double? = null
        val gpuFreq = CpuGpu.read("/sys/class/devfreq/10e00000.sgpu/cur_freq")
            ?.toLongOrNull()?.takeIf { it in 100_000L..2_000_000L }

        val temps = temperatures().ifEmpty { CpuGpu.thermalReadings() }
        return DeviceSample(cpu, gpuLoad, cpuFreq, gpuFreq, temps)
    }

    private fun cpuPercent(raw: String): Double? {
        val fields = raw.lineSequence().firstOrNull { it.startsWith("cpu ") }
            ?.trim()?.split(Regex("\\s+"))?.drop(1) ?: return null
        // user..steal are the first eight counters; guest counters are already included.
        if (fields.size < 8) return null
        val counters = fields.take(8).map { it.toLongOrNull() ?: return null }
        if (counters.any { it < 0L }) return null
        val idle = counters[3] + counters[4]
        val total = counters.sum()
        val old = previousCpu
        previousCpu = total to idle
        if (old == null) return null
        val totalDelta = total - old.first
        val idleDelta = idle - old.second
        if (totalDelta <= 0 || idleDelta < 0 || idleDelta > totalDelta) return null
        val usage = (totalDelta - idleDelta) * 100.0 / totalDelta
        return usage.takeIf { it.isFinite() && it in 0.0..100.0 }
    }

    private fun temperatures(): Map<String, Double> {
        val result = linkedMapOf<String, Double>()
        File("/sys/class/thermal").listFiles().orEmpty()
            .filter { it.name.matches(Regex("thermal_zone[0-9]+")) }
            .forEach { zone ->
                val type = File(zone, "type").readTextOrNull()?.trim()?.lowercase() ?: return@forEach
                val raw = File(zone, "temp").readTextOrNull()?.trim()?.toDoubleOrNull() ?: return@forEach
                val c = if (raw > 1000) raw / 1000.0 else raw
                if (c.isFinite() && c in 0.0..120.0) result[type.take(48)] = c
            }
        return result
    }

    private fun File.readTextOrNull(): String? = runCatching { readText() }.getOrNull()
}
