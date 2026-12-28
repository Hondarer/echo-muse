package jp.nuits.echomuse.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.TextureView
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import jp.nuits.echomuse.R
import jp.nuits.echomuse.service.CameraScreen
import jp.nuits.echomuse.service.CameraShot
import jp.nuits.echomuse.service.Lens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The live picture of the camera with the same shadow as other pictures, and to its right a panel that tells what is
 * going on. A tap stops the camera. The view starts [CallPictureView.ROOM] to the left of the picture and above it.
 */
@SuppressLint("ViewConstructor")
internal class CallCameraView(
    context: Context,
    private val pictureHeight: Int,
    private val changed: (CameraScreen?) -> Unit,
    stop: () -> Unit,
) : FrameLayout(context) {
    private val pictureWidth = widthFor(pictureHeight)
    private val shadow = CallPictureView.shadowPaint()
    private val title = line(20f)
    private val number = line(64f)
    private val panelColor = GradientDrawable().apply { cornerRadius = 20f }
    private val panel = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(0, 12, 0, 12)
        background = panelColor
        addView(title)
        addView(number)
        addView(line(16f).apply { setText(R.string.camera_cancel) })
    }
    private var live: TextureView? = null
    private var shown: CameraShot? = null

    init {
        visibility = View.GONE
        contentDescription = context.getString(R.string.cd_camera)
        setWillNotDraw(false)
        addView(panel, LayoutParams(PANEL_WIDTH, LayoutParams.WRAP_CONTENT).apply {
            setMargins(CallPictureView.ROOM + pictureWidth + PANEL_GAP, CallPictureView.ROOM, 0, 0)
        })
        setOnClickListener { stop() }
    }

    private fun line(size: Float) = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_PX, size)
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        maxLines = 1
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val room = CallPictureView.ROOM.toFloat()
        canvas.drawRect(room, room, room + pictureWidth, room + pictureHeight, shadow)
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
        val recording = shot.secondsLeft != null
        title.setText(
            when {
                recording -> R.string.camera_recording
                shot.countdown == 0 -> R.string.camera_taking
                shot.video -> R.string.camera_before_video
                else -> R.string.camera_before_photo
            },
        )
        number.text = when {
            recording -> shot.secondsLeft.toString()
            shot.countdown == null -> "…"
            shot.countdown == 0 -> "●"
            else -> shot.countdown.toString()
        }
        panelColor.setColor(if (recording || shot.countdown == 0) 0xE6D32F3A.toInt() else 0xB3000000.toInt())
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
        private const val PANEL_WIDTH = 110
        private const val PANEL_GAP = 16

        /** Width of the whole view for a live picture of this height. */
        fun fullWidthFor(height: Int) = CallPictureView.ROOM + widthFor(height) + PANEL_GAP + PANEL_WIDTH

        /** Width of the live picture for this height. */
        fun widthFor(height: Int) = height * Lens.WIDTH / Lens.HEIGHT
    }
}
