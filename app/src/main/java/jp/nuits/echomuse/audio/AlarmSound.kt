package jp.nuits.echomuse.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.util.Log
import jp.nuits.echomuse.service.CallVolume
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The sound of an earthquake early warning. It has to be heard over a call, so Muse becomes quieter meanwhile. The user
 * can put another sound on the device, as described in docs/axis.md. The sounds of television and phones need a license.
 */
object AlarmSound {
    private const val TAG = "EchoMuse"
    val FILES = listOf("alarm.ogg", "alarm.mp3", "alarm.wav")
    private const val LONGEST_S = 10L
    /** The least volume, as a share of the loudest. */
    private const val LEAST = 0.6

    private val playing = AtomicBoolean()
    /** Apart from the other sounds, so that it does not wait for them. */
    private val executor = Executors.newSingleThreadExecutor { Thread(it, "echomuse-alarm").apply { isDaemon = true } }

    fun play(ctx: Context) {
        if (!playing.compareAndSet(false, true)) return
        executor.execute {
            val audio = ctx.getSystemService(AudioManager::class.java)
            val before = audio?.getStreamVolume(AudioManager.STREAM_ALARM) ?: 0
            val least = ((audio?.getStreamMaxVolume(AudioManager.STREAM_ALARM) ?: 0) * LEAST).toInt()
            try {
                CallVolume.hushed = true
                if (before < least) setVolume(audio, least)
                val file = FILES.map { File(ctx.getExternalFilesDir(null), it) }.firstOrNull(File::isFile)
                if (file == null || !play(file)) EarconPlayer.playAlarm()
            } finally {
                if (before < least) setVolume(audio, before)
                CallVolume.hushed = false
                playing.set(false)
            }
        }
    }

    private fun setVolume(audio: AudioManager?, index: Int) {
        try {
            audio?.setStreamVolume(AudioManager.STREAM_ALARM, index, 0)
        } catch (e: SecurityException) {
            Log.w(TAG, "Alarm volume change refused", e) // Do Not Disturb
        }
    }

    /** Returns false if the file cannot be played. */
    private fun play(file: File): Boolean {
        val player = MediaPlayer()
        return try {
            val ended = CountDownLatch(1)
            player.setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build(),
            )
            player.setDataSource(file.path)
            player.setOnCompletionListener { ended.countDown() }
            player.prepare()
            player.start()
            // Callbacks may not come without a looper, so the length counts as well.
            ended.await(minOf(player.duration.toLong().coerceAtLeast(0), LONGEST_S * 1000), TimeUnit.MILLISECONDS)
            true
        } catch (e: Exception) {
            Log.w(TAG, "Cannot play the alarm file", e)
            false
        } finally {
            player.release()
        }
    }
}
