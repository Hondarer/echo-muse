package jp.nuits.echomuse.ui

import android.annotation.SuppressLint
import android.content.Context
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
import jp.nuits.echomuse.service.AppIconSet
import jp.nuits.echomuse.service.NoticeApp
import jp.nuits.echomuse.service.NoticeChoice

/** What to do with the notifications of each app of the iPhone. */
@SuppressLint("ViewConstructor")
internal class NoticeAppsPanel(
    context: Context,
    private val choose: (id: String, choice: NoticeChoice) -> Unit,
    clear: () -> Unit,
) : FrameLayout(context) {
    private val note = context.text(17, color = SECONDARY).apply { maxLines = 2 }
    private val rows = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val scroll = ScrollView(context).apply { isScrollbarFadingEnabled = false; addView(rows, MATCH_PARENT, WRAP_CONTENT) }
    private var shown: List<NoticeApp>? = null
    private var icons = AppIconSet()

    init {
        visibility = GONE
        isClickable = true
        setBackgroundColor(0xFF0B1123.toInt())
        backHeading(context.text(DisasterPanel.TITLE.toInt(), true).apply { setText(R.string.settings_row_notice_apps) },
            BackButton(context) { visibility = GONE }, 600)
        addView(button(R.string.notice_apps_clear, clear), LayoutParams(196, 48).apply { leftMargin = 740; topMargin = 15 })
        addView(note, LayoutParams(912, 48).apply { leftMargin = 24; topMargin = 74 })
        addView(scroll, LayoutParams(916, 344).apply { leftMargin = 24; topMargin = 128 })
    }

    fun open() {
        shown = null
        scroll.scrollTo(0, 0)
        visibility = VISIBLE
    }

    /** [reads] is the switch for all apps. Without it, those to read are only shown. */
    fun render(apps: List<NoticeApp>, reads: Boolean, icons: AppIconSet = AppIconSet()) {
        if (visibility != VISIBLE) return
        note.setText(if (reads) R.string.notice_apps_note else R.string.notice_apps_note_silent)
        // The rows stay where they are while the user chooses, even if a notification arrives.
        val order = shown?.map { it.id }.orEmpty()
        val sorted = apps.sortedBy { app -> order.indexOf(app.id).let { if (it < 0) Int.MAX_VALUE else it } }
        if (sorted == shown && icons === this.icons) return
        shown = sorted
        this.icons = icons
        rows.removeAllViews()
        for (app in sorted) rows.addView(row(app), LinearLayout.LayoutParams(MATCH_PARENT, 60).apply { bottomMargin = 8 })
    }

    private fun row(app: NoticeApp) = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        background = fill(0xFF253555.toInt(), 14f)
        setPadding(12, 0, 10, 0)
        addView(ImageView(context).apply { setImageDrawable(AppIcon(context, icons[app.id])) }, LinearLayout.LayoutParams(44, 44).apply { marginEnd = 14 })
        addView(context.text(22, true).apply { text = app.name.ifEmpty { app.id } }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        for ((choice, name) in names) {
            addView(button(name) { choose(app.id, choice) }.apply {
                contentDescription = "${app.name.ifEmpty { app.id }}: $text"
                isSelected = choice == app.choice
                if (isSelected) { background = fill(MINT, 14f); setTextColor(0xFF0B1123.toInt()) }
            }, LinearLayout.LayoutParams(136, 44).apply { marginStart = 8 })
        }
    }

    private fun button(name: Int, action: () -> Unit): TextView = context.text(18, true, Color.WHITE).apply {
        setText(name)
        gravity = Gravity.CENTER
        background = fill(0xFF3A4A6B.toInt(), 14f)
        setOnClickListener { action() }
    }

    companion object {
        /** How many apps are read, shown and ignored. Without [reads], those to read are only shown. */
        fun summary(context: Context, apps: List<NoticeApp>, reads: Boolean): String {
            val count = apps.groupingBy { if (it.choice == NoticeChoice.READ && !reads) NoticeChoice.SHOW else it.choice }.eachCount()
            return names.mapNotNull { (choice, name) -> count[choice]?.let { "${context.getString(name)} $it" } }.joinToString(" / ")
        }

        private val names = listOf(
            NoticeChoice.READ to R.string.notice_app_read,
            NoticeChoice.SHOW to R.string.notice_app_show,
            NoticeChoice.IGNORE to R.string.notice_app_ignore,
        )
    }
}
