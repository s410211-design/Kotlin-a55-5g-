package dev.a55.autoboost

import android.content.Context
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit

/** Sole gateway for privileged sysfs access. Only known minimum-clock nodes are writable. */
object CpuGpu {
    data class Result(val ok: Boolean, val value: String? = null, val error: String? = null)
    private const val PREFS = "restore_journal"

    private fun writable(path: String): Boolean =
        path.matches(Regex("/sys/devices/system/cpu/cpufreq/policy[0-9]+/scaling_min_freq")) ||
        path == "/sys/kernel/gpu/gpu_min_clock"

    private fun readable(path: String): Boolean =
        writable(path) || path == "/proc/stat" ||
        path in setOf("/sys/kernel/gpu/gpu_busy", "/sys/kernel/gpu/gpu_clock", "/sys/kernel/gpu/gpu_tmu")

    private fun shell(script: String): Pair<String, Int> = try {
        val p = ProcessBuilder("su", "-c", script).redirectErrorStream(true).start()
        val output = BufferedReader(InputStreamReader(p.inputStream)).use { it.readText().take(8192) }
        if (!p.waitFor(3, TimeUnit.SECONDS)) { p.destroyForcibly(); "" to 124 }
        else output to p.exitValue()
    } catch (e: Exception) { (e.message ?: "root unavailable") to 126 }

    fun rootAvailable(): Boolean = shell("id").first.startsWith("uid=0")

    fun read(path: String): String? {
        if (!readable(path)) return null
        val (out, code) = shell("cat $path")
        return if (code == 0) out.trim().takeIf(String::isNotEmpty) else null
    }

    fun cpuMinNodes(): List<String> = (0..7).map {
        "/sys/devices/system/cpu/cpufreq/policy$it/scaling_min_freq"
    }.filter { read(it) != null }

    fun gpuMinNode(): String? = "/sys/kernel/gpu/gpu_min_clock".takeIf { read(it) != null }

    fun apply(context: Context, path: String, target: Long): Result {
        if (!writable(path) || target !in 100_000L..3_000_000L) return Result(false, error = "Unsupported control")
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
