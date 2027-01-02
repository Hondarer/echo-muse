package jp.nuits.echomuse.service

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import jp.nuits.echomuse.ui.PhotoPicture
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Instant
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "ja")
class KeptPhotosTest {
    private val app = RuntimeEnvironment.getApplication()
    private var now = Instant.parse("2027-01-02T03:00:00Z")
    private val store = SlideStore(app, SlideStore.PHOTOS) { now }
    private var state = EchoMuseUiState(pairedOwnerKey = "me", cards = CardSettings(enabled = true), callPhase = CallPhase.LISTENING)
    private val events = mutableListOf<String>()
    private var appears = CardArrival.Appears.NOW
    private var drawOnce: () -> Drawable? = { null }
    /** The ids of the photos in the call, and whether each is shown now. */
    private val inCall = mutableMapOf<String, Boolean>()
    private val kept = KeptPhotos(store, { state.pairedOwnerKey }, { state }, object : KeptPhotos.Screen {
        override fun arrived(card: () -> Drawable?) { events += "arrived ${(card() as PhotoPicture).caption}" }
        override fun once(card: () -> Drawable?) = appears.also { events += "once ${(card() as PhotoPicture).caption}"; drawOnce = card }
        override fun removed(id: String) { events += "removed $id" }
        override fun refused(reason: SlideStore.Result?) { events += "refused $reason" }
        override fun inCall(id: String) = inCall[id]
        override fun show(photo: Drawable, content: Int) = (state.callPhase != CallPhase.IDLE).also { if (it) events += "shown ${(photo as PhotoPicture).caption}" }
        override fun sound() { events += "sound" }
    }, { photo, caption, id, pinned -> PhotoPicture.of(app, photo, caption, id, pinned) }, { it() }, { now }, { ZoneId.of("Asia/Tokyo") })

    private fun picture(color: Int, width: Int = 300, height: Int = 200) =
        BitmapDrawable(app.resources, Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(color); setPixel(3, 3, Color.GREEN) })

    private fun json(vararg args: Pair<String, Any>) = JSONObject(args.toMap())
    private fun photo(number: Int, caption: String = "photo $number") = NewPhoto(picture(0xFF000000.toInt() or number * 7), caption, "https://example.com/$number.jpg")
    private fun show(number: Int, vararg pin: Pair<String, Any>, answer: JSONObject = JSONObject()) =
        kept.shown(photo(number), if (pin.isEmpty()) null else kept.wish(json(*pin)), answer) as PhotoPicture
    private fun run(command: String, vararg args: Pair<String, Any>) = runBlocking { kept.run(command, json(*args)) { address -> photo(address.filter(Char::isDigit).toInt(), "") } }
    private fun touch(card: PhotoPicture) = runBlocking { kept.browse(card.at(40f, 30f)!!) { error("Nothing opens") } }
    private fun hours(count: Long) { now = now.plusSeconds(count * 3_600) }
    private val pins get() = store.pinned("me").map { it.title }
    private val earlier get() = store.earlier("me").map { it.title }

    @After fun close() = store.close()

    @Test fun eachPhotoIsACardOfItsOwn() {
        val photos = (1..3).map { show(it) }
        PhotoCards.together(photos)
        assertEquals(3, photos.map { it.id }.toSet().size)
        touch(photos[1])
        assertEquals(listOf(false, true, false), photos.map { it.pinned })
        assertEquals(listOf("photo 2") to listOf("photo 3", "photo 1"), pins to earlier)
        assertEquals(now.plus(SlideStore.KEPT).toEpochMilli(), store.find("me", photos[1].id!!)!!.until!!.toEpochMilli())
        // On the standby screen, its turn comes after those of the slides.
        val card = kept.cards(setOf(CardKind.PINNED)).single()
        assertTrue(card.order > 1_000_000_000L)
        val standby = card.draw() as PhotoPicture
        assertEquals("photo 2" to true, standby.caption to standby.pinned)
        // A touch changes it everywhere, and it stays where it is.
        events.clear()
        touch(standby)
        assertEquals(listOf(false, false), listOf(photos[1].pinned, standby.pinned))
        assertEquals(emptyList<String>(), events)
        touch(standby)
        assertTrue(standby.pinned && photos[1].pinned)
    }

    @Test fun aPhotoWithoutAPinAppearsOnceOutsideACall() {
        state = state.copy(callPhase = CallPhase.IDLE)
        val answer = kept.shownOutside(photo(1), null)
        assertEquals(true to "now", answer.getBoolean("shown") to answer.getString("appears"))
        assertEquals(listOf("once photo 1"), events)
        assertEquals(emptyList<String>() to listOf("photo 1"), pins to earlier)
        val card = drawOnce() as PhotoPicture
        touch(card)
        assertTrue(card.pinned)
        assertEquals(listOf("photo 1"), pins)
        // With a pin, it takes its turns.
        assertEquals("forever", kept.shownOutside(photo(2), kept.wish(json("until" to "forever"))).getString("pinned_until"))
        assertEquals("arrived photo 2", events.last())
        appears = CardArrival.Appears.NIGHT
        val night = kept.shownOutside(photo(3), null)
        assertEquals("night_mode" to false, night.getString("reason") to night.getBoolean("shown"))
        assertEquals(listOf("photo 3"), earlier)
        kept.delete(card.id!!)
        appears = CardArrival.Appears.NOW
        // A call has started while the photo was loaded.
        state = state.copy(callPhase = CallPhase.LISTENING)
        assertEquals("in_call", kept.shownOutside(photo(4), null).getString("appears"))
        assertEquals("shown photo 4", events.last())
    }

    @Test fun theSamePhotoKeepsItsIdAndItsPin() {
        val first = show(1, "until" to "forever")
        show(2)
        hours(1)
        val again = kept.shown(NewPhoto(picture(0xFF000007.toInt()), "", "workspace/copy.png")) as PhotoPicture
        assertEquals(first.id, again.id)
        assertTrue(again.pinned)
        assertEquals("photo 1", again.caption)
        // It is the last one now.
        assertEquals(first.id, run(KeptPhotos.PIN).getString("id"))
        assertEquals(KeptCards.UNTIL_TAKEN_OFF, run(KeptPhotos.PIN).getString("pinned_until"))
        // Words that come later are kept.
        again.caption = "夕暮れの湖"
        assertEquals(listOf("夕暮れの湖"), pins)
        assertEquals(2, store.pinned("me").size + store.earlier("me").size)
        // Another owner has other photos.
        state = state.copy(pairedOwnerKey = "you")
        assertNotEquals(first.id, show(1).id)
    }

    @Test fun staysAsLongAsMuseSays() {
        fun until(vararg args: Pair<String, Any>) = run(KeptPhotos.PIN, *args).let { it.optString("pinned_until").ifEmpty { it.getString("reason") } }
        show(1)
        assertEquals("2027-01-03T20:00", until())
        assertEquals("2027-01-02T15:00", until("hours" to 3))
        assertEquals("2027-01-10T18:00", until("until" to "2027-01-10T18:00"))
        assertEquals("2027-01-10T18:00", until("until" to "2027-01-10T18:00:00+09:00"))
        assertEquals("2027-01-11T00:00", until("until" to "2027-01-10"))
        assertEquals("forever", until("until" to "forever"))
        for (wrong in listOf(arrayOf("hours" to 0), arrayOf("hours" to 1e9), arrayOf("until" to "2026-12-31"), arrayOf("until" to "soon"), arrayOf<Pair<String, Any>>("hours" to 1, "until" to "forever"), arrayOf<Pair<String, Any>>("id" to "a", "address" to "b"))) assertEquals("invalid_params", until(*wrong))
        // A wrong time changes nothing.
        assertEquals("forever", run(KeptPhotos.LIST).getJSONArray("pins").getJSONObject(0).getString("pinned_until"))
        hours(24 * 400)
        assertEquals(listOf("photo 1"), pins)
    }

    @Test fun startsTheSameTimeAgain() {
        val id = show(1, "hours" to 100).id!!
        hours(90)
        // Without a time, Muse and the settings go back to the one before.
        assertEquals("2027-01-10T10:00", run(KeptPhotos.EXTEND, "id" to id).getString("pinned_until"))
        hours(50)
        assertEquals(SlideStore.Result.PINNED, kept.userPins(id))
        assertEquals(now.plusSeconds(360_000), store.find("me", id)!!.until)
        run(KeptPhotos.EXTEND, "id" to id, "hours" to 5)
        hours(5)
        assertEquals(emptyList<String>(), pins)
        assertEquals("not_pinned", run(KeptPhotos.EXTEND, "id" to id).getString("reason"))
        // A new pin does not remember the old time.
        kept.userPins(id)
        assertEquals(now.plus(SlideStore.KEPT), store.find("me", id)!!.until)
    }

    @Test fun aPhotoWithoutAnEndNeverMakesRoom() {
        show(1, "until" to "forever")
        for (i in 2..SlideStore.PINS) show(i, "hours" to 100 - i)
        val answer = JSONObject()
        val refused = show(30, "hours" to 1, answer = answer)
        assertFalse(refused.pinned || answer.getBoolean("pinned"))
        assertEquals("limit", answer.getJSONObject("pin_problem").getString("reason"))
        touch(refused)
        assertEquals("refused LIMIT", events.last())
        // The one with the least time left goes.
        val made = JSONObject()
        assertTrue(show(31, KeptCards.REPLACE to true, answer = made).pinned)
        assertEquals("photo 20", made.getJSONObject("unpinned").getString("title"))
        for (entry in store.pinned("me")) store.pin("me", entry.id, length = SlideStore.FOREVER)
        val full = run(KeptPhotos.PIN, "address" to "https://example.com/30.jpg", KeptCards.REPLACE to true)
        assertEquals("limit", full.getString("reason"))
        assertTrue("until somebody takes them off" in full.getString("message"))
        assertEquals(SlideStore.PINS, pins.size)
        // The slides have room all the same.
        val slides = SlideStore(app) { now }
        slides.add("me", "a", "A", SlideContent("{}", null, ByteArray(1)))
        assertEquals(SlideStore.Result.PINNED, slides.pin("me", "a"))
        slides.close()
    }

    @Test fun pinsWhatMuseHasPosted() {
        show(1)
        val answer = JSONObject()
        kept.pinPosted(listOf("https://example.com/1.jpg", "https://example.com/2.jpg"), kept.wish(json("hours" to 50)), answer)
        assertTrue(answer.getJSONArray("pins").getJSONObject(0).getBoolean("pinned"))
        assertEquals(1, answer.getInt("pinned_when_they_arrive"))
        assertTrue(show(2).pinned)
        assertFalse(show(3).pinned)
        // Shown once more after it was taken off, it does not get a pin by itself.
        kept.unpin(store.pinned("me").last().id)
        assertFalse(show(2).pinned)
        kept.pinPosted(listOf("https://example.com/9.jpg"), kept.wish(json()), JSONObject())
        hours(1)
        assertFalse(show(9).pinned)
    }

    @Test fun appearsWhereTheUserIs() {
        val first = show(1)
        inCall[first.id!!] = true
        assertEquals("in_call", run(KeptPhotos.PIN).getString("appears"))
        assertEquals(listOf("sound"), events)
        inCall[first.id!!] = false
        run(KeptPhotos.PIN)
        assertEquals(1, events.size)
        inCall.clear()
        run(KeptPhotos.PIN, "id" to first.id!!)
        assertEquals("shown photo 1", events.last())
        assertTrue(run(KeptPhotos.OPEN, "id" to first.id!!).getBoolean("shown"))
        // Outside a call, only one that the user has not seen arrives.
        state = state.copy(callPhase = CallPhase.IDLE)
        events.clear()
        assertEquals("in_turn", run(KeptPhotos.PIN, "address" to "https://example.com/1.jpg").getString("appears"))
        assertEquals(emptyList<String>(), events)
        assertEquals("now", run(KeptPhotos.PIN, "address" to "sandbox:/workspace/5.png", "caption" to "五", "until" to "forever").getString("appears"))
        assertEquals(listOf("arrived 五"), events)
        assertEquals("now", run(KeptPhotos.OPEN, "id" to first.id!!).getString("appears"))
        assertEquals("not_found", run(KeptPhotos.OPEN, "id" to "x").getString("reason"))
    }

    @Test fun keepsFiftyAndTakesOff() {
        val first = show(1, "hours" to 1)
        for (i in 2..60) show(i)
        assertEquals(listOf("photo 1") to 49, pins to earlier.size)
        assertEquals("photo 12", earlier.last())
        assertTrue(run(KeptPhotos.UNPIN, "id" to first.id!!).getBoolean("removed"))
        assertEquals("removed ${first.id}", events.last())
        assertFalse(first.pinned)
        assertEquals("not_pinned", run(KeptPhotos.UNPIN, "id" to first.id!!).getString("reason"))
        kept.delete(first.id!!)
        touch(first)
        assertEquals("refused NOT_FOUND", events.last())
        kept.clear()
        assertEquals(0, kept.all().size)
    }

    @Test fun aPhotoThatCannotBeKeptHasNoPin() {
        val plain = PhotoPicture.of(app, picture(Color.RED), "a")
        assertNull(plain.at(40f, 30f))
        assertNull(show(1).at(400f, 200f))
    }

    @Test fun thePinIsSeenOnEveryPhoto() {
        val cards = listOf(
            "white" to picture(Color.WHITE, 740, 364), "mint" to picture(0xFF9AF4E3.toInt(), 740, 364), "gray" to picture(0xFF505050.toInt(), 740, 364),
            "lake" to app.getDrawable(jp.nuits.echomuse.R.drawable.lake)!!,
        )
        for ((name, photo) in cards) {
            val card = kept.shown(NewPhoto(photo, "夕暮れの湖", name)) as PhotoPicture
            for (pinned in listOf(false, true)) {
                card.pinned = pinned
                val image = Bitmap.createBitmap(740, 364, Bitmap.Config.ARGB_8888).also { card.setBounds(0, 0, 740, 364); card.draw(Canvas(it)) }
                fun bright(x: Int, y: Int) = Color.luminance(image.getPixel(x, y)) + .05f
                fun contrast(a: Float, b: Float) = maxOf(a, b) / minOf(a, b)
                // The pin can be told from its ground, through which more of the photo is seen than through that of the caption.
                val pin = contrast((24..42).maxOf { bright(39, it) }, bright(39, 50))
                assertTrue("$name $pinned $pin", pin > if (pinned) 2f else 1.7f)
                if (name == "white" || name == "mint") assertTrue(bright(39, 50) > bright(738, 345) * 1.4f)
                System.getenv("DEVICE_OUT")?.let { out -> File(out, "photo-$name-$pinned.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) } }
            }
        }
    }
}
