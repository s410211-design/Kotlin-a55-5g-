package dev.a55.autoboost

import android.content.Context
import java.io.ByteArrayOutputStream
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** Sole privileged sysfs gateway. Only verified minimum-frequency controls are writable. */
object CpuGpu {
    data class Result(val ok: Boolean, val value: String? = null, val error: String? = null)
    private const val PREFS = "restore_journal"
    private const val ROOT_TIMEOUT_SECONDS = 15L
    private const val OUTPUT_LIMIT = 8192
    private val cpuNode = Regex("/sys/devices/system/cpu/cpufreq/policy[0-9]+/scaling_min_freq")
    private val cpuPolicyFile = Regex("/sys/devices/system/cpu/cpufreq/policy[0-9]+/(scaling_cur_freq|scaling_max_freq|scaling_available_frequencies)")

    private fun writable(path: String): Boolean = cpuNode.matches(path) || path == "/sys/kernel/gpu/gpu_min_clock"

    private fun readable(path: String): Boolean =
        writable(path) || cpuPolicyFile.matches(path) || path == "/proc/stat" ||
            path in setOf("/sys/kernel/gpu/gpu_busy", "/sys/kernel/gpu/gpu_clock", "/sys/kernel/gpu/gpu_tmu")

    /**
     * Drain stdout while the process runs (avoids pipe deadlocks), cap retained output,
     * use the known KernelSU entry point, and allow time for the first authorization prompt.
     */
    private fun shell(script: String): Pair<String, Int> {
        var process: Process? = null
        return try {
            val started = ProcessBuilder("/system/bin/su", "-c", script)
                .redirectErrorStream(true)
                .start()
            process = started
            val running = started
            val output = CompletableFuture.supplyAsync {
                running.inputStream.use { input ->
                    val retained = ByteArrayOutputStream()
                    val buffer = ByteArray(1024)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        val remaining = OUTPUT_LIMIT - retained.size()
                        if (remaining > 0) retained.write(buffer, 0, minOf(count, remaining))
                    }
                    retained.toString(Charsets.UTF_8.name())
                }
            }
            if (!running.waitFor(ROOT_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                running.destroyForcibly()
                running.waitFor(1, TimeUnit.SECONDS)
                output.cancel(true)
                "" to 124
            } else {
                val text = runCatching { output.get(2, TimeUnit.SECONDS) }.getOrDefault("")
                text to running.exitValue()
            }
        } catch (e: Exception) {
            process?.destroyForcibly()
            if (e is InterruptedException) Thread.currentThread().interrupt()
            (e.message ?: "root unavailable") to if (e is InterruptedException) 125 else 126
        }
    }

    fun rootStatus(): String {
        val (out, code) = shell("id")
        return if (code == 0 && out.trim().startsWith("uid=0")) "Root 已取得：${out.trim().take(100)}"
        else "Root 呼叫失敗（exit=$code）：${out.trim().ifEmpty { "su 沒有回傳內容" }.take(140)}"
    }

    fun rootAvailable(): Boolean = rootStatus().startsWith("Root 已取得")

    fun read(path: String): String? {
        if (!readable(path)) return null
        val (out, code) = shell("cat $path")
        return if (code == 0) out.trim().takeIf(String::isNotEmpty) else null
    }

    fun thermalReadings(): Map<String, Double> {
        val script = "for d in /sys/class/thermal/thermal_zone[0-9]*; do [ -r \"\$d/type\" ] && [ -r \"\$d/temp\" ] || continue; printf '%s|%s\\n' \"$(cat \"\$d/type\")\" \"$(cat \"\$d/temp\")\"; done"
        val (out, code) = shell(script)
        if (code != 0) return emptyMap()
        val readings = out.lineSequence().mapNotNull { line ->
            val parts = line.split("|", limit = 2)
            val raw = parts.getOrNull(1)?.trim()?.toDoubleOrNull() ?: return@mapNotNull null
            val celsius = if (raw > 1000) raw / 1000.0 else raw
            if (!celsius.isFinite() || celsius !in 0.0..120.0) return@mapNotNull null
            parts[0].trim().lowercase().take(48) to celsius
        }.toList()
        return readings.groupBy({ it.first }, { it.second }).mapValues { (_, temps) -> temps.maxOrNull() ?: 0.0 }
    }

    fun cpuMinNodes(): List<String> = (0..7).map {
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
        val original = prefs.getString(originalKey, null)?.toLongOrNull()
        val current = read(path)?.toLongOrNull() ?: return Result(false, error = "Current value unavailable")
        val previousApplied = prefs.getLong("applied:$path", Long.MIN_VALUE)

        if (original == null) {
            prefs.edit().putString(originalKey, current.toString()).apply()
        } else if (previousApplied == Long.MIN_VALUE && current != original) {
            return Result(false, current.toString(), "Pending restore needs review")
        } else if (previousApplied != Long.MIN_VALUE && current != previousApplied && current != original) {
            return Result(false, current.toString(), "External value change detected")
        }

        if (current == target) {
            prefs.edit().putLong("applied:$path", target).apply()
            return Result(true, target.toString())
        }
        val (out, code) = shell("echo $target > $path && cat $path")
        val actual = out.trim().lineSequence().lastOrNull()?.toLongOrNull()
        if (actual != null) prefs.edit().putLong("applied:$path", actual).apply()
        if (code == 0 && actual == target) return Result(true, actual.toString())
        return Result(false, actual?.toString(), "Write/readback mismatch ($code)")
    }

    fun restore(context: Context): List<String> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val restored = mutableListOf<String>()
        val removeKeys = mutableListOf<String>()
        prefs.all.keys.filter { it.startsWith("original:") }.forEach { key ->
            val path = key.removePrefix("original:")
            val original = prefs.getString(key, null)?.toLongOrNull() ?: return@forEach
            val applied = prefs.getLong("applied:$path", Long.MIN_VALUE)
            val current = read(path)?.toLongOrNull() ?: return@forEach
            when {
                current == original -> removeKeys += listOf(key, "applied:$path")
                applied != Long.MIN_VALUE && current == applied -> {
                    val (out, code) = shell("echo $original > $path && cat $path")
                    if (code == 0 && out.trim().lineSequence().lastOrNull()?.toLongOrNull() == original) {
                        restored += path
                        removeKeys += listOf(key, "applied:$path")
                    }
                }
                applied != Long.MIN_VALUE && current != applied -> {
                    // Another controller changed it; leave that value untouched.
                    removeKeys += listOf(key, "applied:$path")
                }
            }
        }
        val editor = prefs.edit()
        removeKeys.distinct().forEach { editor.remove(it) }
        editor.apply()
        return restored
    }
}
