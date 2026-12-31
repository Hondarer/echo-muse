package jp.nuits.echomuse.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import jp.nuits.echomuse.service.DisasterFeed
import jp.nuits.echomuse.service.DisasterView
import jp.nuits.echomuse.service.MapAreas
import jp.nuits.echomuse.service.Region
import jp.nuits.echomuse.service.Volcanoes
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
import kotlin.math.hypot

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [30], application = Application::class, qualifiers = "ja")
class VolcanoMapTest {
    private val areas = File("src/main/assets/${MapAreas.ASSET}").useLines { MapAreas(it) }
    private val quiet = File("src/main/assets/${DisasterFeed.VOLCANO_LIST}").readLines().filter { it.isNotBlank() }.map { it.split('\t') }
        .map { Volcanoes.Volcano(it[0], it[1], it[2], it[3].toDouble(), it[4].toDouble(), 1, it[5] == "1") }
    private val iwata = Region("2221100", "静岡県", "磐田市", "Shizuoka", "Iwata", 34.718, 137.851)
    private val kagoshima = Region("4620100", "鹿児島県", "鹿児島市", "Kagoshima", "Kagoshima", 31.597, 130.557)
    private val odawara = Region("1420600", "神奈川県", "小田原市", "Kanagawa", "Odawara", 35.265, 139.152)

    private val now = Instant.parse("2026-12-31T03:00:00Z")

    /** [levels] are by the code of the volcano, and [near] are the codes of those that can affect the user. */
    private fun draw(region: Region, levels: Map<String, Int>, near: Set<String> = emptySet()): Bitmap {
        val report = Volcanoes(now, quiet.map { volcano ->
            levels[volcano.code]?.let { volcano.copy(level = it, label = if (it == 3) "入山規制" else "火口周辺規制", near = volcano.code in near, reported = now) } ?: volcano
        })
        val card = DisasterPanel(RuntimeEnvironment.getApplication(), areas) { areas }.draw(DisasterView.Mountains(region, report))
        return Bitmap.createBitmap(DisasterPanel.WIDTH, DisasterPanel.HEIGHT, Bitmap.Config.ARGB_8888).also { card.setBounds(0, 0, DisasterPanel.WIDTH, DisasterPanel.HEIGHT); card.draw(Canvas(it)) }
    }

    /** Where the user and the volcano are on the map, in the pixels of the card. */
    private fun marks(region: Region, code: String): List<Pair<Float, Float>> {
        val volcano = quiet.first { it.code == code }
        val frame = MapFrame.around(region.latitude, region.longitude, listOf(volcano.latitude to volcano.longitude), DisasterPanel.WIDTH - 411f, DisasterPanel.HEIGHT.toFloat())
        val map = MapView(Canvas(), 411f, frame.latitude, frame.longitude, frame.degrees, DisasterPanel.WIDTH, DisasterPanel.HEIGHT)
        return listOf(map.x(region.longitude) to map.y(region.latitude), map.x(volcano.longitude) to map.y(volcano.latitude))
    }

    @Test fun theUserAndEveryVolcanoOfTheCountryFitOnOneMap() {
        for (region in listOf(iwata, kagoshima, odawara)) for (volcano in quiet) for ((x, y) in marks(region, volcano.code)) {
            assertTrue("${volcano.name} from ${region.city}: $x, $y", x in 450f..701f && y in 43f..321f)
        }
    }

    @Test fun aVolcanoBesideTheUserDoesNotLieUnderTheMarkOfTheUser() {
        val (home, volcano) = marks(kagoshima, SAKURAJIMA)
        assertTrue(hypot(home.first - volcano.first, home.second - volcano.second) > 30)
    }

    @Test fun theMapStaysAsItIsWithoutAVolcano() {
        assertEquals(MapFrame(34.718, 137.851, 3.4), MapFrame.around(34.718, 137.851, emptyList(), 329f, 364f))
    }

    /** The mark has the color of its level. The checked point is beside the number in it. */
    @Test fun theVolcanoOfTheTextIsDrawnFarAwayAndNearby() {
        for ((region, code) in listOf(iwata to SAKURAJIMA, iwata to IOTO, kagoshima to SAKURAJIMA, odawara to HAKONE)) {
            val card = draw(region, mapOf(code to 3))
            val (x, y) = marks(region, code)[1]
            assertEquals("$code from ${region.city}", DisasterPanel.volcanoColor(3), card.getPixel(x.toInt() - 10, y.toInt() + 10))
        }
    }

    private companion object {
        const val SAKURAJIMA = "506"
        const val HAKONE = "315"
        const val IOTO = "329"
    }
}
