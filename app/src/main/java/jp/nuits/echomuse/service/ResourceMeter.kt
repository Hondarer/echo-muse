package jp.nuits.echomuse.service

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Debug
import android.os.Process
import android.os.StatFs
import android.os.SystemClock
import java.io.File
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** Measures what [ResourceHistory] keeps. Everything is read from the device, and nothing is changed. */
internal class ResourceMeter(private val context: Context) {
    class Reading(val record: ResourceHistory.Record, val lowMemory: Boolean)

    /** When the app started, in epoch seconds. Taken once, since the clock of the device can be set later. */
    private val started = Instant.now().epochSecond - (SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime()) / 1_000
    private var cpuTime = 0L
    private var cpuSince = Process.getStartElapsedRealtime()
    private val thermal by lazy {
        val zones = File(THERMAL).listFiles { file -> file.name.startsWith("thermal_zone") }.orEmpty()
            .associateBy { text(File(it, "type"))?.trim().orEmpty() }
        (zones["mtktscpu"] ?: zones.entries.firstOrNull { "cpu" in it.key }?.value)?.let { File(it, "temp") }
    }

    /** [detailed] also finds out which part of the app uses the memory, which takes the most time. */
    fun read(detailed: Boolean, busy: Boolean): Reading {
        val status = text(File("/proc/self/status"))?.lines().orEmpty()
        fun value(name: String) = status.firstOrNull { it.startsWith("$name:") }?.let { NUMBER.find(it)?.value?.toLongOrNull() }
        val own = value("RssAnon")?.let { it + (value("VmSwap") ?: 0) }
        val parts = if (detailed) Debug.MemoryInfo().also(Debug::getMemoryInfo) else null
        fun part(name: String) = parts?.getMemoryStat("summary.$name")?.toLongOrNull()
        val memory = ActivityManager.MemoryInfo().also { context.getSystemService(ActivityManager::class.java).getMemoryInfo(it) }
        val used = Process.getElapsedCpuTime()
        val now = SystemClock.elapsedRealtime()
        val cpu = if (now > cpuSince) (used - cpuTime) * 100.0 / (now - cpuSince) / Runtime.getRuntime().availableProcessors() else null
        cpuTime = used
        cpuSince = now
        return Reading(
            ResourceHistory.Record(
                Instant.now().epochSecond, started, own, part("java-heap"), part("native-heap"), part("graphics"),
                value("Threads")?.toInt(), File("/proc/self/fd").list()?.size, cpu, memory.availMem / 1024,
                runCatching { StatFs(context.filesDir.path).availableBytes / 1024 }.getOrNull(),
                // Not every version lets an app read it.
                thermal?.let(::text)?.trim()?.toDoubleOrNull()?.let { it / 1_000 }?.takeIf { it in 1.0..150.0 }, busy,
            ),
            memory.lowMemory,
        )
    }

    /** Tells which installation of the app has started, and how it ended before. */
    fun start(): ResourceHistory.Event {
        val installed = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime / 1_000 }.getOrDefault(0)
        val last = runCatching {
            context.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(null, 0, 1).firstOrNull()
        }.getOrNull()
        val booted = System.currentTimeMillis() - SystemClock.elapsedRealtime()
        val after = when {
            last == null -> "unknown"
            last.timestamp < booted -> "device_restart"
            else -> reason(last.reason, last.description)
        }
        val memory = last?.pss?.takeIf { it > 0 && after != "device_restart" }?.let { " memory=${it / 1024}MB" }.orEmpty()
        return ResourceHistory.Event(started, "${ResourceHistory.START} installed=${LocalDateTime.ofInstant(Instant.ofEpochSecond(installed), ZoneId.systemDefault()).truncatedTo(ChronoUnit.MINUTES)} after=$after$memory")
    }

    private fun text(file: File) = try {
        file.readText()
    } catch (_: Exception) {
        null
    }

    companion object {
        private const val THERMAL = "/sys/class/thermal"
        private val NUMBER = Regex("\\d+")

        fun reason(reason: Int, description: String?) = when {
            description?.contains("installPackage") == true -> "app_update"
            reason == ApplicationExitInfo.REASON_LOW_MEMORY -> "low_memory"
            reason == ApplicationExitInfo.REASON_CRASH -> "crash"
            reason == ApplicationExitInfo.REASON_CRASH_NATIVE -> "native_crash"
            reason == ApplicationExitInfo.REASON_ANR -> "not_responding"
            reason == ApplicationExitInfo.REASON_SIGNALED -> "killed"
            reason == ApplicationExitInfo.REASON_EXIT_SELF -> "own_exit"
            reason == ApplicationExitInfo.REASON_USER_REQUESTED -> "stopped_by_hand"
            else -> "other_$reason"
        }
    }
}
