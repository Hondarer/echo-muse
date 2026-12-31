package jp.nuits.echomuse.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SoftStartTest {
    @Test fun isSilentThenRisesWithoutAStepAndThenChangesNothing() {
        val soft = SoftStart()
        // 16 ms at a time, as callaudio brings it.
        val sound = List(50) { ShortArray(256) { 10_000 }.also(soft::pass) }.flatMap { it.toList() }
        val quiet = SoftStart.QUIET_MS * 16
        assertTrue(sound.take(quiet).all { it.toInt() == 0 })
        assertTrue(sound[quiet + 16] > 0)
        assertTrue(sound.zipWithNext().all { (a, b) -> b - a in 0..10 })
        assertEquals(setOf(10_000), sound.drop(quiet + SoftStart.RISE_MS * 16).map { it.toInt() }.toSet())
    }
}
