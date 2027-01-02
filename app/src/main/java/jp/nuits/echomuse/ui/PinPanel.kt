package jp.nuits.echomuse.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.Drawable
import jp.nuits.echomuse.R
import jp.nuits.echomuse.service.KeptSlides
import jp.nuits.echomuse.service.Made
import jp.nuits.echomuse.service.PagePicture
import jp.nuits.echomuse.service.SlideContent
import jp.nuits.echomuse.service.SlideEntry
import jp.nuits.echomuse.service.SlidePicture
import jp.nuits.echomuse.service.Slides
import jp.nuits.echomuse.ui.DisasterPanel.Companion.BACKGROUND
import jp.nuits.echomuse.ui.DisasterPanel.Companion.BACK_X
import jp.nuits.echomuse.ui.DisasterPanel.Companion.BACK_Y
import jp.nuits.echomuse.ui.DisasterPanel.Companion.BUTTON
import jp.nuits.echomuse.ui.DisasterPanel.Companion.EDGE
import jp.nuits.echomuse.ui.DisasterPanel.Companion.HEAD
import jp.nuits.echomuse.ui.DisasterPanel.Companion.HEIGHT
import jp.nuits.echomuse.ui.DisasterPanel.Companion.SOFT
import jp.nuits.echomuse.ui.DisasterPanel.Companion.TILE
import jp.nuits.echomuse.ui.DisasterPanel.Companion.TITLE
import jp.nuits.echomuse.ui.DisasterPanel.Companion.WIDTH
import jp.nuits.echomuse.ui.DisasterPanel.Companion.arrow
import jp.nuits.echomuse.ui.DisasterPanel.Companion.backButton
import jp.nuits.echomuse.ui.DisasterPanel.Companion.fill
import jp.nuits.echomuse.ui.DisasterPanel.Companion.paint
import jp.nuits.echomuse.ui.DisasterPanel.Companion.text
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** A slide as it was when Muse made it. A pinned one has that time on it. */
internal class KeptPicture(context: Context, bitmap: Bitmap, val entry: SlideEntry, slide: SlideContent, parts: List<Pair<RectF, String>>) :
    SlidePicture(context.resources, bitmap, JSONObject(slide.slide), slide.usage?.let(::JSONArray), entry.id, parts) {
    override fun facts(japanese: Boolean) = super.facts(japanese).put("made_at", PinPanel.local(entry.madeAt).toString())
}

/** Tells about the pin. [StandbyDeckView] has the button on it that takes the pin off, because a finger has to rest on that. */
internal class PinPage(context: Context, bitmap: Bitmap, val entry: SlideEntry, private val slide: SlideContent) :
    PagePicture(context.resources, bitmap, listOf(DevicePanel.ARROW to KeptSlides.VIEW + entry.id)) {
    override fun facts(japanese: Boolean) = JSONObject().put("type", "slide").put("slide", JSONObject(slide.slide)).put("usage", slide.usage?.let(::JSONArray))
        .put("made_at", PinPanel.local(entry.madeAt).toString())
}

internal class PinPanel(private val context: Context) : KeptSlides.Drawing {
    override suspend fun make(slide: JSONObject?, load: suspend (String) -> Drawable): Made = Slides.make(context.resources, slide, load = load)

    private fun picture(draw: Canvas.() -> Unit): Bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888).also { Canvas(it).draw() }

    /** The slide gets a little smaller, so that the line below it covers nothing. */
    override fun card(entry: SlideEntry, content: SlideContent): SlidePicture {
        if (entry.until == null) return KeptPicture(context, KeptSlides.bitmap(content), entry, content, emptyList())
        val words = context.getString(R.string.pinned_as_of, TIME.format(local(entry.madeAt)))
        val font = paint(15f, false, SOFT)
        val button = RectF(WIDTH - EDGE - 62 - font.measureText(words), HEIGHT - 34f, WIDTH - EDGE, HEIGHT - 8f)
        val bitmap = picture {
            val left = (WIDTH - WIDTH * SCALE) / 2
            drawBitmap(KeptSlides.bitmap(content), null, RectF(left, 0f, WIDTH - left, HEIGHT * SCALE), Paint(Paint.FILTER_BITMAP_FLAG))
            drawRoundRect(button, 13f, 13f, fill(BUTTON))
            icon(button.left + 10, button.top + 4, 18)
            drawText(words, button.left + 33, button.bottom - 7.5f, font)
            arrow(button.right - 13, button.centerY(), true, Color.WHITE)
        }
        // Larger than what is drawn, for a finger.
        val touch = RectF(button.left - 20, button.top - 22, WIDTH.toFloat(), HEIGHT.toFloat())
        return KeptPicture(context, bitmap, entry, content, listOf(touch to KeptSlides.VIEW + entry.id + KeptSlides.OFF))
    }

    override fun page(entry: SlideEntry, content: SlideContent): Drawable = PinPage(context, picture {
        backButton(BACK_X, BACK_Y)
        text(context.getString(R.string.pinned_title), HEAD, 44f, TITLE, bold = true)
        val box = RectF(EDGE, 66f, WIDTH - EDGE, 216f)
        drawRoundRect(box, 14f, 14f, fill(TILE))
        icon(box.left + 18, box.top + 18, 30)
        text(entry.title, box.left + 62, box.top + 42, 25f, bold = true, maxWidth = box.right - box.left - 80)
        for ((i, line) in listOfNotNull(R.string.pinned_made to entry.madeAt, entry.until?.let { R.string.pinned_until to it }).withIndex()) {
            val y = box.top + 86 + 36 * i
            text(context.getString(line.first), box.left + 62, y, 20f, SOFT)
            text(TIME.format(local(line.second)), box.left + 230, y, 20f)
        }
    }, entry, content)

    override fun whole(content: SlideContent): ByteArray = KeptSlides.png(picture {
        drawColor(BACKGROUND)
        drawBitmap(KeptSlides.bitmap(content), 0f, 0f, null)
    })

    private fun Canvas.icon(x: Float, y: Float, size: Int) {
        val icon = requireNotNull(context.getDrawable(R.drawable.ic_pin))
        save()
        translate(x, y)
        icon.setBounds(0, 0, size, size)
        icon.draw(this)
        restore()
    }

    companion object {
        private const val SCALE = .93f
        private val TIME = DateTimeFormatter.ofPattern("M/d HH:mm")
        /** Where the button to take it off lies on the page. */
        val HOLD = RectF(190f, 246f, 550f, 318f)

        fun local(at: Instant): LocalDateTime = LocalDateTime.ofInstant(at, ZoneId.systemDefault()).withSecond(0).withNano(0)
    }
}
