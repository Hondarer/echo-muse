package jp.nuits.echomuse.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.text.TextPaint
import android.text.TextUtils
import jp.nuits.echomuse.R
import jp.nuits.echomuse.service.DisasterView
import jp.nuits.echomuse.service.MapAreas
import jp.nuits.echomuse.service.MusePictures
import jp.nuits.echomuse.service.Quake
import jp.nuits.echomuse.service.RegionWarnings
import jp.nuits.echomuse.service.Shaking
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.abs
import kotlin.math.cos

/**
 * Draws disaster information as a picture of the call screen, so it takes the place of the captions
 * and leaves in the same way as the pictures of Muse.
 */
internal class DisasterPanel(private val context: Context, private val areas: MapAreas) {
    private val japanese = isJapanese()

    fun draw(view: DisasterView): Drawable {
        val bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(BACKGROUND)
        val sample = when (view) {
            is DisasterView.Summary -> canvas.summary(view).let { view.warnings?.sample == true || view.quake?.sample == true }
            is DisasterView.Warnings -> canvas.warnings(view).let { view.report.sample }
            is DisasterView.Earthquake -> canvas.quake(view).let { view.report.sample }
        }
        if (sample) canvas.sampleMark()
        // The shadow behind the picture needs to know that nothing shows through.
        bitmap.setHasAlpha(false)
        bitmap.density = Bitmap.DENSITY_NONE
        return BitmapDrawable(context.resources, bitmap)
    }

    private fun s(id: Int, vararg args: Any) = context.getString(id, *args)

    private fun Canvas.summary(view: DisasterView.Summary) {
        text(s(R.string.disaster_summary), 20f, 44f, 27f, bold = true)
        val title = paint(27f, true).measureText(s(R.string.disaster_summary))
        text(view.region.fullName(japanese), 36f + title, 44f, 20f, SOFT, maxWidth = 500f - title)
        val report = view.warnings
        val level = report?.level ?: 0
        tile(20f, 60f, 700f, 96f, R.drawable.ic_alert, if (level >= 2) levelColor(level) else 0)
        text(s(R.string.disaster_warnings), 82f, 88f, 17f, SOFT)
        when {
            report == null -> text(s(R.string.disaster_not_received), 82f, 126f, 22f, FAINT)
            report.warnings.isEmpty() -> text(s(R.string.disaster_none), 82f, 126f, 22f, bold = true)
            else -> chips(report, 82f, 100f, 23f, 706f)
        }
        val quake = view.quake
        tile(20f, 168f, 344f, 96f, R.drawable.ic_quake)
        text(s(R.string.disaster_last_quake), 82f, 194f, 17f, SOFT)
        if (quake == null) text(s(R.string.disaster_not_received), 82f, 226f, 21f, FAINT) else {
            text(s(R.string.disaster_quake_line, day(quake.occurred), quake.strongest.label(japanese)), 82f, 222f, 21f, bold = true, maxWidth = 272f)
            val home = quake.home?.let { s(R.string.disaster_quake_home, view.region.shortName(japanese), it.label(japanese)) }
            text(listOfNotNull(quake.place, home).joinToString(" / "), 82f, 249f, 16f, SOFT, maxWidth = 272f)
        }
        val forecast = view.forecast
        tile(376f, 168f, 344f, 96f, if (forecast == null) R.drawable.ic_sky_cloudy else skyPicture(forecast.sky).first)
        text(s(R.string.disaster_weather), 438f, 194f, 17f, SOFT)
        if (forecast == null) text(s(R.string.disaster_not_received), 438f, 226f, 21f, FAINT) else {
            text(s(R.string.weather_high_low, forecast.high, forecast.low), 438f, 222f, 21f, bold = true, maxWidth = 272f)
            forecast.rainChance?.let { text(s(R.string.weather_rain, it), 438f, 249f, 16f, SOFT) }
        }
        tile(20f, 276f, 344f, 72f, R.drawable.ic_volcano)
        text(s(R.string.disaster_volcano), 82f, 304f, 17f, SOFT)
        text(s(R.string.disaster_not_received), 82f, 333f, 21f, FAINT)
        tile(376f, 276f, 344f, 72f, R.drawable.ic_tsunami)
        text(s(R.string.disaster_tsunami), 438f, 304f, 17f, SOFT)
        text(s(R.string.disaster_not_received), 438f, 333f, 21f, FAINT)
    }

    private fun Canvas.warnings(view: DisasterView.Warnings) {
        val report = view.report
        heading(R.drawable.ic_alert, s(R.string.disaster_warnings))
        text(s(R.string.disaster_reported, view.region.fullName(japanese), clock(report.reported)), 20f, 79f, 18f, SOFT, maxWidth = 375f)
        val main = report.warnings.maxByOrNull { it.level }
        if (main == null) {
            text(s(R.string.disaster_none), 20f, 140f, 26f, bold = true, maxWidth = 375f)
        } else {
            val box = RectF(20f, 95f, 391f, 193f)
            drawRoundRect(box, 12f, 12f, fill(levelColor(main.level)))
            // The official names of some warnings begin with their level.
            val split = LEVEL.find(main.name)
            val ink = levelInk(main.level)
            if (split == null) text(main.name, 38f, 159f, 42f, ink, bold = true, maxWidth = 335f) else {
                text(split.groupValues[1], 38f, 124f, 23f, ink, bold = true)
                text(split.groupValues[2], 38f, 175f, 44f, ink, bold = true, maxWidth = 335f)
            }
            val below = chips(report.copy(warnings = report.warnings - main), 20f, 207f, 20f, 391f, rows = 2)
            if (report.period.isNotEmpty()) {
                text(s(R.string.disaster_period), 20f, below + 32f, 19f, SOFT)
                text(report.period, 20f, below + 64f, 24f, bold = true, maxWidth = 371f)
            }
        }
        val region = view.region
        map(411f, region.latitude, region.longitude, 2.3) { code -> report.around[code]?.takeIf { it >= 2 }?.let(::levelColor) ?: LAND }
            .home(region.latitude, region.longitude, region.shortName(japanese))
    }

    private fun Canvas.quake(view: DisasterView.Earthquake) {
        val quake = view.report
        heading(R.drawable.ic_quake, s(R.string.disaster_quake))
        text(s(R.string.disaster_quake_time, day(quake.occurred), clock(quake.reported)), 20f, 79f, 18f, SOFT, maxWidth = 330f)
        shaking(RectF(20f, 95f, 173f, 183f), s(R.string.disaster_strongest), quake.strongest)
        shaking(RectF(183f, 95f, 337f, 183f), view.region.shortName(japanese), quake.home)
        val facts = listOfNotNull(
            s(R.string.disaster_epicenter) to quake.place,
            quake.magnitude?.let { s(R.string.disaster_magnitude) to "M $it" },
            quake.depthKm?.let { s(R.string.disaster_depth) to "$it km" },
        )
        facts.forEachIndexed { row, (name, value) ->
            text(name, 20f, 217f + 31 * row, 19f, FAINT)
            text(value, if (japanese) 72f else 120f, 217f + 31 * row, 20f, bold = true, maxWidth = if (japanese) 262f else 214f)
        }
        wrapped(quake.tsunami, 20f, 322f, 19f, 320f)
        val region = view.region
        val width = maxOf(3.4, abs(quake.longitude - region.longitude) * 1.7, abs(quake.latitude - region.latitude) * 2.2).coerceAtMost(14.0)
        val map = map(357f, (quake.latitude + region.latitude) / 2, (quake.longitude + region.longitude) / 2, width) { LAND }
        // The strongest come first, and weaker ones that would cover them are left out.
        val taken = mutableListOf<Pair<Float, Float>>()
        for (place in quake.places.sortedByDescending { it.shaking }) {
            val x = map.x(place.longitude)
            val y = map.y(place.latitude)
            if (x !in 372f..WIDTH - 14f || y !in 14f..HEIGHT - 14f || taken.any { abs(it.first - x) < 30 && abs(it.second - y) < 30 }) continue
            taken += x to y
            val box = RectF(x - 14, y - 14, x + 14, y + 14)
            drawRoundRect(box, 6f, 6f, fill(shakingColor(place.shaking)))
            drawRoundRect(box, 6f, 6f, line(OUTLINE, 2f))
            // The mark is small, so it has "5-" and "5+" in every language.
            centered(place.shaking.english, x, y + 7, 20f, shakingInk(place.shaking))
        }
        val x = map.x(quake.longitude)
        val y = map.y(quake.latitude)
        for ((color, thickness) in listOf(Color.WHITE to 11f, RED to 6f)) {
            val pen = line(color, thickness)
            drawLine(x - 12, y - 12, x + 12, y + 12, pen)
            drawLine(x - 12, y + 12, x + 12, y - 12, pen)
        }
        outlined(s(R.string.disaster_epicenter), x, y + 38, center = true)
    }

    private fun Canvas.shaking(box: RectF, title: String, shaking: Shaking?) {
        drawRoundRect(box, 12f, 12f, fill(shaking?.let(::shakingColor) ?: TILE))
        val ink = shaking?.let(::shakingInk) ?: Color.WHITE
        centered(title, box.centerX(), box.top + 27, 18f, ink, box.width() - 12)
        centered(shaking?.label(japanese) ?: "-", box.centerX(), box.bottom - 12, 44f, ink)
    }

    private class MapView(private val canvas: Canvas, private val left: Float, private val latitude: Double, private val longitude: Double, degrees: Double) {
        private val scale = (WIDTH - left) / degrees
        private val stretch = 1 / cos(Math.toRadians(latitude))

        fun x(at: Double) = (left + (WIDTH - left) / 2 + (at - longitude) * scale).toFloat()
        fun y(at: Double) = (HEIGHT / 2 - (at - latitude) * scale * stretch).toFloat()

        fun home(latitude: Double, longitude: Double, name: String) {
            val x = x(longitude)
            val y = y(latitude)
            canvas.drawCircle(x, y, 9f, fill(OUTLINE))
            canvas.drawCircle(x, y, 7f, fill(Color.WHITE))
            canvas.drawCircle(x, y, 3.4f, fill(OUTLINE))
            canvas.outlined(name, x + 14, y + 7)
        }
    }

    /** Fills the panel from [left] to its right edge, [degrees] of longitude wide. */
    private fun Canvas.map(left: Float, latitude: Double, longitude: Double, degrees: Double, color: (String) -> Int): MapView {
        val map = MapView(this, left, latitude, longitude, degrees)
        save()
        clipRect(left, 0f, WIDTH.toFloat(), HEIGHT.toFloat())
        drawColor(SEA)
        val border = line(OUTLINE, 1.1f)
        for (area in areas.all) {
            val inside = fill(color(area.code))
            for (points in area.outlines) {
                val path = Path()
                for (i in points.indices step 2) {
                    val x = map.x(points[i].toDouble())
                    val y = map.y(points[i + 1].toDouble())
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                path.close()
                drawPath(path, inside)
                drawPath(path, border)
            }
        }
        restore()
        val credit = paint(12f, false, SOFT)
        drawText(s(R.string.disaster_map_credit), WIDTH - 8 - credit.measureText(s(R.string.disaster_map_credit)), HEIGHT - 8f, credit)
        return map
    }

    private fun Canvas.heading(icon: Int, title: String) {
        icon(icon, 20f, 17f, 34)
        text(title, 64f, 44f, 27f, bold = true, maxWidth = 270f)
    }

    private fun Canvas.icon(id: Int, x: Float, y: Float, size: Int) {
        val icon = requireNotNull(context.getDrawable(id))
        save()
        translate(x, y)
        icon.setBounds(0, 0, size, size)
        icon.draw(this)
        restore()
    }

    private fun Canvas.tile(x: Float, y: Float, width: Float, height: Float, icon: Int, edge: Int = 0) {
        val box = RectF(x, y, x + width, y + height)
        drawRoundRect(box, 14f, 14f, fill(TILE))
        if (edge != 0) drawRoundRect(box.apply { inset(1f, 1f) }, 13f, 13f, line(edge, 2f))
        icon(icon, x + 14, y + (height - 36) / 2, 36)
    }

    /** Names of warnings in the color of their level. Those without room become a number. Returns the lower edge. */
    private fun Canvas.chips(report: RegionWarnings, left: Float, top: Float, size: Float, right: Float, rows: Int = 1): Float {
        val font = paint(size, true)
        val height = size * 1.75f
        var x = left
        var row = 0
        val warnings = report.warnings.sortedByDescending { it.level }
        for ((i, warning) in warnings.withIndex()) {
            val width = font.measureText(warning.name) + size * 1.1f
            val last = row == rows - 1
            val rest = if (last && i < warnings.lastIndex) 50f else 0f
            if (x > left && x + width + rest > right) {
                if (last) {
                    text("+${warnings.size - i}", x + 2, top + row * (height + 8) + size * 1.23f, size, SOFT, bold = true)
                    break
                }
                row++
                x = left
            }
            val y = top + row * (height + 8)
            drawRoundRect(RectF(x, y, minOf(x + width, right), y + height), 8f, 8f, fill(levelColor(warning.level)))
            text(warning.name, x + size * .55f, y + size * 1.23f, size, levelInk(warning.level), bold = true, maxWidth = right - x - size)
            x += width + 8
        }
        return if (warnings.isEmpty()) top - 12 else top + row * (height + 8) + height
    }

    private fun Canvas.sampleMark() {
        val label = s(R.string.disaster_sample)
        val font = paint(14f, false)
        val width = font.measureText(label) + 20
        val box = RectF(WIDTH - 10 - width, 8f, WIDTH - 10f, 34f)
        drawRoundRect(box, 13f, 13f, fill(0xC0000000.toInt()))
        drawRoundRect(box, 13f, 13f, line(0x90FFFFFF.toInt(), 1f))
        drawText(label, box.left + 10, 26f, font)
    }

    private fun Canvas.wrapped(value: String, x: Float, y: Float, size: Float, width: Float) {
        val font = paint(size, true, MINT)
        val fits = font.breakText(value, true, width, null)
        val end = if (fits >= value.length) fits else value.lastIndexOf(' ', fits).takeIf { it > 0 } ?: fits
        drawText(value, 0, end, x, y, font)
        if (end < value.length) text(value.substring(end).trim(), x, y + size * 1.3f, size, MINT, bold = true, maxWidth = width)
    }

    private fun day(at: Instant): String {
        val time = LocalDateTime.ofInstant(at, ZoneId.systemDefault())
        return if (time.toLocalDate() == LocalDate.now()) s(R.string.disaster_today, CLOCK.format(time))
        else DateTimeFormatter.ofPattern("M/d HH:mm").format(time)
    }

    private fun clock(at: Instant): String = CLOCK.format(LocalDateTime.ofInstant(at, ZoneId.systemDefault()))

    private companion object {
        const val WIDTH = MusePictures.WIDTH
        const val HEIGHT = MusePictures.HEIGHT
        const val BACKGROUND = 0xFF121F45.toInt()
        const val TILE = 0xFF23335F.toInt()
        const val SEA = 0xFF0A2447.toInt()
        const val LAND = 0xFF3A4A72.toInt()
        const val OUTLINE = 0xFF0C1735.toInt()
        const val SOFT = SECONDARY
        const val FAINT = 0xFFB4C1DF.toInt()
        const val RED = 0xFFE5383B.toInt()
        val LEVEL = Regex("""^(レベル\s?\d|Level \d)\s*(.+)$""")
        val CLOCK: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

        /** Close to the colors that the weather agency uses for the levels. */
        fun levelColor(level: Int) = when {
            level >= 5 -> 0xFF0C000C.toInt()
            level == 4 -> 0xFFAA00AA.toInt()
            level == 3 -> RED
            else -> 0xFFF2D024.toInt()
        }

        fun levelInk(level: Int) = if (level >= 3) Color.WHITE else OUTLINE

        fun shakingColor(shaking: Shaking) = when (shaking) {
            Shaking.ONE -> 0xFFC9D3EA
            Shaking.TWO -> 0xFF4AA8FF
            Shaking.THREE -> 0xFF3F6BFF
            Shaking.FOUR -> 0xFFFAE696
            Shaking.FIVE_LOW -> 0xFFFFE600
            Shaking.FIVE_HIGH -> 0xFFFF9900
            Shaking.SIX_LOW -> 0xFFFF2800
            Shaking.SIX_HIGH -> 0xFFA50021
            Shaking.SEVEN -> 0xFFB40068
        }.toInt()

        fun shakingInk(shaking: Shaking) = if (shaking == Shaking.THREE || shaking >= Shaking.SIX_LOW) Color.WHITE else OUTLINE

        fun fill(color: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }

        fun line(color: Int, thickness: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = Paint.Style.STROKE
            strokeWidth = thickness
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        fun paint(size: Float, bold: Boolean, color: Int = Color.WHITE) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = size
            this.color = color
            typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        }

        fun Canvas.text(
            value: String, x: Float, y: Float, size: Float, color: Int = Color.WHITE, bold: Boolean = false, maxWidth: Float = Float.MAX_VALUE,
        ) {
            val font = paint(size, bold, color)
            // A little smaller is better than cut off.
            val width = font.measureText(value)
            if (width > maxWidth) font.textSize = maxOf(size * maxWidth / width, size * .75f)
            val shown = if (width > maxWidth) TextUtils.ellipsize(value, font, maxWidth, TextUtils.TruncateAt.END) else value
            drawText(shown, 0, shown.length, x, y, font)
        }

        fun Canvas.centered(value: String, x: Float, y: Float, size: Float, color: Int, maxWidth: Float = Float.MAX_VALUE) {
            val font = paint(size, true, color)
            val width = font.measureText(value)
            if (width > maxWidth) font.textSize = size * maxWidth / width
            drawText(value, x - font.measureText(value) / 2, y, font)
        }

        fun Canvas.outlined(value: String, x: Float, y: Float, center: Boolean = false) {
            val font = paint(19f, true)
            val left = if (center) x - font.measureText(value) / 2 else x
            font.style = Paint.Style.STROKE
            font.strokeWidth = 5f
            font.strokeJoin = Paint.Join.ROUND
            font.color = OUTLINE
            drawText(value, left, y, font)
            font.style = Paint.Style.FILL
            font.color = Color.WHITE
            drawText(value, left, y, font)
        }
    }
}
