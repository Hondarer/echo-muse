package jp.nuits.echomuse.service

import android.content.ContextWrapper
import jp.nuits.echomuse.phone.PhoneCall
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class NoticeAnnouncerTest {
    private val ready = EchoMuseUiState(isPaired = true)
    private val state = MutableStateFlow(ready)
    private val unread = UnreadNotices(state)
    private val log = mutableListOf<String>()
    private var quiet = true
    private var inCall = false
    private var callStarts = true
    private val notes = mutableListOf<String>()
    private var shownDuringChime: List<String>? = null
    private lateinit var announcer: NoticeAnnouncer

    /** On the standby screen. */
    private fun shown() = state.value.standbyNotices.map { it.id }

    /** Announces the notices and returns what happened. A call lasts for a moment. */
    private fun announce(vararg ids: String, duringCall: () -> Unit = {}, duringChime: () -> Unit = {}): List<String> = runBlocking {
        val announcer = NoticeAnnouncer(
            { ContextWrapper(null) }, state, { inCall }, wakeScreen = {}, roomQuiet = { quiet },
            call = {
                if (!callStarts) return@NoticeAnnouncer false
                log += "call"
                duringCall()
                inCall = true
                state.update { it.copy(callPhase = CallPhase.LISTENING) }
                launch {
                    delay(100)
                    inCall = false
                    // The call itself makes a noise.
                    quiet = false
                    state.update { it.copy(callPhase = CallPhase.IDLE) }
                }
                true
            },
            show = unread::show,
            note = { notes += it },
            chime = {
                log += "chime"
                shownDuringChime = shown()
                duringChime()
            },
        )
        this@NoticeAnnouncerTest.announcer = announcer
        ids.forEach {
            val notice = MuseNotice(it, it, LocalDateTime.of(2026, 12, 28, 13, 10))
            unread.put(notice, held = announcer.leadsToCall())
            announcer.announce(notice)
        }
        val run = launch { announcer.run() }
        delay(if (log.isEmpty()) 2_500 else 500)
        run.cancel()
        log
    }

    @Test fun aNoticeInAQuietRoomStartsACall() = assertEquals(listOf("chime", "call"), announce("a"))

    @Test fun aNoticeInANoisyRoomOnlyHasItsChime() {
        quiet = false
        assertEquals(listOf("chime"), announce("a"))
    }

    @Test fun theRoomIsJudgedBeforeTheChime() = assertEquals(listOf("chime", "call"), announce("a") { quiet = false })

    @Test fun aNoticeThatIsClosedDuringTheChimeStartsNoCall() =
        assertEquals(listOf("chime"), announce("a") { unread.remove(listOf("a")) })

    @Test fun aNoticeThatWaitedWhenTheCallBeganHasNoFurtherChime() =
        assertEquals(listOf("chime", "call"), announce("a", "b"))

    @Test fun aNoticeThatArrivesDuringTheCallHasItsChimeAfterIt() = assertEquals(
        listOf("chime", "call", "chime"),
        announce("a", duringCall = {
            val late = MuseNotice("b", "b", LocalDateTime.of(2026, 12, 28, 13, 10))
            unread.put(late)
            announcer.announce(late)
        }),
    )

    @Test fun aNoticeIsShownOnlyAfterTheCallAndIfStillUnread() {
        var duringCall: List<String>? = null
        announce("a", "b", duringCall = {
            duringCall = shown()
            unread.remove(listOf("a"))
        })
        assertEquals(emptyList<String>(), shownDuringChime)
        assertEquals(emptyList<String>(), duringCall)
        assertEquals(listOf("b"), shown())
    }

    @Test fun aNoticeWithoutACallIsShownAtOnce() {
        quiet = false
        announce("a")
        assertEquals(listOf("a"), shownDuringChime)
        assertEquals(listOf("a"), shown())
        assertEquals(listOf("no room_not_quiet_for_30_seconds"), notes)
    }

    @Test fun aNoticeIsShownIfTheCallCannotStart() {
        callStarts = false
        announce("a", "b")
        assertEquals(listOf("yes", "no call_not_started"), notes.take(2))
        assertEquals(listOf("a", "b"), shown())
    }

    @Test fun aNoticeIsShownIfTheDeviceMayNoLongerCall() {
        announce("a") { state.update { it.copy(autoCalls = false) } }
        assertEquals(emptyList<String>(), shownDuringChime)
        assertEquals(listOf("a"), shown())
    }

    @Test fun aCallOfTheIPhoneStopsTheChimeAndKeepsTheDeviceFromCalling() =
        assertEquals(listOf("chime"), announce("a") { state.update { it.copy(phone = PhoneCall(PhoneCall.Stage.RINGING)) } })

    @Test fun aNoticeWaitsForTheEndOfACallOfTheIPhone() {
        state.update { it.copy(phone = PhoneCall(PhoneCall.Stage.ACTIVE)) }
        assertFalse(state.value.mayCallForNotice())
        assertEquals(emptyList<String>(), announce("a"))
    }

    @Test fun nightModeIsSilent() {
        state.update { it.copy(nightDimEnabled = true) }
        assertEquals(emptyList<String>(), announce("a"))
    }

    @Test fun musicAndTheSettingKeepTheDeviceFromCalling() {
        assertTrue(ready.mayCallForNotice())
        assertFalse(ready.copy(autoCalls = false).mayCallForNotice())
        assertFalse(ready.copy(music = NowPlaying("a", "b", playing = true)).mayCallForNotice())
        assertTrue(ready.copy(music = NowPlaying("a", "b", playing = false)).mayCallForNotice())
        assertFalse(ready.copy(wakeTuning = true).mayCallForNotice())
    }

    @Test fun aYieldingSoundGivesWayToAChime() = runBlocking {
        var wanted = { false }
        var duringChime: Boolean? = null
        announce { duringChime = wanted() }
        var before = false
        val sound = launch {
            announcer.yielding {
                wanted = it
                before = it()
                delay(100)
            }
        }
        delay(20)
        announcer.chime()
        sound.join()
        assertTrue(before)
        assertEquals(false, duringChime)
        inCall = true
        assertFalse(announcer.yielding { })
    }

    @Test fun aNoticeOfTheIphoneOnlySoundsWhereItCanBeSeenAndNotAtNight() = runBlocking {
        announce()
        val seen = ready.copy(standbyInFront = true)
        suspend fun sounds(st: EchoMuseUiState): Boolean {
            state.value = st
            var played = false
            assertEquals(announcer.iphone { played = it() }, played)
            return played
        }
        assertTrue(sounds(seen))
        assertFalse(sounds(ready))
        assertFalse(sounds(seen.copy(nightDimEnabled = true)))
        assertFalse(sounds(seen.copy(wakeTuning = true)))
        assertFalse(sounds(seen.copy(callPhase = CallPhase.LISTENING)))
        inCall = true
        assertFalse(sounds(seen))
    }
}
