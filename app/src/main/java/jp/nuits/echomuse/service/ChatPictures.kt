package jp.nuits.echomuse.service

import android.graphics.drawable.Drawable
import jp.nuits.muse.protocol.CallSilenceTimer
import jp.nuits.muse.protocol.CommandFailure
import jp.nuits.muse.protocol.LinkSession
import jp.nuits.muse.protocol.subscribeChat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject

/**
 * Shows the images Muse posts in the chat of the current call, and keeps the call open while the chat
 * reports that Muse is still working. The SDK does not document these events, so unknown shapes are ignored.
 */
internal class ChatPictures(
    private val threadId: String?,
    private val session: () -> LinkSession?,
    private val silenceTimer: CallSilenceTimer,
    private val quiet: () -> Boolean,
    private val isNew: (String) -> Boolean,
    private val show: (Drawable) -> Boolean,
) {
    private val work = ChatWork()
    @Volatile private var fetching: Job? = null

    /** Runs until cancelled. Never fails, so a chat problem cannot end the call. */
    suspend fun run() = coroutineScope {
        launch { holdCall() }
        while (true) {
            val link = session()
            if (link != null) try {
                link.subscribeChat(threadId, onOpen = { CallDiagnostics.record("chat.events", "started") }) { event ->
                    if (!ofThisChat(event)) return@subscribeChat
                    work.feed(event)
                    notice(event)?.let { path ->
                        fetching?.cancel()
                        fetching = launch { fetch(link, path) }
                    }
                }
            } catch (e: TimeoutCancellationException) {
                CallDiagnostics.record("chat.events", "timeout")
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                CallDiagnostics.record("chat.events", "failed")
            }
            // Without a subscription there is no notice of the end of the work.
            work.reset()
            delay(RETRY_MS)
        }
    }

    private suspend fun holdCall() {
        var held = false
        while (true) {
            delay(ChatWork.TICK_MS)
            // A quiet call is the only one that can end by silence.
            if (!quiet()) continue
            if (!work.hold(fetching?.isActive == true)) continue
            silenceTimer.speech()
            if (!held) CallDiagnostics.record("chat.work", "started")
            held = true
            if (work.exhausted) CallDiagnostics.record("chat.work", "limit")
        }
    }

    private fun ofThisChat(event: JSONObject): Boolean {
        val chat = event.optJSONObject("payload")?.text("session_id") ?: event.text("session_id")
        return threadId == null || chat == null || chat == threadId
    }

    private fun notice(event: JSONObject): String? {
        val found = ChatPicture.find(event)
        if (found == null) {
            if (event.opt("event") == ChatPicture.PRESENTATION) {
                CallDiagnostics.record(OPERATION, "unread " + ChatPicture.knownKeys(event).joinToString(","))
            }
            return null
        }
        if (!isNew(found.key)) return null
        CallDiagnostics.record(OPERATION, "received")
        return found.path
    }

    private suspend fun fetch(link: LinkSession, path: String) {
        val result = try {
            val raw = MusePictures.rawPath(path) ?: throw CommandFailure("bad_params", "Invalid image path")
            val picture = withTimeout(FETCH_MS) {
                MusePictures.fetch(link, raw) { status -> CallDiagnostics.record(OPERATION, "http_$status") }
            }
            if (show(picture)) "ok" else "call_ended"
        } catch (_: TimeoutCancellationException) {
            "timeout"
        } catch (e: CancellationException) {
            throw e
        } catch (e: CommandFailure) {
            e.code
        } catch (_: Exception) {
            "failed"
        }
        CallDiagnostics.record(OPERATION, result)
    }

    private companion object {
        const val OPERATION = "chat.picture"
        const val RETRY_MS = 3_000L
        const val FETCH_MS = 55_000L
    }
}

private fun JSONObject.text(key: String) = (opt(key) as? String)?.takeIf { it.isNotEmpty() }

/** An image in a chat event. [key] identifies the message and the file. */
internal data class ChatPicture(val key: String, val path: String) {
    companion object {
        const val PRESENTATION = "delta.presentation"
        private const val SANDBOX = "sandbox:"
        private const val MAX_DEPTH = 8
        private val imageFile = Regex(""".+\.(png|jpe?g|webp|gif)""", RegexOption.IGNORE_CASE)
        private val linkInText = Regex("""sandbox:/[^\s()\[\]"'<>]+\.(png|jpe?g|webp|gif)\b""", RegexOption.IGNORE_CASE)
        private val pathKeys = listOf("path", "uri", "url", "src")
        private val otherMedia = setOf("video", "videos", "audio", "html")
        private val known = setOf(
            "data", "kind", "type", "image", "images", "video", "videos", "audio", "html", "mime", "mime_type",
            "path", "variants", "uri", "url", "src", "file", "files", "file_id", "items", "attachments",
        )

        fun find(event: JSONObject): ChatPicture? {
            val name = event.opt("event")
            if (name != PRESENTATION && name != "message.assistant") return null
            val payload = event.optJSONObject("payload") ?: return null
            if (payload.opt("role") == "user") return null
            val path = search(payload, image = false, depth = 0)
                ?: listOf("display_text", "content").firstNotNullOfOrNull { key ->
                    payload.text(key)?.let(linkInText::find)?.value?.let(::vmPath)
                } ?: return null
            val id = payload.text("message_id") ?: event.text("message_id") ?: payload.text("id")
            return ChatPicture(id.orEmpty().removePrefix("assistant-msg-") + "\n" + path, path)
        }

        /** Names from a fixed list only, so diagnostics never contain chat contents. */
        fun knownKeys(event: JSONObject): List<String> {
            val found = sortedSetOf<String>()
            fun walk(node: Any?, depth: Int) {
                if (depth > MAX_DEPTH) return
                when (node) {
                    is JSONObject -> for (key in node.keys()) {
                        if (key in known) found.add(key)
                        walk(node.opt(key), depth + 1)
                    }
                    is JSONArray -> for (i in 0 until node.length()) walk(node.opt(i), depth + 1)
                }
            }
            walk(event.opt("payload"), 0)
            return found.toList()
        }

        private fun search(node: Any?, image: Boolean, depth: Int): String? {
            if (depth > MAX_DEPTH) return null
            if (node is JSONArray) {
                return (0 until node.length()).firstNotNullOfOrNull { search(node.opt(it), image, depth + 1) }
            }
            if (node !is JSONObject) return null
            val mime = node.text("mime") ?: node.text("mime_type")
            if (mime != null && !mime.startsWith("image/")) return null
            val isImage = image || mime != null
            for (key in pathKeys) {
                val path = node.text(key)?.let(::vmPath) ?: continue
                if (isImage || imageFile.matches(path)) return path
            }
            return node.keys().asSequence().filter { it !in otherMedia }.sorted().firstNotNullOfOrNull { key ->
                search(node.opt(key), isImage || key == "image" || key == "images", depth + 1)
            }
        }

        /** A file on the VM. Web addresses need the user's login, which this device does not have. */
        private fun vmPath(address: String): String? = when {
            address.startsWith(SANDBOX) -> address.removePrefix(SANDBOX).trimStart('/')
            Regex("^[A-Za-z][A-Za-z0-9+.-]*:").containsMatchIn(address) || address.startsWith("//") -> null
            else -> address
        }?.takeIf { it.isNotEmpty() }
    }
}

/** Whether the chat says Muse is working, and how long that may still keep a quiet call open. */
internal class ChatWork {
    private val tasks = mutableSetOf<String>()
    private var active = false
    private var leftMs = MAX_HOLD_MS
    val exhausted @Synchronized get() = leftMs <= 0

    @Synchronized
    fun feed(event: JSONObject) {
        val payload = event.optJSONObject("payload") ?: return
        val status = payload.text("status")?.lowercase()
        when (event.opt("event")) {
            "task.status" -> {
                val task = payload.text("task_id") ?: return
                if (status == "running" && tasks.size < 64) tasks.add(task) else if (status in finished) tasks.remove(task)
            }
            "agent.status" -> {
                val activity = payload.opt("activity_code") as? String ?: status ?: return
                active = activity.lowercase() !in quiet && activity.lowercase() !in finished
            }
        }
    }

    @Synchronized
    fun reset() {
        tasks.clear()
        active = false
    }

    /** Call once per [TICK_MS] of silence. */
    @Synchronized
    fun hold(fetching: Boolean): Boolean {
        if (leftMs <= 0 || !(fetching || active || tasks.isNotEmpty())) return false
        leftMs -= TICK_MS
        return true
    }

    companion object {
        const val TICK_MS = 1_000L
        /** Total for one call. */
        const val MAX_HOLD_MS = 120_000L
        private val quiet = setOf("", "idle", "online", "listening", "speaking", "responding")
        private val finished = setOf("completed", "failed", "errored", "cancelled", "canceled")
    }
}
