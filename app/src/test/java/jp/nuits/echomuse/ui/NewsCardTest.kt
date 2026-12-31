package jp.nuits.echomuse.ui

import android.app.Application
import jp.nuits.echomuse.service.CardPlace
import jp.nuits.echomuse.service.CoastTsunami
import jp.nuits.echomuse.service.DisasterPicture
import jp.nuits.echomuse.service.DisasterSamples
import jp.nuits.echomuse.service.DisasterView
import jp.nuits.echomuse.service.Disasters
import jp.nuits.echomuse.service.MapAreas
import jp.nuits.echomuse.service.NewsFlash
import jp.nuits.echomuse.service.RainRadar
import jp.nuits.echomuse.service.Region
import jp.nuits.echomuse.service.RegionWarnings
import jp.nuits.echomuse.service.Tsunami
import jp.nuits.echomuse.service.TsunamiLevel
import jp.nuits.echomuse.service.Warning
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [30], application = Application::class, qualifiers = "ja")
class NewsCardTest {
    private val areas = File("src/main/assets/${MapAreas.ASSET}").useLines { MapAreas(it) }
    private val region = Region("1000001", "東京都", "千代田区", "Tokyo", "Chiyoda", 35.694, 139.762)

    private fun card(view: DisasterView) = DisasterPanel(RuntimeEnvironment.getApplication(), areas) { areas }.draw(view) as DisasterPicture

    /** The example of the documentation of AXIS. */
    private val example = NewsFlash.of(JSONObject(
        """{"Title": "NHKニュース速報", "Text": ["第１６５回直木賞に", "佐藤究さんと澤田瞳子さん", "佐藤究さん「テスカトリポカ」", "澤田瞳子さん「星落ちて、なお」"], "ReportDateTime": "2021-07-14T17:55:00+09:00"}""",
    ))!!

    @Test fun readsTheExampleOfTheSource() {
        assertEquals("NHKニュース速報", example.source)
        assertEquals(4, example.lines.size)
        assertEquals(Instant.parse("2021-07-14T08:55:00Z"), example.reported)
    }

    @Test fun onlyTheButtonsLeadSomewhere() {
        val latest = card(DisasterView.News(example, CardPlace(1, 3, null, "older")))
        assertEquals(Disasters.NEWS_VIEW + "older", latest.at(692f, 332f))
        assertNull("nothing is newer", latest.at(628f, 332f))
        assertNull("there is no arrow to the summary", latest.at(39f, 33f))
        assertNull(latest.at(300f, 200f))
        assertEquals(Disasters.NEWS_VIEW + "newer", card(DisasterView.News(example, CardPlace(2, 3, "newer", "older"))).at(628f, 332f))
        assertNull("there is only one", card(DisasterView.News(example, CardPlace(1, 1, null, null))).at(692f, 332f))
    }

    @Test fun onlyTheSignOfTheSummaryHasTheColorOfTheWarnings() {
        fun summary(vararg levels: Int) = card(DisasterView.Summary(
            region, RegionWarnings("", Instant.EPOCH, levels.map { Warning("大雨", it) }), null,
            Tsunami(Instant.EPOCH, listOf(CoastTsunami("1", "東京湾内湾", TsunamiLevel.WARNING)), listOf("1")), null, emptyList(), null, null,
        )).bitmap
        // Inside of the triangle, left of the exclamation mark.
        fun sign(vararg levels: Int) = summary(*levels).getPixel(45, 117)
        for (level in 2..5) assertEquals(DisasterPanel.levelColor(level), sign(2, level))
        assertEquals("only lines without a warning", DisasterPanel.TILE, sign())
        // The upper edges of the fields of the warnings and of the tsunami.
        for ((x, y) in listOf(600 to 61, 300 to 263)) assertEquals(DisasterPanel.TILE, summary(3).getPixel(x, y))
    }

    @Test fun theFieldsOfTheSummaryLeadToTheirViews() {
        val summary = card(DisasterView.Summary(region, null, null, null, null, emptyList(), null, null))
        assertEquals(listOf("weather", "rain_0", "earthquake", "volcano"), listOf(190f to 210f, 550f to 210f, 190f to 300f, 550f to 300f).map { (x, y) -> summary.at(x, y) })
    }

    @Test fun theTimesOfTheRadarCanBeTouched() {
        val radar = card(DisasterView.Rainfall(region, RainRadar.sample(region, Instant.EPOCH), 0))
        assertEquals(RainRadar.STEPS.map { "rain_$it" }, RainRadar.STEPS.indices.map { radar.at(20f + 313f / 7 * (it + .5f), 224f) })
        // The buttons are still the same.
        assertEquals(listOf("rain_0", "rain_30", "rain_60"), listOf(70f, 176f, 283f).map { radar.at(it, 282f) })
        // A button is chosen only for its own time, whether that or the field of the time was touched.
        var rain = RainRadar.sample(region, Instant.EPOCH)
        fun chosen(minutes: Int): List<Int> {
            if (rain.lacks(minutes) != null) rain = rain.with(RainRadar.sample(region, rain.time, minutes, whole = true))
            val picture = card(DisasterView.Rainfall(region, rain, minutes))
            val colors = listOf(25, 132, 239).map { picture.bitmap.getPixel(it, 282) }
            return colors.indices.filter { colors[it] == MINT }.map { RainRadar.MAPS[it] }
        }
        for (minutes in RainRadar.STEPS) assertEquals(listOf(minutes).filter { it in RainRadar.MAPS }, chosen(minutes))
        assertNull("without data there is nothing to choose", card(DisasterView.Rainfall(region, null, 0)).at(100f, 224f))
    }
}
