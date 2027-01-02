package jp.nuits.echomuse.service

import android.util.Log
import java.time.Instant

internal object CallDiagnostics {
    const val BACKGROUND = "avatar.background"
    private val recent = ArrayDeque<String>()
    private val shapes = ArrayDeque<String>()
    private const val MAX_RESULTS = 200
    private const val MAX_SHAPE = 1_500
    private val httpStatus = Regex("http_\\d{3}")
    private val operations = MediaControls.descriptions.keys + KeptSlides.COMMANDS + KeptPhotos.COMMANDS + setOf(
        PhoneSpeaker.STATUS, PhoneSpeaker.SET,
        "control", "call", "device.guide", "echo_muse.audio.get_volume", "echo_muse.audio.set_volume", "echo_muse.display.set_brightness", "echo_muse.display.card", CallCard.COMMAND, Slides.SHOW, Slides.GUIDE, "echo_muse.health", "sound.play", MusePictures.COMMAND, MusePictures.URL_COMMAND, MusePictures.CAPTION_COMMAND,
        "echo_muse.chat.list", "echo_muse.chat.current", "echo_muse.chat.switch", "echo_muse.chat.create", DeviceScreen.COMMAND, "unknown", "chat.events", "chat.work",
        ChatPictures.OPERATION, ChatUserLines.OPERATION, ChatReplyLines.OPERATION, CallCoordinator.PICTURE,
        NoticeAnnouncer.OPERATION, NoticeOffer.OPERATION, "notice.picture", UnreadNotices.LIST, UnreadNotices.MARK_READ, UnreadNotices.LATER, AutoCalls.STATUS, AutoCalls.SET, MuseCalls.START, MuseEnd.COMMAND, CallReport.OPERATION, ContinuedTalks.HAND_OVER, ContinuedTalks.READ, ContinuedTalks.OPERATION, DeviceLog.COMMAND, NightMode.STATUS, NightMode.SET,
        StandbyMotions.COMMAND, BACKGROUND, MuseCamera.CAPTURE, MuseCamera.RECORD, RoomSensors.COMMAND, RoomHistory.COMMAND, IphoneCards.COMMAND, IphoneHistory.COMMAND, NumberCheck.COMMAND, CallPreparer.COMMAND, MuseReactions.COMMAND,
        Disasters.OPERATION, EarlyWarnings.OPERATION, Disasters.SHOW, Disasters.HISTORY, Disasters.WEATHER, Disasters.NEWS, CardArrival.OPERATION, RainScreen.COMMAND, RainRadar.OPERATION, StandbyDeck.OPERATION, SqliteDisasterStore.OPERATION, SlideStore.OPERATION, AxisLink.OPERATION, BriefingOpening.OPERATION, ToolNews.OPERATION, StartSound.OPERATION, NoticeVoice.OPERATION, StartSound.SCREEN,
    )
    private val events = setOf(
        "registered", "wake", "manual", "muse", "briefing", "notice", "voice_ready", "video_ready", "no_speech", "idle_timeout",
        "user_hangup", "back_button", "remote_stop", "remote_end", "overall_timeout", "input_overflow",
        "farewell", "completed", "farewell_heard", "muse_end",
        "received", "started", "dropped", "ok", "failed", "timeout", "cancelled", "invalid_params",
        "unsupported", "busy", "unpaired", "disconnected", "invalid_chats", "invalid_name", "unknown_chat",
        "duplicate_chat", "confirmation_required", "create_unconfirmed", "vm_changed", "storage_error",
        "bad_params", "map_received", "too_many", "used_up", "not_pinned", "no_call", "invalid_slide", "not_redrawn", "goodbye", "call_ended", "not_found", "download_failed", "too_large", "not_image", "limit",
        "blocked_address", "no_image", "skipped", "reordered", "landscape", "portrait", "square",
        "silent", "closed", "turn_started", "reply_started", "no_text", "updated", "shown", "shown_late", "held", "removed",
        "requested", "not_sent", "not_delivered", "not_requested", "rejected", "disabled", "storage_low", "unavailable",
        "limit_asked", "limit_over", "limit_unknown", "rejected_format", "rejected_codec", "rejected_shape", "rejected_length", "rejected_background",
        "rejected_character", "rejected_bottom", "rejected_loop",
        "permission_required", "permission_pending", "no_active_media_session",
        "white", "black", "neither", "approval", "no_answer", "damaged", "no_region",
        "camera_off", "remote_off", "call_started", "warning", "no_camera", "camera_failed", "not_visible", "stopped", "upload_failed",
        "played", "repeated", "cached", "not_quiet", "night_mode", "not_ready", "with_sound", "without_sound", "setup", "touched",
    )

    internal fun message(operation: String, event: String): String? {
        if (operation !in operations) return null
        return "$operation " + if (event in events || httpStatus.matches(event)) event else "other"
    }

    fun record(operation: String, event: String) = record(operation, event, "")

    @Synchronized
    private fun record(operation: String, event: String, detail: String) {
        val message = (message(operation, event) ?: return) + detail
        if (recent.size == MAX_RESULTS) recent.removeFirst()
        recent.addLast("${Instant.now()} $message")
        Log.i("EchoMuseChat", message)
    }

    /** The same with the time since [start], a value of [System.nanoTime]. */
    fun took(operation: String, event: String, start: Long) = record(operation, event, " ${(System.nanoTime() - start) / 1_000_000} ms")

    /** Records how a chat event names pictures. [shape] must contain field names and value types only. */
    @Synchronized
    fun shape(shape: String) {
        val line = "chat.shape " + shape.filter { it.isLetterOrDigit() || it in " _:,{}[]" }.take(MAX_SHAPE)
        if (shapes.any { it.endsWith(line) }) return
        if (shapes.size == 8) shapes.removeFirst()
        shapes.addLast("${Instant.now()} $line")
        Log.i("EchoMuseChat", line)
    }

    @Synchronized
    fun snapshot(): List<String> = recent + shapes
}
