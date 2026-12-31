package jp.nuits.echomuse.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class StartWatchTest {
    private val block = ShortArray(256) { 10_000 }

    @Test fun tellsWhenAndWhereTheSoundBroke() {
        val watch = StartWatch()
        watch.block(10, block, Played(0, 0, 0))
        watch.block(26, block, Played(0, 0, 0))
        watch.block(42, block, Played(16, 0, 0))
        watch.block(58, block, Played(32, 0, 0))
        watch.block(74, block, Played(32, 0, 0))
        watch.block(90, block, Played(32, 5, 0))
        watch.block(106, block, Played(48, 16, 1))
        watch.block(170, block, Played(64, 16, 1))
        watch.mic(180)
        watch.mic(200)
        assertEquals("start (ms): first sound at 10, speaker began by 42, lost 5 at 90, speaker stood 58-106, lost 11 at 106, break at 106, " +
            "no sound came 106-170, speaker stood 106-170, microphone from 180; 2048 samples by 170; it came with -10 dB", watch.report)
    }

    @Test fun saysNothingOfAGoodStartOrOfWhatComesLater() {
        val watch = StartWatch()
        for (n in 0..200) watch.block(n * 16L, block, Played(if (n < 4) 0 else (n - 3) * 16, if (n > 150) 100 else 0, 0))
        for (word in listOf("stood", "lost", "break", "no sound")) assertFalse(watch.report, word in watch.report)
    }
}
