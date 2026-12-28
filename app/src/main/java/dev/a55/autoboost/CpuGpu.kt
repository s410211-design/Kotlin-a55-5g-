package dev.a55.autoboost

import android.content.Context
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit

/** Sole privileged sysfs gateway. Only verified minimum-frequency controls are writable. */
object CpuGpu {
    data class Result(val ok: Boolean, val value: String? = null, val error: String? = null)
    private const val PREFS = "restore_journal"
    private val cpuNode = Regex("/sys/devices/system/cpu/cpufreq/policy[0-9]+/scaling_min_freq")
    private val cpuPolicyFile = Regex("/sys/devices/system/cpu/cpufreq/policy[0-9]+/(scaling_cur_freq|scaling_max_freq|scaling_available_frequencies)")

    private fun writable(path: String): Boolean = cpuNode.matches(path) || path == "/sys/kernel/gpu/gpu_min_clock"

    private fun readable(path: String): Boolean =
        writable(path) || cpuPolicyFile.matches(path) || path == "/proc/stat" ||
        path in setOf("/sys/kernel/gpu/gpu_busy", "/sys/kernel/gpu/gpu_clock", "/sys/kernel/gpu/gpu_tmu")

    private fun shell(script: String): Pair<String, Int> = try {
        val p = ProcessBuilder("su", "-c", script).redirectErrorStream(true).start()
        if (!p.waitFor(3, TimeUnit.SECONDS)) {
            p.destroyForcibly()
            "" to 124
        } else {
            val output = BufferedReader(InputStreamReader(p.inputStream)).use { it.readText().take(8192) }
            output to p.exitValue()
        }
    } catch (e: Exception) { (e.message ?: "root unavailable") to 126 }

    fun rootAvailable(): Boolean = shell("id").first.startsWith("uid=0")

    fun read(path: String): String? {
        if (!readable(path)) return null
        val (out, code) = shell("cat $path")
        return if (code == 0) out.trim().takeIf(String::isNotEmpty) else null
    }

    fun thermalReadings(): Map<String, Double> {\n        val script = "for d in /sys/class/thermal/thermal_zone[0-9]*; do [ -r \\"$d/type\\" ] && [ -r \\"$d/temp\\" ] || continue; printf \\"%s|%s\\\\n\\" \\"$(cat \\"$d/type\\")\\" \\"$(cat \\"$d/temp\\")\\"; done"\n        val (out, code) = shell(script)\n        if (code != 0) return emptyMap()\n        return out.lineSequence().mapNotNull { line ->\n            val parts = line.split("|", limit = 2)\n            val raw = parts.getOrNull(1)?.trim()?.toDoubleOrNull() ?: return@mapNotNull null\n            val celsius = if (raw > 1000) raw / 1000.0 else raw\n            if (celsius !in 0.0..120.0) return@mapNotNull null\n            parts[0].trim().lowercase().take(48) to celsius\n        }.toMap()\n    }\n\n    fun cpuMinNodes(): List<String> = (0..7).map {
        "/sys/devices/system/cpu/cpufreq/policy$it/scaling_min_freq"
    }.filter { read(it) != null }

    fun gpuMinNode(): String? = "/sys/kernel/gpu/gpu_min_clock".takeIf { read(it) != null }

    private fun normalize(path: String, requested: Long): Long {
        if (path == "/sys/kernel/gpu/gpu_min_clock") {
            return listOf(450_000L, 544_000L, 648_000L, 750_000L, 864_000L, 960_000L, 1_025_000L, 1_152_000L, 1_300_000L)
                .filter { it <= requested }.maxOrNull() ?: 450_000L
        }
        val directory = path.substringBeforeLast('/')
        val available = read("$directory/scaling_available_frequencies")
            ?.split(Regex("\\s+"))?.mapNotNull { it.toLongOrNull() }?.sorted()
        val max = read("$directory/scaling_max_freq")?.toLongOrNull()
        val cap = if (max != null) minOf(requested, max) else requested
        return available?.filter { it <= cap }?.maxOrNull() ?: cap
    }

    fun apply(context: Context, path: String, requested: Long): Result {
        if (!writable(path) || requested !in 100_000L..3_000_000L) return Result(false, error = "Unsupported control")
        val target = normalize(path, requested)
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val originalKey = "original:$path"
        if (!prefs.contains(originalKey)) {
            val original = read(path) ?: return Result(false, error = "Cannot read original value")
            prefs.edit().putString(originalKey, original).apply()
        }
        val (out, code) = shell("echo $target > $path && cat $path")
        val actual = out.trim().lineSequence().lastOrNull()
        if (code == 0 && actual == target.toString()) {
            prefs.edit().putLong("applied:$path", target).apply()
            return Result(true, actual)
        }
        return Result(false, actual, "Write/readback mismatch ($code)")
    }

    fun restore(context: Context): List<String> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val restored = mutableListOf<String>()
        prefs.all.keys.filter { it.startsWith("original:") }.forEach { key ->
            val path = key.removePrefix("original:")
            val original = prefs.getString(key, null)?.toLongOrNull() ?: return@forEach
            val applied = prefs.getLong("applied:$path", Long.MIN_VALUE)
            val current = read(path)?.toLongOrNull()
            if (writable(path) && applied != Long.MIN_VALUE && current == applied) {
                val (out, code) = shell("echo $original > $path && cat $path")
                if (code == 0 && out.trim().lineSequence().lastOrNull() == original.toString()) restored += path
            }
        }
        prefs.edit().clear().apply()
        return restored
    }
}
