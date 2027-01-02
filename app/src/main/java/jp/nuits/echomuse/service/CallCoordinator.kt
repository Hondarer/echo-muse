package jp.nuits.echomuse.service

import android.graphics.drawable.Drawable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import jp.nuits.muse.protocol.VoiceCallEvent
import jp.nuits.muse.protocol.VoicePcmSink
import jp.nuits.muse.rtc.VideoCallEvent

internal class CallCoordinator(
    private val _state: MutableStateFlow<EchoMuseUiState>,
    private val active: () -> Boolean,
    private val silenceTimer: CallSilence,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val pictureRemoved: () -> Unit = {},
    /** Whether a picture that will take the place of the shown one is loading. */
    private val pictureLoading: () -> Boolean = { false },
    /** The user said goodbye and Muse has answered. */
    private val farewell: () -> Unit = {},
    /** Muse asked to end the call, and its last words are over. */
    private val museEnded: () -> Unit = {},
    /** An emoji appeared after what the user said. */
    private val reactionShown: () -> Unit = {},
    /** Muse went off to work, which the screen shows, or still works. */
    private val workGoesOn: () -> Unit = {},
    /** The reply after the work is about to be heard. Returns in how many ms the sound for it ends. */
    private val workEntered: () -> Long = { 0L },
    /** Told what Muse has said so far in a reply. */
    private val museWords: (String) -> Unit = {},
    /** Waits until Muse reliably hears the user, then calls the function it gets. That returns whether the user was asked to talk. */
    private val awaitCue: (() -> Boolean) -> Unit = { it() },
    private val playReady: () -> Unit,
) {
    private val transcript = CallTranscript()
    private val pictureTurns = PictureTurns()
    val turn get() = pictureTurns.turnAt(clock())
    @Volatile private var videoSpokeMs = 0L
    /** Since when Muse works in a video call, or null. */
    @Volatile private var videoWorkMs: Long? = null
    @Volatile private var videoWorkEndMs = 0L
    /** The text of a reply in a video call grows until its voice is almost over. */
    @Volatile private var videoReplyOpen = false
    private val goodbye = CallFarewell()
    /** Muse has said its last words with the microphone closed, see [spokeLast]. */
    @Volatile private var closing = false
    /** Only for video calls, which do not report what they hear. */
    private val voice = UserVoice()
    /** When a voice call last told something about what the user says, and whether the user is still talking. */
    @Volatile private var heardAt = 0L
    @Volatile private var userTalks = false
    @Volatile private var connectedAt = 0L
    private val replyClock = ReplyClock()
    @Volatile private var video = false
    private val speech = SpeechTrack(clock)
    private val workSounds = WorkSounds(clock, workGoesOn, workEntered)
    @Volatile private var working = false
    /** What Muse is doing according to the chat, or null while it does not work there. */
    @Volatile private var chatWork: String? = null
    /** The device itself plays something that Muse says. */
    @Volatile private var announcing = false
    @Volatile private var announcedMs = 0L
    /** The device gets something ready that Muse will say first. The user is not asked to talk before. */
    @Volatile private var preparing = false
    /** The call's own voice is not heard, see [quiet]. */
    @Volatile private var quiet = false
    @Volatile private var quieted = false
    /** Replies that began meanwhile. Their late text is not shown either. */
    private val quietedReplies = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    /** Connected, but the user is not asked to talk yet. The screen still shows the dialing. */
    @Volatile private var awaitingCue = false
    private var replyStarted = false
    @Volatile private var speaking = false
    /** The user stopped the reply, so listen until Muse starts something new. */
    @Volatile private var stopped = false
    @Volatile private var wasAudible = false
    @Volatile private var responseOpen = false
    /** When the sound, the work or a response last changed. */
    @Volatile private var changedAt = 0L
    @Volatile private var shownPhase: CallPhase? = null

    private inline fun updateCall(change: (EchoMuseUiState) -> EchoMuseUiState) {
        _state.update { if (active() && it.callPhase != CallPhase.IDLE) change(it) else it }
    }

    /** The chat reports the end of the work before the reply is heard, so the text stays as long as the work is shown. */
    private fun EchoMuseUiState.inPhase(phase: CallPhase) =
        copy(
            callPhase = phase,
            workText = chatWork ?: if (phase == CallPhase.THINKING) workText else "",
            callPreparing = preparing && phase == CallPhase.THINKING,
            callTalkSince = callTalkSince ?: if (phase in talking) clock() else null,
        )

    private fun ready(transport: String? = null) {
        CallDiagnostics.record("call", if (transport == null) "voice_ready" else "video_ready")
        awaitingCue = !preparing
        connectedAt = clock()
        if (awaitingCue) voice.opens()
        updateCall {
            it.inPhase(if (preparing) resting else CallPhase.CONNECTING).copy(videoTransport = transport ?: it.videoTransport)
        }
        if (awaitingCue) awaitCue(::listen)
    }

    /** Shows on the screen and by a sound that the user can talk, unless Muse already answers someone who did not wait. */
    private fun listen(): Boolean {
        var asked = false
        updateCall {
            asked = it.callPhase == CallPhase.CONNECTING
            if (asked) it.inPhase(resting) else it
        }
        awaitingCue = false
        if (asked) playReady()
        recordPhase()
        return asked
    }

    /** Whether Muse can take part in the call that the screen shows. */
    private val connected get() = awaitingCue || _state.value.callPhase in talking

    private fun showVideoPhase(rms: Int, speaking: Boolean, working: Boolean) {
        updateCall { state ->
            val phase = when {
                speaking -> CallPhase.SPEAKING
                state.callPhase !in talking && !awaitingCue -> state.callPhase
                working -> CallPhase.THINKING
                state.callPhase !in talking -> state.callPhase
                else -> resting
            }
            if (state.micRms == rms && state.callPhase == phase) state
            else state.inPhase(phase).copy(micRms = rms)
        }
        recordPhase()
    }

    /** The device prepares something itself, the call is about to end, or the camera would record the sound. */
    private val workIsSilent get() = preparing || goodbye.pending || _state.value.callCamera != null

    /** Call regularly during the call. The sounds of long work repeat, but not while the user [talks]. */
    fun tickWork(talks: Boolean) {
        // The microphone may be closed, so its levels cannot tell the time.
        val works = working || videoWorkMs != null
        if (active() && (voice.overdue(clock(), works) || speechOverdue(works))) stopWaiting("no_text_in_time")
        workSounds.tick(workIsSilent, talks)
        // No levels arrive while the microphone is closed.
        if (closing && active()) ends(speech.audible || announcing)
    }

    /** Ends the call if the goodbye or the end that Muse asked for is due. Returns whether it did. */
    private fun ends(speaking: Boolean, busy: Boolean = false): Boolean {
        if (!goodbye.ended(speaking, clock(), busy)) return false
        if (goodbye.byMuse) museEnded() else farewell()
        return true
    }

    /** Whether what the microphone hears now can be meant for Muse. */
    private val hearsUser get() = !quiet && !preparing && !announcing && !goodbye.answered

    /**
     * What a voice call hears of the user, word by word. The chat brings the whole line only when the user has finished.
     * It takes the place of these words, so what Muse does not take for a request leaves the screen again.
     */
    fun onUserSpeech(speech: UserSpeech) {
        if (!active() || !connected) return
        // What the user begins after Muse asked to end the call can keep it open. Its text counts even after Muse has answered.
        when (speech) {
            is UserSpeech.Started -> if (hearsUser) goodbye.began(speech.item)
            is UserSpeech.Text -> goodbye.said(speech.item, speech.text)
            else -> Unit
        }
        if (!hearsUser) return
        heardAt = clock()
        val changed = when (speech) {
            is UserSpeech.Started -> {
                userTalks = true
                // Muse also hears words that are too soft for [CallSilence.hear].
                if (!awaitingCue) silenceTimer.speech()
                // The wake word can still be in the first sound. Then the dots would replace the hint, so words must come first.
                // The event's own audio_start_ms does not tell it: it was small again for later utterances.
                heardAt - connectedAt >= OPENING_MS && transcript.hears(speech.item, "")
            }
            is UserSpeech.Words -> transcript.hears(speech.item, sanitizeDisplayText(speech.text), add = true)
            is UserSpeech.Stopped -> {
                userTalks = false
                false
            }
            is UserSpeech.Text -> {
                userTalks = false
                transcript.heard(speech.item, sanitizeDisplayText(speech.text).trim())
            }
        }
        if (changed) showTranscript()
    }

    private fun speechOverdue(works: Boolean): Boolean {
        if (video || !transcript.waits) return false
        val wait = if (userTalks) UserVoice.LONGEST_MS else if (works) UserVoice.WORK_TEXT_MS else UserVoice.TEXT_MS
        return clock() - heardAt >= wait
    }

    /** Shows that the user talks as soon as the microphone hears it. The text arrives much later. */
    private fun hearUser(rms: Int, museSpeaks: Boolean) {
        val listens = !museSpeaks && hearsUser &&
            (awaitingCue || _state.value.callPhase.let { it == CallPhase.LISTENING || it == CallPhase.THINKING })
        if (!listens) {
            voice.pause()
            return
        }
        // The text has arrived since the last level.
        if (voice.talks && !transcript.waits) voice.understood()
        if (!voice.hear(rms, clock(), music = _state.value.music?.playing == true)) return
        CallTimeline.record("user talks after ${voice.soundMs}ms of sound")
        // Video calls tell no items, so the next line of the chat is what the user says now.
        goodbye.began(null)
        if (transcript.waitForText()) showTranscript()
    }

    private fun stopWaiting(reason: String) {
        voice.giveUp()
        userTalks = false
        if (!transcript.stopWaiting()) return
        CallDiagnostics.record(ChatUserLines.OPERATION, reason)
        showTranscript()
    }

    /** Whether a picture should wait a moment for the sound that ends the work. */
    fun holdsPicture() = workSounds.holdsPicture(_state.value.callPhase)

    private fun recordPhase() {
        val state = _state.value
        val phase = state.callPhase
        workSounds.show(phase, state.replyQueued, workIsSilent)
        if (phase == shownPhase) return
        shownPhase = phase
        CallTimeline.record("screen ${phase.name}")
    }

    fun watch(output: VoicePcmSink): VoicePcmSink = speech.watch(output)

    /**
     * While [on], what the call says by itself is neither heard nor shown, so that it cannot take the place of what the device
     * is about to play. Muse can start to speak at once, for example about a message that arrives while the call connects.
     * Returns whether there was anything, whose rest should then be stopped.
     */
    fun quiet(on: Boolean): Boolean {
        val rest = quieted
        quieted = false
        quiet = on
        return !on && rest
    }

    /** Must be the outermost sink. Silence takes the place of the sound, because the library measures the time by it. */
    fun gate(output: VoicePcmSink): VoicePcmSink = object : VoicePcmSink by output {
        override fun writePcm(pcm: ByteArray) = output.writePcm(if (quiet) ByteArray(pcm.size) else pcm)
    }

    private fun drops(responseId: String?): Boolean {
        if (quiet) {
            quieted = true
            responseId?.let(quietedReplies::add)
            return true
        }
        return responseId != null && responseId in quietedReplies
    }

    /** Muse can stay silent while a response is open, so what can be heard decides, not the library's speaking. */
    private fun showVoicePhase(rms: Int? = null) {
        val queued = speech.audible
        val audible = announcing || speech.sounding || wasAudible && queued
        if (audible) replyClock.sound(clock())
        if (audible != wasAudible) {
            wasAudible = audible
            if (!audible) changedAt = clock()
            CallTimeline.record(if (audible) "sound start" else "sound end")
        }
        // Muse is about to speak while a response is open, and finishes the response before it goes off to work.
        // Work that would show only for a moment is left out, and work on the screen stays until the reply is heard.
        val wait = if (responseOpen) REPLY_WAIT_MS else WORK_WAIT_MS
        val lasting = !queued && clock() - changedAt >= wait
        updateCall { state ->
            val phase = when {
                state.callPhase !in talking && !awaitingCue -> state.callPhase
                audible -> CallPhase.SPEAKING
                // The call is about to end, so the user is not asked to talk again.
                goodbye.answered && state.callPhase == CallPhase.SPEAKING -> CallPhase.SPEAKING
                working && !stopped -> if (lasting) CallPhase.THINKING else state.callPhase
                state.callPhase !in talking -> state.callPhase
                speaking && state.callPhase == CallPhase.SPEAKING -> CallPhase.SPEAKING
                else -> resting
            }
            val level = rms ?: state.micRms
            if (state.micRms == level && state.callPhase == phase && state.replyQueued == queued) state
            else state.inPhase(phase).copy(micRms = level, replyQueued = queued)
        }
        recordPhase()
    }

    /** Reads the captions inside the update, so that the two connections cannot bring back older ones. */
    private fun showTranscript(change: (EchoMuseUiState) -> EchoMuseUiState = { it }) {
        updateCall {
            val shown = transcript.snapshot()
            change(it).copy(
                transcriptText = shown.text, transcriptUserParts = shown.userParts, transcriptReactions = shown.reactions,
                transcriptWaiting = shown.waiting,
            )
        }
        if (transcript.takeNewReaction()) reactionShown()
    }

    /** What the user said in a voice call. It arrives from the chat, not from the call. */
    fun onUserLine(line: UserLine) {
        if (!active() || _state.value.callPhase == CallPhase.IDLE) return
        // A line from before the connection can belong to an earlier call.
        if (connected) hearGoodbye(line)
        CallDiagnostics.record(ChatUserLines.OPERATION, transcript.user(line, clock()))
        showTranscript()
    }

    private fun hearGoodbye(line: UserLine) {
        if (goodbye.heard(line.text, clock())) CallDiagnostics.record("call", "farewell_heard")
    }

    /** Ends the call after Muse's next words. With [byMuse], Muse wants to end it itself and it waits while Muse works. */
    fun leave(byMuse: Boolean = false) = goodbye.leave(clock(), byMuse)

    /**
     * Muse has said its last words in a call in which the microphone stays closed. The screen keeps them, and the call ends
     * [CallFarewell.LINGER_MS] later by [tickWork]. Call it before the end of [announcing].
     */
    fun spokeLast() {
        goodbye.spoke(clock())
        closing = true
    }

    /** What the user said in a video call. */
    fun onVideoUserLine(line: UserLine) {
        // A new subscription could repeat messages from before the call.
        if (!active() || !connected) return
        hearGoodbye(line)
        // Video calls do not report turns, so the captions keep the order of the chat.
        transcript.turnStarted(clock())
        CallDiagnostics.record(ChatUserLines.OPERATION, transcript.user(line, clock()))
        transcript.turnEnded()
        showTranscript()
    }

    /** Whether the chat says that Muse is working. Video calls do not report it themselves. */
    fun onVideoWorking(working: Boolean) {
        if (working == (videoWorkMs != null)) return
        CallTimeline.record(if (working) "working on" else "working off")
        if (!working) videoWorkEndMs = clock()
        videoWorkMs = if (working) clock() else null
    }

    /** What Muse is doing according to the chat, empty if it does not say, or null while it does not work. */
    fun onChatWork(text: String?) {
        if (text == chatWork) return
        chatWork = text
        updateCall { it.inPhase(it.callPhase) }
    }

    /** Muse gave an emoji to what the user said. */
    fun onReaction(emoji: String) {
        if (!active() || !connected) return
        // In a video call, everything comes in the order of the chat.
        transcript.react(emoji, latest = video, clock())
        showTranscript()
    }

    /** Muse chose an emoji for what the user said, see [MuseReactions]. */
    fun onChosenReaction(emoji: String) {
        if (!active() || !connected) throw MuseReactions.noCall()
        // The emoji of ending the call comes by itself, and nothing should hold the end.
        if (goodbye.pending) throw MuseReactions.goodbye()
        transcript.choose(emoji, latest = video, clock())
        showTranscript()
    }

    /** What Muse replied in a video call. The text can arrive at another time than the voice. */
    fun onVideoReplyLine(line: ReplyLine) {
        if (!active() || !connected || video && drops(line.id)) return
        videoReplyOpen = !line.done
        if (line.done) {
            silenceTimer.reply(line.text)
            replyClock.ending(clock())
        }
        transcript.update(line.id, line.text, final = true, clock())
        showTranscript()
        museWords(line.text)
    }

    private val resting get() = if (preparing) CallPhase.THINKING else CallPhase.LISTENING

    fun preparing(on: Boolean) {
        if (preparing == on) return
        preparing = on
        if (on) stopWaiting("not_listening")
        // Before the connection, only [ready] may end the dialing. Muse may be speaking already when this ends.
        updateCall { if (if (on) it.callPhase in talking else it.callPhase == CallPhase.THINKING) it.inPhase(resting).copy(micRms = 0) else it }
    }

    /** Muse speaks first, from before the connection until the ready sound. Unlike [preparing], it includes the words themselves. */
    fun opening(on: Boolean) = updateCall { it.copy(museOpens = on) }

    /** Call when such a sound begins or ends. The microphone is closed meanwhile, so no levels arrive that would show it. */
    fun announcing(on: Boolean) {
        announcing = on
        if (!on) announcedMs = clock()
        // What was prepared is heard now. The screen goes straight to it.
        if (on) preparing = false
        if (on) stopWaiting("not_listening")
        // The call is about to end, so the user is not asked to talk again.
        updateCall { it.inPhase(if (on || goodbye.answered) CallPhase.SPEAKING else CallPhase.LISTENING).copy(micRms = 0) }
        recordPhase()
    }

    /** What Muse says outside the sound of the call. */
    fun onAnnouncement(line: ReplyLine) {
        if (!active() || !connected) return
        transcript.update(line.id, line.text, final = true, clock())
        showTranscript()
        museWords(line.text)
    }

    /** Removes only [seen], because a new picture can arrive on another connection meanwhile. */
    private fun removePicture(seen: Drawable?) {
        // The next picture replaces this one, without showing the usual layout in between.
        if (pictureLoading()) {
            CallDiagnostics.record(PICTURE, "held")
            return
        }
        var removed = false
        updateCall {
            // The card for calling somebody covers it and leads back to it.
            removed = it.dial == null && it.callPicture != null && (it.callPicture === seen || pictureTurns.follows(it.callPicture))
            if (removed) it.copy(callPicture = null) else it
        }
        if (!removed) return
        CallDiagnostics.record(PICTURE, "removed")
        pictureRemoved()
    }

    /** How long the call screen should still stay when the call itself is over, so that it does not vanish with the last word. */
    fun lingerMs(): Long {
        if (announcing) return CallFarewell.LINGER_MS
        return (maxOf(speech.lastSoundMs, videoSpokeMs, announcedMs) + CallFarewell.LINGER_MS - clock()).coerceAtLeast(0)
    }

    /** How far Muse is with its reply. A video call tells nothing about the sound to come. */
    fun progress(): ReplyProgress {
        val left = if (video || responseOpen) null else speech.leftMs
        return replyClock.progress(clock(), left, _state.value.callPhase == CallPhase.THINKING)
    }

    /** Changes to another picture of the same reply. The reply that removes the first one also removes this one. */
    fun nextPicture(shown: Drawable, next: Drawable): Boolean {
        if (_state.value.callPicture !== shown) return false
        pictureTurns.follow(next)
        var changed = false
        updateCall {
            changed = it.callPicture === shown
            if (changed) it.copy(callPicture = next, callPictureFromChat = true) else it
        }
        return changed
    }

    private fun noticePicture(): Drawable? {
        val current = _state.value
        pictureTurns.notice(current.callPicture, current.callPictureFromChat)
        return current.callPicture
    }

    fun onVoice(ev: VoiceCallEvent) {
        if (!active() || _state.value.callPhase == CallPhase.IDLE) return
        val picture = noticePicture()
        var rms: Int? = null
        when (ev) {
            is VoiceCallEvent.Ready -> ready()
            is VoiceCallEvent.WorkingChanged -> {
                CallTimeline.record(if (ev.working) "working on" else "working off")
                working = ev.working
                val turn = pictureTurns.turnAt(clock()).number
                pictureTurns.working(ev.working)
                if (pictureTurns.turnAt(clock()).number != turn) {
                    replyStarted = false
                    CallDiagnostics.record("call", "turn_started")
                    if (transcript.turnStarted(clock())) CallDiagnostics.record(ChatUserLines.OPERATION, "shown")
                    showTranscript()
                }
                if (!ev.working) transcript.turnEnded()
                changedAt = clock()
                stopped = false
            }
            is VoiceCallEvent.TranscriptDelta -> if (!drops(ev.responseId)) {
                val text = transcript.update(ev.responseId, sanitizeDisplayText(ev.text), final = false, clock())
                silenceTimer.reply(text.takeLast(32))
                if (pictureTurns.voiceReply()) removePicture(picture)
                if (!replyStarted) CallDiagnostics.record("call", "reply_started")
                replyStarted = true
                showTranscript()
                museWords(text)
            }
            is VoiceCallEvent.TranscriptDone -> if (!drops(ev.responseId)) {
                val cleaned = sanitizeDisplayText(ev.text)
                if (cleaned.isNotEmpty()) {
                    silenceTimer.reply(cleaned)
                    transcript.update(ev.responseId, cleaned, final = true, clock())
                    showTranscript()
                    museWords(cleaned)
                }
            }
            is VoiceCallEvent.AudioLevel -> {
                // Levels keep arriving during the whole call, so they also notice when the sound ends.
                speaking = ev.speaking
                rms = ev.micRms
                silenceTimer.hear(ev.micRms, clock())
                // Muse can end the call itself, too, but works on something first at times.
                // The library's speaking also goes on for a moment after the last sound.
                if (ends(speech.audible || announcing || ev.speaking && responseOpen, busy = working || responseOpen)) return
            }
            is VoiceCallEvent.AudioChunk -> if (!drops(null) && speech.accept(ev.pcm)) stopped = false
            is VoiceCallEvent.PlaybackFlushed -> {
                CallTimeline.record("reply stopped")
                stopped = true
                speaking = false
            }
            is VoiceCallEvent.ResponseStarted -> {
                CallTimeline.record("response start")
                stopped = false
                responseOpen = true
                changedAt = clock()
            }
            is VoiceCallEvent.ResponseDone -> {
                CallTimeline.record("response done")
                responseOpen = false
                changedAt = clock()
            }
            // Muse does not take what it heard for something the user said.
            VoiceCallEvent.InputSuppressed -> stopWaiting("suppressed")
        }
        showVoicePhase(rms)
    }

    fun onVideo(ev: VideoCallEvent) {
        if (!active() || _state.value.callPhase == CallPhase.IDLE) return
        val picture = noticePicture()
        when (ev) {
            is VideoCallEvent.Connected -> {
                video = true
                ready(ev.transport)
            }
            is VideoCallEvent.VideoFrame -> updateCall {
                if (it.liveVideoWidth == ev.width && it.liveVideoHeight == ev.height) it
                else it.copy(liveVideoWidth = ev.width, liveVideoHeight = ev.height)
            }
            is VideoCallEvent.AudioLevel -> {
                val speaking = ev.speaking && !drops(null)
                silenceTimer.hear(ev.micRms, clock())
                // The SDK reports speech until about 1 s after the last sound, which covers the short pauses.
                // A longer pause inside an unfinished reply still looks like its end.
                // Microphone levels keep arriving during the pause and end the hold.
                val now = clock()
                if (ends(speaking || announcing, busy = videoWorkMs != null || videoReplyOpen)) return
                if (speaking) replyClock.sound(now)
                if (speaking && pictureTurns.videoReply(now)) removePicture(picture)
                if (speaking || announcing) videoSpokeMs = now
                else if (_state.value.callPhase == CallPhase.SPEAKING && (goodbye.answered || videoReplyOpen && now - videoSpokeMs < VIDEO_OPEN_PAUSE_MS)) return
                // Muse also counts as working just before a quick reply.
                // The work ends before the reply to it is heard, so work on the screen stays for a moment.
                val working = videoWorkMs?.let { now - it >= REPLY_WAIT_MS }
                    ?: (_state.value.callPhase == CallPhase.THINKING && now - videoWorkEndMs < VIDEO_REPLY_WAIT_MS)
                showVideoPhase(ev.micRms, speaking || announcing, working)
                hearUser(ev.micRms, ev.speaking)
            }
        }
    }

    companion object {
        const val PICTURE = "call.picture"
        /** The sound from before the connection is sent first. What the user said 2.7 s after the connection was reported at once. */
        private const val OPENING_MS = 1_500L
        private val talking = setOf(CallPhase.LISTENING, CallPhase.THINKING, CallPhase.SPEAKING)
        /** Pauses inside a reply took up to 1.5 s. */
        private const val VIDEO_OPEN_PAUSE_MS = 3_000L
        /** A reply was heard 1.2 s after the work for it had ended. */
        private const val VIDEO_REPLY_WAIT_MS = 3_000L
        /** The first sound came up to 1.35 s after a response started, and pauses inside one took up to 0.45 s. */
        private const val REPLY_WAIT_MS = 2_000L
        private const val WORK_WAIT_MS = 500L
    }
}

/** The captions of a call, oldest first. Muse's replies and the user's lines arrive on different connections. */
internal class CallTranscript {
    private class Entry(val key: String, val user: Boolean, var text: String) {
        var reaction: String? = null
        /** Muse chose [reaction] itself. The emoji of its work does not replace it. */
        var chosen = false
        val shown get() = reaction?.let { "$text$REACTION_GAP$it" } ?: text
    }
    /** What the user is still saying is one of the [userParts]. [waiting] is not, because nothing is known of it. */
    data class Snapshot(val text: String, val userParts: List<IntRange>, val reactions: List<IntRange>, val waiting: IntRange? = null)

    private val entries = mutableListOf<Entry>()
    private var anonymous = 0L
    /** Where the first reply of the current turn is, or null before it. */
    private var turnReply: Entry? = null
    private var turnHasUser = false
    private var turnOpen = false
    private var begun = false
    /** What arrived before the first turn, with the time. */
    private var held: Pair<UserLine, Long>? = null
    /** A reaction that arrived before the line it belongs to. */
    private class Early(val emoji: String, val chosen: Boolean, val atMs: Long)
    private var early: Early? = null
    private var newReaction = false
    /** What the user says that the chat has not brought yet, in the order of its beginning. */
    private class Heard(val item: String) {
        var text = ""
        /** The user has finished it. */
        var complete = false
    }
    private val awaited = mutableListOf<Heard>()
    /** What the chat has brought, or what is not to come any more. Late words of it are not shown again. */
    private val settled = ArrayDeque<String>()
    /** The user talks, and the line of the chat is still to come. */
    val waits @Synchronized get() = awaited.isNotEmpty()
    /** The last entry when the user began to talk, or null if there was none. */
    private var waitsAfter: Entry? = null

    /** The text of the user will appear below everything that is there now. Returns whether that is new. */
    @Synchronized
    fun waitForText() = !waits && hears("", "")

    /** The user begins to say [item], or says [text]. With [add], that is only the next piece. Returns whether that changes the captions. */
    @Synchronized
    fun hears(item: String, text: String, add: Boolean = false): Boolean {
        if (item in settled) return false
        val known = awaited.find { it.item == item }
        val heard = known ?: Heard(item).also {
            if (!waits) waitsAfter = entries.lastOrNull()
            awaited += it
        }
        val before = heard.text
        heard.text = (if (add) before + text else text).takeLast(MAX_CHARS)
        return known == null || heard.text != before
    }

    /** The user has finished [item]. Without a [text], there was nothing to understand. */
    @Synchronized
    fun heard(item: String, text: String): Boolean {
        if (text.isEmpty()) return settle(awaited.filter { it.item == item })
        val changed = hears(item, text)
        awaited.find { it.item == item }?.complete = true
        return changed
    }

    /** Returns whether it was still waiting. */
    @Synchronized
    fun stopWaiting() = settle(awaited.toList())

    private fun settle(items: List<Heard>): Boolean {
        awaited -= items.toSet()
        // Without a name, the next one could not be told from it.
        items.filter { it.item.isNotEmpty() }.forEach { settled.addLast(it.item) }
        while (settled.size > MAX_SETTLED) settled.removeFirst()
        if (!waits) waitsAfter = null
        return items.isNotEmpty()
    }

    /** Where the awaited text belongs. The entry before it may have left the captions. */
    private fun waitingAt() = entries.indexOf(waitsAfter) + 1

    /** Call when Muse starts to work on what the user said. */
    @Synchronized
    fun turnStarted(nowMs: Long): Boolean {
        turnReply = null
        turnOpen = true
        // The text of the user usually arrives just before the turn it starts.
        turnHasUser = entries.lastOrNull()?.user == true
        return begin(nowMs)
    }

    /** Call when Muse has finished the turn. What the user says from now on belongs to the next one. */
    @Synchronized
    fun turnEnded() {
        turnOpen = false
        early = null
    }

    /** Returns true if a held line is shown now. */
    private fun begin(nowMs: Long): Boolean {
        if (begun) return false
        begun = true
        val (line, atMs) = held ?: return false
        held = null
        if (nowMs - atMs > HOLD_MS) return false
        addUser(line, nowMs)
        return true
    }

    /** Returns the text of this reply so far. */
    @Synchronized
    fun update(id: String?, text: String, final: Boolean, nowMs: Long = 0L): String {
        begin(nowMs)
        val key = id?.let { "id:$it" } ?: "anonymous:$anonymous"
        val entry = entries.find { it.key == key } ?: Entry(key, user = false, text = "").also {
            entries.add(it)
            if (turnReply == null) turnReply = it
        }
        entry.text = (if (final) text else entry.text + text).takeLast(MAX_CHARS)
        if (id == null && final) anonymous++
        trim()
        return entry.text
    }

    /** Returns the diagnostic event that tells what happened to the line. */
    @Synchronized
    fun user(line: UserLine, nowMs: Long): String {
        if (!begun) {
            // A new subscription could repeat messages from before the call.
            held = line to nowMs
            return "held"
        }
        return if (addUser(line, nowMs)) "shown_late" else "shown"
    }

    /** Returns true if the line was put before a reply that is already on the screen. */
    private fun addUser(line: UserLine, nowMs: Long): Boolean {
        val key = "user:${line.id}"
        entries.find { it.key == key }?.let {
            it.text = line.text
            trim()
            return false
        }
        // The text of the user can also arrive after the reply to it has begun.
        val late = if (!turnOpen || turnHasUser) -1 else entries.indexOf(turnReply)
        val entry = Entry(key, user = true, text = line.text)
        early?.let { if (nowMs - it.atMs <= HOLD_MS) entry.give(it.emoji, it.chosen) }
        early = null
        when {
            // It belongs to a reply from before the user began to talk again.
            late >= 0 && !(waits && waitingAt() <= late) -> entries.add(late, entry)
            waits -> {
                entries.add(waitingAt(), entry)
                // The user may already say the next thing, which goes on below this line.
                settle(awaited.firstOrNull { it.complete }?.let(::listOf) ?: awaited.toList())
                if (waits) waitsAfter = entry
            }
            else -> entries.add(entry)
        }
        turnHasUser = true
        trim()
        return late >= 0
    }

    /** Puts [emoji] after what the user said in this turn, or with [latest] after the last line of the user. */
    @Synchronized
    fun react(emoji: String, latest: Boolean, nowMs: Long) {
        val known = latest || turnOpen && turnHasUser || entries.lastOrNull()?.user == true
        val entry = if (known) entries.lastOrNull { it.user } else null
        if (entry != null) entry.give(emoji, chosen = false)
        else if (early?.let { it.chosen && nowMs - it.atMs <= HOLD_MS } != true) early = Early(emoji, chosen = false, nowMs)
    }

    /**
     * Like [react] for an emoji that Muse chose. It can arrive after the reply has begun or even ended,
     * and then still belongs to the last line of the user.
     */
    @Synchronized
    fun choose(emoji: String, latest: Boolean, nowMs: Long) {
        // The text of the user is still to come if a turn has none yet.
        val missing = !latest && turnOpen && !turnHasUser && entries.lastOrNull()?.user != true
        val entry = if (missing) null else entries.lastOrNull { it.user }
        if (entry != null) entry.give(emoji, chosen = true) else early = Early(emoji, chosen = true, nowMs)
    }

    private fun Entry.give(emoji: String, chosen: Boolean) {
        if (this.chosen && !chosen) return
        this.chosen = chosen
        if (reaction == null) newReaction = true
        reaction = emoji
    }

    /** Whether a line got its first emoji since the last call. Another emoji for the same line does not count. */
    @Synchronized
    fun takeNewReaction() = newReaction.also { newReaction = false }

    private fun trim() {
        while (entries.size > 1 && entries.drop(1).sumOf { it.shown.length + SEPARATOR.length } >= MAX_CHARS) entries.removeAt(0)
    }

    @Synchronized
    fun snapshot(): Snapshot {
        val words = awaited.filter { it.text.isNotBlank() }.map { Entry("heard:${it.item}", user = true, text = it.text.trim()) }
        val waiting = if (awaited.any { it.text.isBlank() }) Entry("waiting", user = true, text = WAITING) else null
        val entries = if (!waits) entries else entries.toMutableList().apply { addAll(waitingAt(), words + listOfNotNull(waiting)) }
        var waitingPart: IntRange? = null
        val full = entries.joinToString(SEPARATOR) { it.shown }
        val cut = maxOf(0, full.length - MAX_CHARS)
        var start = -cut
        val parts = mutableListOf<IntRange>()
        val reactions = mutableListOf<IntRange>()
        for (entry in entries) {
            val end = start + entry.text.length
            val shownEnd = start + entry.shown.length
            if (entry === waiting) {
                if (start >= 0) waitingPart = start until end
            } else if (entry.user && end > 0) parts.add(maxOf(0, start) until end)
            entry.reaction?.let { if (shownEnd - it.length >= 0) reactions.add(shownEnd - it.length until shownEnd) }
            start = shownEnd + SEPARATOR.length
        }
        return Snapshot(full.substring(cut), parts, reactions, waitingPart)
    }

    private companion object {
        const val MAX_CHARS = 2400
        const val SEPARATOR = "\n\n"
        const val WAITING = "\u2026"
        /** Does not break, so that the emoji never stands alone on a line. */
        const val REACTION_GAP = "\u00a0"
        const val HOLD_MS = 5_000L
        const val MAX_SETTLED = 32
    }
}

internal fun sanitizeDisplayText(raw: String): String =
    buildString(raw.length) {
        for (ch in raw) {
            if (ch == '\n' || ch == '\t' || ch.code >= 0x20) append(ch)
        }
    }
