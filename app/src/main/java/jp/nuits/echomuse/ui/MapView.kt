package jp.nuits.echomuse.ui

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Path
import jp.nuits.echomuse.service.MapAreas
import jp.nuits.echomuse.ui.DisasterPanel.Companion.OUTLINE
import jp.nuits.echomuse.ui.DisasterPanel.Companion.fill
import jp.nuits.echomuse.ui.DisasterPanel.Companion.line
import jp.nuits.echomuse.ui.DisasterPanel.Companion.outlined
import kotlin.math.cos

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

    fun home(latitude: Double, longitude: Double, name: String) {
        val x = x(longitude)
        val y = y(latitude)
        canvas.drawCircle(x, y, 9f, fill(OUTLINE))
        canvas.drawCircle(x, y, 7f, fill(Color.WHITE))
        canvas.drawCircle(x, y, 3.4f, fill(OUTLINE))
        canvas.outlined(name, x + 14, y + 7)
    }
}
