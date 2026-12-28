package jp.nuits.echomuse.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PictureSlidesTest {
    private var now = 0L
    private val slides = PictureSlides { now }
    private val pictures = List(3) { MusePicturesTest.Picture() }

    private fun start(reply: ReplyProgress = ReplyProgress()) {
        slides.start(pictures[0], reply)
        slides.arrange(pictures)
    }

    /** Lets a reply of [lengthMs] play and returns when each picture appeared, in seconds of the reply. */
    private fun play(lengthMs: Long, known: Boolean, number: Int = 1, afterMs: Long = 0): List<Pair<Int, Long>> = buildList {
        for (at in 0..lengthMs + afterMs step 200) {
            val spoken = minOf(at, lengthMs)
            slides.next(ReplyProgress(number, at <= lengthMs, spoken, if (known) lengthMs - spoken else null))
                ?.let { add(pictures.indexOf(it) to at / 1000) }
            now += 200
        }
    }

    @Test fun picturesShareTheReplyEqually() {
        start()
        now += 10_000
        assertEquals(listOf(1 to 8L, 2 to 16L), play(24_000, known = true))
    }

    @Test fun withoutAKnownLengthEachPictureHasAUsualTime() {
        start()
        assertEquals(listOf(1 to 8L, 2 to 16L), play(30_000, known = false))
    }

    @Test fun picturesLeftAfterAShortReplyFollow() {
        start()
        assertEquals(listOf(1 to 3L, 2 to 7L), play(4_000, known = true, afterMs = 10_000))
        now += 60_000
        assertNull("the last one stays", slides.next(ReplyProgress(1, false, 4_000, 0)))
    }

    @Test fun aPictureThatArrivesDuringTheReplySharesTheRest() {
        start(ReplyProgress(1, true, 12_000, 12_000))
        now += 4_000
        assertNull(slides.next(ReplyProgress(1, true, 15_900, 8_100)))
        assertSame(pictures[1], slides.next(ReplyProgress(1, true, 16_000, 8_000)))
    }

    @Test fun picturesThatComeInBeforeTheShownOneAreCaughtUpWith() {
        for ((spokenMs, expected) in listOf(2_000L to 0, 10_000L to 1, 20_000L to null)) {
            slides.start(pictures[2], ReplyProgress(1, true, 0))
            slides.arrange(pictures)
            assertSame(pictures[2], slides.current)
            assertSame(expected?.let(pictures::get), slides.next(ReplyProgress(1, true, spokenMs)))
        }
        slides.start(pictures[2], ReplyProgress(1, true, 0))
        slides.arrange(pictures)
        assertSame("Muse is silent", pictures[0], slides.next(ReplyProgress(1, false, 20_000)))
    }

    @Test fun workHoldsThePictureAndTheReplyAfterItStartsOver() {
        start(ReplyProgress(1, true, 1_000, 3_000))
        now += 3_000
        assertSame(pictures[1], slides.next(ReplyProgress(1, true, 4_000, 0)))
        now += 30_000
        assertNull(slides.next(ReplyProgress(1, false, 4_000, 0, working = true)))
        assertSame(pictures[0], slides.next(ReplyProgress(2, true, 0, 30_000)))
        assertNull(slides.next(ReplyProgress(2, true, 200, 29_800)))
    }

    @Test fun theClockCountsPausesButNotTheSilenceBetweenReplies() {
        val clock = ReplyClock()
        assertEquals(ReplyProgress(), clock.progress(0, 0, false))
        for (at in listOf(1_000L, 2_000L, 4_000L)) clock.sound(at)
        assertEquals(ReplyProgress(1, true, 3_000, 500), clock.progress(4_100, 500, true))
        assertEquals(ReplyProgress(1, false, 3_000, null, working = true), clock.progress(6_000, null, true))
        clock.ending(6_500)
        assertEquals(0L, clock.progress(6_500, null, false).leftMs)
        clock.sound(9_000)
        assertEquals(ReplyProgress(2, true, 0, null), clock.progress(9_000, null, false))
    }

    @Test fun aPictureAppearsWithTheNextWordsAfterItArrived() {
        val cue = PictureCue()
        cue.sample(CallPhase.THINKING, 1_000)
        assertFalse(cue.due(500, 1_000))
        cue.sample(CallPhase.SPEAKING, 2_000)
        assertTrue(cue.due(500, 2_000))
        assertFalse("Muse still says that it looks for the picture", cue.due(2_000, 3_000))
        assertTrue("Muse goes on speaking", cue.due(2_000, 6_000))
        cue.sample(CallPhase.THINKING, 3_500)
        assertFalse(cue.due(2_000, 3_500))
        cue.sample(CallPhase.SPEAKING, 4_500)
        assertTrue(cue.due(2_000, 4_500))
    }

    @Test fun aPictureAppearsEvenIfMuseStaysSilent() {
        val cue = PictureCue()
        cue.sample(CallPhase.LISTENING, 1_000)
        cue.sample(CallPhase.LISTENING, 8_000)
        assertFalse(cue.due(5_000, 8_000))
        assertTrue(cue.due(5_000, 9_000))
        cue.sample(CallPhase.THINKING, 10_000)
        assertFalse(cue.due(5_000, 34_000))
        assertTrue(cue.due(5_000, 35_000))
    }
}
