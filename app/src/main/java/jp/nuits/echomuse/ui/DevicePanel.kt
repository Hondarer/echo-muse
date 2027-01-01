package jp.nuits.echomuse.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import jp.nuits.echomuse.R
import jp.nuits.echomuse.service.DeviceData
import jp.nuits.echomuse.service.DeviceScreen
import jp.nuits.echomuse.service.PagePicture
import jp.nuits.echomuse.service.ResourceHistory
import jp.nuits.echomuse.service.ResourceHistory.Measure
import jp.nuits.echomuse.ui.DisasterPanel.Companion.BACKGROUND
import jp.nuits.echomuse.ui.DisasterPanel.Companion.BACK_X
import jp.nuits.echomuse.ui.DisasterPanel.Companion.BACK_Y
import jp.nuits.echomuse.ui.DisasterPanel.Companion.BUTTON
import jp.nuits.echomuse.ui.DisasterPanel.Companion.DETAIL
import jp.nuits.echomuse.ui.DisasterPanel.Companion.DETAIL_GAP
import jp.nuits.echomuse.ui.DisasterPanel.Companion.EDGE
import jp.nuits.echomuse.ui.DisasterPanel.Companion.FAINT
import jp.nuits.echomuse.ui.DisasterPanel.Companion.HEAD
import jp.nuits.echomuse.ui.DisasterPanel.Companion.HEIGHT
import jp.nuits.echomuse.ui.DisasterPanel.Companion.SOFT
import jp.nuits.echomuse.ui.DisasterPanel.Companion.TILE
import jp.nuits.echomuse.ui.DisasterPanel.Companion.TITLE
import jp.nuits.echomuse.ui.DisasterPanel.Companion.WIDE
import jp.nuits.echomuse.ui.DisasterPanel.Companion.WIDTH
import jp.nuits.echomuse.ui.DisasterPanel.Companion.backButton
import jp.nuits.echomuse.ui.DisasterPanel.Companion.centered
import jp.nuits.echomuse.ui.DisasterPanel.Companion.fill
import jp.nuits.echomuse.ui.DisasterPanel.Companion.levelColor
import jp.nuits.echomuse.ui.DisasterPanel.Companion.line
import jp.nuits.echomuse.ui.DisasterPanel.Companion.paint
import jp.nuits.echomuse.ui.DisasterPanel.Companion.text
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

/** A page about the device. */
internal class DevicePicture(context: Context, bitmap: Bitmap, parts: List<Pair<RectF, String>>, private val content: () -> JSONObject) :
    PagePicture(context.resources, bitmap, parts) {
    override fun facts(japanese: Boolean): JSONObject = content()
}

/** The texts and numbers on the pages about the device. */
internal class DeviceWords(private val context: Context) {
    operator fun invoke(id: Int, vararg args: Any): String = context.getString(id, *args)

    fun mb(kb: Long?) = kb?.let { "${(it / 1024.0).roundToInt()} MB" } ?: NONE
    fun storage(kb: Long?) = kb?.let { if (it < 1024 * 1024) mb(it) else String.format(Locale.ROOT, "%.1f GB", it / 1024.0 / 1024) } ?: NONE
    fun percent(value: Double?) = value?.let { "${it.roundToInt()}%" } ?: NONE
    fun celsius(value: Double?) = value?.let { "${it.roundToInt()}°C" } ?: NONE
    fun count(value: Int?) = value?.toString() ?: NONE

    fun name(measure: Measure) = this(when (measure) {
        Measure.MEMORY -> R.string.resource_memory
        Measure.GRAPHICS -> R.string.resource_graphics
        Measure.THREADS -> R.string.resource_threads
        Measure.FILES -> R.string.resource_files
    })

    fun amount(measure: Measure, value: Double) = if (measure.memory) mb(value.toLong()) else "${value.roundToInt()}"

    /** Null if it is not known. */
    fun change(verdict: ResourceHistory.Verdict?, measure: Measure) =
        verdict?.growth?.get(measure)?.let { (if (it < 0 && !amount(measure, -it).startsWith("0")) "-" else "+") + amount(measure, abs(it)) }

    fun changed(verdict: ResourceHistory.Verdict?, measure: Measure) = change(verdict, measure)?.let { this(R.string.resource_change, it) } ?: this(R.string.resource_too_few)

    private companion object {
        const val NONE = "-"
    }
}

/** Draws the pages about the device in the way of [DisasterPanel]. */
internal class DevicePanel(val context: Context, private val pages: List<DevicePage> = DevicePages.ALL) {
    private val w = DeviceWords(context)

    /** Without a [page], the summary. */
    fun draw(page: DevicePage?, data: DeviceData, hours: Int): Drawable = page?.draw(this, data, hours) ?: summary(data)

    private fun picture(parts: List<Pair<RectF, String>>, facts: () -> JSONObject, draw: Canvas.() -> Unit): DevicePicture {
        val bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(BACKGROUND)
        canvas.draw()
        // The shadow behind the picture needs to know that nothing shows through.
        bitmap.setHasAlpha(false)
        bitmap.density = Bitmap.DENSITY_NONE
        return DevicePicture(context, bitmap, parts, facts)
    }

    /** The verdict and one field for each page. */
    private fun summary(data: DeviceData): Drawable {
        val boxes = grid(pages.size + 1)
        // The verdict leads to what grows.
        val rising = data.verdict?.rising.orEmpty()
        val verdictPage = if (rising.isNotEmpty() && rising.none { it.memory }) ThreadsPage else MemoryPage
        return picture((listOf(verdictPage) + pages).mapIndexed { i, page -> boxes[i] to DeviceScreen.name(page) }, { DevicePages.summary(data, pages) }) {
            val title = w(R.string.resource_title)
            text(title, EDGE, 44f, TITLE, bold = true)
            val after = EDGE + DETAIL_GAP + paint(TITLE, true).measureText(title)
            data.latest?.let { text(w(R.string.resource_now, DAY_AND_TIME.format(local(it.at, data.zone))), after, 44f, DETAIL, SOFT, maxWidth = WIDTH - EDGE - after) }
            verdict(boxes[0], data)
            pages.forEachIndexed { i, page -> page.field(data, w).let { tile(boxes[i + 1], page.icon, it) } }
        }
    }

    /** Two columns as in the summary of the disaster information, and three only if there are too many fields for it. */
    private fun grid(count: Int): List<RectF> {
        val columns = if (count <= 6) 2 else 3
        val rows = maxOf(3, (count + columns - 1) / columns)
        val width = (WIDTH - 2 * EDGE - GAP * (columns - 1)) / columns
        val height = (354f - 60 - GAP * (rows - 1)) / rows
        return List(count) { i -> RectF(0f, 0f, width, height).apply { offsetTo(EDGE + (width + GAP) * (i % columns), 60 + (height + GAP) * (i / columns)) } }
    }

    private fun Canvas.verdict(box: RectF, data: DeviceData) {
        val verdict = data.verdict ?: return
        val worst = verdict.rising.firstOrNull()
        tile(box, if (worst != null) R.drawable.ic_alert else if (verdict.known) R.drawable.ic_steady else R.drawable.ic_not_known, Field(
            w(R.string.resource_growth), w(if (worst != null) R.string.resource_rising else if (verdict.known) R.string.resource_none else R.string.resource_unknown),
            when {
                worst != null -> "${w.name(worst)} ${w.change(verdict, worst)}"
                verdict.known -> w(R.string.resource_basis)
                verdict.wait > 0 -> ((verdict.wait + 59) / 60).toInt().let { w(R.string.resource_wait, it / 60, it % 60) }
                else -> w(R.string.resource_not_idle)
            }, marked = worst != null,
        ))
    }

    private fun Canvas.tile(box: RectF, icon: Int, field: Field) {
        drawRoundRect(box, 14f, 14f, fill(TILE))
        if (field.marked) mark(box, 14f)
        val drawable = requireNotNull(context.getDrawable(icon))
        save()
        translate(box.left + 14, box.centerY() - 18)
        drawable.setBounds(0, 0, 36, 36)
        drawable.draw(this)
        restore()
        // The curve has the last day without a scale.
        val curve = field.curve?.takeIf { box.width() > 300 }
        curve?.let { curve(it, RectF(box.right - 122, box.top + 20, box.right - 14, box.bottom - 20), top(it), 1.8f) }
        val left = box.left + 62
        val room = box.right - left - if (curve != null) 134 else 12
        text(field.title, left, box.top + 27, 17f, SOFT, maxWidth = room)
        text(field.value, left, box.top + 54, 22f, bold = true, maxWidth = room)
        text(field.note, left, box.top + 78, 16f, SOFT, maxWidth = room)
    }

    private fun Canvas.mark(box: RectF, round: Float) = drawRoundRect(RectF(box).apply { inset(1f, 1f) }, round - 1, round - 1, line(levelColor(2), 2f))

    fun charts(page: ResourcePage, data: DeviceData, hours: Int): Drawable {
        val trend = data.trend(hours)
        // Larger than what is drawn, for a finger.
        val parts = listOf(ARROW to DeviceScreen.SUMMARY) + page.spans.mapIndexed { i, span -> span(i).apply { inset(-3f, -8f) } to DeviceScreen.name(page, span) }
        return picture(parts, { page.facts(data, hours) }) {
            backButton(BACK_X, BACK_Y)
            val title = w(page.title)
            text(title, HEAD, 44f, TITLE, bold = true, maxWidth = WIDE)
            val after = HEAD + DETAIL_GAP + minOf(paint(TITLE, true).measureText(title), WIDE)
            text("${DAY_AND_TIME.format(local(trend.from, data.zone))} – ${DAY_AND_TIME.format(local(trend.until, data.zone))}", after, 44f, DETAIL, SOFT, maxWidth = WIDTH - EDGE - after)

            val curves = page.curves(data, trend, w)
            val verdict = data.verdict?.takeIf { hours == DeviceScreen.DAY && abs(it.from - trend.from) < 3_600 }
            val width = (RIGHT - EDGE - CHART_GAP * (curves.size - 1)) / curves.size
            curves.forEachIndexed { i, curve ->
                val left = EDGE + (width + CHART_GAP) * i
                val lows = page.lows?.takeIf { i == 0 }?.let { verdict?.lows?.get(it) }
                chart(curve, left, left + width, trend.starts, verdict?.from ?: 0, lows, data.zone, legend = curves.size == 1)
            }
            page.figures(data, trend, w).forEachIndexed { i, figure ->
                val box = RectF(EDGE + 140 * i, 290f, EDGE + 140 * i + 132, 354f)
                drawRoundRect(box, 12f, 12f, fill(TILE))
                if (figure.marked) mark(box, 12f)
                text(figure.name, box.left + 10, 314f, 16f, SOFT, maxWidth = 114f)
                text(figure.value, box.left + 10, 342f, 22f, bold = true, maxWidth = 114f)
            }
            page.spans.forEachIndexed { i, span ->
                val box = span(i)
                val chosen = span == hours
                drawRoundRect(box, 12f, 12f, fill(if (chosen) MINT else BUTTON))
                centered(if (span == DeviceScreen.DAY) w(R.string.resource_day) else w(R.string.resource_days, span / 24), box.centerX(), 340f, 18f, if (chosen) BACKGROUND else Color.WHITE, 78f)
            }
        }
    }

    /** Ends at the bottom of the figures beside it. */
    private fun span(i: Int) = RectF(446f + 92 * i, 314f, 532f + 92 * i, 354f)

    /** [lows] are the lowest values that decided the verdict, from [since] on. */
    private fun Canvas.chart(curve: Curve, left: Float, right: Float, starts: List<Long>, since: Long, lows: List<Double>?, zone: ZoneId, legend: Boolean) {
        val plot = RectF(left + SCALE, 98f, right, 246f)
        text(curve.title, left, 82f, 17f, SOFT, maxWidth = right - left)
        var end = right
        fun key(name: String, mark: (Float) -> Unit) {
            val width = paint(15f, false).measureText(name)
            text(name, end - width, 82f, 15f, SOFT)
            mark(end - width - 8)
            end -= width + 46
        }
        if (lows != null) key(w(R.string.resource_lows)) { drawLine(it - 20, 77f, it, 77f, lowLine()) }
        if (legend && starts.isNotEmpty()) key(w(R.string.resource_start)) { drawLine(it - 4, 69f, it - 4, 84f, startLine()) }

        val top = top(curve)
        val y = { value: Double -> plot.bottom - plot.height() * (value / top).toFloat() }
        gaps(curve, plot)
        for (tick in listOf(0.0, top / 2, top)) {
            drawRect(plot.left, y(tick) - .5f, plot.right, y(tick) + .5f, fill(BUTTON))
            val label = if (tick % 1.0 == 0.0) "${tick.toInt()}" else String.format(Locale.ROOT, "%.1f", tick)
            text(label, plot.left - 8 - paint(15f, false).measureText(label), y(tick) + 5, 15f, SOFT)
        }
        for (at in starts) x(curve, plot, at).let { drawLine(it, plot.top, it, plot.bottom, startLine()) }
        lows?.forEachIndexed { i, low ->
            val from = x(curve, plot, since + i * ResourceHistory.PART_SECONDS).coerceAtLeast(plot.left)
            val to = x(curve, plot, since + (i + 1) * ResourceHistory.PART_SECONDS).coerceAtMost(plot.right)
            // Only for memory, which the chart has in MB.
            drawLine(from + 4, y(low / 1024), to - 4, y(low / 1024), lowLine())
        }
        curve(curve, plot, top, 2f)
        times(curve, plot, zone)
    }

    /** Quieter than the curve, which it explains. */
    private fun lowLine() = line(SOFT, 1.5f).apply { alpha = 170; strokeCap = Paint.Cap.BUTT; pathEffect = DashPathEffect(floatArrayOf(6f, 4f), 0f) }

    private fun startLine() = line(FAINT, 1f).apply { strokeCap = Paint.Cap.BUTT; pathEffect = DashPathEffect(floatArrayOf(3f, 3f), 0f) }

    private fun x(curve: Curve, plot: RectF, at: Long) = plot.left + plot.width() * (at - curve.from) / (curve.until - curve.from).coerceAtLeast(1L)

    /** Marks the time without a value. */
    private fun Canvas.gaps(curve: Curve, plot: RectF) {
        val have = curve.points.filter { it.second != null }.mapTo(mutableSetOf()) { it.first }
        for (at in curve.from until curve.until step curve.step) {
            // The step that has only just begun is not missing.
            if (at in have || at + curve.step > curve.until) continue
            drawRect(floor(x(curve, plot, at)), plot.top, floor(x(curve, plot, at + curve.step)), plot.bottom, Paint().apply { color = TILE })
        }
    }

    private fun Canvas.curve(curve: Curve, plot: RectF, top: Double, thickness: Float) {
        val parts = mutableListOf<MutableList<Pair<Float, Float>>>()
        var before: Long? = null
        for ((at, value) in curve.points) {
            if (value == null) continue
            // A gap in the records is a gap in the line.
            if (before == null || at - before > curve.step) parts += mutableListOf<Pair<Float, Float>>()
            val middle = (at + minOf(at + curve.step, curve.until)) / 2
            parts.last() += x(curve, plot, middle) to plot.bottom - plot.height() * (value / top).toFloat()
            before = at
        }
        for (part in parts) {
            if (part.size == 1) {
                drawCircle(part[0].first, part[0].second, 2 * thickness, fill(curve.color))
                continue
            }
            val path = Path().apply { part.forEachIndexed { i, (px, py) -> if (i == 0) moveTo(px, py) else lineTo(px, py) } }
            drawPath(Path(path).apply {
                lineTo(part.last().first, plot.bottom)
                lineTo(part.first().first, plot.bottom)
                close()
            }, below(curve.color, part.minOf { it.second }, plot.bottom))
            drawPath(path, line(curve.color, thickness))
        }
    }

    private fun Canvas.times(curve: Curve, plot: RectF, zone: ZoneId) {
        val hours = (curve.until - curve.from) / 3_600.0
        // Labels of times are about 40 wide.
        val most = plot.width() / 78
        val every = listOf(0.25, 0.5, 1.0, 3.0, 6.0, 12.0, 24.0, 48.0, 96.0).firstOrNull { hours / it <= most } ?: 168.0
        val form = DateTimeFormatter.ofPattern(if (every >= 24) "M/d" else "H:mm")
        val next = { tick: ZonedDateTime -> if (every >= 24) tick.plusDays((every / 24).toLong()) else tick.plusMinutes((every * 60).toLong()) }
        val from = local(curve.from, zone)
        var tick = from.truncatedTo(ChronoUnit.DAYS)
        while (tick < from) tick = next(tick)
        while (tick.toEpochSecond() <= curve.until) {
            val at = x(curve, plot, tick.toEpochSecond())
            val label = form.format(tick)
            val font = paint(15f, false, SOFT)
            val half = font.measureText(label) / 2
            if (at - half >= plot.left - 30 && at + half <= minOf(plot.right + 14, WIDTH - 4f)) drawText(label, at - half, plot.bottom + 22, font)
            drawRect(at - .5f, plot.bottom, at + .5f, plot.bottom + 5, fill(SOFT))
            tick = next(tick)
        }
    }

    /** The upper end of a scale from zero, with some room above the highest value. */
    private fun top(curve: Curve): Double {
        curve.top?.let { return it }
        val most = (curve.points.mapNotNull { it.second }.maxOrNull() ?: 0.0) * 1.1
        var unit = 1.0
        while (true) {
            for (step in listOf(1.0, 2.0, 4.0, 6.0, 8.0)) if (step * unit >= most) return step * unit
            unit *= 10
        }
    }

    private fun local(at: Long, zone: ZoneId) = Instant.ofEpochSecond(at).atZone(zone)

    companion object {
        /** Where to touch the arrow that leads to the summary. */
        val ARROW get() = RectF(0f, 0f, 88f, 72f)
        private const val GAP = 8f
        /** How opaque the area below a curve is at the highest point, of 255. */
        private const val BELOW = 90
        private const val RIGHT = 716f
        private const val CHART_GAP = 28f
        /** The room for the numbers of the scale. */
        private const val SCALE = 44f
        private val DAY_AND_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("M/d HH:mm")

        /** For the area below a curve: the [color] fades from the highest point of the curve, at [peak], to nothing at the [bottom]. */
        fun below(color: Int, peak: Float, bottom: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            val clear = color and 0xFFFFFF
            shader = LinearGradient(0f, peak, 0f, bottom, clear or (BELOW shl 24), clear, Shader.TileMode.CLAMP)
        }
    }
}
