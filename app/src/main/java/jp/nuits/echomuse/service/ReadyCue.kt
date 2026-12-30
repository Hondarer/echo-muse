package jp.nuits.echomuse.service

import jp.nuits.muse.protocol.RealtimeVoiceCall

/**
 * Tells when to ask the user to talk after a call has connected.
 *
 * The connection is reported before Muse reliably hears the user, and the sound recorded while dialing is sent first.
 * So this waits until that sound has been sent, and for at least [SETTLE_MS].
 */
internal class ReadyCue(private val connectedMs: Long) {
    fun due(nowMs: Long, unsentBytes: Int): Boolean {
        val waited = nowMs - connectedMs
        return waited >= MAX_MS || waited >= SETTLE_MS && unsentBytes <= CAUGHT_UP_BYTES
    }

    companion object {
        /** Nothing reports when Muse begins to hear. Words right after a sound without this wait were lost on the device. */
        const val SETTLE_MS = 1_000L
        /** The user should not have to wait longer. The first wait for words counts from the sound, see [FirstWait]. */
        const val MAX_MS = 3_000L
        private const val CAUGHT_UP_BYTES = 2 * RealtimeVoiceCall.FRAME_BYTES
    }
}
