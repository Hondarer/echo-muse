package jp.nuits.echomuse.ui

import android.annotation.SuppressLint
import android.content.Context
import android.database.sqlite.SQLiteException
import android.graphics.Bitmap
import android.graphics.Color
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import jp.nuits.echomuse.R
import jp.nuits.echomuse.service.CallDiagnostics
import jp.nuits.echomuse.service.KeptCards
import jp.nuits.echomuse.service.SlideEntry
import jp.nuits.echomuse.service.SlideStore
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Duration
import java.time.Instant
import java.time.format.DateTimeFormatter

/** The slides and the photos that the device keeps, each in a list of their own. The user can pin them, take them off, let them stay for the whole time again, and delete them. For a photo, the user also chooses how long it stays. */
@SuppressLint("ViewConstructor")
internal class KeptCardsPanel(
    context: Context, private val scope: CoroutineScope, private val kept: (photos: Boolean) -> KeptCards?,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> Instant = Instant::now,
    /** Asks the user before a slide is deleted, because that cannot be undone. */
    private val confirm: (SlideEntry, delete: () -> Unit) -> Unit,
) : FrameLayout(context) {
    private val count = context.text(20, color = SECONDARY).apply { gravity = Gravity.END or Gravity.CENTER_VERTICAL }
    private val note = context.text(17, color = SECONDARY).apply { maxLines = 1; gravity = Gravity.CENTER_VERTICAL }
    private val rows = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val scroll = ScrollView(context).apply { isScrollbarFadingEnabled = false; addView(rows, MATCH_PARENT, WRAP_CONTENT) }
    /** With the time of the content, because that can change. */
    private val pictures = mutableMapOf<Pair<String, Instant>, Bitmap>()
    private var order = emptyList<String>()
    private var photos = false
    /** The photo for which the user is choosing the time. */
    private var choosing: String? = null
    private var all = emptyList<SlideEntry>()
    private val tabs = listOf(R.string.kept_tab_slides, R.string.kept_tab_photos).mapIndexed { i, name ->
        context.text(18, true).apply {
            setText(name)
            gravity = Gravity.CENTER
            setOnClickListener { show(photos = i == 1) }
        }
    }
    private var work: Job? = null

    init {
        visibility = GONE
        isClickable = true
        setBackgroundColor(0xFF0B1123.toInt())
        backHeading(context.text(DisasterPanel.TITLE.toInt(), true).apply { setText(R.string.settings_row_kept_cards) }, BackButton(context) { close() }, 230)
        for ((i, tab) in tabs.withIndex()) addView(tab, LayoutParams(130, 48).apply { leftMargin = 312 + 138 * i; topMargin = 15 })
        addView(count, LayoutParams(340, 48).apply { leftMargin = 596; topMargin = 15 })
        addView(note, LayoutParams(912, 30).apply { leftMargin = 24; topMargin = 74 })
        addView(scroll, LayoutParams(916, 360).apply { leftMargin = 24; topMargin = 112 })
    }

    fun open() = show(photos = false)

    private fun show(photos: Boolean) {
        this.photos = photos
        choosing = null
        for ((i, tab) in tabs.withIndex()) {
            val chosen = photos == (i == 1)
            tab.background = fill(if (chosen) MINT else 0xFF3A4A6B.toInt(), 14f)
            tab.setTextColor(if (chosen) 0xFF12312C.toInt() else Color.WHITE)
            tab.isSelected = chosen
        }
        pictures.clear()
        order = emptyList()
        rows.removeAllViews()
        count.text = ""
        note.text = ""
        scroll.scrollTo(0, 0)
        visibility = VISIBLE
        work?.cancel()
        // Muse can change them meanwhile, and the time goes on.
        work = scope.launch {
            val slides = kept(photos) ?: return@launch
            while (true) {
                val seen = slides.changes.value
                val (all, new) = attempt { slides.all().let { all -> all to all.filter { it.key !in pictures } } } ?: return@launch
                render(all)
                for (entry in new) {
                    pictures[entry.key] = attempt { slides.picture(entry.id, WIDE, 70) } ?: continue
                    rows.findViewWithTag<ImageView>(entry.id)?.setImageBitmap(pictures[entry.key])
                }
                withTimeoutOrNull(AGAIN_MS) { slides.changes.first { it != seen } }
            }
        }
    }

    /** The settings can also close with everything in them. */
    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (!isVisible) stop()
    }

    fun close() {
        visibility = GONE
        stop()
    }

    private fun stop() {
        work?.cancel()
        pictures.clear()
    }

    private suspend fun <T> attempt(action: () -> T): T? = try {
        withContext(io) { action() }
    } catch (_: SQLiteException) {
        CallDiagnostics.record(SlideStore.OPERATION, "storage_error")
        note.setText(R.string.kept_cards_failed)
        null
    }

    /** The list then follows [KeptCards.changes]. */
    private fun change(action: (KeptCards) -> Unit) {
        val slides = kept(photos) ?: return
        scope.launch { attempt { action(slides) } }
    }

    private fun render(all: List<SlideEntry>) {
        this.all = all
        val pins = all.count { it.until != null }
        val full = pins >= SlideStore.PINS
        count.text = context.getString(R.string.kept_cards_count, pins, SlideStore.PINS, all.size, SlideStore.MAX)
        note.text = if (all.isEmpty()) context.getString(if (photos) R.string.kept_photos_none else R.string.kept_cards_none) else if (full) context.getString(R.string.kept_cards_full, SlideStore.PINS) else context.getString(R.string.kept_cards_note, SlideStore.MAX)
        note.setTextColor(if (full) YELLOW else SECONDARY)
        // The rows stay where they are while the user pins them or takes them off.
        val sorted = all.sortedBy { entry -> order.indexOf(entry.id).let { if (it < 0) Int.MAX_VALUE else it } }
        order = sorted.map { it.id }
        pictures.keys.retainAll(all.map { it.key }.toSet())
        rows.removeAllViews()
        for (entry in sorted) rows.addView(row(entry, full), LinearLayout.LayoutParams(MATCH_PARENT, 84).apply { bottomMargin = 8 })
    }

    private fun row(entry: SlideEntry, full: Boolean) = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        background = fill(0xFF253555.toInt(), 14f)
        setPadding(8, 0, 12, 0)
        addView(ImageView(context).apply {
            tag = entry.id
            background = fill(DisasterPanel.BACKGROUND, 8f)
            clipToOutline = true
            pictures[entry.key]?.let(::setImageBitmap)
        }, LinearLayout.LayoutParams(WIDE, 70).apply { marginEnd = 14 })
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(context.text(20, true).apply { text = entry.name; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
            addView(context.text(16, color = SECONDARY).apply { text = context.getString(if (photos) R.string.kept_photos_shown else R.string.kept_cards_made, TIME.format(PinPanel.local(entry.madeAt))); maxLines = 1 })
            entry.until?.let { addView(context.text(16, color = MINT).apply { text = if (entry.forever) context.getString(R.string.kept_cards_forever) else left(it); maxLines = 1 }) }
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        val pinned = entry.until != null
        if (photos && choosing == entry.id && (pinned || !full)) {
            for ((ms, name) in TIMES) addView(button(entry, context.getString(name)) { change { it.userPins(entry.id, ms) } }.apply {
                // Also the present one can be chosen, and then it begins again now.
                if (!pinned || ms != (entry.length ?: SlideStore.KEPT.toMillis())) return@apply
                background = fill(MINT, 14f)
                setTextColor(0xFF12312C.toInt())
                isSelected = true
            }, LinearLayout.LayoutParams(86, 48).apply { marginStart = 6 })
            addView(button(entry, context.getString(R.string.kept_photos_keep_time)) {}.apply { background = null }, LinearLayout.LayoutParams(84, 48).apply { marginStart = 20 })
            return@apply
        }
        if (photos) addView(button(entry, context.getString(if (pinned) R.string.kept_photos_change_time else R.string.kept_photos_choose_time)) { choose(entry.id) }.apply {
            isEnabled = pinned || !full
            alpha = if (isEnabled) 1f else .4f
        }, LinearLayout.LayoutParams(146, 48).apply { marginStart = 8 })
        else if (pinned) addView(button(entry, context.getString(R.string.kept_cards_renew, SlideStore.KEPT.toHours())) { change { it.userPins(entry.id) } }, LinearLayout.LayoutParams(146, 48).apply { marginStart = 8 })
        addView(button(entry, context.getString(if (pinned) R.string.kept_cards_unpin else R.string.kept_cards_pin)) { change { if (pinned) it.unpin(entry.id) else it.userPins(entry.id) } }.apply {
            isEnabled = pinned || !full
            alpha = if (isEnabled) 1f else .4f
        }, LinearLayout.LayoutParams(154, 48).apply { marginStart = 8 })
        addView(button(entry, context.getString(R.string.settings_special_delete)) { confirm(entry.copy(title = entry.name)) { change { it.delete(entry.id) } } }, LinearLayout.LayoutParams(84, 48).apply { marginStart = 20 })
    }

    /** The times to choose from take the place of the buttons in the row of the photo [id]. */
    private fun choose(id: String?) {
        choosing = id
        render(all)
    }

    private val SlideEntry.key get() = id to madeAt
    /** A photo can lack the words of Muse. */
    private val SlideEntry.name get() = title.ifEmpty { context.getString(R.string.kept_photo_untitled) }

    private fun left(until: Instant): String {
        val minutes = (Duration.between(clock(), until).seconds + 59).coerceAtLeast(0) / 60
        if (minutes >= LONG) return context.getString(R.string.kept_cards_left_days, minutes / 1_440, minutes / 60 % 24)
        return context.getString(R.string.kept_cards_left, minutes / 60, minutes % 60)
    }

    private fun button(entry: SlideEntry, name: String, action: () -> Unit): TextView = context.text(18, true, Color.WHITE).apply {
        text = name
        contentDescription = "${entry.name}: $text"
        gravity = Gravity.CENTER
        background = fill(0xFF3A4A6B.toInt(), 14f)
        setOnClickListener {
            // Whatever the user does, also with another photo, ends the choice.
            if (choosing != null) choose(null)
            action()
        }
    }

    private companion object {
        const val WIDE = 142
        const val AGAIN_MS = 20_000L
        /** In minutes. From three days on, the hours are hard to read. */
        const val LONG = 3 * 1_440L
        private const val DAY_MS = 86_400_000L
        /** How long the user can let a photo stay from now. Muse can also give any other time. */
        val TIMES = listOf(
            SlideStore.KEPT.toMillis() to R.string.kept_time_32_hours, 3 * DAY_MS to R.string.kept_time_3_days, 7 * DAY_MS to R.string.kept_time_week,
            30 * DAY_MS to R.string.kept_time_30_days, SlideStore.FOREVER to R.string.kept_cards_forever,
        )
        const val YELLOW = 0xFFFFD166.toInt()
        val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("M/d HH:mm")
    }
}
