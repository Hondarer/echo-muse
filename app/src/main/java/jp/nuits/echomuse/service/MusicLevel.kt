package jp.nuits.echomuse.service

import android.media.audiofx.Visualizer
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import kotlin.math.sqrt

/**
 * How loud the music is at this moment. The Bluetooth app of the system plays it, so its sound never passes through
 * this app. Android lets an app look at the sound of the whole device instead, with the microphone permission.
 */
internal class MusicLevel {
    private val thread = lazy { HandlerThread("music-level").apply { start() } }
    private val handler by lazy { Handler(thread.value.looper) }
    private var listening = false
    @Volatile private var level: Float? = null

    // Only the thread uses these.
    private var visualizer: Visualizer? = null
    private var wave = ByteArray(0)
    private var scale = newScale()

    /** From 0 for silence to 1 for the loudest sound of the last seconds, or null if that is unknown. */
    fun now(): Float? = level

    /** Call this on the main thread. */
    fun listen(on: Boolean) {
        if (listening == on) return
        listening = on
        handler.removeCallbacks(look)
        if (on) handler.post(look) else handler.post(::close)
    }

    /** The object cannot be used after this. */
    fun end() {
        if (!thread.isInitialized()) return
        listen(false)
        thread.value.quitSafely()
    }

    private val look = object : Runnable {
        override fun run() {
            val source = visualizer ?: open()
            val heard = source != null && runCatching { source.getWaveForm(wave) }.getOrNull() == Visualizer.SUCCESS
            if (heard) level = scale.of(rms(wave)) else close()
            handler.postDelayed(this, if (heard) STEP_MS else RETRY_MS)
        }
    }

    private fun open(): Visualizer? = try {
        Visualizer(WHOLE_DEVICE).also {
            visualizer = it
            it.captureSize = Visualizer.getCaptureSizeRange()[1]
            // The other mode makes quiet and loud sounds look the same.
            it.scalingMode = Visualizer.SCALING_MODE_AS_PLAYED
            it.enabled = true
            wave = ByteArray(it.captureSize)
            scale = newScale()
        }
    } catch (e: RuntimeException) {
        Log.w(TAG, "cannot follow the music: ${e.javaClass.simpleName}")
        close()
        null
    }

    private fun close() {
        visualizer?.release()
        visualizer = null
        level = null
    }

    companion object {
        private const val TAG = "MusicLevel"
        private const val WHOLE_DEVICE = 0
        private const val STEP_MS = 33L
        private const val RETRY_MS = 10_000L

        /**
         * Music changes less than a voice, so a smaller range shows its rhythm. The loudest sound halves in about 5 s.
         * The bytes come after the volume control, so at a low volume even loud music stays near 1.
         */
        private fun newScale() = LoudnessScale(quietestPeak = 0.25f, forget = 0.995f, rangeDb = 14f)

        /** [wave] has unsigned bytes with silence at 128. */
        internal fun rms(wave: ByteArray): Float {
            if (wave.isEmpty()) return 0f
            var sum = 0.0
            for (byte in wave) {
                val sample = (byte.toInt() and 0xFF) - 128
                sum += sample * sample
            }
            return sqrt(sum / wave.size).toFloat()
        }
    }
}
