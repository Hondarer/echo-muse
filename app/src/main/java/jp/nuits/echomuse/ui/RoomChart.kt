package jp.nuits.echomuse.ui

import android.content.Context
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.Drawable
import jp.nuits.echomuse.R
import jp.nuits.echomuse.service.MusePictures
import jp.nuits.echomuse.service.CallCard
import jp.nuits.echomuse.service.DeviceScreen
import jp.nuits.echomuse.service.PagePicture
import jp.nuits.echomuse.service.RoomHistory
import jp.nuits.echomuse.service.RoomSensors
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import kotlin.math.floor

/** The graph with the values that it shows. */
internal class RoomPicture(resources: Resources, bitmap: Bitmap, private val trend: RoomHistory.Trend, private val zone: ZoneId, parts: List<Pair<RectF, String>> = emptyList()) :
    PagePicture(resources, bitmap, parts) {
    override fun facts(japanese: Boolean) = CallCard.facts(trend, zone)
}

/** Draws the brightness and the noise around the device over time, one chart above the other, as a page behind the summary of the device. */
internal class RoomChart(private val context: Context, private val zone: ZoneId = ZoneId.systemDefault()) {
    private class Plot(val top: Float, val bottom: Float)

    /** [alone] for the chat, where nothing can be touched. */
    fun draw(trend: RoomHistory.Trend, alone: Boolean = false): Drawable {
        val bitmap = Bitmap.createBitmap(MusePictures.WIDTH, MusePictures.HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(SURFACE)
        val from = local(trend.from)
        val until = local(trend.until)
        val day = DateTimeFormatter.ofPattern("M/d HH:mm")
        with(DisasterPanel) {
            val title = context.getString(R.string.room_title)
            if (!alone) canvas.backButton(BACK_X, BACK_Y)
            val left = if (alone) EDGE else HEAD
            canvas.text(title, left, 44f, TITLE, bold = true)
            val after = left + DETAIL_GAP + paint(TITLE, true).measureText(title)
            canvas.text("${day.format(from)} – ${day.format(until)}", after, 44f, DETAIL, SECONDARY, maxWidth = RIGHT - after)
        }

        val x = { at: Long -> LEFT + (RIGHT - LEFT) * (at - trend.from) / (trend.until - trend.from).coerceAtLeast(1L) }
        val end = { p: RoomHistory.Record -> minOf(p.at + trend.stepSeconds, trend.until) }
        val light = Plot(90f, 184f)
        val noise = Plot(228f, 328f)

        canvas.write(context.getString(R.string.room_light), DisasterPanel.EDGE, 77f, 17f, SOFT)
        canvas.write(context.getString(R.string.room_noise), DisasterPanel.EDGE, 214f, 17f, SOFT)
        val gaps = canvas.gaps(trend, light, x) { it.lux != null } or canvas.gaps(trend, noise, x) { it.noisePercent != null }
        if (gaps) {
            val note = context.getString(R.string.room_no_record)
            canvas.write(note, RIGHT, 77f, 15f, SOFT, Paint.Align.RIGHT)
            val left = RIGHT - font(15f, SOFT).measureText(note) - 20
            canvas.drawRect(left, 65f, left + 13, 78f, paint(GAP))
        }

        val lightY = { level: Double -> light.bottom - (light.bottom - light.top) * (level / 100).toFloat() }
        for (tick in listOf(0, 50, 100)) canvas.grid(lightY(tick.toDouble()), "$tick")
        val most = trend.points.maxOfOrNull { it.noisePercent ?: 0.0 } ?: 0.0
        val limit = listOf(20, 50, 100).first { it >= most }
        val noiseY = { percent: Double -> noise.bottom - (noise.bottom - noise.top) * (percent / limit).toFloat() }
        for (tick in listOf(0, limit / 2, limit)) canvas.grid(noiseY(tick.toDouble()), "$tick")

        canvas.light(trend, light) { p -> (x(p.at) + x(end(p))) / 2 to p.lux?.let { lightY(RoomSensors.level(it)) } }
        for (p in trend.points) {
            val percent = p.noisePercent ?: continue
            if (percent <= 0) continue
            val left = x(p.at)
            val right = x(end(p))
            // The step that has only just begun.
            if (right - left < 3) continue
            val half = ((right - left - 2) / 2).coerceIn(1f, 12f)
            val middle = (left + right) / 2
            val height = minOf(noiseY(percent), noise.bottom - 1)
            val round = minOf(4f, half, noise.bottom - height)
            canvas.drawPath(Path().apply {
                addRoundRect(RectF(middle - half, height, middle + half, noise.bottom), floatArrayOf(round, round, round, round, 0f, 0f, 0f, 0f), Path.Direction.CW)
            }, paint(NOISE))
        }
        canvas.times(from, until, trend, x)
        // The shadow behind the picture needs to know that nothing shows through.
        bitmap.setHasAlpha(false)
        bitmap.density = Bitmap.DENSITY_NONE
        return RoomPicture(context.resources, bitmap, trend, zone, if (alone) emptyList() else listOf(DevicePanel.ARROW to DeviceScreen.SUMMARY))
    }

    private fun Canvas.light(trend: RoomHistory.Trend, plot: Plot, place: (RoomHistory.Record) -> Pair<Float, Float?>) {
        val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = LIGHT
            style = Paint.Style.STROKE
            strokeWidth = 2f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        // A gap in the records is a gap in the line.
        val parts = mutableListOf<MutableList<Pair<Float, Float>>>()
        var before: Long? = null
        for (p in trend.points) {
            val (px, py) = place(p)
            if (py == null) continue
            if (before == null || p.at - before > trend.stepSeconds) parts += mutableListOf<Pair<Float, Float>>()
            parts.last() += px to py
            before = p.at
        }
        for (part in parts) {
            if (part.size == 1) {
                drawCircle(part[0].first, part[0].second, 4f, paint(LIGHT))
                continue
            }
            val path = Path().apply { part.forEachIndexed { i, (px, py) -> if (i == 0) moveTo(px, py) else lineTo(px, py) } }
            drawPath(Path(path).apply {
                lineTo(part.last().first, plot.bottom)
                lineTo(part.first().first, plot.bottom)
                close()
            }, DevicePanel.below(LIGHT, part.minOf { it.second }, plot.bottom))
            drawPath(path, line)
        }
    }

    /** Marks the time without a value. */
    private fun Canvas.gaps(trend: RoomHistory.Trend, plot: Plot, x: (Long) -> Float, known: (RoomHistory.Record) -> Boolean): Boolean {
        val have = trend.points.filter(known).mapTo(mutableSetOf()) { it.at }
        var any = false
        for (at in trend.from until trend.until step trend.stepSeconds) {
            // The step that has only just begun is not missing.
            if (at in have || at + trend.stepSeconds > trend.until) continue
            drawRect(floor(x(at)), plot.top, floor(x(at + trend.stepSeconds)), plot.bottom, Paint().apply { color = GAP })
            any = true
        }
        return any
    }

    private fun Canvas.grid(y: Float, label: String) {
        drawRect(LEFT, y - .5f, RIGHT, y + .5f, paint(GRID))
        write(label, LEFT - 8, y + 5, 15f, SOFT, Paint.Align.RIGHT)
    }

    private fun Canvas.times(from: ZonedDateTime, until: ZonedDateTime, trend: RoomHistory.Trend, x: (Long) -> Float) {
        val hours = (trend.until - trend.from) / 3_600.0
        val every = listOf(1, 2, 3, 6).first { hours / it <= 8 }
        // With minutes for one or two hours, where whole hours would be too few.
        val minutes = if (hours <= 2.5) 15L else every * 60L
        val form = DateTimeFormatter.ofPattern("H:mm")
        var tick = from.truncatedTo(ChronoUnit.DAYS)
        while (tick < from) tick = tick.plusMinutes(minutes)
        while (tick <= until) {
            val at = x(tick.toEpochSecond())
            val label = form.format(tick)
            val half = font(15f, SOFT).measureText(label) / 2
            if (at - half >= LEFT - 30 && at + half <= MusePictures.WIDTH - 4) write(label, at, 350f, 15f, SOFT, Paint.Align.CENTER)
            drawRect(at - .5f, 328f, at + .5f, 333f, paint(SOFT))
            tick = tick.plusMinutes(minutes)
        }
    }

    private fun local(at: Long) = Instant.ofEpochSecond(at).atZone(zone)

    private fun Canvas.write(text: String, x: Float, y: Float, size: Float, color: Int, align: Paint.Align = Paint.Align.LEFT) =
        drawText(text, x, y, font(size, color).apply { textAlign = align })

    private fun font(size: Float, color: Int) = paint(color).apply { textSize = size }
    private fun paint(color: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }

    companion object {
        /** Leaves room for the numbers of the scale, which begin where the title does. */
        private const val LEFT = DisasterPanel.EDGE + 34
        private const val RIGHT = 716f
        private const val SURFACE = 0xFF121F45.toInt()
        private const val GAP = 0xFF23335F.toInt()
        private const val GRID = 0xFF33457A.toInt()
        private const val SOFT = 0xFFB4C1DF.toInt()
        const val LIGHT = 0xFFC98500.toInt()
        private const val NOISE = 0xFF3987E5.toInt()
    }
}
