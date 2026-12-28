package jp.nuits.echomuse.service

import org.junit.Assert.*
import org.junit.Test

class ReadyCueTest {
    private val cue = ReadyCue(connectedMs = 500)

    @Test fun waitsAtLeastASecondAfterConnecting() {
        assertFalse(cue.due(500, 0))
        assertFalse(cue.due(1_499, 0))
        assertTrue(cue.due(1_500, 0))
    }

    @Test fun waitsForTheSoundRecordedWhileDialing() {
        assertFalse(cue.due(1_500, 48_000))
        assertTrue(cue.due(1_800, 1_920))
    }

    @Test fun doesNotWaitForever() {
        assertFalse(cue.due(3_499, 48_000))
        assertTrue(cue.due(3_500, 48_000))
    }
}
