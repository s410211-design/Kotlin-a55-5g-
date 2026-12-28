package dev.a55.autoboost

import android.content.Context
import java.io.ByteArrayOutputStream
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** The only privileged sysfs gateway. Writes are restricted to verified minimum-frequency nodes. */
object CpuGpu {
    data class Result(val ok: Boolean, val value: String? = null, val error: String? = null)

    private const val PREFS = "restore_journal"
    private const val ROOT_TIMEOUT_SECONDS = 15L
    private const val OUTPUT_LIMIT = 8192
    private const val GPU_DIR = "/sys/class/devfreq/10e00000.sgpu"
    private const val GPU_MIN = "$GPU_DIR/min_freq"

    private val cpuMinNode = Regex("/sys/devices/system/cpu/cpufreq/policy[0-9]+/scaling_min_freq")
    private val cpuReadNode = Regex(
        "/sys/devices/system/cpu/cpufreq/policy[0-9]+/(scaling_cur_freq|scaling_max_freq|scaling_min_freq|scaling_available_frequencies)"
    )

    private fun writable(path: String): Boolean = cpuMinNode.matches(path) || path == GPU_MIN

    private fun readable(path: String): Boolean =
        writable(path) || cpuReadNode.matches(path) ||
            path in setOf(
                "/proc/stat",
                "/sys/kernel/gpu/gpu_clock",
                "$GPU_DIR/cur_freq",
                "$GPU_DIR/max_freq",
                "$GPU_DIR/available_frequencies",
                "$GPU_DIR/current_utilization"
            )

    /** Run a bounded root command and drain output while it executes to avoid pipe deadlocks. */
    private fun shell(script: String): Pair<String, Int> {
        var process: Process? = null
        return try {
            val started = ProcessBuilder("/system/bin/su", "-c", script)
                .redirectErrorStream(true)
                .start()
            process = started
            val output = CompletableFuture.supplyAsync {
                started.inputStream.use { input ->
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
            if (!started.waitFor(ROOT_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                started.destroyForcibly()
                started.waitFor(1, TimeUnit.SECONDS)
                output.cancel(true)
                "" to 124
            } else {
                runCatching { output.get(2, TimeUnit.SECONDS) }.getOrDefault("") to started.exitValue()
            }
        } catch (e: Exception) {
            process?.destroyForcibly()
            if (e is InterruptedException) Thread.currentThread().interrupt()
            (e.message ?: "root unavailable") to if (e is InterruptedException) 125 else 126
        }
    }

    fun rootStatus(): String {
        val (out, code) = shell("id")
        return if (code == 0 && out.trim().startsWith("uid=0"))
            "Root 已取得：${out.trim().take(100)}"
        else "Root 呼叫失敗（exit=$code）：${out.trim().ifEmpty { "su 沒有回傳內容" }.take(140)}"
    }

    fun read(path: String): String? {
        if (!readable(path)) return null
        val (out, code) = shell("cat '$path'")
        return if (code == 0) out.trim().takeIf(String::isNotEmpty) else null
    }

    fun cpuMinNodes(): List<String> = (0..7).map {
        "/sys/devices/system/cpu/cpufreq/policy${it}/scaling_min_freq"
    }.filter { read(it)?.toLongOrNull() != null }

    fun gpuMinNode(): String? = GPU_MIN.takeIf { read(it)?.toLongOrNull() != null }

    private fun normalize(path: String, requested: Long): Long? {
        val directory = path.substringBeforeLast('/')
        val available = read("$directory/scaling_available_frequencies")
            ?.split(Regex("\\s+"))?.mapNotNull { it.toLongOrNull() }?.sorted()
        val maxPath = if (path == GPU_MIN) "$GPU_DIR/max_freq" else "$directory/scaling_max_freq"
        val max = read(maxPath)?.toLongOrNull() ?: return null
        val cap = minOf(requested, max)
        return available?.filter { it <= cap }?.maxOrNull() ?: cap.takeIf { it > 0L }
    }

    @Synchronized
    fun apply(context: Context, path: String, requested: Long): Result {
        if (!writable(path) || requested !in 100_000L..3_000_000L)
            return Result(false, error = "Unsupported control")

        val target = normalize(path, requested)
            ?: return Result(false, error = "Frequency table or hardware maximum unavailable")
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val originalKey = "original:$path"
        val original = prefs.getString(originalKey, null)?.toLongOrNull()
        val current = read(path)?.toLongOrNull()
            ?: return Result(false, error = "Current value unavailable")
        val previousApplied = prefs.getLong("applied:$path", Long.MIN_VALUE)

        if (original == null) {
            if (!prefs.edit().putString(originalKey, current.toString()).commit())
                return Result(false, current.toString(), "Could not persist restore point")
        } else if (previousApplied == Long.MIN_VALUE && current != original) {
            return Result(false, current.toString(), "Pending restore needs review")
        } else if (previousApplied != Long.MIN_VALUE && current != previousApplied && current != original) {
            return Result(false, current.toString(), "External value change detected")
        }
        val originalValue = original ?: current

        if (current == target) {
            val saved = prefs.edit().putLong("applied:$path", target).commit()
            return if (saved) Result(true, target.toString())
            else Result(false, target.toString(), "Could not persist applied value")
        }

        val (_, code) = shell("echo $target > '$path'")
        // Read independently even if the write command reports failure: a sysfs write may
        // have taken effect before a later shell/readback error.
        val actual = read(path)?.toLongOrNull()
        if (actual != null && actual != originalValue) {
            val saved = prefs.edit().putLong("applied:$path", actual).commit()
            if (!saved) {
                // Best-effort immediate rollback, but only if the node still has our observed value.
                if (read(path)?.toLongOrNull() == actual) {
                    shell("echo $originalValue > '$path'")
                }
                return Result(false, actual.toString(), "Applied value could not be journaled")
            }
        }
        if (code == 0 && actual == target) return Result(true, target.toString())
        return Result(false, actual?.toString(), "Write/readback mismatch ($code)")
    }

    @Synchronized
    fun restore(context: Context): List<String> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val restored = mutableListOf<String>()
        val removeKeys = mutableListOf<String>()
        prefs.all.keys.filter { it.startsWith("original:") }.forEach { key ->
            val path = key.removePrefix("original:")
            if (!writable(path)) return@forEach
            val original = prefs.getString(key, null)?.toLongOrNull() ?: return@forEach
            val applied = prefs.getLong("applied:$path", Long.MIN_VALUE)
            val current = read(path)?.toLongOrNull() ?: return@forEach
            when {
                current == original -> removeKeys += listOf(key, "applied:$path")
                applied != Long.MIN_VALUE && current == applied -> {
                    val (out, code) = shell("echo $original > '$path' && cat '$path'")
                    if (code == 0 && out.trim().lineSequence().lastOrNull()?.toLongOrNull() == original) {
                        restored += path
                        removeKeys += listOf(key, "applied:$path")
                    }
                }
                applied != Long.MIN_VALUE && current != applied -> {
                    // Preserve an external controller's value; never overwrite it.
                    removeKeys += listOf(key, "applied:$path")
                }
            }
        }
        if (removeKeys.isNotEmpty()) {
            val editor = prefs.edit()
            removeKeys.distinct().forEach { editor.remove(it) }
            editor.commit()
        }
        return restored
    }

    fun thermalReadings(): Map<String, Double> {
        val script = "for d in /sys/class/thermal/thermal_zone[0-9]*; do [ -r \"\\$d/type\" ] && [ -r \"\\$d/temp\" ] || continue; printf '%s|%s\\n' \"\\$(cat \"\\$d/type\")\" \"\\$(cat \"\\$d/temp\")\"; done"
        val (out, code) = shell(script)
        if (code != 0) return emptyMap()
        return out.lineSequence().mapNotNull { line ->
            val parts = line.split("|", limit = 2)
            val raw = parts.getOrNull(1)?.trim()?.toDoubleOrNull() ?: return@mapNotNull null
            val celsius = if (raw > 1000) raw / 1000.0 else raw
            if (!celsius.isFinite() || celsius !in 0.0..120.0) return@mapNotNull null
            parts[0].trim().lowercase().take(48) to celsius
        }.groupBy({ it.first }, { it.second })
            .mapValues { (_, temps) -> temps.maxOrNull() ?: 0.0 }
    }
}
