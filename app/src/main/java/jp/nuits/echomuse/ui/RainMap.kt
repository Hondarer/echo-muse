package jp.nuits.echomuse.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.DashPathEffect
import jp.nuits.echomuse.service.MapAreas
import jp.nuits.echomuse.service.RainFrame
import jp.nuits.echomuse.service.RainLevel
import jp.nuits.echomuse.service.RainRadar
import jp.nuits.echomuse.service.RainTiles
import jp.nuits.echomuse.service.Region
import jp.nuits.echomuse.ui.DisasterPanel.Companion.LAND
import jp.nuits.echomuse.ui.DisasterPanel.Companion.SEA
import jp.nuits.echomuse.ui.DisasterPanel.Companion.line
import jp.nuits.echomuse.ui.DisasterPanel.Companion.outlined
import kotlin.math.floor

/** The rain over the map around the user. It needs no panel, so that other screens can have it in another size. */
internal class RainMap(private val areas: MapAreas) {
    /** Without a [frame] only the map is drawn. The caller has to name the source. */
    fun draw(canvas: Canvas, region: Region, name: String, frame: RainFrame?, left: Float, right: Int, bottom: Int) {
        val map = MapView(canvas, left, region.latitude, region.longitude, RainRadar.WIDTH, right, bottom)
        canvas.save()
        canvas.clipRect(left, 0f, right.toFloat(), bottom.toFloat())
        canvas.drawColor(SEA)
        map.areas(areas) { LAND }
        if (frame != null) {
            rain(map, frame, left, right, bottom).let {
                canvas.drawBitmap(it, left, 0f, null)
                it.recycle()
            }
            map.areas(areas, null)
        }
        val radius = RING_KM * map.pixelsPerKm
        val x = map.x(region.longitude)
        val y = map.y(region.latitude)
        canvas.drawCircle(x, y, radius, line(0x80FFFFFF.toInt(), 1.2f).apply { pathEffect = DashPathEffect(floatArrayOf(4f, 6f), 0f) })
        canvas.outlined("$RING_KM km", x, y - radius + 5, center = true, size = 13f)
        map.home(region.latitude, region.longitude, name)
        canvas.restore()
    }

    /** Each point of the screen takes the color of its place, because the tiles have another projection than the map. */
    private fun rain(map: MapView, frame: RainFrame, left: Float, right: Int, bottom: Int): Bitmap {
        val width = right - left.toInt()
        val columns = IntArray(width) { floor(RainTiles.x(map.longitude(left + it + .5f))).toInt() }
        val colors = IntArray(width * bottom)
        for (row in 0 until bottom) {
            val y = floor(RainTiles.y(map.latitude(row + .5f))).toInt()
            for (column in 0 until width) frame.at(columns[column], y)?.let { colors[row * width + column] = color(it) }
        }
        return Bitmap.createBitmap(colors, width, bottom, Bitmap.Config.ARGB_8888)
    }

    companion object {
        private const val RING_KM = 50

        /** The colors of the agency. The almost white one of the weakest rain would outshine the others on a dark map. */
        fun color(level: RainLevel) = if (level == RainLevel.TRACE) level.color and 0xFFFFFF or 0x60000000 else level.color
    }
}
