package jp.nuits.echomuse.ui

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import jp.nuits.echomuse.ui.DisasterPanel.Companion.BACKGROUND
import jp.nuits.echomuse.ui.DisasterPanel.Companion.BUTTON
import jp.nuits.echomuse.ui.DisasterPanel.Companion.DETAIL
import jp.nuits.echomuse.ui.DisasterPanel.Companion.DETAIL_GAP
import jp.nuits.echomuse.ui.DisasterPanel.Companion.EDGE
import jp.nuits.echomuse.ui.DisasterPanel.Companion.HEAD
import jp.nuits.echomuse.ui.DisasterPanel.Companion.HEIGHT
import jp.nuits.echomuse.ui.DisasterPanel.Companion.SOFT
import jp.nuits.echomuse.ui.DisasterPanel.Companion.TILE
import jp.nuits.echomuse.ui.DisasterPanel.Companion.TITLE
import jp.nuits.echomuse.ui.DisasterPanel.Companion.WIDTH
import jp.nuits.echomuse.ui.DisasterPanel.Companion.fill
import jp.nuits.echomuse.ui.DisasterPanel.Companion.line
import jp.nuits.echomuse.ui.DisasterPanel.Companion.paint
import jp.nuits.echomuse.ui.DisasterPanel.Companion.text
import jp.nuits.echomuse.R
import org.json.JSONObject
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.ceil

/** Why a slide cannot be drawn, in words that let Muse correct it. */
internal class SlideProblem(val at: String, message: String) : Exception(message)

/** The colors by their job. Muse names the job and never a color. They are opaque, because a drawing can have things that lie on others. */
internal object SlideColors {
    private val named = mapOf(
        "ink" to Color.WHITE, "soft" to SOFT, "accent" to 0xFF9AF4E3.toInt(), "good" to 0xFF7BE08F.toInt(), "caution" to 0xFFF2D024.toInt(), "bad" to 0xFFFF6B6E.toInt(),
        "tile" to 0xFF353535.toInt(), "line" to 0xFF474747.toInt(), "background" to BACKGROUND, "a" to SERIES[0], "b" to SERIES[1], "c" to SERIES[2],
    )
    val names get() = named.keys.joinToString(", ")
    fun of(name: String, at: String) = named[name] ?: throw SlideProblem(at, "Unknown color \"${name.take(40)}\". Use one of: $names.")
}

/** Checked for color blindness and contrast on [BACKGROUND]. */
internal val SERIES = listOf(0xFF1FA898.toInt(), 0xFFD9822B.toInt(), 0xFF7F8CF0.toInt())

/** Draws a slide that Muse describes with data. */
internal class SlidePanel(private val resources: Resources, private val now: ZonedDateTime = ZonedDateTime.now(), private val image: (String) -> Bitmap? = { null }) {
    /** [button] is drawn where other cards have the one to go back. The title then begins beside it. */
    fun draw(slide: JSONObject, button: (Canvas.() -> Unit)? = null): Bitmap = try {
        checkSlide(slide)
        render(slide, button)
    } catch (problem: SlideProblem) {
        throw problem
    } catch (_: Exception) {
        throw SlideProblem("slide", "Check the fields and simplify the slide.")
    }

    /** The title, the detail and the time for which the slide is drawn. The words get smaller if they would reach the time. The line ends at [TOP]. */
    fun Canvas.heading(slide: JSONObject, button: (Canvas.() -> Unit)?) {
        val title = slide.getString("title")
        val detail = slide.optString("detail")
        val time = resources.getString(R.string.slide_as_of, TIME.format(now))
        val timeLeft = WIDTH - EDGE - paint(AS_OF, false).measureText(time)
        val left = if (button == null) EDGE else HEAD
        val titleWidth = paint(TITLE, true).measureText(title)
        val all = titleWidth + if (detail.isEmpty()) 0f else DETAIL_GAP + paint(DETAIL, false).measureText(detail)
        val fit = minOf(1f, (timeLeft - TIME_GAP - left) / all)
        button?.invoke(this)
        text(title, left, 44f, TITLE * fit, bold = true)
        if (detail.isNotEmpty()) text(detail, left + (titleWidth + DETAIL_GAP) * fit, 44f, DETAIL * fit, SOFT)
        text(time, timeLeft, 44f, AS_OF, SOFT)
    }

    private fun render(slide: JSONObject, button: (Canvas.() -> Unit)?): Bitmap {
        val bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val title = slide.getString("title")
        val detail = slide.optString("detail")
        val font = paint(TITLE, true)
        val room = WIDTH - 2 * EDGE
        val wide = font.measureText(title)
        if (wide > room) throw SlideProblem("title", "The title is too long. Keep about ${font.breakText(title, true, room, null)} characters.")
        if (detail.isNotEmpty()) {
            val left = EDGE + wide + DETAIL_GAP
            if (paint(DETAIL, false).measureText(detail) > WIDTH - EDGE - left) throw SlideProblem("detail", "The title and the detail do not fit into one line. Shorten one of them.")
        }
        canvas.heading(slide, button)
        val parts = slide.getJSONArray("parts")
        val share = slide.optInt("left_percent", 50) / 100f
        // Measure both lists before drawing either, so their text has the same size.
        val lists = mutableListOf<() -> Unit>()
        var common = SIZES.first()
        for (i in 0 until parts.length()) {
            val left = if (i == 0) EDGE else EDGE + (room - GAP) * share + GAP
            val right = if (parts.length() == 1 || i == 1) WIDTH - EDGE else EDGE + (room - GAP) * share
            val box = RectF(left, TOP, right, BOTTOM)
            val part = parts.getJSONObject(i)
            if (part.has("title")) {
                canvas.drawRoundRect(box, 14f, 14f, fill(TILE))
                box.inset(16f, 14f)
                canvas.fit(part.getString("title"), box.left, box.top + 18, 20f, tone(part, "accent", "parts[$i]"), box.width(), "parts[$i].title", bold = true)
                box.top += 34
            }
            val type = part.getString("type")
            val at = "parts[$i]"
            if (type == "list" || type == "steps") {
                common = minOf(common, canvas.list(part, box, at, type == "steps", null))
                lists += { canvas.list(part, box, at, type == "steps", common) }
            } else canvas.part(part, box, at)
        }
        lists.forEach { it() }
        return bitmap
    }

    private fun tone(from: JSONObject, usual: String, at: String) = SlideColors.of(from.optString("tone").ifEmpty { usual }, "$at.tone")

    private fun Canvas.part(part: JSONObject, box: RectF, at: String) = when (val kind = part.optString("type")) {
        "text" -> paragraph(part, box, at)
        "numbers" -> numbers(part, box, at)
        "table" -> table(part, box, at)
        "bars" -> bars(part, box, at)
        "line" -> curve(part, box, at)
        "usage" -> UsageGraph(resources).draw(this, Usage.of(part, at, now), box, now, at)
        "image" -> picture(part, box, at)
        "drawing" -> SlideDrawing.draw(this, part.optString("svg"), box, "$at.svg")
        else -> throw SlideProblem("$at.type", "Unknown type \"${kind.take(40)}\". Use text, list, steps, numbers, table, bars, line, usage, image or drawing.")
    }

    /** Breaks as Japanese does, and Latin words as a whole. */
    private fun wrap(value: String, font: Paint, width: Float): List<String> = buildList {
        for (paragraph in value.split('\n')) {
            var start = 0
            while (start < paragraph.length) {
                if (paragraph[start].isWhitespace()) {
                    start++
                    continue
                }
                // Only shape a short run ahead, even for a very long refusal.
                val rest = paragraph.substring(start, minOf(start + 256, paragraph.length))
                var end = font.breakText(rest, true, width, null).coerceAtLeast(Character.charCount(rest.codePointAt(0)))
                if (end < rest.length) {
                    if (word(rest[end]) && word(rest[end - 1])) end = (end downTo 1).firstOrNull { !word(rest[it - 1]) } ?: end
                    while (end > 1 && rest[end] in NOT_FIRST) end--
                }
                add(rest.substring(0, end).trimEnd())
                start += end
            }
        }
    }

    private fun word(c: Char) = c.code in 33..0x24F

    private fun Canvas.paragraph(part: JSONObject, box: RectF, at: String) {
        val value = part.optString("text")
        val color = tone(part, "ink", at)
        for (size in SIZES) {
            val font = paint(size, false, color)
            val lines = wrap(value, font, box.width())
            if (lines.size * size * LEAD > box.height()) continue
            var y = box.top + (box.height() - lines.size * size * LEAD) / 2 + size * 1.1f
            for (row in lines) { drawText(row, box.left, y, font); y += size * LEAD }
            return
        }
        val font = paint(SIZES.last(), false)
        val most = (box.height() / (SIZES.last() * LEAD)).toInt()
        val have = wrap(value, font, box.width())
        throw SlideProblem("$at.text", "Too long: ${have.size} lines, but $most fit. Keep about ${have.take(most).sumOf { it.length }} of the ${value.length} characters.")
    }

    private fun Canvas.list(part: JSONObject, box: RectF, at: String, numbered: Boolean, limit: Float?): Float {
        val items = part.getJSONArray("items")
        val rows = List(items.length()) { i -> items.optJSONObject(i)?.let { it.optString("text") to it.optString("note") } ?: (items.getString(i) to "") }
        fun lines(size: Float) = paint(size, numbered || rows.any { it.second.isNotEmpty() }).let { font ->
            rows.sumOf { wrap(it.first, font, box.width() - size * if (numbered) 1.9f else .9f).size }
        }
        var needed = 0
        // Letters a little smaller read better than a word broken into two lines.
        val largest = limit ?: SIZES.filter { it >= 24f }.minWith(compareBy({ lines(it) }, { -it }))
        for (size in SIZES.filter { it <= largest }) {
            val small = maxOf(size - 6, 16f)
            val indent = if (numbered) size * 1.9f else size * .9f
            val main = paint(size, numbered || rows.any { it.second.isNotEmpty() })
            val note = paint(small, false, SOFT)
            val set = rows.map { (text, more) -> wrap(text, main, box.width() - indent) to wrap(more, note, box.width() - indent) }
            val heights = set.map { (a, b) -> a.size * size * LEAD + b.size * small * LEAD }
            val spare = box.height() - heights.sum()
            val least = size * .3f
            if (spare < least * (rows.size - 1)) {
                needed = heights.sum().toInt() + (least * (rows.size - 1)).toInt()
                continue
            }
            if (limit == null) return size
            val gap = if (rows.size > 1) minOf(spare / rows.size, size * 1.1f) else 0f
            var top = box.top + (spare - gap * (rows.size - 1)) / 2
            set.forEachIndexed { i, (a, b) ->
                val middle = top + size * .72f
                if (numbered) {
                    drawCircle(box.left + size * .7f, middle, size * .7f, fill(SlideColors.of("accent", at)))
                    val digit = paint(size * .8f, true, BACKGROUND)
                    drawText("${i + 1}", box.left + size * .7f - digit.measureText("${i + 1}") / 2, middle + size * .29f, digit)
                } else drawCircle(box.left + size * .22f, middle, size * .17f, fill(SlideColors.of("accent", at)))
                var y = top + size * 1.05f
                for (row in a) { drawText(row, box.left + indent, y, main); y += size * LEAD }
                y -= (size - small) * .9f
                for (row in b) { drawText(row, box.left + indent, y, note); y += small * LEAD }
                top += heights[i] + gap
            }
            return size
        }
        val longest = rows.indices.maxByOrNull { rows[it].first.length + rows[it].second.length } ?: 0
        throw SlideProblem("$at.items", "Too much text: it needs $needed px of height, but ${box.height().toInt()} fit. Shorten items[$longest] first, or make two slides.")
    }

    private fun Canvas.numbers(part: JSONObject, box: RectF, at: String) {
        val items = part.getJSONArray("items")
        val across = box.width() > 400
        val count = items.length()
        for (i in 0 until count) {
            val tile = if (across) RectF(0f, 0f, (box.width() - GAP * (count - 1)) / count, box.height().coerceAtMost(190f)).apply { offsetTo(box.left + i * (width() + GAP), box.top + (box.height() - height()) / 2) }
                else RectF(0f, 0f, box.width(), (box.height() - 10 * (count - 1)) / count).apply { offsetTo(box.left, box.top + i * (height() + 10)) }
            if (!part.has("title")) drawRoundRect(tile, 14f, 14f, fill(TILE))
            val item = items.getJSONObject(i)
            val room = tile.width() - 32
            val note = item.optString("note")
            val big = if (tile.height() > 150) 58f else 38f
            val font = paint(big, true, tone(item, "ink", "$at.items[$i]"))
            val value = item.optString("value")
            val wide = font.measureText(value)
            if (wide * .55f > room) throw SlideProblem("$at.items[$i].value", "Too long for a large number. Keep about ${font.breakText(value, true, room / .55f, null)} characters.")
            if (wide > room) font.textSize = big * room / wide
            val height = 20 + big + if (note.isEmpty()) 0 else 26
            if (height > tile.height()) throw SlideProblem("$at.items[$i]", "Leave out the note or use fewer figures.")
            val top = tile.centerY() - height / 2
            fit(item.optString("label"), tile.left + 16, top + 16, 19f, SOFT, room, "$at.items[$i].label")
            drawText(value, tile.left + 16, top + 18 + big, font)
            if (note.isNotEmpty()) fit(note, tile.left + 16, top + 20 + big + 24, 18f, SOFT, room, "$at.items[$i].note")
        }
    }

    /** One line, a little smaller if needed, but never cut off without a word. */
    private fun Canvas.fit(value: String, x: Float, y: Float, size: Float, color: Int, room: Float, at: String, bold: Boolean = false) {
        val font = paint(size, bold, color)
        val wide = font.measureText(value)
        if (wide * .82f > room) throw SlideProblem(at, "Too long for its line. Keep about ${font.breakText(value, true, room / .82f, null)} characters.")
        if (wide > room) font.textSize = size * room / wide
        drawText(value, x, y, font)
    }

    private fun Canvas.table(part: JSONObject, box: RectF, at: String) {
        val columns = part.getJSONArray("columns")
        val rows = part.getJSONArray("rows")
        val cells = List(rows.length()) { r ->
            val row = rows.getJSONArray(r)
            List(row.length()) { row.get(it).toString() }
        }
        val mark = part.optInt("mark", 0) - 1
        for (size in listOf(26f, 23f, 20f)) {
            val fonts = List(columns.length()) { paint(size, it == mark) }
            val head = paint(18f, true, SOFT)
            val want = List(columns.length()) { c -> maxOf(head.measureText(columns.getString(c)), cells.maxOf { fonts[c].measureText(it[c]) }) + 24 }
            val scale = box.width() / want.sum()
            // Two lines in a cell are possible, but only if it is not much too wide.
            val widths = if (scale >= 1) want.map { it * scale } else {
                val fair = box.width() / want.size
                val over = want.sumOf { maxOf(it - fair, 0f).toDouble() }.toFloat()
                val left = box.width() - want.sumOf { minOf(it, fair).toDouble() }.toFloat()
                want.map { minOf(it, fair) + if (it > fair) left * (it - fair) / over else 0f }
            }
            val set = cells.map { row -> row.mapIndexed { c, cell -> wrap(cell, fonts[c], widths[c] - 22) } }
            if (set.any { row -> widths.indices.any { c -> row[c].any { fonts[c].measureText(it) > widths[c] - 12 } } }) continue
            val lines = set.map { row -> row.maxOf { it.size } }
            val least = lines.sumOf { (it * size * 1.25f + 12).toDouble() }.toFloat()
            if (lines.any { it > 2 } || 34 + least > box.height() || (0 until columns.length()).any { head.measureText(columns.getString(it)) > widths[it] - 20 }) continue
            val more = minOf((box.height() - 34 - least) / rows.length(), 20f)
            var x = box.left
            if (mark in widths.indices) drawRoundRect(RectF(x + widths.take(mark).sum(), box.top, x + widths.take(mark + 1).sum(), box.top + 34 + least + more * rows.length()), 12f, 12f, fill(TILE))
            for (c in widths.indices) { drawText(columns.getString(c), x + 12, box.top + 23, paint(18f, true, if (c == mark) SlideColors.of("accent", at) else SOFT)); x += widths[c] }
            var y = box.top + 34
            set.forEachIndexed { r, row ->
                val height = lines[r] * size * 1.25f + 12 + more
                drawRect(box.left, y, box.right, y + 1, fill(BUTTON))
                x = box.left
                row.forEachIndexed { c, cell ->
                    val ink = paint(size, c == mark, if (c == 0) SOFT else Color.WHITE)
                    var base = y + height / 2 - cell.size * size * .625f + size * .98f
                    for (part in cell) { drawText(part, x + 12, base, ink); base += size * 1.25f }
                    x += widths[c]
                }
                y += height
            }
            return
        }
        throw SlideProblem("$at.rows", "The table does not fit. Shorten the longest cells, or use fewer columns or rows.")
    }

    /** With all digits that Muse gave, up to six behind the point, and never with an exponent. */
    private fun number(value: Double): String = DecimalFormat("#,##0.######", DecimalFormatSymbols(Locale.US)).format(value)

    private fun Canvas.bars(part: JSONObject, box: RectF, at: String) {
        val items = part.getJSONArray("items")
        val unit = part.optString("unit")
        val values = List(items.length()) { i ->
            val value = items.getJSONObject(i).optDouble("value")
            if (!value.isFinite() || value < 0) throw SlideProblem("$at.items[$i].value", "Give a number of 0 or more.")
            value
        }
        val mark = part.optInt("mark", 0) - 1
        val names = paint(20f, false)
        val name = items.let { all -> (0 until all.length()).maxOf { names.measureText(all.getJSONObject(it).optString("name")) } }.coerceAtMost(box.width() * .38f)
        val figure = values.maxOf { paint(20f, true).measureText(number(it) + unit) }
        val left = box.left + name + 14
        val room = box.right - left - figure - 10
        if (room < 12) throw SlideProblem("$at.items", "Shorten the names or unit to leave room for the bars.")
        val step = minOf(box.height() / values.size, 54f)
        val top = box.top + (box.height() - step * values.size) / 2
        val most = values.max().takeIf { it > 0 } ?: 1.0
        values.forEachIndexed { i, value ->
            val y = top + step * (i + .5f)
            fit(items.getJSONObject(i).optString("name"), box.left, y + 7, 20f, if (i == mark) Color.WHITE else SOFT, name, "$at.items[$i].name")
            val end = left + room * (value / most).toFloat()
            val thick = minOf(step * .5f, 24f)
            // Round at the end of the value, straight at the beginning.
            drawPath(Path().apply { addRoundRect(RectF(left, y - thick / 2, maxOf(end, left + 2), y + thick / 2), floatArrayOf(0f, 0f, 4f, 4f, 4f, 4f, 0f, 0f), Path.Direction.CW) }, fill(if (mark < 0 || i == mark) SERIES[0] else 0xFF56648F.toInt()))
            text(number(value) + unit, maxOf(end, left + 2) + 8, y + 7, 20f, bold = i == mark || mark < 0)
        }
    }

    private fun Canvas.curve(part: JSONObject, box: RectF, at: String) {
        val names = part.getJSONArray("labels")
        val series = part.getJSONArray("series")
        val count = names.length()
        val all = List(series.length()) { s ->
            val values = series.getJSONObject(s).optJSONArray("values")
            if (values?.length() != count) throw SlideProblem("$at.series[$s].values", "Give $count values, one for each label.")
            List(count) { values.optDouble(it) }
        }
        val data = all.flatten().filter { it.isFinite() }
        val low = data.minOrNull() ?: throw SlideProblem("$at.series", "Give at least one number.")
        val from = part.optDouble("from", minOf(0.0, low))
        if (from > low) throw SlideProblem("$at.from", "Begin at $low or lower to include every point.")
        // Count intervals instead of adding a step that may round back to the same number.
        val span = (data.max() - from).coerceAtLeast(.001)
        val power = Math.pow(10.0, kotlin.math.floor(kotlin.math.log10(span / 3)))
        val unit = listOf(1.0, 2.0, 2.5, 5.0, 10.0).first { it * power * 3 >= span } * power
        val intervals = ceil(span / unit).toInt().coerceIn(1, 4)
        val top = from + unit * intervals
        var y0 = box.top + 6
        if (all.size > 1) {
            var x = box.left
            for (s in all.indices) {
                val name = series.getJSONObject(s).optString("name")
                if (x + 20 + paint(18f, false).measureText(name) > box.right) throw SlideProblem("$at.series[$s].name", "Shorten the series names.")
                drawCircle(x + 7, box.top + 10, 6f, fill(SERIES[s]))
                text(name, x + 20, box.top + 17, 18f)
                x += 44 + paint(18f, false).measureText(name)
            }
            y0 += 34
        }
        val small = paint(16f, false, SOFT)
        // Decimal labels should not expose the rounding of repeated binary fractions.
        val ticks = (0..intervals).map { (from.toBigDecimal() + unit.toBigDecimal() * it.toBigDecimal()).toDouble() }
        val scale = ticks.maxOf { small.measureText(number(it)) } + 10
        val last = part.optString("unit")
        val endWidth = all.maxOf { row ->
            row.lastOrNull { it.isFinite() }?.let { paint(19f, true).measureText(number(it) + last) + 11 } ?: 0f
        }
        val half = (0 until count).maxOf { small.measureText(names.getString(it)) } / 2
        val plot = RectF(box.left + maxOf(scale, half), y0 + 12, box.right - maxOf(66f, endWidth, half), box.bottom - 28)
        if (plot.width() < 40) throw SlideProblem("$at.labels", "Shorten the labels, unit or numbers to leave room for the chart.")
        val x = { i: Int -> if (count == 1) plot.centerX() else plot.left + plot.width() * i / (count - 1) }
        val y = { v: Double -> plot.bottom - plot.height() * ((v - from) / (top - from)).toFloat() }
        for (tick in ticks) {
            drawRect(plot.left, y(tick), plot.right, y(tick) + 1, fill(BUTTON))
            drawText(number(tick), plot.left - 10 - small.measureText(number(tick)), y(tick) + 6, small)
        }
        val every = ceil((0 until count).maxOf { small.measureText(names.getString(it)) + 14 } * count / plot.width()).toInt().coerceAtLeast(1)
        for (i in 0 until count step every) names.getString(i).let { drawText(it, x(i) - small.measureText(it) / 2, box.bottom - 4, small) }
        val ends = mutableListOf<Float>()
        all.forEachIndexed { s, values ->
            val path = Path()
            var open = false
            values.forEachIndexed { i, v ->
                if (!v.isFinite()) {
                    open = false
                } else {
                    if (open) path.lineTo(x(i), y(v)) else path.moveTo(x(i), y(v))
                    if (!open && values.getOrNull(i + 1)?.isFinite() != true) drawCircle(x(i), y(v), 4f, fill(SERIES[s]))
                    open = true
                }
            }
            drawPath(path, line(SERIES[s], 2.5f))
            val end = values.indexOfLast { it.isFinite() }
            if (end < 0) return@forEachIndexed
            drawCircle(x(end), y(values[end]), 7f, fill(BACKGROUND))
            drawCircle(x(end), y(values[end]), 5f, fill(SERIES[s]))
            if (ends.none { kotlin.math.abs(it - y(values[end])) < 20 }) text(number(values[end]) + last, x(end) + 11, y(values[end]) + 7, 19f, bold = true)
            ends += y(values[end])
        }
    }

    private fun Canvas.picture(part: JSONObject, box: RectF, at: String) {
        val bitmap = image(part.optString("path")) ?: throw SlideProblem("$at.path", "There is no such image on this VM.")
        val scale = maxOf(box.width() / bitmap.width, box.height() / bitmap.height)
        save()
        clipPath(Path().apply { addRoundRect(box, 14f, 14f, Path.Direction.CW) })
        drawBitmap(bitmap, null, RectF(0f, 0f, bitmap.width * scale, bitmap.height * scale).apply { offset(box.centerX() - width() / 2, box.centerY() - height() / 2) }, Paint(Paint.FILTER_BITMAP_FLAG))
        restore()
    }

    companion object {
        /** Where the line with the title ends. */
        const val TOP = 62f
        private const val AS_OF = 15f
        private const val TIME_GAP = 16f
        private val TIME = DateTimeFormatter.ofPattern("M/d HH:mm")
        private const val BOTTOM = 350f
        private const val GAP = 16f
        private const val LEAD = 1.35f
        /** Nothing smaller, so that it can be read from a little away. */
        private val SIZES = listOf(30f, 27f, 24f, 22f, 20f)
        private const val NOT_FIRST = "、。」）)・ー,.!?！？"
    }
}
