package jp.nuits.echomuse.service

import jp.nuits.muse.protocol.CommandFailure
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneSpeakerTest {
    private var state = EchoMuseUiState(phoneReach = true, phoneMusic = false)
    private var asked = emptyList<Boolean>()

    private fun set(on: Any, paired: Boolean = true, works: Boolean = true) = runBlocking {
        PhoneSpeaker.run(PhoneSpeaker.SET, allowed = { if (!paired) throw CommandFailure("unpaired", "unpaired") }) {
            PhoneSpeaker.change(PhoneSpeaker.wanted(JSONObject().put("connected", on)), { state }) {
                asked = asked + it
                if (works) state = state.copy(phoneMusic = it)
            }
        }
    }

    private fun failure(block: () -> Unit) = assertThrows(CommandFailure::class.java) { block() }.code

    @Test fun connectsAndEndsTheMusicAlone() {
        for (on in listOf(true, false)) {
            val result = set(on)
            assertEquals(on, result.getBoolean("speaker_connected"))
            assertTrue(result.getBoolean("phone_connected"))
        }
        assertEquals(listOf(true, false), asked)
    }

    @Test fun tellsWhenNothingChanged() = assertEquals("speaker_unchanged", failure { set(true, works = false) })

    @Test fun asksNothingWithoutAPhone() {
        state = EchoMuseUiState(phoneReach = true)
        assertEquals("phone_not_connected", failure { set(true) })
        state = EchoMuseUiState()
        assertEquals("not_set_up", failure { set(true) })
        assertFalse(PhoneSpeaker.describe(state).getBoolean("available"))
        assertTrue(asked.isEmpty())
    }

    @Test fun refusesOthersAndOtherValues() {
        assertEquals("unpaired", failure { set(true, paired = false) })
        assertEquals("invalid_params", failure { set("yes") })
        assertTrue(asked.isEmpty())
    }

    @Test fun theRecordsNameTheCommands() {
        for (name in listOf(PhoneSpeaker.STATUS, PhoneSpeaker.SET)) assertEquals("$name ok", CallDiagnostics.message(name, "ok"))
    }
}
