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
import jp.nuits.echomuse.service.KeptSlides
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

/** The slides that the device keeps. The user can pin them, take them off, let them stay for the whole time again, and delete them. */
@SuppressLint("ViewConstructor")
internal class KeptCardsPanel(
    context: Context, private val scope: CoroutineScope, private val kept: () -> KeptSlides?,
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
    private var work: Job? = null

    init {
        visibility = GONE
        isClickable = true
        setBackgroundColor(0xFF0B1123.toInt())
        backHeading(context.text(DisasterPanel.TITLE.toInt(), true).apply { setText(R.string.settings_row_kept_cards) }, BackButton(context) { close() }, 440)
        addView(count, LayoutParams(400, 48).apply { leftMargin = 536; topMargin = 15 })
        addView(note, LayoutParams(912, 30).apply { leftMargin = 24; topMargin = 74 })
        addView(scroll, LayoutParams(916, 360).apply { leftMargin = 24; topMargin = 112 })
    }

    fun open() {
        order = emptyList()
        rows.removeAllViews()
        count.text = ""
        note.text = ""
        scroll.scrollTo(0, 0)
        visibility = VISIBLE
        work?.cancel()
        // Muse can change them meanwhile, and the time goes on.
        work = scope.launch {
            val slides = kept() ?: return@launch
            while (true) {
                val seen = slides.changes.value
                val (all, new) = attempt { slides.all().let { all -> all to all.filter { it.key !in pictures } } } ?: return@launch
                render(all)
                for (entry in new) {
                    pictures[entry.key] = attempt { slides.picture(entry.id, WIDE) } ?: continue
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

    /** The list then follows [KeptSlides.changes]. */
    private fun change(action: (KeptSlides) -> Unit) {
        val slides = kept() ?: return
        scope.launch { attempt { action(slides) } }
    }

    private fun render(all: List<SlideEntry>) {
        val pins = all.count { it.until != null }
        val full = pins >= SlideStore.PINS
        count.text = context.getString(R.string.kept_cards_count, pins, SlideStore.PINS, all.size, SlideStore.MAX)
        note.text = if (all.isEmpty()) context.getString(R.string.kept_cards_none) else if (full) context.getString(R.string.kept_cards_full, SlideStore.PINS) else context.getString(R.string.kept_cards_note, SlideStore.MAX)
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
            addView(context.text(20, true).apply { text = entry.title; maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
            addView(context.text(16, color = SECONDARY).apply { text = context.getString(R.string.kept_cards_made, TIME.format(PinPanel.local(entry.madeAt))); maxLines = 1 })
            entry.until?.let { addView(context.text(16, color = MINT).apply { text = left(it); maxLines = 1 }) }
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        val pinned = entry.until != null
        if (pinned) addView(button(entry, context.getString(R.string.kept_cards_renew, SlideStore.KEPT.toHours())) { change { it.userPins(entry.id) } }, LinearLayout.LayoutParams(146, 48).apply { marginStart = 8 })
        addView(button(entry, context.getString(if (pinned) R.string.kept_cards_unpin else R.string.kept_cards_pin)) { change { if (pinned) it.unpin(entry.id) else it.userPins(entry.id) } }.apply {
            isEnabled = pinned || !full
            alpha = if (isEnabled) 1f else .4f
        }, LinearLayout.LayoutParams(154, 48).apply { marginStart = 8 })
        addView(button(entry, context.getString(R.string.settings_special_delete)) { confirm(entry) { change { it.delete(entry.id) } } }, LinearLayout.LayoutParams(84, 48).apply { marginStart = 20 })
    }

    private val SlideEntry.key get() = id to madeAt

    private fun left(until: Instant): String {
        val minutes = (Duration.between(clock(), until).seconds + 59).coerceAtLeast(0) / 60
        return context.getString(R.string.kept_cards_left, minutes / 60, minutes % 60)
    }

    private fun button(entry: SlideEntry, name: String, action: () -> Unit): TextView = context.text(18, true, Color.WHITE).apply {
        text = name
        contentDescription = "${entry.title}: $text"
        gravity = Gravity.CENTER
        background = fill(0xFF3A4A6B.toInt(), 14f)
        setOnClickListener { action() }
    }

    private companion object {
        const val WIDE = 142
        const val AGAIN_MS = 20_000L
        const val YELLOW = 0xFFFFD166.toInt()
        val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("M/d HH:mm")
    }
}
