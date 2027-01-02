package jp.nuits.echomuse.service

import jp.nuits.muse.protocol.Command
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/**
 * Tells Muse in its chats that the commands of the device have changed, usually after an update of the app.
 * The device registers them again at each connection, but in a chat Muse goes on with the list it read there before.
 */
internal class ToolNews(
    private val file: () -> File?,
    /** Whether the device may write to the chats now. */
    private val idle: () -> Boolean,
    /** The chats to tell, with null for the main chat. */
    private val chats: () -> List<String?>,
    private val settleMs: Long = SETTLE_MS,
    /** Writes to the chat without waiting for the answer. Throws if Muse has not received it. */
    private val send: suspend (String?, Changes) -> Unit,
) {
    /** Names of commands. All are empty if the device does not know what the chat had before. */
    data class Changes(val added: List<String>, val changed: List<String>, val removed: List<String>) {
        /** Whether the chat may still have the old answer of the guide [name]. A new guide was never read there. */
        fun outdates(name: String) = name in changed || (added.isEmpty() && changed.isEmpty() && removed.isEmpty())

        /** Lines for the message, with [label] for each of the three lists. */
        fun lines(added: String, changed: String, removed: String): String =
            listOf(added to this.added, changed to this.changed, removed to this.removed)
                .filter { it.second.isNotEmpty() }
                .joinToString("") { (label, names) -> "\n$label: ${names.joinToString(", ")}" }
    }

    private val mutex = Mutex()

    /** [tools] is what the device has registered, see [of]. Safe to call at each connection. */
    suspend fun tell(owner: String, tools: Map<String, String>) = mutex.withLock {
        // An update can restart the app more than once, and the user may want to talk first.
        delay(settleMs)
        for (chat in chats().distinct()) {
            while (!idle()) delay(settleMs)
            val known = load(owner)
            val before = known[key(chat)]
            if (before == tools) continue
            val event = try {
                send(chat, compare(before, tools))
                save(owner, known + (key(chat) to tools))
                "requested"
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The next connection tries again.
                "not_sent"
            }
            CallDiagnostics.record(OPERATION, event)
        }
    }

    private fun key(chat: String?) = chat ?: "main"

    private fun load(owner: String): Map<String, Map<String, String>> = try {
        val saved = JSONObject(file()?.readText() ?: "{}")
        val chats = saved.optJSONObject("chats")?.takeIf { saved.optString("owner") == owner } ?: JSONObject()
        chats.keys().asSequence().associateWith { chat ->
            chats.getJSONObject(chat).let { tools -> tools.keys().asSequence().associateWith(tools::getString) }
        }
    } catch (_: Exception) {
        emptyMap()
    }

    private fun save(owner: String, chats: Map<String, Map<String, String>>) {
        val target = file() ?: throw IOException("no folder")
        val part = File(target.path + ".part")
        part.writeText(JSONObject().put("owner", owner).put("chats", JSONObject(chats)).toString())
        Files.move(part.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }

    companion object {
        const val OPERATION = "tools.news"
        const val FILE = "tool-news.json"
        const val SETTLE_MS = 60_000L

        fun compare(before: Map<String, String>?, now: Map<String, String>): Changes =
            if (before == null) Changes(emptyList(), emptyList(), emptyList())
            else Changes(
                added = (now.keys - before.keys).sorted(),
                changed = now.keys.filter { it in before && before[it] != now[it] }.sorted(),
                removed = (before.keys - now.keys).sorted(),
            )

        /**
         * The name of each command with a short hash of what Muse reads about it.
         * [texts] has the commands that answer with a fixed text, which Muse reads once per chat.
         */
        fun of(commands: List<Command>, guide: String, texts: Map<String, String> = emptyMap()): Map<String, String> =
            commands.associate { it.name to hash(described(it) + texts[it.name]?.let { text -> "\n$text" }.orEmpty()) } + ("device.guide" to hash(guide))

        /** The library keeps these to itself. ToolNewsTest notices if a new version of it names them differently. */
        private fun described(command: Command): String = listOf("description", "required", "optional").joinToString("\n") { name ->
            Command::class.java.getDeclaredField(name).apply { isAccessible = true }.get(command).toString()
        }

        private fun hash(text: String) = MessageDigest.getInstance("SHA-256").digest(text.encodeToByteArray())
            .take(6).joinToString("") { "%02x".format(it) }
    }
}
