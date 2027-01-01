package jp.nuits.echomuse.ui

/** How long nothing has happened on the standby screen: no call, no touch, no news and no sound that goes on. */
internal class RestTimer {
    private var since: Long? = null
    private var known = emptySet<String>()

    fun restart() {
        since = null
    }

    /**
     * [notices] are the IDs of the notices that wait. Closing one is not news. Those in [quiet] are no news either, also not later,
     * when they are among the [notices]. While something is [astir], such as music, the time does not start.
     */
    fun rested(now: Long, notices: Set<String>, astir: Boolean = false, quiet: Set<String> = emptySet()): Long {
        if (astir || !known.containsAll(notices)) since = null
        known = notices + quiet
        return now - (since ?: now.also { since = it })
    }
}
