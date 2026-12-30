package jp.nuits.echomuse.service

import jp.nuits.echomuse.phone.PhoneCall
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StartSoundTest {
    private val ready = EchoMuseUiState(hasSdkToken = true, isPaired = true, hasMicPermission = true, wakeListeningActive = true)
    private val state = MutableStateFlow(ready)
    private var now = 1_000_000L
    private var last: Long? = null
    private var lux: Float? = 100f
    private var otherSound = false
    private var wanted: () -> Boolean = { false }
    private var played = 0

    private suspend fun start() = sound().run()

    private fun sound() = StartSound(state, { now }, { last }, { last = it }, { lux }) {
        if (!otherSound) {
            wanted = it
            played++
        }
        !otherSound
    }

    private fun startNow() = runBlocking { start() }

    @Test fun soundsOnceTheDeviceListens() = runBlocking {
        state.value = ready.copy(wakeListeningActive = false)
        val run = launch { start() }
        delay(100)
        assertEquals(0, played)
        state.update { it.copy(wakeListeningActive = true) }
        run.join()
        assertEquals(1, played)
    }

    @Test fun soundsAlsoWhileTheMicrophoneIsOff() {
        state.value = ready.copy(wakeListeningActive = false, hardwareMicMuted = true)
        assertEquals("played", startNow())
    }

    @Test fun staysSilentAtNight() {
        state.value = ready.copy(nightDimEnabled = true)
        assertEquals("night_mode", startNow())
    }

    @Test fun aDarkRoomCountsBeforeAutomaticNightModeBegins() {
        lux = 2f
        assertEquals("played", startNow())
        last = null
        state.value = ready.copy(autoNightDim = true)
        assertEquals("night_mode", startNow())
    }

    @Test fun givesWayToACallAndToOtherSounds() {
        state.value = ready.copy(callPhase = CallPhase.CONNECTING)
        assertEquals("busy", startNow())
        state.value = ready.copy(phone = PhoneCall(PhoneCall.Stage.RINGING))
        assertEquals("busy", startNow())
        state.value = ready
        otherSound = true
        assertEquals("busy", startNow())
        // It did not sound, so the next start may.
        otherSound = false
        assertEquals("played", startNow())
        assertTrue(wanted())
        state.value = ready.copy(callPhase = CallPhase.CONNECTING)
        assertFalse(wanted())
    }

    @Test fun theScreenWaitsForTheSound() = runBlocking {
        state.value = ready.copy(wakeListeningActive = false)
        val hold = async { sound().holdScreen() }
        delay(100)
        assertTrue(hold.isActive)
        state.update { it.copy(starting = false) }
        assertEquals("shown", hold.await())
    }

    /** The screen then fades in when [StartSound.run] ends. */
    @Test fun theScreenWaitsForTheDeviceAlsoWithoutASound() = runBlocking {
        state.value = ready.copy(nightDimEnabled = true, wakeListeningActive = false)
        val hold = async { sound().holdScreen() }
        val run = async { start() }
        delay(100)
        assertTrue(hold.isActive && run.isActive)
        state.update { it.copy(wakeListeningActive = true) }
        assertEquals("night_mode", run.await())
        assertTrue(hold.isActive)
        hold.cancel()
        assertEquals(0, played)
    }

    @Test fun theScreenDoesNotWaitDuringTheSetup() = runBlocking {
        state.value = ready.copy(isPaired = false)
        assertEquals("setup", sound().holdScreen())
        state.value = ready.copy(hasMicPermission = false)
        assertEquals("setup", sound().holdScreen())
    }

    @Test fun aCallThatComesInShowsTheScreen() = runBlocking {
        state.value = ready.copy(wakeListeningActive = false)
        val hold = async { sound().holdScreen() }
        delay(100)
        state.update { it.copy(phone = PhoneCall(PhoneCall.Stage.RINGING)) }
        assertEquals("busy", hold.await())
    }

    @Test fun theScreenNeverStaysBlack() = runBlocking {
        state.value = ready.copy(wakeListeningActive = false)
        assertEquals("timeout", sound().holdScreen(limitMs = 50))
    }

    @Test fun repeatedStartsSoundOnce() {
        assertEquals("played", startNow())
        now += StartSound.REPEAT_MS - 1
        assertEquals("repeated", startNow())
        now++
        assertEquals("played", startNow())
        // The clock was wrong before.
        now -= 500_000
        assertEquals("played", startNow())
        assertEquals(3, played)
    }
}
