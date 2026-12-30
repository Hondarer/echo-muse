package jp.nuits.echomuse.service

import jp.nuits.muse.protocol.CallSilenceTimer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lets Muse ask once in a call whether the user wants to hear the unread notices, and say that an approval is open.
 * What the user answers then goes to Muse through the call as usual.
 */
internal class NoticeOffer(
    private val state: StateFlow<EchoMuseUiState>,
    private val unread: UnreadNotices,
    silenceTimer: CallSilenceTimer,
    /** Writes to the chat of the call and returns the reply, or null without one. The second value asks to mention the open approval. */
    private val ask: suspend (List<MuseNotice>, Boolean) -> ReplyLine?,
    load: suspend (ReplyLine) -> MuseSpeech.Clip?,
    /** Plays the reply with the microphone closed. */
    play: suspend (ReplyLine, MuseSpeech.Clip) -> Unit,
    /** Whether the user does not know yet that Muse waits for an approval. */
    private val approvalDue: () -> Boolean = { false },
    private val approvalTold: () -> Unit = {},
    /**
     * Set if there were unread notices when the call started. Closes the microphone, and shows that Muse gets ready, until Muse has spoken about them.
     * What the call says by itself meanwhile is not heard. Null if only an approval may be due, for which the user's request comes first.
     */
    private val preparing: ((Boolean) -> Unit)? = null,
    /** Muse has read a notice, and the user can answer. Only used with [preparing]. */
    private val awaitAnswer: () -> Unit = {},
    /** The user can talk now, although there was no question. Only used with [preparing]. */
    private val ready: () -> Unit = {},
    /** The user started the call, and is told by [ready] when to talk after the question, too. */
    private val asked: Boolean = false,
    /** The user started the call, so without a question by then, the user can talk. */
    private val limitMs: Long? = null,
) : CallOpening {
    private val spoken = SpokenReply(OPERATION, state, silenceTimer, load, play)

    /** Muse has begun to speak, or said something itself. */
    @Volatile private var heard = false
    /** Muse has its question ready, or took longer than [limitMs]. Whichever is first counts. */
    private val decided = AtomicBoolean()
    private var toldReady = false
    /** The user can talk with the call. */
    private var released = false

    override fun stop() = spoken.stop()

    /** Never fails, so a problem with the notices cannot end the call. */
    override suspend fun run() {
        if (preparing == null) return open()
        state.first { it.callPhase == CallPhase.LISTENING || it.callPhase == CallPhase.THINKING }
        preparing.invoke(true)
        try {
            coroutineScope {
                val opening = launch { open() }
                val limit = limitMs?.let {
                    launch {
                        delay(it)
                        if (!decided.compareAndSet(false, true)) return@launch
                        CallDiagnostics.record(OPERATION, "timeout")
                        opening.cancel()
                    }
                }
                opening.join()
                limit?.cancel()
            }
        } finally {
            release()
        }
        if (asked || !heard) tellReady()
    }

    private fun tellReady() {
        if (!toldReady) ready()
        toldReady = true
    }

    private fun release() {
        if (released) return
        released = true
        preparing?.invoke(false)
    }

    private suspend fun open() {
        try {
            val dueAtStart = approvalDue()
            val moment = QuietMoment()
            // Nobody has said anything yet in a call that the device started.
            if (preparing == null) spoken.waitFor(moment)
            val notices = unread.tell()
            // Muse itself speaks about an approval that it needs for something the user asked for in this call.
            val approval = approvalDue() && (dueAtStart || !moment.museSpoke)
            if (notices.isEmpty() && !approval) return
            CallDiagnostics.record(OPERATION, "requested")
            if (approval) CallDiagnostics.record(OPERATION, "approval")
            offer(notices, approval, moment)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            CallDiagnostics.record(OPERATION, "failed")
        }
    }

    private suspend fun offer(notices: List<MuseNotice>, approval: Boolean, moment: QuietMoment) {
        val played = spoken.run(
            moment,
            ask = { ask(notices, approval) },
            ready = { museSpoke ->
                if (museSpoke) heard = true
                if (approval && museSpoke) approvalTold()
                val wanted = approval || state.value.notices.any { left -> notices.any { it.id == left.id } }
                // Not if the user has been told to talk in the meantime.
                wanted && decided.compareAndSet(false, true)
            },
            begin = {
                heard = true
                if (approval) approvalTold()
            },
            closed = preparing != null,
        )
        if (preparing != null) {
            // From now on, the user talks with the call.
            release()
            awaitAnswer()
            if (asked) tellReady()
        }
        if (played != null) recordAnswer()
    }

    /** Tells an answer that began too early, or noise, from a proper one. Never records what was said. */
    private suspend fun recordAnswer() {
        val began = SpokenReply.now()
        while (SpokenReply.now() - began < ANSWER_MS) {
            val st = state.value
            if (st.callPhase == CallPhase.SPEAKING) return
            if (st.micRms >= QuietMoment.SPEECH_RMS) {
                CallTimeline.record("notice answer after ${SpokenReply.now() - began}ms rms=${st.micRms}")
                return
            }
            delay(SpokenReply.TICK_MS / 2)
        }
    }

    companion object {
        const val OPERATION = "notice.offer"
        /** Since the call was connected. Replies in voice mode usually come well before. */
        const val LIMIT_MS = 15_000L
        private const val ANSWER_MS = 10_000L
    }
}

/** Finds a pause in which neither the user nor Muse speaks. What the user asks for is answered first. */
internal class QuietMoment {
    private var sinceMs: Long? = null
    private var loudTicks = 0
    private var userWaits = false
    var museSpoke = false
        private set
    /** Muse spoke since [restart], although the user had not said anything. */
    var museSpokeUnasked = false
        private set
    private var userSpoke = false

    fun restart() {
        sinceMs = null
        loudTicks = 0
        userSpoke = false
        museSpokeUnasked = false
    }

    /** Returns true when it has been quiet for [quietMs], or for as long as the talk so far requires. */
    fun tick(state: EchoMuseUiState, nowMs: Long, quietMs: Long? = null): Boolean {
        val since = sinceMs ?: nowMs.also { sinceMs = it }
        when {
            state.callPhase == CallPhase.SPEAKING || state.callPhase == CallPhase.THINKING || state.replyQueued -> {
                if (!userSpoke && state.callPhase == CallPhase.SPEAKING) museSpokeUnasked = true
                museSpoke = true
                userWaits = false
                loudTicks = 0
                sinceMs = nowMs
                return false
            }
            state.callPhase != CallPhase.LISTENING -> {
                sinceMs = nowMs
                return false
            }
            state.micRms >= SPEECH_RMS -> {
                if (++loudTicks >= SPEECH_TICKS) {
                    userWaits = true
                    userSpoke = true
                }
                sinceMs = nowMs
                return false
            }
        }
        val quiet = nowMs - since
        if (quiet >= PAUSE_MS) loudTicks = 0
        return quiet >= when {
            userWaits -> ANSWER_MS
            quietMs != null -> quietMs
            museSpoke -> AFTER_REPLY_MS
            else -> START_MS
        }
    }

    companion object {
        /** The level that the call itself takes for speech. */
        const val SPEECH_RMS = 120
        private const val SPEECH_TICKS = 4
        private const val PAUSE_MS = 1_000L
        private const val START_MS = 2_500L
        private const val AFTER_REPLY_MS = 3_000L
        /** For what the user said without an answer, such as noise. */
        private const val ANSWER_MS = 6_000L
    }
}
