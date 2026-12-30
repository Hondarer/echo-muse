package jp.nuits.echomuse.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import jp.nuits.echomuse.R
import jp.nuits.echomuse.service.CardKind

/** Chooses the cards of the standby screen by the titles that they have. Below each summary are the cards that it leads to. */
@SuppressLint("ViewConstructor")
internal class CardPicker(context: Context, private val choose: (CardKind, Boolean) -> Unit) : FrameLayout(context) {
    private val switches = mutableMapOf<CardKind, Switch>()
    private val scroll = ScrollView(context).apply {
        isScrollbarFadingEnabled = false
        scrollBarSize = 6
        scrollBarStyle = View.SCROLLBARS_OUTSIDE_OVERLAY
        verticalScrollbarThumbDrawable = fill(0xFF7389A9.toInt(), 3f)
    }

    init {
        visibility = View.GONE
        isClickable = true
        setBackgroundColor(0xFF0B1123.toInt())
        backHeading(context.text(DisasterPanel.TITLE.toInt(), true).apply { text = context.getString(R.string.settings_row_cards_kinds) }, BackButton(context) { visibility = View.GONE })
        val content = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(20, 8, 18, 14) }
        for (group in CardKind.entries.groupBy { it.root }.values) {
            val panel = Panel(group)
            content.addView(panel, LinearLayout.LayoutParams(MATCH_PARENT, 12 + group.size * ROW).apply { if (content.childCount > 0) topMargin = 10 })
        }
        scroll.addView(content, MATCH_PARENT, WRAP_CONTENT)
        addView(scroll, LayoutParams(MATCH_PARENT, MATCH_PARENT).apply { topMargin = 68 })
    }

    private inner class Panel(private val rows: List<CardKind>) : FrameLayout(context) {
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF6F86B5.toInt(); strokeWidth = 2f }

        init {
            background = fill(0xFF253555.toInt(), 22f)
            rows.forEachIndexed { i, row ->
                val y = 6 + i * ROW
                val top = row.level == 0
                val x = if (top) 20 else 28 + row.level * 36
                place(context.text(if (top) 23 else 21, top, if (top) MINT else Color.WHITE).apply {
                    text = context.getString(row.title)
                    maxLines = 1
                    gravity = Gravity.CENTER_VERTICAL
                    if (top) {
                        compoundDrawablePadding = 12
                        setCompoundDrawables(context.getDrawable(row.icon)!!.mutate().apply { setTint(MINT); setBounds(0, 0, 32, 32) }, null, null, null)
                    }
                }, x, y, 400 - x, ROW)
                place(context.text(17, color = SECONDARY).apply { text = context.getString(row.shown); maxLines = 1; gravity = Gravity.CENTER_VERTICAL }, 400, y, 410, ROW)
                val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
                val switch = Switch(context).apply {
                    contentDescription = context.getString(row.title)
                    thumbTintList = ColorStateList(states, intArrayOf(MINT, Color.LTGRAY))
                    trackTintList = ColorStateList(states, intArrayOf(0xFF338881.toInt(), 0xFF65718B.toInt()))
                    switchMinWidth = 70
                    setOnClickListener { choose(row, isChecked) }
                }
                switches[row] = switch
                // The whole row takes the touch.
                place(View(context).apply { setOnClickListener { switch.performClick() } }, 0, y, 812, ROW)
                place(switch, 812, y, 80, ROW)
            }
        }

        private fun place(view: View, x: Int, y: Int, w: Int, h: Int) = addView(view, LayoutParams(w, h).apply { leftMargin = x; topMargin = y })

        /** Lines from each card down to those below it. */
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            rows.forEachIndexed { i, row ->
                if (row.level == 0) return@forEachIndexed
                val x = row.level * 36f
                val y = 6f + i * ROW + ROW / 2
                canvas.drawLine(x, y, x + 20, y, line)
                val above = (i - 1 downTo 0).first { rows[it].level <= row.level }
                val from = if (rows[above].level < row.level) 6f + above * ROW + ROW / 2 + 16 else 6f + above * ROW + ROW / 2
                canvas.drawLine(x, from, x, y + 1, line)
            }
        }
    }

    fun open() {
        scroll.scrollTo(0, 0)
        visibility = View.VISIBLE
    }

    fun show(kinds: Set<CardKind>) = switches.forEach { (kind, switch) -> switch.isChecked = kind in kinds }

    private companion object {
        const val ROW = 50
    }
}
