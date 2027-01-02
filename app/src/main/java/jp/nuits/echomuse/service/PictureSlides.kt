package jp.nuits.echomuse.service

import android.graphics.drawable.Drawable

/** How far Muse is with what it says now. */
internal data class ReplyProgress(
    /** Changes with each reply that follows a long silence. */
    val number: Int = 0,
    val speaking: Boolean = false,
    val spokenMs: Long = 0,
    /** How long the reply still goes on, or null while that is unknown. */
    val leftMs: Long? = null,
    /** Muse is silent because it still works on the reply. */
    val working: Boolean = false,
)

/** Measures a reply by its sound. Short pauses belong to it. */
internal class ReplyClock {
    private var startMs = 0L
    private var soundMs: Long? = null
    private var number = 0
    private var endKnownMs: Long? = null

    @Synchronized
    fun sound(nowMs: Long) {
        if (soundMs?.let { nowMs - it < GAP_MS } != true) {
            startMs = nowMs
            number++
        }
        soundMs = nowMs
    }

    /** The end of the reply is near. */
    @Synchronized
    fun ending(nowMs: Long) {
        endKnownMs = nowMs
    }

    /** [leftMs] is the sound that waits to be played, if all of it is known. */
    @Synchronized
    fun progress(nowMs: Long, leftMs: Long?, working: Boolean): ReplyProgress {
        val last = soundMs ?: return ReplyProgress(working = working)
        val speaking = nowMs - last < PAUSE_MS
        val left = leftMs ?: endKnownMs?.takeIf { it >= startMs }?.let { 0L }
        return ReplyProgress(number, speaking, last - startMs, left, working && !speaking)
    }

    private companion object {
        const val GAP_MS = 3_000L
        const val PAUSE_MS = 1_500L
    }
}

/**
 * The pictures of one reply. They share the time Muse speaks equally, because nothing tells which one it speaks about.
 * Pictures that are left when Muse has finished follow at a steady pace, and the last one stays.
 * A slide that Muse wrote and a photo take time to look at, so each stays for at least [CARD_MS] even if Muse is faster.
 */
internal class PictureSlides(private val clock: () -> Long) {
    private val pictures = mutableListOf<Drawable>()
    private var index = 0
    private var changedMs = 0L
    private var number = 0
    /** How much of the reply was over when the first picture appeared. */
    private var skippedMs = 0L
    private var worked = false
    /** Where pictures have come in before the shown one, or null. */
    private var missed: Int? = null

    val size get() = pictures.size
    val current: Drawable? get() = pictures.getOrNull(index)
    /** Those that have not had their turn. */
    val left: List<Drawable> get() = pictures.drop(index + 1)
    /** Whether the user should still have time to look at the shown slide or photo. */
    val fresh get() = current.let { it is SlidePicture || it is PhotoCard } && clock() - changedMs < CARD_MS

    fun start(first: Drawable, reply: ReplyProgress) {
        pictures.clear()
        pictures.add(first)
        index = 0
        changedMs = clock()
        number = reply.number
        skippedMs = reply.spokenMs
        worked = false
        missed = null
    }

    /** [picture] has a new drawing. Its turn and its time stay. */
    fun redraw(picture: Drawable, new: Drawable) {
        val at = pictures.indexOf(picture)
        if (at >= 0) pictures[at] = new
    }

    /** The user chose [picture]. Returns false if it is not one of these. */
    fun choose(picture: Drawable): Boolean {
        val at = pictures.indexOf(picture)
        if (at < 0) return false
        change(at)
        return true
    }

    /** Takes the pictures in a new order, perhaps with more of them. The shown one stays until [next]. */
    fun arrange(ordered: List<Drawable>) {
        val shown = current
        val passed = pictures.take(index)
        pictures.clear()
        pictures.addAll(ordered)
        index = ordered.indexOf(shown).coerceAtLeast(0)
        missed = ordered.take(index).indexOfFirst { it !in passed }.takeIf { it >= 0 }
    }

    /** Returns the picture to change to, or null. */
    fun next(reply: ReplyProgress): Drawable? {
        if (pictures.size < 2) return null
        if (reply.working) worked = true
        if (fresh) return null
        if (reply.speaking && reply.number != number) {
            number = reply.number
            skippedMs = 0
            val restart = worked && index > 0
            worked = false
            // What Muse said before it went on working was not about the pictures yet.
            if (restart) return change(0)
        }
        missed?.let { first ->
            missed = null
            // Muse speaks about the pictures in their order, so the time tells which one it has reached.
            val reached = if (reply.speaking) (0 until index).firstOrNull { reply.spokenMs < endMs(it, reply) } ?: index else first
            if (reached < index) return change(reached)
        }
        val shownMs = clock() - changedMs
        if (index == pictures.lastIndex || shownMs < MIN_MS) return null
        val due = when {
            reply.speaking -> reply.spokenMs >= endMs(index, reply)
            reply.working -> false
            else -> shownMs >= AFTER_MS
        }
        return if (due) change(index + 1) else null
    }

    /** When the share of a picture is over, in the time of the reply. */
    private fun endMs(picture: Int, reply: ReplyProgress): Long {
        val total = reply.leftMs?.let { reply.spokenMs + it }
            ?: maxOf(reply.spokenMs, skippedMs + pictures.size * USUAL_MS)
        return skippedMs + (total - skippedMs) * (picture + 1) / pictures.size
    }

    private fun change(to: Int): Drawable {
        missed = null
        index = to
        changedMs = clock()
        return pictures[to]
    }

    private companion object {
        const val MIN_MS = 3_000L
        const val CARD_MS = 8_000L
        /** For each picture, while the length of the reply is unknown. Muse took 25 s to talk about three. */
        const val USUAL_MS = 8_000L
        const val AFTER_MS = 4_000L
    }
}

/**
 * Tells when to show a picture: once Muse speaks about it, which is usually the next thing it says.
 * What it says while the picture arrives still announces the search for it.
 */
internal class PictureCue {
    private var speaking = false
    private var quietMs: Long? = null
    private var idleSinceMs: Long? = null

    /** Call often. */
    @Synchronized
    fun sample(phase: CallPhase, nowMs: Long) {
        speaking = phase == CallPhase.SPEAKING
        if (!speaking) quietMs = nowMs
        idleSinceMs = if (phase == CallPhase.LISTENING) idleSinceMs ?: nowMs else null
    }

    @Synchronized
    fun due(arrivedMs: Long, nowMs: Long): Boolean {
        val waitedMs = nowMs - arrivedMs
        if (speaking) return quietMs?.let { it >= arrivedMs } == true || waitedMs >= SPEAKING_MS
        // Muse can also show a picture without a word.
        return waitedMs >= MAX_MS || idleSinceMs?.let { nowMs - maxOf(it, arrivedMs) >= IDLE_MS } == true
    }

    private companion object {
        const val SPEAKING_MS = 4_000L
        const val IDLE_MS = 4_000L
        const val MAX_MS = 30_000L
    }
}
