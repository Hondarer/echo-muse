package jp.nuits.echomuse.service

import jp.nuits.muse.protocol.CallSilenceTimer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Lets Muse ask once in a call whether the user wants to hear the unread notices, and say that an approval is open.
 * A call has no way to make Muse speak first, so the device writes to the chat of the call and plays the reply itself.
 * What the user answers then goes to Muse through the call as usual.
 */
internal class NoticeOffer(
    private val state: StateFlow<EchoMuseUiState>,
    private val unread: UnreadNotices,
    private val silenceTimer: CallSilenceTimer,
    /** Writes to the chat of the call and returns the reply, or null without one. The second value asks to mention the open approval. */
    private val ask: suspend (List<MuseNotice>, Boolean) -> ReplyLine?,
    private val load: suspend (ReplyLine) -> MuseSpeech.Clip?,
    /** Plays the reply with the microphone closed. */
    private val play: suspend (ReplyLine, MuseSpeech.Clip) -> Unit,
    /** Whether the user does not know yet that Muse waits for an approval. */
    private val approvalDue: () -> Boolean = { false },
    private val approvalTold: () -> Unit = {},
) {
    private val stopped = CompletableDeferred<Unit>()
    @Volatile private var playing = false

    /** The user does not want to hear the question to its end. */
    fun stop() {
        if (playing) stopped.complete(Unit)
    }

    /** Never fails, so a problem with the notices cannot end the call. */
    suspend fun run() {
        try {
            val dueAtStart = approvalDue()
            val moment = QuietMoment()
            waitFor(moment)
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

    private suspend fun offer(notices: List<MuseNotice>, approval: Boolean, moment: QuietMoment) = coroutineScope {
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
            reply = withTimeoutOrNull(REPLY_MS) { ask(notices, approval) }
            CallDiagnostics.record(OPERATION, if (reply == null) "no_text" else "received")
            voice = reply?.let { load(it) }
        } finally {
            hold.cancelAndJoin()
        }
        if (reply == null || voice == null) return@coroutineScope
        // The call may read the reply aloud itself.
        val quiet = withTimeoutOrNull(TALK_MS) { waitFor(moment, SHORT_QUIET_MS) }
        if (approval && moment.museSpokeUnasked) approvalTold()
        val outdated = !approval && state.value.notices.none { left -> notices.any { it.id == left.id } }
        if (quiet == null || moment.museSpokeUnasked || outdated) {
            CallDiagnostics.record(OPERATION, "skipped")
            return@coroutineScope
        }
        CallDiagnostics.record(OPERATION, "started")
        if (approval) approvalTold()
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
        recordAnswer()
    }

    /** Tells an answer that began too early, or noise, from a proper one. Never records what was said. */
    private suspend fun recordAnswer() {
        val began = now()
        while (now() - began < ANSWER_MS) {
            val st = state.value
            if (st.callPhase == CallPhase.SPEAKING) return
            if (st.micRms >= QuietMoment.SPEECH_RMS) {
                CallTimeline.record("notice answer after ${now() - began}ms rms=${st.micRms}")
                return
            }
            delay(TICK_MS / 2)
        }
    }

    private suspend fun waitFor(moment: QuietMoment, quietMs: Long? = null) {
        while (!moment.tick(state.value, now(), quietMs)) delay(TICK_MS)
    }

    private fun now() = System.nanoTime() / 1_000_000

    companion object {
        const val OPERATION = "notice.offer"
        private const val TICK_MS = 100L
        private const val ANSWER_MS = 10_000L
        private const val REPLY_MS = 25_000L
        /** A question that comes much later would only disturb. */
        private const val TALK_MS = 20_000L
        private const val SHORT_QUIET_MS = 1_200L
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
