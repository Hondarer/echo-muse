package jp.nuits.echomuse.service

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.Drawable
import jp.nuits.echomuse.ui.KeptPicture
import jp.nuits.echomuse.ui.PinPanel
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "ja")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class KeptSlidesTest {
    private val app = RuntimeEnvironment.getApplication()
    private var now = Instant.now()
    private var store = SlideStore(app, clock = { now })
    private var state = EchoMuseUiState(pairedOwnerKey = "me", cards = CardSettings(enabled = true))
    private val events = mutableListOf<String>()
    private var last: KeptPicture? = null
    private var appears = CardArrival.Appears.NOW
    private var drawOnce: () -> Drawable? = { null }
    private val kept = KeptSlides(store, { state.pairedOwnerKey }, { state }, object : KeptSlides.Screen {
        override fun arrived(card: () -> Drawable?) { events += "arrived ${title(card())}" }
        override fun once(card: () -> Drawable?) = appears.also { events += "once ${title(card())}"; drawOnce = card }
        override suspend fun updated(id: String, touched: Boolean, card: () -> SlidePicture?) {
            last = card() as KeptPicture
            events += "${if (touched) "touched" else "updated"} $id ${title(last)}"
        }
        override fun refused(reason: SlideStore.Result?) { events += "refused $reason" }
        override fun removed(id: String) { events += "removed $id" }
    }, PinPanel(app))

    private fun PagePicture.onGray() = Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888).also {
        android.graphics.Canvas(it).run { drawColor(0xFF212121.toInt()); drawBitmap(bitmap, 0f, 0f, null) }
    }

    private companion object {
        const val REAL = "週末の行き先"
    }

    private fun title(card: Drawable?) = (card as SlidePicture?)?.slide?.getString("title")
    private fun slide(title: String) =
        if (title != REAL) JSONObject("""{"title":"$title","parts":[{"type":"text","text":"words"}]}""")
        else JSONObject("""{"title":"$title","detail":"1 月","parts":[{"type":"list","title":"温泉","items":["車で 2 時間","雨でも平気"]},{"type":"list","title":"山歩き","items":["電車で 90 分","雨なら中止"]}]}""")
    private fun pin(vararg args: Pair<String, Any>) = runBlocking { kept.pin(JSONObject(args.toMap())) { error("No image") } }
    private fun made(title: String): String = runBlocking { Slides.make(app.resources, slide(title)) { error("No image") }.picture!! }.also { kept.keep(it) }.id
    private val turns get() = kept.cards(setOf(CardKind.PINNED)).map { title(it.draw()) }
    private fun run(command: String, id: String = "") = runBlocking { kept.run(command, JSONObject().put("id", id), null, { error("No image") }, { path, _ -> path }) }
    private fun update(id: String, title: String, slide: JSONObject = slide(title)) = runBlocking { kept.update(JSONObject().put("id", id).put("slide", slide)) { error("No image") } }
    private fun hours(count: Long) { now = now.plusSeconds(count * 3_600) }

    @After fun close() = store.close()

    private fun show(title: String, pin: Slides.Pin? = null) = runBlocking { kept.show(slide(title), pin, { null }) { error("No image") } }

    @Test fun aSlideWithoutAPinAppearsOnceOutsideACall() {
        val answer = show("A")
        assertEquals(true to "now", answer.getBoolean("shown") to answer.getString("appears"))
        assertEquals(listOf("once A"), events)
        assertEquals(emptyList<String>() to listOf("A"), turns to earlier)
        // The user pins it, and it has its pin also if it is drawn only then.
        val id = answer.getString("id")
        runBlocking { kept.browse((drawOnce() as KeptPicture).at(40f, 30f)!!) { error("Nothing opens") } }
        assertEquals(listOf("A"), turns)
        assertNotNull((drawOnce() as KeptPicture).entry.until)
        appears = CardArrival.Appears.LATER
        assertEquals("later", run(KeptSlides.OPEN, id).getString("appears"))
        kept.delete(id)
        assertNull(drawOnce())
        assertEquals("invalid_slide", runBlocking { kept.show(JSONObject(), null, { null }) { error("No image") } }.getString("reason"))
    }

    @Test fun aSlideThatCannotAppearIsOnlyKept() {
        for (why in listOf(CardArrival.Appears.NIGHT, CardArrival.Appears.TOO_MANY)) {
            appears = why
            val answer = show(why.value)
            assertFalse(answer.getBoolean("shown"))
            assertEquals(why.value, answer.getString("reason"))
            assertEquals(why.value, earlier.first())
            assertEquals(store.earlier("me").first().id, answer.getString("id"))
        }
    }

    @Test fun showPinsOutsideACallAsWell() {
        assertEquals("now", show("A", Slides.Pin()).getString("appears"))
        assertEquals(listOf("arrived A"), events)
        assertEquals(listOf("A"), turns)
        for (i in 2..SlideStore.PINS) show("pin $i", Slides.Pin())
        // Without room, it is shown all the same.
        val full = show("B", Slides.Pin())
        assertTrue(full.getBoolean("shown") && !full.getBoolean("pinned"))
        assertEquals("limit", full.getJSONObject("pin_problem").getString("reason"))
        assertEquals("once B", events.last())
        assertEquals("A", show("C", Slides.Pin(replaceOldest = true)).getJSONObject("unpinned").getString("title"))
    }

    @Test fun aNewSlideArrivesAndStaysFor32Hours() {
        val answer = pin("slide" to slide("A"))
        assertTrue(answer.getBoolean("pinned") && answer.getBoolean("takes_turns"))
        assertEquals("now", answer.getString("appears"))
        assertEquals(listOf("arrived A"), events)
        hours(31)
        assertEquals(listOf("A"), turns)
        // It is there for the whole time again, and then among the earlier ones.
        assertEquals(SlideStore.Result.PINNED, store.pin("me", answer.getString("id")))
        hours(31)
        assertEquals(listOf("A"), turns)
        hours(1)
        assertEquals(emptyList<String>(), turns)
        assertEquals(listOf("A"), store.earlier("me").map { it.title })
        // It can be pinned again, and the user has seen it before.
        events.clear()
        assertEquals("in_turn", pin("id" to answer.getString("id")).getString("appears"))
        assertEquals(listOf("A"), turns)
        assertEquals(listOf("updated ${answer.getString("id")} A"), events)
    }

    @Test fun slidesAreStillThereAfterARestart() {
        val id = made("A")
        pin("id" to id)
        made("B")
        store.close()
        val again = SlideStore(app, clock = { now })
        assertEquals(listOf("A"), again.pinned("me").map { it.title })
        assertEquals(listOf("B"), again.earlier("me").map { it.title })
        assertEquals("A", JSONObject(again.read("me", id)!!.second.slide).getString("title"))
        assertEquals(emptyList<SlideEntry>(), again.pinned("somebody else"))
        again.close()
    }

    @Test fun withoutAnIdItIsTheLastSlide() {
        assertEquals("not_found", pin().getString("reason"))
        made("A")
        made("B")
        assertEquals("B", pin().getString("title"))
        assertEquals("invalid_params", pin("id" to "x", "slide" to slide("C")).getString("reason"))
        assertEquals("not_found", pin("id" to "x").getString("reason"))
        val wrong = pin("slide" to JSONObject())
        assertEquals("invalid_slide", wrong.getString("reason"))
        assertFalse(wrong.getBoolean("pinned") || wrong.has("shown"))
    }

    @Test fun keepsTwentyPinnedAndThirtyOthers() {
        val first = made("first")
        pin("id" to first)
        for (i in 2..SlideStore.PINS) pin("slide" to slide("pin $i"))
        for (i in 1..35) made("other $i")
        assertEquals(SlideStore.PINS, store.pinned("me").size)
        assertEquals((35 downTo 6).map { "other $it" }, store.earlier("me").map { it.title })
        val full = pin("slide" to slide("one more"))
        assertEquals("limit", full.getString("reason"))
        assertEquals(SlideStore.PINS, full.getJSONArray("pins").length())
        // A pinned one needs no room for a new content.
        assertTrue(update(first, "newer").getBoolean("pinned"))
        assertEquals(listOf("newer", "pin 2"), store.pinned("me").take(2).map { it.title })
    }

    private val pins get() = store.pinned("me").map { it.title }
    private val earlier get() = store.earlier("me").map { it.title }

    @Test fun aSlideThatWasPinnedForLongIsNotDeletedByTheNextOne() {
        pin("id" to made("old"))
        hours(31)
        for (i in 1..49) made("other $i")
        hours(1)
        // It is the oldest, but it has just become an earlier slide.
        made("new")
        assertEquals(listOf("new", "old", "other 49"), earlier.take(3))
        assertEquals("other 2", earlier.last())
        assertEquals(SlideStore.MAX, earlier.size)
        // It is deleted after 30 or more others.
        for (i in 1..48) made("later $i")
        assertTrue("old" in earlier)
        made("last")
        assertFalse("old" in earlier)
    }

    @Test fun whatEndedWhileTheAppWasOffKeepsItsOrder() {
        val ids = listOf("a", "b", "c").map { title -> pin("slide" to slide(title)).getString("id").also { hours(1) } }
        store.pin("me", ids[0])
        store.close()
        // "b" ended before "c", and "a" last.
        hours(100)
        val again = SlideStore(app, clock = { now })
        assertEquals(listOf("a", "c", "b"), again.earlier("me").map { it.title })
        assertEquals(0, again.pinned("me").size)
        again.close()
    }

    @Test fun aWrongClockLosesNoSlide() {
        val right = now
        pin("id" to made("A"))
        // After a start without the network, the clock can be behind.
        now = Instant.EPOCH
        assertEquals(listOf("A"), pins)
        made("B")
        now = right.plusSeconds(60)
        assertEquals(listOf("A") to listOf("B"), pins to earlier)
        // If it is ahead, the pin ends too early, but the slide is there and the last to go.
        now = right.plusSeconds(400L * 24 * 3_600)
        assertEquals(listOf("A", "B"), earlier)
        now = right
        assertTrue(pin("id" to store.earlier("me").first().id).getBoolean("pinned"))
        assertEquals(listOf("A"), pins)
    }

    @Test fun theTimeEndsExactly() {
        val id = pin("slide" to slide("A")).getString("id")
        now = now.plus(SlideStore.KEPT).minusMillis(1)
        assertTrue(run(KeptSlides.EXTEND, id).getBoolean("pinned"))
        now = now.plus(SlideStore.KEPT)
        val late = run(KeptSlides.EXTEND, id)
        assertEquals("not_pinned", late.getString("reason"))
        assertEquals(emptyList<String>(), pins)
        assertEquals("not_found", run(KeptSlides.EXTEND, "x").getString("reason"))
    }

    @Test fun doingItTwiceIsTheSameAsOnce() {
        val a = pin("slide" to slide("A")).getString("id")
        // The answer got lost, and Muse sends it again.
        assertEquals(a, pin("slide" to slide("A")).getString("id"))
        assertEquals(listOf("arrived A"), events)
        assertTrue(run(KeptSlides.UNPIN, a).getBoolean("removed"))
        val b = pin("slide" to slide("B")).getString("id")
        for (i in 1..2) assertTrue(update(b, "B").getBoolean("pinned"))
        assertEquals(listOf("B") to listOf("A"), pins to earlier)
        assertTrue(run(KeptSlides.UNPIN, b).getBoolean("removed"))
        assertEquals("not_pinned", run(KeptSlides.UNPIN, b).getString("reason"))
        assertEquals("not_found", run(KeptSlides.UNPIN, "x").getString("reason"))
        assertEquals("not_found", run(KeptSlides.UNPIN).getString("reason"))
        assertEquals(listOf("B", "A"), earlier)
    }

    @Test fun twentyPinnedOnesLeaveNoRoomButCanBeRenewed() {
        val ids = (1..SlideStore.PINS).map { pin("slide" to slide("$it")).getString("id") }
        val other = made("other")
        assertEquals("limit", pin("id" to other).getString("reason"))
        hours(20)
        // One that is pinned needs no room, and it keeps its turn.
        assertTrue(pin("id" to ids[4]).getBoolean("pinned"))
        assertEquals((1..SlideStore.PINS).map { "$it" }, pins)
        assertTrue(run(KeptSlides.UNPIN, ids[0]).getBoolean("removed"))
        assertTrue(pin("id" to other).getBoolean("pinned"))
        assertEquals("other", pins.last())
        hours(12)
        // All but these two are over at once, and none is deleted.
        assertEquals(listOf("5", "other"), pins)
        assertEquals(19, earlier.size)
        assertTrue(pin("id" to ids[1]).getBoolean("pinned"))
    }

    @Test fun aSlideThatIsReadIsWholeAlsoIfItIsDeletedMeanwhile() {
        val id = made("A")
        val answer = runBlocking {
            kept.run(KeptSlides.IMAGE, JSONObject().put("id", id), null, { error("No image") }, { path, png ->
                for (i in 1..SlideStore.MAX) made("$i")
                assertEquals(MusePictures.WIDTH, BitmapFactory.decodeByteArray(png, 0, png.size).width)
                path
            })
        }
        assertTrue(answer.getBoolean("saved") && answer.getString("path").endsWith("-$id.png"))
        for (command in listOf(KeptSlides.READ, KeptSlides.IMAGE, KeptSlides.PIN)) assertEquals(command, "not_found", run(command, id).getString("reason"))
        assertEquals("now", run(KeptSlides.OPEN).getString("appears"))
    }

    @Test fun opensAKeptSlideInACall() {
        val id = pin("slide" to slide("A")).getString("id")
        val shown = mutableListOf<Drawable>()
        val slides = Slides(app.resources) { shown.add(it) }
        val answer = runBlocking { kept.run(KeptSlides.OPEN, JSONObject().put("id", id), slides, { error("No image") }, { path, _ -> path }) }
        assertTrue(answer.getBoolean("shown"))
        assertEquals("A", answer.getJSONObject("slide").getString("title"))
        // It is the slide that "the last slide" means now, and a touch on its button takes the pin off.
        assertEquals(shown.single(), slides.last)
        assertEquals(KeptCards.button(KeptSlides.VIEW, id, pin = false), slides.last!!.at(40f, 30f))
        // It looks as on the standby screen, until the pin is taken off.
        val (entry, content) = store.read("me", id)!!
        assertTrue(slides.last!!.bitmap.sameAs(PinPanel(app).card(entry, content).bitmap))
        runBlocking { kept.run(KeptSlides.UNPIN, JSONObject().put("id", id), slides, { error("No image") }, { path, _ -> path }) }
        assertEquals(KeptCards.button(KeptSlides.VIEW, id, pin = true), slides.last!!.at(40f, 30f))
    }

    @Test fun theOneThatEndsFirstMakesRoomOnlyIfAsked() {
        val ids = (1..SlideStore.PINS).map { pin("slide" to slide("$it")).getString("id") }
        hours(1)
        // The first two have a new time, so the third ends first.
        update(ids[0], "1")
        run(KeptSlides.EXTEND, ids[1])
        val other = made("other")
        events.clear()
        assertEquals("limit", pin("id" to other).getString("reason"))
        assertEquals("limit", pin("slide" to slide("x"), KeptCards.REPLACE to false).getString("reason"))
        assertEquals(SlideStore.PINS, pins.size)
        val answer = pin("id" to other, KeptCards.REPLACE to true)
        assertTrue(answer.getBoolean("pinned"))
        assertEquals(ids[2], answer.getJSONObject("unpinned").getString("id"))
        assertEquals("3", answer.getJSONObject("unpinned").getString("title"))
        assertEquals(listOf("updated $other other", "removed ${ids[2]}"), events)
        assertEquals(SlideStore.PINS, pins.size)
        assertEquals("3", earlier.first())
        // What is pinned already, or cannot be pinned, takes nothing off.
        assertFalse(pin("id" to other, KeptCards.REPLACE to true).has("unpinned"))
        assertEquals("not_found", pin("id" to "x", KeptCards.REPLACE to true).getString("reason"))
        assertEquals("invalid_slide", pin("slide" to JSONObject(), KeptCards.REPLACE to true).getString("reason"))
        assertEquals("3", earlier.first())
        assertEquals(ids[3], pin("slide" to slide("new"), KeptCards.REPLACE to true).getJSONObject("unpinned").getString("id"))
        // The same for one that a call shows.
        val call = Call(app.resources, kept, here = true)
        val shown = runBlocking { call.slides.show(slide("shown"), pinned = Slides.Pin(replaceOldest = true)) { error("No image") } }
        assertTrue(shown.getBoolean("pinned"))
        assertEquals(ids[4], shown.getJSONObject("unpinned").getString("id"))
        assertEquals(SlideStore.PINS, pins.size)
    }

    @Test fun aSlideIsDrawnAgainAsOfTheTimeItWasMade() {
        val red = Bitmap.createBitmap(300, 300, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFFCC0000.toInt()) }
        val reset = java.time.OffsetDateTime.now().plusHours(2)
        val data = JSONObject("""{"title":"T","parts":[{"type":"usage","items":[{"name":"5 時間枠","used":40,"period":"5h","resets":"$reset"}]},{"type":"image","path":"a.png"}]}""")
        val answer = runBlocking { kept.pin(JSONObject().put("slide", data)) { android.graphics.drawable.BitmapDrawable(app.resources, red) } }
        val id = answer.getString("id")
        store.unpin("me", id)
        // Long after the reset, and without the image on the VM. Pinning it later does not change it.
        hours(30)
        store.pin("me", id)
        val (entry, content) = store.read("me", id)!!
        val blank = SlideContent(content.slide, content.usage, KeptCards.png(Bitmap.createBitmap(740, 364, Bitmap.Config.ARGB_8888)), content.drawnAt, content.images)
        fun whole(content: SlideContent) = BitmapFactory.decodeByteArray(PinPanel(app).whole(entry, content), 0, PinPanel(app).whole(entry, content).size)
        fun drawn(content: SlideContent) = PinPanel(app).card(entry, content).bitmap
        assertTrue(whole(blank).sameAs(whole(content)))
        // Without what it needs, the kept picture takes its place.
        assertTrue(drawn(SlideContent(content.slide, content.usage, content.png, content.drawnAt)).sameAs(drawn(content)))
        // A new content has images of its own, and a deleted slide none.
        update(id, "U")
        assertEquals(emptySet<String>(), store.read("me", id)!!.second.images.keys)
    }

    @Test fun keepsTheSlidesOfTheFirstVersion() {
        val png = made("A").let { store.read("me", it)!!.second.png }
        store.clear()
        store.close()
        app.deleteDatabase(SlideStore.FILE)
        app.openOrCreateDatabase(SlideStore.FILE, 0, null).use { db ->
            db.execSQL("CREATE TABLE slides (number INTEGER PRIMARY KEY AUTOINCREMENT, id TEXT NOT NULL UNIQUE, owner TEXT NOT NULL, title TEXT NOT NULL, slide TEXT NOT NULL, usage TEXT, picture BLOB NOT NULL, made_at INTEGER NOT NULL, until INTEGER, position INTEGER NOT NULL)")
            for ((i, until) in listOf(now.plusSeconds(3_600).toEpochMilli(), null).withIndex()) {
                db.execSQL("INSERT INTO slides (id, owner, title, slide, picture, made_at, until, position) VALUES (?, 'me', ?, ?, ?, ?, ?, ?)", arrayOf("old$i", "A", slide("A").toString(), png, now.toEpochMilli(), until, i + 1))
            }
            db.version = 1
        }
        assertEquals(listOf("old0"), store.pinned("me").map { it.id })
        assertEquals(listOf("old1"), store.earlier("me").map { it.id })
        val (entry, content) = store.read("me", "old1")!!
        assertEquals("A", title(PinPanel(app).card(entry, content)))
        assertEquals(listOf("A"), turns)
        assertTrue(pin("slide" to slide("B")).getBoolean("pinned"))
        assertTrue(store.delete("me", "old1"))
    }

    @Test fun theButtonIsInTheLineWithTheTitle() {
        val id = made(REAL)
        val panel = PinPanel(app)
        fun part(picture: Bitmap, x: Int, y: Int, w: Int, h: Int) = Bitmap.createBitmap(picture, x, y, w, h)
        fun drawn() = store.read("me", id)!!.let { (entry, content) -> panel.card(entry, content).bitmap to KeptSlides.bitmap(content) }
        val (free, kept) = drawn()
        pin("id" to id)
        val (pinned) = drawn()
        // The pin shows its state, and nothing else moves.
        assertFalse(part(pinned, 0, 0, 60, 62).sameAs(part(free, 0, 0, 60, 62)))
        assertTrue(part(pinned, 60, 0, 680, 364).sameAs(part(free, 60, 0, 680, 364)))
        assertTrue(part(free, 0, 62, 740, 302).sameAs(part(kept, 0, 62, 740, 302)))
    }

    @Test fun aLongTitleEndsBeforeTheTime() {
        val title = "今週のエネルギー利用量のまとめと見通し"
        val long = runBlocking { Slides.make(app.resources, slide(REAL).put("title", title).put("detail", "家族 4 人")) { error("No image") }.picture!! }
        kept.keep(long)
        pin("id" to long.id)
        val (entry, content) = store.read("me", long.id)!!
        for (card in listOf(KeptSlides.bitmap(content), PinPanel(app).card(entry, content).bitmap)) {
            // Right before the time, which is about 96 wide, nothing is drawn.
            val columns = (600 until 625).filter { x -> (10 until 60).all { y -> card.getPixel(x, y) ushr 24 == 0 } }
            assertTrue("free: $columns", columns.size >= 12)
            assertTrue((625 until 720).any { x -> (10 until 60).any { y -> card.getPixel(x, y) ushr 24 != 0 } })
        }
        System.getenv("DEVICE_OUT")?.let { out -> File(out, "slide-long.png").outputStream().use { PinPanel(app).card(entry, content).bitmap.let { b -> Bitmap.createBitmap(b.width, b.height, Bitmap.Config.ARGB_8888).also { c -> android.graphics.Canvas(c).run { drawColor(0xFF212121.toInt()); drawBitmap(b, 0f, 0f, null) } } }.compress(Bitmap.CompressFormat.PNG, 100, it) } }
    }

    private class Call(resources: android.content.res.Resources, kept: KeptSlides, private val here: Boolean) {
        val shown = mutableListOf<SlidePicture>()
        val redrawn = mutableListOf<Pair<SlidePicture, Boolean>>()
        val slides = Slides(resources, kept::keepShown, kept::pinShown, { picture, sound ->
            (here && shown.any { it.id == picture.id }).also { if (it) redrawn += picture to sound }
        }) { shown.add(it as SlidePicture) }
    }

    private fun Call.pin(vararg args: Pair<String, Any>) = runBlocking { kept.pin(JSONObject(args.toMap()), slides) { error("No image") } }

    @Test fun aSlideThatIsPinnedInACallAppearsThere() {
        state = state.copy(callPhase = CallPhase.SPEAKING)
        val call = Call(app.resources, kept, here = false)
        val old = made("old")
        for (answer in listOf(call.pin("slide" to slide("new")), call.pin("id" to old))) {
            assertTrue(answer.getBoolean("pinned"))
            assertEquals("in_call", answer.getString("appears"))
        }
        assertEquals(listOf("new", "old"), call.shown.map(::title))
        assertTrue(call.shown.all { (it as KeptPicture).entry.until != null })
        // Nothing arrives after the call.
        assertEquals(emptyList<String>(), events)
    }

    @Test fun aSlideOnTheScreenOnlyGetsItsPin() {
        val call = Call(app.resources, kept, here = true)
        val answer = runBlocking { call.slides.show(slide("A")) { error("No image") } }
        assertFalse(answer.has("pinned"))
        assertEquals("in_call", call.pin().getString("appears"))
        assertEquals(1, call.shown.size)
        assertTrue(call.redrawn.single().second)
        assertEquals(call.redrawn.single().first, call.slides.last)
    }

    @Test fun showCanPinAtOnce() = runBlocking {
        val call = Call(app.resources, kept, here = true)
        val answer = call.slides.show(slide("A"), pinned = Slides.Pin()) { error("No image") }
        assertTrue(answer.getBoolean("shown") && answer.getBoolean("pinned"))
        // It has its pin from the start, and there is one sound.
        assertTrue((call.shown.single() as KeptPicture).entry.until != null)
        assertEquals(emptyList<Any>(), call.redrawn)
        assertEquals(listOf("A"), turns)
        repeat(SlideStore.PINS - 1) { pin("slide" to slide("p$it")) }
        val full = call.slides.show(slide("B"), pinned = Slides.Pin()) { error("No image") }
        assertTrue(full.getBoolean("shown"))
        assertFalse(full.getBoolean("pinned"))
        assertFalse(full.has("reason"))
        assertEquals("limit", full.getJSONObject("pin_problem").getString("reason"))
        assertNull((call.shown.last() as KeptPicture).entry.until)
    }

    @Test fun aNewContentKeepsTheIdAndThePin() {
        val a = pin("slide" to slide("A")).getString("id")
        val b = pin("slide" to slide("B")).getString("id")
        hours(24)
        events.clear()
        val answer = update(a, "A2")
        assertTrue(answer.getBoolean("updated") && answer.getBoolean("pinned") && answer.getBoolean("takes_turns"))
        assertEquals(a, answer.getString("id"))
        assertTrue(answer.has("pinned_until"))
        assertEquals(listOf("updated $a A2"), events)
        assertEquals(listOf("A2", "B") to emptyList<String>(), pins to earlier)
        val entry = store.find("me", a)!!
        assertEquals(now.toEpochMilli(), entry.madeAt.toEpochMilli())
        // Updated once a day, it never goes.
        for (day in 3..5) {
            hours(24)
            assertTrue(update(a, "A$day").getBoolean("pinned"))
        }
        assertEquals(listOf("A5") to listOf("B"), pins to earlier)
        // Its time is over, and a new content does not pin it again.
        hours(32)
        val late = update(a, "A6")
        assertTrue(late.getBoolean("updated"))
        assertFalse(late.getBoolean("pinned") || late.has("pinned_until") || late.has("takes_turns"))
        assertEquals("A6", run(KeptSlides.READ, a).getJSONObject("slide").getString("title"))
        assertEquals(listOf("A6", "B"), earlier)
        assertEquals("not_found", update("x", "X").getString("reason"))
        assertEquals("not_found", update("", "X").getString("reason"))
        // An earlier one is the last to go after that.
        update(b, "B2")
        assertEquals(listOf("B2", "A6"), earlier)
    }

    @Test fun theOldContentStaysIfTheNewOneCannotBeDrawn() {
        val id = pin("slide" to slide("A")).getString("id")
        val before = store.find("me", id)
        events.clear()
        hours(1)
        val answer = update(id, "", JSONObject("""{"title":"B"}"""))
        assertEquals("invalid_slide", answer.getString("reason"))
        assertFalse(answer.getBoolean("updated"))
        assertTrue(answer.getBoolean("pinned"))
        assertEquals(before, store.find("me", id))
        assertEquals(emptyList<String>(), events)
        // The user deletes it while the new one is drawn.
        val image = JSONObject("""{"title":"C","parts":[{"type":"image","path":"/workspace/a.png"}]}""")
        val gone = runBlocking {
            kept.update(JSONObject().put("id", id).put("slide", image)) {
                kept.delete(id)
                android.graphics.drawable.BitmapDrawable(app.resources, Bitmap.createBitmap(20, 10, Bitmap.Config.ARGB_8888))
            }
        }
        assertEquals("not_found", gone.getString("reason"))
        assertEquals(emptyList<SlideEntry>(), kept.all())
    }

    @Test fun theUserCanDeleteAnySlide() {
        val pinned = pin("slide" to slide("A")).getString("id")
        val earlier = made("B")
        // One that waits to appear, or is on its way to Muse, was read before.
        val card = kept.cards(setOf(CardKind.PINNED)).single()
        val onScreen = card.draw()
        val answer = runBlocking {
            kept.run(KeptSlides.IMAGE, JSONObject().put("id", pinned), null, { error("No image") }, { path, png ->
                events.clear()
                assertTrue(kept.delete(pinned))
                assertTrue(png.isNotEmpty())
                path
            })
        }
        assertTrue(answer.getBoolean("saved"))
        assertEquals("A", title(onScreen))
        assertEquals(listOf("removed $pinned"), events)
        assertEquals(emptyList<String>(), turns)
        for (command in listOf(KeptSlides.READ, KeptSlides.PIN, KeptSlides.EXTEND, KeptSlides.UNPIN, KeptSlides.IMAGE)) assertEquals(command, "not_found", run(command, pinned).getString("reason"))
        assertEquals("not_found", update(pinned, "C").getString("reason"))
        assertFalse(kept.delete(pinned))
        assertEquals(SlideStore.Result.NOT_FOUND, kept.userPins(pinned))
        assertTrue(kept.delete(earlier))
        assertEquals(emptyList<SlideEntry>(), kept.all())
        // The same slide can come again at once.
        assertFalse(pinned == pin("slide" to slide("A")).getString("id"))
    }

    @Test fun deletingMakesRoomAndKeepsTheOrder() {
        val ids = (1..SlideStore.PINS).map { pin("slide" to slide("$it")).getString("id") }
        for (i in 1..30) made("other $i")
        assertEquals(SlideStore.Result.LIMIT, kept.userPins(store.earlier("me").last().id))
        kept.delete(ids[1])
        assertEquals(SlideStore.Result.PINNED, kept.userPins(store.earlier("me").last().id))
        assertEquals(listOf("1", "3", "4"), pins.take(3))
        assertEquals("other 1", pins.last())
        // There is room for one more now, so nothing is deleted.
        made("new")
        assertEquals("other 2", earlier.last())
        made("newer")
        assertEquals("other 3", earlier.last())
        // Only what changes something counts on.
        val before = kept.changes.value
        kept.all()
        assertEquals(before, kept.changes.value)
        hours(32)
        kept.all()
        assertTrue(before < kept.changes.value)
    }

    @Test fun tellsWhenItAppears() {
        state = state.copy(nightDimEnabled = true)
        assertEquals("after_night_mode", pin("slide" to slide("A")).getString("appears"))
        state = state.copy(nightDimEnabled = false, callPhase = CallPhase.LISTENING)
        assertEquals("after_call", pin("slide" to slide("B")).getString("appears"))
        state = state.copy(callPhase = CallPhase.IDLE, cards = CardSettings(enabled = false))
        val off = pin("slide" to slide("C"))
        assertFalse(off.getBoolean("takes_turns"))
        assertTrue("turned off" in off.getString("note"))
    }

    /** The user touches the button of [card]. */
    private fun touch(card: PagePicture) = runBlocking { kept.browse(card.at(40f, 30f)!!) { error("Nothing opens") } }

    @Test fun aTouchPinsAndTakesOff() {
        val id = pin("slide" to slide(REAL)).getString("id")
        val card = kept.cards(setOf(CardKind.PINNED)).single().draw() as KeptPicture
        assertNull(card.at(700f, 345f))
        // No finger can move it away, and no other card is above it.
        assertEquals(null to 0, card.up to card.depth)
        events.clear()
        // The second touch comes before the card has changed.
        repeat(2) { touch(card) }
        assertEquals(List(2) { "touched $id $REAL" }, events)
        assertEquals(emptyList<String>() to listOf(REAL), pins to earlier)
        val off = last!!
        assertNull(off.entry.until)
        hours(5)
        // The same in a call, and then it is there for the whole time.
        state = state.copy(callPhase = CallPhase.LISTENING)
        touch(off)
        assertEquals(now.plus(SlideStore.KEPT).toEpochMilli(), last!!.entry.until!!.toEpochMilli())
        // Its time ends while the user looks at it. They want it off, so it stays off.
        hours(32)
        touch(last!!)
        assertEquals(emptyList<String>(), pins)
        System.getenv("DEVICE_OUT")?.let { out ->
            for ((name, picture) in listOf("pinned" to card, "not-pinned" to off)) File(out, "$name.png").outputStream().use { picture.onGray().compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    @Test fun aTouchThatCannotPinTellsWhy() {
        val shown = Call(app.resources, kept, here = true).let { call ->
            runBlocking { call.slides.show(slide("A")) { error("No image") } }
            call.shown.single()
        }
        repeat(SlideStore.PINS) { pin("slide" to slide("p$it")) }
        events.clear()
        touch(shown)
        assertEquals(SlideStore.PINS to false, pins.size to ("A" in pins))
        kept.delete(shown.id)
        touch(shown)
        assertEquals(listOf("refused LIMIT", "removed ${shown.id}", "refused NOT_FOUND"), events)
    }

    @Test fun thePictureForThePhoneHasABackground() {
        val id = made("A")
        val png = store.read("me", id)!!.let { (entry, content) -> PinPanel(app).whole(entry, content) }
        val picture = BitmapFactory.decodeByteArray(png, 0, png.size)
        assertEquals(MusePictures.WIDTH to MusePictures.HEIGHT, picture.width to picture.height)
        assertEquals(0xFF212121.toInt(), picture.getPixel(0, 0))
    }

    @Test fun nothingIsLeftOfAnotherOwner() {
        assertNotNull(pin("slide" to slide("A")).getString("id"))
        kept.clear()
        assertEquals(0, store.pinned("me").size + store.earlier("me").size)
    }
}
