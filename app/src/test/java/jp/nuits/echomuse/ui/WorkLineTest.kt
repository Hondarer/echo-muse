package jp.nuits.echomuse.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WorkLineTest {
    @Test fun theNameIsAddedOnlyWhereTheTextNeedsIt() {
        assertEquals("もふこは応答中です", workLine("は応答中です", "もふこ"))
        assertEquals("Mofuko is responding", workLine("is responding", "Mofuko"))
        assertEquals("🔍 探しています", workLine("🔍 探しています", "もふこ"))
        assertNull(workLine("", "もふこ"))
    }
}
