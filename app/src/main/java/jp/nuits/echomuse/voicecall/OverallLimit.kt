package jp.nuits.echomuse.voicecall

/**
 * Post-playback quiet window (in ms) required past `overallTimeoutSec` before treating a
 * multi-sentence Muse reply as finished, absorbing inter-sentence pauses and TTS chunk gaps.
 */
internal const val OVERALL_REPLY_SETTLE_MS = 3_000L

internal fun graceTimeoutMs(seconds: Double): Long {
    require(seconds.isFinite() && seconds >= 0.0) { "Grace timeout must be finite and non-negative" }
    return if (seconds == 0.0) 0L else (seconds * 1000).toLong().coerceAtLeast(1L)
}

internal fun isVoiceReplyBusy(turns: VoiceTurns, playback: VoicePlayback): Boolean =
    turns.working || playback.held || playback.replying
