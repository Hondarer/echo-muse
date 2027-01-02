package jp.nuits.echomuse.ui

import android.content.res.Resources
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import jp.nuits.echomuse.R
import jp.nuits.echomuse.ui.DisasterPanel.Companion.BACKGROUND
import jp.nuits.echomuse.ui.DisasterPanel.Companion.BUTTON
import jp.nuits.echomuse.ui.DisasterPanel.Companion.SOFT
import jp.nuits.echomuse.ui.DisasterPanel.Companion.fill
import jp.nuits.echomuse.ui.DisasterPanel.Companion.paint
import org.json.JSONArray
import org.json.JSONObject
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.time.Duration
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale
import kotlin.math.roundToInt

/** How long an allowance lasts until it starts again. [ONCE] never does, so there is no even use to aim at. */
internal enum class UsagePeriod(val key: String, val longest: Duration? = null, val start: ((ZonedDateTime) -> ZonedDateTime)? = null) {
    FIVE_HOURS("5h", Duration.ofHours(5), { it.minusHours(5) }),
    WEEK("week", Duration.ofDays(7), { it.minusWeeks(1) }),
    MONTH("month", Duration.ofDays(31), { it.minusMonths(1) }),
    ONCE("once");

    /** The field that tells the end, and the one that does not fit. */
    val end get() = if (this == ONCE) "expires" else "resets"
    val wrongEnd get() = if (this == ONCE) "resets" else "expires"

    companion object {
        val keys = entries.joinToString(", ") { it.key }
        fun of(key: String) = entries.firstOrNull { it.key == key }
    }
}

/**
 * One allowance of any service, always as what is used. [used] and [target] are percent, and [used] can be above 100.
 * [told] is the end that the service gave, and [end] is when it starts again, or for [UsagePeriod.ONCE] when it expires.
 * [target] is where even use over the whole period would be now. It is null while the reset is unknown, and always for [UsagePeriod.ONCE].
 */
internal class Usage(val name: String, val period: UsagePeriod, val used: Double, val amount: String?, private val told: ZonedDateTime?, now: ZonedDateTime) {
    /**
     * Some services begin a period only with the first use. Before, they tell no reset, or one that is always a whole period from now.
     * That time means nothing, so it is not shown.
     */
    val unused = period.start != null && used == 0.0 && (told == null || period.start.invoke(told) > now - FRESH)
    val end = told.takeUnless { unused }
    val target: Double? = end?.let {
        val start = period.start?.invoke(it) ?: return@let null
        (100.0 * Duration.between(start, now).toMillis() / Duration.between(start, it).toMillis()).coerceIn(0.0, 100.0)
    }
    /** A credit that only expires and has nothing left is of no more use, so it is not shown. */
    val gone = period == UsagePeriod.ONCE && used >= 100
    val color = when {
        period == UsagePeriod.ONCE -> GRAY
        used >= 100 -> SlideColors.of("bad", "usage")
        target != null && used > target -> SlideColors.of("caution", "usage")
        else -> SERIES[0]
    }

    fun facts(): JSONObject = JSONObject().put("name", name).put("used_percent", percent(used)).put("target_percent", target?.let(::percent) ?: JSONObject.NULL)
        .apply { if (unused) put("unused", true) }

    companion object {
        /** As bright as the teal of the other bars, without a color, because there is no target to keep. */
        const val GRAY = 0xFF969696.toInt()

        /** The clocks of the service and this device can differ a little. */
        private val SLACK = Duration.ofMinutes(5)

        /** Muse asks the service a while before it shows the slide. */
        private val FRESH = Duration.ofMinutes(15)

        /** 100 only if nothing is left. */
        fun percent(value: Double) = if (value < 100) value.roundToInt().coerceAtMost(99) else value.roundToInt()

        /** What Muse can do about a missing target, or null if none is missing. */
        fun hint(rows: List<Usage>): String? = rows.filter { it.told == null && it.period != UsagePeriod.ONCE }.takeIf { it.isNotEmpty() }?.let { missing ->
            "No target line for ${missing.joinToString(", ") { it.name }}, because resets is missing. " +
                "If you know the next reset, even as \"in about 29 days\", send the slide once more with resets as a date and time. " +
                "If the service tells none, as for an allowance that is not used yet, the slide is right as it is. Never make up a time."
        }

        /** The [slide] without the credits that are [gone], and without parts that have nothing else. Null if no part is left. */
        fun withoutGone(slide: JSONObject, now: ZonedDateTime): JSONObject? {
            val copy = JSONObject(slide.toString())
            val parts = copy.getJSONArray("parts")
            val kept = JSONArray()
            for (i in 0 until parts.length()) {
                val part = parts.getJSONObject(i)
                if (part.getString("type") == "usage") {
                    val items = part.getJSONArray("items")
                    val left = of(part, "parts[$i]", now).mapIndexedNotNull { j, row -> if (row.gone) null else items.get(j) }
                    if (left.isEmpty()) continue
                    part.put("items", JSONArray(left))
                }
                kept.put(part)
            }
            return if (kept.length() == 0) null else copy.put("parts", kept)
        }

        /** All allowances of a slide that [checkSlide] has accepted. */
        fun of(slide: JSONObject, now: ZonedDateTime): List<Usage> {
            val parts = slide.getJSONArray("parts")
            return (0 until parts.length()).flatMap { i ->
                val part = parts.getJSONObject(i)
                if (part.getString("type") == "usage") of(part, "parts[$i]", now) else emptyList()
            }
        }

        fun of(part: JSONObject, at: String, now: ZonedDateTime): List<Usage> {
            val items = part.getJSONArray("items")
            return List(items.length()) { of(items.getJSONObject(it), now, "$at.items[$it]") }
        }

        private fun of(item: JSONObject, now: ZonedDateTime, at: String): Usage {
            val limit = item.optDouble("limit", 100.0)
            val used = if (item.has("left")) limit - item.getDouble("left") else item.getDouble("used")
            val period = UsagePeriod.of(item.getString("period"))!!
            val key = period.end
            val end = if (item.isNull(key)) null else time(item.getString(key), now, "$at.$key")
            if (end != null) {
                if (end < now - SLACK) throw SlideProblem("$at.$key", "This time is over. Get the present usage, or leave $key out.")
                // "In 30 days" can be more than a month of February.
                if (period.longest != null && end > now + period.longest + SLACK) throw SlideProblem("$at.$key", "This is more than one period (${period.key}) ahead. Check resets and period.")
            }
            return Usage(item.getString("name"), period, used / limit * 100, if (item.has("limit")) amount(used, limit, item.optString("unit")) else null, end, now)
        }

        private fun time(value: String, now: ZonedDateTime, at: String): ZonedDateTime = try {
            OffsetDateTime.parse(value).atZoneSameInstant(now.zone)
        } catch (_: DateTimeParseException) {
            try {
                LocalDateTime.parse(value).atZone(now.zone)
            } catch (_: DateTimeParseException) {
                throw SlideProblem(at, "Give the date and time, such as 2027-01-04T06:00 in the time zone of this device, or with an offset.")
            }
        }

        private fun amount(used: Double, limit: Double, unit: String): String {
            val format = DecimalFormat("#,##0.##", DecimalFormatSymbols(Locale.US))
            return if (unit in listOf("$", "¥", "€", "£")) "$unit${format.format(used)} / $unit${format.format(limit)}"
            else "${format.format(used)} / ${format.format(limit)}$unit"
        }
    }
}

/** Draws the allowances of all services in the same way: a bar of what is used, and a mark where even use would be now. */
internal class UsageGraph(private val resources: Resources) {
    fun draw(canvas: Canvas, rows: List<Usage>, room: RectF, now: ZonedDateTime, at: String) {
        // From five on, there are two columns. The left one is read first.
        val columns = if (rows.size > COLUMN) 2 else 1
        val lines = (rows.size + columns - 1) / columns
        // Four in a box with a title are a little closer together, and use some of its margin.
        val tight = lines * ROW > room.height()
        val box = if (tight) RectF(room.left, room.top - MARGIN, room.right, room.bottom + MARGIN) else room
        val height = if (tight) TIGHT else ROW
        val step = minOf(box.height() / lines, MOST)
        val top = box.top + (box.height() - step * lines) / 2
        val width = (box.width() - GAP * (columns - 1)) / columns
        // All amounts of a part stand at the same place.
        val below = rows.any { row -> row.amount != null && nameRoom(row, width) < paint(NAME, true).measureText(row.name) }
        rows.forEachIndexed { i, row ->
            val left = box.left + i / lines * (width + GAP)
            val y = top + step * (i % lines) + (step - height) / 2
            canvas.row(row, RectF(left, y, left + width, y + height), now, "$at.items[$i]", tight, below)
        }
    }

    /** An amount beside it already tells that this is what is used, and the name needs the room. */
    private fun share(row: Usage, beside: Boolean) = if (beside && row.amount != null) "${Usage.percent(row.used)}%" else resources.getString(R.string.usage_used, Usage.percent(row.used))

    /** What is left for the name with the amount beside it. */
    private fun nameRoom(row: Usage, width: Float) =
        width - 12 - paint(SHARE, true).measureText(share(row, beside = true)) - (row.amount?.let { 8 + paint(SMALL, false).measureText(it) } ?: 0f)

    /** [below] puts the amount beside the time under the bar, if it is too long beside the name. */
    private fun Canvas.row(row: Usage, box: RectF, now: ZonedDateTime, at: String, tight: Boolean, below: Boolean) {
        val line = box.top + if (tight) 15 else 17
        var right = end(share(row, !below), box.right, line, SHARE, true, Color.WHITE)
        if (row.amount != null && !below) right = end(row.amount, right - 8, line, SMALL, false, SOFT)
        start(row.name, box.left, line, NAME, true, Color.WHITE, right - 12 - box.left, "$at.name")

        // On whole pixels, so that the thin mark is sharp.
        val bar = RectF(box.left, (line + if (tight) 6 else 8).roundToInt().toFloat(), box.right, (line + if (tight) 16 else 20).roundToInt().toFloat())
        drawRoundRect(bar, ROUND, ROUND, fill(BUTTON))
        // At least a little, so that it differs from none.
        if (row.used > 0) drawRoundRect(bar.left, bar.top, bar.left + maxOf(bar.width() * (row.used / 100).toFloat().coerceAtMost(1f), 2f), bar.bottom, ROUND, ROUND, fill(row.color))

        if (row.target != null) {
            val x = (bar.left + bar.width() * (row.target / 100).toFloat()).coerceIn(bar.left + 1, bar.right - 3)
            mark(x, bar.top - 1, bar.bottom + 1)
        }
        // The name tells the period.
        val note = when {
            row.unused -> resources.getString(R.string.usage_unused)
            row.end == null -> ""
            else -> resources.getString(if (row.period == UsagePeriod.ONCE) R.string.usage_expires else R.string.usage_resets, moment(row.end, now))
        }
        val base = line + if (tight) 31 else 36
        val amount = row.amount.takeIf { below }.orEmpty()
        val font = paint(SMALL, false, SOFT)
        val all = font.measureText(note) + font.measureText(amount) + if (note.isEmpty() || amount.isEmpty()) 0 else 12
        if (all * .85f > box.width()) throw SlideProblem("$at.unit", "The amount does not fit beside the time. Shorten or leave out the unit.")
        if (all > box.width()) font.textSize = SMALL * box.width() / all
        drawText(note, box.left, base, font)
        drawText(amount, box.right - font.measureText(amount), base, font)
    }

    private fun Canvas.mark(x: Float, top: Float, bottom: Float) {
        val left = x.roundToInt().toFloat()
        drawRect(left - 1, top, left + 3, bottom, fill(BACKGROUND))
        drawRect(left, top, left + 2, bottom, fill(Color.WHITE))
    }

    private fun Canvas.end(value: String, right: Float, y: Float, size: Float, bold: Boolean, color: Int): Float {
        val font = paint(size, bold, color)
        return (right - font.measureText(value)).also { drawText(value, it, y, font) }
    }

    private fun Canvas.start(value: String, x: Float, y: Float, size: Float, bold: Boolean, color: Int, room: Float, at: String) {
        val font = paint(size, bold, color)
        val wide = font.measureText(value)
        if (wide * .82f > room) throw SlideProblem(at, "Too long beside the figures. Keep about ${font.breakText(value, true, maxOf(room, 0f) / .82f, null)} characters.")
        if (wide > room) font.textSize = size * room / wide
        drawText(value, x, y, font)
    }

    private fun moment(time: ZonedDateTime, now: ZonedDateTime): String {
        val pattern = when {
            time.toLocalDate() == now.toLocalDate() -> "H:mm"
            // A bonus can last for years.
            time > now.plusMonths(10) -> "yyyy/M/d (E) H:mm"
            else -> "M/d (E) H:mm"
        }
        return DateTimeFormatter.ofPattern(pattern, resources.configuration.locales[0]).format(time)
    }

    private companion object {
        /** The most in a column. */
        const val COLUMN = 4
        const val GAP = 24f
        const val NAME = 17f
        const val SHARE = 19f
        const val ROW = 58f
        const val TIGHT = 52f
        const val MARGIN = 5f
        const val MOST = 80f
        const val ROUND = 1f
        /** Smaller than the text of other slides, because the bars matter most. */
        const val SMALL = 14f
    }
}
