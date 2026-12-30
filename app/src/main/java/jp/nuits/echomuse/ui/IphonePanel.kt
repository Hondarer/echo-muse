package jp.nuits.echomuse.ui

import android.annotation.SuppressLint
import android.content.Context
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import jp.nuits.echomuse.R
import jp.nuits.echomuse.phone.PastCall
import jp.nuits.echomuse.phone.PhoneMessage
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** The call history and the messages of the connected iPhone, beside each other. */
@SuppressLint("ViewConstructor")
internal class IphonePanel(context: Context) : FrameLayout(context) {
    private val contacts = context.text(17, color = SECONDARY)
    private val calls = column(24, R.string.iphone_calls)
    private val messages = column(488, R.string.iphone_messages)

    init {
        visibility = GONE
        isClickable = true
        setBackgroundColor(0xFF0B1123.toInt())
        backHeading(context.text(DisasterPanel.TITLE.toInt(), true).apply { setText(R.string.iphone_title) },
            BackButton(context) { visibility = GONE }, 300)
        place(contacts, 488, 28, 448, 28)
    }

    private fun place(view: View, x: Int, y: Int, w: Int, h: Int) =
        addView(view, LayoutParams(w, h).apply { leftMargin = x; topMargin = y })

    private fun column(x: Int, title: Int): LinearLayout {
        place(context.text(20, true, MINT).apply { setText(title) }, x, 80, 448, 30)
        val rows = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        place(ScrollView(context).apply { addView(rows, MATCH_PARENT, WRAP_CONTENT) }, x, 116, 448, 352)
        return rows
    }

    fun show(contactCount: Int?, past: List<PastCall>, received: List<PhoneMessage>) {
        contacts.text = context.getString(R.string.iphone_contacts, contactCount ?: 0)
        calls.fill(past, R.string.iphone_no_calls) { call ->
            val kind = context.getString(when (call.kind) {
                PastCall.Kind.INCOMING -> R.string.iphone_incoming
                PastCall.Kind.OUTGOING -> R.string.iphone_outgoing
                PastCall.Kind.MISSED -> R.string.iphone_missed
            })
            row(call.name.ifEmpty { call.number }.ifEmpty { context.getString(R.string.phone_unknown) }, call.time, kind,
                if (call.kind == PastCall.Kind.MISSED) MISSED else SECONDARY)
        }
        messages.fill(received, R.string.iphone_no_messages) { row(it.sender, it.time, it.text, SECONDARY) }
        visibility = VISIBLE
    }

    private fun <T> LinearLayout.fill(items: List<T>, none: Int, view: (T) -> View) {
        removeAllViews()
        (parent as ScrollView).scrollTo(0, 0)
        if (items.isEmpty()) addView(context.text(18, color = SECONDARY).apply { setText(none); maxLines = 3 })
        for (item in items) addView(view(item), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = 8 })
    }

    private fun row(name: String, time: Instant, detail: String, color: Int) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = fill(0xFF253555.toInt(), 14f)
        setPadding(16, 8, 16, 10)
        addView(LinearLayout(context).apply {
            addView(context.text(22, true).apply { text = name }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(context.text(16, color = SECONDARY).apply { text = TIME.format(time.atZone(ZoneId.systemDefault())) })
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addView(context.text(18, color = color).apply { text = detail; maxLines = 6 }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    private companion object {
        const val MISSED = 0xFFFFA59B.toInt()
        val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("M/d HH:mm")
    }
}
