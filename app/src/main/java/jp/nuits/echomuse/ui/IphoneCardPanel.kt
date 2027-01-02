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
import jp.nuits.echomuse.phone.DialNumber
import jp.nuits.echomuse.phone.PastCall
import jp.nuits.echomuse.phone.PastNotice
import jp.nuits.echomuse.service.IphoneCard
import jp.nuits.echomuse.service.IphoneCards
import jp.nuits.echomuse.service.IphoneContent
import jp.nuits.echomuse.service.IphoneHistory
import jp.nuits.echomuse.service.IphoneList
import jp.nuits.echomuse.service.IphoneView
import jp.nuits.echomuse.service.ScrolledPicture
import jp.nuits.echomuse.service.ScrolledRows
import jp.nuits.echomuse.ui.DisasterPanel.Companion.BACK_X
import jp.nuits.echomuse.ui.DisasterPanel.Companion.BACK_Y
import jp.nuits.echomuse.ui.DisasterPanel.Companion.BUTTON
import jp.nuits.echomuse.ui.DisasterPanel.Companion.DETAIL
import jp.nuits.echomuse.ui.DisasterPanel.Companion.DETAIL_GAP
import jp.nuits.echomuse.ui.DisasterPanel.Companion.EDGE
import jp.nuits.echomuse.ui.DisasterPanel.Companion.HEAD
import jp.nuits.echomuse.ui.DisasterPanel.Companion.HEIGHT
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
import jp.nuits.echomuse.ui.DisasterPanel.Companion.text
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** A card about the iPhone. */
internal class IphonePicture(context: Context, bitmap: Bitmap, parts: List<Pair<RectF, String>>, rows: ScrolledRows?, start: Int, private val drawn: IphoneView, override val calls: List<PastCall>) :
    ScrolledPicture(context.resources, bitmap, parts, rows, start.toFloat()), IphoneCard {
    override val view get() = if (drawn is IphoneView.Page) drawn.copy(offset = offset.toInt()) else drawn
    override val moving get() = fling != null

    /** The text of one item is behind the list. */
    override val depth get() = if (drawn is IphoneView.Item) 2 else super.depth

    /** Muse only learns what kind of card it is. */
    override fun facts(japanese: Boolean): JSONObject = JSONObject().put("type", "iphone")
        .put("note", "Notifications, calls and messages of the user's iPhone. They are private, so they are not here. If the user asks what they say, call ${IphoneHistory.COMMAND}.")
}

/** Draws the cards about the iPhone in the way of [DisasterPanel]. */
internal class IphoneCardPanel(private val context: Context, private val zone: ZoneId = ZoneId.systemDefault()) {
    /** One item of a list. The [text] can be opened if it does not fit. */
    private class Row(val name: String, val text: String, val time: Instant, val color: Int = SOFT, val opens: String? = null, val icon: Drawable? = null) {
        /** From the edge of the tile to the text. */
        val left = if (icon == null) 18f else 80f
        val textWidth = TEXT_WIDTH - left + 18
    }

    private fun s(id: Int, vararg args: Any): String = context.getString(id, *args)

    fun draw(view: IphoneView, content: IphoneContent): Drawable = when (view) {
        IphoneView.Summary -> summary(content)
        is IphoneView.Page -> page(view.list, view.offset, content)
        is IphoneView.Item -> rows(view.list, content).firstOrNull { it.time.toEpochMilli() == view.at }?.let { item(view, it, content) }
            // It has gone in the meantime.
            ?: page(view.list, view.offset, content)
    }

    private fun picture(view: IphoneView, content: IphoneContent, parts: List<Pair<RectF, String>>, rows: ScrolledRows? = null, start: Int = 0, draw: Canvas.() -> Unit): Drawable {
        val bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.draw()
        bitmap.density = Bitmap.DENSITY_NONE
        return IphonePicture(context, bitmap, parts, rows, start, view, content.calls)
    }

    private fun summary(content: IphoneContent): Drawable {
        val notices = RectF(EDGE, 60f, WIDTH - EDGE, 202f)
        val calls = RectF(EDGE, 210f, 366f, 352f)
        val messages = RectF(374f, 210f, WIDTH - EDGE, 352f)
        return picture(IphoneView.Summary, content, listOf(notices to IphoneCards.name(IphoneList.NOTICES), calls to IphoneCards.name(IphoneList.CALLS), messages to IphoneCards.name(IphoneList.MESSAGES)) +
            if (content.calling) listOf(RectF(DIAL).apply { inset(-8f, -8f) } to IphoneCards.DIAL) else emptyList()) {
            val title = s(R.string.iphone_summary)
            text(title, EDGE, 44f, TITLE, bold = true)
            text(s(if (content.connected) R.string.iphone_connected else R.string.iphone_not_connected), EDGE + DETAIL_GAP + paint(TITLE, true).measureText(title), 44f, DETAIL, SOFT)
            if (content.calling) {
                drawRoundRect(DIAL, 12f, 12f, fill(PhoneCard.TALK))
                centered(s(R.string.dial_title), DIAL.centerX(), DIAL.top + 27, 20f, Color.WHITE, DIAL.width() - 16)
            }

            tile(notices, IphoneList.NOTICES)
            val left = notices.left + 62
            right(if (content.notices.isEmpty()) "" else s(R.string.iphone_notice_count, content.notices.size), notices.right - 14, 87f)
            if (content.notices.isEmpty()) text(s(R.string.iphone_none), left, 119f, 22f, bold = true)
            // Only from whom, because the card is there for everybody in the room.
            content.notices.take(3).forEachIndexed { i, past ->
                val y = 119f + 32 * i
                val time = time(past.time, content)
                icon(past, content).drawAt(this, left, y - 21, 26)
                val start = left + 36
                text(name(past), start, y, 21f, bold = i == 0, maxWidth = notices.right - 30 - paint(17f, false).measureText(time) - start)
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

    /** All items in one list that scrolls, the newest first. */
    private fun page(list: IphoneList, start: Int, content: IphoneContent): Drawable {
        val rows = rows(list, content)
        val clears = list == IphoneList.NOTICES && rows.isNotEmpty()
        // Larger than what is drawn, for a finger.
        val parts = listOf(DevicePanel.ARROW to IphoneCards.SUMMARY) + if (clears) listOf(RectF(CLEAR).apply { inset(-8f, -8f) } to IphoneCards.CLEAR) else emptyList()
        // Drawn while the user scrolls, so what takes time is ready.
        val times = rows.map { time(it.time, content) }
        val long = rows.map { paint(18f, false).measureText(it.text) > it.textWidth || '\n' in it.text }
        val tile = RectF(EDGE, 0f, WIDTH - EDGE, ROW - GAP)
        val items = if (rows.isEmpty()) null else ScrolledRows(rows.size, ROW, GAP, FIRST_ROW, LAST_EDGE,
            open = { i, offset -> rows[i].opens ?: if (long[i]) IphoneCards.name(list, offset.toInt(), rows[i].time) else null },
        ) { row(tile, rows[it], times[it], long[it] || rows[it].opens != null) }
        return picture(IphoneView.Page(list, start), content, parts, items, start) {
            heading(list, if (clears) s(R.string.iphone_notice_count, rows.size) else "")
            if (rows.isEmpty()) paragraph(s(when (list) {
                IphoneList.NOTICES -> R.string.iphone_no_notices
                IphoneList.CALLS -> R.string.iphone_no_calls
                IphoneList.MESSAGES -> R.string.iphone_no_messages
            }), 72f, 4)
            if (clears) {
                drawRoundRect(CLEAR, 12f, 12f, fill(BUTTON))
                centered(s(R.string.iphone_clear), CLEAR.centerX(), CLEAR.top + 26, 18f, Color.WHITE, CLEAR.width() - 16)
            }
        }
    }

    private fun Canvas.row(box: RectF, row: Row, time: String, opens: Boolean) {
        drawRoundRect(box, 12f, 12f, fill(TILE))
        row.icon?.drawAt(this, box.left + 14, box.top + 12, 52)
        text(row.name, box.left + row.left, box.top + 31, 21f, bold = true, maxWidth = box.width() - row.left - 34 - paint(17f, false).measureText(time))
        right(time, box.right - 18, box.top + 31)
        drawText(cut(row.text.replace('\n', ' '), paint(18f, false), row.textWidth), box.left + row.left, box.top + 61, paint(18f, false, row.color))
        if (opens) arrow(box.right - 25, box.top + 54, true, Color.WHITE)
    }

    private fun item(view: IphoneView.Item, row: Row, content: IphoneContent): Drawable {
        return picture(view, content, listOf(DevicePanel.ARROW to IphoneCards.name(view.list, view.offset))) {
            heading(view.list, time(row.time, content))
            row.icon?.drawAt(this, EDGE, 68f, 32)
            val left = if (row.icon == null) EDGE else EDGE + 42
            text(row.name, left, 92f, 22f, bold = true, maxWidth = WIDTH - EDGE - left)
            paragraph(row.text, 108f, 8)
        }
    }

    /** Only what fits in a line of a list. */
    private fun cut(value: String, font: Paint, room: Float) = if (font.measureText(value) <= room) value else
        value.take(font.breakText(value, true, room - font.measureText("…"), null)).trimEnd() + "…"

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
        IphoneList.NOTICES -> content.notices.map { Row(name(it), it.notice.message.ifEmpty { it.notice.title }, it.time, icon = icon(it, content)) }
        IphoneList.CALLS -> content.calls.map { Row(name(it), listOf(kind(it), content.about(it)).filter(String::isNotEmpty).joinToString(" ・ "), it.time, if (it.kind == PastCall.Kind.MISSED) WARM else SOFT,
            // One without a number leads nowhere.
            opens = if (content.calling && DialNumber.of(it.raw).isNotEmpty()) IphoneCards.name(it) else null) }
        IphoneList.MESSAGES -> content.messages.map { Row(it.sender, it.text, it.time) }
    }

    private fun icon(past: PastNotice, content: IphoneContent) = AppIcon(context, content.icons[past.notice.app])

    private fun Drawable.drawAt(canvas: Canvas, x: Float, y: Float, size: Int) {
        setBounds(x.toInt(), y.toInt(), x.toInt() + size, y.toInt() + size)
        draw(canvas)
    }

    private fun title(list: IphoneList) = s(list.card.title)

    /** The app and, if there is a text of its own, the sender. Without one, the title is the text. */
    private fun name(past: PastNotice) = past.notice.let { notice ->
        listOf(notice.appName.ifEmpty { s(R.string.iphone_notices) }, if (notice.message.isEmpty()) "" else notice.title).filter { it.isNotEmpty() }.joinToString(" / ")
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

    private companion object {
        const val FIRST_ROW = 62f
        const val ROW = 82f
        const val GAP = 6f
        /** The rows end as far from the edge of the card as the fields of the summary. */
        const val LAST_EDGE = HEIGHT - 12f
        const val TEXT_WIDTH = 630f
        val CLEAR = RectF(WIDTH - EDGE - 150, 13f, WIDTH - EDGE, 53f)
        val DIAL = RectF(WIDTH - EDGE - 170, 12f, WIDTH - EDGE, 52f)
        val CLOCK: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
        val DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("M/d HH:mm")
    }
}
