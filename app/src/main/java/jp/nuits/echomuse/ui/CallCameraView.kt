package jp.nuits.echomuse.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.TextureView
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import jp.nuits.echomuse.R
import jp.nuits.echomuse.service.CameraScreen
import jp.nuits.echomuse.service.CameraShot
import jp.nuits.echomuse.service.Lens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The live picture of the camera that stands out as other pictures do, and a band at its top that tells what is going on. A tap stops the camera. The view starts [CallPictureView.ROOM] to the left of the picture and above it.
 */
@SuppressLint("ViewConstructor")
internal class CallCameraView(
    context: Context,
    private val pictureHeight: Int,
    private val changed: (CameraScreen?) -> Unit,
    stop: () -> Unit,
) : FrameLayout(context) {
    private val pictureWidth = widthFor(pictureHeight)
    private val raised = Raised()
    private val area = CallPictureView.ROOM.toFloat().let { RectF(it, it, it + pictureWidth, it + pictureHeight) }
    private val bandColor = GradientDrawable().apply { cornerRadius = BAND_HEIGHT / 2f }
    private val band = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_PX, 18f)
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        includeFontPadding = false
        maxLines = 1
        background = bandColor
    }
    private var live: TextureView? = null
    private var shown: CameraShot? = null

    init {
        visibility = View.GONE
        contentDescription = context.getString(R.string.cd_camera)
        setWillNotDraw(false)
        addView(band, LayoutParams(BAND_WIDTH, BAND_HEIGHT).apply {
            setMargins(CallPictureView.ROOM + (pictureWidth - BAND_WIDTH) / 2, CallPictureView.ROOM + BAND_TOP, 0, 0)
        })
        setOnClickListener { stop() }
    }

    /** The captions are behind the room for the shadow. */
    override fun dispatchTouchEvent(event: MotionEvent) =
        (event.actionMasked != MotionEvent.ACTION_DOWN || area.contains(event.x, event.y)) && super.dispatchTouchEvent(event)

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        raised.shadow(canvas, area)
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        raised.light(canvas, area)
    }

    fun show(shot: CameraShot?) {
        if (shot == shown) return
        shown = shot
        visibility = if (shot != null) View.VISIBLE else View.GONE
        // A new view for each shot never shows the last picture of the one before.
        if (shot == null) {
            changed(null)
            live?.let(::removeView)
            live = null
            return
        }
        if (live == null) live = liveView().also {
            addView(it, 0, LayoutParams(pictureWidth, pictureHeight).apply {
                setMargins(CallPictureView.ROOM, CallPictureView.ROOM, 0, 0)
            })
        }
        val countdown = shot.countdown
        band.text = when {
            shot.secondsLeft != null -> context.getString(R.string.camera_recording, shot.secondsLeft)
            countdown == 0 -> context.getString(R.string.camera_taking)
            countdown != null ->
                context.getString(if (shot.video) R.string.camera_video_in else R.string.camera_photo_in, countdown)
            else -> context.getString(R.string.camera_soon)
        }
        bandColor.setColor(if (shot.secondsLeft != null || countdown == 0) 0xE6D32F3A.toInt() else 0xB3000000.toInt())
    }

    private fun liveView() = TextureView(context).apply {
        val view = this
        surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) = changed(object : CameraScreen {
                override val texture = st
                override suspend fun frame(width: Int, height: Int): Bitmap? = withContext(Dispatchers.Main.immediate) {
                    if (view.isAvailable && view.isShown) view.getBitmap(width, height) else null
                }
            })

            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                if (live === view) changed(null)
                return true
            }

            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) = Unit
            override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
        }
    }

    companion object {
        private const val BAND_WIDTH = 270
        private const val BAND_HEIGHT = 34
        private const val BAND_TOP = 6

        /** Width of the live picture for this height. */
        fun widthFor(height: Int) = height * Lens.WIDTH / Lens.HEIGHT
    }
}
