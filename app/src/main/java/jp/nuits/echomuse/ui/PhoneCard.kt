package jp.nuits.echomuse.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.media.AudioManager
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import jp.nuits.echomuse.R
import jp.nuits.echomuse.phone.CallerCheck
import jp.nuits.echomuse.phone.PhoneActions
import jp.nuits.echomuse.phone.PhoneCall
import jp.nuits.echomuse.phone.PhoneEnded
import jp.nuits.echomuse.service.MusePictures
import jp.nuits.echomuse.service.TrackProgress
import jp.nuits.echomuse.ui.ContactPhoto.Companion.besides

/**
 * A call of the iPhone in the size and place of the cards of the standby screen. It covers whatever is there, comes and goes at once,
 * and its buttons never move while a call is in the same state.
 */
@SuppressLint("ViewConstructor")
internal class PhoneCard(context: Context, private val actions: () -> PhoneActions?) : FrameLayout(context), OnGlass {
    private val raised = Raised()
    private val area = RectF()
    override var glass = CardGlass()
    override var bare = false
    private val audio = context.getSystemService(AudioManager::class.java)

    private val ringing = page()
    private val talking = page()
    private val keypad = page()
    private val over = page()

    private val country = context.text(26, true).apply { gravity = Gravity.CENTER }
    private val caller = title(54)
    private val below = title(28, bold = false)
    private val detail = title(20, bold = false)

    private val ringingPhoto = ContactPhoto(context)
    private val talkingPhoto = ContactPhoto(context)
    private val overPhoto = ContactPhoto(context)

    private val state = title(21, MINT, align = Gravity.START)
    private val time = title(26, bold = false, align = Gravity.END)
    private val other = title(50)
    private val under = title(26, bold = false)
    private val mute = button(22) { call -> actions()?.mute(!call.muted) }
    private val keys = button(22) { keypadOpen = true; render() }.also { it.setText(R.string.phone_keypad); it.background = fill(DisasterPanel.BUTTON, 12f) }
    private val volume = Volume()
    private val quieter = button(32) { turn(AudioManager.ADJUST_LOWER) }.apply { text = "−"; contentDescription = context.getString(R.string.phone_quieter) }
    private val louder = button(32) { turn(AudioManager.ADJUST_RAISE) }.apply { text = "+"; contentDescription = context.getString(R.string.phone_louder) }
    private val move = button(24) { call -> if (call.soundHere) actions()?.moveToPhone() else actions()?.moveHere() }.apply { background = fill(TALK, 33f) }

    private val keypadTime = title(26, bold = false, align = Gravity.END)
    private val keypadName = title(34)
    private val pressed = context.text(34, true).apply {
        gravity = Gravity.CENTER
        ellipsize = TextUtils.TruncateAt.START
        setPadding(14, 0, 14, 0)
        background = fill(DisasterPanel.TILE, 12f)
    }

    private val overTitle = title(24, MINT).apply { setText(R.string.phone_ended) }
    private val lastName = title(50)
    private val lasted = title(28, bold = false)

    private var call: PhoneCall? = null
    private var ended: PhoneEnded? = null
    private var check: CallerCheck? = null
    private var photo: Bitmap? = null
    private var keypadOpen = false
    private val slide = CardSlide {}
    /** From the keypad back to the call. */
    private val swipe = Swipe(context, { _, _ -> hold() }, slide::drag, slide::release)
    private val tick = Runnable { follow() }

    init {
        setPadding(ROOM, ROOM, ROOM, ROOM)
        clipToPadding = false
        setWillNotDraw(false)
        visibility = GONE

        ringing.put(title(21, MINT, align = Gravity.START).apply { setText(R.string.phone_ringing) }, 20, 16, 500, 32)
        ringing.put(ringingPhoto, PHOTO_X, 78, PHOTO, PHOTO)
        ringing.addView(country, LayoutParams(LayoutParams.WRAP_CONTENT, 42, Gravity.CENTER_HORIZONTAL).apply { topMargin = 52 })
        ringing.addView(caller)
        ringing.addView(below)
        ringing.addView(detail)
        ringing.put(button(27) { actions()?.decline() }.marked(R.string.phone_decline, RED, false), 83, 270, 265, 66)
        ringing.put(button(27) { actions()?.answer() }.marked(R.string.phone_answer, GREEN, true), 392, 270, 265, 66)

        talking.put(state, 20, 16, 500, 32)
        talking.put(time, 520, 16, 200, 32)
        talking.put(talkingPhoto, PHOTO_X, 58, 116, 116)
        talking.addView(other)
        talking.addView(under)
        talking.put(mute, 83, 192, 132, 56)
        talking.put(keys, 227, 192, 132, 56)
        talking.put(volume, 371, 192, 286, 56)
        talking.put(quieter, 371, 192, 64, 56)
        talking.put(louder, 593, 192, 64, 56)
        talking.put(move, 83, 270, 276, 66)
        talking.put(button(27) { actions()?.hangUp() }.apply { setText(R.string.phone_hang_up); background = fill(RED, 33f) }, 371, 270, 286, 66)

        keypad.put(BackButton(context, onCard = true) { back() }, 0, 0, BackButton.WIDTH, BackButton.HEIGHT)
        keypad.put(title(DisasterPanel.TITLE.toInt(), align = Gravity.START).apply { setText(R.string.phone_keypad) }, DisasterPanel.HEAD.toInt(), 14, 170, 40)
        keypad.put(keypadTime, 230, 14, 100, 40)
        keypad.put(keypadName, 20, 118, 310, 50)
        keypad.put(pressed, 20, 184, 310, 62)
        KEYS.forEachIndexed { i, key ->
            keypad.put(button(32) { press(key) }.apply { text = key.toString(); background = fill(DisasterPanel.BUTTON, 12f) },
                372 + i % 3 * 118, 28 + i / 3 * 80, 106, 68)
        }

        over.put(overPhoto, PHOTO_X, 86, PHOTO, PHOTO)
        for (line in listOf(overTitle, lastName, lasted)) over.addView(line)
    }

    /** Without a [new] call, [ended] is the one before it, for a moment. [check] tells more about a caller who is not in the contacts, and [photo] is of one who is. */
    fun show(new: PhoneCall?, ended: PhoneEnded? = null, check: CallerCheck? = null, photo: Bitmap? = null) {
        if (new == call && ended == this.ended && check == this.check && photo === this.photo) return
        val before = call
        if (new == null || new.stage == PhoneCall.Stage.RINGING || before == null || before.number != new.number) {
            slide.settle()
            keypadOpen = false
            pressed.text = ""
        }
        call = new
        this.ended = ended.takeIf { new == null }
        this.check = check
        this.photo = photo
        render()
    }

    /** The user goes back. Returns false if there is nothing to go back from. */
    fun back(): Boolean {
        if (visibility != VISIBLE || !keypadOpen) return false
        slide.settle()
        keypadOpen = false
        render()
        return true
    }

    private fun hold(): Boolean {
        if (!keypadOpen) return false
        slide.hold(keypad, talking, forward = false) {
            if (it) keypadOpen = false
            render()
        }
        return true
    }

    private fun render() {
        val now = call
        val last = ended
        visibility = if (now == null && last == null) GONE else VISIBLE
        val page = when {
            now == null -> over
            now.stage == PhoneCall.Stage.RINGING -> ringing
            keypadOpen -> keypad
            else -> talking
        }
        for (each in listOf(ringing, talking, keypad, over)) each.visibility = if (each === page || each === slide.old || each === slide.new) VISIBLE else GONE
        if (now == null) {
            if (last == null) return follow()
            overPhoto.photo = photo
            overTitle.line(PHOTO, 82, 40)
            lastName.line(PHOTO, 130, 70)
            lasted.line(PHOTO, 206, 44)
            lastName.text = named(last.name, last.number)
            lasted.text = context.getString(R.string.phone_length, TrackProgress.text(last.ms))
        } else if (page === ringing) {
            showCaller(now)
        } else {
            showTalk(now)
        }
        follow()
    }

    private fun named(name: String, number: String) = name.ifEmpty { number }.ifEmpty { context.getString(R.string.phone_unknown) }

    private fun showCaller(now: PhoneCall) {
        val about = check
        val from = about?.country.orEmpty()
        country.visibility = if (from.isEmpty()) GONE else VISIBLE
        country.text = from
        // Who is in the contacts may well call from abroad.
        country.setTextColor(if (about?.unusual == true && now.name.isEmpty()) ORANGE else Color.WHITE)
        ringingPhoto.photo = photo
        val beside = photo != null
        (country.layoutParams as LayoutParams).apply {
            gravity = if (beside) Gravity.START else Gravity.CENTER_HORIZONTAL
            leftMargin = if (beside) PHOTO_X + PHOTO + PHOTO_GAP else 0
            topMargin = if (beside) 70 else 52
        }
        val down = if (from.isEmpty()) 0 else if (beside) 22 else 32
        // Next to the photo, the two lines stand at its middle.
        caller.line(PHOTO, (if (beside) 100 else 66) + down, 66)
        below.line(PHOTO, (if (beside) 170 else 142) + down, 38)
        detail.at(20, 180 + down, 700, 30)
        caller.text = named(now.name, now.number)
        second(below, now)
        detail.text = if (now.name.isEmpty()) about?.detail.orEmpty() else ""
    }

    /** Below a name stands its number, and below a number what is known about it. */
    private fun second(line: TextView, now: PhoneCall) {
        val about = check.takeIf { now.name.isEmpty() }
        line.text = about?.verdict ?: if (now.name.isEmpty()) "" else now.number
        line.typeface = if (about != null) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        line.setTextColor(when (about?.tone) {
            CallerCheck.Tone.KNOWN -> MINT
            CallerCheck.Tone.WARNING -> ORANGE
            else -> SECONDARY
        })
    }

    private fun showTalk(now: PhoneCall) {
        state.setText(when {
            now.stage != PhoneCall.Stage.ACTIVE -> R.string.phone_dialing
            now.soundHere -> R.string.phone_active
            else -> R.string.phone_on_iphone
        })
        talkingPhoto.photo = photo
        other.line(116, 62, 66)
        under.line(116, 130, 36)
        other.text = named(now.name, now.number)
        keypadName.text = other.text
        second(under, now)
        // The microphone and the volume of this device only count while the sound is here.
        val muted = now.muted && now.soundHere
        mute.setText(if (muted) R.string.phone_muted else R.string.phone_mute)
        mute.contentDescription = context.getString(if (muted) R.string.phone_unmute else R.string.phone_mute)
        for (view in listOf(mute, quieter, louder)) {
            view.isEnabled = now.soundHere
            view.setTextColor(if (now.soundHere) Color.WHITE else DisasterPanel.OFF_ARROW)
            view.background = fill(if (!now.soundHere) DisasterPanel.OFF else if (view === mute && muted) AMBER else DisasterPanel.BUTTON, 12f)
        }
        volume.isEnabled = now.soundHere
        volume.background = fill(if (now.soundHere) DisasterPanel.TILE else DisasterPanel.OFF, 12f)
        move.setText(if (now.soundHere) R.string.phone_to_iphone else R.string.phone_to_echo)
    }

    /** The time of the call and its volume, which the keys of the device change too. */
    private fun follow() {
        removeCallbacks(tick)
        val now = call?.takeIf { it.stage != PhoneCall.Stage.RINGING } ?: return
        val elapsed = now.since?.let { maxOf(0L, System.nanoTime() / 1_000_000 - it) }
        time.text = elapsed?.let(TrackProgress::text).orEmpty()
        keypadTime.text = time.text
        volume.read()
        if (isAttachedToWindow) postDelayed(tick, 1000 - (elapsed ?: 0L) % 1000)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        follow()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(tick)
        super.onDetachedFromWindow()
    }

    private fun press(key: Char) {
        actions()?.press(key)
        pressed.text = if (pressed.text.isEmpty()) key.toString() else "${pressed.text} $key"
    }

    private fun turn(direction: Int) {
        try {
            audio?.adjustStreamVolume(AudioManager.STREAM_VOICE_CALL, direction, 0)
        } catch (_: SecurityException) {
            // Do Not Disturb
        }
        volume.read()
    }

    private inner class Volume : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; textSize = 16f }
        private var share = 0f

        fun read() {
            val least = audio?.getStreamMinVolume(AudioManager.STREAM_VOICE_CALL) ?: 0
            val most = audio?.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL) ?: 1
            val now = audio?.getStreamVolume(AudioManager.STREAM_VOICE_CALL) ?: 0
            val next = (now - least).toFloat() / (most - least).coerceAtLeast(1)
            if (next == share) return
            share = next
            invalidate()
        }

        override fun setEnabled(enabled: Boolean) {
            super.setEnabled(enabled)
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            paint.color = if (isEnabled) SECONDARY else DisasterPanel.OFF_ARROW
            canvas.drawText(context.getString(R.string.phone_volume), width / 2f, 21f, paint)
            paint.color = 0x40FFFFFF
            canvas.drawRoundRect(78f, 34f, width - 78f, 41f, 4f, 4f, paint)
            if (!isEnabled || share <= 0f) return
            paint.color = Color.WHITE
            canvas.drawRoundRect(78f, 34f, 78f + (width - 156f) * share, 41f, 4f, 4f, paint)
        }
    }

    /** A white cross or ring before the name of the button. */
    @SuppressLint("ViewConstructor")
    private class Marked(context: Context, private val name: String, private val ring: Boolean) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; strokeWidth = 5f; strokeCap = Paint.Cap.ROUND }
        private val font = context.text(27, true).paint

        override fun onDraw(canvas: Canvas) {
            val whole = MARK + font.measureText(name)
            val left = (width - whole) / 2
            val middle = height / 2f
            val x = left + 13
            paint.style = Paint.Style.STROKE
            if (ring) canvas.drawCircle(x, middle, 13f, paint)
            else {
                canvas.drawLine(x - 10, middle - 10, x + 10, middle + 10, paint)
                canvas.drawLine(x - 10, middle + 10, x + 10, middle - 10, paint)
            }
            font.color = Color.WHITE
            canvas.drawText(name, left + MARK, middle - (font.ascent() + font.descent()) / 2, font)
        }

        private companion object {
            const val MARK = 46f
        }
    }

    private fun page() = FrameLayout(context).also { addView(it, LayoutParams(MusePictures.WIDTH, MusePictures.HEIGHT)) }

    private fun title(size: Int, color: Int = Color.WHITE, bold: Boolean = true, align: Int = Gravity.CENTER_HORIZONTAL) = context.text(size, bold, color).apply {
        gravity = align or Gravity.CENTER_VERTICAL
        // A long name gets smaller before it is cut.
        setAutoSizeTextTypeUniformWithConfiguration(size * 6 / 10, size, 1, TypedValue.COMPLEX_UNIT_PX)
    }

    private fun button(size: Int, action: (PhoneCall) -> Unit) = context.text(size, true).apply {
        gravity = Gravity.CENTER
        setOnClickListener { call?.let(action) }
    }

    private fun TextView.marked(name: Int, color: Int, ring: Boolean): View {
        val press = this
        return Marked(context, context.getString(name), ring).apply {
            contentDescription = context.getString(name)
            background = fill(color, 33f)
            setOnClickListener { press.performClick() }
        }
    }

    private fun FrameLayout.put(view: View, x: Int, y: Int, w: Int, h: Int) = addView(view, LayoutParams(w, h).apply { leftMargin = x; topMargin = y })

    private fun View.at(x: Int, y: Int, w: Int, h: Int) { layoutParams = LayoutParams(w, h).apply { leftMargin = x; topMargin = y } }

    /** Across the card, or next to a photo that is [wide]. */
    private fun TextView.line(wide: Int, y: Int, h: Int) {
        besides(photo != null)
        val x = if (photo == null) 20 else PHOTO_X + wide + PHOTO_GAP
        at(x, y, 720 - x, h)
    }

    override fun onDraw(canvas: Canvas) {
        val edge = ROOM.toFloat()
        area.set(edge, edge, width - edge, height - edge)
        raised.shadow(canvas, area)
        glass.draw(canvas, area)
        raised.light(canvas, area)
    }

    /** What the user touches is always at its place. */
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) slide.settle()
        return super.dispatchTouchEvent(event)
    }

    override fun onInterceptTouchEvent(event: MotionEvent) = swipe.intercept(event)

    /** Nothing behind it should get a touch. */
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        swipe.touch(event)
        return true
    }

    companion object {
        /** Around the card, for its shadow. */
        const val ROOM = CallPictureView.ROOM
        /** Above the left end of the buttons. */
        private const val PHOTO_X = 83
        private const val PHOTO = 160
        private const val PHOTO_GAP = 28
        private const val KEYS = "123456789*0#"
        private const val GREEN = 0xFF2E9E5B.toInt()
        private const val RED = 0xFFC9414B.toInt()
        private const val AMBER = 0xFFB87A1E.toInt()
        private const val ORANGE = 0xFFFFB454.toInt()
        /** Of the button that starts a talk with Muse. */
        const val TALK = 0xFF117A6B.toInt()
    }
}
