package jp.nuits.echomuse.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import jp.nuits.echomuse.R
import jp.nuits.echomuse.service.BluetoothMusic
import jp.nuits.echomuse.service.NowPlaying
import jp.nuits.echomuse.service.Sky
import jp.nuits.echomuse.service.TrackProgress
import jp.nuits.echomuse.service.WeatherState
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

internal const val MINT = 0xFF9AF4E3.toInt()
internal const val INK = 0xFF072E36.toInt()
internal const val SECONDARY = 0xFFDFE9FF.toInt()

internal fun isJapanese() = Locale.getDefault().language == "ja"

internal fun fill(color: Int, radius: Float, stroke: Int = 0, strokeWidth: Int = 0) = GradientDrawable().apply {
    cornerRadius = radius
    setColor(color)
    if (strokeWidth > 0) setStroke(strokeWidth, stroke)
}

/** All sizes are pixels of the fixed 960x480 panel. */
internal fun Context.text(size: Int, bold: Boolean = false, color: Int = Color.WHITE) = TextView(this).apply {
    setTextSize(TypedValue.COMPLEX_UNIT_PX, size.toFloat())
    setTextColor(color)
    includeFontPadding = false
    maxLines = 1
    ellipsize = TextUtils.TruncateAt.END
    if (bold) typeface = Typeface.DEFAULT_BOLD
}

/** The picture of a kind of weather and its name. */
internal fun skyPicture(sky: Sky): Pair<Int, Int> = when (sky) {
    Sky.CLEAR -> R.drawable.ic_sky_clear to R.string.sky_clear
    Sky.CLEAR_NIGHT -> R.drawable.ic_sky_clear_night to R.string.sky_clear
    Sky.PARTLY -> R.drawable.ic_sky_partly to R.string.sky_partly
    Sky.PARTLY_NIGHT -> R.drawable.ic_sky_partly_night to R.string.sky_partly
    Sky.CLOUDY -> R.drawable.ic_sky_cloudy to R.string.sky_cloudy
    Sky.FOG -> R.drawable.ic_sky_fog to R.string.sky_fog
    Sky.RAIN -> R.drawable.ic_sky_rain to R.string.sky_rain
    Sky.SNOW -> R.drawable.ic_sky_snow to R.string.sky_snow
    Sky.THUNDER -> R.drawable.ic_sky_thunder to R.string.sky_thunder
}

@SuppressLint("ViewConstructor")
internal class WeatherCard(context: Context, private val chooseRegion: () -> Unit) : LinearLayout(context) {
    private class Hour(val view: View, val icon: ImageView, val time: TextView, val temperature: TextView)

    private val icon = ImageView(context)
    private val temperature = context.text(42, true)
    private val region = context.text(19, true)
    private val range = context.text(19)
    private val rain = context.text(19, color = SECONDARY)
    private val divider = View(context).apply { setBackgroundColor(0x30FFFFFF) }
    private val hours = List(HOURS) { hour() }
    private var state = WeatherState()
    private var wide = true

    /** Open-Meteo asks for its name wherever its data is shown. The screen places it below the card. */
    val credit = context.text(13, color = 0x73FFFFFF).apply {
        setText(R.string.weather_credit)
        gravity = Gravity.END
        setPadding(0, 0, 16, 0)
        setShadowLayer(3f, 0f, 1f, 0xCC000000.toInt())
    }

    init {
        gravity = Gravity.CENTER
        background = fill(CARD, CARD_RADIUS, CARD_EDGE, 1)
        setPadding(8, 0, 8, 0)
        for (line in listOf(region, range, rain)) line.gravity = Gravity.CENTER_VERTICAL
        region.setAutoSizeTextTypeUniformWithConfiguration(13, 19, 1, TypedValue.COMPLEX_UNIT_PX)
        val texts = LinearLayout(context).apply {
            orientation = VERTICAL
            addView(region, LayoutParams(TEXT_WIDTH, 26))
            addView(range, LayoutParams(WRAP_CONTENT, 26))
            addView(rain, LayoutParams(WRAP_CONTENT, 26))
            // Otherwise the height of a line depends on the version of Android.
            for (line in listOf(region, range, rain)) line.isFallbackLineSpacing = false
        }
        // Has the same width with and without the hours, so that today's weather stays in place when the music starts.
        addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER
            addView(icon, LayoutParams(56, 56))
            addView(temperature, LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = 6; marginEnd = 10; topMargin = 1 })
            // The characters are high in their lines, here and below, so they move down a little to look centered.
            addView(texts, LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = 2 })
        }, LayoutParams(NARROW - 16, MATCH_PARENT))
        // The 8px padding of the narrow card less its 1px edge puts the line where that card has its right edge.
        addView(divider, LayoutParams(1, 74).apply { marginStart = 7 })
        hours.forEach { addView(it.view, LayoutParams(0, MATCH_PARENT, 1f)) }
    }

    private fun hour(): Hour {
        val icon = ImageView(context)
        val time = context.text(17, color = SECONDARY).apply { isFallbackLineSpacing = false }
        val temperature = context.text(19, true).apply { isFallbackLineSpacing = false }
        val texts = LinearLayout(context).apply {
            orientation = VERTICAL
            addView(time, LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            addView(temperature, LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = 4 })
        }
        val view = LinearLayout(context).apply {
            gravity = Gravity.CENTER
            addView(icon, LayoutParams(38, 38))
            addView(texts, LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = 8; topMargin = 2 })
        }
        return Hour(view, icon, time, temperature)
    }

    /** With [wide], the coming hours fill the place of the music card. */
    fun show(newState: WeatherState, wide: Boolean) {
        if (state == newState && this.wide == wide && tag != null) return
        tag = true
        state = newState
        if (this.wide != wide) {
            this.wide = wide
            for (view in listOf(this, credit)) {
                view.layoutParams = view.layoutParams.apply { width = if (wide) WIDE else NARROW }
            }
        }
        refresh()
    }

    /** Moves on to the next hours as time passes. */
    fun refresh() {
        visibility = if (state.enabled) VISIBLE else GONE
        val forecast = state.forecast
        val place = state.region
        credit.visibility = if (state.enabled && forecast != null) VISIBLE else GONE
        temperature.visibility = if (forecast == null) GONE else VISIBLE
        rain.visibility = if (forecast?.rainChance == null) GONE else VISIBLE
        range.visibility = if (place == null) GONE else VISIBLE
        region.text = place?.shortName(isJapanese()) ?: context.getString(R.string.weather_set_region)
        icon.layoutParams = icon.layoutParams.apply { (this as MarginLayoutParams).marginEnd = if (forecast == null) 12 else 0 }
        if (place == null) setOnClickListener { chooseRegion() } else { setOnClickListener(null); isClickable = false }
        if (forecast == null) {
            icon.setImageResource(R.drawable.ic_sky_cloudy)
            icon.contentDescription = null
            range.setTextSize(TypedValue.COMPLEX_UNIT_PX, 19f)
            range.text = context.getString(if (state.failed) R.string.weather_failed else R.string.weather_loading)
        } else {
            icon.show(forecast.sky)
            temperature.text = context.getString(R.string.weather_temperature, forecast.temperature)
            range.text = context.getString(R.string.weather_high_low, forecast.high, forecast.low)
            range.setTextSize(TypedValue.COMPLEX_UNIT_PX, 19f)
            // Two-digit temperatures below zero need a smaller size.
            val room = NARROW - 88 - temperature.paint.measureText(temperature.text.toString())
            val needed = range.paint.measureText(range.text.toString())
            if (needed > room) range.setTextSize(TypedValue.COMPLEX_UNIT_PX, 19f * room / needed)
            rain.text = forecast.rainChance?.let { context.getString(R.string.weather_rain, it) }
        }
        val coming = if (wide) forecast?.upcoming(LocalDateTime.now(), HOURS).orEmpty() else emptyList()
        val pattern = DateTimeFormatter.ofPattern(context.getString(R.string.weather_hour_pattern), Locale.getDefault())
        divider.visibility = if (coming.isEmpty()) GONE else VISIBLE
        hours.forEachIndexed { index, cell ->
            val next = coming.getOrNull(index)
            cell.view.visibility = if (next == null) GONE else VISIBLE
            if (next == null) return@forEachIndexed
            cell.icon.show(next.sky)
            cell.time.text = pattern.format(next.time)
            cell.temperature.text = context.getString(R.string.weather_temperature, next.temperature)
        }
    }

    private fun ImageView.show(sky: Sky) {
        val (image, name) = skyPicture(sky)
        setImageResource(image)
        contentDescription = context.getString(name)
    }

    companion object {
        /** Between the cards, and between them and the edges of the screen. */
        const val GAP = 10
        const val LEFT = GAP
        const val WIDE = 960 - 2 * GAP
        const val NARROW = 312
        private const val TEXT_WIDTH = 150
        private const val HOURS = 5
        const val CARD = 0x530A1536
        const val CARD_EDGE = 0x26FFFFFF
        const val CARD_RADIUS = 11f
        /** Of the lower boxes beside a card. It is smaller as their height is. */
        const val COMPACT_RADIUS = 8f
    }
}

/** Shows how far a track has played, with the time on the left and the length on the right. It cannot be dragged. */
@SuppressLint("ViewConstructor")
private class ProgressLine(context: Context) : LinearLayout(context) {
    private val elapsed = context.text(15, color = SECONDARY)
    private val length = context.text(15, color = SECONDARY)
    private var progress: TrackProgress? = null
    private var share = 0f
    private val bar = object : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        override fun onDraw(canvas: Canvas) {
            draw(canvas, 1f, 0x40FFFFFF)
            draw(canvas, share, Color.WHITE)
        }

        private fun draw(canvas: Canvas, share: Float, color: Int) {
            paint.color = color
            canvas.drawRoundRect(0f, height / 2f - 2.5f, width * share, height / 2f + 2.5f, 2.5f, 2.5f, paint)
        }
    }
    private val tick = Runnable { update() }

    init {
        gravity = Gravity.CENTER_VERTICAL
        visibility = GONE
        addView(elapsed, LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = 10 })
        addView(bar, LayoutParams(0, MATCH_PARENT, 1f))
        addView(length, LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = 10 })
    }

    fun show(newProgress: TrackProgress?) {
        if (progress == newProgress) return
        progress = newProgress
        visibility = if (newProgress == null) GONE else VISIBLE
        if (newProgress != null) {
            length.text = TrackProgress.text(newProgress.lengthMs)
            // Keeps the start of the bar in place when the time gets longer.
            elapsed.minWidth = length.paint.measureText(length.text.toString()).toInt()
        }
        update()
    }

    private fun update() {
        removeCallbacks(tick)
        val current = progress ?: return
        val position = current.at(SystemClock.elapsedRealtime())
        val time = TrackProgress.text(position)
        if (elapsed.text.toString() != time) elapsed.text = time
        share = position.toFloat() / current.lengthMs
        bar.invalidate()
        if (current.speed > 0 && position < current.lengthMs && isAttachedToWindow) postDelayed(tick, 1000 - position % 1000)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        update()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(tick)
        super.onDetachedFromWindow()
    }
}

@SuppressLint("ViewConstructor")
internal class MusicCard(context: Context, private val compact: Boolean = false) : LinearLayout(context) {
    private val coverHeight = if (compact) 60 else COVER_HEIGHT
    private val button = if (compact) 54 else 56
    private val buttonGap = if (compact) 3 else 4
    private val end = if (compact) 10 else END
    private val cover = ImageView(context).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        background = fill(0x24FFFFFF, 6f)
        clipToOutline = true
        visibility = GONE
    }
    private val title = context.text(25, true).apply { isFallbackLineSpacing = false }
    private val detail = context.text(20, color = SECONDARY)
    private val progress = ProgressLine(context)
    private val lines = LinearLayout(context)
    private val play = button(R.drawable.ic_pause, R.string.cd_music_pause) { BluetoothMusic.togglePlay() }.apply {
        background = fill(0x24FFFFFF, 28f)
    }

    init {
        gravity = Gravity.CENTER_VERTICAL
        background = fill(WeatherCard.CARD, if (compact) WeatherCard.COMPACT_RADIUS else WeatherCard.CARD_RADIUS, WeatherCard.CARD_EDGE, 1)
        setPadding(PADDING, 0, end, 0)
        visibility = GONE
        addView(cover, LayoutParams(coverHeight, coverHeight).apply { marginEnd = 14 })
        val texts = LinearLayout(context).apply {
            orientation = VERTICAL
            addView(title)
            addView(detail)
            // The lower card has no room for a line below the buttons.
            if (compact) addView(progress, LayoutParams(MATCH_PARENT, 18).apply { marginEnd = 6 })
        }
        val row = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(texts, LayoutParams(0, WRAP_CONTENT, 1f))
            addView(button(R.drawable.ic_track_previous, R.string.cd_music_previous) { BluetoothMusic.previous() }, size())
            addView(play, size())
            addView(button(R.drawable.ic_track_next, R.string.cd_music_next) { BluetoothMusic.next() }, size())
        }
        addView(lines.apply {
            orientation = VERTICAL
            row.minimumHeight = 60
            addView(row, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            if (!compact) addView(progress, LayoutParams(MATCH_PARENT, 20).apply { marginEnd = 10; topMargin = 2 })
        }, LayoutParams(0, WRAP_CONTENT, 1f))
    }

    private fun size() = LayoutParams(button, button).apply { marginStart = buttonGap }

    private fun button(image: Int, name: Int, action: () -> Unit) = ImageView(context).apply {
        setImageResource(image)
        contentDescription = context.getString(name)
        setPadding(12, 12, 12, 12)
        setOnClickListener { action() }
    }

    /** With [wide], the card also takes the place of the weather card. */
    fun show(music: NowPlaying?, wide: Boolean) = (if (wide) WeatherCard.LEFT else BESIDE_WEATHER).let { show(music, it, RIGHT - it) }

    fun show(music: NowPlaying?, left: Int, width: Int) {
        visibility = if (music == null) GONE else VISIBLE
        progress.show(music?.progress)
        if (music == null) return
        val space = layoutParams as FrameLayout.LayoutParams
        if (space.leftMargin != left || space.width != width) {
            space.leftMargin = left
            space.width = width
            layoutParams = space
        }
        if (title.text.toString() != music.title) title.text = music.title
        if (detail.text.toString() != music.detail) detail.text = music.detail
        detail.visibility = if (music.detail.isEmpty()) GONE else VISIBLE
        if (cover.tag !== music.cover) {
            cover.tag = music.cover
            cover.setImageBitmap(music.cover)
            // While the next cover is on its way, its place keeps the width of the last one.
            music.cover?.let { image ->
                val broad = (coverHeight * image.width / image.height).coerceIn(COVER_MIN_WIDTH, if (compact) 80 else COVER_MAX_WIDTH)
                if (cover.layoutParams.width != broad) cover.layoutParams = cover.layoutParams.apply { this.width = broad }
            }
        }
        val showCover = music.cover != null || music.awaitingCover
        if (showCover != (cover.visibility == VISIBLE)) {
            cover.visibility = if (showCover) VISIBLE else GONE
            // The cover keeps the same distance from the left edge as from the top and bottom.
            setPadding(if (showCover) (if (compact) 8 else 12) else PADDING, 0, end, 0)
        }
        if (compact) {
            title.setTextSize(TypedValue.COMPLEX_UNIT_PX, if (width < COMPACT_LARGE_FROM) 18f else 20f)
            detail.setTextSize(TypedValue.COMPLEX_UNIT_PX, 15f)
            arrange(4, 0)
        } else fitTitle(space.width - paddingLeft - end - 3 * 60 - if (showCover) cover.layoutParams.width + 14 else 0)
        if (play.tag != music.playing) {
            play.tag = music.playing
            play.setImageResource(if (music.playing) R.drawable.ic_pause else R.drawable.ic_play)
            play.contentDescription = context.getString(if (music.playing) R.string.cd_music_pause else R.string.cd_music_play)
        }
    }

    /** One line, or two smaller ones for a long title. Videos often have long titles, and their wide pictures leave less room. */
    private fun fitTitle(room: Int) {
        title.setTextSize(TypedValue.COMPLEX_UNIT_PX, 25f)
        val long = title.paint.measureText(title.text.toString()) > room
        if (long) title.setTextSize(TypedValue.COMPLEX_UNIT_PX, 19f)
        title.maxLines = if (long) 2 else 1
        detail.setTextSize(TypedValue.COMPLEX_UNIT_PX, if (long) 17f else 20f)
        detail.isFallbackLineSpacing = !long
        title.setLineSpacing(if (long) -2f else 0f, 1f)
        arrange(4, if (long) 0 else -1)
        val space = progress.layoutParams as LayoutParams
        val gap = if (long) -1 else 2
        if (space.topMargin != gap) progress.layoutParams = space.apply { topMargin = gap }
    }

    /** The title starts a little below the top of the cover, and the detail follows closely. */
    private fun arrange(above: Int, between: Int) {
        val alone = detail.visibility == GONE
        // The title moves up and the progress a little down, and the detail to the middle between them. Two lines already start at the top of the cover.
        val single = title.maxLines == 1
        title.translationY = if (alone || !single) 0f else if (compact) -3f else -4f
        progress.translationY = if (compact) 2f else 1f
        // In the lower card, the detail already is there.
        if (!compact) detail.translationY = if (single && progress.visibility == VISIBLE) 2f else 0f
        for ((view, top) in listOf(title to if (alone) 0 else above, detail to between)) {
            val space = view.layoutParams as LayoutParams
            if (space.topMargin != top) view.layoutParams = space.apply { topMargin = top }
        }
    }

    companion object {
        private const val PADDING = 20
        private const val END = 8

        // From 9:16 to 16:9. A longer picture is cut at its ends, so that the title keeps its room.
        private const val COVER_HEIGHT = 80
        private const val COVER_MIN_WIDTH = 45
        private const val COVER_MAX_WIDTH = 142
        private const val RIGHT = WeatherCard.LEFT + WeatherCard.WIDE
        const val BESIDE_WEATHER = WeatherCard.LEFT + WeatherCard.NARROW + WeatherCard.GAP
        const val WIDTH = RIGHT - BESIDE_WEATHER
        private const val COMPACT_LARGE_FROM = 600
    }
}
