package jp.nuits.echomuse.service

/**
 * Decides when a call makes the sounds of Muse's work: typing as it begins and again every [REPEAT_MS],
 * then the Enter key before the reply.
 */
internal class WorkSounds(
    private val clock: () -> Long,
    private val typing: () -> Unit,
    /** Returns in how many ms the sound ends. */
    private val entered: () -> Long,
) {
    private var since: Long? = null
    private var pausedAt: Long? = null
    private var typedAt = 0L
    /** The work began while no sound was wanted, so it also ends without one. */
    private var muted = false
    /** Until when the end of the work should stand alone. */
    private var aloneUntil = 0L

    /** Call whenever the screen may have changed. A [replyQueued] is about to be heard. Nothing sounds while [silent]. */
    @Synchronized
    fun show(phase: CallPhase, replyQueued: Boolean, silent: Boolean) {
        val now = clock()
        val replies = replyQueued || phase == CallPhase.SPEAKING
        val from = since
        when {
            phase == CallPhase.THINKING && !replies -> {
                pausedAt = null
                if (from != null) return
                since = now
                muted = silent
                if (!silent) type(now)
            }
            from == null -> return
            replies -> {
                since = null
                pausedAt = null
                if (!muted && !silent) aloneUntil = now + entered() + PAUSE_MS
            }
            // The work can end a moment before its reply arrives, or go on.
            else -> {
                val paused = pausedAt ?: now.also { pausedAt = it }
                if (now - paused < REPLY_WAIT_MS) return
                since = null
                pausedAt = null
            }
        }
    }

    /** Whether a picture and its sound should wait, so that they do not run into the sound of the Enter key. */
    @Synchronized
    fun holdsPicture(phase: CallPhase): Boolean =
        // The screen changes a moment before the key sounds.
        clock() < aloneUntil || since != null && !muted && phase == CallPhase.SPEAKING

    /** Call regularly. While the user [talks], the next typing waits. */
    @Synchronized
    fun tick(silent: Boolean, talks: Boolean) {
        val now = clock()
        if (since == null || pausedAt != null || muted || silent || talks || now - typedAt < REPEAT_MS) return
        type(now)
    }

    private fun type(now: Long) {
        typedAt = now
        typing()
    }

    companion object {
        const val REPEAT_MS = 4_000L
        const val REPLY_WAIT_MS = 3_000L
        const val PAUSE_MS = 800L
    }
}
