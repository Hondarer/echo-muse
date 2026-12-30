// From https://github.com/muserooms/android (MIT License), see THIRD_PARTY_NOTICES.md.
package jp.nuits.echomuse.phone

/**
 * How much of the caller's sound may wait at the speaker, in frames. All of it is delay, so it starts at [first] and grows by one
 * [step] when the sound broke off or found no room. The Echo Show 5 (2nd generation) takes the sound in bursts of up to about
 * 128 ms: with room for less, half of a call was lost, and Android counted no break. The speaker is uneven while it starts:
 * the first [settle] blocks say nothing about the rest of the call.
 */
internal class PlayRoom(private val step: Int, first: Int, private val most: Int, private val settle: Int = 60) {
    var frames = minOf(first, most)
        private set
    private var breaks = 0
    private var lost = 0
    private var blocks = 0
    private var grownAt = 0

    /**
     * Before each block, with the [count] of breaks and the frames [without] room since the start. Returns whether the sound broke
     * off since the last.
     */
    fun follow(count: Int, without: Int): Boolean {
        blocks++
        val broke = count > breaks
        // One long pause of the speaker loses many blocks and is not worth as many steps.
        if ((broke || without > lost && blocks - grownAt >= PATIENCE) && blocks > settle) {
            frames = minOf(frames + step, most)
            grownAt = blocks
        }
        breaks = maxOf(breaks, count)
        lost = without
        return broke
    }

    private companion object {
        const val PATIENCE = 8
    }
}
