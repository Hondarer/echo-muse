package jp.nuits.echomuse.service

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Makes Muse say something that the user has not asked for.
 * A call has no way to make Muse speak first, so the device writes to the chat of the call and plays the reply itself.
 */
internal class SpokenReply(
    private val operation: String,
    private val state: StateFlow<EchoMuseUiState>,
    private val silenceTimer: CallSilence,
    private val load: suspend (ReplyLine) -> MuseSpeech.Clip?,
    /** Plays the reply with the microphone closed. */
    private val play: suspend (ReplyLine, MuseSpeech.Clip) -> Unit,
) {
    private val stopped = CompletableDeferred<Unit>()
    @Volatile private var playing = false

    /** The user does not want to hear the reply to its end. */
    fun stop() {
        if (playing) stopped.complete(Unit)
    }

    /**
     * [ask] writes to the chat and returns the reply, or null without one. [ready] is called when Muse has the message
     * and the reply can be heard, and returns whether it is still wanted. Returns the reply if the device played it.
     * Set [closed] if the microphone is closed until then. The reply then only waits for Muse, and not for the user.
     */
    suspend fun run(
        moment: QuietMoment, ask: suspend () -> ReplyLine?, ready: (spoken: Boolean) -> Boolean, begin: () -> Unit = {},
        closed: Boolean = false,
    ): ReplyLine? = coroutineScope {
        moment.restart()
        val hold = launch {
            while (true) {
                silenceTimer.speech()
                moment.tick(state.value, now())
                delay(TICK_MS)
            }
        }
        val reply: ReplyLine?
        val voice: MuseSpeech.Clip?
        try {
            reply = withTimeoutOrNull(REPLY_MS) { ask() }
            CallDiagnostics.record(operation, if (reply == null) "no_text" else "received")
            voice = reply?.let { load(it) }
        } finally {
            hold.cancelAndJoin()
        }
        if (reply == null || voice == null) return@coroutineScope null
        // The call may read the reply aloud itself.
        val quiet = withTimeoutOrNull(TALK_MS) { if (closed) waitForMuse(moment) else waitFor(moment, SHORT_QUIET_MS) }
        val wanted = ready(moment.museSpokeUnasked)
        if (quiet == null || moment.museSpokeUnasked || !wanted) {
            CallDiagnostics.record(operation, "skipped")
            return@coroutineScope null
        }
        CallDiagnostics.record(operation, "started")
        begin()
        playing = true
        val open = launch {
            while (true) {
                silenceTimer.speech()
                delay(1_000)
            }
        }
        val speaking = launch { play(reply, voice) }
        select<Unit> {
            speaking.onJoin {}
            stopped.onAwait { speaking.cancel() }
        }
        speaking.join()
        open.cancelAndJoin()
        playing = false
        silenceTimer.reply(reply.text)
        reply
    }

    suspend fun waitFor(moment: QuietMoment, quietMs: Long? = null) {
        while (!moment.tick(state.value, now(), quietMs)) delay(TICK_MS)
    }

    /** The screen shows work until the reply plays, which is not a reason to wait. */
    private suspend fun waitForMuse(moment: QuietMoment) {
        fun shown() = state.value.let { if (it.callPhase == CallPhase.THINKING) it.copy(callPhase = CallPhase.LISTENING) else it }
        while (!moment.tick(shown(), now(), quietMs = 0)) delay(TICK_MS)
    }

    companion object {
        const val TICK_MS = 100L
        const val REPLY_MS = 25_000L
        /** A reply that comes much later would only disturb. */
        private const val TALK_MS = 20_000L
        private const val SHORT_QUIET_MS = 1_200L

        fun now() = System.nanoTime() / 1_000_000
    }
}

/** What the device lets Muse say at the start of a call. */
internal interface CallOpening {
    suspend fun run()
    /** The user does not want to hear it to its end. */
    fun stop()
}

/**
 * The start of a call in which Muse speaks first. The microphone is closed until Muse has finished, or for [limitMs] if Muse does not begin.
 * Then the ready sound tells the user to talk, once.
 */
internal class MuseFirst(
    private val operation: String,
    private val limitMs: Long,
    /** Closes the microphone, and shows that Muse gets ready. What the call says by itself meanwhile is not heard. */
    private val preparing: (Boolean) -> Unit,
    /** Plays the ready sound. */
    private val ready: () -> Unit,
    /** Whether Muse ends the call with its first words. Then the microphone stays closed, and there is no ready sound. */
    private val museEnd: MuseEnd? = null,
) {
    /** Muse has its words ready, or took too long. Whichever is first counts. */
    private val decided = AtomicBoolean()
    private var ended = false

    init {
        museEnd?.opens()
    }

    /** Returns false if the user has been told to talk in the meantime. */
    fun begins() = decided.compareAndSet(false, true)

    suspend fun run(words: suspend () -> Unit) {
        preparing(true)
        try {
            coroutineScope {
                val speaking = launch { words() }
                val limit = launch {
                    delay(limitMs)
                    if (!begins()) return@launch
                    CallDiagnostics.record(operation, "timeout")
                    speaking.cancel()
                }
                speaking.join()
                limit.cancel()
            }
        } catch (e: Throwable) {
            // The call is over, or connects again.
            if (!ended) preparing(false)
            throw e
        }
        end()
    }

    /** From now on, the user talks with the call, unless the call ends with Muse's first words. */
    fun end() {
        if (ended) return
        ended = true
        if (museEnd?.opened() == false) {
            CallDiagnostics.record(operation, "closed")
            return
        }
        preparing(false)
        ready()
    }

    companion object {
        /** Since the call was connected. Replies in voice mode usually come well before. */
        const val LIMIT_MS = 15_000L
        /** In a call that the device started, nobody waits to talk, and Muse may show something first. */
        const val DEVICE_LIMIT_MS = 30_000L
    }
}

/** Plays a reply that the device has loaded, with the microphone closed. */
internal class ReplyPlayer(
    private val events: CallCoordinator,
    /** Closes or opens the microphone. */
    private val mute: (Boolean) -> Unit,
    /** Returns whether the words were played to their end. */
    private val speak: suspend (MuseSpeech.Clip) -> Boolean,
    /** Whether Muse ends the call with these words. Then the microphone never opens again. */
    private val museEnd: MuseEnd? = null,
    /** How long the room echoes the voice. */
    private val echoMs: Long = 0L,
    private val played: (MuseSpeech.Clip) -> Unit = {},
) {
    suspend fun play(reply: ReplyLine, voice: MuseSpeech.Clip) {
        mute(true)
        events.announcing(true)
        var whole = false
        try {
            events.onAnnouncement(reply)
            whole = speak(voice)
        } finally {
            withContext(NonCancellable) { delay(echoMs) }
            // Words that the user stopped or that were cut off do not end the call.
            if (whole && museEnd?.spoken() == true) events.spokeLast()
            else {
                museEnd?.opened()
                mute(false)
            }
            events.announcing(false)
            played(voice)
        }
    }
}
