package jp.nuits.echomuse.service

import jp.nuits.muse.protocol.CallSilenceTimer
import jp.nuits.muse.protocol.LinkSession
import jp.nuits.muse.protocol.subscribeChat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Keeps a quiet call open while its chat reports that Muse is still working, for example on a picture.
 * The call itself does not report work that goes on after a turn has settled.
 * The same subscription also delivers the pictures of the chat, what the user said, and the replies in video calls.
 */
internal class ChatWorkMonitor(
    private val threadId: String?,
    private val session: () -> LinkSession?,
    private val silenceTimer: CallSilenceTimer,
    private val quiet: () -> Boolean,
    val pictures: ChatPictures,
    private val onUserLine: (UserLine) -> Unit = {},
    /** Only for calls that do not carry the text of the replies. */
    private val onReplyLine: ((ReplyLine) -> Unit)? = null,
    /** What Muse is doing, see [ChatWork.text], or null while it does not work. Often called without a change. */
    private val onWork: (String?) -> Unit = {},
    /** An emoji that Muse gives to what the user said. */
    private val onReaction: (String) -> Unit = {},
    private val onEvent: (JSONObject) -> Unit = {},
    /** Whether the device itself is doing something for Muse. */
    private val deviceBusy: () -> Boolean = { false },
) {
    private val work = ChatWork()
    private val userLines = ChatUserLines()
    private val replyLines = ChatReplyLines(threadId)

    /** Runs until cancelled. Never fails, so a chat problem cannot end the call. */
    suspend fun run() = coroutineScope {
        launch { holdCall() }
        launch { pictures.run() }
        while (true) {
            val link = session()
            if (link != null) try {
                pictures.opened()
                replyLines.opened()
                link.subscribeChat(threadId, onOpen = { CallDiagnostics.record("chat.events", "started") }) { event ->
                    if (!ofThisChat(event)) return@subscribeChat
                    work.feed(event)
                    onWork(work.text)
                    onEvent(event)
                    userLines.feed(event)?.let(onUserLine)
                    work.takeEmoji()?.let(onReaction)
                    if (onReplyLine != null) replyLines.feed(event)?.let(onReplyLine)
                    try {
                        pictures.feed(event)
                    } catch (_: Exception) {
                        CallDiagnostics.record(ChatPictures.OPERATION, "failed")
                    }
                }
            } catch (_: TimeoutCancellationException) {
                CallDiagnostics.record("chat.events", "timeout")
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                CallDiagnostics.record("chat.events", "failed")
            }
            // Without a subscription there is no notice of the end of the work.
            work.reset()
            onWork(null)
            delay(RETRY_MS)
        }
    }

    private suspend fun holdCall() {
        var held = false
        while (true) {
            delay(ChatWork.TICK_MS)
            // A quiet call is the only one that can end by silence.
            if (!quiet() || !work.hold(pictures.loading || deviceBusy())) continue
            silenceTimer.speech()
            if (!held) CallDiagnostics.record("chat.work", "started")
            held = true
            if (work.exhausted) {
                CallDiagnostics.record("chat.work", "limit")
                onWork(null)
            }
        }
    }

    private fun ofThisChat(event: JSONObject): Boolean {
        val chat = event.optJSONObject("payload")?.text("session_id") ?: event.text("session_id")
        return threadId == null || chat == null || chat == threadId
    }

    private companion object {
        const val RETRY_MS = 3_000L
    }
}

private fun JSONObject.text(key: String) = (opt(key) as? String)?.takeIf { it.isNotEmpty() }

/** Whether the chat says Muse is working, and how long that may still keep a quiet call open. */
internal class ChatWork {
    private val tasks = mutableSetOf<String>()
    private var active = false
    private var words = ""
    private var emoji: String? = null
    /** Muse asks the user to approve something, for example in the Muse app. Nothing goes on until then. */
    private var needsApproval = false
    private var leftMs = MAX_HOLD_MS
    val exhausted @Synchronized get() = leftMs <= 0
    /** Tasks can go on in the background after Muse has answered, so they do not count here. */
    val working @Synchronized get() = active && leftMs > 0
    /** How the chat words what Muse is doing, empty if it does not say, or null while Muse does not work. */
    val text @Synchronized get() = if (working) words else null

    /** The emoji of the last status, only once. */
    @Synchronized
    fun takeEmoji() = emoji.also { emoji = null }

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
                val code = activity.lowercase()
                needsApproval = code == NEEDS_APPROVAL
                active = code !in quiet && code !in finished && !needsApproval
                words = oneLine(payload.text("activity_text"))
                emoji = if (active) emojiOf(payload.text("activity_emoji")) else null
                CallTimeline.record("agent " + code.filter { it in 'a'..'z' || it == '_' }.take(32) + " ${textShape(words)} emoji=${if (emoji == null) "no" else "yes"}")
            }
        }
    }

    @Synchronized
    fun reset() {
        tasks.clear()
        active = false
        needsApproval = false
    }

    /** Call once per [TICK_MS] of silence. */
    @Synchronized
    fun hold(loading: Boolean): Boolean {
        if (leftMs <= 0 || !(loading || active || tasks.isNotEmpty() && !needsApproval)) return false
        leftMs -= TICK_MS
        return true
    }

    companion object {
        const val TICK_MS = 1_000L
        /** Total for one call. */
        const val MAX_HOLD_MS = 120_000L
        const val NEEDS_APPROVAL = "needs_approval"
        private val quiet = setOf("", "idle", "online", "listening", "speaking")
        private val finished = setOf("completed", "failed", "errored", "cancelled", "canceled")
        private const val MAX_TEXT = 80
        private const val MAX_EMOJI = 16
        private val blanks = Regex("\\s+")

        /** One emoji can be made of many characters. Names like "eyes" and other text are left out. */
        private fun emojiOf(raw: String?): String? = oneLine(raw).takeIf { text ->
            text.length in 1..MAX_EMOJI && text.none { it.isLetter() || it.isWhitespace() } && text.any { it.code >= 0x2000 }
        }

        private fun oneLine(raw: String?) = sanitizeDisplayText(raw.orEmpty()).replace(blanks, " ").trim().take(MAX_TEXT)

        /** The text can tell what the chat is about, so only its kind and length are recorded. */
        private fun textShape(text: String) = when {
            text.isEmpty() -> "text=none"
            text.any { it in '\u3040'..'\u30ff' || it in '\u4e00'..'\u9fff' } -> "text=ja length=${text.length}"
            else -> "text=other length=${text.length}"
        }
    }
}
