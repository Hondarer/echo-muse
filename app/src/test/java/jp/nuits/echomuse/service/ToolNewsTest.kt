package jp.nuits.echomuse.service

import jp.nuits.muse.protocol.Command
import jp.nuits.muse.protocol.JsonType
import jp.nuits.muse.protocol.Parameter
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class ToolNewsTest {
    @get:Rule val folder = TemporaryFolder()
    private val sent = mutableListOf<Pair<String?, ToolNews.Changes>>()
    private var idle = true
    private var online = true
    private var chats = listOf<String?>(null, "side")
    private fun news() = ToolNews({ File(folder.root, ToolNews.FILE) }, { idle }, { chats }, settleMs = 1) { chat, changes ->
        if (!online) throw IOException()
        sent.add(chat to changes)
    }
    private val none = ToolNews.Changes(emptyList(), emptyList(), emptyList())

    @Test fun tellsEachChatOnceAboutWhatChanged() = runBlocking {
        news().tell("me", mapOf("a" to "1", "b" to "1", "c" to "1"))
        assertEquals(listOf(null to none, "side" to none), sent)
        sent.clear()
        news().tell("me", mapOf("a" to "1", "b" to "1", "c" to "1"))
        assertTrue(sent.isEmpty())
        val now = mapOf("a" to "1", "b" to "2", "d" to "1")
        news().tell("me", now)
        val changes = ToolNews.Changes(listOf("d"), listOf("b"), listOf("c"))
        assertEquals(listOf(null to changes, "side" to changes), sent)
        assertEquals("\nNew: d\nChanged: b\nGone: c", changes.lines("New", "Changed", "Gone"))
        assertEquals("", none.lines("New", "Changed", "Gone"))
    }

    @Test fun theMainChatIsToldOnceWhenItIsSelected() = runBlocking {
        chats = listOf(null, null)
        news().tell("me", mapOf("a" to "1"))
        assertEquals(1, sent.size)
    }

    @Test fun triesAgainAtTheNextConnection() = runBlocking {
        online = false
        news().tell("me", mapOf("a" to "1"))
        assertTrue(sent.isEmpty())
        online = true
        news().tell("me", mapOf("a" to "1"))
        assertEquals(2, sent.size)
    }

    @Test fun waitsForTheEndOfACall() = runBlocking {
        idle = false
        val job = launch { news().tell("me", mapOf("a" to "1")) }
        delay(50)
        assertTrue(sent.isEmpty())
        idle = true
        job.join()
        assertEquals(2, sent.size)
    }

    @Test fun anotherPairingStartsAnew() = runBlocking {
        news().tell("me", mapOf("a" to "1"))
        sent.clear()
        news().tell("you", mapOf("a" to "1"))
        assertEquals(2, sent.size)
    }

    @Test fun asksToReadAGuideAgainOnlyIfItCanBeOld() {
        fun changes(added: String? = null, changed: String? = null) = ToolNews.Changes(listOfNotNull(added), listOfNotNull(changed), emptyList())
        assertTrue(changes(changed = "guide").outdates("guide"))
        assertTrue(none.outdates("guide"))
        assertFalse(changes(added = "guide").outdates("guide"))
        assertFalse(changes(changed = "other").outdates("guide"))
    }

    @Test fun noticesNewWordsAndParameters() {
        fun of(description: String = "Read.", parameter: String = "Length.", guide: String = "Guide", text: String = "Text") = ToolNews.of(
            listOf(Command("echo_muse.test", description, optional = mapOf("seconds" to Parameter(JsonType.INTEGER, parameter))) { JSONObject() }), guide, mapOf("echo_muse.test" to text),
        )
        assertEquals(of(), of())
        assertEquals(setOf("echo_muse.test", "device.guide"), of().keys)
        assertNotEquals(of()["echo_muse.test"], of(description = "Write.")["echo_muse.test"])
        assertNotEquals(of()["echo_muse.test"], of(parameter = "Width.")["echo_muse.test"])
        assertNotEquals(of()["echo_muse.test"], of(text = "Other")["echo_muse.test"])
        assertNotEquals(of()["device.guide"], of(guide = "Other")["device.guide"])
    }
}
