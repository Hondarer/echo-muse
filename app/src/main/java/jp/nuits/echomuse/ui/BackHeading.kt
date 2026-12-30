package jp.nuits.echomuse.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import jp.nuits.echomuse.R

/** The round back button of the cards as a view. It has the size [WIDTH] x [HEIGHT], and the button is where it is in the corner of a card. */
@SuppressLint("ViewConstructor")
internal class BackButton(context: Context, name: Int = R.string.cd_back, back: () -> Unit) : View(context) {
    init {
        contentDescription = context.getString(name)
        setOnClickListener { back() }
    }

    override fun onDraw(canvas: Canvas) = with(DisasterPanel) { canvas.backButton(DisasterPanel.BACK_X, DisasterPanel.BACK_Y) }

    companion object {
        const val WIDTH = 72
        const val HEIGHT = 68
    }
}

/** The back button and the title of a whole screen, as in a card. The button begins where the panels below it do. */
internal fun FrameLayout.backHeading(title: TextView, back: BackButton, room: Int = 700) {
    fun place(view: View, x: Int, y: Int, w: Int, h: Int) = addView(view, FrameLayout.LayoutParams(w, h).apply { leftMargin = x; topMargin = y })
    place(back, -3, 4, BackButton.WIDTH, BackButton.HEIGHT)
    place(title.apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL; isFallbackLineSpacing = false }, DisasterPanel.HEAD.toInt() - 3, 19, room, 40)
}
