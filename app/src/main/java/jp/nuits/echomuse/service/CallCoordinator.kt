package jp.nuits.echomuse.service

import android.graphics.drawable.Drawable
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
    /** Whether a picture that will take the place of the shown one is loading. */
    private val pictureLoading: () -> Boolean = { false },
    /** The user said goodbye in a video call and Muse has answered. */
    private val farewell: () -> Unit = {},
    /** An emoji appeared after what the user said. */
    private val reactionShown: () -> Unit = {},
    /** Told what Muse has said so far in a reply. */
    private val museWords: (String) -> Unit = {},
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
    private val replyClock = ReplyClock()
    @Volatile private var video = false
    private val speech = SpeechTrack(clock)
    @Volatile private var working = false
    /** What Muse is doing according to the chat, or null while it does not work there. */
    @Volatile private var chatWork: String? = null
    /** The device itself plays something that Muse says. */
    @Volatile private var announcing = false
    /** The device gets something ready that Muse will say first. The user is not asked to talk before. */
    @Volatile private var preparing = false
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
        copy(callPhase = phase, workText = chatWork ?: if (phase == CallPhase.THINKING) workText else "")

    private fun ready(transport: String? = null) {
        CallDiagnostics.record("call", if (transport == null) "voice_ready" else "video_ready")
        if (!preparing) playReady()
        updateCall { it.inPhase(resting).copy(videoTransport = transport ?: it.videoTransport) }
    }

    private fun showVideoPhase(rms: Int, speaking: Boolean, working: Boolean) {
        updateCall { state ->
            val phase = when {
                speaking -> CallPhase.SPEAKING
                state.callPhase !in talking -> state.callPhase
                working -> CallPhase.THINKING
                else -> resting
            }
            if (state.micRms == rms && state.callPhase == phase) state
            else state.inPhase(phase).copy(micRms = rms)
        }
        recordPhase()
    }

    private fun recordPhase() {
        val phase = _state.value.callPhase
        if (phase == shownPhase) return
        shownPhase = phase
        CallTimeline.record("screen ${phase.name}")
    }

    fun watch(output: VoicePcmSink): VoicePcmSink = speech.watch(output)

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
                state.callPhase == CallPhase.CONNECTING || state.callPhase == CallPhase.WAKING_VM -> state.callPhase
                audible -> CallPhase.SPEAKING
                working && !stopped -> if (lasting) CallPhase.THINKING else state.callPhase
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
            change(it).copy(transcriptText = shown.text, transcriptUserParts = shown.userParts, transcriptReactions = shown.reactions)
        }
        if (transcript.takeNewReaction()) reactionShown()
    }

    /** What the user said in a voice call. It arrives from the chat, not from the call. */
    fun onUserLine(line: UserLine) {
        if (!active() || _state.value.callPhase == CallPhase.IDLE) return
        CallDiagnostics.record(ChatUserLines.OPERATION, transcript.user(line, clock()))
        showTranscript()
    }

    /** What the user said in a video call. It also tells when the call can end. */
    fun onVideoUserLine(line: UserLine) {
        // A new subscription could repeat messages from before the call.
        if (!active() || _state.value.callPhase !in talking) return
        if (goodbye.heard(line.text, clock())) CallDiagnostics.record("call", "farewell_heard")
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
        if (!active() || _state.value.callPhase !in talking) return
        // In a video call, everything comes in the order of the chat.
        transcript.react(emoji, latest = video, clock())
        showTranscript()
    }

    /** Call often. The levels of the sound arrive during the whole call. */
    private fun fillReaction() {
        if (!transcript.fill(clock())) return
        CallDiagnostics.record(MuseReactions.COMMAND, "filled")
        showTranscript()
    }

    /** Muse chose an emoji for what the user said, see [MuseReactions]. */
    fun onChosenReaction(emoji: String) {
        if (!active() || _state.value.callPhase !in talking) throw MuseReactions.noCall()
        transcript.choose(emoji, latest = video, clock())
        showTranscript()
    }

    /** What Muse replied in a video call. The text can arrive at another time than the voice. */
    fun onVideoReplyLine(line: ReplyLine) {
        if (!active() || _state.value.callPhase !in talking) return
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
        // Before the connection, only [ready] may end the dialing.
        updateCall { if (it.callPhase in talking) it.inPhase(resting).copy(micRms = 0) else it }
    }

    /** Call when such a sound begins or ends. The microphone is closed meanwhile, so no levels arrive that would show it. */
    fun announcing(on: Boolean) {
        announcing = on
        updateCall { it.inPhase(if (on) CallPhase.SPEAKING else CallPhase.LISTENING).copy(micRms = 0) }
    }

    /** What Muse says outside the sound of the call. */
    fun onAnnouncement(line: ReplyLine) {
        if (!active() || _state.value.callPhase !in talking) return
        transcript.update(line.id, line.text, final = true, clock())
        showTranscript()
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
            removed = it.callPicture != null && (it.callPicture === seen || pictureTurns.follows(it.callPicture))
            if (removed) it.copy(callPicture = null) else it
        }
        if (!removed) return
        CallDiagnostics.record(PICTURE, "removed")
        pictureRemoved()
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
            is VoiceCallEvent.TranscriptDelta -> {
                val text = transcript.update(ev.responseId, sanitizeDisplayText(ev.text), final = false, clock())
                silenceTimer.reply(text.takeLast(32))
                if (pictureTurns.voiceReply()) removePicture(picture)
                if (!replyStarted) CallDiagnostics.record("call", "reply_started")
                replyStarted = true
                showTranscript()
                museWords(text)
            }
            is VoiceCallEvent.TranscriptDone -> {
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
                fillReaction()
            }
            is VoiceCallEvent.AudioChunk -> if (speech.accept(ev.pcm)) stopped = false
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
            VoiceCallEvent.InputSuppressed -> Unit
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
                // Video calls only report loudness, so a pause between sentences looks like the end of the reply.
                // Microphone levels keep arriving during the pause and end the hold.
                val now = clock()
                fillReaction()
                if (goodbye.ended(ev.micRms, ev.speaking || announcing, now)) {
                    farewell()
                    return
                }
                if (ev.speaking) replyClock.sound(now)
                if (ev.speaking && pictureTurns.videoReply(now)) removePicture(picture)
                val pause = if (videoReplyOpen) VIDEO_OPEN_PAUSE_MS else VIDEO_PAUSE_MS
                if (ev.speaking || announcing) videoSpokeMs = now
                else if (_state.value.callPhase == CallPhase.SPEAKING && now - videoSpokeMs < pause) return
                // Muse also counts as working just before a quick reply.
                // The work ends before the reply to it is heard, so work on the screen stays for a moment.
                val working = videoWorkMs?.let { now - it >= REPLY_WAIT_MS }
                    ?: (_state.value.callPhase == CallPhase.THINKING && now - videoWorkEndMs < VIDEO_REPLY_WAIT_MS)
                showVideoPhase(ev.micRms, ev.speaking || announcing, working)
            }
        }
    }

    companion object {
        const val PICTURE = "call.picture"
        private val talking = setOf(CallPhase.LISTENING, CallPhase.THINKING, CallPhase.SPEAKING)
        private const val VIDEO_PAUSE_MS = 1_000L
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
    /** Who gave an emoji. A later one here replaces an earlier one, never the other way round. */
    private enum class Giver { APP, WORK, MUSE }
    private class Entry(val key: String, val user: Boolean, var text: String, val atMs: Long = 0L) {
        var reaction: String? = null
        var giver = Giver.APP
        /** Whether [fill] has looked at this line. */
        var considered = false
        val shown get() = reaction?.let { "$text$REACTION_GAP$it" } ?: text
    }
    data class Snapshot(val text: String, val userParts: List<IntRange>, val reactions: List<IntRange>)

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
    private class Early(val emoji: String, val giver: Giver, val atMs: Long)
    private var early: Early? = null
    private var newReaction = false
    /** How many emojis came from the app. */
    private var filled = 0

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
        val entry = Entry(key, user = true, text = line.text, atMs = nowMs)
        early?.let { if (nowMs - it.atMs <= HOLD_MS) entry.give(it.emoji, it.giver) }
        early = null
        if (late >= 0) entries.add(late, entry) else entries.add(entry)
        turnHasUser = true
        trim()
        return late >= 0
    }

    /** Puts [emoji] after what the user said in this turn, or with [latest] after the last line of the user. */
    @Synchronized
    fun react(emoji: String, latest: Boolean, nowMs: Long) {
        val known = latest || turnOpen && turnHasUser || entries.lastOrNull()?.user == true
        val entry = if (known) entries.lastOrNull { it.user } else null
        if (entry != null) entry.give(emoji, Giver.WORK)
        else if (early?.let { it.giver == Giver.MUSE && nowMs - it.atMs <= HOLD_MS } != true) early = Early(emoji, Giver.WORK, nowMs)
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
        if (entry != null) entry.give(emoji, Giver.MUSE) else early = Early(emoji, Giver.MUSE, nowMs)
    }

    /** Gives the last line of the user an emoji of the app if Muse has given none for a while. Returns true if it did. */
    @Synchronized
    fun fill(nowMs: Long): Boolean {
        val lines = entries.filter { it.user }
        val entry = lines.lastOrNull() ?: return false
        if (entry.considered || entry.reaction != null || nowMs - entry.atMs < FILL_MS) return false
        entry.considered = true
        val before = lines.getOrNull(lines.size - 2)
        val emoji = SpareReactions.pick(entry.text, bare = before == null || before.reaction == null, number = filled) ?: return false
        filled++
        entry.give(emoji, Giver.APP)
        return true
    }

    private fun Entry.give(emoji: String, giver: Giver) {
        if (reaction != null && giver < this.giver) return
        this.giver = giver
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
        val full = entries.joinToString(SEPARATOR) { it.shown }
        val cut = maxOf(0, full.length - MAX_CHARS)
        var start = -cut
        val parts = mutableListOf<IntRange>()
        val reactions = mutableListOf<IntRange>()
        for (entry in entries) {
            val end = start + entry.text.length
            val shownEnd = start + entry.shown.length
            if (entry.user && end > 0) parts.add(maxOf(0, start) until end)
            entry.reaction?.let { if (shownEnd - it.length >= 0) reactions.add(shownEnd - it.length until shownEnd) }
            start = shownEnd + SEPARATOR.length
        }
        return Snapshot(full.substring(cut), parts, reactions)
    }

    private companion object {
        const val MAX_CHARS = 2400
        const val SEPARATOR = "\n\n"
        /** Does not break, so that the emoji never stands alone on a line. */
        const val REACTION_GAP = "\u00a0"
        const val HOLD_MS = 5_000L
        /** Muse's own emoji usually arrives earlier. */
        const val FILL_MS = 3_000L
    }
}

internal fun sanitizeDisplayText(raw: String): String =
    buildString(raw.length) {
        for (ch in raw) {
            if (ch == '\n' || ch == '\t' || ch.code >= 0x20) append(ch)
        }
    }
