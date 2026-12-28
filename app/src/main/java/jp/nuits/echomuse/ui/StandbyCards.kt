package jp.nuits.echomuse.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.text.style.ReplacementSpan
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

/** The colon has little space around it and sits low between digits, so it gets space and moves up to their middle. */
internal class ClockColonSpan : ReplacementSpan() {
    override fun getSize(paint: Paint, text: CharSequence, start: Int, end: Int, metrics: Paint.FontMetricsInt?): Int {
        metrics?.let(paint::getFontMetricsInt)
        return (paint.measureText(text, start, end) + 2 * SPACE * paint.textSize).toInt()
    }

    override fun draw(
        canvas: Canvas, text: CharSequence, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint,
    ) {
        canvas.drawText(text, start, end, x + SPACE * paint.textSize, y - RISE * paint.textSize, paint)
    }

    private companion object {
        const val SPACE = 0.045f
        const val RISE = 0.085f
    }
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
    val credit = context.text(13, color = SECONDARY).apply {
        setText(R.string.weather_credit)
        gravity = Gravity.END
        setPadding(0, 0, 16, 0)
        setShadowLayer(3f, 0f, 1f, 0xCC000000.toInt())
    }

    init {
        gravity = Gravity.CENTER
        background = fill(CARD, 22f, CARD_EDGE, 1)
        // Lines have more space below their characters, so the content moves down a little to look centered.
        setPadding(8, 3, 8, 0)
        addView(icon, LayoutParams(56, 56))
        addView(temperature, LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = 6; marginEnd = 10 })
        region.gravity = Gravity.CENTER_VERTICAL
        region.setAutoSizeTextTypeUniformWithConfiguration(13, 19, 1, TypedValue.COMPLEX_UNIT_PX)
        val texts = LinearLayout(context).apply {
            orientation = VERTICAL
            addView(region, LayoutParams(TEXT_WIDTH, 29))
            addView(range, LayoutParams(WRAP_CONTENT, 25))
            addView(rain, LayoutParams(WRAP_CONTENT, 25))
        }
        addView(texts)
        addView(divider, LayoutParams(1, 74).apply { marginStart = 12 })
        hours.forEach { addView(it.view, LayoutParams(0, MATCH_PARENT, 1f)) }
    }

    private fun hour(): Hour {
        val icon = ImageView(context)
        val time = context.text(17, color = SECONDARY)
        val temperature = context.text(19, true)
        val texts = LinearLayout(context).apply {
            orientation = VERTICAL
            addView(time, LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            addView(temperature, LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = 4 })
        }
        val view = LinearLayout(context).apply {
            gravity = Gravity.CENTER
            addView(icon, LayoutParams(38, 38))
            addView(texts, LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = 8 })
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
        val (image, name) = when (sky) {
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
        setImageResource(image)
        contentDescription = context.getString(name)
    }

    companion object {
        /** The cards reach closer to the edges of the screen than the clock, which leaves more room for the title. */
        const val LEFT = 20
        const val WIDE = 920
        const val NARROW = 312
        private const val TEXT_WIDTH = 150
        private const val HOURS = 5
        const val CARD = 0xA60A1536.toInt()
        const val CARD_EDGE = 0x26FFFFFF
    }
}

@SuppressLint("ViewConstructor")
internal class MusicCard(context: Context) : LinearLayout(context) {
    private val cover = ImageView(context).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        background = fill(0x24FFFFFF, 12f)
        clipToOutline = true
        visibility = GONE
    }
    private val title = context.text(25, true)
    private val detail = context.text(20, color = SECONDARY)
    private val play = button(R.drawable.ic_pause, R.string.cd_music_pause) { BluetoothMusic.togglePlay() }.apply {
        background = fill(0x24FFFFFF, 30f)
    }

    init {
        gravity = Gravity.CENTER_VERTICAL
        background = fill(WeatherCard.CARD, 22f, WeatherCard.CARD_EDGE, 1)
        setPadding(PADDING, 0, END, 0)
        visibility = GONE
        addView(cover, LayoutParams(80, 80).apply { marginEnd = 14 })
        val texts = LinearLayout(context).apply {
            orientation = VERTICAL
            addView(title)
            addView(detail, LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = 6 })
        }
        addView(texts, LayoutParams(0, WRAP_CONTENT, 1f))
        addView(button(R.drawable.ic_track_previous, R.string.cd_music_previous) { BluetoothMusic.previous() }, size())
        addView(play, size())
        addView(button(R.drawable.ic_track_next, R.string.cd_music_next) { BluetoothMusic.next() }, size())
    }

    private fun size() = LayoutParams(60, 60).apply { marginStart = 2 }

    private fun button(image: Int, name: Int, action: () -> Unit) = ImageView(context).apply {
        setImageResource(image)
        contentDescription = context.getString(name)
        setPadding(13, 13, 13, 13)
        setOnClickListener { action() }
    }

    /** With [wide], the card also takes the place of the weather card. */
    fun show(music: NowPlaying?, wide: Boolean) {
        visibility = if (music == null) GONE else VISIBLE
        if (music == null) return
        val space = layoutParams as FrameLayout.LayoutParams
        val left = if (wide) WeatherCard.LEFT else BESIDE_WEATHER
        if (space.leftMargin != left) {
            space.leftMargin = left
            space.width = RIGHT - left
            layoutParams = space
        }
        if (title.text.toString() != music.title) title.text = music.title
        if (detail.text.toString() != music.detail) detail.text = music.detail
        detail.visibility = if (music.detail.isEmpty()) GONE else VISIBLE
        if (cover.tag !== music.cover) {
            cover.tag = music.cover
            cover.setImageBitmap(music.cover)
        }
        val showCover = music.cover != null || music.awaitingCover
        if (showCover != (cover.visibility == VISIBLE)) {
            cover.visibility = if (showCover) VISIBLE else GONE
            // The cover keeps the same distance from the left edge as from the top and bottom.
            setPadding(if (showCover) 12 else PADDING, 0, END, 0)
        }
        if (play.tag != music.playing) {
            play.tag = music.playing
            play.setImageResource(if (music.playing) R.drawable.ic_pause else R.drawable.ic_play)
            play.contentDescription = context.getString(if (music.playing) R.string.cd_music_pause else R.string.cd_music_play)
        }
    }

    companion object {
        private const val PADDING = 20
        private const val END = 8
        private const val RIGHT = WeatherCard.LEFT + WeatherCard.WIDE
        const val BESIDE_WEATHER = WeatherCard.LEFT + WeatherCard.NARROW + 10
        const val WIDTH = RIGHT - BESIDE_WEATHER
    }
}
