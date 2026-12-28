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
    override val queueCapacityBytes = RealtimeVoiceCall.FRAME_BYTES * 8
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
                queueCapacityBytes,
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
        val count = track.write(pcm, 0, pcm.size, AudioTrack.WRITE_NON_BLOCKING)
        if (count > 0) writtenFrames += count / 2
        if (count != pcm.size) throw IOException("Incomplete AudioTrack write ($count)")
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
}
