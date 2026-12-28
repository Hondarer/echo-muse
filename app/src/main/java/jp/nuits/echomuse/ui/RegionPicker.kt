package jp.nuits.echomuse.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import jp.nuits.echomuse.R
import jp.nuits.echomuse.service.EchoMuseRuntime
import jp.nuits.echomuse.service.PostalCodes
import jp.nuits.echomuse.service.Region
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.IOException

/** Chooses the region of the weather by postal code. */
@SuppressLint("ViewConstructor", "SetTextI18n")
internal class RegionPicker(context: Context, private val scope: CoroutineScope) : FrameLayout(context) {
    private var digits = ""
    private var search: Job? = null
    private var chosen: Region? = null
    private var failed = false

    private val boxes = List(PostalCodes.LENGTH) { context.text(34).apply { gravity = Gravity.CENTER } }
    private val message = context.text(21, color = SECONDARY).apply {
        maxLines = 4
        setLineSpacing(6f, 1f)
    }
    private val choices = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val confirm = context.text(24, true).apply {
        gravity = Gravity.CENTER
        setOnClickListener { if (failed) find() else chosen?.let(::use) }
    }

    init {
        visibility = View.GONE
        isClickable = true
        setBackgroundColor(0xFF0B1123.toInt())
        place(key(R.drawable.ic_back, 14, context.getString(R.string.cd_back)) { visibility = View.GONE }.apply {
            background = fill(0xFF314161.toInt(), 27f)
        }, 40, 11, 54, 54)
        place(context.text(30, true).apply {
            text = context.getString(R.string.region_title)
            gravity = Gravity.CENTER_VERTICAL
        }, 112, 11, 700, 54)
        place(context.text(30).apply { text = "〒"; gravity = Gravity.CENTER_VERTICAL }, 40, 112, 42, 64)
        boxes.forEachIndexed { index, box -> place(box, 86 + index * 51 + (if (index < 3) 0 else 20), 112, 46, 64) }
        place(context.text(34, color = 0xFF7389A9.toInt()).apply { text = "-"; gravity = Gravity.CENTER }, 235, 112, 23, 64)
        place(message, 40, 200, 420, 122)
        place(ScrollView(context).apply { addView(choices, MATCH_PARENT, WRAP_CONTENT) }, 40, 232, 410, 144)
        place(confirm, 40, 384, 410, 72)
        for (i in 0 until 12) {
            val view = when (i) {
                9 -> textKey(context.getString(R.string.region_clear), 22) { change("") }
                10 -> textKey("0", 34) { type("0") }
                11 -> key(R.drawable.ic_delete, 24, context.getString(R.string.cd_region_delete)) { change(digits.dropLast(1)) }
                else -> textKey("${i + 1}", 34) { type("${i + 1}") }
            }
            view.background = fill(if (i == 9 || i == 11) 0xFF314161.toInt() else PANEL, 20f)
            place(view, 500 + i % 3 * 142, 84 + i / 3 * 96, 132, 86)
        }
    }

    private fun place(view: View, x: Int, y: Int, w: Int, h: Int) =
        addView(view, LayoutParams(w, h).apply { leftMargin = x; topMargin = y })

    private fun textKey(name: String, size: Int, action: () -> Unit) = context.text(size, size < 30).apply {
        text = name
        gravity = Gravity.CENTER
        setOnClickListener { action() }
    }

    private fun key(image: Int, padding: Int, name: String, action: () -> Unit) = ImageView(context).apply {
        setImageResource(image)
        setPadding(padding, padding, padding, padding)
        contentDescription = name
        setOnClickListener { action() }
    }

    fun open() {
        visibility = View.VISIBLE
        change("")
    }

    private fun type(digit: String) {
        if (digits.length < PostalCodes.LENGTH) change(digits + digit)
    }

    private fun change(newDigits: String) {
        digits = newDigits
        boxes.forEachIndexed { index, box ->
            box.text = digits.getOrNull(index)?.toString().orEmpty()
            box.background = fill(PANEL, 12f, if (index == digits.length) MINT else 0xFF415576.toInt(), 2)
        }
        search?.cancel()
        if (digits.length == PostalCodes.LENGTH) find() else show(R.string.region_hint)
    }

    private fun find() {
        val code = digits
        show(R.string.region_searching)
        search = scope.launch {
            val regions = try {
                EchoMuseRuntime.findRegions(code)
            } catch (_: IOException) {
                show(R.string.region_failed, warning = true, retry = true)
                return@launch
            }
            when (regions.size) {
                0 -> show(R.string.region_not_found, warning = true)
                else -> offer(regions)
            }
        }
    }

    private fun show(text: Int, warning: Boolean = false, retry: Boolean = false) {
        choices.removeAllViews()
        message.setText(text)
        message.setTextColor(if (warning) 0xFFFFCF87.toInt() else SECONDARY)
        chosen = null
        failed = retry
        updateConfirm()
    }

    /** Some postal codes belong to more than one city. */
    private fun offer(regions: List<Region>) {
        show(if (regions.size == 1) R.string.region_found else R.string.region_choose)
        if (regions.size == 1) {
            choices.addView(context.text(34, true).apply {
                maxLines = 2
                text = regions[0].fullName(isJapanese())
            })
            chosen = regions[0]
            updateConfirm()
            return
        }
        val buttons = mutableListOf<TextView>()
        regions.forEach { region ->
            val button = context.text(22, true).apply {
                text = region.fullName(isJapanese())
                gravity = Gravity.CENTER_VERTICAL
                setPadding(20, 0, 20, 0)
                background = fill(PANEL, 16f)
            }
            button.setOnClickListener {
                chosen = region
                buttons.forEach { other ->
                    other.background = fill(if (other === button) MINT else PANEL, 16f)
                    other.setTextColor(if (other === button) INK else Color.WHITE)
                }
                updateConfirm()
            }
            buttons += button
            choices.addView(button, LinearLayout.LayoutParams(MATCH_PARENT, 56).apply { bottomMargin = 8 })
        }
    }

    private fun updateConfirm() {
        val ready = failed || chosen != null
        confirm.setText(if (failed) R.string.region_retry else R.string.region_use)
        confirm.isEnabled = ready
        confirm.background = fill(if (ready) MINT else PANEL, 36f)
        confirm.setTextColor(if (ready) INK else 0xFF7389A9.toInt())
    }

    private fun use(region: Region) {
        EchoMuseRuntime.setWeatherRegion(region)
        visibility = View.GONE
    }

    private companion object {
        const val PANEL = 0xFF253555.toInt()
    }
}
