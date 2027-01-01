package jp.nuits.echomuse.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import jp.nuits.echomuse.service.DisasterView
import jp.nuits.echomuse.service.EarlyWarning
import jp.nuits.echomuse.service.MapAreas
import jp.nuits.echomuse.service.Quake
import jp.nuits.echomuse.service.Region
import jp.nuits.echomuse.service.Shaking
import jp.nuits.echomuse.service.ShakenPlace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Instant
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [30], application = Application::class, qualifiers = "ja")
class QuakeMapTest {
    private val areas = File("src/main/assets/${MapAreas.ASSET}").useLines { MapAreas(it) }
    private val iwata = Region("2221100", "静岡県", "磐田市", "Shizuoka", "Iwata", 34.718, 137.851)
    private val now = Instant.parse("2026-12-31T03:00:00Z")
    private val panel get() = DisasterPanel(RuntimeEnvironment.getApplication(), areas) { areas }

    private fun draw(place: String, latitude: Double, longitude: Double, home: Shaking?, places: List<ShakenPlace>): Bitmap {
        val quake = Quake("q", now, now.plusSeconds(240), place, latitude, longitude, 6.4, 30, places.maxOf { it.shaking }, home, places, "この地震による津波の心配はありません。")
        val card = panel.draw(DisasterView.Earthquake(iwata, quake, null, null))
        return Bitmap.createBitmap(DisasterPanel.WIDTH, DisasterPanel.HEIGHT, Bitmap.Config.ARGB_8888).also { card.setBounds(0, 0, it.width, it.height); card.draw(Canvas(it)) }
    }

    private val yonaguni = ShakenPlace("与那国町", 24.468, 123.005, Shaking.FOUR)
    private val ishigaki = ShakenPlace("石垣市", 24.34, 124.156, Shaking.THREE)

    /** The points of the map with this color. */
    private fun Bitmap.has(color: Int): List<Pair<Int, Int>> = (357 until width).flatMap { x -> (0 until height).filter { getPixel(x, it) == color }.map { x to it } }

    @Test fun theUserAndAFarEpicenterFitOnOneMap() {
        for ((latitude, longitude) in FAR) {
            val card = draw("遠く", latitude, longitude, null, listOf(yonaguni))
            // A map without room for one of them would lack its mark.
            val reds = card.has(DisasterPanel.RED)
            assertTrue("epicenter $latitude $longitude", reds.isNotEmpty() && reds.all { (x, y) -> x in 375..722 && y in 18..346 })
            val warning = panel.early(EarlyWarning("e", now, now, "遠く", latitude, longitude, "10km", 7.0, Shaking.FOUR, emptyMap()), iwata, "none", areas)
            assertTrue("early $latitude $longitude: ${warning.x}, ${warning.y}", warning.x in 560f..930f && warning.y in 30f..450f)
        }
    }

    private fun early(latitude: Double?, longitude: Double?, cancelled: Boolean = false) =
        panel.early(EarlyWarning("e", now, now, "近く", latitude, longitude, "10km", 7.0, Shaking.FOUR, emptyMap(), cancelled), iwata, "none", areas)

    @Test fun theMapOfAnEarlyWarningIsAsCloseAsThatOfAVolcano() {
        // Off the coast nearby, off Kushiro and off Okinawa.
        for ((latitude, longitude) in listOf(34.418 to 138.951, 42.9 to 144.4, 26.2 to 127.7)) {
            val frame = MapFrame.around(iwata.latitude, iwata.longitude, listOf(latitude to longitude), 430f, 480f)
            val map = MapView(Canvas(), DisasterPanel.EARLY_MAP, frame.latitude, frame.longitude, frame.degrees, 960, 480)
            val screen = early(latitude, longitude)
            assertEquals(map.x(longitude), screen.x, .01f)
            assertEquals(map.y(latitude), screen.y, .01f)
            assertEquals(map.pixelsPerKm, screen.pixelsPerKm, 1e-4f)
        }
    }

    @Test fun theMapOfAnEarlyWarningHasTheGrayOfTheCards() {
        for (cancelled in listOf(false, true)) {
            val picture = early(34.418, 138.951, cancelled).picture
            val bitmap = Bitmap.createBitmap(960, 480, Bitmap.Config.ARGB_8888).also { picture.setBounds(0, 0, 960, 480); picture.draw(Canvas(it)) }
            val colors = (530 until 960 step 5).flatMap { x -> (0 until 480 step 5).map { bitmap.getPixel(x, it) } }.groupingBy { it }.eachCount()
            assertEquals(setOf(DisasterPanel.SEA, DisasterPanel.LAND), colors.entries.sortedByDescending { it.value }.take(2).map { it.key }.toSet())
        }
    }

    @Test fun withoutAnEpicenterTheUserIsInTheMiddleOfTheMap() {
        val screen = early(null, null)
        assertEquals(745f, screen.x, .01f)
        assertEquals(240f, screen.y, .01f)
        assertEquals(0f, screen.pixelsPerKm)
    }

    @Test fun theWayToTheEpicenterIsTheShorterOne() {
        assertEquals(204.0, MapFrame.shortWay(-156.0, 137.851), 1e-6)
        assertEquals(122.9, MapFrame.shortWay(122.9, 137.851), 1e-6)
    }

    @Test fun mapsOfEarthquakesInMostOfTheCountryHardlyChange() {
        // Off Kushiro, off Okinawa, Kumamoto and near the user.
        for ((latitude, longitude) in listOf(42.9 to 144.4, 26.2 to 127.7, 32.8 to 130.7, 34.6 to 138.2)) {
            val before = maxOf(3.4, abs(longitude - iwata.longitude) * 1.7, abs(latitude - iwata.latitude) * 2.2).coerceAtMost(14.0)
            assertTrue(MapFrame.around(iwata.latitude, iwata.longitude, listOf(latitude to longitude), DisasterPanel.WIDTH - 357f, DisasterPanel.HEIGHT.toFloat()).degrees <= before * 1.05)
        }
    }

    private companion object {
        /** Yonaguni, Taiwan, the south of Taiwan, Etorofu, Alaska and Chile. */
        val FAR = listOf(24.4 to 122.9, 23.8 to 121.6, 21.9 to 120.7, 45.0 to 148.0, 58.0 to -156.0, -35.0 to -72.0)
    }
}
