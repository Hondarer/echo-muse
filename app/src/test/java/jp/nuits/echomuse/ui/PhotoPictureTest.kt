package jp.nuits.echomuse.ui

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import jp.nuits.echomuse.service.EchoMuseUiState
import jp.nuits.echomuse.service.MusePictures
import jp.nuits.echomuse.service.PhotoCards
import jp.nuits.echomuse.service.StandbyDeck
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [30], application = Application::class, qualifiers = "ja")
class PhotoPictureTest {
    private val context = RuntimeEnvironment.getApplication()

    /** They still have to work if they come back. */
    @Before fun withButtons() { PhotoCards.buttons = true }
    @After fun asBefore() { PhotoCards.buttons = false }

    private fun plain(width: Int, height: Int, color: Int = Color.RED) =
        BitmapDrawable(context.resources, Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(color) })

    private fun card(width: Int, height: Int, caption: String = "") = PhotoPicture.of(context, plain(width, height), caption)

    private fun Drawable.drawn(): Bitmap = Bitmap.createBitmap(740, 364, Bitmap.Config.ARGB_8888).also {
        setBounds(0, 0, 740, 364)
        draw(Canvas(it))
    }

    /** Red above and blue below, so that the shape and the blur can be told. */
    private fun halves(width: Int, height: Int) = plain(width, height).apply {
        Canvas(bitmap).drawRect(0f, height / 2f, width.toFloat(), height.toFloat(), Paint().apply { color = Color.BLUE })
    }

    @Test fun thePhotoIsWholeAndItsBlurFillsTheRest() {
        for ((width, height) in listOf(200 to 400, 1480 to 364)) {
            val image = PhotoPicture.of(context, halves(width, height), "").drawn()
            val upright = width < height
            // The edge between the halves is sharp in the photo.
            assertEquals(Color.RED, image.getPixel(370, 180))
            assertEquals(Color.BLUE, image.getPixel(370, 184))
            // Beside the photo or above it.
            val (x, y) = if (upright) 20 to 182 else 370 to 10
            assertEquals(255, Color.alpha(image.getPixel(x, y)))
            if (upright) assertTrue("a soft edge", image.getPixel(x, y).let { Color.red(it) in 40..215 && Color.blue(it) in 40..215 })
        }
    }

    @Test fun aPhotoWithAlmostTheShapeOfTheCardFillsIt() {
        val photo = plain(728, 364).apply { bitmap.setPixel(0, 182, Color.GREEN) }
        assertNotEquals(Color.RED, PhotoPicture.of(context, photo, "").drawn().getPixel(0, 182))
    }

    @Test fun nothingIsBehindATransparentPicture() {
        val image = PhotoPicture.of(context, plain(364, 364, 0x80FF0000.toInt()), "").drawn()
        assertEquals(0, image.getPixel(20, 182))
    }

    @Test fun theCaptionIsAtTheLowerRight() {
        val without = card(740, 364).drawn()
        val with = card(740, 364, "夕暮れの湖").drawn()
        assertEquals(Color.RED, without.getPixel(738, 362))
        assertNotEquals(Color.RED, with.getPixel(738, 362))
        assertEquals(Color.RED, with.getPixel(400, 362))
    }

    private fun tap(photo: PhotoPicture, right: Boolean) = photo.at(if (right) 176f else 112f, 336f)

    private fun open(view: String): Drawable = runBlocking {
        var shown: Drawable? = null
        assertTrue(PhotoCards.has(view))
        PhotoCards.browse(view) { shown = it; true }
        shown!!
    }

    @Test fun onlyPhotosShownAtOnceHaveButtons() {
        val photos = List(3) { card(364, 364) }
        for (right in listOf(false, true)) assertNull(tap(photos[0], right))
        assertEquals(photos[0].drawn().getPixel(5, 360), photos[0].bitmap.getPixel(5, 360))
        PhotoCards.together(photos)
        assertNull("the first one", tap(photos[0], right = false))
        assertSame(photos[1], open(tap(photos[0], right = true)!!))
        assertSame(photos[0], open(tap(photos[1], right = false)!!))
        assertNull("the last one", tap(photos[2], right = true))
        assertNull("no way back", photos[1].at(39f, 33f))
        assertEquals(0, photos[1].depth)
        assertEquals(2, photos[1].facts(true).getInt("position"))
    }

    @Test fun thePhotoStaysAfterTheCallAndItsButtonsWork() {
        val photos = List(2) { card(364, 364) }
        PhotoCards.together(photos)
        val state = MutableStateFlow(EchoMuseUiState(hasSdkToken = true, isPaired = true, starting = false))
        val deck = StandbyDeck(state, { emptyList() }, { 0L })
        state.value = deck.keep(state.value, photos[0])
        assertSame(photos[0], state.value.standbyCard)
        deck.open(open(tap(photos[0], right = true)!!), photos[0])
        assertSame(photos[1], state.value.standbyCard)
        assertTrue("it changes at once", photos[1].isChangeOf(photos[0]))
    }

    @Test fun withoutTheButtonsATouchDoesNotStopThePhotos() = runBlocking<Unit> {
        PhotoCards.buttons = false
        val photos = List(2) { card(364, 364) }
        val alone = photos[0].drawn()
        PhotoCards.together(photos)
        assertTrue("nothing is drawn", alone.sameAs(photos[0].drawn()))
        for (right in listOf(false, true)) assertNull(tap(photos[0], right))
        val shown = MutableStateFlow<Drawable?>(photos[0])
        val job = launch { PhotoCards.goOn(shown, 200) { next, _ -> shown.value = next } }
        PhotoCards.touch(photos[0])
        delay(500)
        assertSame(photos[1], shown.value)
        job.cancel()
    }

    @Test fun theNextPhotoWaitsAfterATouchOnThePin() = runBlocking<Unit> {
        val photos = List(2) { card(364, 364) }
        PhotoCards.together(photos)
        val shown = MutableStateFlow<Drawable?>(photos[0])
        val until = System.currentTimeMillis() + 900
        val job = launch { PhotoCards.goOn(shown, 100, { until - System.currentTimeMillis() }) { next, _ -> shown.value = next } }
        delay(500)
        assertSame(photos[0], shown.value)
        delay(900)
        assertSame(photos[1], shown.value)
        job.cancel()
    }

    @Test fun theOtherPhotosFollowAfterTheCall() = runBlocking<Unit> {
        for (touch in listOf(false, true)) {
            val photos = List(3) { card(364, 364) }
            PhotoCards.together(photos)
            val shown = MutableStateFlow<Drawable?>(photos[0])
            val job = launch { PhotoCards.goOn(shown, 400) { next, from -> assertSame(shown.value, from); shown.value = next } }
            delay(200)
            assertSame(photos[0], shown.value)
            if (touch) PhotoCards.touch(photos[0])
            delay(400)
            assertSame(photos[if (touch) 0 else 1], shown.value)
            delay(900)
            assertSame("the last one stays", photos[if (touch) 0 else 2], shown.value)
            job.cancel()
        }
    }

    /** Another view takes the picture over before the first one lets go of it. */
    @Test fun aPictureStillTellsItsNewViewWhenItChanges() {
        val photo = card(364, 364)
        val (call, standby) = List(2) { CallPictureView(context) }
        call.setImageDrawable(photo)
        standby.setImageDrawable(photo)
        call.setImageDrawable(null)
        assertSame(standby, photo.callback)
        standby.setImageDrawable(null)
        assertNull(photo.callback)
    }

    /** Draws samples for a look: PHOTO_SAMPLES is a directory. Every image in PHOTO_SOURCES is one photo. */
    @Test fun samples() {
        val target = File(System.getenv("PHOTO_SAMPLES") ?: return)
        val photos = File(System.getenv("PHOTO_SOURCES")!!).listFiles()!!.sorted().mapIndexed { i, file ->
            PhotoPicture.of(context, MusePictures.decode(file.readBytes()), listOf("夕暮れの湖", "湖畔の木立ち", "湖に映る山なみ", "湖の全景")[i % 4])
        }
        fun save(name: String) = photos.forEachIndexed { i, photo ->
            val view = CallPictureView(context).apply { setImageDrawable(photo) }
            val side = 2 * CallPictureView.ROOM
            val exactly = android.view.View.MeasureSpec.EXACTLY
            view.measure(android.view.View.MeasureSpec.makeMeasureSpec(740 + side, exactly), android.view.View.MeasureSpec.makeMeasureSpec(364 + side, exactly))
            view.layout(0, 0, 740 + side, 364 + side)
            val image = Bitmap.createBitmap(740 + side, 364 + side, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF35506B.toInt()) }
            view.draw(Canvas(image))
            File(target, "$name-$i.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        save("one")
        PhotoCards.together(photos)
        save("many")
        PhotoCards.buttons = false
        save("plain")
    }
}
