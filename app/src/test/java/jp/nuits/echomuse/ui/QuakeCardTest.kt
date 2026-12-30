package jp.nuits.echomuse.ui

import android.app.Application
import jp.nuits.echomuse.service.DisasterPicture
import jp.nuits.echomuse.service.DisasterView
import jp.nuits.echomuse.service.Disasters
import jp.nuits.echomuse.service.MapAreas
import jp.nuits.echomuse.service.Quake
import jp.nuits.echomuse.service.QuakePlace
import jp.nuits.echomuse.service.Region
import jp.nuits.echomuse.service.Shaking
import jp.nuits.echomuse.service.SqliteDisasterStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.time.Duration
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = Application::class)
class QuakeCardTest {
    private val now = Instant.parse("2026-12-30T06:00:00Z")

    private fun quake(id: String, at: Instant) = Quake(id, at, at.plusSeconds(240), "沖", 35.5, 141.0, 5.2, 40, Shaking.FOUR, Shaking.TWO)

    @Test fun keepsTheLastEarthquakesInTheirOrder() {
        val store = SqliteDisasterStore(RuntimeEnvironment.getApplication()) { now }
        for (hours in 0L..11) store.save(quake("q$hours", now.minus(Duration.ofHours(hours))))
        store.save(quake("q3", now.minus(Duration.ofHours(3))).copy(reported = now.plusSeconds(600), strongest = Shaking.FIVE_LOW))
        store.save(quake("q1", now.minus(Duration.ofHours(1))).copy(reported = now.plusSeconds(700), withdrawn = true))
        val last = store.lastQuakes(10)
        assertEquals(listOf(0, 2, 3, 4, 5, 6, 7, 8, 9, 10).map { "q$it" }, last.map { it.id })
        assertEquals(Shaking.FIVE_LOW, last[2].strongest)
        assertEquals("q0", store.latestQuake()!!.id)
        store.close()
    }

    @Test fun arrowsLeadToTheEarthquakesBeside() {
        val areas = File("src/main/assets/${MapAreas.ASSET}").useLines { MapAreas(it) }
        val region = Region("1000001", "東京都", "千代田区", "Tokyo", "Chiyoda", 35.694, 139.762)
        fun card(place: QuakePlace?) =
            DisasterPanel(RuntimeEnvironment.getApplication(), areas) { areas }.draw(DisasterView.Earthquake(region, quake("q", now), null, place)) as DisasterPicture
        val latest = card(QuakePlace(1, 3, null, "older")).apply { back = "summary" }
        assertEquals(Disasters.QUAKE + "older", latest.at(309f, 332f))
        assertNull("a button that leads nowhere does not lead back", latest.at(245f, 332f))
        assertEquals("summary", latest.at(500f, 200f))
        assertEquals(Disasters.QUAKE + "newer", card(QuakePlace(2, 3, "newer", "older")).at(245f, 332f))
        assertNull("there is only one", card(QuakePlace(1, 1, null, null)).at(309f, 332f))
    }
}
