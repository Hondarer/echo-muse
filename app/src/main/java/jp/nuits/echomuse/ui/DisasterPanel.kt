package jp.nuits.echomuse.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.text.TextPaint
import android.text.TextUtils
import jp.nuits.echomuse.R
import jp.nuits.echomuse.service.CardPlace
import jp.nuits.echomuse.service.CoastTsunami
import jp.nuits.echomuse.service.DisasterPicture
import jp.nuits.echomuse.service.Disasters
import jp.nuits.echomuse.service.DisasterView
import jp.nuits.echomuse.service.EarlyWarning
import jp.nuits.echomuse.service.EarlyWarningScreen
import jp.nuits.echomuse.service.GreatQuake
import jp.nuits.echomuse.service.HeatAlert
import jp.nuits.echomuse.service.MapAreas
import jp.nuits.echomuse.service.MusePictures
import jp.nuits.echomuse.service.Outlook
import jp.nuits.echomuse.service.RainLevel
import jp.nuits.echomuse.service.RainRadar
import jp.nuits.echomuse.service.RainScreen
import jp.nuits.echomuse.service.Region
import jp.nuits.echomuse.service.RiverFlood
import jp.nuits.echomuse.service.RegionWarnings
import jp.nuits.echomuse.service.Shaking
import jp.nuits.echomuse.service.Sky
import jp.nuits.echomuse.service.TsunamiLevel
import jp.nuits.echomuse.service.Typhoon
import jp.nuits.echomuse.service.Volcanoes
import jp.nuits.echomuse.service.Warning
import jp.nuits.echomuse.service.WeekForecast
import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos

/**
 * Draws disaster information as a picture of the call screen, so it takes the place of the captions
 * and leaves in the same way as the pictures of Muse.
 */
internal class DisasterPanel(private val context: Context, private val areas: MapAreas, private val coasts: () -> MapAreas) {
    private val japanese = isJapanese()

    fun draw(view: DisasterView): Drawable {
        val bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val sample = when (view) {
            is DisasterView.Summary -> canvas.summary(view).let { view.sample }
            is DisasterView.Hours -> canvas.hours(view).let { view.report.sample }
            is DisasterView.Words -> canvas.words(view).let { view.report.sample }
            is DisasterView.Week -> canvas.week(view).let { view.report.sample || view.heat.any { it.sample } }
            is DisasterView.Mountains -> canvas.mountains(view).let { view.report.sample }
            is DisasterView.News -> canvas.news(view).let { view.report.sample }
            is DisasterView.Warnings -> canvas.warnings(view).let { view.report.sample }
            is DisasterView.Earthquake -> canvas.quake(view).let { view.report.sample }
            is DisasterView.Sea -> canvas.sea(view).let { view.report.sample }
            is DisasterView.GreatQuakes -> canvas.greatQuake(view).let { view.reports.first().sample }
            is DisasterView.Typhoons -> canvas.typhoon(view).let { view.reports.first().sample }
            is DisasterView.Rivers -> canvas.river(view).let { view.reports.first().sample }
            is DisasterView.Rainfall -> canvas.rain(view).let { view.rain?.sample == true }
        }
        if (sample) canvas.sampleMark()
        bitmap.density = Bitmap.DENSITY_NONE
        // Larger than what is drawn, for a finger.
        val arrow = listOf(RectF(0f, 0f, 88f, 72f) to "portal")
        return DisasterPicture(context.resources, bitmap, view, when (view) {
            is DisasterView.Summary -> listOf(
                RectF(20f, 60f, 720f, 158f) to "warnings",
                field(0, 0) to "weather", field(1, 0) to "${RainScreen.VIEW}0",
                field(0, 1) to if (view.tsunami?.coasts.isNullOrEmpty()) "earthquake" else "tsunami", field(1, 1) to "volcano",
                // A little larger than what is drawn, because the marks are small.
            ) + marks(view).map { RectF(it.box.left - 3, 0f, it.box.right + 3, 58f) to it.view }
            is DisasterView.Rainfall -> arrow + RainRadar.MAPS.mapIndexed { i, minutes -> rainButton(i).apply { inset(-3f, -8f) } to "${RainScreen.VIEW}$minutes" } +
                // With the times above them, and without a gap between them.
                view.rain?.frames.orEmpty().let { steps -> steps.mapIndexed { i, step -> rainCell(i, steps.size).apply { inset(-1.5f, 0f); top = 180f; bottom = 250f } to "${RainScreen.VIEW}${step.minutes}" } }
            is DisasterView.Warnings -> if (view.outlook == null) arrow else arrow + (RectF(OUTLOOK).apply { inset(-6f, -10f) } to "outlook")
            // It belongs to the warnings.
            is DisasterView.Hours -> listOf(arrow.single().first to "warnings")
            is DisasterView.Earthquake -> arrow + turns(view.place, QUAKE_RIGHT, Disasters.QUAKE)
            // A card of its own, which does not belong to the summary.
            is DisasterView.News -> turns(view.place, WIDTH - EDGE, Disasters.NEWS_VIEW)
            else -> arrow
        })
    }

    /** In the size of the buttons of a notice. The right one leads to the report before and ends at [edge]. */
    private fun turnButton(right: Boolean, edge: Float) = (if (right) edge - 56 else edge - 120).let { RectF(it, 312f, it + 56, 352f) }

    /** Where to touch the buttons of [turnButtons]. One without a target takes the touch all the same, so that it does not lead back. */
    private fun turns(place: CardPlace?, edge: Float, view: String) = if (place == null || place.count < 2) emptyList() else
        listOf(false to place.newer, true to place.older).map { (right, id) -> turnButton(right, edge).apply { inset(-4f, -8f) } to id?.let { view + it }.orEmpty() }

    private fun Canvas.turnButtons(place: CardPlace?, edge: Float) {
        if (place == null || place.count < 2) return
        turnButton(false, edge).let { position(s(R.string.notice_position, place.number, place.count), it.left - POSITION_GAP, it.bottom) }
        for ((right, id) in listOf(false to place.newer, true to place.older)) {
            val button = turnButton(right, edge)
            drawRoundRect(button, 12f, 12f, fill(if (id != null) BUTTON else OFF))
            arrow(button.centerX(), button.centerY(), right, if (id != null) Color.WHITE else OFF_ARROW)
        }
    }

    private fun field(column: Int, row: Int) = (20f + 354 * column to 168f + 94 * row).let { (x, y) -> RectF(x, y, x + 346, y + 86) }

    /** The picture of an early warning for the whole screen. The view draws the waves over it. */
    fun early(warning: EarlyWarning, region: Region, home: String, quakeAreas: MapAreas): EarlyWarningScreen {
        val bitmap = Bitmap.createBitmap(EARLY_WIDTH, EARLY_HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(if (warning.cancelled) EARLY_BACKGROUND else ALARM)
        val inner = EARLY_MAP - 56
        canvas.text(s(R.string.early_title), 28f, 78f, 50f, bold = true, maxWidth = inner)
        val expected = warning.areas[home]
        canvas.text(
            s(if (warning.cancelled) R.string.early_cancelled else if ((expected?.strongest ?: Shaking.ONE) >= Shaking.FOUR) R.string.early_strong else R.string.early_weak),
            28f, 124f, 27f, bold = warning.cancelled, maxWidth = inner,
        )
        if (!warning.cancelled) {
            // For less than 4 the source does not say how strong it will be here.
            val shaking = expected?.strongest ?: warning.strongest
            val box = RectF(28f, 146f, EARLY_MAP - 28, 290f)
            canvas.drawRoundRect(box, 16f, 16f, fill(shaking?.let(::shakingColor) ?: EARLY_TILE))
            val ink = shaking?.let(::shakingInk) ?: Color.WHITE
            canvas.text(if (expected != null) s(R.string.early_here, region.shortName(japanese)) else s(R.string.early_anywhere), 50f, 182f, 21f, ink, maxWidth = inner - 44)
            val value = when {
                expected == null -> shaking?.label(japanese) ?: "-"
                expected.to == null -> s(R.string.early_or_more, expected.from.label(japanese))
                expected.to <= expected.from -> expected.from.label(japanese)
                else -> s(R.string.early_range, expected.from.label(japanese), expected.to.label(japanese))
            }
            canvas.text(s(R.string.early_intensity, value), 50f, 262f, 66f, ink, bold = true, maxWidth = inner - 44)
        }
        val facts = listOfNotNull(warning.place.ifEmpty { null }, warning.magnitude?.let { "M $it" }, warning.depth.ifEmpty { null }?.let { s(R.string.early_depth, it) })
        canvas.text(facts.joinToString(" / "), 28f, 332f, 20f, maxWidth = inner)
        val time = DateTimeFormatter.ofPattern("HH:mm:ss").format(LocalDateTime.ofInstant(warning.reported, ZoneId.systemDefault()))
        canvas.text(s(R.string.early_reported, time), 28f, 366f, 20f, maxWidth = inner)
        if (!warning.cancelled) canvas.text(s(R.string.early_note), 28f, 446f, 17f, EARLY_FAINT, maxWidth = inner)
        val latitude = warning.latitude ?: region.latitude
        val longitude = MapFrame.shortWay(warning.longitude ?: region.longitude, region.longitude)
        val width = maxOf(3.6, abs(longitude - region.longitude) * 1.7, abs(latitude - region.latitude) * 1.9).coerceAtMost(16.0)
        val frame = MapFrame.around(region.latitude, region.longitude, listOf(latitude to longitude), EARLY_WIDTH - EARLY_MAP, EARLY_HEIGHT.toFloat())
        val map = canvas.map(
            EARLY_MAP, frame.latitude, frame.longitude, maxOf(width, frame.degrees),
            shapes = quakeAreas, right = EARLY_WIDTH, bottom = EARLY_HEIGHT, sea = EARLY_SEA, outline = EARLY_OUTLINE,
        ) { code -> warning.areas[code]?.takeIf { !warning.cancelled }?.let { shakingColor(it.strongest) } ?: EARLY_LAND }
        val known = warning.latitude != null && warning.longitude != null
        if (known) canvas.cross(map.x(longitude), map.y(latitude))
        map.homeInside(region.latitude, region.longitude, region.shortName(japanese))
        if (warning.sample) canvas.sampleMark(EARLY_WIDTH)
        bitmap.setHasAlpha(false)
        bitmap.density = Bitmap.DENSITY_NONE
        return EarlyWarningScreen(
            warning, BitmapDrawable(context.resources, bitmap), map.x(longitude), map.y(latitude), if (known) map.pixelsPerKm else 0f,
        )
    }

    private fun s(id: Int, vararg args: Any) = context.getString(id, *args)

    private val DisasterView.Summary.sample
        get() = rain?.sample == true || (listOf(warnings, quake, tsunami, outlook, week, volcanoes) + bulletins + hazards.all).any { it?.sample == true }

    private fun Canvas.summary(view: DisasterView.Summary) {
        text(s(R.string.disaster_summary), EDGE, 44f, TITLE, bold = true)
        val after = EDGE + DETAIL_GAP + paint(TITLE, true).measureText(s(R.string.disaster_summary))
        val marks = marks(view)
        if (marks.isEmpty()) beside(view.region.fullName(japanese), after, view.sample)
        for (mark in marks) {
            drawRoundRect(mark.box, 9f, 9f, fill(levelColor(mark.level)))
            text(mark.label, mark.box.left + 12, 41f, 19f, levelInk(mark.level), bold = true, maxWidth = mark.box.width() - 24)
        }
        // What is dangerous right now stands beside the warnings, in the color of a warning. The sign has the color of the worst.
        val report = view.warnings?.let { report -> report.copy(warnings = view.bulletins.map { Warning(it.name, if (it.severe) 5 else 3) } + report.warnings) }
        tile(20f, 60f, 700f, 98f)
        warningSign(34f, 91f, report?.level ?: 0)
        text(s(R.string.disaster_warnings), 82f, 84f, 17f, SOFT)
        when {
            report == null -> text(s(R.string.disaster_not_received), 82f, 122f, 22f, FAINT)
            report.warnings.isEmpty() -> text(s(R.string.disaster_none), 82f, 120f, 22f, bold = true)
            else -> chips(report, 82f, 92f, 20f, 706f)
        }
        period(view.outlook, maxOf(2, view.warnings?.level ?: 0))?.let { text(it, 82f, 148f, 16f, SOFT, maxWidth = 620f) }

        val quake = view.quake
        val tsunami = view.tsunami
        val worst = (tsunami?.home?.takeIf { it.level > TsunamiLevel.FORECAST } ?: tsunami?.coasts?.maxByOrNull { it.level })?.takeIf { it.level > TsunamiLevel.FORECAST }
        val today = view.week?.days?.first()
        val heat = view.hazards.heat.firstOrNull()
        val near = view.volcanoes?.main?.takeIf { it.near }
        val count = view.volcanoes?.all?.count { it.numbered && it.level >= 3 } ?: 0
        small(
            0, 0, skyPicture(today?.sky ?: Sky.CLOUDY).first, s(R.string.disaster_weather_today), today?.let(::weather),
            heat?.let { s(R.string.disaster_heat_line, it.title(japanese), weekday(it.date)) } ?: today?.let(::range),
        )
        rainField(view)
        small(
            0, 1, if (worst == null) R.drawable.ic_quake else R.drawable.ic_tsunami, s(R.string.disaster_quake_tsunami),
            worst?.level?.label(japanese) ?: quake?.let { s(R.string.disaster_quake_strongest, it.strongest.label(japanese)) },
            worst?.name ?: quake?.let { day(it.occurred) },
        )
        small(
            1, 1, R.drawable.ic_volcano, s(R.string.disaster_volcano),
            view.volcanoes?.let { near?.let(::levelName) ?: s(R.string.disaster_volcano_no_change) },
            near?.let(::volcano) ?: view.volcanoes?.let { if (count == 0) s(R.string.disaster_volcano_high_none) else s(R.string.disaster_volcano_high, count) },
        )
    }

    private fun Canvas.rainField(view: DisasterView.Summary) {
        val rain = view.rain
        val title = s(R.string.rain_field)
        if (rain == null) return small(1, 0, R.drawable.ic_sky_rain, title, null, null, missing = if (view.rainLoading) R.string.rain_loading else R.string.disaster_not_received)
        val now = rain.home[0]
        small(
            1, 0, R.drawable.ic_sky_rain, title,
            when {
                rain.begins != null -> s(R.string.rain_short_begins, clock(rain.begins.at))
                rain.ends != null -> s(R.string.rain_short_ends, clock(rain.ends.at))
                now != null -> s(if (rain.home.all { it != null }) R.string.rain_short_goes_on else R.string.rain_short_on_and_off)
                else -> s(R.string.rain_short_none)
            },
            // The standby card can have read the radar a while ago, and then less than an hour is left.
            if (now == null && rain.begins == null) if (rain.frames[0].minutes == 0) s(R.string.rain_short_hour) else s(R.string.rain_short_until, clock(rain.frames.last().at)) else s(R.string.rain_short_now, s(rainName(now, short = true))),
        )
    }

    private class Mark(val box: RectF, val label: String, val level: Int, val view: String)

    /** What is there only now and then has no field of its own, but a mark at the top of the summary. */
    private fun marks(view: DisasterView.Summary): List<Mark> {
        val rivers = view.hazards.rivers
        val typhoons = view.hazards.typhoons
        val found = listOfNotNull(
            view.hazards.greatQuakes.firstOrNull()?.let { Triple(it.name(japanese), greatQuakeLevel(it.stage), "great_quake") },
            rivers.firstOrNull()?.let { Triple(s(R.string.disaster_mark, it.river, s(R.string.disaster_level, it.level)) + if (rivers.size > 1) " +${rivers.size - 1}" else "", it.level, "flood") },
            typhoons.firstOrNull()?.let { Triple(it.title(japanese) + if (typhoons.size > 1) " +${typhoons.size - 1}" else "", 2, "typhoon") },
        )
        val font = paint(19f, true)
        var x = EDGE + DETAIL_GAP + paint(TITLE, true).measureText(s(R.string.disaster_summary))
        // The mark of a sample stands in the corner.
        var space = WIDTH - (if (view.hazards.all.any { it.sample }) 176f else 20f) - x - 8 * (found.size - 1)
        // The short ones first, so that they leave their rest to the long ones.
        val widths = found.map { font.measureText(it.first) + 24 }
        val given = FloatArray(found.size)
        widths.withIndex().sortedBy { it.value }.forEachIndexed { done, (i, width) ->
            given[i] = minOf(width, space / (found.size - done))
            space -= given[i]
        }
        return found.mapIndexed { i, (label, level, target) -> Mark(RectF(x, 17f, x + given[i], 51f), label, level, target).also { x = it.box.right + 8 } }
    }

    /** One of the four smaller fields of the summary. */
    private fun Canvas.small(column: Int, row: Int, icon: Int, title: String, value: String?, note: String?, missing: Int = R.string.disaster_not_received) {
        val x = field(column, row).left
        val y = field(column, row).top
        // The icon and the text stand where those of the warnings above do.
        tile(x, y, 346f, 86f)
        icon(icon, x + 14, y + 25, 36)
        text(title, x + 62, y + 24, 17f, SOFT, maxWidth = 270f)
        if (value == null) text(s(missing), x + 62, y + 56, 22f, FAINT, maxWidth = 270f) else text(value, x + 62, y + 51, 22f, bold = true, maxWidth = 270f)
        if (note != null) text(note, x + 62, y + 75, 16f, SOFT, maxWidth = 270f)
    }

    /** From when until when there is a warning of this level, in words. */
    private fun period(outlook: Outlook?, level: Int): String? {
        val (from, until) = outlook?.from(Instant.now())?.span(level) ?: return null
        val steps = outlook.times.last().plus(Outlook.STEP)
        return if (until >= steps) s(R.string.disaster_period_open, hour(from)) else s(R.string.disaster_period_span, hour(from), hour(until, after = from))
    }

    /** The day is left out if it is today or the one of [after]. */
    private fun hour(at: Instant, after: Instant = Instant.now()): String {
        val time = LocalDateTime.ofInstant(at, ZoneId.systemDefault())
        val clock = s(R.string.disaster_hour, time.hour)
        return if (time.toLocalDate() in listOf(LocalDate.now(), LocalDateTime.ofInstant(after, ZoneId.systemDefault()).toLocalDate())) clock else "${weekday(time.toLocalDate())} $clock"
    }

    private fun weekday(date: LocalDate): String = when (date) {
        LocalDate.now() -> s(R.string.disaster_day_today)
        LocalDate.now().plusDays(1) -> s(R.string.disaster_day_tomorrow)
        else -> date.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.getDefault())
    }

    private fun weather(day: WeekForecast.Day) = if (japanese) day.weather else s(skyPicture(day.sky).second)

    private fun range(day: WeekForecast.Day) = "${day.high?.let { "$it°" } ?: "-"} / ${day.low?.let { "$it°" } ?: "-"}"

    private fun volcano(volcano: Volcanoes.Volcano) = if (japanese) volcano.name else volcano.english

    private fun levelName(volcano: Volcanoes.Volcano) = if (volcano.numbered) s(R.string.disaster_level, volcano.level) else volcano.label

    private fun Canvas.hours(view: DisasterView.Hours) {
        val report = view.report
        val after = heading(s(R.string.disaster_outlook), WIDE)
        beside(s(R.string.disaster_reported, view.region.shortName(japanese), clock(report.reported)), after, report.sample)
        val steps = minOf(report.times.size, STEPS)
        // The dangers that come first, and then the usual ones to fill the table.
        val rows = report.rows.sortedByDescending { it.strongest }.let { rows -> rows.filter { it.strongest >= 2 }.ifEmpty { rows }.let { it + (rows - it.toSet()) } }.take(DANGERS)
        val left = 118f
        val width = (WIDTH - 20f - left) / steps
        for (step in 0 until steps) {
            val time = LocalDateTime.ofInstant(report.times[step], ZoneId.systemDefault())
            centered(s(R.string.disaster_hour, time.hour), left + width * (step + .5f), 84f, 16f, SOFT, width - 4)
        }
        rows.forEachIndexed { i, row ->
            val top = 94f + 45 * i
            text(row.danger, 20f, top + 27, 19f, maxWidth = left - 28)
            for (step in 0 until steps) {
                val level = row.levels[step]
                val box = RectF(left + width * step + 2, top, left + width * (step + 1) - 2, top + 39)
                drawRoundRect(box, 7f, 7f, fill(if (level >= 2) levelColor(level) else TILE))
                if (level >= 2) centered(
                    if (row.numbered) "$level" else s(if (level == 2) R.string.disaster_mark_advisory else if (level < 5) R.string.disaster_mark_warning else R.string.disaster_mark_emergency),
                    box.centerX(), top + 27, 19f, levelInk(level),
                )
            }
        }
        val calm = rows.all { it.strongest < 2 }
        text(s(if (calm) R.string.disaster_outlook_calm else R.string.disaster_outlook_note), 20f, 346f, if (calm) 20f else 15f, if (calm) Color.WHITE else FAINT, bold = calm, maxWidth = 700f)
    }

    private fun Canvas.words(view: DisasterView.Words) {
        val report = view.report
        val region = view.region
        heading(s(R.string.disaster_bulletin))
        below(s(R.string.disaster_reported, region.fullName(japanese), clock(report.reported)), 375f)
        val color = levelColor(if (report.severe) 5 else 3)
        drawRoundRect(RectF(20f, 95f, 391f, 159f), 12f, 12f, fill(color))
        text(report.name, 38f, 138f, 32f, bold = true, maxWidth = 335f)
        paragraph(report.text.replace("\n", " "), 20f, 192f, 20f, 371f, lines = 6)
        val home = areas.at(region.latitude, region.longitude).code
        map(411f, region.latitude, region.longitude, 2.3) { if (it == home) color else LAND }.home(region.latitude, region.longitude, region.shortName(japanese))
    }

    private fun Canvas.week(view: DisasterView.Week) {
        val report = view.report
        val days = report.days.take(DAYS)
        val after = heading(s(R.string.disaster_forecast), WIDE)
        val area = areas.at(view.region.latitude, view.region.longitude)
        beside(s(R.string.disaster_reported, if (japanese) area.name else area.english, day(report.reported)), after, report.sample || view.heat.any { it.sample })
        val width = 700f / days.size
        days.forEachIndexed { i, day ->
            val box = RectF(20f + width * i + 3, 62f, 20f + width * (i + 1) - 3, 240f)
            drawRoundRect(box, 12f, 12f, fill(TILE))
            val x = box.centerX()
            centered(weekday(day.date), x, 86f, 18f, if (day.date.dayOfWeek == DayOfWeek.SUNDAY) WARM else if (day.date.dayOfWeek == DayOfWeek.SATURDAY) COOL else Color.WHITE)
            icon(skyPicture(day.sky).first, x - 21, 94f, 42)
            val words = weather(day).let { it.split(TURN, 2) }
            words.forEachIndexed { line, word -> centered(word, x, (if (words.size == 1) 164f else 155f) + 19 * line, 16f, Color.WHITE, box.width() - 8) }
            val high = day.high?.let { "$it°" } ?: "-"
            val low = day.low?.let { "$it°" } ?: "-"
            val font = paint(20f, true, WARM)
            val start = x - (font.measureText("$high $low")) / 2
            drawText(high, start, 204f, font)
            drawText(low, start + font.measureText("$high "), 204f, paint(20f, true, COOL))
            centered(day.rain?.let { "$it%" } ?: "-", x, 230f, 16f, FAINT)
        }
        drawRoundRect(RectF(23f, 250f, 717f, 350f), 12f, 12f, fill(TILE))
        // With a third line, the other two move together.
        val heat = view.heat.take(2)
        val first = if (heat.isEmpty()) 284f else 277f
        val second = if (heat.isEmpty()) 328f else 308f
        if (heat.isNotEmpty()) {
            text(s(R.string.disaster_heat_short), 38f, 339f, 17f, FAINT, maxWidth = 160f)
            var left = 208f
            for (alert in heat) {
                val label = "${weekday(alert.date)} ${alert.title(japanese)}"
                val width = paint(17f, true).measureText(label) + 20
                drawRoundRect(RectF(left, 319f, left + width, 346f), 6f, 6f, fill(heatColor(alert)))
                text(label, left + 10, 339f, 17f, bold = true)
                left += width + 10
            }
            val index = heat.singleOrNull()?.index
            if (index != null) text(s(R.string.disaster_heat_index, index), left, 339f, 17f, maxWidth = 706 - left)
        }
        text(s(R.string.disaster_risks), 38f, first, 17f, FAINT, maxWidth = 160f)
        var x = 208f
        // Only a few fit. The report has them in the order of the days.
        for (risk in report.risks.sortedWith(compareBy({ !it.high }, { it.date })).take(3).sortedBy { it.date }) {
            val name = "${weekday(risk.date)} ${risk.danger}"
            val font = paint(18f, false)
            if (x + font.measureText(name) + 40 > 710) break
            drawText(name, x, first, font)
            x += font.measureText(name) + 8
            drawRoundRect(RectF(x, first - 20, x + 28, first + 7), 6f, 6f, fill(levelColor(if (risk.high) 3 else 2)))
            centered(s(if (risk.high) R.string.disaster_risk_high else R.string.disaster_risk_medium), x + 14, first, 17f, levelInk(if (risk.high) 3 else 2))
            x += 46
        }
        if (report.risks.isEmpty()) text(s(R.string.disaster_risks_none), 208f, first, 18f)
        text(s(R.string.disaster_trend), 38f, second, 17f, FAINT, maxWidth = 160f)
        val trend = report.trend
        text(
            if (trend == null) s(R.string.disaster_not_received)
            else s(R.string.disaster_trend_line, SHORT_DATE.format(trend.from), SHORT_DATE.format(trend.to), s(when (trend.step) {
                -3, -2 -> R.string.disaster_trend_much_lower
                -1 -> R.string.disaster_trend_lower
                0 -> R.string.disaster_trend_usual
                1 -> R.string.disaster_trend_higher
                else -> R.string.disaster_trend_much_higher
            })),
            208f, second, 18f, if (trend == null) FAINT else Color.WHITE, maxWidth = 500f,
        )
    }

    private fun Canvas.mountains(view: DisasterView.Mountains) {
        val report = view.report
        val region = view.region
        val main = report.main
        heading(s(R.string.disaster_volcano_title))
        below(s(R.string.disaster_reported, region.fullName(japanese), day(main?.reported ?: report.reported)), 375f)
        val color = main?.let { volcanoColor(it.level) } ?: TILE
        val ink = if (main != null && main.level in 2..3) OUTLINE else Color.WHITE
        drawRoundRect(RectF(20f, 95f, 391f, 183f), 12f, 12f, fill(color))
        if (main == null) text(s(R.string.disaster_volcano_none), 38f, 147f, 25f, ink, bold = true, maxWidth = 335f) else {
            text(volcano(main), 38f, 132f, 29f, ink, bold = true, maxWidth = 335f)
            text(listOfNotNull(levelName(main), main.label.takeIf { main.numbered && it.isNotEmpty() }).joinToString(" "), 38f, 168f, 21f, ink, bold = true, maxWidth = 335f)
        }
        val eruption = report.eruptions.maxWithOrNull(compareBy({ it.near }, { it.at }))
        val falls = report.ash.filter { it.falls.isNotEmpty() }
        val counts = (5 downTo 2).mapNotNull { level -> report.all.count { it.numbered && it.level == level }.takeIf { it > 0 }?.let { s(R.string.disaster_volcano_level_count, level, it) } }
        val rows = listOfNotNull(
            (s(R.string.disaster_volcano_near) to s(R.string.disaster_volcano_no_change)).takeIf { report.all.none { it.near && it.level >= 2 } },
            eruption?.let { s(R.string.disaster_eruption) to "${it.name} ${day(it.at)} ${it.plume}".trim() },
            (s(R.string.disaster_ash) to if (falls.isEmpty()) s(R.string.disaster_ash_none, region.shortName(japanese)) else falls.joinToString { "${it.name} ${it.falls}" })
                .takeIf { report.ash.isNotEmpty() },
            s(R.string.disaster_country) to counts.joinToString(" / ").ifEmpty { s(R.string.disaster_volcano_none) },
        )
        rows.forEachIndexed { row, (name, value) ->
            val y = 220f + 37 * row
            text(name, 20f, y, 18f, FAINT, maxWidth = 66f)
            text(value, 92f, y, 19f, bold = true, maxWidth = 300f)
        }
        // The map always shows both the user and the volcano that the text is about, also at the other end of the country.
        // Others that can affect the user belong to it too. Without any, it shows what is around the user.
        val seen = report.all.filter { it === main || it.near && it.level >= 2 }.map { it.latitude to it.longitude }
        val frame = MapFrame.around(region.latitude, region.longitude, seen, WIDTH - 411f, HEIGHT.toFloat())
        val map = map(411f, frame.latitude, frame.longitude, frame.degrees) { LAND }
        val place = region.shortName(japanese)
        val home = map.x(region.longitude) to map.y(region.latitude)
        val mark = main?.let { map.x(it.longitude) to map.y(it.latitude) }?.let { (x, y) -> RectF(x - 18, y - 18, x + 18, y + 16) }
        fun placeBox(left: Boolean) = (18 + paint(19f, true).measureText(place)).let { RectF(home.first - if (left) it else 10f, home.second - 14, home.first + if (left) 10f else it, home.second + 14) }
        // The name of the place gives way to the volcano, and to the edge of the map.
        val homeLeft = listOf(false, true).firstOrNull { left -> placeBox(left).let { it.left >= 415 && it.right <= WIDTH - 4 && (mark == null || !RectF.intersects(it, mark)) } }
            ?: (mark != null && mark.centerX() >= home.first)
        val taken = mutableListOf(placeBox(homeLeft))
        for (volcano in report.all.filter { it.numbered || it.level >= 2 }.sortedWith(compareByDescending<Volcanoes.Volcano> { it === main }.thenByDescending { it.level }.thenByDescending { it.near })) {
            val x = map.x(volcano.longitude)
            val y = map.y(volcano.latitude)
            if (x !in 428f..WIDTH - 16f || y !in 18f..HEIGHT - 30f) continue
            val name = volcano(volcano).substringBefore('（').substringBefore(" (")
            val length = paint(16f, true).measureText(name)
            fun box(left: Boolean) = if (left) RectF(x - 20 - length, y - 16, x + 16, y + 16) else RectF(x - 16, y - 16, x + 20 + length, y + 16)
            val left = listOf(false, true).firstOrNull { left -> box(left).let { box -> box.left >= 415 && box.right <= WIDTH - 4 && taken.none { RectF.intersects(it, box) } } }
                // The one that the text is about is never left out.
                ?: if (volcano === main) x < home.first else continue
            taken += box(left)
            val shape = Path().apply { moveTo(x, y - 15); lineTo(x + 16, y + 12); lineTo(x - 16, y + 12); close() }
            drawPath(shape, line(OUTLINE, 5f))
            drawPath(shape, fill(volcanoColor(volcano.level)))
            centered(if (volcano.numbered) "${volcano.level}" else "!", x, y + 9, 16f, if (volcano.level <= 3) OUTLINE else Color.WHITE)
            save()
            clipRect(411, 0, WIDTH, HEIGHT)
            outlined(name, if (left) x - 20 - length else x + 20, y + 7, size = 16f)
            restore()
        }
        map.home(region.latitude, region.longitude, place, homeLeft)
    }

    /** The lines of the sender are one text, so all of them look the same. */
    private fun Canvas.news(view: DisasterView.News) {
        val report = view.report
        // What the sender calls it, which can change.
        val title = report.source.ifEmpty { s(R.string.disaster_news) }
        text(title, EDGE, 44f, TITLE, bold = true, maxWidth = WIDE)
        beside(s(R.string.disaster_news_time, day(report.reported)), EDGE + DETAIL_GAP + minOf(paint(TITLE, true).measureText(title), WIDE), report.sample)
        val box = RectF(EDGE, 62f, WIDTH - EDGE, if ((view.place?.count ?: 1) > 1) 300f else 340f)
        drawRoundRect(box, 14f, 14f, fill(TILE))
        val width = box.width() - 48
        val room = { size: Float -> ((box.height() - 24) / (size * NEWS_LINE)).toInt() }
        val (size, lines) = NEWS_SIZES.map { it to report.lines.flatMap { line -> broken(line, paint(it, true), width) } }
            .let { all -> all.firstOrNull { (size, lines) -> lines.size <= room(size) && lines.size == report.lines.size && size >= NEWS_WHOLE } ?: all.firstOrNull { (size, lines) -> lines.size <= room(size) } ?: all.last() }
        val font = paint(size, true)
        val shown = if (lines.size <= room(size)) lines else lines.take(room(size) - 1) + lines[room(size) - 1].let { it.take(font.breakText(it, true, width - font.measureText("…"), null)) + "…" }
        // In the middle of the box, by what is seen of a line and not by its height, which depends on the fonts of the device.
        val first = box.centerY() - (shown.size - 1) * size * NEWS_LINE / 2 + size * .37f
        shown.forEachIndexed { i, line -> drawText(line, box.left + 24, first + i * size * NEWS_LINE, font) }
        turnButtons(view.place, WIDTH - EDGE)
    }

    private fun Canvas.warnings(view: DisasterView.Warnings) {
        val report = view.report
        heading(s(R.string.disaster_warnings), if (view.outlook == null) 320f else OUTLOOK.left - HEAD - 12)
        if (view.outlook != null) {
            drawRoundRect(OUTLOOK, 12f, 12f, fill(BUTTON))
            text(s(R.string.disaster_outlook_button), OUTLOOK.left + 16, 40f, 18f, bold = true, maxWidth = 66f)
            arrow(OUTLOOK.right - 17, OUTLOOK.centerY(), true, Color.WHITE)
        }
        below(s(R.string.disaster_reported, view.region.fullName(japanese), clock(report.reported)), 375f)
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
            val period = report.period.ifEmpty { period(view.outlook, main.level).orEmpty() }
            if (period.isNotEmpty()) {
                text(s(R.string.disaster_period), 20f, below + 32f, 19f, SOFT)
                text(period, 20f, below + 64f, 24f, bold = true, maxWidth = 371f)
            }
        }
        val region = view.region
        map(411f, region.latitude, region.longitude, 2.3) { code -> report.around[code]?.takeIf { it >= 2 }?.let(::levelColor) ?: LAND }
            .home(region.latitude, region.longitude, region.shortName(japanese))
        legend(419f, 8f, report.around.values.map { it.coerceAtMost(5) }.filter { it >= 2 }.distinct().sortedDescending())
    }

    /** What the colors of the areas mean. */
    private fun Canvas.legend(left: Float, top: Float, levels: List<Int>) {
        if (levels.isEmpty()) return
        val names = levels.map { s(when (it) {
            2 -> R.string.disaster_legend_advisory
            3 -> R.string.disaster_legend_warning
            4 -> R.string.disaster_legend_danger
            else -> R.string.disaster_legend_emergency
        }) }
        val font = paint(16f, true)
        drawRoundRect(RectF(left, top, left + 42 + names.maxOf(font::measureText), top + 10 + 24 * levels.size), 8f, 8f, fill(0xC0000000.toInt()))
        levels.forEachIndexed { i, level ->
            val y = top + 9 + 24 * i
            val box = RectF(left + 9, y, left + 25, y + 16)
            drawRoundRect(box, 4f, 4f, fill(levelColor(level)))
            // The color of the highest level is nearly black.
            drawRoundRect(box, 4f, 4f, line(0x90FFFFFF.toInt(), 1f))
            drawText(names[i], left + 33, y + 14, font)
        }
    }

    private fun Canvas.quake(view: DisasterView.Earthquake) {
        val quake = view.report
        heading(s(R.string.disaster_quake))
        below(s(R.string.disaster_quake_time, day(quake.occurred), clock(quake.reported)), 330f)
        shaking(RectF(20f, 91f, 173f, 173f), s(R.string.disaster_strongest), quake.strongest)
        shaking(RectF(183f, 91f, 337f, 173f), 
            // The first report has only the strongest intensity of a larger area.
            quake.places.takeIf { quake.early }?.firstOrNull { it.latitude == view.region.latitude && it.longitude == view.region.longitude }?.name ?: view.region.shortName(japanese),
            quake.home,
        )
        val long = view.long
        val facts = listOfNotNull(
            s(R.string.disaster_epicenter) to quake.place.ifEmpty { s(R.string.disaster_epicenter_unknown) },
            // Without room for one more line, the depth goes beside the magnitude.
            quake.magnitude?.let { s(R.string.disaster_magnitude) to listOfNotNull("M $it", if (long == null) null else quake.depthKm?.let { "${s(R.string.disaster_depth)} $it km" }).joinToString(" / ") },
            if (long != null) null else quake.depthKm?.let { s(R.string.disaster_depth) to "$it km" },
            long?.let {
                s(R.string.disaster_long_shaking) to s(
                    R.string.disaster_long_shaking_line, s(R.string.disaster_long_shaking_class, it.strongest), view.region.shortName(japanese),
                    it.home?.let { home -> s(R.string.disaster_long_shaking_class, home) } ?: s(R.string.disaster_long_shaking_none),
                )
            },
        )
        facts.forEachIndexed { row, (name, value) ->
            text(name, 20f, 201f + 27 * row, 19f, FAINT, maxWidth = if (japanese) 48f else 94f)
            text(value, if (japanese) 72f else 120f, 201f + 27 * row, 20f, bold = true, maxWidth = if (japanese) 262f else 214f)
        }
        wrapped(if (quake.withdrawn) s(R.string.disaster_withdrawn) else quake.tsunami, 20f, 281f, 18f, 317f)
        turnButtons(view.place, QUAKE_RIGHT)
        val region = view.region
        // Without an epicenter, the place that shook most stands for it.
        val strongest = quake.places.maxByOrNull { it.shaking }
        val latitude = quake.latitude ?: strongest?.latitude ?: region.latitude
        val longitude = MapFrame.shortWay(quake.longitude ?: strongest?.longitude ?: region.longitude, region.longitude)
        val width = maxOf(3.4, abs(longitude - region.longitude) * 1.7, abs(latitude - region.latitude) * 2.2).coerceAtMost(14.0)
        // Far away the margins become smaller, but both places stay on the map.
        val frame = MapFrame.around(region.latitude, region.longitude, listOf(latitude to longitude), WIDTH - 357f, HEIGHT.toFloat())
        val map = map(357f, frame.latitude, frame.longitude, maxOf(width, frame.degrees)) { LAND }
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
        // The mark of a place that shook stands for the user too. Without one there, nothing else would show where the user is.
        val home = map.x(region.longitude) to map.y(region.latitude)
        if (taken.none { abs(it.first - home.first) < 30 && abs(it.second - home.second) < 30 }) map.homeInside(region.latitude, region.longitude, region.shortName(japanese))
        if (quake.early) return
        val x = map.x(longitude)
        val y = map.y(latitude)
        cross(x, y)
        outlined(s(R.string.disaster_epicenter), x, y + 38, center = true)
    }

    /** The states of the agency are sentences, for which there is no room. */
    private fun arrival(coast: CoastTsunami): String = when {
        coast.arrival != null -> clock(coast.arrival)
        coast.state.isEmpty() -> "-"
        "ただちに" in coast.state -> s(R.string.disaster_tsunami_soon)
        else -> s(R.string.disaster_tsunami_arrived)
    }

    private fun Canvas.cross(x: Float, y: Float) {
        for ((color, thickness) in listOf(Color.WHITE to 11f, RED to 6f)) {
            val pen = line(color, thickness)
            drawLine(x - 12, y - 12, x + 12, y + 12, pen)
            drawLine(x - 12, y + 12, x + 12, y - 12, pen)
        }
    }

    private fun Canvas.sea(view: DisasterView.Sea) {
        val report = view.report
        val region = view.region
        heading(s(R.string.disaster_tsunami_title))
        below(s(R.string.disaster_reported, region.fullName(japanese), clock(report.reported)), 361f)
        val home = report.home?.takeIf { it.level > TsunamiLevel.FORECAST }
        // The place of the user comes first, also when it is worse elsewhere.
        val rows = report.coasts.sortedWith(
            compareByDescending<CoastTsunami> { it.code in report.near && it.level > TsunamiLevel.FORECAST }.thenByDescending { it.level }.thenBy { it.arrival ?: Instant.MIN },
        )
        val main = home ?: rows.firstOrNull()
        if (main == null) {
            text(s(if (report.withdrawn) R.string.disaster_withdrawn else R.string.disaster_none), 20f, 140f, 26f, bold = true, maxWidth = 361f)
        } else {
            drawRoundRect(RectF(20f, 95f, 381f, 183f), 12f, 12f, fill(tsunamiColor(main.level)))
            val ink = if (main.level >= TsunamiLevel.WARNING) Color.WHITE else OUTLINE
            text(main.level.label(japanese), 38f, 141f, 38f, ink, bold = true, maxWidth = 325f)
            text(if (home != null) s(R.string.disaster_tsunami_home, main.name) else main.name, 38f, 170f, 18f, ink, bold = true, maxWidth = 325f)
            val shown = rows.take(if (rows.size > ROWS) ROWS - 1 else ROWS)
            shown.forEachIndexed { row, coast ->
                val y = 213f + 29 * row
                drawCircle(26f, y - 7, 5f, fill(tsunamiColor(coast.level)))
                text(coast.name, 38f, y, 18f, SOFT, maxWidth = 158f)
                text(arrival(coast), 204f, y, 18f, bold = true, maxWidth = 88f)
                text(coast.measured.substringAfterLast(' ').ifEmpty { coast.height }.ifEmpty { "-" }, 300f, y, 18f, if (coast.measured.isEmpty()) Color.WHITE else MINT, bold = true, maxWidth = 81f)
            }
            if (rows.size > shown.size) text(s(R.string.disaster_tsunami_more, rows.size - shown.size), 38f, 213f + 29 * shown.size, 17f, FAINT)
            when (home?.level) {
                TsunamiLevel.ADVISORY -> s(R.string.disaster_leave_sea)
                TsunamiLevel.WARNING, TsunamiLevel.MAJOR -> s(R.string.disaster_leave_coast)
                else -> null
            }?.let { text(it, 20f, 346f, 21f, bold = true, maxWidth = 361f) }
        }
        val levels = report.coasts.associate { it.code to it.level }
        // Near the user if that coast is in danger, and otherwise all coasts where something is in force.
        val seen = coasts().all.filter { (levels[it.code] ?: return@filter false) > TsunamiLevel.FORECAST }
            .filter { home == null || it.distanceKm(region.latitude, region.longitude) < NEAR_KM }.map { it.middle } + (region.latitude to region.longitude)
        val latitude = (seen.minOf { it.first } + seen.maxOf { it.first }) / 2
        val longitude = (seen.minOf { it.second } + seen.maxOf { it.second }) / 2
        val width = maxOf(
            3.2, (seen.maxOf { it.second } - seen.minOf { it.second }) * 1.4,
            // The map is about as wide as it is high.
            (seen.maxOf { it.first } - seen.minOf { it.first }) * 1.4 / cos(Math.toRadians(latitude)),
        )
        val map = map(396f, latitude, longitude, width, credit = false) { LAND }
        save()
        clipRect(396f, 0f, WIDTH.toFloat(), HEIGHT.toFloat())
        for (coast in coasts().all.sortedBy { levels[it.code] }) {
            val pen = line(tsunamiColor(levels[coast.code] ?: continue), 6f)
            for (points in coast.outlines) drawPath(map.path(points), pen)
        }
        restore()
        map.home(region.latitude, region.longitude, region.shortName(japanese))
        credit()
    }

    private fun Canvas.greatQuake(view: DisasterView.GreatQuakes) {
        val report = view.reports.first()
        heading(report.title(japanese), WIDE)
        below(s(R.string.disaster_reported, view.region.fullName(japanese), day(report.reported)), 410f)
        val level = greatQuakeLevel(report.stage)
        drawRoundRect(RectF(20f, 95f, 430f, 159f), 12f, 12f, fill(if (report.urgent) levelColor(level) else TILE))
        text(report.name(japanese), 38f, 139f, 34f, if (report.urgent) levelInk(level) else Color.WHITE, bold = true, maxWidth = 374f)
        paragraph(report.text.replace("\n", " "), 20f, 190f, 18f, 410f, lines = 6)
        text(
            when (report.stage) {
                GreatQuake.Stage.CAUTION, GreatQuake.Stage.ALERT -> s(R.string.disaster_great_quake_until, SHORT_DATE.format(LocalDateTime.ofInstant(report.until, ZoneId.systemDefault())))
                GreatQuake.Stage.INVESTIGATING -> s(R.string.disaster_great_quake_result)
                else -> s(R.string.disaster_great_quake_everyday)
            },
            20f, 346f, 19f, MINT, bold = true, maxWidth = 410f,
        )
        val color = if (report.urgent) levelColor(level) else 0xFF5B74B8.toInt()
        val nankai = report.sea == GreatQuake.Sea.NANKAI
        val map = map(446f, if (nankai) 33.0 else 40.4, if (nankai) 133.4 else 141.0, if (nankai) 17.5 else 11.0) { if (it.take(2) in report.sea.prefectures) color else LAND }
        if (map.x(view.region.longitude) > 456) map.home(view.region.latitude, view.region.longitude, "")
        outlined(s(if (report.urgent) R.string.disaster_great_quake_map else R.string.disaster_great_quake_area), 456f, 62f, size = 16f)
    }

    private fun Canvas.typhoon(view: DisasterView.Typhoons) {
        val report = view.reports.first()
        val region = view.region
        val now = report.now
        heading(report.title(japanese) + if (japanese && report.kana.isNotEmpty()) " (${report.kana})" else if (report.name.isNotEmpty()) " (${report.name})" else "")
        val more = if (view.reports.size > 1) s(R.string.disaster_typhoon_more, view.reports.size - 1) else null
        val kind = listOf(now.size, now.strength).filter { it.isNotEmpty() }.joinToString("・").ifEmpty { "-" }
        // With the number of the others, only the time itself has room.
        below(if (more == null) s(R.string.disaster_reported, kind, day(report.reported)) else "$kind / $more / ${day(report.reported, word = false)}", 322f)
        val (at, km) = report.nearest(region.latitude, region.longitude, Instant.now())
        val rows = listOfNotNull(
            s(R.string.disaster_typhoon_center) to listOfNotNull(report.place.ifEmpty { null }, now.pressure?.let { "$it hPa" }).joinToString(" "),
            (s(R.string.disaster_typhoon_course) to report.course).takeIf { report.course.isNotEmpty() },
            now.wind?.let { s(R.string.disaster_typhoon_wind) to if (now.gust == null) "$it m/s" else s(R.string.disaster_typhoon_winds, it, now.gust) },
            s(R.string.disaster_typhoon_nearest) to s(R.string.disaster_typhoon_km, (km / 10).toInt().coerceAtLeast(1) * 10, "${weekday(LocalDateTime.ofInstant(at, ZoneId.systemDefault()).toLocalDate())} ${s(R.string.disaster_hour, LocalDateTime.ofInstant(at, ZoneId.systemDefault()).hour)}"),
        )
        rows.forEachIndexed { row, (name, value) ->
            val y = 114f + 32 * row
            text(name, 20f, y, 17f, FAINT, maxWidth = 68f)
            text(value, 94f, y, 19f, bold = true, maxWidth = 248f)
        }
        val chance = view.chances.firstOrNull { it.typhoon == report.id }
        if (chance == null) text(s(R.string.disaster_typhoon_no_chance), 20f, 256f, 17f, FAINT, maxWidth = 322f) else {
            text(s(R.string.disaster_typhoon_chance, region.shortName(japanese)), 20f, 249f, 17f, SOFT, maxWidth = 322f)
            val width = 322f / chance.days.size
            chance.days.forEachIndexed { i, percent ->
                val box = RectF(20f + width * i, 281f, 20f + width * (i + 1) - 8, 329f)
                drawRoundRect(box, 6f, 6f, fill(TILE))
                val high = box.height() * percent / 100
                if (percent > 0) drawRoundRect(RectF(box.left, box.bottom - maxOf(high, 3f), box.right, box.bottom), 6f, 6f, fill(chanceColor(percent)))
                centered("$percent%", box.centerX(), 275f, 18f, Color.WHITE, box.width())
                centered(s(R.string.disaster_typhoon_day, 24 * (i + 1)), box.centerX(), 349f, 15f, FAINT, box.width())
            }
        }
        // Later parts of the way are left out if they would make Japan too small.
        val track = report.points.filter { it.at >= now.at }
        val near = track.filter { it === now || MapAreas.distanceKm(region.latitude, region.longitude, it.latitude, it.longitude) < TRACK_KM }
        val seen = near.map { it.latitude to it.longitude } + (region.latitude to region.longitude)
        val latitude = (seen.minOf { it.first } + seen.maxOf { it.first }) / 2
        val longitude = (seen.minOf { it.second } + seen.maxOf { it.second }) / 2
        val degrees = maxOf(9.0, (seen.maxOf { it.second } - seen.minOf { it.second }) * 1.45, (seen.maxOf { it.first } - seen.minOf { it.first }) * 1.5 / cos(Math.toRadians(latitude)))
        val map = map(TRACK_MAP, latitude, longitude, degrees) { LAND }
        save()
        clipRect(TRACK_MAP, 0f, WIDTH.toFloat(), HEIGHT.toFloat())
        fun circle(point: Typhoon.Point, radius: Int?, paint: Paint) = radius?.let { drawCircle(map.x(point.longitude), map.y(point.latitude), it * map.pixelsPerKm, paint) }
        circle(now, now.gale, fill(0x40F2D024))
        circle(now, now.gale, line(0xFFF2D024.toInt(), 2f))
        circle(now, now.storm, fill(0x80E5383B.toInt()))
        val dashed = line(Color.WHITE, 2f).apply { pathEffect = DashPathEffect(floatArrayOf(7f, 6f), 0f) }
        val main = track.drop(1).filter { Duration.between(now.at, it.at).toHours() >= 24 }.ifEmpty { track.drop(1) }
        for (point in main) circle(point, point.storm, line(0xFFFF6B6E.toInt(), 1.8f))
        for (point in main) circle(point, point.circle, dashed)
        for ((a, b) in track.zipWithNext()) drawLine(map.x(a.longitude), map.y(a.latitude), map.x(b.longitude), map.y(b.latitude), line(Color.WHITE, 2f))
        for (point in main) drawCircle(map.x(point.longitude), map.y(point.latitude), 4f, fill(Color.WHITE))
        cross(map.x(now.longitude), map.y(now.latitude))
        restore()
        map.home(region.latitude, region.longitude, region.shortName(japanese))
        val taken = mutableListOf<RectF>()
        for (point in main) {
            val time = LocalDateTime.ofInstant(point.at, ZoneId.systemDefault())
            val label = "${if (japanese) "${time.dayOfMonth}日" else time.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.getDefault()) + " "}${s(R.string.disaster_hour, time.hour)}"
            val size = paint(15f, true).measureText(label)
            val x = (map.x(point.longitude) + 9).coerceAtMost(WIDTH - size - 6)
            val y = map.y(point.latitude) + 20
            val box = RectF(x, y - 15, x + size, y + 3)
            if (x < TRACK_MAP + 6 || y !in 20f..HEIGHT - 24f || taken.any { RectF.intersects(it, box) }) continue
            taken += box
            outlined(label, x, y, size = 15f)
        }
    }

    private fun Canvas.river(view: DisasterView.Rivers) {
        val report = view.reports.first()
        val after = heading(s(R.string.disaster_flood), WIDE)
        beside(s(R.string.disaster_reported, s(if (report.near) R.string.disaster_flood_near else R.string.disaster_flood_prefecture), day(report.reported)), after, report.sample)
        drawRoundRect(RectF(20f, 60f, 720f, 116f), 12f, 12f, fill(levelColor(report.level)))
        val ink = levelInk(report.level)
        text(report.river, 38f, 98f, 29f, ink, bold = true, maxWidth = 320f)
        val name = paint(27f, true).apply { while (measureText(report.name) > 320 && textSize > 16) textSize -= 1 }
        text(report.name, 702f - name.measureText(report.name), 98f, name.textSize, ink, bold = true)
        val stations = report.stations.filter { it.waters.isNotEmpty() }.take(STATIONS)
        if (stations.isEmpty()) paragraph(report.text, 20f, 156f, 25f, 700f, lines = 5) else paragraph(report.text, 20f, 145f, 19f, 700f, lines = 2)
        val others = view.reports.drop(1).joinToString { "${it.river} ${s(R.string.disaster_level, it.level)}" }
        if (stations.isEmpty()) {
            if (others.isNotEmpty()) text(s(R.string.disaster_flood_more, others), 20f, 346f, 17f, SOFT, maxWidth = 700f)
            return
        }
        val steps = stations.maxOf { it.waters.size }.coerceAtMost(HOURS)
        val left = 178f
        val width = (WIDTH - 20f - left) / steps
        val first = stations.flatMap { it.waters }.minOf { it.at }
        for (step in 0 until steps) centered(
            if (step == 0) s(R.string.disaster_flood_now) else s(R.string.disaster_hour, LocalDateTime.ofInstant(first.plus(Duration.ofHours(step.toLong())), ZoneId.systemDefault()).hour),
            left + width * (step + .5f), 196f, 15f, SOFT, width - 4,
        )
        stations.forEachIndexed { i, station ->
            val top = 203f + 42 * i
            text(station.name, 20f, top + 18, 18f, bold = true, maxWidth = left - 28)
            text(station.place, 20f, top + 35, 13f, FAINT, maxWidth = left - 28)
            for (water in station.waters) {
                val step = Duration.between(first, water.at).toHours().toInt()
                if (step >= steps) continue
                val box = RectF(left + width * step + 2, top, left + width * (step + 1) - 2, top + 37)
                drawRoundRect(box, 7f, 7f, fill(if (water.level >= 2) levelColor(water.level) else TILE))
                centered(if (water.unit == "m") "%.1f".format(water.height) else "%.0f".format(water.height), box.centerX(), top + 26, 18f, if (water.level >= 2) levelInk(water.level) else SOFT, box.width() - 6)
            }
        }
        if (others.isNotEmpty()) text(s(R.string.disaster_flood_more, others), 20f, 351f, 16f, SOFT, maxWidth = 700f)
        else text(s(if (stations.first().waters.first().unit == "m") R.string.disaster_flood_note else R.string.disaster_flood_flow_note), 20f, 351f, 15f, FAINT, maxWidth = 700f)
    }

    private fun rainButton(i: Int) = RectF(20f + 107 * i, 262f, 119f + 107 * i, 302f)

    /** The rain at the place of the user at one of [count] times. */
    private fun rainCell(i: Int, count: Int) = (313f / count).let { RectF(20f + it * i + 1.5f, 208f, 20f + it * (i + 1) - 1.5f, 240f) }

    private fun Canvas.rain(view: DisasterView.Rainfall) {
        val region = view.region
        val rain = view.rain
        val frame = rain?.map(view.minutes)
        heading(s(R.string.rain_title))
        RainMap(areas).draw(this, region, region.shortName(japanese), frame, RAIN_MAP, WIDTH, HEIGHT)
        // The rain can have any color, so the source needs a ground of its own.
        val source = paint(12f, false, SOFT)
        val length = source.measureText(s(R.string.rain_credit))
        drawRect(WIDTH - length - 14, HEIGHT - 22f, WIDTH.toFloat(), HEIGHT.toFloat(), fill(SHADE))
        drawText(s(R.string.rain_credit), WIDTH - length - 7, HEIGHT - 7f, source)
        if (rain == null || frame == null) {
            below(region.shortName(japanese), 313f)
            text(s(R.string.disaster_not_received), 20f, 140f, 26f, FAINT)
            return paragraph(s(R.string.rain_failed), 20f, 178f, 18f, 313f, lines = 3, color = SOFT)
        }
        below(s(if (frame.minutes == 0) R.string.rain_observed else R.string.rain_expected, region.shortName(japanese), clock(frame.at)), 313f)
        val level = rain.home[rain.frames.indexOf(frame)]
        val box = RectF(20f, 93f, 333f, 173f)
        // The weakest rain is seldom felt, so it has no color here.
        val colored = level != null && level != RainLevel.TRACE
        drawRoundRect(box, 12f, 12f, fill(if (level != null && colored) level.color else TILE))
        val ink = if (colored) rainInk(level) else Color.WHITE
        val amount = level?.let { s(R.string.rain_amount, it.range) }
        text(s(rainName(level)), 36f, 128f, 28f, ink, bold = true, maxWidth = 281f - (amount?.let { paint(17f, false).measureText(it) + 10 } ?: 0f))
        if (amount != null) text(amount, 317f - paint(17f, false).measureText(amount), 127f, 17f, ink)
        text(
            when {
                rain.begins != null -> s(R.string.rain_begins, clock(rain.begins.at))
                rain.ends != null -> s(R.string.rain_ends, clock(rain.ends.at))
                rain.home[0] != null -> s(if (rain.home.all { it != null }) R.string.rain_goes_on else R.string.rain_on_and_off)
                RainRadar.MAPS.all(rain::clear) -> s(R.string.rain_none_around)
                else -> s(R.string.rain_none)
            },
            36f, 158f, 17f, ink, maxWidth = 281f,
        )
        rain.frames.forEachIndexed { i, step ->
            val cell = rainCell(i, rain.frames.size)
            if (i % 3 == 0) centered(clock(step.at), cell.centerX().coerceIn(40f, 313f), 201f, 15f, SOFT)
            drawRoundRect(cell, 6f, 6f, fill(TILE))
            rain.home[i]?.let { drawRoundRect(cell, 6f, 6f, fill(RainMap.color(it))) }
            if (step === frame) {
                drawRoundRect(cell, 6f, 6f, line(MINT, 2.5f))
                // The light blue of weak rain is close to the color of the frame.
                drawRoundRect(RectF(cell).apply { inset(2.25f, 2.25f) }, 4f, 4f, line(BACKGROUND, 2f))
            }
        }
        RainRadar.MAPS.forEachIndexed { i, minutes ->
            val button = rainButton(i)
            val chosen = frame === rain.map(minutes)
            drawRoundRect(button, 12f, 12f, fill(if (chosen) MINT else BUTTON))
            centered(s(RAIN_BUTTONS[i]), button.centerX(), button.top + 26, 17f, if (chosen) OUTLINE else Color.WHITE, button.width() - 10)
        }
        val step = 262f / RainLevel.entries.size
        RainLevel.entries.forEachIndexed { i, each ->
            val left = 20f + step * i
            drawRect(left, 318f, left + step, 330f, fill(TILE))
            drawRect(left, 318f, left + step, 330f, fill(RainMap.color(each)))
            if (i > 0) centered("${each.from}", left, 348f, 14f, SOFT)
        }
        text("mm/h", 290f, 348f, 14f, SOFT)
    }

    private fun rainName(level: RainLevel?, short: Boolean = false) = when (level) {
        null -> if (short) R.string.rain_short_dry else R.string.rain_dry
        RainLevel.TRACE -> R.string.rain_trace
        RainLevel.WEAK -> R.string.rain_weak
        RainLevel.LIGHT -> R.string.rain_light
        RainLevel.MODERATE -> R.string.rain_moderate
        RainLevel.STRONG -> R.string.rain_strong
        RainLevel.HEAVY -> R.string.rain_heavy
        RainLevel.VERY_HEAVY -> R.string.rain_very_heavy
        RainLevel.EXTREME -> R.string.rain_extreme
    }

    private fun Canvas.shaking(box: RectF, title: String, shaking: Shaking?) {
        drawRoundRect(box, 12f, 12f, fill(shaking?.let(::shakingColor) ?: TILE))
        val ink = shaking?.let(::shakingInk) ?: Color.WHITE
        centered(title, box.centerX(), box.top + 27, 18f, ink, box.width() - 12)
        centered(shaking?.label(japanese) ?: "-", box.centerX(), box.bottom - 12, 44f, ink)
    }

    /** Fills the panel from [left] to its right edge, [degrees] of longitude wide. */
    private fun Canvas.map(
        left: Float, latitude: Double, longitude: Double, degrees: Double, credit: Boolean = true,
        shapes: MapAreas = areas, right: Int = WIDTH, bottom: Int = HEIGHT, sea: Int = SEA, outline: Int = OUTLINE, color: (String) -> Int,
    ): MapView {
        val map = MapView(this, left, latitude, longitude, degrees, right, bottom, outline)
        save()
        clipRect(left, 0f, right.toFloat(), bottom.toFloat())
        drawColor(sea)
        map.areas(shapes, color)
        restore()
        if (credit) credit(right, bottom)
        return map
    }

    private fun Canvas.credit(right: Int = WIDTH, bottom: Int = HEIGHT) {
        val credit = paint(12f, false, SOFT)
        drawText(s(R.string.disaster_map_credit), right - 8 - credit.measureText(s(R.string.disaster_map_credit)), bottom - 8f, credit)
    }

    /** Every view but the summary and the news begins with this. The arrow leads to the summary. Returns where a text after the title can begin. */
    private fun Canvas.heading(title: String, maxWidth: Float = 272f): Float {
        backButton(BACK_X, BACK_Y)
        text(title, HEAD, 44f, TITLE, bold = true, maxWidth = maxWidth)
        return HEAD + DETAIL_GAP + minOf(paint(TITLE, true).measureText(title), maxWidth)
    }

    /** What the card is about, such as the place and the time, right after its title. If the room is short, it gets smaller and then loses its end. */
    private fun Canvas.beside(value: String, x: Float, sample: Boolean) =
        text(value, x, 44f, DETAIL, SOFT, maxWidth = (if (sample) sampleBox().left - 12 else WIDTH - EDGE) - x)

    /** The same below the title, where a map on the right leaves no room beside it. The column of [width] begins at the edge, and the text where the title does. */
    private fun Canvas.below(value: String, width: Float) = text(value, HEAD, 79f, DETAIL, SOFT, maxWidth = EDGE + width - HEAD)

    private fun Canvas.icon(id: Int, x: Float, y: Float, size: Int) {
        val icon = requireNotNull(context.getDrawable(id))
        save()
        translate(x, y)
        icon.setBounds(0, 0, size, size)
        icon.draw(this)
        restore()
    }

    private fun Canvas.tile(x: Float, y: Float, width: Float, height: Float) = drawRoundRect(RectF(x, y, x + width, y + height), 14f, 14f, fill(TILE))

    /** The triangle with the shape of ic_alert, 36px large. It is filled with the color of [level], or only gray lines if there is no warning. */
    private fun Canvas.warningSign(x: Float, y: Float, level: Int) {
        val warned = level >= 2
        val color = if (warned) levelColor(level) else NO_WARNING
        val triangle = Path().apply { moveTo(12f, 3f); lineTo(1.8f, 20.5f); rLineTo(20.4f, 0f); close() }
        val mark = line(if (warned) levelInk(level) else color, 2f)
        save()
        translate(x, y)
        scale(1.5f, 1.5f)
        if (warned) drawPath(triangle, fill(color))
        // The color of the highest level is nearly black and needs a white edge on the dark field.
        drawPath(triangle, if (level >= 5) line(Color.WHITE, 1.5f) else line(color, 2f))
        drawLine(12f, 9.5f, 12f, 14.5f, mark)
        drawLine(12f, 17.6f, 12f, 17.7f, mark)
        restore()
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

    private fun Canvas.sampleMark(right: Int = WIDTH) {
        val box = sampleBox(right)
        drawRoundRect(box, 13f, 13f, fill(0xC0000000.toInt()))
        drawRoundRect(box, 13f, 13f, line(0x90FFFFFF.toInt(), 1f))
        drawText(s(R.string.disaster_sample), box.left + 10, 26f, paint(14f, false))
    }

    private fun sampleBox(right: Int = WIDTH) = RectF(right - 30 - paint(14f, false).measureText(s(R.string.disaster_sample)), 8f, right - 10f, 34f)

    private fun Canvas.wrapped(value: String, x: Float, y: Float, size: Float, width: Float) {
        val font = paint(size, true, MINT)
        val fits = font.breakText(value, true, width, null)
        val end = if (fits >= value.length) fits else (if (japanese) phrase(value, fits).takeIf { font.measureText(value, it, value.length) <= width } else value.lastIndexOf(' ', fits).takeIf { it > 0 }) ?: fits
        drawText(value, 0, end, x, y, font)
        if (end < value.length) text(value.substring(end).trim(), x, y + size * 1.3f, size, MINT, bold = true, maxWidth = width)
    }

    /** The last place up to [end] where a Japanese phrase begins, or [end] itself. What の joins stays together if possible. */
    private fun phrase(value: String, end: Int): Int {
        val places = (end downTo 1).filter { value[it - 1] in HIRAGANA_OR_COMMA && value[it] !in HIRAGANA_OR_COMMA && value[it] !in NOT_FIRST }
        return places.firstOrNull { value[it - 1] != 'の' } ?: places.firstOrNull() ?: end
    }

    /** Breaks anywhere, as Japanese does, and ends with dots if there is no room for all of it. */
    private fun Canvas.paragraph(value: String, x: Float, y: Float, size: Float, width: Float, lines: Int, color: Int = Color.WHITE, bold: Boolean = false) {
        val font = paint(size, bold, color)
        var start = 0
        for (line in 0 until lines) {
            if (start >= value.length) return
            val rest = value.substring(start).trimStart()
            start = value.length - rest.length
            if (line == lines - 1) {
                val shown = TextUtils.ellipsize(rest, font, width, TextUtils.TruncateAt.END)
                return drawText(shown, 0, shown.length, x, y + line * size * 1.35f, font)
            }
            val end = lineEnd(rest, font, width)
            drawText(rest, 0, end, x, y + line * size * 1.35f, font)
            start += end
        }
    }

    /** How much of [rest] goes into a line. */
    private fun lineEnd(rest: String, font: Paint, width: Float): Int {
        val fits = font.breakText(rest, true, width, null)
        return if (fits >= rest.length) fits else if (japanese) fits - (if (rest[fits] in NOT_FIRST) 1 else 0) else rest.lastIndexOf(' ', fits).takeIf { it > 0 } ?: fits
    }

    private fun broken(value: String, font: Paint, width: Float): List<String> = buildList {
        var rest = value.trim()
        while (rest.isNotEmpty()) {
            val fits = lineEnd(rest, font, width).coerceAtLeast(1)
            // Large letters make short lines, in which a word cut in two stands out. A line does not get much shorter for it.
            val end = if (fits < rest.length && japanese) phrase(rest, fits).takeIf { it >= fits / 2 } ?: fits else fits
            add(rest.substring(0, end))
            rest = rest.substring(end).trimStart()
        }
    }

    /** The time, with its day or the [word] for today before it. */
    private fun day(at: Instant, word: Boolean = true): String {
        val time = LocalDateTime.ofInstant(at, ZoneId.systemDefault())
        return if (time.toLocalDate() == LocalDate.now()) CLOCK.format(time).let { if (word) s(R.string.disaster_today, it) else it }
        else DateTimeFormatter.ofPattern("M/d HH:mm").format(time)
    }

    private fun clock(at: Instant): String = CLOCK.format(LocalDateTime.ofInstant(at, ZoneId.systemDefault()))

    companion object {
        /** Where the map of an early warning begins. */
        const val EARLY_MAP = 530f
        private const val EARLY_WIDTH = 960
        private const val EARLY_HEIGHT = 480
        private const val ALARM = 0xFF7D0D14.toInt()
        const val WIDTH = MusePictures.WIDTH
        const val HEIGHT = MusePictures.HEIGHT
        /** An early warning fills the screen and is no card, so it keeps colors of its own. */
        private const val EARLY_BACKGROUND = 0xFF121F45.toInt()
        private const val EARLY_TILE = 0xFF23335F.toInt()
        private const val EARLY_SEA = 0xFF0A2447.toInt()
        private const val EARLY_LAND = 0xFF3A4A72.toInt()
        private const val EARLY_OUTLINE = 0xFF0C1735.toInt()
        private const val EARLY_FAINT = 0xFFB4C1DF.toInt()
        /** The gray of the cards without the scenery, see [CardGlass]. No card draws it below its content. */
        const val BACKGROUND = 0xFF212121.toInt()
        /** The fields and buttons are translucent, so that the scenery can be seen in them. On [BACKGROUND], they look like 0x353535 and 0x474747. */
        const val TILE = 0x17FFFFFF
        const val BUTTON = 0x2CFFFFFF
        /** Between the number of a card, such as 1 / 10, and the buttons that go through the cards. */
        const val POSITION_GAP = 16
        /** Level with the lower edge of the buttons, the number looks too low. */
        const val POSITION_LIFT = 5
        /** The ground for letters on a map of the rain or a photo, which can have any color. */
        const val SHADE = 0xB0191919.toInt()
        /** Of letters on a photo. */
        const val TEXT_SHADOW = 0xC0000000.toInt()
        /** A button that leads nowhere now, and its arrow. */
        const val OFF = 0x0DFFFFFF
        const val OFF_ARROW = 0xFF656565.toInt()
        const val SEA = 0xFF242424.toInt()
        const val LAND = 0xFF4B4B4B.toInt()
        const val OUTLINE = 0xFF191919.toInt()
        const val SOFT = SECONDARY
        const val FAINT = 0xFFC1C1C1.toInt()
        /** Of the warning sign while there is no warning. */
        const val NO_WARNING = 0xFF9AA3B5.toInt()
        const val RED = 0xFFE5383B.toInt()
        /** The button of the warnings that leads to their outlook. */
        val OUTLOOK = RectF(279f, 13f, 391f, 53f)
        /** Lines in the list of coasts. */
        const val ROWS = 4
        const val NEAR_KM = 350.0
        /** Columns and lines in the table of the coming hours. */
        const val STEPS = 10
        const val DANGERS = 5
        const val DAYS = 7
        /** The room for a title without a map beside it. */
        const val WIDE = 354f
        /** Where the title begins beside the arrow. */
        const val HEAD = 71f
        /** Where the title of a card without an arrow begins, as the boxes below it do. */
        const val EDGE = 20f
        /** The left edge of the round button is 2px left of [EDGE], because a circle looks further in than a letter. */
        const val BACK_X = 39f
        const val BACK_Y = 33f
        /** The size of the title of every card. */
        const val TITLE = 27f
        /** Where the buttons of an earthquake end, left of its map. */
        const val QUAKE_RIGHT = 337f
        /** The sizes for the text of a news flash. The largest one with room for all of it is taken. */
        val NEWS_SIZES = listOf(38f, 34f, 30f, 26f, 23f)
        /** The lines of the sender stay whole if they fit in this size or a larger one. Below it, larger letters in more lines read better. */
        const val NEWS_WHOLE = 30f
        const val NEWS_LINE = 1.4f
        /** The size of what follows the title of every card, and its distance from it. */
        const val DETAIL = 20f
        const val DETAIL_GAP = 16
        /** Lines and columns in the table of water levels. */
        const val STATIONS = 3
        const val HOURS = 7
        /** Where the map of a typhoon begins, and how far from the user it follows the typhoon. */
        const val TRACK_MAP = 356f
        const val TRACK_KM = 2_600.0
        /** Where the map of the rain begins. */
        const val RAIN_MAP = 353f
        val RAIN_BUTTONS = listOf(R.string.rain_button_now, R.string.rain_button_30, R.string.rain_button_60)
        const val WARM = 0xFFFFB4AB.toInt()
        const val COOL = 0xFF9CCBFF.toInt()
        /** Where the words for the weather change, such as in くもり時々晴れ. */
        val TURN = Regex("(?<=.)(?=時々|一時|のち|後)")
        /** Must not begin a line. */
        const val NOT_FIRST = "、。」）)・ー"
        val HIRAGANA_OR_COMMA = ('ぁ'..'ゖ') + '、' + '。'
        val SHORT_DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("M/d")
        val LEVEL = Regex("""^(レベル\s?\d|Level \d)\s*(.+)$""")
        val CLOCK: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

        /** Close to the colors that the weather agency uses for the levels. */
        fun levelColor(level: Int) = when {
            level >= 5 -> 0xFF0C000C.toInt()
            level == 4 -> 0xFFAA00AA.toInt()
            level == 3 -> RED
            else -> 0xFFF2D024.toInt()
        }

        /** With the same meaning as the level of a warning. */
        fun greatQuakeLevel(stage: GreatQuake.Stage) = when (stage) {
            GreatQuake.Stage.ALERT -> 4
            GreatQuake.Stage.CAUTION -> 3
            else -> 2
        }

        fun heatColor(alert: HeatAlert) = if (alert.special) 0xFF6A1B6E.toInt() else 0xFFAA00AA.toInt()

        fun rainInk(level: RainLevel?) = if (level == RainLevel.MODERATE || level != null && level >= RainLevel.VERY_HEAVY) Color.WHITE else OUTLINE

        fun chanceColor(percent: Int) = if (percent >= 50) RED else if (percent >= 20) 0xFFFF9900.toInt() else 0xFFF2D024.toInt()

        fun volcanoColor(level: Int) = when (level) {
            1 -> 0xFFC9D3EA
            2 -> 0xFFF2D024
            3 -> 0xFFFF9900
            4 -> 0xFFE5383B
            else -> 0xFFAA00AA
        }.toInt()

        fun tsunamiColor(level: TsunamiLevel) = when (level) {
            TsunamiLevel.MAJOR -> 0xFFAA00AA.toInt()
            TsunamiLevel.WARNING -> RED
            TsunamiLevel.ADVISORY -> 0xFFF2D024.toInt()
            TsunamiLevel.FORECAST -> 0xFF7CC8FF.toInt()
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

        /** Round like the buttons of the standby screen. */
        fun Canvas.backButton(x: Float, y: Float, color: Int = BUTTON) {
            drawCircle(x, y, 21f, fill(color))
            drawCircle(x, y, 20.5f, line(0x2BFFFFFF, 1f))
            arrow(x, y, false, Color.WHITE)
        }

        /** The middle of its three corners is at the point. With the middle of its width there, it looks too far to its open side. */
        fun Canvas.arrow(x: Float, y: Float, right: Boolean, color: Int) {
            val side = if (right) -1 else 1
            drawPath(Path().apply { moveTo(x + 2 * side, y - 6.5f); rLineTo(-6.5f * side, 6.5f); rLineTo(6.5f * side, 6.5f) }, line(color, 2.2f))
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

        /**
         * The number of a card, such as 1 / 10, left of the buttons that go through the cards.
         * What is seen of it ends a little above [bottom], the lower edge of the buttons, whatever the height of a line is in the fonts of the device.
         */
        fun Canvas.position(value: String, right: Float, bottom: Float, onPhoto: Boolean = false) {
            val font = paint(18f, false, if (onPhoto) Color.WHITE else SOFT)
            if (onPhoto) font.setShadowLayer(3f, 0f, 1f, TEXT_SHADOW)
            val seen = Rect().also { font.getTextBounds(value, 0, value.length, it) }
            drawText(value, right - font.measureText(value), bottom - POSITION_LIFT - seen.bottom, font)
        }

        fun Canvas.centered(value: String, x: Float, y: Float, size: Float, color: Int, maxWidth: Float = Float.MAX_VALUE) {
            val font = paint(size, true, color)
            val width = font.measureText(value)
            if (width > maxWidth) font.textSize = size * maxWidth / width
            drawText(value, x - font.measureText(value) / 2, y, font)
        }

        fun Canvas.outlined(value: String, x: Float, y: Float, center: Boolean = false, size: Float = 19f) {
            val font = paint(size, true)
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
