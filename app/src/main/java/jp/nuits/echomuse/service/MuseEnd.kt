package jp.nuits.echomuse.service

import jp.nuits.muse.protocol.Command
import jp.nuits.muse.protocol.CommandFailure
import org.json.JSONObject

/**
 * Lets Muse end a call after its last words, with [COMMAND]. One for each call, so that a request never reaches a later call.
 * In a call in which Muse speaks first, the request can come while the first words are prepared or played, even before the
 * connection. If it has come when they are over, the microphone never opens, see [spoken].
 */
internal class MuseEnd(
    /** The call it belongs to. */
    val call: Long,
) {
    private enum class Stage {
        /** The microphone is open, or the call is not connected yet. */
        TALK,
        /** Muse's first words are prepared or played, with the microphone closed. */
        OPENING,
        /** The call ends with the first words. */
        ENDING,
    }

    private var stage = Stage.TALK
    private var requested = false
    private var leave: (() -> Unit)? = null

    /** Muse asked to end the call. Returns false if there is nothing to end yet. */
    @Synchronized
    fun request(): Boolean = when (stage) {
        Stage.OPENING -> true.also { requested = true }
        Stage.ENDING -> true
        Stage.TALK -> leave?.let { it(); true } ?: false
    }

    /** Muse will speak first. The microphone stays closed until then. */
    @Synchronized
    fun opens() {
        if (stage == Stage.TALK) stage = Stage.OPENING
    }

    /** [leave] ends the connected call after Muse's next words, once the microphone is open. */
    @Synchronized
    fun connect(leave: () -> Unit) {
        this.leave = leave
    }

    /** The first words have been played to their end. Returns true if the call ends with them, and the microphone stays closed. */
    @Synchronized
    fun spoken(): Boolean {
        if (stage != Stage.OPENING || !requested) return false
        stage = Stage.ENDING
        return true
    }

    /**
     * The first words are over, whether they were heard or not. Returns false if the call ends with them.
     * Otherwise the microphone opens, and a request that came too early is dropped.
     */
    @Synchronized
    fun opened(): Boolean {
        if (stage == Stage.ENDING) return false
        stage = Stage.TALK
        requested = false
        return true
    }

    companion object {
        const val COMMAND = "echo_muse.call.end"
        private const val DO = "Say your last words now if you have not said them yet, in a few words. Ask nothing. The call closes after them."

        /** [call] gives the current call of the owner, or null. */
        fun command(allowed: () -> Unit, call: () -> MuseEnd?) = Command(
            name = COMMAND,
            description = "End the current voice or video call on this Echo Show after your last words, however it began. " +
                "Use it by yourself when the matter is done and neither of you has a topic left (じゃあ切るね), when the user asks, " +
                "or to only tell something. Call it right before your last words, then say them. The call closes after them. " +
                "Never while you wait for an answer of the user.",
        ) {
            try {
                allowed()
            } catch (e: CommandFailure) {
                CallDiagnostics.record(COMMAND, e.code)
                throw e
            }
            run(call)
        }

        fun run(call: () -> MuseEnd?): JSONObject {
            if (call()?.request() != true) {
                CallDiagnostics.record(COMMAND, "no_call")
                throw CommandFailure("no_call", "No call is active on this device.")
            }
            CallDiagnostics.record(COMMAND, "ok")
            return JSONObject().put("ends", true).put("do", DO)
        }
    }
}
