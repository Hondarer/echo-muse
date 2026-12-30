package jp.nuits.echomuse.service

import jp.nuits.muse.protocol.RealtimeVoiceCall

/**
 * Notices from the levels of the microphone that the user talks, long before the text of it arrives.
 * It cannot tell a voice from other sounds. Short ones, such as a knock, are left out, and so is what has been there all along.
 */
internal class UserVoice {
    /** The levels of the last frames. */
    private val recent = ArrayDeque<Int>()
    /** What it is like while the user does not talk. */
    private val room = ArrayDeque<Int>()
    private var limit = QuietMoment.SPEECH_RMS
    private var sinceMs: Long? = null
    private var loudMs = 0L
    /** After a sound that brought no text, a pause must come first. */
    private var spent = false
    /** The last sound went on for so long that it is part of the room. */
    private var learning = false
    /** How many frames the call has brought, and up to which one they may still belong to the wake word. */
    private var frames = 0
    private var opening = 0
    /** How much sound of the call there was so far. */
    val soundMs @Synchronized get() = frames * RealtimeVoiceCall.FRAME_MS
    /** Whether the user was heard and the text of it is still to come. */
    val talks @Synchronized get() = sinceMs != null

    /**
     * Call when a call connects, before its first sound. The wake word can be recognized before it is over, and the chime
     * follows it. The sound from then on is sent first, however long the connection took, so the frames tell the time.
     */
    @Synchronized
    fun opens() {
        frames = 0
        opening = OPENING_FRAMES
        recent.clear()
    }

    /** Call for each frame while Muse listens. With [music] nearby, the room must be known first. Returns true when the user begins to talk. */
    @Synchronized
    fun hear(rms: Int, nowMs: Long, music: Boolean = false): Boolean {
        if (++frames <= opening) return false
        val talks = talks
        if (!talks) {
            // Frames without any sound come from a closed microphone.
            // What brought no text may still have been the user.
            if (rms > 0 && (!spent || learning)) room.addLast(rms)
            if (room.size > ROOM_FRAMES) room.removeFirst()
            if (room.size >= KNOWN_FRAMES) learning = false
            limit = if (room.size < KNOWN_FRAMES) QuietMoment.SPEECH_RMS
                else maxOf(QuietMoment.SPEECH_RMS, ABOVE_ROOM * room.sorted()[room.size / 5])
        }
        recent.addLast(rms)
        if (recent.size > FRAMES) recent.removeFirst()
        val count = loudFrames()
        if (talks) {
            if (rms >= limit) loudMs = nowMs
            return false
        }
        if (recent.size == FRAMES && count <= PAUSE_FRAMES) spent = false
        if (count < LOUD_FRAMES || spent || learning || music && room.size < KNOWN_FRAMES) return false
        sinceMs = nowMs
        loudMs = nowMs
        return true
    }

    /** Call while Muse does not listen. */
    @Synchronized
    fun pause() = recent.clear()

    /** The text is there. The user may go on talking. */
    @Synchronized
    fun understood() {
        sinceMs = null
        recent.clear()
    }

    /** No text is to come for what was heard. */
    @Synchronized
    fun giveUp() {
        if (sinceMs == null) return
        spent = loudFrames() > PAUSE_FRAMES
        understood()
    }

    private fun loudFrames() = recent.count { it >= limit }

    /** Whether the text should have arrived by now. It takes longer while Muse already [works] on an answer. */
    @Synchronized
    fun overdue(nowMs: Long, works: Boolean): Boolean {
        val since = sinceMs ?: return false
        if (nowMs - since >= LONGEST_MS) {
            learning = true
            room.clear()
            return true
        }
        return nowMs - loudMs >= if (works) WORK_TEXT_MS else TEXT_MS
    }

    companion object {
        /** 280 of 400 ms. The sounds of the device itself are shorter. */
        private const val LOUD_FRAMES = 7
        private const val FRAMES = 10
        private const val PAUSE_FRAMES = 2
        /** 1 s and 5 s */
        private const val KNOWN_FRAMES = (1_000 / RealtimeVoiceCall.FRAME_MS).toInt()
        private const val ROOM_FRAMES = 5 * KNOWN_FRAMES
        private const val ABOVE_ROOM = 2
        /** 1 s, after the 340 ms that the call leaves out itself. The end of a wake word is shorter. */
        private const val OPENING_FRAMES = KNOWN_FRAMES
        const val TEXT_MS = 4_000L
        const val WORK_TEXT_MS = 8_000L
        const val LONGEST_MS = 30_000L
    }
}
