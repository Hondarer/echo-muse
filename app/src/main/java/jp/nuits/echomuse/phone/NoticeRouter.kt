// Based on https://github.com/muserooms/android (MIT License), see THIRD_PARTY_NOTICES.md.
package jp.nuits.echomuse.phone

/** A new notification of the iPhone, or a call that rings there. Never log it. For what Muse gets, see NoticeVoice and IphoneHistory. */
data class PhoneNotice(val uid: Int, val appName: String, val title: String, val message: String, val ringing: Boolean = false,
    /** The bundle ID of the app. Empty for a call. */
    val app: String = "",
) {
    /** How long it stays on the screen, at least 10 seconds. */
    val readingMs get() = (10_000L + 100L * (title.length + message.length - 40)).coerceIn(10_000L, 20_000L)

    /** Names and messages must not end up in a log. */
    override fun toString() = "PhoneNotice(ringing=$ringing)"
}

/**
 * Decides which notifications to ask the iPhone about, and hands them on with the name of their app. [ask] queues a
 * command for the iPhone, [later] runs a step after a delay. Everything runs on one thread.
 */
internal class NoticeRouter(
    private val ask: (ByteArray) -> Unit,
    private val later: (Long, () -> Unit) -> Unit,
    private val onNotice: (PhoneNotice) -> Unit,
    private val onGone: (Int) -> Unit,
) {
    /** Asked about, with their category. A removal before the answer drops them. */
    private val pending = HashMap<Int, Int>()
    private val appNames = HashMap<String, String>()
    /** Waiting for the name of their app. */
    private val waiting = HashMap<String, MutableList<Ancs.Attributes>>()
    /** Raised by [reset], so that steps from before it do nothing. */
    private var generation = 0

    /** What came, for dumpsys: only numbers. */
    @Volatile private var added = 0
    @Volatile private var silent = 0
    @Volatile private var old = 0
    val counts get() = "$added added, of these $silent silent and $old from before"

    fun onEvent(e: Ancs.Event) {
        if (e.id == Ancs.EVENT_ADDED) {
            added++
            if (e.flags and Ancs.FLAG_SILENT != 0) silent++
            if (e.flags and Ancs.FLAG_PRE_EXISTING != 0) old++
        }
        when (e.id) {
            Ancs.EVENT_ADDED -> if (Ancs.isRinging(e.category) || Ancs.isNews(e)) {
                pending[e.uid] = e.category
                ask(Ancs.askAttributes(e.uid))
            }
            Ancs.EVENT_REMOVED -> {
                pending.remove(e.uid)
                waiting.values.forEach { list -> list.removeAll { it.uid == e.uid } }
                onGone(e.uid)
            }
        }
    }

    fun onReply(r: Ancs.Reply) {
        when (r) {
            is Ancs.Attributes -> onAttributes(r)
            is Ancs.AppName -> {
                appNames[r.app] = r.name.trim()
                waiting.remove(r.app)?.forEach(::news)
            }
        }
    }

    fun reset() {
        generation++
        pending.clear()
        waiting.clear()
    }

    private fun onAttributes(a: Ancs.Attributes) {
        val category = pending.remove(a.uid) ?: return
        if (Ancs.isRinging(category)) {
            onNotice(PhoneNotice(a.uid, "", a.title.trim(), "", ringing = true))
            return
        }
        if (a.app.isEmpty() || (a.title.isBlank() && a.message.isBlank())) return
        if (a.app in appNames) return news(a)
        val list = waiting.getOrPut(a.app) { mutableListOf() }
        list += a
        if (list.size > 1) return
        ask(Ancs.askAppName(a.app))
        val asked = generation
        // Better without the name than not at all.
        later(NAME_WAIT_MS) { if (asked == generation) waiting.remove(a.app)?.forEach(::news) }
    }

    private fun news(a: Ancs.Attributes) {
        val text = listOf(a.subtitle, a.message).flatMap { it.lines() }.map { it.trim() }.filter { it.isNotEmpty() }.joinToString(" ")
        onNotice(PhoneNotice(a.uid, appNames[a.app].orEmpty(), a.title.trim(), text, app = a.app))
    }

    companion object {
        const val NAME_WAIT_MS = 3_000L
    }
}
