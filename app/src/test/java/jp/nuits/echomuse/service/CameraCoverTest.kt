package jp.nuits.echomuse.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraCoverTest {
    @Test fun readsTheStateOfTheWindowManager() {
        assertEquals(true, CameraCover.parse("  mSafeMode=false\n  mCameraLensCoverState=CAMERA_LENS_COVERED\n"))
        assertEquals(false, CameraCover.parse("  mCameraLensCoverState=CAMERA_LENS_UNCOVERED\n"))
        assertNull(CameraCover.parse("  mCameraLensCoverState=CAMERA_LENS_COVER_ABSENT\n"))
        assertNull(CameraCover.parse("Permission Denial: can't dump WindowManager"))
    }

    @Test fun aDisabledSwitchTellsNothing() {
        assertTrue(CameraCover.enabled("\n"))
        assertTrue(CameraCover.enabled("1,5-8\n"))
        assertFalse(CameraCover.enabled("9\n"))
        assertFalse(CameraCover.enabled("1,5-12\n"))
        assertFalse(CameraCover.enabled("?"))
    }
}
