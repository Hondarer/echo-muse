package jp.nuits.echomuse.phone

import java.time.Duration
import java.time.Instant

/** A notification of the iPhone and when it arrived. */
internal data class PastNotice(val notice: PhoneNotice, val time: Instant)

/** The notifications of the last day, newest first. Only in memory, so they are gone after a restart. Muse gets them only when the user asks, see IphoneHistory. */
internal class NoticeBox(private val clock: () -> Instant = Instant::now) {
    private var kept = emptyList<PastNotice>()
    val notices: List<PastNotice>
        @Synchronized get() {
            val from = clock().minus(KEPT)
            kept = kept.filter { it.time > from }
            return kept
        }

    @Synchronized
    fun add(notice: PhoneNotice) {
        // A ringing call is in the history of the calls.
        if (!notice.ringing) kept = (listOf(PastNotice(notice, clock())) + notices).take(MAX)
    }

    /** The user no longer wants notifications of this [app]. */
    @Synchronized
    fun forget(app: String) { kept = kept.filter { it.notice.app != app } }

    @Synchronized
    fun clear() { kept = emptyList() }

    companion object {
        const val MAX = 50
        val KEPT: Duration = Duration.ofDays(1)
    }
}
