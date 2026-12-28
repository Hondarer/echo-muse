package jp.nuits.echomuse.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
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

/** The live picture of the camera, with a label that tells what is going on. A tap stops the camera. */
@SuppressLint("ViewConstructor")
internal class CallCameraView(
    context: Context,
    private val changed: (CameraScreen?) -> Unit,
    stop: () -> Unit,
) : FrameLayout(context) {
    private val status = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_PX, 22f)
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(Color.WHITE)
        setPadding(18, 8, 18, 8)
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private var live: TextureView? = null
    private var shown: CameraShot? = null

    init {
        visibility = View.GONE
        contentDescription = context.getString(R.string.cd_camera)
        setBackgroundColor(Color.BLACK)
        addView(status, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START).apply {
            setMargins(14, 14, 14, 0)
        })
        setOnClickListener { stop() }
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
        if (live == null) live = liveView().also { addView(it, 0, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)) }
        val left = shot.secondsLeft
        status.text = when {
            left != null -> context.getString(R.string.camera_recording, left)
            shot.video -> context.getString(R.string.camera_before_video)
            else -> context.getString(R.string.camera_before_photo)
        }
        status.background = GradientDrawable().apply {
            cornerRadius = 20f
            setColor(if (left != null) 0xE6D32F3A.toInt() else 0xB3000000.toInt())
        }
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
        /** Width of the live picture for this height. */
        fun widthFor(height: Int) = height * Lens.WIDTH / Lens.HEIGHT
    }
}
