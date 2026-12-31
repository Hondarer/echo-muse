package jp.nuits.echomuse.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.text.StaticLayout
import android.text.TextUtils
import jp.nuits.echomuse.R
import jp.nuits.echomuse.phone.PastCall
import jp.nuits.echomuse.phone.PastNotice
import jp.nuits.echomuse.service.IphoneCards
import jp.nuits.echomuse.service.IphoneContent
import jp.nuits.echomuse.service.IphoneHistory
import jp.nuits.echomuse.service.IphoneList
import jp.nuits.echomuse.service.IphoneView
import jp.nuits.echomuse.service.ScrolledPicture
import jp.nuits.echomuse.service.ScrolledRows
import jp.nuits.echomuse.ui.DisasterPanel.Companion.BACKGROUND
import jp.nuits.echomuse.ui.DisasterPanel.Companion.BACK_X
import jp.nuits.echomuse.ui.DisasterPanel.Companion.BACK_Y
import jp.nuits.echomuse.ui.DisasterPanel.Companion.BUTTON
import jp.nuits.echomuse.ui.DisasterPanel.Companion.DETAIL
import jp.nuits.echomuse.ui.DisasterPanel.Companion.DETAIL_GAP
import jp.nuits.echomuse.ui.DisasterPanel.Companion.EDGE
import jp.nuits.echomuse.ui.DisasterPanel.Companion.HEAD
import jp.nuits.echomuse.ui.DisasterPanel.Companion.HEIGHT
import jp.nuits.echomuse.ui.DisasterPanel.Companion.OFF
import jp.nuits.echomuse.ui.DisasterPanel.Companion.OFF_ARROW
import jp.nuits.echomuse.ui.DisasterPanel.Companion.POSITION_GAP
import jp.nuits.echomuse.ui.DisasterPanel.Companion.SOFT
import jp.nuits.echomuse.ui.DisasterPanel.Companion.TILE
import jp.nuits.echomuse.ui.DisasterPanel.Companion.TITLE
import jp.nuits.echomuse.ui.DisasterPanel.Companion.WARM
import jp.nuits.echomuse.ui.DisasterPanel.Companion.WIDTH
import jp.nuits.echomuse.ui.DisasterPanel.Companion.arrow
import jp.nuits.echomuse.ui.DisasterPanel.Companion.backButton
import jp.nuits.echomuse.ui.DisasterPanel.Companion.centered
import jp.nuits.echomuse.ui.DisasterPanel.Companion.fill
import jp.nuits.echomuse.ui.DisasterPanel.Companion.paint
import jp.nuits.echomuse.ui.DisasterPanel.Companion.position
import jp.nuits.echomuse.ui.DisasterPanel.Companion.text
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** A card about the iPhone. */
internal class IphonePicture(context: Context, bitmap: Bitmap, parts: List<Pair<RectF, String>>, rows: ScrolledRows?) :
    ScrolledPicture(context.resources, bitmap, parts, rows) {
    /** Muse only learns what kind of card it is. */
    override fun facts(japanese: Boolean): JSONObject = JSONObject().put("type", "iphone")
        .put("note", "Notifications, calls and messages of the user's iPhone. They are private, so they are not here. If the user asks what they say, call ${IphoneHistory.COMMAND}.")
}

/** Draws the cards about the iPhone in the way of [DisasterPanel]. */
internal class IphoneCardPanel(private val context: Context, private val zone: ZoneId = ZoneId.systemDefault()) {
    /** One item of a page. The [text] can be opened if it does not fit. */
    private class Row(val name: String, val text: String, val time: Instant, val color: Int = SOFT)

    private fun s(id: Int, vararg args: Any): String = context.getString(id, *args)

    fun draw(view: IphoneView, content: IphoneContent): Drawable = when (view) {
        IphoneView.Summary -> summary(content)
        is IphoneView.Page -> if (view.list == IphoneList.CALLS && content.calls.isNotEmpty()) calls(content) else page(view.list, view.index, content)
        is IphoneView.Item -> rows(view.list, content).firstOrNull { it.time.toEpochMilli() == view.at }?.let { item(view, it, content) }
            // It has gone in the meantime.
            ?: page(view.list, view.index, content)
    }

    private fun picture(parts: List<Pair<RectF, String>>, rows: ScrolledRows? = null, draw: Canvas.() -> Unit): Drawable {
        val bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(BACKGROUND)
        canvas.draw()
        // The shadow behind the picture needs to know that nothing shows through.
        bitmap.setHasAlpha(false)
        bitmap.density = Bitmap.DENSITY_NONE
        return IphonePicture(context, bitmap, parts, rows)
    }

    private fun summary(content: IphoneContent): Drawable {
        val notices = RectF(EDGE, 60f, WIDTH - EDGE, 202f)
        val calls = RectF(EDGE, 210f, 366f, 352f)
        val messages = RectF(374f, 210f, WIDTH - EDGE, 352f)
        return picture(listOf(notices to IphoneCards.name(IphoneList.NOTICES), calls to IphoneCards.name(IphoneList.CALLS), messages to IphoneCards.name(IphoneList.MESSAGES))) {
            val title = s(R.string.iphone_summary)
            text(title, EDGE, 44f, TITLE, bold = true)
            text(s(if (content.connected) R.string.iphone_connected else R.string.iphone_not_connected), EDGE + DETAIL_GAP + paint(TITLE, true).measureText(title), 44f, DETAIL, SOFT)

            tile(notices, IphoneList.NOTICES)
            val left = notices.left + 62
            right(if (content.notices.isEmpty()) "" else s(R.string.iphone_notice_count, content.notices.size), notices.right - 14, 87f)
            if (content.notices.isEmpty()) text(s(R.string.iphone_none), left, 119f, 22f, bold = true)
            // Only from whom, because the card is there for everybody in the room.
            content.notices.take(3).forEachIndexed { i, past ->
                val y = 119f + 32 * i
                val time = time(past.time, content)
                text(name(past), left, y, 21f, bold = i == 0, maxWidth = notices.right - 30 - paint(17f, false).measureText(time) - left)
                right(time, notices.right - 14, y)
            }

            tile(calls, IphoneList.CALLS)
            val missed = content.missed
            val call = missed.firstOrNull() ?: content.calls.firstOrNull()
            field(calls, when {
                call == null -> s(R.string.iphone_none)
                missed.isEmpty() -> kind(call)
                else -> s(R.string.iphone_missed_count, missed.size)
            }, call?.let(::name), call?.time, content, if (missed.isEmpty()) Color.WHITE else WARM)

            tile(messages, IphoneList.MESSAGES)
            val message = content.messages.firstOrNull()
            field(messages, if (message == null) s(R.string.iphone_none) else s(R.string.iphone_message_count, content.messages.size), message?.sender, message?.time, content)
        }
    }

    private fun Canvas.tile(box: RectF, list: IphoneList) {
        drawRoundRect(box, 14f, 14f, fill(TILE))
        icon(list, box.left + 14, box.centerY() - 18, 36)
        text(title(list), box.left + 62, box.top + 27, 17f, SOFT)
    }

    private fun Canvas.field(box: RectF, value: String, name: String?, time: Instant?, content: IphoneContent, color: Int = Color.WHITE) {
        val left = box.left + 62
        val room = box.right - left - 12
        text(value, left, box.top + 60, 22f, color, bold = true, maxWidth = room)
        name?.let { text(it, left, box.top + 92, 19f, maxWidth = room) }
        time?.let { text(time(it, content), left, box.top + 120, 17f, SOFT, maxWidth = room) }
    }

    /** All calls in one list that scrolls, the newest first. */
    private fun calls(content: IphoneContent): Drawable {
        val rows = rows(IphoneList.CALLS, content)
        // Drawn while the user scrolls, so the texts are ready.
        val times = rows.map { time(it.time, content) }
        val list = ScrolledRows(rows.size, ROW, FIRST_ROW, BACKGROUND) { row(box(0).apply { offsetTo(left, 0f) }, rows[it], times[it], opens = false) }
        return picture(listOf(DevicePanel.ARROW to IphoneCards.SUMMARY), list) { heading(IphoneList.CALLS, "") }
    }

    private fun Canvas.row(box: RectF, row: Row, time: String, opens: Boolean) {
        drawRoundRect(box, 12f, 12f, fill(TILE))
        text(row.name, box.left + 18, box.top + 31, 21f, bold = true, maxWidth = box.width() - 52 - paint(17f, false).measureText(time))
        right(time, box.right - 18, box.top + 31)
        drawText(cut(row.text.replace('\n', ' '), paint(18f, false)), box.left + 18, box.top + 61, paint(18f, false, row.color))
        if (opens) arrow(box.right - 25, box.top + 54, true, Color.WHITE)
    }

    private fun page(list: IphoneList, wanted: Int, content: IphoneContent): Drawable {
        val rows = rows(list, content)
        val count = maxOf(1, (rows.size + ROWS - 1) / ROWS)
        // There may be fewer than when the button was drawn.
        val index = wanted.coerceIn(0, count - 1)
        val shown = rows.drop(index * ROWS).take(ROWS)
        val long = shown.map { paint(18f, false).measureText(it.text) > TEXT_WIDTH || '\n' in it.text }
        val clears = list == IphoneList.NOTICES && rows.isNotEmpty()
        // Larger than what is drawn, for a finger. A button without a target takes the touch all the same.
        val parts = listOf(DevicePanel.ARROW to IphoneCards.SUMMARY) +
            (if (count < 2) emptyList() else listOf(NEWER to index - 1, OLDER to index + 1).map { (box, to) ->
                RectF(box).apply { inset(-4f, -4f) } to if (to in 0 until count) IphoneCards.name(list, to) else ""
            }) +
            (if (clears) listOf(RectF(CLEAR).apply { inset(-4f, -4f) } to IphoneCards.CLEAR) else emptyList()) +
            shown.indices.filter { long[it] }.map { box(it) to IphoneCards.name(list, index, shown[it].time) }
        return picture(parts) {
            heading(list, if (list == IphoneList.NOTICES && rows.isNotEmpty()) s(R.string.iphone_notice_count, rows.size) else "")
            if (rows.isEmpty()) paragraph(s(when (list) {
                IphoneList.NOTICES -> R.string.iphone_no_notices
                IphoneList.CALLS -> R.string.iphone_no_calls
                IphoneList.MESSAGES -> R.string.iphone_no_messages
            }), 72f, 4)
            shown.forEachIndexed { i, row -> row(box(i), row, time(row.time, content), long[i]) }
            if (clears) {
                drawRoundRect(CLEAR, 12f, 12f, fill(BUTTON))
                centered(s(R.string.iphone_clear), CLEAR.centerX(), 339f, 18f, Color.WHITE, CLEAR.width() - 16)
            }
            if (count > 1) {
                position("${index + 1} / $count", NEWER.left - POSITION_GAP, NEWER.bottom)
                for ((box, right, on) in listOf(Triple(NEWER, false, index > 0), Triple(OLDER, true, index < count - 1))) {
                    drawRoundRect(box, 12f, 12f, fill(if (on) BUTTON else OFF))
                    arrow(box.centerX(), box.centerY(), right, if (on) Color.WHITE else OFF_ARROW)
                }
            }
        }
    }

    private fun item(view: IphoneView.Item, row: Row, content: IphoneContent): Drawable {
        return picture(listOf(DevicePanel.ARROW to IphoneCards.name(view.list, view.index))) {
            heading(view.list, time(row.time, content))
            text(row.name, EDGE, 92f, 22f, bold = true, maxWidth = WIDTH - 2 * EDGE)
            paragraph(row.text, 108f, 8)
        }
    }

    /** Only what fits in a line of a page. */
    private fun cut(value: String, font: Paint) = if (font.measureText(value) <= TEXT_WIDTH) value else
        value.take(font.breakText(value, true, TEXT_WIDTH - font.measureText("…"), null)).trimEnd() + "…"

    private fun Canvas.heading(list: IphoneList, beside: String) {
        backButton(BACK_X, BACK_Y)
        val title = title(list)
        text(title, HEAD, 44f, TITLE, bold = true)
        text(beside, HEAD + DETAIL_GAP + paint(TITLE, true).measureText(title), 44f, DETAIL, SOFT)
    }

    private fun Canvas.paragraph(value: String, top: Float, lines: Int) {
        val layout = StaticLayout.Builder.obtain(value, 0, value.length, paint(21f, false), (WIDTH - 2 * EDGE).toInt())
            .setMaxLines(lines).setEllipsize(TextUtils.TruncateAt.END).setLineSpacing(4f, 1f).setIncludePad(false).build()
        save()
        translate(EDGE, top)
        layout.draw(this)
        restore()
    }

    private fun Canvas.right(value: String, right: Float, y: Float) = paint(17f, false, SOFT).let { drawText(value, right - it.measureText(value), y, it) }

    private fun Canvas.icon(list: IphoneList, x: Float, y: Float, size: Int) {
        val (id, color) = when (list) {
            IphoneList.NOTICES -> R.drawable.ic_bell to 0xFFFFD38A.toInt()
            IphoneList.CALLS -> R.drawable.ic_handset to MINT
            IphoneList.MESSAGES -> R.drawable.ic_chat to 0xFF8EC8FF.toInt()
        }
        val drawable = requireNotNull(context.getDrawable(id)).mutate()
        drawable.setTint(color)
        save()
        translate(x, y)
        drawable.setBounds(0, 0, size, size)
        drawable.draw(this)
        restore()
    }

    private fun rows(list: IphoneList, content: IphoneContent) = when (list) {
        IphoneList.NOTICES -> content.notices.map { Row(name(it), it.notice.message.ifEmpty { it.notice.title }, it.time) }
        IphoneList.CALLS -> content.calls.map { Row(name(it), kind(it), it.time, if (it.kind == PastCall.Kind.MISSED) WARM else SOFT) }
        IphoneList.MESSAGES -> content.messages.map { Row(it.sender, it.text, it.time) }
    }

    private fun title(list: IphoneList) = s(list.card.title)

    /** The app and, if there is a text of its own, the sender. Without one, the title is the text. */
    private fun name(past: PastNotice) = past.notice.let { notice ->
        listOf(notice.appName.ifEmpty { s(R.string.iphone_notices) }, if (notice.message.isEmpty()) "" else notice.title).filter { it.isNotEmpty() }.joinToString("  ")
    }

    private fun name(call: PastCall) = call.name.ifEmpty { call.number }.ifEmpty { s(R.string.phone_unknown) }

    private fun kind(call: PastCall) = s(when (call.kind) {
        PastCall.Kind.INCOMING -> R.string.iphone_incoming
        PastCall.Kind.OUTGOING -> R.string.iphone_outgoing
        PastCall.Kind.MISSED -> R.string.iphone_missed
    })

    /** With the day if it is not today. */
    private fun time(at: Instant, content: IphoneContent): String {
        val time = at.atZone(zone)
        return (if (time.toLocalDate() == content.now.atZone(zone).toLocalDate()) CLOCK else DAY).format(time)
    }

    private fun box(row: Int) = RectF(EDGE, FIRST_ROW + ROW * row, WIDTH - EDGE, FIRST_ROW + ROW * row + 76)

    private companion object {
        const val ROWS = 3
        const val FIRST_ROW = 62f
        const val ROW = 82f
        const val TEXT_WIDTH = 630f
        val CLEAR = RectF(EDGE, 312f, EDGE + 150, 352f)
        val NEWER = RectF(600f, 312f, 656f, 352f)
        val OLDER = RectF(664f, 312f, 720f, 352f)
        val CLOCK: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
        val DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("M/d HH:mm")
    }
}
