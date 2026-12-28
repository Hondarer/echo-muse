package jp.nuits.echomuse.ui

/** How long nothing has happened on the standby screen: no call, no touch and no new notice. */
internal class RestTimer {
    private var since: Long? = null
    private var known = emptySet<String>()

    fun restart() {
        since = null
    }

    /** [notices] are the IDs of the notices that wait. Closing one is not news. */
    fun rested(now: Long, notices: Set<String>): Long {
        if (!known.containsAll(notices)) since = null
        known = notices
        return now - (since ?: now.also { since = it })
    }
}
