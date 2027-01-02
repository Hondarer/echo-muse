package jp.nuits.echomuse.service

import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import jp.nuits.muse.protocol.CallSilenceTimer
import kotlinx.coroutines.delay
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SlidesTest {
    private val resources = RuntimeEnvironment.getApplication().resources
    private val slides = Slides(resources) { true }
    private fun slide(title: String) = JSONObject("""{"title":"$title","parts":[{"type":"text","text":"words"}]}""")
    private fun image(path: String) = """{"type":"image","path":"$path"}"""
    private fun images(vararg paths: String) = JSONObject("""{"title":"A","parts":[${paths.joinToString { image(it) }}]}""")

    @Test fun refusesWithoutACallOrWithBadDataBeforeLoading() = runBlocking {
        val outside = Slides.answer({ null }, images("a")) { error("No load") }
        assertFalse(outside.getBoolean("shown"))
        assertEquals("no_call", outside.getString("reason"))
        for ((data, at) in listOf(
            null to "slide", JSONObject() to "title", slide("a").put("title", 3) to "title",
            slide("a").put("left_percent", 71) to "left_percent", images("a", "b", "c") to "parts",
            images("a").put("detail", "語".repeat(5500)) to "slide", images("../a") to "parts[0].path",
        )) {
            val answer = slides.show(data) { throw AssertionError("Unexpected load") }
            assertFalse(answer.getBoolean("shown"))
            assertEquals("invalid_slide", answer.getString("reason"))
            assertEquals(at, answer.getString("at"))
            assertTrue(answer.getString("message").isNotBlank())
        }
        assertNull(slides.last)
    }

    @Test fun countsUtf8BytesAtTheBoundaryAndLeavesStandbyFactsIntact() = runBlocking {
        val data = slide("見本").put("padding", "")
        val spare = 16384 - data.toString().toByteArray().size
        data.put("padding", "x".repeat(spare))
        assertTrue(slides.show(data) { error("Unused") }.getBoolean("shown"))
        val picture = slides.last!!
        val larger = JSONObject(data.toString()).put("padding", "x".repeat(spare + 1))
        assertEquals("invalid_slide", slides.show(larger) { error("Unused") }.getString("reason"))
        assertSame(picture, slides.last)
        val state = MutableStateFlow(EchoMuseUiState(hasSdkToken = true, isPaired = true, standbyInFront = true))
        val deck = StandbyDeck(state, { emptyList() }, { 0L })
        assertTrue(deck.arrive(picture))
        assertSame(picture, CallCard.of(state.value)?.picture)
    }

    @Test fun tellsMuseThePercentagesOfUsage() = runBlocking {
        val data = JSONObject("""{"title":"A","parts":[{"type":"usage","items":[{"name":"b","left":70,"period":"week"}]}]}""")
        val answer = slides.show(data) { error("Unused") }
        assertTrue(answer.getBoolean("shown"))
        for (usage in listOf(answer, slides.last!!.facts(true))) {
            assertEquals("""[{"name":"b","used_percent":30,"target_percent":null}]""", usage.getJSONArray("usage").toString())
        }
        assertTrue("b" in answer.getString("hint"))
        val reset = java.time.LocalDateTime.now().plusDays(3).toString()
        data.getJSONArray("parts").getJSONObject(0).getJSONArray("items").getJSONObject(0).put("resets", reset)
        assertFalse(slides.show(data) { error("Unused") }.has("hint"))
        val plain = slides.show(slide("a")) { error("Unused") }
        assertFalse(plain.has("usage") || plain.has("hint"))
    }

    @Test fun leavesOutCreditsWithNothingLeft() = runBlocking {
        fun part(vararg used: Int) = """{"type":"usage","items":[${used.joinToString { """{"name":"n$it","used":$it,"period":"once"}""" }}]}"""
        fun data(vararg parts: String) = JSONObject("""{"title":"A","parts":[${parts.joinToString()}]}""")
        val some = slides.show(data(part(100, 40), part(100))) { error("Unused") }
        assertTrue(some.getBoolean("shown"))
        assertEquals("""["n100","n100"]""", some.getJSONArray("used_up").toString())
        assertEquals(1, some.getJSONArray("usage").length())
        val shown = slides.last!!
        val parts = shown.facts(true).getJSONObject("slide").getJSONArray("parts")
        assertEquals(1, parts.length())
        assertEquals("n40", parts.getJSONObject(0).getJSONArray("items").getJSONObject(0).getString("name"))
        val none = slides.show(data(part(100))) { error("Unused") }
        assertFalse(none.getBoolean("shown"))
        assertEquals("used_up", none.getString("reason"))
        assertSame(shown, slides.last)
    }

    @Test fun doesNotShowAnImageInTheNextCall() = runBlocking {
        var shown = false
        val first = Slides(resources) { shown = true; true }
        var current = first
        val answer = Slides.answer({ current }, images("a")) {
            current = slides
            BitmapDrawable(resources, Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888))
        }
        assertEquals("no_call", answer.getString("reason"))
        assertFalse(shown)
        assertNull(first.last)
        assertNull(slides.last)
    }

    @Test fun checksBothVmImagesAndReportsTheFailedPath() = runBlocking {
        val paths = mutableListOf<String>()
        val bitmap = BitmapDrawable(resources, Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888))
        val data = images("a b.png", "/b.jpg")
        val fail = slides.show(data) {
            paths += it
            if (paths.size == 2) error("secret")
            bitmap
        }
        assertEquals(listOf("/fs/raw/a%20b.png", "/fs/raw/b.jpg"), paths)
        assertEquals("parts[1].path", fail.getString("at"))
        assertFalse(fail.toString().contains("secret"))
        assertNull(slides.last)
        assertTrue(slides.show(data) { bitmap }.getBoolean("shown"))
    }

    @Test fun limitsOnlySlidesWaitingTogetherAndKeepsFiveInThisCall() = runBlocking {
        var turn = 0
        val pictures = ChatPictures(
            threadId = null, load = { error("Unused") }, isNew = { true }, turn = { ChatPictures.Turn(turn, true) },
            commandLoading = { false }, phase = { CallPhase.THINKING }, show = { true }, isShown = { false },
            swap = { _, _ -> true }, progress = { ReplyProgress() },
        )
        val call = Slides(resources) { pictures.command(ChatPictures.Loaded(it, System.identityHashCode(it))) }
        suspend fun send(i: Int) = call.show(slide("$i")) { error("Unused") }
        for (i in 1..5) assertTrue(send(i).getBoolean("shown"))
        val sixth = send(6)
        assertFalse(sixth.getBoolean("shown"))
        assertEquals("too_many", sixth.getString("reason"))
        turn++
        assertTrue(send(7).getBoolean("shown"))
        assertEquals(listOf("2", "3", "4", "5", "7"), call.recent.map { it.facts(false).getJSONObject("slide").getString("title") })
        assertNull(Slides(resources) { true }.last)
    }

    @Test fun explainsEitherCardAndDefaultsToTheLastSlide() = runBlocking {
        slides.show(slide("old")) { error("Unused") }
        val before = CallCard.of(EchoMuseUiState(standbyCard = slides.last))!!
        assertSame(before, CallCard.select("", before, null))
        assertNull(CallCard.select("last_slide", before, null))
        val data = slide("now")
        slides.show(data) { error("Unused") }
        val last = slides.last!!
        assertNull(last.up)
        assertNull(last.at(10f, 10f))
        assertSame(before, CallCard.select("before_call", before, last))
        for (which in listOf("", "last_slide")) {
            val selected = CallCard.select(which, before, last)
            val result = CallCard.answer(selected, true, { null }) { it === last }
            assertTrue(result.getBoolean("shown"))
            val facts = result.getJSONObject("card")
            assertEquals("slide", facts.getString("type"))
            assertEquals(data.toString(), facts.getJSONObject("slide").toString())
        }
    }

    private class Photo(bitmap: Bitmap) : BitmapDrawable(null as android.content.res.Resources?, bitmap), PhotoCard {
        override var caption = ""
        override var album: List<PhotoCard> = listOf(this)
        override var touched = false
    }

    /** A call in which Muse speaks until [endMs], with the titles of the slides and when they appeared. */
    private inner class Talk(private val endMs: Long = Long.MAX_VALUE) {
        @Volatile var now = 0L
        @Volatile var turn = 1
        @Volatile var current: Drawable? = null
        val shown = mutableListOf<Pair<String, Long>>()
        private fun place(next: Drawable): Boolean {
            current = next
            return shown.add(((next as? SlidePicture)?.facts(false)?.getJSONObject("slide")?.getString("title") ?: "photo") to now / 1_000)
        }
        val pictures = ChatPictures(
            threadId = null, load = { ChatPictures.Loaded(Photo(Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)), it.address.hashCode()) }, isNew = { true },
            turn = { ChatPictures.Turn(turn, true) }, commandLoading = { false }, phase = { if (now < endMs) CallPhase.SPEAKING else CallPhase.LISTENING },
            show = { place(it) }, isShown = { it === current }, swap = { old, next -> old === current && place(next) },
            progress = { ReplyProgress(1, speaking = now < endMs, spokenMs = minOf(now, endMs), leftMs = 0) }, clock = { now },
        )
        val slides = Slides(resources) { pictures.command(ChatPictures.Loaded(it, System.identityHashCode(it))) }
        suspend fun send(title: String) = assertTrue(slides.show(slide(title)) { error("Unused") }.getBoolean("shown"))
        fun post(vararg names: String) = pictures.feed(
            JSONObject("""{"type":"event","event":"delta.presentation","payload":{"message_id":"m1","kind":"image","data":{"images":[${names.joinToString { """{"path":"sandbox://$it.png"}""" }}]}}}"""),
        )
        private val silence = CallSilenceTimer(CallSilence.CONFIG, { pictures.unseen }) {}
        /** Muse has said [words]. Returns the second at which silence ends the call. */
        suspend fun end(words: String): Long {
            silence.reply(words)
            while (!silence.expired(now < endMs, now)) until((now / 1_000).toInt() + 1)
            return now / 1_000
        }
        suspend fun until(second: Int) {
            while (now < second * 1_000L) {
                now += 1_000
                delay(250)
            }
        }
    }

    @Test fun aPinChangesOnASlideThatTheUserWentBackTo() = runBlocking {
        val talk = Talk()
        fun drawn(old: SlidePicture) = SlidePicture(resources, old.bitmap, JSONObject("""{"title":"${old.slide.getString("title")} pinned"}"""), null, old.id)
        val title = { (talk.current as SlidePicture).slide.getString("title") }
        fun swipe(onward: Boolean) = talk.pictures.beside(talk.current!!, onward)?.let { assertTrue(talk.pictures.goBeside(talk.current!!, it)); title() }
        for (i in listOf("A", "B")) talk.send(i)
        val job = launch { talk.pictures.run() }
        talk.until(20)
        assertEquals("B", title())
        assertEquals("A", swipe(onward = false))
        val a = talk.current as SlidePicture
        assertEquals(true, talk.pictures.redraw(drawn(a)))
        assertEquals("A pinned", title())
        assertEquals("B", swipe(onward = true))
        // Also while another one is there, and it does not come by itself.
        assertNull(talk.pictures.redraw(a))
        assertEquals("B", title())
        assertEquals("A", swipe(onward = false))
        assertNull(swipe(onward = false))
        job.cancel()
    }

    @Test fun aNewDrawingKeepsTheTurnsOfTheSlides() = runBlocking {
        val talk = Talk()
        fun drawn(old: SlidePicture) = SlidePicture(resources, old.bitmap, JSONObject("""{"title":"${old.slide.getString("title")} pinned"}"""), null, old.id)
        val job = launch { talk.pictures.run() }
        talk.send("a")
        talk.send("b")
        val (a, b) = talk.slides.recent
        assertEquals(false, talk.pictures.redraw(drawn(b)))
        talk.until(4)
        assertEquals(true, talk.pictures.redraw(drawn(a)))
        talk.until(20)
        assertEquals(listOf("a", "a pinned", "b pinned"), talk.shown.map { it.first })
        // The first one has had its turn.
        assertNull(talk.pictures.redraw(drawn(a)))
        job.cancel()
    }

    @Test fun eachSlideStaysForEightSecondsAndNoneIsLost() = runBlocking {
        val talk = Talk()
        val job = launch { talk.pictures.run() }
        talk.send("1")
        talk.until(5)
        assertEquals(listOf("1" to 4L), talk.shown)
        talk.send("2")
        talk.send("3")
        talk.until(11)
        assertEquals(listOf("1" to 4L), talk.shown)
        talk.until(13)
        assertEquals("the next one follows after 8 seconds", listOf("1" to 4L, "2" to 12L), talk.shown)
        // It comes while the third one still waits.
        talk.send("4")
        talk.post("a", "b")
        talk.until(37)
        job.cancel()
        assertEquals(listOf("1" to 4L, "2" to 12L, "3" to 20L, "4" to 28L, "photo" to 36L), talk.shown)
    }

    @Test fun silenceCountsOnlyAfterTheLastCardHadItsTime() = runBlocking {
        val slides = Talk(endMs = 6_000)
        val photos = Talk(endMs = 6_000)
        val jobs = listOf(slides, photos).map { launch { it.pictures.run() } }
        slides.send("1")
        slides.send("2")
        photos.post("a", "b", "c")
        val ends = listOf(async { slides.end("どちらにしますか") }, async { photos.end("以上です。") }).awaitAll()
        jobs.forEach { it.cancel() }
        assertEquals(listOf("1" to 4L, "2" to 12L), slides.shown)
        assertEquals(listOf(4L, 12L, 20L), photos.shown.map { it.second })
        assertEquals("30 seconds after the question, and 15 otherwise", listOf(20L + 30, 28L + 15), ends)
    }

    @Test fun theNextTurnDropsSlidesThatWait() = runBlocking {
        val talk = Talk()
        val job = launch { talk.pictures.run() }
        talk.send("1")
        talk.until(5)
        talk.send("2")
        talk.until(10)
        talk.turn = 2
        talk.until(11)
        talk.send("3")
        talk.until(20)
        job.cancel()
        assertEquals(listOf("1" to 4L, "3" to 15L), talk.shown)
    }
}
