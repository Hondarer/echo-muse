package jp.nuits.echomuse.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SoftStartTest {
    private val block = 256 // 16 ms, as callaudio brings it

    /** What is heard of a steady sound of 10000, with the microphone ready after [readyMs]. */
    private fun heard(readyMs: Int, soft: SoftStart = SoftStart()): List<Int> = (0 until 100).flatMap { n ->
        ShortArray(block) { 10_000 }.also { soft.pass(it, n * 16 >= readyMs) }.map { it.toInt() }
    }

    private fun silentMs(sound: List<Int>) = sound.indexOfFirst { it != 0 } / 16

    @Test fun staysSilentForTheBrokenStart() {
        assertTrue(silentMs(heard(0)) in SoftStart.LEAST_MS..SoftStart.LEAST_MS + 16)
    }

    @Test fun waitsForTheMicrophoneButNotForever() {
        assertTrue(silentMs(heard(600)) in 600..620)
        assertTrue(silentMs(heard(100_000)) in SoftStart.MOST_MS..SoftStart.MOST_MS + 16)
    }

    @Test fun risesWithoutAStepAndThenChangesNothing() {
        val sound = heard(0)
        assertTrue(sound.zipWithNext().all { (a, b) -> b - a in 0..10 })
        assertTrue(sound.drop((SoftStart.LEAST_MS + 16 + SoftStart.RISE_MS + 1) * 16).all { it == 10_000 })
    }

    @Test fun reportsTheLevelsOfTheFirstSecond() {
        val soft = SoftStart()
        heard(0, soft)
        assertEquals("silent for the first 400 ms; it came with ${List(10) { -10 }.joinToString(" ")} dB", soft.report)
    }
}
