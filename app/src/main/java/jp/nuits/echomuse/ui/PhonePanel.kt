package jp.nuits.echomuse.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.TextView
import jp.nuits.echomuse.R
import jp.nuits.echomuse.phone.EchoPhone
import jp.nuits.echomuse.phone.PhoneCall

/** A call of the iPhone over the whole screen. A plain version to try calls with; pixels of the 960x480 panel. */
@SuppressLint("ViewConstructor")
internal class PhonePanel(context: Context, private val phone: () -> EchoPhone?) : FrameLayout(context) {
    private val state = text(28, 0xFF9AF4E3.toInt())
    private val name = text(64, Color.WHITE).apply { typeface = Typeface.DEFAULT_BOLD }
    private val number = text(32, 0xFFC8D2E6.toInt())
    private val left = button { call -> if (call.stage == PhoneCall.Stage.RINGING) phone()?.decline() else phone()?.mute(!call.muted) }
    private val middle = button { call -> if (call.soundHere) phone()?.moveToPhone() else phone()?.moveHere() }
    private val right = button { call -> if (call.stage == PhoneCall.Stage.RINGING) phone()?.answer() else phone()?.hangUp() }
    private val close = button { hide() }
    private var call: PhoneCall? = null
    /** The user closed the panel. It comes back with the next call. */
    private var hidden = false

    init {
        // The blue of the cards, in every state of a call. A darker one looked black on the device.
        setBackgroundColor(DisasterPanel.BACKGROUND)
        isClickable = true // Nothing below gets the touch.
        visibility = GONE
        place(state, 80, 50, 800, 40)
        place(name, 80, 110, 800, 90)
        place(number, 80, 210, 800, 48)
        place(left, 80, 330, 250, 96)
        place(middle, 355, 330, 250, 96)
        place(right, 630, 330, 250, 96)
        place(close, 820, 24, 120, 60)
        close.paint(context.getString(R.string.phone_hide), GREY)
    }

    fun hide() {
        hidden = true
        visibility = GONE
    }

    fun show(new: PhoneCall?) {
        if (new == call) return
        if (call == null) hidden = false
        call = new
        visibility = if (new == null || hidden) GONE else VISIBLE
        if (new == null) return
        val ringing = new.stage == PhoneCall.Stage.RINGING
        val talks = new.stage == PhoneCall.Stage.ACTIVE
        state.setText(when {
            ringing -> R.string.phone_ringing
            !talks -> R.string.phone_dialing
            new.soundHere -> R.string.phone_active
            else -> R.string.phone_on_iphone
        })
        name.text = new.name.ifEmpty { new.number }.ifEmpty { context.getString(R.string.phone_unknown) }
        number.text = if (new.name.isEmpty()) "" else new.number
        left.visibility = if (ringing || new.soundHere) VISIBLE else GONE
        if (ringing) left.paint(context.getString(R.string.phone_decline), RED)
        else left.paint(context.getString(if (new.muted) R.string.phone_unmute else R.string.phone_mute), if (new.muted) AMBER else GREY)
        middle.visibility = if (ringing) GONE else VISIBLE
        middle.paint(context.getString(if (new.soundHere) R.string.phone_to_iphone else R.string.phone_to_echo), GREY)
        if (ringing) right.paint(context.getString(R.string.phone_answer), GREEN)
        else right.paint(context.getString(R.string.phone_hang_up), RED)
    }

    private fun text(size: Int, color: Int) = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_PX, size.toFloat())
        setTextColor(color)
        gravity = Gravity.CENTER
        includeFontPadding = false
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
    }

    private fun button(action: (PhoneCall) -> Unit) = text(30, Color.WHITE).apply {
        setOnClickListener { call?.let(action) }
    }

    private fun TextView.paint(label: String, color: Int) {
        text = label
        background = GradientDrawable().apply { setColor(color); cornerRadius = 48f }
    }

    private fun place(view: TextView, x: Int, y: Int, w: Int, h: Int) =
        addView(view, LayoutParams(w, h).apply { leftMargin = x; topMargin = y })

    private companion object {
        const val GREEN = 0xFF2E9E5B.toInt()
        const val RED = 0xFFC9414B.toInt()
        const val GREY = 0xFF415576.toInt()
        const val AMBER = 0xFFB87A1E.toInt()
    }
}
