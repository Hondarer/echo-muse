// Based on https://github.com/muserooms/android (MIT License), see THIRD_PARTY_NOTICES.md.
package jp.nuits.echomuse.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class CallVoiceTest {
    private val events = CopyOnWriteArrayList<String>()

    private inner class Pipe : CallPipe {
        val caller = LinkedBlockingQueue<ShortArray>()
        val sent = CopyOnWriteArrayList<ShortArray>()
        override fun read() = caller.poll(5, TimeUnit.SECONDS)?.takeIf { it.isNotEmpty() }
        override fun write(samples: ShortArray) { sent += samples }
        override fun close() { events += "pipe closed"; caller += ShortArray(0) }
    }

    private inner class Speaker : CallSpeaker {
        val played = LinkedBlockingQueue<ShortArray>()
        override fun play(samples: ShortArray) { played += samples }
        override fun close() { events += "speaker closed" }
    }

    private inner class Mic : CallMic {
        val room = LinkedBlockingQueue<ShortArray>()
        override fun read() = room.poll(5, TimeUnit.SECONDS)?.takeIf { it.isNotEmpty() }
        override fun close() { events += "mic closed" }
    }

    private val pipe = Pipe()
    private val mic = Mic()
    private val speaker = Speaker()
    private val block = ShortArray(320)

    private fun voice(openMic: () -> CallMic = { events += "mic"; mic }) =
        CallVoice({ events += "pipe"; pipe }, { events += "speaker"; speaker }, openMic, { events += "lost" })

    private fun soon(what: String, check: () -> Boolean) {
        val end = System.nanoTime() + 5_000_000_000
        while (!check()) { assertTrue(what, System.nanoTime() < end); Thread.sleep(5) }
    }

    @Test
    fun bothWaysCarryTheCall() {
        val voice = voice()
        voice.start()
        assertEquals(listOf("pipe", "speaker"), events.take(2))
        pipe.caller += block
        soon("the caller is heard") { speaker.played.isNotEmpty() }
        mic.room += block
        soon("the room is sent") { pipe.sent.size == 1 }
        voice.stop()
        mic.room += block // Heard as the call ended: goes nowhere.
        soon("everything closes") { "mic closed" in events && "speaker closed" in events }
        assertEquals(1, pipe.sent.size)
        assertFalse("lost" in events)
    }

    @Test
    fun aMutedRoomIsNotSent() {
        val voice = voice()
        voice.start()
        voice.muted = true
        mic.room += block
        mic.room += block
        soon("the microphone is read") { mic.room.isEmpty() }
        voice.stop()
        mic.room += block
        soon("the microphone closes") { "mic closed" in events }
        assertTrue(pipe.sent.isEmpty())
    }

    @Test
    fun withoutAMicrophoneTheCallGoesBack() {
        val voice = voice { throw IOException("busy") }
        voice.start()
        soon("the loss is told") { "lost" in events }
        assertFalse(voice.running)
        soon("everything closes") { "pipe closed" in events && "speaker closed" in events }
    }
}
