package jp.nuits.echomuse.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import jp.nuits.muse.protocol.RealtimeVoiceCall
import jp.nuits.muse.protocol.VoicePcmSink
import java.io.Closeable
import java.io.IOException

/**
 * Plays Muse's voice like the SDK's AndroidPcm24kTrack, which always shares its volume with the music.
 * This one plays as [usage], at the volume that [gain] returns.
 */
internal class VoiceTrack(usage: Int, private val gain: () -> Float) : VoicePcmSink, Closeable {
    override val outputLatencyMs = 0L

    private var volume = gain()
    private val track = AudioTrack.Builder()
        .setAudioAttributes(
            AudioAttributes.Builder().setUsage(usage).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
        )
        .setAudioFormat(
            AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(RealtimeVoiceCall.SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build()
        )
        .setBufferSizeInBytes(
            maxOf(
                WANTED_BYTES,
                AudioTrack.getMinBufferSize(
                    RealtimeVoiceCall.SAMPLE_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT,
                ),
            )
        )
        .setTransferMode(AudioTrack.MODE_STREAM)
        .build()
        .apply {
            try {
                setVolume(volume)
                play()
            } catch (e: Exception) {
                release()
                throw e
            }
        }
    /** The device may give less than asked for. */
    override val queueCapacityBytes = minOf(WANTED_BYTES, track.bufferSizeInFrames * 2).coerceAtLeast(RealtimeVoiceCall.FRAME_BYTES)
    private var released = false
    private var writtenFrames = 0L
    private var lastHead = 0L
    private var headWrap = 0L

    override val queuedBytes: Int
        @Synchronized get() {
            if (released || track.playState != AudioTrack.PLAYSTATE_PLAYING) throw IOException("Audio output stopped")
            // The position is an unsigned 32-bit counter.
            val head = track.playbackHeadPosition.toLong() and 0xffffffffL
            if (head < lastHead) headWrap += 0x100000000L
            lastHead = head
            return ((writtenFrames - headWrap - head).coerceAtLeast(0) * 2)
                .coerceAtMost(queueCapacityBytes.toLong()).toInt()
        }

    @Synchronized
    override fun writePcm(pcm: ByteArray): Int {
        require(pcm.size in 2..RealtimeVoiceCall.FRAME_BYTES && pcm.size % 2 == 0)
        if (queuedBytes + pcm.size > queueCapacityBytes) throw IOException("Audio playback queue full")
        val wanted = gain()
        if (wanted != volume) {
            volume = wanted
            track.setVolume(wanted)
        }
        writtenFrames += writeAll(pcm.size, { from, size -> track.write(pcm, from, size, AudioTrack.WRITE_NON_BLOCKING) }) / 2
        return queuedBytes
    }

    @Synchronized
    override fun flushPcm(): Int {
        if (released) return 0
        val discarded = queuedBytes
        track.pause()
        track.flush()
        writtenFrames = 0
        lastHead = 0
        headWrap = 0
        track.play()
        return discarded
    }

    @Synchronized
    override fun close() {
        if (released) return
        released = true
        try {
            track.pause()
            track.flush()
            track.stop()
        } finally {
            track.release()
        }
    }

    private companion object {
        const val WANTED_BYTES = RealtimeVoiceCall.FRAME_BYTES * 8
    }
}

/**
 * Like the SDK's AndroidPcm24kTrack since v0.5.0: a track that is full for a moment costs a few milliseconds of sound,
 * not the call. Returns how many bytes [write] took within [waitMs]. The rest is dropped. A broken track still fails.
 */
internal fun writeAll(
    size: Int,
    write: (from: Int, size: Int) -> Int,
    waitMs: Long = 40L,
    now: () -> Long = { System.nanoTime() / 1_000_000 },
    sleep: (Long) -> Unit = { Thread.sleep(it) },
): Int {
    val until = now() + waitMs
    var done = 0
    while (true) {
        val count = write(done, size - done)
        if (count < 0) throw IOException("AudioTrack write failed ($count)")
        done += count
        if (done >= size || now() >= until) return done
        sleep(5L)
    }
}
