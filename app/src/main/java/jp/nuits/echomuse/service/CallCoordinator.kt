package jp.nuits.echomuse.service

import android.graphics.drawable.Drawable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import jp.nuits.muse.protocol.CallSilenceTimer
import jp.nuits.muse.protocol.VoiceCallEvent
import jp.nuits.muse.rtc.VideoCallEvent

internal class CallCoordinator(
    private val _state: MutableStateFlow<EchoMuseUiState>,
    private val active: () -> Boolean,
    private val silenceTimer: CallSilenceTimer,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val playReady: () -> Unit,
) {
    private val transcript = CallTranscript()
    @Volatile private var videoSpokeMs = 0L
    @Volatile private var working = false
    /** When a voice reply was last heard, or null once the user has stopped it. */
    @Volatile private var voiceSpokeMs: Long? = null
    private var loudFrames = 0
    /** The picture that was on the screen when the user last spoke. */
    @Volatile private var heardOverPicture: Drawable? = null

    private inline fun updateCall(change: (EchoMuseUiState) -> EchoMuseUiState) {
        _state.update { if (active() && it.callPhase != CallPhase.IDLE) change(it) else it }
    }

    private fun ready(transport: String? = null) {
        CallDiagnostics.record("call", if (transport == null) "voice_ready" else "video_ready")
        playReady()
        updateCall { it.copy(callPhase = CallPhase.LISTENING, videoTransport = transport ?: it.videoTransport) }
    }

    private fun audioLevel(rms: Int, speaking: Boolean) = updateCall { state ->
        val phase = when {
            speaking -> CallPhase.SPEAKING
            state.callPhase == CallPhase.SPEAKING -> CallPhase.LISTENING
            else -> state.callPhase
        }
        if (state.micRms == rms && state.callPhase == phase) state
        else state.copy(micRms = rms, callPhase = phase)
    }

    /** Muse can go on working after saying something. The delay hides the gap before a finished turn settles. */
    private fun resumeWorking() {
        val spoke = voiceSpokeMs ?: return
        if (!working || clock() - spoke < WORKING_RESUME_MS) return
        updateCall { if (it.callPhase == CallPhase.LISTENING) it.copy(callPhase = CallPhase.THINKING) else it }
    }

    /**
     * Muse usually goes on talking about a picture after showing it, so only a reply that follows
     * the user's voice removes the picture. Sound while Muse is still working is not a new request.
     */
    private fun listenOverPicture(rms: Int) {
        val state = _state.value
        loudFrames = if (rms >= SPEECH_RMS && state.callPhase != CallPhase.THINKING) loudFrames + 1 else 0
        if (loudFrames >= SPEECH_FRAMES) heardOverPicture = state.callPicture
    }

    private fun replyStarted() {
        val old = heardOverPicture ?: return
        heardOverPicture = null
        updateCall { if (it.callPicture === old) it.copy(callPicture = null) else it }
    }

    fun onVoice(ev: VoiceCallEvent) {
        if (!active() || _state.value.callPhase == CallPhase.IDLE) return
        when (ev) {
            is VoiceCallEvent.Ready -> ready()
            is VoiceCallEvent.WorkingChanged -> {
                working = ev.working
                updateCall { state ->
                    when {
                        ev.working && state.callPhase != CallPhase.SPEAKING -> state.copy(callPhase = CallPhase.THINKING)
                        !ev.working && state.callPhase == CallPhase.THINKING -> state.copy(callPhase = CallPhase.LISTENING)
                        else -> state
                    }
                }
            }
            is VoiceCallEvent.TranscriptDelta -> {
                val text = transcript.update(ev.responseId, sanitizeDisplayText(ev.text), final = false)
                silenceTimer.reply(text.takeLast(32))
                voiceSpokeMs = clock()
                replyStarted()
                updateCall { it.copy(callPhase = CallPhase.SPEAKING, transcriptText = text) }
            }
            is VoiceCallEvent.TranscriptDone -> {
                val cleaned = sanitizeDisplayText(ev.text)
                if (cleaned.isNotEmpty()) {
                    silenceTimer.reply(cleaned)
                    val text = transcript.update(ev.responseId, cleaned, final = true)
                    updateCall { it.copy(transcriptText = text) }
                }
            }
            is VoiceCallEvent.AudioLevel -> {
                if (ev.speaking) voiceSpokeMs = clock()
                if (ev.speaking) replyStarted() else listenOverPicture(ev.micRms)
                audioLevel(ev.micRms, ev.speaking)
                // Microphone levels keep arriving while Muse is quiet.
                if (!ev.speaking) resumeWorking()
            }
            is VoiceCallEvent.PlaybackFlushed -> {
                voiceSpokeMs = null
                updateCall { it.copy(callPhase = CallPhase.LISTENING) }
            }
            is VoiceCallEvent.ResponseStarted,
            is VoiceCallEvent.ResponseDone,
            is VoiceCallEvent.AudioChunk,
            VoiceCallEvent.InputSuppressed -> Unit
        }
    }

    fun onVideo(ev: VideoCallEvent) {
        if (!active() || _state.value.callPhase == CallPhase.IDLE) return
        when (ev) {
            is VideoCallEvent.Connected -> ready(ev.transport)
            is VideoCallEvent.VideoFrame -> updateCall {
                if (it.liveVideoWidth == ev.width && it.liveVideoHeight == ev.height) it
                else it.copy(liveVideoWidth = ev.width, liveVideoHeight = ev.height)
            }
            is VideoCallEvent.AudioLevel -> {
                if (ev.speaking) replyStarted() else listenOverPicture(ev.micRms)
                // Video calls only report loudness, so a pause between sentences looks like the end of the reply.
                // Microphone levels keep arriving during the pause and end the hold.
                val now = clock()
                if (ev.speaking) videoSpokeMs = now
                else if (_state.value.callPhase == CallPhase.SPEAKING && now - videoSpokeMs < VIDEO_PAUSE_MS) return
                audioLevel(ev.micRms, ev.speaking)
            }
        }
    }

    private companion object {
        const val VIDEO_PAUSE_MS = 1_000L
        const val WORKING_RESUME_MS = 500L
        /** The SDK also counts this level as speech on the Echo Show 5. */
        const val SPEECH_RMS = 120
        const val SPEECH_FRAMES = 5
    }
}

internal class CallTranscript {
    private val responses = linkedMapOf<String, String>()
    private var anonymous = 0L

    fun update(id: String?, text: String, final: Boolean): String {
        val key = id?.let { "id:$it" } ?: "anonymous:$anonymous"
        responses[key] = (if (final) text else responses[key].orEmpty() + text).takeLast(2400)
        if (id == null && final) anonymous++
        while (responses.size > 1 && responses.values.drop(1).sumOf { it.length + 2 } >= 2400)
            responses.remove(responses.keys.first())
        return responses.values.joinToString("\n\n").takeLast(2400)
    }
}

internal fun sanitizeDisplayText(raw: String): String =
    buildString(raw.length) {
        for (ch in raw) {
            if (ch == '\n' || ch == '\t' || ch.code >= 0x20) append(ch)
        }
    }
