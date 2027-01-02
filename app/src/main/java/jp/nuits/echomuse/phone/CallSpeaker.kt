// From https://github.com/muserooms/android (MIT License), see THIRD_PARTY_NOTICES.md.
package jp.nuits.echomuse.phone

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.SystemClock
import jp.nuits.echomuse.audio.ScreenSound
import java.io.Closeable
import kotlin.math.roundToInt

/** Where the caller is heard. */
internal interface CallSpeaker : Closeable {
    /** Never waits: sound that finds no room is lost rather than played late. */
    fun play(samples: ShortArray)
    /** Null where it is not known. */
    val progress: Played? get() = null
    /** For the log. */
    val report: String get() = ""
}

/**
 * The Echo Show's speaker, on the voice call volume and as loud as Muse's voice: the music volume is muted
 * while the owner is on the phone.
 */
internal class EchoSpeaker : CallSpeaker {
    private val converter = PhoneToSpeaker()
    /** Less than for Muse: what comes out of the speaker can go back to the caller. */
    private val lift = VoiceLift(startDb = 6f, mostDb = 10f, rate = CallSound.RATE)
    private val track: AudioTrack
    private val room: PlayRoom
    /** Frames that found no room. */
    private var lost = 0

    init {
        val least = AudioTrack.getMinBufferSize(CallSound.SPEAKER_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(CallSound.SPEAKER_RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .setBufferSizeInBytes(maxOf(least, MOST * 2))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        room = PlayRoom(STEP, FIRST, track.bufferCapacityInFrames)
        track.bufferSizeInFrames = room.frames
        try { track.play() } catch (e: Exception) { track.release(); throw e }
    }

    override fun play(samples: ShortArray) {
        val lifted = lift.feed(samples, 0f)
        val sound = converter.convert(lifted)
        if (room.follow(track.underrunCount, lost)) {
            track.write(ShortArray(STEP), 0, STEP, AudioTrack.WRITE_NON_BLOCKING)
        }
        if (track.bufferSizeInFrames < room.frames) track.bufferSizeInFrames = room.frames
        val taken = track.write(sound, 0, sound.size, AudioTrack.WRITE_NON_BLOCKING)
        lost += sound.size - taken.coerceAtLeast(0)
        if (ScreenSound.recording && taken > 0) {
            val played = (taken / (CallSound.SPEAKER_RATE / CallSound.RATE)).coerceIn(1, lifted.size)
            ScreenSound.playShorts(this, lifted.copyOf(played), CallSound.RATE, SystemClock.elapsedRealtime() + ScreenSound.latencyMs)
        }
    }

    override val progress get() = Played((track.playbackHeadPosition.toLong() * 1_000 / CallSound.SPEAKER_RATE).toInt(),
        (lost.toLong() * 1_000 / CallSound.SPEAKER_RATE).toInt(), track.underrunCount)

    override val report get() = "speaker: ${room.frames * 1_000 / CallSound.SPEAKER_RATE} ms may wait, ${track.underrunCount} breaks, ${lost * 1_000 / CallSound.SPEAKER_RATE} ms lost, caller ${lift.speechDb?.roundToInt()} dB, up by ${lift.liftDb.roundToInt()} dB, trim ${0f.roundToInt()} dB"

    override fun close() {
        if (ScreenSound.recording) ScreenSound.cut(this)
        runCatching { track.pause(); track.flush() }
        track.release()
    }

    private companion object {
        /** The Echo Show's audio takes 16 ms at a time. */
        const val STEP = CallSound.SPEAKER_RATE * 16 / 1_000
        /** 64 ms. In a test without a call on the Echo Show 5 (2nd generation) 32 ms lost a little and 48 ms nothing. */
        const val FIRST = 4 * STEP
        /** 240 ms: more delay would disturb a talk more than a gap. */
        const val MOST = 15 * STEP
    }
}
