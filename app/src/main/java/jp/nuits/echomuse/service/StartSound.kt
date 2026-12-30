package jp.nuits.echomuse.service

import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** Tells with a sound that the app has started and the device can be used. */
internal class StartSound(
    private val state: StateFlow<EchoMuseUiState>,
    /** The present time and when it last sounded, both in ms of the wall clock. */
    private val clock: () -> Long,
    private val lastMs: () -> Long?,
    private val save: (Long) -> Unit,
    /** The last known light in the room, in lux. */
    private val lux: () -> Float?,
    /** See [NoticeAnnouncer.yielding]. */
    private val play: suspend (wanted: () -> Boolean) -> Boolean,
) {
    /** Call once per start of the app. Returns what happened, for the diagnostics. */
    suspend fun run(): String {
        // Much later, for example after pairing, the sound would no longer tell of the start.
        withTimeoutOrNull(WAIT_MS) { state.first { it.usable } } ?: return "not_ready"
        val now = clock()
        silence()?.let { return it }
        if (!play { free() && !atNight() }) return "busy"
        save(now)
        return "played"
    }

    /**
     * The screen is black until the sound begins. Returns early, with the reason, if no sound is to be expected
     * or something needs the screen, so that it never stays black.
     */
    suspend fun holdScreen(limitMs: Long = BLACK_MS): String {
        var reason = "shown"
        withTimeoutOrNull(limitMs) {
            state.first {
                reason = if (!it.starting) "shown" else if (!it.isPaired || !it.hasMicPermission) "setup" else silence() ?: return@first false
                true
            }
        } ?: return "timeout"
        return reason
    }

    /** Why it stays silent, or null if it may sound. */
    private fun silence() = when {
        atNight() -> "night_mode"
        !free() -> "busy"
        // A clock that has been set back says nothing about the time in between.
        lastMs().let { it != null && clock() - it in 0 until REPEAT_MS } -> "repeated"
        else -> null
    }

    /** Automatic night mode takes some seconds to begin after a start, so the light counts before that. */
    private fun atNight() = state.value.let { it.nightDimEnabled || it.autoNightDim && (lux() ?: LIGHT_LUX) <= DARK_LUX }

    private fun free() = state.value.let {
        it.noCall && it.alertPanel == null && it.earlyWarning == null && it.callCamera == null && !it.wakeTuning
    }

    companion object {
        const val OPERATION = "app.start_sound"
        const val SCREEN = "app.start_screen"
        const val BLACK_MS = 30_000L
        const val WAIT_MS = 60_000L
        const val REPEAT_MS = 180_000L
    }
}

/** The device listens for the wake word, or the user has turned that off. */
private val EchoMuseUiState.usable
    get() = isPaired && hasMicPermission && (wakeListeningActive || effectiveStage == ScreenStage.STANDBY && (hardwareMicMuted || !wakeWordEnabled))
