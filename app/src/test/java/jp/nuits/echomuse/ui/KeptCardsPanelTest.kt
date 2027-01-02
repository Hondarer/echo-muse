package jp.nuits.echomuse.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import jp.nuits.echomuse.service.EchoMuseUiState
import jp.nuits.echomuse.service.KeptPhotos
import jp.nuits.echomuse.service.NewPhoto
import jp.nuits.echomuse.service.KeptSlides
import jp.nuits.echomuse.service.SlidePicture
import jp.nuits.echomuse.service.SlideStore
import jp.nuits.echomuse.service.Slides
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
@Config(sdk = [34], qualifiers = "ja-rJP-w960dp-h480dp-land-mdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class KeptCardsPanelTest {
    private val app = RuntimeEnvironment.getApplication()
    private var now = Instant.now()
    private val store = SlideStore(app, clock = { now })
    private val removed = mutableListOf<String>()
    private val kept = KeptSlides(store, { "me" }, { EchoMuseUiState() }, object : KeptSlides.Screen {
        override fun arrived(card: () -> Drawable?) = Unit
        override fun once(card: () -> Drawable?) = jp.nuits.echomuse.service.CardArrival.Appears.NOW
        override suspend fun updated(id: String, touched: Boolean, card: () -> SlidePicture?) = Unit
        override fun refused(reason: SlideStore.Result?) = Unit
        override fun removed(id: String) { removed += id }
    }, PinPanel(app))
    private val photos = SlideStore(app, SlideStore.PHOTOS) { now }
    private val keptPhotos = KeptPhotos(photos, { "me" }, { EchoMuseUiState() }, object : KeptPhotos.Screen {
        override fun arrived(card: () -> Drawable?) = Unit
        override fun once(card: () -> Drawable?) = jp.nuits.echomuse.service.CardArrival.Appears.NOW
        override fun refused(reason: SlideStore.Result?) = Unit
        override fun removed(id: String) { removed += id }
        override fun inCall(id: String): Boolean? = null
        override fun show(photo: Drawable, content: Int) = false
        override fun sound() = Unit
    }, { photo, caption, id, pinned -> PhotoPicture.of(app, photo, caption, id, pinned) }, { it() }, { now })
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private val asked = mutableListOf<Pair<String, () -> Unit>>()
    private val panel = KeptCardsPanel(app, scope, { if (it) keptPhotos else kept }, Dispatchers.Unconfined, { now }) { entry, delete -> asked += entry.title to delete }

    private fun add(title: String, items: String = "\"車で 2 時間\",\"雨でも平気\"") = runBlocking {
        val slide = JSONObject("""{"title":"$title","parts":[{"type":"list","title":"案","items":[$items]}]}""")
        Slides.make(app.resources, slide) { error("No image") }.picture!!
    }.also { kept.keep(it) }.id

    private fun all(view: View): List<View> = listOf(view) + ((view as? ViewGroup)?.let { group -> (0 until group.childCount).flatMap { all(group.getChildAt(it)) } }.orEmpty())
    private val texts get() = all(panel).filterIsInstance<TextView>()
    private fun button(name: String) = texts.single { it.contentDescription == name }
    private val deletes get() = texts.mapNotNull { it.contentDescription?.toString() }.filter { it.endsWith(": 削除") }.map { it.substringBefore(":") }

    private fun save(name: String) {
        val out = System.getenv("DEVICE_OUT") ?: return
        panel.measure(View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY))
        panel.layout(0, 0, 960, 480)
        val bitmap = Bitmap.createBitmap(960, 480, Bitmap.Config.ARGB_8888)
        panel.draw(Canvas(bitmap))
        File(out, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @After fun close() {
        scope.cancel()
        store.close()
        photos.close()
    }

    @Test fun thePhotosAreInAListOfTheirOwn() {
        add("カード")
        fun photo(caption: String, color: Int, width: Int, args: String) {
            val picture = Bitmap.createBitmap(width, 364, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
            keptPhotos.shown(NewPhoto(android.graphics.drawable.BitmapDrawable(app.resources, picture), caption, caption), keptPhotos.wish(JSONObject(args)))
        }
        photo("", 0xFF336699.toInt(), 300, """{"hours":32}""")
        photo("家族の写真", 0xFF996633.toInt(), 740, """{"until":"forever"}""")
        photo("旅行の予定表", 0xFF669933.toInt(), 500, """{"hours":240}""")
        panel.open()
        assertEquals(listOf("カード"), deletes)
        texts.single { it.text == "写真" }.performClick()
        assertEquals(listOf("写真", "家族の写真", "旅行の予定表"), deletes)
        assertTrue(texts.any { it.text == "ピン止め 3 / 20、合計 3 / 50" })
        // A time that Muse chose is shown as it is.
        assertTrue(texts.any { it.text == "無期限" } && texts.any { it.text == "残り 10 日 0 時間" })
        save("kept-photos")
        button("写真: ピン止めを外す").performClick()
        assertEquals(listOf("家族の写真", "旅行の予定表"), photos.pinned("me").map { it.title })
        button("写真: 削除").performClick()
        assertEquals("写真", asked.single().first)
        texts.first { it.text == "カード" }.performClick()
        assertEquals(listOf("カード"), deletes)
    }

    @Test fun theUserChoosesHowLongAPhotoStays() {
        fun photo(caption: String, color: Int, args: String?) {
            val picture = Bitmap.createBitmap(500, 364, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
            keptPhotos.shown(NewPhoto(android.graphics.drawable.BitmapDrawable(app.resources, picture), caption, caption), args?.let { keptPhotos.wish(JSONObject(it)) })
        }
        photo("夕暮れの湖", 0xFF336699.toInt(), "{}")
        photo("旅行の予定表", 0xFF669933.toInt(), """{"hours":240}""")
        photo("家族の写真", 0xFF996633.toInt(), null)
        panel.open()
        // The slides have no choice.
        assertFalse(texts.any { it.text.startsWith("期限") })
        texts.single { it.text == "写真" }.performClick()
        fun entry(title: String) = keptPhotos.all().single { it.title == title }
        fun chosen() = texts.filter { it.isSelected }.map { it.text.toString() } - "写真"
        now = now.plusSeconds(3_600)
        button("夕暮れの湖: 期限を変える").performClick()
        assertEquals(listOf("32 時間"), chosen())
        save("kept-photos-choose")
        // Only one row has the choice, and nothing changes before it is made.
        button("旅行の予定表: 期限を変える").performClick()
        assertEquals(emptyList<String>(), chosen())
        assertEquals(1, texts.count { it.text == "やめる" })
        button("旅行の予定表: やめる").performClick()
        assertEquals(now.plusSeconds(239 * 3_600).toEpochMilli(), entry("旅行の予定表").until!!.toEpochMilli())
        // So does every button of another photo.
        for (name in listOf("家族の写真: ピン止め", "家族の写真: ピン止めを外す", "家族の写真: 削除")) {
            button("夕暮れの湖: 期限を変える").performClick()
            button(name).performClick()
            assertFalse(name, texts.any { it.text == "やめる" })
        }
        assertEquals("家族の写真", asked.single().first)
        assertEquals(now.plusSeconds(31 * 3_600).toEpochMilli(), entry("夕暮れの湖").until!!.toEpochMilli())
        for ((name, days) in listOf("3 日" to 3L, "1 週間" to 7L, "30 日" to 30L)) {
            button("夕暮れの湖: 期限を変える").performClick()
            button("夕暮れの湖: $name").performClick()
            assertEquals(now.plusSeconds(days * 86_400).toEpochMilli(), entry("夕暮れの湖").until!!.toEpochMilli())
        }
        button("夕暮れの湖: 期限を変える").performClick()
        assertEquals(listOf("30 日"), chosen())
        button("夕暮れの湖: 無期限").performClick()
        assertTrue(entry("夕暮れの湖").forever)
        // Back from no end, and the same time once more.
        repeat(2) {
            now = now.plusSeconds(3_600)
            button("夕暮れの湖: 期限を変える").performClick()
            button("夕暮れの湖: 32 時間").performClick()
            assertEquals(now.plus(SlideStore.KEPT).toEpochMilli(), entry("夕暮れの湖").until!!.toEpochMilli())
        }
        // One that is not pinned gets its pin with the time.
        button("家族の写真: 期限を選ぶ").performClick()
        button("家族の写真: 1 週間").performClick()
        assertEquals(now.plusSeconds(7 * 86_400).toEpochMilli(), entry("家族の写真").until!!.toEpochMilli())
        button("家族の写真: ピン止めを外す").performClick()
        save("kept-photos-times")
        button("家族の写真: ピン止め").performClick()
        assertEquals(now.plus(SlideStore.KEPT).toEpochMilli(), entry("家族の写真").until!!.toEpochMilli())
    }

    @Test fun changesTheSlidesAndKeepsTheirPlaces() {
        for (title in listOf("今週の献立", "歯医者の持ち物", "京都旅行の 2 日目の行き先と移動の時間")) add(title)
        val id = add("週末の行き先")
        kept.userPins(id)
        now = now.plusSeconds(50 * 60)
        panel.open()
        val order = listOf("週末の行き先", "京都旅行の 2 日目の行き先と移動の時間", "歯医者の持ち物", "今週の献立")
        assertEquals(order, deletes)
        assertTrue(texts.any { it.text == "残り 31 時間 10 分" })
        button("歯医者の持ち物: ピン止め").performClick()
        assertEquals(listOf("週末の行き先", "歯医者の持ち物"), store.pinned("me").map { it.title })
        assertEquals(order, deletes)
        save("kept-cards")
        button("週末の行き先: 32 時間に戻す").performClick()
        assertEquals(now.plus(SlideStore.KEPT).toEpochMilli(), store.find("me", id)!!.until!!.toEpochMilli())
        button("週末の行き先: ピン止めを外す").performClick()
        assertEquals(listOf("歯医者の持ち物"), store.pinned("me").map { it.title })
        // Muse can change them while the list is open.
        add("新しいカード")
        assertEquals(order + "新しいカード", deletes)
        // Nothing is deleted before the user says so.
        button("週末の行き先: 削除").performClick()
        assertEquals("週末の行き先", asked.single().first)
        assertEquals(5, kept.all().size)
        asked.single().second()
        assertFalse("週末の行き先" in deletes)
        assertTrue(id in removed)
        panel.close()
        add("あとのカード")
        assertFalse("It no longer follows", "あとのカード" in deletes)
    }

    @Test fun withTwentyPinnedTheOthersCannotBePinned() {
        for (i in 1..SlideStore.PINS) kept.userPins(add("カード $i"))
        add("もう 1 枚")
        panel.open()
        assertFalse(button("もう 1 枚: ピン止め").isEnabled)
        assertTrue(texts.any { it.text.startsWith("ピン止めは 20 枚までです") })
        (all(panel).filterIsInstance<android.widget.ScrollView>().single()).let { scroll ->
            save("kept-cards-full")
            scroll.scrollTo(0, 10_000)
            save("kept-cards-full")
        }
        button("カード 3: ピン止めを外す").performClick()
        assertTrue(button("もう 1 枚: ピン止め").isEnabled)
    }

    @Test fun tellsThatThereIsNothing() {
        panel.open()
        assertTrue(texts.any { it.text == "Muse がカードを作ると、ここに残ります。" })
    }
}
