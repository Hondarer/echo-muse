package jp.nuits.echomuse.service

import org.junit.Assert.assertEquals
import org.junit.Test

class WorkSoundsTest {
    private var now = 10_000L
    private val heard = mutableListOf<String>()
    private val sounds = WorkSounds({ now }, { heard += "start" }, { heard += "enter"; 150L })

    private fun show(phase: CallPhase, afterMs: Long = 0, queued: Boolean = false, silent: Boolean = false) {
        now += afterMs
        repeat(2) { sounds.show(phase, queued, silent) }
    }

    @Test fun workEndsWithTheEnterKeyAsSoonAsTheReplyIsQueued() {
        show(CallPhase.LISTENING)
        show(CallPhase.THINKING)
        assertEquals(listOf("start"), heard)
        show(CallPhase.THINKING, 2_000, queued = true)
        show(CallPhase.SPEAKING, 300)
        assertEquals(listOf("start", "enter"), heard)
        show(CallPhase.THINKING, 5_000)
        assertEquals(listOf("start", "enter", "start"), heard)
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
        assertEquals(listOf("start", "start", "start", "start", "enter"), heard)
    }

    @Test fun aShortPauseBelongsToTheWorkButWorkWithoutAReplyEndsSilently() {
        show(CallPhase.THINKING)
        show(CallPhase.LISTENING, 1_500)
        show(CallPhase.THINKING, 500)
        show(CallPhase.LISTENING, 500)
        show(CallPhase.SPEAKING, 1_000)
        assertEquals(listOf("start", "enter"), heard)
        show(CallPhase.THINKING, 1_000)
        show(CallPhase.LISTENING, 5_000)
        show(CallPhase.LISTENING, WorkSounds.REPLY_WAIT_MS)
        show(CallPhase.SPEAKING)
        assertEquals(listOf("start", "enter", "start"), heard)
    }

    @Test fun aPictureWaitsHalfASecondAfterTheEnterKey() {
        fun holds(phase: CallPhase, afterMs: Long = 0): Boolean {
            now += afterMs
            return sounds.holdsPicture(phase)
        }
        assertEquals("no work", false, holds(CallPhase.SPEAKING))
        show(CallPhase.THINKING)
        assertEquals(false, holds(CallPhase.THINKING))
        assertEquals("the key is about to sound", true, holds(CallPhase.SPEAKING))
        show(CallPhase.SPEAKING)
        assertEquals(true, holds(CallPhase.SPEAKING, 150 + WorkSounds.PAUSE_MS - 1))
        assertEquals(false, holds(CallPhase.SPEAKING, 1))
        show(CallPhase.THINKING, silent = true)
        assertEquals("the key does not sound", false, holds(CallPhase.SPEAKING))
        show(CallPhase.SPEAKING)
        assertEquals(false, holds(CallPhase.SPEAKING))
    }

    @Test fun workThatBeginsSilentlyStaysSilent() {
        show(CallPhase.THINKING, silent = true)
        show(CallPhase.THINKING, 1_000)
        show(CallPhase.SPEAKING, 5_000)
        assertEquals(emptyList<String>(), heard)
    }
}
