package jp.nuits.echomuse.service

import jp.nuits.echomuse.phone.PhoneNotice
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class NoticeVoiceTest {
    @get:Rule val folder = TemporaryFolder()
    private var now = 1_000_000L
    private val sound = byteArrayOf(1, 2, 3)
    private fun cache() = NoticeVoiceCache({ File(folder.root, "voice") }, { now })

    private class Vm(var voice: String? = "a", val broken: Boolean = false) : NoticeVoice.Server {
        val files = mutableMapOf<String, ByteArray>()
        val texts = mutableListOf<String>()
        override suspend fun read(path: String) = when {
            path.endsWith("status.json") -> voice?.let { """{"alive":1,"voice":"$it"}""".toByteArray() } ?: throw IOException()
            else -> files[path]
        }
        override suspend fun write(path: String, bytes: ByteArray) {
            texts += bytes.decodeToString()
            val out = path.replace("/in/", "/out/").removeSuffix(".txt")
            files[out + if (broken) ".err" else ".mp3"] = byteArrayOf(9)
        }
    }

    @Test fun theSameTextIsMadeOnce() = runBlocking {
        val vm = Vm()
        val voices = NoticeVoice(cache(), { vm })
        assertArrayEquals(byteArrayOf(9), voices.load("荷物が届きました。"))
        assertArrayEquals(byteArrayOf(9), voices.load("荷物が届きました。"))
        // Also after a restart of the app, and without a connection.
        assertArrayEquals(byteArrayOf(9), NoticeVoice(cache(), { null }).load("荷物が届きました。"))
        assertEquals(listOf("荷物が届きました。"), vm.texts)
    }

    @Test fun anotherVoiceRemovesWhatIsKept() = runBlocking {
        val vm = Vm()
        val cache = cache()
        val voices = NoticeVoice(cache, { vm })
        voices.load("a")
        vm.voice = null
        voices.load("a")
        assertEquals(1, vm.texts.size)
        vm.voice = "b"
        voices.load("b")
        assertEquals("b", cache.voice)
        assertNull(cache.get(NoticeVoice.key("a", "a")))
        assertEquals(1, File(folder.root, "voice").listFiles()!!.count { it.name.endsWith(".mp3") })
    }

    @Test fun nothingIsKeptOfAFailure() = runBlocking {
        val events = mutableListOf<String>()
        val voices = NoticeVoice(cache(), { Vm(broken = true) }, events::add)
        assertNull(voices.load("a"))
        assertEquals(listOf("requested", "rejected"), events)
        events.clear()
        assertNull(NoticeVoice(NoticeVoiceCache({ File(folder.root, "new") }), { null }, events::add).load("a"))
        assertEquals(listOf("unavailable"), events)
    }

    @Test fun whatIsUsedAgainStaysBeyondTheLimit() {
        val cache = cache()
        repeat(NoticeVoiceCache.MAX) { now++; cache.put("k$it", sound) }
        now++
        assertNotNull(cache.get("k0"))
        repeat(5) { now++; cache.put("n$it", sound) }
        assertNotNull(cache.get("k0"))
        for (gone in 1..5) assertNull(cache.get("k$gone"))
        assertNotNull(cache.get("k6"))
        assertEquals(NoticeVoiceCache.MAX, File(folder.root, "voice").listFiles()!!.count { it.name.endsWith(".mp3") })
    }

    @Test fun aNewOneHasItsChanceEvenIfAllAreUsedAgain() {
        val cache = cache()
        repeat(NoticeVoiceCache.MAX) { now++; cache.put("k$it", sound); cache.get("k$it") }
        now++
        cache.put("new", sound)
        assertNotNull(cache.get("new"))
        assertNull(cache.get("k0"))
    }

    @Test fun aMonthWithoutUseRemovesIt() {
        val cache = cache()
        cache.put("old", sound)
        cache.put("used", sound)
        now += NoticeVoiceCache.KEEP_MS
        assertNotNull(cache.get("used"))
        now++
        assertNull(cache.get("old"))
        assertNotNull(cache.get("used"))
        assertFalse(File(folder.root, "voice/old.mp3").exists())
    }

    @Test fun filesWithoutARecordAreRemoved() {
        cache().put("a", sound)
        File(folder.root, "voice/index.json").writeText("{")
        assertNull(cache().get("a"))
        assertFalse(File(folder.root, "voice/a.mp3").exists())
    }

    @Test fun wordsAreForTheEar() {
        fun words(app: String, title: String, message: String) = NoticeVoice.words(PhoneNotice(1, app, title, message), "リンク", "以下省略。")
        assertEquals("LINE。山田花子。6 時ごろに着きます。", words("LINE", "山田花子", "6 時ごろに着きます。"))
        assertEquals("LINE。山田花子。見て! リンク ね。", words("LINE", "山田花子😀", "見て! https://example.com/a?b=c ね👍🏽❤️"))
        assertEquals("山田花子。", words("", "山田花子", ""))
        val long = words("メール", "件名", "あ".repeat(101))
        assertTrue(long.endsWith("あ…以下省略。"))
        assertEquals(NoticeVoice.MAX_MESSAGE, long.count { it == 'あ' })
        assertFalse(words("メール", "件名", "あ".repeat(100)).contains("省略"))
    }
}
