package jp.nuits.echomuse.service

import org.junit.Assert.assertEquals
import org.junit.Test

class WorkSoundsTest {
    private var now = 10_000L
    private val heard = mutableListOf<String>()
    private val sounds = WorkSounds({ now }, { heard += "start" }, { heard += "enter" }, { heard += "end" })

    private fun show(phase: CallPhase, afterMs: Long = 0, queued: Boolean = false, silent: Boolean = false) {
        now += afterMs
        repeat(2) { sounds.show(phase, queued, silent) }
    }

    @Test fun longWorkEndsWithASoundAsSoonAsTheReplyIsQueued() {
        show(CallPhase.LISTENING)
        show(CallPhase.THINKING)
        assertEquals(listOf("start"), heard)
        show(CallPhase.THINKING, 2_000, queued = true)
        show(CallPhase.SPEAKING, 300)
        assertEquals(listOf("start", "end"), heard)
        show(CallPhase.THINKING, 5_000)
        assertEquals(listOf("start", "end", "start"), heard)
    }

    @Test fun shortWorkEndsWithTheEnterKey() {
        show(CallPhase.THINKING)
        show(CallPhase.SPEAKING, 1_999)
        assertEquals(listOf("start", "enter"), heard)
    }

    @Test fun typingRepeatsOnlyWhileTheWorkGoesOnAndTheUserIsQuiet() {
        fun tick(afterMs: Long, silent: Boolean = false, talks: Boolean = false): Int {
            now += afterMs
            sounds.tick(silent, talks)
            return heard.size
        }
        assertEquals(0, tick(9_000))
        show(CallPhase.THINKING)
        assertEquals(1, tick(WorkSounds.REPEAT_MS - 1))
        assertEquals(1, tick(1, talks = true))
        assertEquals(1, tick(1, silent = true))
        assertEquals(2, tick(250))
        assertEquals(2, tick(250))
        assertEquals(3, tick(WorkSounds.REPEAT_MS))
        show(CallPhase.LISTENING)
        assertEquals(3, tick(2_000))
        show(CallPhase.THINKING)
        assertEquals(4, tick(2_000))
        show(CallPhase.SPEAKING)
        assertEquals(5, tick(9_000))
        assertEquals(listOf("start", "start", "start", "start", "end"), heard)
    }

    @Test fun aShortPauseBelongsToTheWorkButWorkWithoutAReplyEndsSilently() {
        show(CallPhase.THINKING)
        show(CallPhase.LISTENING, 1_500)
        show(CallPhase.THINKING, 500)
        show(CallPhase.LISTENING, 500)
        show(CallPhase.SPEAKING, 1_000)
        assertEquals(listOf("start", "end"), heard)
        show(CallPhase.THINKING, 1_000)
        show(CallPhase.LISTENING, 5_000)
        show(CallPhase.LISTENING, WorkSounds.REPLY_WAIT_MS)
        show(CallPhase.SPEAKING)
        assertEquals(listOf("start", "end", "start"), heard)
    }

    @Test fun workThatBeginsSilentlyStaysSilent() {
        show(CallPhase.THINKING, silent = true)
        show(CallPhase.THINKING, 1_000)
        show(CallPhase.SPEAKING, 5_000)
        assertEquals(emptyList<String>(), heard)
    }
}
