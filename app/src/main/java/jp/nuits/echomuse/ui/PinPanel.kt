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
import jp.nuits.echomuse.service.KeptCards
import jp.nuits.echomuse.service.KeptSlides
import jp.nuits.echomuse.service.Made
import jp.nuits.echomuse.service.SlideContent
import jp.nuits.echomuse.service.SlideEntry
import jp.nuits.echomuse.service.SlidePicture
import jp.nuits.echomuse.service.SlideStore
import jp.nuits.echomuse.service.Slides
import jp.nuits.echomuse.ui.DisasterPanel.Companion.BACKGROUND
import jp.nuits.echomuse.ui.DisasterPanel.Companion.BACK_X
import jp.nuits.echomuse.ui.DisasterPanel.Companion.BACK_Y
import jp.nuits.echomuse.ui.DisasterPanel.Companion.HEAD
import jp.nuits.echomuse.ui.DisasterPanel.Companion.HEIGHT
import jp.nuits.echomuse.ui.DisasterPanel.Companion.WIDTH
import jp.nuits.echomuse.ui.DisasterPanel.Companion.button
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime

/** A slide as it was when Muse made it. The pin on it tells whether it is pinned, and a touch changes that. */
internal class KeptPicture(context: Context, bitmap: Bitmap, val entry: SlideEntry, slide: SlideContent) :
    SlidePicture(
        context.resources, bitmap, JSONObject(slide.slide), slide.usage?.let(::JSONArray), entry.id,
        listOf(RectF(0f, 0f, HEAD, SlidePanel.TOP + 6) to KeptCards.button(KeptSlides.VIEW, entry.id, pin = entry.until == null)),
    ) {
    /** The button is where other cards have their arrow, but it leads nowhere. */
    override val up: String? get() = null

    override fun facts(japanese: Boolean) = super.facts(japanese).put("made_at", PinPanel.local(entry.madeAt).toString())
}

internal class PinPanel(private val context: Context) : KeptSlides.Drawing {
    override suspend fun make(slide: JSONObject?, load: suspend (String) -> Drawable): Made = Slides.make(context.resources, slide, load = load)

    private fun picture(draw: Canvas.() -> Unit): Bitmap = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888).also { Canvas(it).draw() }

    /** Draws a slide again as of the time at which it was made. If that is not possible, it gets its kept picture, of which only the line with the title can change. */
    private fun drawn(entry: SlideEntry, content: SlideContent, button: (Canvas.() -> Unit)? = null): Bitmap {
        val slide = JSONObject(content.slide)
        val at = content.drawnAt?.let { runCatching { ZonedDateTime.parse(it) }.getOrNull() } ?: entry.madeAt.atZone(ZoneId.systemDefault())
        val panel = SlidePanel(context.resources, at) { path -> content.images[path]?.let { BitmapFactory.decodeByteArray(it, 0, it.size) } }
        return try {
            panel.draw(slide, button)
        } catch (_: SlideProblem) {
            CallDiagnostics.record(SlideStore.OPERATION, "not_redrawn")
            picture {
                val below = Rect(0, SlidePanel.TOP.toInt(), WIDTH, HEIGHT)
                drawBitmap(KeptSlides.bitmap(content), below, below, null)
                with(panel) { heading(slide, button) }
            }
        }
    }

    /** The button with the pin is where other cards have the one to go back, and the title is beside it. */
    override fun card(entry: SlideEntry, content: SlideContent): SlidePicture = KeptPicture(context, drawn(entry, content) { pinButton(context, entry.until != null) }, entry, content)

    override fun whole(entry: SlideEntry, content: SlideContent): ByteArray = KeptCards.png(picture {
        drawColor(BACKGROUND)
        drawBitmap(drawn(entry, content), 0f, 0f, null)
    })

    companion object {
        /** As the button for the calls that start by themselves, beside the cards. */
        private const val ICON = 26
        private const val GROUND = 0x12FFFFFF
        private const val FREE = 0xFFA3AEC4.toInt()

        /** A pinned card has a full green pin, any other one only the gray outline. On a photo, the [ground] is that of its caption. */
        fun Canvas.pinButton(context: Context, pinned: Boolean, ground: Int = GROUND) {
            button(BACK_X, BACK_Y, ground)
            val icon = requireNotNull(context.getDrawable(if (pinned) R.drawable.ic_pin_full else R.drawable.ic_pin_line)).mutate()
            icon.setTint(if (pinned) MINT else FREE)
            save()
            translate(BACK_X - ICON / 2f, BACK_Y - ICON / 2f)
            icon.setBounds(0, 0, ICON, ICON)
            icon.draw(this)
            restore()
        }

        fun local(at: Instant): LocalDateTime = LocalDateTime.ofInstant(at, ZoneId.systemDefault()).withSecond(0).withNano(0)
    }
}
