package jp.nuits.echomuse.ui

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Path
import android.graphics.RectF
import jp.nuits.echomuse.service.MapAreas
import jp.nuits.echomuse.ui.DisasterPanel.Companion.OUTLINE
import jp.nuits.echomuse.ui.DisasterPanel.Companion.fill
import jp.nuits.echomuse.ui.DisasterPanel.Companion.line
import jp.nuits.echomuse.ui.DisasterPanel.Companion.outlined
import jp.nuits.echomuse.ui.DisasterPanel.Companion.paint
import kotlin.math.IEEErem
import kotlin.math.cos
import kotlin.math.hypot

/** What a map shows: this place in the middle, and [degrees] of longitude from its left to its right edge. */
internal data class MapFrame(val latitude: Double, val longitude: Double, val degrees: Double) {
    companion object {
        /** Of a map without anything far away. */
        private const val USUAL = 3.4
        /** The outlines are too rough for more. */
        private const val CLOSEST = 0.8
        /** Between a place and the edge, so that its mark is not cut off and the credit stays free. */
        private const val MARGIN_X = 40
        private const val MARGIN_Y = 44
        /** Between the user and the nearest place, so that one mark does not cover the other. */
        private const val APART = 60

        /** The same [longitude], but beyond 180 degrees if that is the shorter way from [home]. */
        fun shortWay(longitude: Double, home: Double) = home + (longitude - home).IEEErem(360.0)

        /** The frame with the user and all [places] (latitude and longitude) on a map of this size in pixels. */
        fun around(latitude: Double, longitude: Double, places: List<Pair<Double, Double>>, width: Float, height: Float): MapFrame {
            val seen = places + (latitude to longitude)
            val middle = (seen.minOf { it.first } + seen.maxOf { it.first }) / 2
            val stretch = 1 / cos(Math.toRadians(middle))
            val nearest = places.minOfOrNull { hypot(it.second - longitude, (it.first - latitude) * stretch) }
            return MapFrame(
                middle, (seen.minOf { it.second } + seen.maxOf { it.second }) / 2,
                maxOf(
                    if (nearest == null) USUAL else (nearest * width / APART).coerceIn(CLOSEST, USUAL),
                    (seen.maxOf { it.second } - seen.minOf { it.second }) * width / (width - 2 * MARGIN_X),
                    (seen.maxOf { it.first } - seen.minOf { it.first }) * stretch * width / (height - 2 * MARGIN_Y),
                ),
            )
        }
    }
}

/** A map from [left] to [right] and from 0 to [bottom], [degrees] of longitude wide, with this place in the middle. */
internal class MapView(
    private val canvas: Canvas, private val left: Float, private val latitude: Double, private val longitude: Double, degrees: Double,
    private val right: Int, private val bottom: Int,
) {
    private val scale = (right - left) / degrees
    private val stretch = 1 / cos(Math.toRadians(latitude))

    fun x(at: Double) = (left + (right - left) / 2 + (at - longitude) * scale).toFloat()
    fun y(at: Double) = (bottom / 2 - (at - latitude) * scale * stretch).toFloat()
    fun longitude(x: Float) = longitude + (x - left - (right - left) / 2) / scale
    fun latitude(y: Float) = latitude - (y - bottom / 2) / (scale * stretch)
    val pixelsPerKm get() = (scale * stretch / MapAreas.KM_PER_DEGREE).toFloat()

    fun path(points: FloatArray) = Path().apply {
        for (i in points.indices step 2) {
            val x = x(points[i].toDouble())
            val y = y(points[i + 1].toDouble())
            if (i == 0) moveTo(x, y) else lineTo(x, y)
        }
    }

    /** The borders of the areas, filled with [color] unless it is null. */
    fun areas(shapes: MapAreas, color: ((String) -> Int)?) {
        val border = line(OUTLINE, 1.1f)
        for (area in shapes.all) {
            val inside = color?.let { fill(it(area.code)) }
            for (points in area.outlines) {
                if (!visible(points)) continue
                val path = path(points).apply { close() }
                if (inside != null) canvas.drawPath(path, inside)
                canvas.drawPath(path, border)
            }
        }
    }

    /** Most of the country is outside, and drawing it takes time all the same. */
    private fun visible(points: FloatArray): Boolean {
        var west = Float.MAX_VALUE
        var east = -Float.MAX_VALUE
        var south = Float.MAX_VALUE
        var north = -Float.MAX_VALUE
        for (i in points.indices step 2) {
            west = minOf(west, points[i])
            east = maxOf(east, points[i])
            south = minOf(south, points[i + 1])
            north = maxOf(north, points[i + 1])
        }
        return x(east.toDouble()) >= left - 2 && x(west.toDouble()) <= right + 2 && y(south.toDouble()) >= -2 && y(north.toDouble()) <= bottom + 2
    }

    /** With the name on the side where it stays on the map and does not cover [other], if there is one. */
    fun homeInside(latitude: Double, longitude: Double, name: String, other: RectF? = null) {
        val x = x(longitude)
        val y = y(latitude)
        val length = 18 + paint(19f, true).measureText(name)
        val beyond = x + length > right
        val free = listOf(false, true).firstOrNull { toLeft ->
            val box = if (toLeft) RectF(x - length, y - 14, x, y + 14) else RectF(x, y - 14, x + length, y + 14)
            box.left >= left && box.right <= right && (other == null || !RectF.intersects(box, other))
        }
        home(latitude, longitude, name, toLeft = free ?: beyond)
    }

    /** The name stands to the right of the mark, or to its left with [toLeft]. */
    fun home(latitude: Double, longitude: Double, name: String, toLeft: Boolean = false) {
        val x = x(longitude)
        val y = y(latitude)
        canvas.drawCircle(x, y, 9f, fill(OUTLINE))
        canvas.drawCircle(x, y, 7f, fill(Color.WHITE))
        canvas.drawCircle(x, y, 3.4f, fill(OUTLINE))
        canvas.outlined(name, if (toLeft) x - 14 - paint(19f, true).measureText(name) else x + 14, y + 7)
    }
}
