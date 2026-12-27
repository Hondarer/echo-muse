package jp.nuits.echomuse.service

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import jp.nuits.muse.protocol.CallSilenceTimer
import jp.nuits.muse.protocol.VoiceCallEvent
import jp.nuits.muse.protocol.VoicePcmSink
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
    private val speech = SpeechTrack(clock)
    @Volatile private var working = false
    @Volatile private var speaking = false
    /** The user stopped the reply, so listen until Muse starts something new. */
    @Volatile private var stopped = false
    @Volatile private var wasAudible = false
    @Volatile private var quietSince = 0L
    @Volatile private var responseOpen = false
    /** Whether the open response has made a sound. */
    @Volatile private var replying = false
    @Volatile private var responseDoneAt = Long.MIN_VALUE / 2
    @Volatile private var shownPhase: CallPhase? = null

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

    fun watch(output: VoicePcmSink): VoicePcmSink = speech.watch(output)

    /** Muse can stay silent while a response is open, so what can be heard decides, not the library's speaking. */
    private fun showVoicePhase(rms: Int? = null) {
        val queued = speech.audible
        val audible = speech.sounding || wasAudible && queued
        if (audible != wasAudible) {
            wasAudible = audible
            if (!audible) quietSince = clock()
            CallTimeline.record(if (audible) "sound start" else "sound end")
        }
        // Muse pauses between sentences while a response is open, and finishes the response before it goes off to work.
        // A turn settles just after its last response, so wait a moment before showing that work goes on.
        val pausing = replying && clock() - quietSince < MAX_PAUSE_MS || clock() - responseDoneAt < SETTLE_MS
        updateCall { state ->
            val phase = when {
                state.callPhase == CallPhase.CONNECTING || state.callPhase == CallPhase.WAKING_VM -> state.callPhase
                audible -> CallPhase.SPEAKING
                working && pausing && state.callPhase == CallPhase.SPEAKING -> CallPhase.SPEAKING
                working && !stopped -> CallPhase.THINKING
                speaking && state.callPhase == CallPhase.SPEAKING -> CallPhase.SPEAKING
                else -> CallPhase.LISTENING
            }
            val level = rms ?: state.micRms
            if (state.micRms == level && state.callPhase == phase && state.replyQueued == queued) state
            else state.copy(micRms = level, callPhase = phase, replyQueued = queued)
        }
        val phase = _state.value.callPhase
        if (phase != shownPhase) {
            shownPhase = phase
            CallTimeline.record("screen ${phase.name}")
        }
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
        var rms: Int? = null
        when (ev) {
            is VoiceCallEvent.Ready -> ready()
            is VoiceCallEvent.WorkingChanged -> {
                CallTimeline.record(if (ev.working) "working on" else "working off")
                working = ev.working
                pictureTurns.working(ev.working)
                stopped = false
            }
            is VoiceCallEvent.TranscriptDelta -> {
                val text = transcript.update(ev.responseId, sanitizeDisplayText(ev.text), final = false)
                silenceTimer.reply(text.takeLast(32))
                if (pictureTurns.voiceReply()) removePicture()
                updateCall { it.copy(transcriptText = text) }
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
                // Levels keep arriving during the whole call, so they also notice when the sound ends.
                speaking = ev.speaking
                rms = ev.micRms
            }
            is VoiceCallEvent.AudioChunk -> if (speech.accept(ev.pcm)) {
                stopped = false
                replying = responseOpen
            }
            is VoiceCallEvent.PlaybackFlushed -> {
                CallTimeline.record("reply stopped")
                stopped = true
                speaking = false
                replying = false
                responseDoneAt = Long.MIN_VALUE / 2
            }
            is VoiceCallEvent.ResponseStarted -> {
                CallTimeline.record("response start")
                stopped = false
                responseOpen = true
                replying = false
            }
            is VoiceCallEvent.ResponseDone -> {
                CallTimeline.record("response done")
                responseOpen = false
                replying = false
                responseDoneAt = clock()
            }
            VoiceCallEvent.InputSuppressed -> Unit
        }
        showVoicePhase(rms)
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
        /** Pauses inside a response took up to 0.45 s. A longer one may be work that keeps the response open. */
        const val MAX_PAUSE_MS = 1_000L
        const val SETTLE_MS = 100L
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
