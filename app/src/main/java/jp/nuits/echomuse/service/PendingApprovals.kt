package jp.nuits.echomuse.service

import org.json.JSONArray
import org.json.JSONObject

/**
 * Whether Muse waits for the user to approve something, for example in the Muse app.
 * Remembers what the user has been told, so that the same approval is not mentioned in every call.
 */
internal class PendingApprovals(private val clock: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private class Chat {
        var waiting = false
        /** What tells the approvals apart, as far as it is known. */
        var keys = emptySet<String>()
        var toldKeys = emptySet<String>()
        var toldMs: Long? = null
    }

    private val chats = mutableMapOf<String?, Chat>()

    /** [threadId] is the chat of the subscription, or null for the main chat. */
    @Synchronized
    fun feed(threadId: String?, event: JSONObject) {
        val payload = event.optJSONObject("payload") ?: return
        if (threadId == null && payload.opt("is_thread") == true) return
        val session = payload.text("session_id") ?: event.text("session_id")
        if (threadId != null && session != null && session != threadId) return
        val chat = chats.getOrPut(threadId) { Chat() }
        when (event.opt("event")) {
            "agent.status" -> {
                val code = (payload.opt("activity_code") as? String ?: return).lowercase()
                chat.waiting = code == ChatWork.NEEDS_APPROVAL
                // Muse can work in between while an approval stays open, so only rest shows that there is none.
                if (code in resting) {
                    chat.keys = emptySet()
                    chat.toldMs = null
                }
            }
            "approvals.snapshot" -> chat.keys = keys(payload.optJSONArray("pending_approvals") ?: return)
        }
    }

    /** Whether to tell the user now. */
    @Synchronized
    fun due(threadId: String?): Boolean {
        val chat = chats[threadId]?.takeIf { it.waiting } ?: return false
        val told = chat.toldMs ?: return true
        return clock() - told >= AGAIN_MS || chat.keys.any { it !in chat.toldKeys }
    }

    @Synchronized
    fun told(threadId: String?) {
        val chat = chats[threadId] ?: return
        chat.toldMs = clock()
        chat.toldKeys = chat.keys
    }

    /** Another pairing has other chats. */
    @Synchronized
    fun clear() = chats.clear()

    private fun keys(list: JSONArray) = (0 until minOf(list.length(), 64)).mapNotNull { i ->
        val approval = list.optJSONObject(i)
        idFields.firstNotNullOfOrNull { approval?.text(it) }
    }.toSet()

    private companion object {
        const val AGAIN_MS = 60 * 60_000L
        val resting = setOf("", "idle", "online")
        /** The fields have not been recorded yet. Without one of these, only the time counts. */
        val idFields = listOf("approval_id", "id", "request_id")
    }
}

private fun JSONObject.text(key: String) = (opt(key) as? String)?.takeIf { it.isNotEmpty() }
