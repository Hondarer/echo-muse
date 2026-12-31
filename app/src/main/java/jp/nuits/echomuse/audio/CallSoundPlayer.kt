package jp.nuits.echomuse.audio

import android.media.AudioAttributes
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaPlayer
import jp.nuits.echomuse.service.CallVolume
import jp.nuits.echomuse.service.MuseSpeech
import jp.nuits.muse.audio.SoundPlayer
import jp.nuits.muse.protocol.CommandFailure
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.Closeable

/**
 * Plays the sounds of `sound.play` during a call. They mix with Muse's voice and are as loud as it, because they play the same way.
 * The player of the library would play them as music, which a call turns down. The microphone stays open.
 */
internal class CallSoundPlayer(private val scope: CoroutineScope) : SoundPlayer, Closeable {
    private class Playing {
        val player = MediaPlayer()
        val ended = CompletableDeferred<Unit>()
        var started = false
    }

    private var active: Playing? = null
    private var closed = false

    override val interruptions = 0L
    override val state @Synchronized get() = when {
        closed -> SoundPlayer.State.CLOSED
        active != null -> SoundPlayer.State.BUSY
        else -> SoundPlayer.State.IDLE
    }

    @Synchronized
    private fun begin(): Playing {
        if (closed) throw interrupted()
        if (active != null) throw CommandFailure("busy", "Wait until the current sound ends")
        return Playing().also { active = it }
    }

    override suspend fun play(mp3: ByteArray, limitMs: Int, beforeStart: () -> Unit): Int {
        val playing = begin()
        try {
            return withContext(Dispatchers.IO) {
                checkFormat(mp3)
                val player = playing.player
                player.setAudioAttributes(
                    AudioAttributes.Builder().setUsage(CallVolume.VOICE_USAGE)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build(),
                )
                player.setDataSource(MuseSpeech.Source(mp3))
                player.setOnCompletionListener { playing.ended.complete(Unit) }
                player.setOnErrorListener { _, _, _ -> playing.ended.complete(Unit); true }
                player.prepare()
                val duration = player.duration
                require(duration > 0)
                synchronized(this@CallSoundPlayer) {
                    if (closed) throw interrupted()
                    beforeStart()
                    player.setVolume(CallVolume.voiceGain, CallVolume.voiceGain)
                    player.start()
                    playing.started = true
                }
                scope.launch { watch(playing, limitMs) }
                duration
            }
        } catch (e: Exception) {
            release(playing)
            throw e
        }
    }

    private suspend fun watch(playing: Playing, limitMs: Int) {
        try {
            withTimeoutOrNull(limitMs.toLong()) {
                while (!playing.ended.isCompleted) {
                    delay(50)
                    // An alarm makes it quieter, like Muse's voice.
                    synchronized(this@CallSoundPlayer) {
                        if (active === playing) playing.player.setVolume(CallVolume.voiceGain, CallVolume.voiceGain)
                    }
                }
            }
        } finally {
            release(playing)
        }
    }

    @Synchronized
    private fun release(playing: Playing) {
        if (active !== playing) return
        active = null
        playing.player.release()
        playing.ended.complete(Unit)
    }

    @Synchronized
    override fun close() {
        closed = true
        // One that still loads notices it before it starts.
        active?.takeIf { it.started }?.let(::release)
    }

    /** The same limits as in the library. */
    private fun checkFormat(mp3: ByteArray) {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(MuseSpeech.Source(mp3))
            require(extractor.trackCount == 1)
            val format = extractor.getTrackFormat(0)
            require(format.getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_AUDIO_MPEG)
            require(format.getInteger(MediaFormat.KEY_SAMPLE_RATE) >= 11_000)
        } finally {
            extractor.release()
        }
    }

    private fun interrupted() = CommandFailure("interrupted", "Sound was stopped")
}
