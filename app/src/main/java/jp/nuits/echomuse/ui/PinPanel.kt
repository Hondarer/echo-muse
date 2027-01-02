package jp.nuits.echomuse.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Drawable
import jp.nuits.echomuse.R
import jp.nuits.echomuse.service.CallDiagnostics
import jp.nuits.echomuse.service.KeptSlides
import jp.nuits.echomuse.service.Made
import jp.nuits.echomuse.service.PagePicture
import jp.nuits.echomuse.service.SlideContent
import jp.nuits.echomuse.service.SlideEntry
import jp.nuits.echomuse.service.SlidePicture
import jp.nuits.echomuse.service.SlideStore
import jp.nuits.echomuse.service.Slides
import jp.nuits.echomuse.ui.DisasterPanel.Companion.BACKGROUND
import jp.nuits.echomuse.ui.DisasterPanel.Companion.BACK_X
import jp.nuits.echomuse.ui.DisasterPanel.Companion.BACK_Y
import jp.nuits.echomuse.ui.DisasterPanel.Companion.DETAIL
import jp.nuits.echomuse.ui.DisasterPanel.Companion.DETAIL_GAP
import jp.nuits.echomuse.ui.DisasterPanel.Companion.EDGE
import jp.nuits.echomuse.ui.DisasterPanel.Companion.HEAD
import jp.nuits.echomuse.ui.DisasterPanel.Companion.HEIGHT
import jp.nuits.echomuse.ui.DisasterPanel.Companion.SOFT
import jp.nuits.echomuse.ui.DisasterPanel.Companion.TILE
import jp.nuits.echomuse.ui.DisasterPanel.Companion.TITLE
import jp.nuits.echomuse.ui.DisasterPanel.Companion.WIDTH
import jp.nuits.echomuse.ui.DisasterPanel.Companion.backButton
import jp.nuits.echomuse.ui.DisasterPanel.Companion.button
import jp.nuits.echomuse.ui.DisasterPanel.Companion.fill
import jp.nuits.echomuse.ui.DisasterPanel.Companion.paint
import jp.nuits.echomuse.ui.DisasterPanel.Companion.text
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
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

    /** Draws a slide again as of the time at which it was made. If that is not possible, it gets its kept picture, of which only the line with the title can change. */
    private fun drawn(entry: SlideEntry, content: SlideContent, heading: (Canvas.() -> Unit)? = null): Bitmap = try {
        val at = content.drawnAt?.let(ZonedDateTime::parse) ?: entry.madeAt.atZone(ZoneId.systemDefault())
        SlidePanel(context.resources, at) { path -> content.images[path]?.let { BitmapFactory.decodeByteArray(it, 0, it.size) } }.draw(JSONObject(content.slide), heading)
    } catch (_: Exception) {
        CallDiagnostics.record(SlideStore.OPERATION, "not_redrawn")
        picture {
            val below = Rect(0, if (heading == null) 0 else SlidePanel.TOP.toInt(), WIDTH, HEIGHT)
            drawBitmap(KeptSlides.bitmap(content), below, below, null)
            heading?.invoke(this)
        }
    }

    /** A pinned one has the button where other cards have the one to go back, and its title beside that. */
    override fun card(entry: SlideEntry, content: SlideContent, inCall: Boolean): SlidePicture {
        if (entry.until == null) return KeptPicture(context, drawn(entry, content), entry, content, emptyList())
        val slide = JSONObject(content.slide)
        val title = slide.getString("title")
        val detail = slide.optString("detail")
        val time = context.getString(R.string.pinned_as_of, TIME.format(local(entry.madeAt)))
        val timeLeft = WIDTH - EDGE - paint(AS_OF, false).measureText(time)
        val titleWidth = paint(TITLE, true).measureText(title)
        val all = titleWidth + if (detail.isEmpty()) 0f else DETAIL_GAP + paint(DETAIL, false).measureText(detail)
        val fit = minOf(1f, (timeLeft - TIME_GAP - HEAD) / all)
        val bitmap = drawn(entry, content) {
            button(BACK_X, BACK_Y)
            icon(BACK_X - ICON / 2f, BACK_Y - ICON / 2f, ICON)
            text(title, HEAD, 44f, TITLE * fit, bold = true)
            if (detail.isNotEmpty()) text(detail, HEAD + (titleWidth + DETAIL_GAP) * fit, 44f, DETAIL * fit, SOFT)
            text(time, timeLeft, 44f, AS_OF, SOFT)
        }
        return KeptPicture(context, bitmap, entry, content, if (inCall) emptyList() else listOf(RectF(0f, 0f, HEAD, SlidePanel.TOP + 6) to KeptSlides.VIEW + entry.id + KeptSlides.OFF))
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

    override fun whole(entry: SlideEntry, content: SlideContent): ByteArray = KeptSlides.png(picture {
        drawColor(BACKGROUND)
        drawBitmap(drawn(entry, content), 0f, 0f, null)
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
        private const val ICON = 24
        private const val AS_OF = 15f
        private const val TIME_GAP = 16f
        private val TIME = DateTimeFormatter.ofPattern("M/d HH:mm")
        /** Where the button to take it off lies on the page. */
        val HOLD = RectF(190f, 246f, 550f, 318f)

        fun local(at: Instant): LocalDateTime = LocalDateTime.ofInstant(at, ZoneId.systemDefault()).withSecond(0).withNano(0)
    }
}
