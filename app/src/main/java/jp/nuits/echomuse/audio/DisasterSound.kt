package jp.nuits.echomuse.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.util.Log
import jp.nuits.echomuse.R
import jp.nuits.echomuse.service.CallVolume
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * What announces a report. The files come from the emergency alerts of Android and repeat until 10 seconds are over, so
 * [ms] ends most of them after a repetition. An [alarm] is played as loud as an alarm clock, the others like a chime.
 */
enum class DisasterSound(val file: Int, val ms: Long, val alarm: Boolean) {
    EARLY_WARNING(R.raw.etws_earthquake, 10_000, true),
    TSUNAMI(R.raw.etws_tsunami, 5_950, true),
    DANGER(R.raw.etws_other_disaster, 3_600, true),
    WARNING(R.raw.etws_default, 1_650, false),
    INFO(R.raw.info, 700, false),
}

/**
 * Plays a [DisasterSound]. An alarm has to be heard over a call, so Muse becomes quieter meanwhile. The user can put
 * another sound for the earthquake early warning on the device, as described in the README.
 */
object DisasterSoundPlayer {
    private const val TAG = "EchoMuse"
    private val OWN_FILES = listOf("alarm.ogg", "alarm.mp3", "alarm.wav")
    /** The least volume of an alarm, as a share of the loudest. */
    private const val LEAST = 0.6

    private class Playing(val sound: DisasterSound) {
        val stop = CountDownLatch(1)
        val ended = CompletableDeferred<Unit>()
    }

    private var current: Playing? = null
    private val _sounding = MutableStateFlow(false)
    /** Whether a sound plays now. Other sounds that go on, such as the ringtone, wait for its end. */
    val sounding: StateFlow<Boolean> = _sounding.asStateFlow()
    /** Apart from the other sounds, so that it does not wait for them. */
    private val executor = Executors.newSingleThreadExecutor { Thread(it, "echomuse-alarm").apply { isDaemon = true } }

    /** Ends another sound, but nothing ends an earthquake early warning. The result completes when the sound is over. */
    @Synchronized
    fun play(ctx: Context, sound: DisasterSound): CompletableDeferred<Unit> {
        current?.let {
            if (it.sound == DisasterSound.EARLY_WARNING) return it.ended
            it.stop.countDown()
        }
        val next = Playing(sound)
        current = next
        _sounding.value = true
        executor.execute {
            try {
                if (sound.alarm) loud(ctx) { sound(ctx, next) } else sound(ctx, next)
            } finally {
                finish(next)
            }
        }
        return next.ended
    }

    @Synchronized
    private fun finish(playing: Playing) {
        if (current === playing) current = null
        _sounding.value = current != null
        playing.ended.complete(Unit)
    }

    private fun loud(ctx: Context, action: () -> Unit) {
        val audio = ctx.getSystemService(AudioManager::class.java)
        val before = audio?.getStreamVolume(AudioManager.STREAM_ALARM) ?: 0
        val least = ((audio?.getStreamMaxVolume(AudioManager.STREAM_ALARM) ?: 0) * LEAST).toInt()
        try {
            CallVolume.hushed = true
            if (before < least) setVolume(audio, least)
            action()
        } finally {
            if (before < least) setVolume(audio, before)
            CallVolume.hushed = false
        }
    }

    private fun setVolume(audio: AudioManager?, index: Int) {
        try {
            audio?.setStreamVolume(AudioManager.STREAM_ALARM, index, 0)
        } catch (e: SecurityException) {
            Log.w(TAG, "Alarm volume change refused", e) // Do Not Disturb
        }
    }

    private fun sound(ctx: Context, playing: Playing) {
        val own = if (playing.sound != DisasterSound.EARLY_WARNING) null
            else OWN_FILES.map { File(ctx.getExternalFilesDir(null), it) }.firstOrNull(File::isFile)
        if (own != null && play(playing) { it.setDataSource(own.path) }) return
        val played = play(playing) { player ->
            ctx.resources.openRawResourceFd(playing.sound.file).use { player.setDataSource(it.fileDescriptor, it.startOffset, it.length) }
        }
        if (!played && playing.sound.alarm) EarconPlayer.playAlarm()
    }

    /** Returns false if the file cannot be played. */
    private fun play(playing: Playing, open: (MediaPlayer) -> Unit): Boolean {
        val player = MediaPlayer()
        return try {
            player.setAudioAttributes(
                AudioAttributes.Builder().setUsage(if (playing.sound.alarm) AudioAttributes.USAGE_ALARM else CallVolume.VOICE_USAGE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build(),
            )
            open(player)
            player.prepare()
            if (!playing.sound.alarm) player.setVolume(CallVolume.voiceGain, CallVolume.voiceGain)
            player.start()
            playing.stop.await(minOf(player.duration.toLong().coerceAtLeast(0), playing.sound.ms), TimeUnit.MILLISECONDS)
            true
        } catch (e: Exception) {
            Log.w(TAG, "Cannot play the sound of a report", e)
            false
        } finally {
            player.release()
        }
    }
}
