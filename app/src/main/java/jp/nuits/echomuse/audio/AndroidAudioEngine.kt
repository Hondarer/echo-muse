package jp.nuits.echomuse.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.SystemClock
import jp.nuits.echomuse.service.CallVolume
import jp.nuits.muse.protocol.RealtimeVoiceCall
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

object EarconPlayer {
    private const val SAMPLE_RATE = RealtimeVoiceCall.SAMPLE_RATE
    private const val TYPING_MS = 680
    private const val ENTER_MS = 150
    private const val TYPING_GAIN = 0.087
    /** A track stays open for so long after its sound. */
    private const val TAIL_MS = 90L

    private data class ToneSpec(
        val freqHz: Double,
        val durationMs: Int,
        val startOffsetMs: Int,
        val amplitude: Double,
        val decayRate: Double = 7.5,
        val attackMs: Int = 8,
    )

    private fun soundThread(name: String) = Executors.newSingleThreadExecutor { r -> Thread(r, name).apply { isDaemon = true } }

    private val executor = soundThread("echomuse-earcon")
    private val typingExecutor by lazy { soundThread("echomuse-typing") }
    private val typingTurn = AtomicInteger()

    private val wakeChimePcm: ByteArray by lazy {
        synthesize(
            totalDurationMs = 270,
            tones = listOf(
                ToneSpec(freqHz = 523.25, durationMs = 115, startOffsetMs = 0, amplitude = 0.56, decayRate = 8.0),
                ToneSpec(freqHz = 783.99, durationMs = 185, startOffsetMs = 85, amplitude = 0.62, decayRate = 7.0),
            ),
        )
    }

    private val readyChimePcm: ByteArray by lazy {
        synthesize(
            totalDurationMs = 135,
            tones = listOf(
                ToneSpec(freqHz = 1046.50, durationMs = 130, startOffsetMs = 0, amplitude = 0.44, decayRate = 12.0),
            ),
        )
    }

    private val endChimePcm: ByteArray by lazy {
        synthesize(
            totalDurationMs = 250,
            tones = listOf(
                ToneSpec(freqHz = 783.99, durationMs = 100, startOffsetMs = 0, amplitude = 0.45, decayRate = 9.0),
                ToneSpec(freqHz = 523.25, durationMs = 165, startOffsetMs = 80, amplitude = 0.48, decayRate = 8.0),
            ),
        )
    }

    /** Shorter and softer than the call chimes, because Muse may be speaking at the same time. */
    internal val pictureShownPcm: ByteArray by lazy {
        synthesize(
            totalDurationMs = 190,
            tones = listOf(
                ToneSpec(freqHz = 659.25, durationMs = 80, startOffsetMs = 0, amplitude = 0.08, decayRate = 10.0),
                ToneSpec(freqHz = 1046.50, durationMs = 130, startOffsetMs = 60, amplitude = 0.09, decayRate = 11.0),
            ),
        )
    }

    internal val pictureHiddenPcm: ByteArray by lazy {
        synthesize(
            totalDurationMs = 190,
            tones = listOf(
                ToneSpec(freqHz = 1046.50, durationMs = 80, startOffsetMs = 0, amplitude = 0.07, decayRate = 11.0),
                ToneSpec(freqHz = 659.25, durationMs = 130, startOffsetMs = 60, amplitude = 0.085, decayRate = 10.0),
            ),
        )
    }

    /** Tells of a notification of the iPhone. As short and soft as [pictureShownPcm], but with other notes. */
    internal val iphoneNoticePcm: ByteArray by lazy {
        synthesize(
            totalDurationMs = 210,
            tones = listOf(
                ToneSpec(freqHz = 880.00, durationMs = 90, startOffsetMs = 0, amplitude = 0.08, decayRate = 10.0),
                ToneSpec(freqHz = 1174.66, durationMs = 140, startOffsetMs = 70, amplitude = 0.09, decayRate = 11.0),
            ),
        )
    }

    /** One short, soft tone, the quietest of all, because it marks something small. */
    internal val reactionPcm: ByteArray by lazy {
        synthesize(
            totalDurationMs = 120,
            tones = listOf(
                ToneSpec(freqHz = 1318.51, durationMs = 115, startOffsetMs = 0, amplitude = 0.06, decayRate = 18.0),
            ),
        )
    }

    /** The keys and the Enter key, at a third of the amplitude that would make Enter as loud as [pictureShownPcm]. */
    private val strokes: Pair<ByteArray, ByteArray> by lazy {
        val random = Random(7)
        val keys = DoubleArray(SAMPLE_RATE * TYPING_MS / 1000)
        for (startMs in listOf(0, 124, 220, 362, 459, 564)) {
            val pitch = 0.9 + 0.25 * random.nextDouble()
            val strength = 0.7 + 0.3 * random.nextDouble()
            addKey(keys, startMs, pitch, strength, random)
            // The key comes back up, softer and higher.
            addKey(keys, startMs + 62, pitch * 1.3, strength * 0.35, random)
        }
        val enter = DoubleArray(SAMPLE_RATE * ENTER_MS / 1000)
        addKey(enter, 0, 0.72, 1.25, random)
        addKey(enter, 95, 0.72 * 1.3, 1.25 * 0.35, random)
        toPcm(keys) { it * TYPING_GAIN } to toPcm(enter) { it * TYPING_GAIN }
    }

    /** A few unhurried keys. */
    internal val typingPcm get() = strokes.first
    /** The heavier key that ends the work. */
    internal val enterPcm get() = strokes.second

    /** Two clicks, like the shutter of a camera. */
    internal val shutterPcm: ByteArray by lazy {
        synthesize(
            totalDurationMs = 170,
            tones = listOf(
                ToneSpec(freqHz = 2637.02, durationMs = 45, startOffsetMs = 0, amplitude = 0.30, decayRate = 70.0),
                ToneSpec(freqHz = 1760.00, durationMs = 70, startOffsetMs = 85, amplitude = 0.34, decayRate = 55.0),
            ),
        )
    }

    internal val recordStartPcm: ByteArray by lazy {
        synthesize(
            totalDurationMs = 160,
            tones = listOf(ToneSpec(freqHz = 880.00, durationMs = 150, startOffsetMs = 0, amplitude = 0.22, decayRate = 9.0)),
        )
    }

    internal val recordEndPcm: ByteArray by lazy {
        synthesize(
            totalDurationMs = 250,
            tones = listOf(
                ToneSpec(freqHz = 880.00, durationMs = 90, startOffsetMs = 0, amplitude = 0.20, decayRate = 14.0),
                ToneSpec(freqHz = 880.00, durationMs = 110, startOffsetMs = 130, amplitude = 0.20, decayRate = 14.0),
            ),
        )
    }

    /** Three rising bell tones that ring out, unlike the shorter call chimes. */
    internal val noticeChimePcm: ByteArray by lazy {
        synthesize(
            totalDurationMs = 900,
            tones = listOf(
                ToneSpec(freqHz = 659.25, durationMs = 420, startOffsetMs = 0, amplitude = 0.40, decayRate = 6.0),
                ToneSpec(freqHz = 783.99, durationMs = 420, startOffsetMs = 160, amplitude = 0.40, decayRate = 6.0),
                ToneSpec(freqHz = 1046.50, durationMs = 580, startOffsetMs = 320, amplitude = 0.44, decayRate = 5.0),
            ),
        )
    }

    /**
     * Rings for a call of the iPhone, once in each cycle of the ringtone. Bell tones that go up and come back down to a
     * long last one, unlike the chimes that only rise or fall, and louder than them, to be heard across the room.
     */
    internal val ringtonePcm: ByteArray by lazy {
        synthesize(
            totalDurationMs = 1_200,
            tones = listOf(
                ToneSpec(freqHz = 783.99, durationMs = 420, startOffsetMs = 0, amplitude = 0.42, decayRate = 6.0),
                ToneSpec(freqHz = 987.77, durationMs = 420, startOffsetMs = 130, amplitude = 0.42, decayRate = 6.0),
                ToneSpec(freqHz = 1174.66, durationMs = 480, startOffsetMs = 260, amplitude = 0.44, decayRate = 5.5),
                ToneSpec(freqHz = 987.77, durationMs = 420, startOffsetMs = 420, amplitude = 0.40, decayRate = 6.0),
                ToneSpec(freqHz = 783.99, durationMs = 600, startOffsetMs = 600, amplitude = 0.48, decayRate = 4.0),
            ),
        )
    }

    /** A chord that swells note by note. All other sounds begin with a stroke, so it is not taken for one of them. */
    internal val startPcm: ByteArray by lazy {
        synthesize(
            totalDurationMs = 1_500,
            tones = listOf(392.00, 587.33, 739.99, 880.00).mapIndexed { i, tone ->
                ToneSpec(freqHz = tone, durationMs = 1_500 - i * 110, startOffsetMs = i * 110, amplitude = 0.30, decayRate = 2.6, attackMs = 170)
            },
        )
    }

    fun playNoticeChime() = playPcmAsync(noticeChimePcm)
    fun playWakeChime() = playPcmAsync(wakeChimePcm)
    fun playReadyChime() = playPcmAsync(readyChimePcm)
    fun playEndChime() = playPcmAsync(endChimePcm)
    fun playPictureShown() = playPcmAsync(pictureShownPcm)
    fun playPictureHidden() = playPcmAsync(pictureHiddenPcm)
    fun playReaction() = playPcmAsync(reactionPcm)
    /** Returns how many ms it takes. It has its own thread, so that no other sound waits for it. */
    fun playTyping(): Long {
        val turn = typingTurn.incrementAndGet()
        typingExecutor.execute { playPcm(typingPcm, CallVolume.VOICE_USAGE) { typingTurn.get() == turn } }
        return TYPING_MS.toLong()
    }
    /** Cuts the typing short. Returns in how many ms it ends, also if another sound comes first. */
    fun playEnter(): Long {
        typingTurn.incrementAndGet()
        return playPcmAsync(enterPcm)
    }
    /** Returns when it has ended, or as soon as it is no longer [wanted]. */
    internal fun playStart(begun: () -> Unit, wanted: () -> Boolean) = playPcm(startPcm, CallVolume.VOICE_USAGE, begun, wanted)
    /** Returns when it has ended. */
    internal fun playIphoneNotice(wanted: () -> Boolean) = playPcm(iphoneNoticePcm, CallVolume.VOICE_USAGE, wanted = wanted)
    /** The sound of [playWakeChime]. Returns when it has ended. */
    internal fun playSample(wanted: () -> Boolean) = playPcm(wakeChimePcm, CallVolume.VOICE_USAGE, wanted = wanted)
    /** One ring of [ringtonePcm]. Returns when it has ended, or as soon as it is no longer [wanted]. */
    internal fun playRingtone(wanted: () -> Boolean) = playPcm(ringtonePcm, CallVolume.VOICE_USAGE, wanted = wanted)
    fun playShutter() = playPcmAsync(shutterPcm)
    fun playRecordStart() = playPcmAsync(recordStartPcm)
    fun playRecordEnd() = playPcmAsync(recordEndPcm)

    /** Two harsh tones in turn, three times. Made for this app, so it is not the sound of television or phones. */
    private val alarmPcm: ByteArray by lazy {
        synthesize(
            totalDurationMs = 2_700,
            tones = (0 until 3).flatMap { round ->
                listOf(988.0, 1319.0, 988.0, 1319.0).mapIndexed { i, tone ->
                    ToneSpec(freqHz = tone, durationMs = 170, startOffsetMs = round * 900 + i * 170, amplitude = 0.90, decayRate = 1.0)
                }
            },
        )
    }

    /** Returns when it has ended. [DisasterSoundPlayer] prepares the volume. */
    internal fun playAlarm() = playPcm(alarmPcm, AudioAttributes.USAGE_ALARM)

    private fun synthesize(totalDurationMs: Int, tones: List<ToneSpec>): ByteArray {
        val totalSamples = (SAMPLE_RATE * totalDurationMs) / 1000
        val mix = DoubleArray(totalSamples)
        for (tone in tones) {
            val startIdx = (SAMPLE_RATE * tone.startOffsetMs) / 1000
            val lenSamples = (SAMPLE_RATE * tone.durationMs) / 1000
            val attackSamples = ((SAMPLE_RATE * tone.attackMs) / 1000).coerceAtLeast(1)
            val releaseSamples = ((SAMPLE_RATE * 18) / 1000).coerceAtLeast(1)
            for (i in 0 until lenSamples) {
                val outIdx = startIdx + i
                if (outIdx >= totalSamples) break
                val t = i.toDouble() / SAMPLE_RATE
                val attack = if (i < attackSamples) {
                    0.5 * (1.0 - cos(PI * i / attackSamples))
                } else {
                    1.0
                }
                val rem = lenSamples - 1 - i
                val release = if (rem < releaseSamples) {
                    0.5 * (1.0 - cos(PI * rem / releaseSamples))
                } else {
                    1.0
                }
                val env = attack * release * exp(-tone.decayRate * t)
                val wave = 0.82 * sin(2.0 * PI * tone.freqHz * t) +
                    0.18 * sin(2.0 * PI * (tone.freqHz * 2.0) * t)
                mix[outIdx] += tone.amplitude * env * wave
            }
        }
        return toPcm(mix) { it }
    }

    /** One stroke: a short hiss from the switch and a low knock from the case. */
    private fun addKey(mix: DoubleArray, startMs: Int, pitch: Double, strength: Double, random: Random) {
        val start = SAMPLE_RATE * startMs / 1000
        var last = 0.0
        for (i in 0 until SAMPLE_RATE * 45 / 1000) {
            if (start + i >= mix.size) return
            val t = i.toDouble() / SAMPLE_RATE
            val noise = random.nextDouble() * 2 - 1
            // The difference of two samples keeps the high part of the noise.
            val hiss = (noise - last) / 2 * exp(-t * 420)
            last = noise
            val ring = sin(2 * PI * 2600 * pitch * t) * exp(-t * 260) * 0.45
            val knock = sin(2 * PI * 330 * pitch * t) * exp(-t * 120) * 0.6
            mix[start + i] += strength * (hiss + ring + knock) * (1 - exp(-t * 6000))
        }
    }

    private fun toPcm(mix: DoubleArray, gain: (Double) -> Double): ByteArray {
        val bytes = ByteArray(mix.size * 2)
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        for (sample in mix) {
            val clamped = gain(sample).coerceIn(-0.95, 0.95)
            bb.putShort((clamped * 32767.0).roundToInt().toShort())
        }
        return bytes
    }

    /** When the sounds that wait on [executor] have all been played. */
    private var freeAtMs = 0L

    /** Returns in how many ms the sound ends. */
    @Synchronized
    private fun playPcmAsync(pcm: ByteArray): Long {
        val now = System.nanoTime() / 1_000_000
        val end = maxOf(now, freeAtMs) + durationMs(pcm)
        freeAtMs = end + TAIL_MS
        executor.execute { playPcm(pcm, CallVolume.VOICE_USAGE) }
        return end - now
    }

    /** In how many ms the sounds that wait on [executor] have all been played, such as the chime at the end of a call. */
    @Synchronized
    internal fun busyMs() = maxOf(0L, freeAtMs - System.nanoTime() / 1_000_000)

    private fun durationMs(pcm: ByteArray) = pcm.size / 2L * 1000L / SAMPLE_RATE

    private fun playPcm(pcm: ByteArray, usage: Int, begun: () -> Unit = {}, wanted: () -> Boolean = { true }) {
        if (!wanted()) return
        var track: AudioTrack? = null
        try {
            track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(usage)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(pcm.size)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
            track.write(pcm, 0, pcm.size)
            track.setVolume(if (usage == CallVolume.VOICE_USAGE) CallVolume.voiceGain else 1f)
            track.play()
            ScreenSound.play(track, pcm, SystemClock.elapsedRealtime() + ScreenSound.latencyMs)
            begun()
            val end = System.nanoTime() + (durationMs(pcm) + TAIL_MS) * 1_000_000
            while (wanted()) {
                val restMs = (end - System.nanoTime()) / 1_000_000
                if (restMs <= 0) break
                Thread.sleep(if (pcm === startPcm || pcm === typingPcm || pcm === ringtonePcm) minOf(restMs, 10L) else restMs)
            }
        } catch (_: Exception) {
        } finally {
            track?.let(ScreenSound::cut)
            try {
                track?.stop()
            } catch (_: Exception) {
            }
            try {
                track?.release()
            } catch (_: Exception) {
            }
        }
    }
}
