package jp.nuits.echomuse.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToInt

class RoomSensorsTest {
    private val standby = EchoMuseUiState(hasMicPermission = true)
    private val heard = RoomNoise().apply { for (ms in 80L..40_000L step 80) hear(if (ms in 30_000L..30_800L) 300 else 30, 80, ms) }.read(40_000L)

    @Test fun tellsLightAndSound() {
        val result = RoomSensors.describe(12.34f, heard, standby)
        assertEquals(28, result.getJSONObject("light").getInt("level"))
        assertTrue("レベル" in result.getJSONObject("light").getString("unit"))
        val sound = result.getJSONObject("sound")
        assertTrue(sound.getBoolean("available") && sound.getBoolean("quiet"))
        assertEquals(listOf(30, 30, 300, 1), listOf("seconds", "median", "max", "noises").map(sound::getInt))
        assertEquals(0.8, sound.getDouble("loud_seconds"), 0.0)
    }

    @Test fun tellsWhyAValueIsMissing() {
        fun reason(st: EchoMuseUiState, sound: RoomNoise.Reading? = null) =
            RoomSensors.describe(null, sound, st).getJSONObject("sound").also { assertFalse(it.getBoolean("available")) }.getString("reason")
        assertEquals("not_heard_yet", reason(standby))
        assertEquals("microphone_muted", reason(standby.copy(hardwareMicMuted = true)))
        assertEquals("no_microphone_permission", reason(EchoMuseUiState()))
        assertEquals("in_call", reason(standby.copy(callPhase = CallPhase.LISTENING), heard))
        assertEquals("no_answer", RoomSensors.describe(null, heard, standby).getJSONObject("light").getString("reason"))
    }

    @Test fun tellsWhetherTheMicrophoneIsOff() {
        fun microphone(st: EchoMuseUiState) = RoomSensors.describe(null, null, st).getJSONObject("microphone")
        assertFalse(microphone(standby).getBoolean("off"))
        assertTrue(microphone(standby.copy(hardwareMicMuted = true)).getBoolean("off"))
        assertFalse(microphone(EchoMuseUiState()).has("off"))
    }

    @Test fun tellsWhetherTheCameraIsCovered() {
        val covers = listOf(true, false, null).map { RoomSensors.describe(null, null, standby, it).getJSONObject("camera").getString("cover") }
        assertEquals(listOf("closed", "open", "unknown"), covers)
    }

    @Test fun zeroLightIsAValue() {
        val light = RoomSensors.describe(0f, heard, standby).getJSONObject("light")
        assertTrue(light.getBoolean("available"))
        assertEquals(0, light.getInt("level"))
    }

    @Test fun levelsGoFromZeroToAHundred() {
        val levels = listOf(0.0, 1.0, 43.0, 500.0, 10_000.0, 60_000.0).map { RoomSensors.level(it).roundToInt() }
        assertEquals(listOf(0, 8, 41, 67, 100, 100), levels)
    }
}
