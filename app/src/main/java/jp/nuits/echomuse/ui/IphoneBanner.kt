package jp.nuits.echomuse.ui

import android.annotation.SuppressLint
import android.content.Context
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import jp.nuits.echomuse.R
import jp.nuits.echomuse.phone.PhoneNotice

/** What just arrived on the iPhone, for a few seconds at the top of the screen. A touch closes it. */
@SuppressLint("ViewConstructor")
internal class IphoneBanner(context: Context, close: () -> Unit) : LinearLayout(context) {
    private val app = context.text(18, true, MINT)
    private val title = context.text(26, true)
    private val message = context.text(21, color = SECONDARY).apply { maxLines = 2 }

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER_VERTICAL
        background = fill(0xF2222A48.toInt(), 22f, MINT, 2)
        setPadding(24, 12, 24, 14)
        visibility = GONE
        setOnClickListener { close() }
        for (line in listOf(app, title, message)) addView(line, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    fun show(notice: PhoneNotice?) {
        visibility = if (notice == null) GONE else VISIBLE
        if (notice == null || tag == notice) return
        tag = notice
        app.text = when {
            notice.ringing -> context.getString(R.string.phone_ringing)
            notice.appName.isEmpty() -> context.getString(R.string.iphone_notice)
            else -> context.getString(R.string.iphone_notice_from, notice.appName)
        }
        title.text = notice.title.ifEmpty { if (notice.ringing) context.getString(R.string.phone_unknown) else "" }
        title.visibility = if (title.text.isEmpty()) GONE else VISIBLE
        message.text = notice.message
        message.visibility = if (notice.message.isEmpty()) GONE else VISIBLE
    }

    companion object {
        const val LEFT = 130
        const val TOP = 14
        const val WIDTH = 700
    }
}
