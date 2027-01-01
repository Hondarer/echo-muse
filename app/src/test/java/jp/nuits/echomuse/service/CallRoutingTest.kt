package jp.nuits.echomuse.service

import android.content.Intent
import jp.nuits.muse.wakeword.PreRollFrameBuffer
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.*
import org.junit.Test

class CallRoutingTest {
    @Test fun threadIsScopedToOneAdminCallAndAnInvalidExtraCannotDialTheMainChat() {
        fun intent(hasThread: Boolean, value: String?) = object : Intent() {
            override fun hasExtra(name: String?) = name == "thread_id" && hasThread
            override fun getStringExtra(name: String?) = value.takeIf { name == "thread_id" }
        }
        val starts = mutableListOf<String?>()
        fun dial(thread: String?) = starts.add(thread)

        assertTrue(AdminCommandReceiver.startCall(intent(true, "side-A"), ::dial))
        assertFalse(AdminCommandReceiver.startCall(intent(true, null), ::dial))
        assertFalse(AdminCommandReceiver.startCall(intent(true, "  "), ::dial))
        assertTrue(AdminCommandReceiver.startCall(intent(false, null), ::dial))
        assertTrue(AdminCommandReceiver.startCall(intent(true, "side-B"), ::dial))
        assertEquals(listOf("side-A", null, "side-B"), starts)
    }

    @Test fun callsUseOnlyTheSharedSilenceTimerAndKeepTheCaptureBacklog() = runBlocking {
        val buffer = PreRollFrameBuffer()
        buffer.pushFrame(byteArrayOf(4, 5), 0)
        buffer.startCapture(includePreRoll = false)
        val wake = CallInput(buffer) { true }
        assertTrue(wake.realtime)
        assertNull(wake.wakePreRollBytes)
        assertEquals(0, wake.backlogBytes())
        val pcm = byteArrayOf(1, 2)
        buffer.pushFrame(pcm, 1)
        assertEquals(pcm.size, wake.backlogBytes())
        assertArrayEquals(pcm, wake.nextFrame())
        assertEquals(0, wake.backlogBytes())
        wake.muted = true
        buffer.pushFrame(pcm, 2)
        assertNull(withTimeoutOrNull(50) { wake.nextFrame() })
        val video = CallInput(buffer, silenceWhenMuted = true) { true }
        video.muted = true
        buffer.pushFrame(pcm, 2)
        assertArrayEquals(ByteArray(2), video.nextFrame())
        wake.muted = false
        buffer.pushFrame(byteArrayOf(3, 4), 3)
        assertArrayEquals(byteArrayOf(3, 4), wake.nextFrame())
        var clip = true
        val filming = CallInput(buffer, held = { clip }) { true }
        buffer.pushFrame(pcm, 4)
        buffer.pushFrame(byteArrayOf(5, 6), 5)
        assertArrayEquals(ByteArray(1_920), filming.nextFrame())
        assertEquals(0, filming.backlogBytes())
        // Afterwards nothing is missing, and the backlog makes the library catch up.
        clip = false
        assertEquals(4, filming.backlogBytes())
        assertArrayEquals(pcm, filming.nextFrame())
        assertArrayEquals(byteArrayOf(5, 6), filming.nextFrame())
        assertNull(CallInput(buffer) { false }.nextFrame())
    }

    @Test fun whatIsSaidWhileThePhoneIsDialedNeverReachesMuse() = runBlocking {
        val buffer = PreRollFrameBuffer().apply { startCapture(includePreRoll = false) }
        var dialing = true
        val input = CallInput(buffer, dropped = { dialing }) { true }
        buffer.pushFrame(byteArrayOf(1, 2), 1)
        assertNull(withTimeoutOrNull(50) { input.nextFrame() })
        dialing = false
        buffer.pushFrame(byteArrayOf(3, 4), 2)
        assertArrayEquals(byteArrayOf(3, 4), input.nextFrame())
    }

    @Test fun commandDiagnosticsExcludeArbitraryNamesAndValues() {
        assertNull(CallDiagnostics.message("private.name", "received"))
        assertEquals("echo_muse.chat.create other", CallDiagnostics.message("echo_muse.chat.create", "private detail"))
        assertEquals("echo_muse.chat.switch invalid_params", CallDiagnostics.message("echo_muse.chat.switch", "invalid_params"))
        assertEquals("echo_muse.audio.set_volume started", CallDiagnostics.message("echo_muse.audio.set_volume", "started"))
    }

    @Test fun cleanupIsBoundToBothOwnerAndVmAndPreservesTheOriginalThreadBody() {
        val runtime = EchoMuseRuntime
        val body = """{"call_id":"example","thread_id":"side-A"}""".encodeToByteArray()
        runtime.attachStoreForTest(null, initialState = EchoMuseUiState(pairedOwnerKey = "owner"))
        try {
            runtime.enqueuePendingEndCall("owner", "one", "example", body, autoFlush = false)
            assertTrue(runtime.pendingEndCallsFor("owner", "two").isEmpty())
            assertTrue(runtime.pendingEndCallsFor("other", "one").isEmpty())
            assertArrayEquals(body, runtime.pendingEndCallsFor("owner", "one").single().bodyBytes)
            assertFalse(runtime.state.value.wakeListeningActive)
            assertTrue(runtime.state.value.errorMessage.isNotBlank())
            runtime.setWakeWordEnabled(true)
            assertTrue(runtime.state.value.errorMessage.isEmpty())
            runtime.enqueuePendingEndCall("new-owner", "one", "new", byteArrayOf(), autoFlush = false)
            assertTrue(runtime.pendingEndCallsFor("owner", "one").isEmpty())
        } finally {
            runtime.attachStoreForTest(null, initialState = EchoMuseUiState())
        }
    }
}
