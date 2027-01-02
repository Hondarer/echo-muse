package jp.nuits.echomuse.service

import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** What became of a call that Muse has started, for the chat that it came from. */
internal class CallReport(
    val topic: String,
    /** The chat that gets it, null for the main chat. The device does not learn which chat a command came from. */
    val chat: String?,
    private val startedAt: Instant = Instant.now(),
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private class End(val result: String, val userSpoke: Boolean, val museSpoke: Boolean, val ms: Long)

    private val start = clock()
    private var end: End? = null
    /** Whether it has reached the chat. */
    @Volatile var sent = false

    /** Only the first [reason] counts. What follows is the connection being closed. */
    @Synchronized
    fun ended(reason: String, userSpoke: Boolean, museSpoke: Boolean) {
        if (end == null) end = End(resultOf(reason, userSpoke, museSpoke), userSpoke, museSpoke, clock() - start)
    }

    @Synchronized
    fun describe(): JSONObject {
        val json = JSONObject().put("started_at", startedAt.atZone(ZoneId.systemDefault()).toOffsetDateTime().truncatedTo(ChronoUnit.SECONDS).toString())
        val ended = end ?: return json.put("result", "in_call")
        return json.put("result", ended.result).put("meaning", MEANINGS.getValue(ended.result))
            .put("user_spoke", ended.userSpoke).put("you_spoke", ended.museSpoke).put("seconds", ended.ms / 1_000)
    }

    /** For a command, which also tells whether the chat got it. */
    fun status(): JSONObject = describe().put("topic", topic).put("reported", sent)

    companion object {
        const val OPERATION = "auto_call.report"

        val MEANINGS = mapOf(
            "no_answer" to "You spoke, and nobody answered.",
            "not_spoken" to "Your first words did not come in time or could not be played, so the user heard only the sounds. This does not tell whether somebody is there.",
            "silence" to "The user talked with you and then said nothing more.",
            "user_hung_up" to "The user ended the call by hand.",
            "ended_by_talking" to "The conversation came to its goodbye.",
            "ended_by_muse" to "Your side closed the call.",
            "time_limit" to "The call reached the longest time allowed.",
            "phone_call" to "A phone call came in and ended it.",
            "connection_lost" to "The call failed or the connection was lost.",
        )

        /** [reason] is that of the device or of the library for calls. */
        fun resultOf(reason: String, userSpoke: Boolean, museSpoke: Boolean) = when (reason) {
            "user_hangup", "back_button" -> "user_hung_up"
            "phone_call" -> "phone_call"
            "idle_timeout", "no_speech" -> if (userSpoke) "silence" else unanswered(museSpoke)
            "overall_timeout" -> if (userSpoke) "time_limit" else unanswered(museSpoke)
            "farewell", "completed" -> "ended_by_talking"
            "remote_stop", "remote_end", "muse_end" -> "ended_by_muse"
            else -> "connection_lost"
        }

        /** Without words from Muse there was nothing to answer. */
        private fun unanswered(museSpoke: Boolean) = if (museSpoke) "no_answer" else "not_spoken"
    }
}
