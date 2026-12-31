package jp.nuits.echomuse.service

import jp.nuits.muse.protocol.RealtimeVoiceCall
import jp.nuits.muse.protocol.VoicePcmSource
import jp.nuits.muse.wakeword.PreRollFrameBuffer
import kotlinx.coroutines.delay

internal class CallInput(
    private val buffer: PreRollFrameBuffer,
    /** What a call sends while [muted]: video calls need a steady stream of sound, voice calls get nothing. */
    private val silenceWhenMuted: Boolean = false,
    /**
     * While true, the call gets silence, and the sound waits. Afterwards the library catches up at 3 times the speed,
     * so Muse hears everything, but does not answer before that.
     */
    private val held: () -> Boolean = { false },
    /** While true, the sound is dropped as with [muted]: the user calls somebody, and what is said is not for Muse. */
    private val dropped: () -> Boolean = { false },
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val active: () -> Boolean,
) : VoicePcmSource {
    override val realtime = true
    // Both entry points rely on CallSilenceTimer. The independent wake guard can reject quiet speech.
    override val wakePreRollBytes: Int? get() = null
    /**
     * Drops the sound, while the device itself plays something that Muse must not hear.
     * The library treats the microphone in the same way during the replies of each kind of call.
     */
    @Volatile var muted = false
    /** How loud the last frame was that was dropped. */
    @Volatile var mutedRms = 0
        private set

    @Volatile private var coveredUntil = 0L

    /** The frames under the present cover, if speech in them is to be kept. */
    private var kept: MutableList<ByteArray>? = null
    /** Speech from under a cover, on its way to the call. */
    private val late = ArrayDeque<ByteArray>()
    /** Whether the last frames of the microphone were as loud as speech. */
    private val loud = ArrayDeque<Boolean>()
    @Volatile private var talkedAt: Long? = null
    val userTalks get() = talkedAt?.let { clock() - it < PAUSE_MS } == true

    /**
     * Puts silence in the place of the next [ms], while the device makes a short sound that Muse must not hear.
     * With [keepSpeech], the call gets the covered frames afterwards if the user is talking when the cover ends.
     */
    @Synchronized
    fun cover(ms: Long, keepSpeech: Boolean = false) {
        coveredUntil = clock() + ms
        kept = if (keepSpeech) mutableListOf() else null
    }

    @Synchronized
    private fun covered(frame: ByteArray): ByteArray {
        val now = clock()
        loud.addLast(RealtimeVoiceCall.pcmRms(frame) >= QuietMoment.SPEECH_RMS)
        if (loud.size > TALK_FRAMES) loud.removeFirst()
        val talks = loud.count { it } > TALK_FRAMES / 2
        if (now < coveredUntil) {
            // The sound itself must not count as speech here, so only frames outside of a cover set talkedAt.
            kept?.add(frame)
            return ByteArray(frame.size)
        }
        if (talks) talkedAt = now
        val before = kept ?: return frame
        kept = null
        // The last frames are from after the sound. If the call did not listen for a while, they are too old.
        if (!talks || now - coveredUntil > PAUSE_MS) return frame
        late.addAll(before)
        late.add(frame)
        return late.removeFirst()
    }

    @Synchronized
    private fun nextLate() = if (muted || dropped()) null.also { late.clear() } else late.removeFirstOrNull()

    @Synchronized
    private fun lateBytes() = late.sumOf { it.size }

    // The silence has to keep the normal speed.
    override fun backlogBytes() = if (held()) 0 else buffer.backlogBytes() + lateBytes()

    override suspend fun nextFrame(): ByteArray? {
        while (active()) {
            if (held()) return ByteArray(RealtimeVoiceCall.FRAME_BYTES)
            nextLate()?.let { return it }
            val frame = buffer.pollTriggeredFrame()
            if (frame != null) {
                if (!muted && !dropped()) return covered(frame)
                mutedRms = RealtimeVoiceCall.pcmRms(frame)
                if (silenceWhenMuted) return ByteArray(frame.size)
                continue
            }
            delay(10L)
        }
        return null
    }

    private companion object {
        /** 200 ms */
        const val TALK_FRAMES = 5
        const val PAUSE_MS = 1_000L
    }
}
