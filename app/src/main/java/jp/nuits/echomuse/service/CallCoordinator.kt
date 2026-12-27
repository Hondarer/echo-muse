package jp.nuits.echomuse.service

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
    private val pictureRemoved: () -> Unit = {},
    private val playReady: () -> Unit,
) {
    private val transcript = CallTranscript()
    private val pictureTurns = PictureTurns()
    val turn get() = pictureTurns.turn
    @Volatile private var videoSpokeMs = 0L
    @Volatile private var working = false
    /** When a voice reply was last heard, or null once the user has stopped it. */
    @Volatile private var voiceSpokeMs: Long? = null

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

    private fun removePicture() {
        var removed = false
        updateCall {
            removed = it.callPicture != null
            it.copy(callPicture = null)
        }
        if (removed) pictureRemoved()
    }

    fun onVoice(ev: VoiceCallEvent) {
        if (!active() || _state.value.callPhase == CallPhase.IDLE) return
        _state.value.let { pictureTurns.notice(it.callPicture, it.callPictureFromChat) }
        when (ev) {
            is VoiceCallEvent.Ready -> ready()
            is VoiceCallEvent.WorkingChanged -> {
                working = ev.working
                pictureTurns.working(ev.working)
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
                if (pictureTurns.voiceReply()) removePicture()
                voiceSpokeMs = clock()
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
        _state.value.let { pictureTurns.notice(it.callPicture, it.callPictureFromChat) }
        when (ev) {
            is VideoCallEvent.Connected -> ready(ev.transport)
            is VideoCallEvent.VideoFrame -> updateCall {
                if (it.liveVideoWidth == ev.width && it.liveVideoHeight == ev.height) it
                else it.copy(liveVideoWidth = ev.width, liveVideoHeight = ev.height)
            }
            is VideoCallEvent.AudioLevel -> {
                // Video calls only report loudness, so a pause between sentences looks like the end of the reply.
                // Microphone levels keep arriving during the pause and end the hold.
                val now = clock()
                if (ev.speaking && pictureTurns.videoReply(now)) removePicture()
                if (ev.speaking) videoSpokeMs = now
                else if (_state.value.callPhase == CallPhase.SPEAKING && now - videoSpokeMs < VIDEO_PAUSE_MS) return
                audioLevel(ev.micRms, ev.speaking)
            }
        }
    }

    private companion object {
        const val VIDEO_PAUSE_MS = 1_000L
        const val WORKING_RESUME_MS = 500L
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
