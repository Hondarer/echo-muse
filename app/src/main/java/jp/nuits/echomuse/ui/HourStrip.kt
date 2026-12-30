package jp.nuits.echomuse.ui

import android.annotation.SuppressLint
import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import jp.nuits.echomuse.R
import jp.nuits.echomuse.service.WeatherState
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The weather of the next hours, one by one. The cards have it for days or in steps of 3 hours. */
@SuppressLint("ViewConstructor")
internal class HourStrip(context: Context) : LinearLayout(context) {
    private class Hour(val view: View, val time: TextView, val icon: ImageView, val temperature: TextView)

    private val hours = List(WIDE_HOURS) { hour() }
    private var state = WeatherState()

    init {
        gravity = Gravity.CENTER_VERTICAL
        background = fill(WeatherCard.CARD, WeatherCard.COMPACT_RADIUS, WeatherCard.CARD_EDGE, 1)
        setPadding(14, 0, 6, 0)
        visibility = GONE
        addView(LinearLayout(context).apply {
            orientation = VERTICAL
            addView(context.text(15, true).apply { isFallbackLineSpacing = false; setText(R.string.hours_title) })
            // The source asks for its name wherever its data is shown.
            addView(context.text(11, color = 0x99FFFFFF.toInt()).apply { setText(R.string.hours_credit) }, LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = 5 })
        }, LayoutParams(WORDS, WRAP_CONTENT))
        hours.forEach { addView(it.view, LayoutParams(0, MATCH_PARENT, 1f)) }
    }

    private fun hour(): Hour {
        val time = context.text(14, color = SECONDARY).apply { isFallbackLineSpacing = false }
        val icon = ImageView(context)
        val temperature = context.text(17, true).apply { isFallbackLineSpacing = false }
        val view = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER
            // The characters are high in their lines, so everything moves down by 1px to look centered.
            setPadding(0, 2, 0, 0)
            addView(time, LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            addView(icon, LayoutParams(28, 28))
            addView(temperature, LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        }
        return Hour(view, time, icon, temperature)
    }

    /** Fills [width] pixels from [left]. Returns false without a forecast, and then there is nothing. */
    fun show(weather: WeatherState, left: Int, width: Int): Boolean {
        state = weather
        val space = layoutParams as FrameLayout.LayoutParams
        if (space.leftMargin != left || space.width != width) layoutParams = space.apply {
            leftMargin = left
            this.width = width
        }
        refresh()
        return visibility == VISIBLE
    }

    /** Moves on to the next hours as time passes. */
    fun refresh() {
        // In the place of the memo, of the music, or of both.
        val count = when (layoutParams.width) {
            in 0 until 300 -> 3
            in 300 until 600 -> 6
            else -> WIDE_HOURS
        }
        val coming = state.forecast?.takeIf { state.enabled }?.upcoming(LocalDateTime.now(), count, step = 1).orEmpty()
        visibility = if (coming.isEmpty()) GONE else VISIBLE
        if (tag == coming) return
        tag = coming
        val pattern = DateTimeFormatter.ofPattern(context.getString(R.string.weather_hour_pattern), Locale.getDefault())
        hours.forEachIndexed { i, cell ->
            val hour = coming.getOrNull(i)
            cell.view.visibility = if (hour == null) GONE else VISIBLE
            if (hour == null) return@forEachIndexed
            val (image, name) = skyPicture(hour.sky)
            cell.time.text = pattern.format(hour.time)
            cell.icon.setImageResource(image)
            cell.icon.contentDescription = context.getString(name)
            cell.temperature.text = context.getString(R.string.weather_temperature, hour.temperature)
        }
    }

    private companion object {
        const val WIDE_HOURS = 9
        const val WORDS = 94
    }
}
