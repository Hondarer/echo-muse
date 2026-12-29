package jp.nuits.echomuse.service

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Whether the slider on top of the device covers the lens. Android gives apps no way to ask for it, so this reads the state of
 * the window manager, which needs the permission DUMP, given with adb. LineageOS also has to turn on the switch of the slider.
 * docs/muse-protocol-scope.md has both steps.
 */
internal object CameraCover {
    private const val DISABLED = "/sys/devices/platform/gpio-keys/disabled_switches"
    /** SW_CAMERA_LENS_COVER of Linux. */
    private const val SWITCH = 9
    private const val TIMEOUT_MS = 2_000L
    private val STATE = Regex("mCameraLensCoverState=(\\w+)")

    /** True if closed, false if open, and null if the device cannot tell. */
    suspend fun closed(context: Context): Boolean? {
        if (context.checkSelfPermission(Manifest.permission.DUMP) != PackageManager.PERMISSION_GRANTED) return null
        return withContext(Dispatchers.IO) {
            try {
                // While the switch is off, the state stays the same wherever the slider is.
                if (!enabled(File(DISABLED).readText())) null else parse(runInterruptible { dump() })
            } catch (e: IOException) {
                Log.w("EchoMuse", "The camera cover was not read: ${e.message}")
                null
            }
        }
    }

    private fun dump(): String {
        val process = ProcessBuilder("/system/bin/dumpsys", "-t", "1", "window", "policy").redirectErrorStream(true).start()
        try {
            process.outputStream.close()
            val text = process.inputStream.bufferedReader().readText()
            process.waitFor(TIMEOUT_MS, TimeUnit.MILLISECONDS)
            return text
        } finally {
            process.destroy()
        }
    }

    /** [disabled] lists numbers and ranges, such as "1,5-9". */
    fun enabled(disabled: String): Boolean = disabled.trim().split(',').filter { it.isNotBlank() }.none { part ->
        val ends = part.trim().split('-').map { it.toIntOrNull() ?: return false }
        SWITCH in ends.first()..ends.last()
    }

    fun parse(dump: String): Boolean? = when (STATE.find(dump)?.groupValues?.get(1)) {
        "CAMERA_LENS_COVERED" -> true
        "CAMERA_LENS_UNCOVERED" -> false
        else -> null
    }
}
