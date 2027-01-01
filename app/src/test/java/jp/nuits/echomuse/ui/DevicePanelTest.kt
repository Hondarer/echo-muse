package jp.nuits.echomuse.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import jp.nuits.echomuse.service.ResourceHistory
import jp.nuits.echomuse.service.CardKind
import jp.nuits.echomuse.service.DeviceScreen
import jp.nuits.echomuse.service.RoomHistory
import jp.nuits.echomuse.service.RoomNoise
import jp.nuits.echomuse.service.PagePicture
import jp.nuits.muse.protocol.CommandFailure
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Instant
import java.time.ZoneId
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ja-rJP-w960dp-h480dp-land-mdpi", application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DevicePanelTest {
    @get:Rule val folder = TemporaryFolder()
    private val tokyo = ZoneId.of("Asia/Tokyo")
    private val now = Instant.parse("2026-12-30T21:26:00Z")

    private fun screen(hours: Int, growth: Double = 0.0): DeviceScreen {
        val file = File(folder.root, "$hours-$growth.csv")
        val history = ResourceHistory({ file }, { tokyo })
        val start = now.epochSecond - hours * 3_600L
        history.note(start, "start installed=2026-12-30T06:00 after=app_update")
        for (i in 0..hours * 12) {
            val hour = i / 12.0
            val call = hour % 7 in 3.0..3.4
            history.add(ResourceHistory.Record(
                start + i * 300L, start, ((90 + growth * hour + sin(i * .7) + if (call) 14 else 0) * 1024).toLong(), 11_300, ((60 + growth * hour) * 1024).toLong(), 41_600,
                70 + if (call) 8 else 0, 206 + i % 3, 26 + sin(i * 1.3) + if (call) 9 else 0, 291_220, 2_900_000, 52 + 3 * sin(hour / 4), call,
            ))
        }
        val room = RoomHistory({ File(folder.root, "room.csv") }, { tokyo })
        for (i in 0 until 200) if (hours > 10) room.sample(now.minusSeconds((200L - i) * 600), 50 + 40 * sin(i * .1).toFloat(), RoomNoise.Reading(i % 9 == 0, 60, 200, 900, i % 9 * 2_000, listOf(300L)))
        return DeviceScreen(history, room, { page, data, length -> DevicePanel(RuntimeEnvironment.getApplication()).draw(page, data, length) }, clock = { now }, zone = { tokyo }, storage = { 4_700_000 })
    }

    private fun DeviceScreen.open(name: String): PagePicture? {
        var picture: PagePicture? = null
        runBlocking { browse(name) { picture = it as PagePicture; true } }
        return picture
    }

    private fun DeviceScreen.picture(name: String) = open(name)!!.also { picture ->
        System.getenv("DEVICE_OUT")?.let { out -> File(out, "$name-${show("", 24, "") { false }.getString("growth")}.png").outputStream().use { (picture as BitmapDrawable).bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) } }
    }

    @Test fun theSummaryLeadsToThePagesAndBack() {
        val screen = screen(40)
        val summary = screen.picture(DeviceScreen.SUMMARY)
        val names = listOf("memory", "memory", "cpu", "threads", "device", "room").map { "device_${it}_24" }
        assertEquals(names, listOf(60f, 160f, 260f).flatMap { y -> listOf(100f, 500f).map { x -> summary.at(x, y + 40) } })
        assertNull(summary.at(300f, 20f))
        for (name in names.drop(1)) {
            val picture = screen.picture(name)
            assertEquals(DeviceScreen.SUMMARY, picture.at(30f, 30f))
            assertNull(picture.at(300f, 150f))
        }
        assertEquals("device_cpu_168", screen.open("device_cpu_24")!!.at(580f, 320f))
        // The chosen span has the color of what is chosen in the settings.
        for ((i, hours) in listOf(24, 168, 336).withIndex()) {
            val bitmap = screen.open("device_cpu_$hours")!!.bitmap
            assertEquals(listOf(i), (0..2).filter { bitmap.getPixel(450 + 92 * it, 334) == MINT })
        }
        screen.picture("device_memory_168")
        for (unknown in listOf("device_memory_5", "device_other_24", "device_room_168")) assertNull(screen.open(unknown))
    }

    @Test fun theAreaBelowACurveFadesToTheBottom() {
        val screen = screen(40)
        // Between the lines of the scale, from just below the curve to the bottom: the processor is blue, the brightness is orange.
        for ((name, heights, channel) in listOf(
            Triple("device_cpu_24", listOf(160, 200, 242), Color::blue), Triple("device_room_24", listOf(146, 160, 181), Color::red),
        )) {
            val page = screen.open(name)!!.bitmap
            val onBlack = Bitmap.createBitmap(page.width, page.height, Bitmap.Config.ARGB_8888)
            Canvas(onBlack).apply { drawColor(Color.BLACK); drawBitmap(page, 0f, 0f, null) }
            val shades = heights.map { channel(onBlack.getPixel(150, it)) }
            assertTrue("$name $shades", shades[0] > shades[1] + 5 && shades[1] > shades[2] + 5)
        }
    }

    @Test fun aCardOfItsOwnLeadsToTheSummaryToo() {
        val screen = screen(40)
        val card = screen.cards(setOf(CardKind.ROOM)).single().draw() as PagePicture
        assertEquals(DeviceScreen.SUMMARY, card.at(30f, 30f))
        assertNull(card.at(300f, 150f))
        assertTrue(screen(5).cards(setOf(CardKind.DEVICE)).single().draw() is DevicePicture)
    }

    @Test fun museGetsWhatTheScreenShows() {
        val growing = screen(40, growth = 1.6)
        growing.picture(DeviceScreen.SUMMARY)
        growing.picture("device_memory_24")
        val shown = mutableListOf<PagePicture>()
        val facts = growing.show("memory", 24, "") { shown += it as PagePicture; true }
        assertEquals("suspected", facts.getString("growth"))
        assertEquals("[\"app_memory_mb\"]", facts.getJSONArray("growing").toString())
        assertTrue(facts.getBoolean("shown"))
        assertEquals(5, facts.getJSONArray("columns").length())
        assertEquals(96, facts.getJSONArray("points").length())
        // The card says the same when Muse explains it later.
        assertEquals(facts.apply { remove("shown") }.toString(), JSONObject(shown.single().facts(true).toString()).toString())
        assertEquals("light_and_noise", growing.show("room", 500, "") { true }.getString("type"))

        val early = screen(5)
        early.picture(DeviceScreen.SUMMARY)
        early.picture("device_memory_24")
        val soon = early.show("", 24, "") { false }
        assertEquals("not_known_yet", soon.getString("growth"))
        assertEquals(20 * 60, soon.getInt("known_in_minutes"))
        assertTrue(soon.getJSONObject("now").has("light_level"))
        assertFalse(soon.has("points"))
        assertThrows(CommandFailure::class.java) { early.show("disk", 24, "") { false } }
    }

    @Test fun nothingIsShownBeforeTheFirstRecord() {
        val empty = DeviceScreen(ResourceHistory({ null }), RoomHistory({ null }), { _, _, _ -> error("nothing to draw") })
        assertFalse(empty.show("", 24, "") { true }.getBoolean("shown"))
        assertNull(empty.open(DeviceScreen.SUMMARY))
        assertTrue(empty.cards(empty.kinds).isEmpty())
    }

    @Test fun everyPageHasANameOfItsOwn() {
        assertEquals(DevicePages.ALL.size, DevicePages.ALL.map { it.id }.toSet().size)
        assertTrue(DevicePages.ALL.none { '_' in it.id || it.id == "portal" })
    }
}
