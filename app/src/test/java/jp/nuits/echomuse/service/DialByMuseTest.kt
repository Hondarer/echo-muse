package jp.nuits.echomuse.service

import jp.nuits.echomuse.phone.Dial
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The card for calling somebody in a call with Muse. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class DialByMuseTest {
    private fun field(name: String) = EchoMuseRuntime::class.java.getDeclaredField(name).apply { isAccessible = true }
    @Suppress("UNCHECKED_CAST")
    private val state = field("_state").get(EchoMuseRuntime) as MutableStateFlow<EchoMuseUiState>
    private val before = state.value
    private val one = Dial.To("見本 太郎", "0900000000", byMuse = true)

    private fun begin(dial: Dial?) {
        field("activeCallGen").setLong(EchoMuseRuntime, 7)
        state.value = before.copy(callPhase = CallPhase.SPEAKING, dial = dial)
    }

    private fun open(dial: Dial, call: Long) = EchoMuseRuntime::class.java.getDeclaredMethod("openDial", Dial::class.java, Long::class.java)
        .apply { isAccessible = true }.invoke(EchoMuseRuntime, dial, call)

    @After fun restore() {
        field("activeCallGen").setLong(EchoMuseRuntime, 0)
        field("dialingUntil").setLong(EchoMuseRuntime, 0)
        state.value = before
    }

    @Test fun neverTakesThePlaceOfACardThatIsOpen() {
        begin(null)
        assertEquals("another call", CallPreparer.Problem.NO_CALL, open(one, 6))
        assertNull(open(one, 7))
        assertEquals(CallPreparer.Problem.CARD_OPEN, open(Dial.To("見本 次郎", "0900000001", byMuse = true), 7))
        assertSame(one, state.value.dial)
    }

    @Test fun leadsBackToTheSummaryOfTheIphone() {
        begin(null)
        val context = field("appContext")
        val old = context.get(EchoMuseRuntime)
        context.set(EchoMuseRuntime, org.robolectric.RuntimeEnvironment.getApplication())
        try {
            assertNull(open(one, 7))
        } finally {
            context.set(EchoMuseRuntime, old)
        }
        assertSame(one, state.value.dial)
        assertEquals(CallPreparer.Problem.CARD_OPEN, open(Dial.Keypad, 7))
        assertTrue("${state.value.callPicture}", state.value.callPicture is jp.nuits.echomuse.ui.IphonePicture)
        EchoMuseRuntime.closeDial()
        assertTrue(state.value.callPicture is jp.nuits.echomuse.ui.IphonePicture)
    }

    @Test fun staysLikeOtherCardsWhenTheCallEndsByTheButtonOrByItself() {
        for (reason in listOf("user_hangup", "idle_timeout")) {
            begin(one)
            EchoMuseRuntime.hangupCall(reason)
            assertSame(reason, one, state.value.dial)
        }
    }

    @Test fun closesAfterTheFarewellUnlessTheUserIsCallingOrOpenedItAlone() {
        begin(one)
        EchoMuseRuntime.hangupCall("farewell")
        assertNull(state.value.dial)
        begin(Dial.Keypad)
        EchoMuseRuntime.hangupCall("farewell")
        assertSame(Dial.Keypad, state.value.dial)
        begin(one)
        EchoMuseRuntime::class.java.getDeclaredMethod("dialBegins").apply { isAccessible = true }.invoke(EchoMuseRuntime)
        EchoMuseRuntime.hangupCall("farewell")
        assertSame(one, state.value.dial)
    }
}
