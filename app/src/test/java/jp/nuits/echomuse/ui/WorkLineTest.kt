package jp.nuits.echomuse.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WorkLineTest {
    @Test fun onlyTheFixedTextIsTranslated() {
        assertEquals("応答しています", workLine("Responding", "応答しています"))
        assertEquals("Creating illustration", workLine("Creating illustration", "応答しています"))
        assertNull(workLine("", "応答しています"))
    }
}
