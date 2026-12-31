package jp.nuits.echomuse.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import jp.nuits.echomuse.service.MapAreas
import jp.nuits.echomuse.service.RainFrame
import jp.nuits.echomuse.service.RainLevel
import jp.nuits.echomuse.service.RainRadar
import jp.nuits.echomuse.service.RainTiles
import jp.nuits.echomuse.service.Region
import jp.nuits.echomuse.ui.DisasterPanel.Companion.LAND
import jp.nuits.echomuse.ui.DisasterPanel.Companion.OUTLINE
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
        if (frame == null) {
            ground(canvas, map)
            marks(canvas, map, region, name)
        } else {
            val layers = layers(region, name, left, right, bottom)
            canvas.drawBitmap(layers.ground, left, 0f, null)
            rain(map, frame, left, right, bottom).let {
                canvas.drawBitmap(it, left, 0f, null)
                it.recycle()
            }
            canvas.drawBitmap(layers.top, left, 0f, null)
        }
        canvas.restore()
    }

    private fun ground(canvas: Canvas, map: MapView) {
        canvas.drawColor(SEA)
        map.areas(areas) { LAND }
    }

    private fun marks(canvas: Canvas, map: MapView, region: Region, name: String) {
        val radius = RING_KM * map.pixelsPerKm
        val x = map.x(region.longitude)
        val y = map.y(region.latitude)
        // White is lost on yellow and light blue, and the dark line on blue and violet, so that one of them always shows.
        canvas.drawCircle(x, y, radius, line(OUTLINE, 4f))
        canvas.drawCircle(x, y, radius, line(Color.WHITE, 1.8f).apply { pathEffect = DashPathEffect(floatArrayOf(8f, 6f), 0f) })
        canvas.outlined("$RING_KM km", x, y - radius + 5, center = true, size = 13f)
        map.home(region.latitude, region.longitude, name)
    }

    /** What is the same at all times, below and above the rain. */
    private class Layers(val key: List<Any>, val ground: Bitmap, val top: Bitmap)

    /** Drawn once for a place and size. All panels share the last ones. */
    private fun layers(region: Region, name: String, left: Float, right: Int, bottom: Int): Layers {
        val key = listOf(areas, region, name, left, right, bottom)
        kept?.takeIf { it.key == key }?.let { return it }
        fun layer(draw: (Canvas, MapView) -> Unit): Bitmap {
            val bitmap = Bitmap.createBitmap(right - left.toInt(), bottom, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap).apply { translate(-left, 0f) }
            draw(canvas, MapView(canvas, left, region.latitude, region.longitude, RainRadar.WIDTH, right, bottom))
            return bitmap
        }
        return Layers(key, layer(::ground), layer { canvas, map ->
            map.areas(areas, null)
            marks(canvas, map, region, name)
        }).also { kept = it }
    }

    /** Each point of the screen takes the color of its place, because the tiles have another projection than the map. */
    private fun rain(map: MapView, frame: RainFrame, left: Float, right: Int, bottom: Int): Bitmap {
        val width = right - left.toInt()
        val columns = IntArray(width) { floor(RainTiles.x(map.longitude(left + it + .5f))).toInt() }
        val palette = IntArray(RainLevel.entries.size + 1) { if (it == 0) 0 else color(RainLevel.entries[it - 1]) }
        val levels = ByteArray(width)
        val colors = IntArray(width * bottom)
        var start = 0
        for (row in 0 until bottom) {
            val y = floor(RainTiles.y(map.latitude(row + .5f))).toInt()
            frame.row(columns, y, levels)
            for (column in 0 until width) colors[start + column] = palette[levels[column].toInt()]
            start += width
        }
        return Bitmap.createBitmap(colors, width, bottom, Bitmap.Config.ARGB_8888)
    }

    companion object {
        @Volatile private var kept: Layers? = null
        private const val RING_KM = 50

        /** The colors of the agency. The almost white one of the weakest rain would outshine the others on a dark map. */
        fun color(level: RainLevel) = if (level == RainLevel.TRACE) level.color and 0xFFFFFF or 0x60000000 else level.color
    }
}
