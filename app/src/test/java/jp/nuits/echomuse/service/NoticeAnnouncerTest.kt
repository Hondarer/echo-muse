package jp.nuits.echomuse.service

import android.content.ContextWrapper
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
    private lateinit var announcer: NoticeAnnouncer

    /** Announces the notices and returns what happened. A call lasts for a moment. */
    private fun announce(vararg ids: String, duringCall: () -> Unit = {}, duringChime: () -> Unit = {}): List<String> = runBlocking {
        val announcer = NoticeAnnouncer(
            { ContextWrapper(null) }, state, { inCall }, wakeScreen = {}, roomQuiet = { quiet },
            call = {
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
            chime = {
                log += "chime"
                duringChime()
            },
        )
        this@NoticeAnnouncerTest.announcer = announcer
        ids.forEach {
            val notice = MuseNotice(it, it, LocalDateTime.of(2026, 12, 28, 13, 10))
            unread.put(notice)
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

    @Test fun nightModeIsSilent() {
        state.update { it.copy(nightDimEnabled = true) }
        assertEquals(emptyList<String>(), announce("a"))
    }

    @Test fun musicAndTheSettingKeepTheDeviceFromCalling() {
        assertTrue(ready.mayCallForNotice())
        assertFalse(ready.copy(noticeCalls = false).mayCallForNotice())
        assertFalse(ready.copy(music = NowPlaying("a", "b", playing = true)).mayCallForNotice())
        assertTrue(ready.copy(music = NowPlaying("a", "b", playing = false)).mayCallForNotice())
        assertFalse(ready.copy(wakeTuning = true).mayCallForNotice())
    }
}
