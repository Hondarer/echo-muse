package jp.nuits.echomuse.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Animatable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import jp.nuits.echomuse.R
import jp.nuits.echomuse.service.KeptCards
import jp.nuits.echomuse.service.KeptPhotos
import jp.nuits.echomuse.service.MusePictures
import jp.nuits.echomuse.service.PagePicture
import jp.nuits.echomuse.service.PhotoCard
import jp.nuits.echomuse.service.PhotoCards
import jp.nuits.echomuse.ui.DisasterPanel.Companion.arrow
import jp.nuits.echomuse.ui.DisasterPanel.Companion.fill
import jp.nuits.echomuse.ui.DisasterPanel.Companion.paint
import jp.nuits.echomuse.ui.DisasterPanel.Companion.position
import jp.nuits.echomuse.ui.DisasterPanel.Companion.SHADE
import jp.nuits.echomuse.ui.DisasterPanel.Companion.TEXT_SHADOW
import jp.nuits.echomuse.ui.PinPanel.Companion.pinButton
import org.json.JSONObject
import kotlin.math.roundToInt

/**
 * A photo of Muse as a card of its own. All of the photo is there, and where its shape leaves room, the same photo fills the card behind it, strongly blurred.
 * [still] has both, but only what is behind it if the photo is [moving].
 */
internal class PhotoPicture private constructor(private val context: Context, still: Bitmap, private val moving: Drawable?, override val id: String? = null, pinned: Boolean = false) :
    PagePicture(context.resources, still, emptyList()), PhotoCard {
    private val view = PhotoCards.add(this)
    private var started = false

    @Volatile override var caption = ""
        set(value) {
            if (field == value) return
            field = value
            renamed?.invoke(value)
            changed()
        }

    @Volatile override var renamed: ((String) -> Unit)? = null

    @Volatile override var pinned = pinned
        set(value) {
            if (field == value) return
            field = value
            changed()
        }

    @Volatile override var album: List<PhotoCard> = listOf(this)
        set(value) {
            if (field == value) return
            field = value
            changed()
        }

    @Volatile override var touched = false

    init {
        // It is not in a view of its own, so this card passes on its next images.
        moving?.callback = object : Callback {
            override fun invalidateDrawable(who: Drawable) = invalidateSelf()
            override fun scheduleDrawable(who: Drawable, what: Runnable, at: Long) = scheduleSelf(what, at)
            override fun unscheduleDrawable(who: Drawable, what: Runnable) = unscheduleSelf(what)
        }
    }

    /** More photos and words can arrive while it is on the screen, and not on the main thread. */
    private fun changed() {
        Handler(Looper.getMainLooper()).post { invalidateSelf() }
    }

    private val turns get() = PhotoCards.buttons && album.size > 1

    private fun next(right: Boolean) = album.let { it.getOrNull(it.indexOf(this) + if (right) 1 else -1) } as? PhotoPicture

    /** The pin is at the upper left, as on a slide. The buttons are at the lower left, because the caption is at the lower right. */
    override fun at(x: Float, y: Float): String? = if (id != null && x < PIN && y < PIN) KeptCards.button(KeptPhotos.VIEW, id, pin = !pinned) else if (!turns) null else
        listOf(false, true).firstOrNull { button(it).apply { inset(-4f, -8f) }.contains(x, y) }?.let { next(it)?.view }

    override fun facts(japanese: Boolean): JSONObject = JSONObject().put("type", "photo_from_you").apply {
        if (id != null) put("id", id).put("pinned", pinned)
        if (caption.isNotEmpty()) put("caption", caption)
        if (album.size > 1) put("position", album.indexOf(this@PhotoPicture) + 1).put("photos", album.size)
    }

    override fun draw(canvas: Canvas) {
        super.draw(canvas)
        canvas.save()
        canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
        canvas.scale(bounds.width() / WIDTH, bounds.height() / HEIGHT)
        moving?.let {
            it.draw(canvas)
            if (!started) (it as? Animatable)?.start()
            started = true
        }
        if (id != null) canvas.pin()
        val left = if (turns) canvas.turnButtons() else 0f
        if (caption.isNotEmpty()) canvas.caption(left)
        canvas.restore()
    }

    /** Its dark edge keeps it visible on a photo of any color. */
    private fun Canvas.pin() {
        drawCircle(DisasterPanel.BACK_X, DisasterPanel.BACK_Y, 21f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = PIN_EDGE; setShadowLayer(6f, 0f, 1f, TEXT_SHADOW) })
        pinButton(context, pinned)
    }

    /** Returns the right edge. */
    private fun Canvas.turnButtons(): Float {
        val ground = RectF(0f, HEIGHT - GROUND, button(true).right + EDGE, HEIGHT)
        drawRect(ground, fill(SHADE))
        for (right in listOf(false, true)) {
            val button = button(right)
            val there = next(right) != null
            drawRoundRect(button, 12f, 12f, fill(if (there) DisasterPanel.BUTTON else DisasterPanel.OFF))
            arrow(button.centerX(), button.centerY(), right, if (there) Color.WHITE else DisasterPanel.OFF_ARROW)
        }
        val first = button(false)
        position(context.getString(R.string.photo_position, album.indexOf(this@PhotoPicture) + 1, album.size), first.left - DisasterPanel.POSITION_GAP, first.bottom, onPhoto = true)
        return ground.right
    }

    /** Like the source of the rain map, but larger, because it is there to be read. */
    private fun Canvas.caption(left: Float) {
        val font = paint(CAPTION, false).apply { setShadowLayer(3f, 0f, 1f, TEXT_SHADOW) }
        val shown = TextUtils.ellipsize(caption, font, WIDTH - left - 3 * PAD, TextUtils.TruncateAt.END).toString()
        drawRect(WIDTH - font.measureText(shown) - 2 * PAD, HEIGHT - CAPTION_GROUND, WIDTH, HEIGHT, fill(SHADE))
        drawText(shown, WIDTH - PAD - font.measureText(shown), HEIGHT - 7, font)
    }

    companion object {
        private const val WIDTH = MusePictures.WIDTH.toFloat()
        private const val HEIGHT = MusePictures.HEIGHT.toFloat()
        private const val EDGE = 12f
        /** The room for the position, such as 1 / 8. */
        private const val POSITION = 64f
        private const val GROUND = 56f
        private const val CAPTION = 14f
        private const val CAPTION_GROUND = 24f
        private const val PAD = 8f
        /** What belongs to the pin, from the corner. */
        private const val PIN = 68f
        private const val PIN_EDGE = 0xB3000000.toInt()
        /** In pixels of the card. */
        private const val BLUR = 32f
        /** So much smaller is the blurred image, which has no details. */
        private const val SCALE = 4
        /** A photo with almost the shape of the card fills it. Narrow strips beside it would look like a mistake. */
        private const val ALMOST = 1.03f

        private fun button(right: Boolean) = (EDGE + POSITION + 8 + if (right) 64 else 0).let { RectF(it, HEIGHT - 48, it + 56, HEIGHT - 8) }

        /** Takes a moment, so not on the main thread. */
        fun of(context: Context, photo: Drawable, caption: String, id: String? = null, pinned: Boolean = false): PhotoPicture {
            val width = photo.intrinsicWidth.coerceAtLeast(1)
            val height = photo.intrinsicHeight.coerceAtLeast(1)
            val fit = minOf(WIDTH / width, HEIGHT / height)
            val cover = maxOf(WIDTH / width, HEIGHT / height)
            val place = place(width, height, if (cover <= fit * ALMOST) cover else fit, WIDTH, HEIGHT)
            val card = Bitmap.createBitmap(WIDTH.toInt(), HEIGHT.toInt(), Bitmap.Config.ARGB_8888)
            card.density = Bitmap.DENSITY_NONE
            val canvas = Canvas(card)
            if (cover > fit * ALMOST) behind(photo, place(width, height, cover / SCALE, WIDTH / SCALE, HEIGHT / SCALE))?.let {
                canvas.drawBitmap(it, null, Rect(0, 0, card.width, card.height), Paint(Paint.FILTER_BITMAP_FLAG))
            }
            photo.bounds = place
            val moving = photo.takeIf { it is Animatable }
            if (moving == null) canvas.photo(photo)
            return PhotoPicture(context, card, moving, id, pinned).also { it.caption = caption }
        }

        private fun place(width: Int, height: Int, scale: Float, roomX: Float, roomY: Float): Rect {
            val w = (width * scale).roundToInt()
            val h = (height * scale).roundToInt()
            val x = ((roomX - w) / 2).roundToInt()
            val y = ((roomY - h) / 2).roundToInt()
            return Rect(x, y, x + w, y + h)
        }

        private fun Canvas.photo(photo: Drawable) {
            (photo as? BitmapDrawable)?.isFilterBitmap = true
            photo.draw(this)
        }

        /** The blurred photo, which fills the card, or null if the photo is transparent somewhere. It would then be seen through the photo. */
        private fun behind(photo: Drawable, place: Rect): Bitmap? {
            val small = Bitmap.createBitmap((WIDTH / SCALE).toInt(), (HEIGHT / SCALE).toInt(), Bitmap.Config.ARGB_8888)
            photo.bounds = place
            Canvas(small).photo(photo)
            val pixels = IntArray(small.width * small.height)
            small.getPixels(pixels, 0, small.width, 0, 0, small.width, small.height)
            if (pixels.any { it ushr 24 < 250 }) return null
            val (red, green, blue) = CardGlass.blur(pixels, small.width, small.height, BLUR / SCALE)
            for (i in pixels.indices) pixels[i] = Color.rgb(red[i].roundToInt(), green[i].roundToInt(), blue[i].roundToInt())
            small.setPixels(pixels, 0, small.width, 0, 0, small.width, small.height)
            return small
        }
    }
}
