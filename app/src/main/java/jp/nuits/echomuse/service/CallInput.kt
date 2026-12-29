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

    /** Puts silence in the place of the next [ms], while the device makes a short sound that Muse must not hear. */
    fun cover(ms: Long) {
        coveredUntil = clock() + ms
    }

    // The silence has to keep the normal speed.
    override fun backlogBytes() = if (held()) 0 else buffer.backlogBytes()

    override suspend fun nextFrame(): ByteArray? {
        while (active()) {
            if (held()) return ByteArray(RealtimeVoiceCall.FRAME_BYTES)
            val frame = buffer.pollTriggeredFrame()
            if (frame != null) {
                if (!muted) return if (clock() < coveredUntil) ByteArray(frame.size) else frame
                mutedRms = RealtimeVoiceCall.pcmRms(frame)
                if (silenceWhenMuted) return ByteArray(frame.size)
                continue
            }
            delay(10L)
        }
        return null
    }
}
