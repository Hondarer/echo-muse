package jp.nuits.echomuse.service

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import jp.nuits.echomuse.ui.NoticeDetail
import jp.nuits.echomuse.ui.RoomPicture
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [30], application = Application::class)
class CallCardTest {
    private val region = Region("1000001", "東京都", "千代田区", "Tokyo", "Chiyoda", 35.694, 139.762)
    private val now = Instant.parse("2026-12-30T05:00:00Z")
    private val resources get() = RuntimeEnvironment.getApplication().resources
    private val bitmap = Bitmap.createBitmap(20, 20, Bitmap.Config.ARGB_8888)
    private val news = NewsFlash("見本", now, listOf("見出し", "本文"))
    private val notice = MuseNotice("1", "牛乳を買う時間です。".repeat(30), LocalDateTime.of(2026, 12, 30, 14, 0))

    private fun picture(view: DisasterView = DisasterView.News(news, CardPlace(2, 3, "a", "b"))) = DisasterPicture(resources, bitmap, view, emptyList())

    private fun ask(card: CallCard?, inCall: Boolean = true): Pair<JSONObject, List<Drawable>> {
        val shown = mutableListOf<Drawable>()
        val draw: suspend (MuseNotice) -> Drawable? = { NoticeDetail.picture(RuntimeEnvironment.getApplication(), "もふこ", it) }
        return runBlocking { CallCard.answer(card, true, draw) { inCall && shown.add(it) } } to shown
    }

    @Test fun keepsWhatWasOnTheScreen() {
        val card = picture()
        assertNull(CallCard.of(EchoMuseUiState()))
        assertSame(card, CallCard.of(EchoMuseUiState(standbyCard = card))?.picture)
        // An open notice covers the card, and a report covers both.
        assertSame(notice, CallCard.of(EchoMuseUiState(standbyCard = card, openNotice = notice))?.notice)
        val report = picture()
        assertSame(report, CallCard.of(EchoMuseUiState(standbyCard = card, openNotice = notice, alertPanel = report))?.picture)
        assertSame(report, CallCard.of(EchoMuseUiState(standbyCard = card), report)?.picture)
        // A photo covers the card, but is none.
        assertNull(CallCard.of(EchoMuseUiState(standbyCard = card, alertPanel = ColorDrawable(Color.RED))))
    }

    @Test fun showsTheSamePictureWithItsFacts() {
        val card = picture()
        val (result, shown) = ask(CallCard.of(EchoMuseUiState(standbyCard = card)))
        assertSame(card, shown.single())
        assertTrue(result.getBoolean("shown"))
        val facts = result.getJSONObject("card")
        assertEquals("見出し\n本文", facts.getString("text"))
        assertEquals(news.id to 2, facts.getString(Disasters.NEWS_ID) to facts.getInt("position"))
        assertFalse(ask(CallCard.of(EchoMuseUiState(standbyCard = card)), inCall = false).first.getBoolean("shown"))
    }

    @Test fun saysThatThereWasNoCard() {
        val (result, shown) = ask(null)
        assertEquals("no_card", result.getString("reason"))
        assertFalse(result.getBoolean("shown"))
        assertTrue(shown.isEmpty())
    }

    @Test fun tellsWhatIsMissingInTheSummary() {
        val view = DisasterView.Summary(region, null, null, null, null, emptyList(), null, null)
        val card = picture(view)
        val facts = card.facts(true)
        for (key in listOf("warnings", "weather", "rain", "earthquake", "tsunami", "volcanoes")) assertEquals(key, Disasters.NOT_RECEIVED, facts.get(key))
        assertFalse(facts.has("typhoons"))
        // The rain comes later into the same picture, and its facts with it.
        card.replace(picture(view.copy(rain = RainRadar.sample(region, now))))
        assertTrue(card.facts(true).getJSONObject("rain").has("next_hour"))
    }

    @Test fun explainsTheGraphOfTheRoom() {
        val from = now.epochSecond - 3_600
        val trend = RoomHistory.Trend(from, now.epochSecond, 900, listOf(RoomHistory.Record(from, 100.0, 90.0, 110.0, 5, 9, 0, 1_000)))
        val facts = RoomPicture(resources, bitmap, trend, ZoneId.of("Asia/Tokyo")).facts(true)
        assertEquals("light_and_noise", facts.getString("type"))
        assertEquals(1, facts.getJSONArray("points").length())
        assertEquals("2026-12-30T13:00", facts.getString("recorded_since"))
    }

    @Test fun drawsANotice() {
        val photo = BitmapDrawable(resources, Bitmap.createBitmap(300, 400, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GREEN) })
        val (result, shown) = ask(CallCard.of(EchoMuseUiState(openNotice = notice.copy(images = listOf(photo)))))
        assertEquals(notice.text, result.getJSONObject("card").getString("text"))
        val drawn = (shown.single() as BitmapDrawable).bitmap
        assertEquals(MusePictures.WIDTH to MusePictures.HEIGHT, drawn.width to drawn.height)
        assertTrue((0 until drawn.width).any { drawn.getPixel(it, 150) == Color.GREEN })
        System.getenv("CARD_OUT")?.let { File(it).outputStream().use { out -> drawn.compress(Bitmap.CompressFormat.PNG, 100, out) } }
    }
}
