package jp.nuits.echomuse.service

import jp.nuits.muse.protocol.CommandFailure
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class NightModeTest {
    private val state get() = EchoMuseRuntime.state.value

    @After fun turnOff() = EchoMuseRuntime.setNightDim(false)

    @Test fun setsWhatWasAskedForUnlikeTheButton() {
        repeat(2) {
            EchoMuseRuntime.setNightDim(true)
            assertTrue(state.nightDimEnabled)
        }
        EchoMuseRuntime.toggleNightDim()
        assertFalse(state.nightDimEnabled)
    }

    @Test fun keepsTheAutomaticSetting() {
        val automatic = state.autoNightDim
        EchoMuseRuntime.setNightDim(true)
        assertEquals(automatic, state.autoNightDim)
    }

    @Test fun tellsHowItIsNow() {
        val off = NightMode.describe(EchoMuseUiState())
        for (key in listOf("enabled", "automatic", "in_call")) assertFalse(key, off.getBoolean(key))
        assertTrue(NightMode.describe(EchoMuseUiState(nightDimEnabled = true)).getBoolean("enabled"))
        assertTrue(NightMode.describe(EchoMuseUiState(autoNightDim = true)).getBoolean("automatic"))
        assertTrue(NightMode.describe(EchoMuseUiState(callPhase = CallPhase.LISTENING)).getBoolean("in_call"))
    }

    @Test fun doesNothingForAnotherOwner() {
        var ran = false
        val failure = assertThrows(CommandFailure::class.java) {
            NightMode.run(NightMode.SET, allowed = { throw CommandFailure("unpaired", "unpaired") }) { JSONObject().also { ran = true } }
        }
        assertEquals("unpaired", failure.code)
        assertFalse(ran)
    }

    @Test fun theRecordsNameTheCommands() {
        for (name in listOf(NightMode.STATUS, NightMode.SET)) assertEquals("$name ok", CallDiagnostics.message(name, "ok"))
    }
}
