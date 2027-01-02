package jp.nuits.echomuse.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import jp.nuits.echomuse.R
import jp.nuits.echomuse.phone.CallerCheck
import jp.nuits.echomuse.phone.CallerNumber
import jp.nuits.echomuse.phone.Dial
import jp.nuits.echomuse.phone.DialActions
import jp.nuits.echomuse.phone.DialNumber
import jp.nuits.echomuse.phone.KanaIndex
import jp.nuits.echomuse.phone.NumberOrigin
import jp.nuits.echomuse.phone.PastCall
import jp.nuits.echomuse.phone.PhoneContact
import jp.nuits.echomuse.service.MusePictures
import jp.nuits.echomuse.service.ScrolledPicture
import jp.nuits.echomuse.service.ScrolledRows
import jp.nuits.echomuse.ui.ContactPhoto.Companion.besides
import jp.nuits.echomuse.ui.DisasterPanel.Companion.arrow
import jp.nuits.echomuse.ui.DisasterPanel.Companion.backButton
import jp.nuits.echomuse.ui.DisasterPanel.Companion.centered
import jp.nuits.echomuse.ui.DisasterPanel.Companion.text
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Calls somebody with the iPhone. It covers the card that led to it, which is still there afterwards. Whatever the way here, only a [HoldButton] calls.
 * When the call begins, the [PhoneCard] takes its place.
 */
@SuppressLint("ViewConstructor")
internal class DialCard(
    context: Context, private val actions: () -> DialActions?,
    /** Its pages move like the cards of the standby screen. In a call with Muse, all cards change at once. */
    private val slides: Boolean = true,
    private val close: () -> Unit,
) : FrameLayout(context), OnGlass {
    private enum class Page { KEYPAD, CONTACTS, CONFIRM }

    private val raised = Raised()
    private val area = RectF()

    private val keypad = page()
    private val confirm = page()
    private val contacts = CallPictureView(context).apply { open = ::openContact }
    override var glass = CardGlass()
        set(value) {
            field = value
            value.back(contacts)
        }
    override var bare = false
        set(value) {
            field = value
            invalidate()
        }

    private val typed = title(30, align = Gravity.START).apply { ellipsize = TextUtils.TruncateAt.START }
    private val match = title(21, SECONDARY, bold = false)
    private val keypadHint = title(19, ORANGE).apply { maxLines = 2 }
    private val keypadNext = button(26, context.getString(R.string.dial_next)) { confirmTyped() }

    private val photo = ContactPhoto(context)
    /** Whom the [photo] was asked for. */
    private var pictured: Dial.To? = null
    private val who = title(48)
    private val under = title(27, SECONDARY, bold = false)
    private val country = title(24, align = Gravity.END)
    private val verdict = title(24)
    private val detail = title(20, SECONDARY, bold = false)
    private val confirmCall = HoldButton(context, context.getString(R.string.dial_hold)) { to?.let { call(it.number) } }
    private val confirmHint = title(19, ORANGE)

    private var dial: Dial? = null
    private var page = Page.KEYPAD
    private val slide = CardSlide { invalidate() }
    /** From one page back to the one before it. From the [first] one, the view around this card leads back. */
    private val swipe = Swipe(context, { _, _ -> hold() }, slide::drag, slide::release)
    /** The user went back from it, so it did not close by itself. */
    var left = false
        private set
    private var number = ""
    private var to: Dial.To? = null
    /** The number is from the keypad and not from the contacts. */
    private var entered = false
    private var check: CallerCheck? = null
    private var stopCheck = {}
    private var people = emptyList<PhoneContact>()
    /** It was asked for and has not begun yet, or [failed]. */
    private var asked = false
    private var failed = false
    private val giveUp = Runnable { asked = false; failed = true; render() }
    private val leave = Runnable { close() }
    /** The iPhone can come and go. */
    private val look: Runnable = Runnable { render(); again() }

    init {
        setPadding(ROOM, ROOM, ROOM, ROOM)
        clipToPadding = false
        clipChildren = false
        setWillNotDraw(false)
        visibility = GONE
        contacts.contentDescription = context.getString(R.string.dial_contacts)
        addView(contacts, LayoutParams(MusePictures.WIDTH + 2 * ROOM, MusePictures.HEIGHT + 2 * ROOM).apply { leftMargin = -ROOM; topMargin = -ROOM })

        heading(keypad)
        keypad.put(View(context).apply { background = fill(DisasterPanel.TILE, 12f) }, 20, 78, 310, 62)
        keypad.put(typed, 34, 84, 226, 50)
        keypad.put(button(26, "⌫") { type(number.dropLast(1)) }.apply {
            contentDescription = context.getString(R.string.dial_erase)
            background = null
            setOnLongClickListener { type(""); true }
        }, 262, 78, 68, 62)
        keypad.put(match, 20, 146, 310, 50)
        keypad.put(keypadHint, 20, 144, 310, 54)
        keypad.put(button(22, context.getString(R.string.dial_find)) { openContacts() }, 20, 204, 310, 50)
        keypad.put(keypadNext, 20, 270, 310, 66)
        KEYS.forEachIndexed { i, key ->
            // The + of a number abroad is on the 0, as on the iPhone.
            val view = button(32, key.toString()) { type(number + key) }
            if (key == '0') view.setOnLongClickListener { if (number.isEmpty()) type("+"); true }
            keypad.put(view, 372 + i % 3 * 118, 28 + i / 3 * 80, 106, 68)
        }

        heading(confirm)
        confirm.put(photo, PHOTO_X, 80, PHOTO, PHOTO)
        confirm.addView(who)
        confirm.addView(under)
        confirm.put(country, 360, 14, 360, 40)
        confirm.put(verdict, 20, 176, 700, 36)
        confirm.addView(detail)
        confirm.put(confirmCall, 210, 256, 320, 66)
        confirm.put(confirmHint, 20, 328, 700, 28)
    }

    private fun heading(page: FrameLayout) {
        page.put(BackButton(context, onCard = true) { back() }, 0, 0, BackButton.WIDTH, BackButton.HEIGHT)
        page.put(title(DisasterPanel.TITLE.toInt(), align = Gravity.START).apply { setText(R.string.dial_title) }, DisasterPanel.HEAD.toInt(), 14, 270, 40)
    }

    /** Null closes it. */
    fun show(new: Dial?) {
        if (new === dial) return
        dial = new
        slide.settle()
        left = false
        removeCallbacks(giveUp)
        asked = false
        failed = false
        number = ""
        people = emptyList()
        contacts.setImageDrawable(null)
        to = new as? Dial.To
        visibility = if (new == null) GONE else VISIBLE
        if (new == null) lookUp()
        if (new != null) open(if (to == null) Page.KEYPAD else Page.CONFIRM, moves = false)
        again()
        stay()
    }

    /** The user goes back. Returns false if there is nothing to go back from. */
    fun back(): Boolean {
        if (visibility != VISIBLE) return false
        failed = false
        before?.let { open(it) } ?: leave()
        return true
    }

    private fun open(next: Page, moves: Boolean = slides) {
        slide.settle()
        val before = page
        turn(next)
        if (moves && next != before) slide.start(view(before), view(next), next > before, ::render)
        render()
    }

    private fun turn(next: Page) {
        page = next
        failed = false
        confirmCall.arm()
        lookUp()
    }

    /** Only for the number of somebody who is not in the contacts. */
    private fun lookUp() {
        findPhoto()
        stopCheck()
        stopCheck = {}
        check = null
        val one = to?.takeIf { dial != null && page == Page.CONFIRM && it.name.isEmpty() } ?: return
        stopCheck = actions()?.check(one.number) { if (to === one) { check = it; render() } } ?: {}
    }

    private fun findPhoto() {
        val one = to?.takeIf { dial != null && it.name.isNotEmpty() }
        if (one === pictured) return
        pictured = one
        photo.photo = null
        if (one != null) actions()?.photo(one.number) { if (pictured === one) { photo.photo = it; render() } }
    }

    private fun confirmTyped() {
        if (!can(number)) return
        to = Dial.To(match.text.toString(), number)
        entered = true
        open(Page.CONFIRM)
    }

    /** The page that the arrow leads to, or null if it closes the card. */
    private val before get() = when {
        page == Page.CONTACTS -> Page.KEYPAD
        page == Page.CONFIRM && dial == Dial.Keypad -> if (entered) Page.KEYPAD else Page.CONTACTS
        else -> null
    }
    val first get() = before == null

    private fun hold(): Boolean {
        val next = before ?: return false
        slide.hold(view(page), view(next), forward = false) {
            if (it) turn(next)
            render()
        }
        return true
    }

    /** The user went back from the first page. */
    fun leave() {
        left = true
        close()
    }

    private fun view(page: Page) = when (page) {
        Page.KEYPAD -> keypad
        Page.CONTACTS -> contacts
        Page.CONFIRM -> confirm
    }

    private fun type(new: String) {
        if (new.length > MAX_DIGITS) return
        number = new
        failed = false
        match.text = ""
        render()
        if (DialNumber.of(new).isNotEmpty()) actions()?.name(new) {
            if (number != new) return@name
            match.text = it
            // The user was faster.
            val one = to
            if (page == Page.CONFIRM && entered && one?.number == new && one.name != it) {
                to = one.copy(name = it)
                lookUp()
                render()
            }
        }
    }

    private fun openContacts() {
        open(Page.CONTACTS)
        if (contacts.drawable != null) return
        contacts.setImageDrawable(list(null))
        val opened = dial
        actions()?.contacts {
            if (dial !== opened) return@contacts
            people = it.filter { one -> DialNumber.of(one.number).isNotEmpty() }
            contacts.setImageDrawable(list(people))
        }
    }

    private fun openContact(view: String) {
        if (view == BACK) { back(); return }
        val at = view.drop(1).toIntOrNull() ?: return
        if (view[0] == 'r') (contacts.drawable as? ScrolledPicture)?.scrollTo(at * ROW) else people.getOrNull(at)?.let {
            to = Dial.To(it.name, it.number)
            entered = false
            open(Page.CONFIRM)
        }
    }

    private fun call(number: String) {
        failed = actions()?.dial(number) != true
        asked = !failed
        if (asked) postDelayed(giveUp, GIVE_UP_MS)
        render()
    }

    private fun render() {
        // The one before leaves for a moment.
        for (one in Page.entries) view(one).let { it.visibility = if (one == page || it === slide.old || it === slide.new) VISIBLE else GONE }
        invalidate()
        if (page == Page.KEYPAD) {
            typed.text = number
            val hint = hint(number)
            keypadHint.text = hint
            match.visibility = if (hint.isEmpty()) VISIBLE else GONE
            keypadNext.isEnabled = can(number)
            keypadNext.alpha = if (keypadNext.isEnabled) 1f else 0.4f
        } else if (page == Page.CONFIRM) to?.let {
            val shown = CallerNumber.of(it.number).ifEmpty { it.number }
            who.text = it.name.ifEmpty { shown }
            val service = NumberOrigin.of(it.number).service(resources)
            under.text = when {
                // The contacts are right, but Muse may have taken the number for somebody else.
                it.name.isNotEmpty() -> if (it.said.isEmpty() || same(it.name, it.said)) shown else "$shown  (${context.getString(R.string.dial_said, it.said)})"
                // A name that this device knows itself needs no second one.
                it.said.isNotEmpty() && !(service.isNotEmpty() && same(service, it.said)) -> context.getString(R.string.dial_said, it.said)
                else -> it.past?.let(::past).orEmpty()
            }
            val from = NumberOrigin.of(it.number).country(resources)
            country.text = from
            country.setTextColor(if (it.name.isEmpty()) ORANGE else Color.WHITE)
            val about = check?.takeIf { _ -> it.name.isEmpty() }
            verdict.text = about?.verdict.orEmpty()
            verdict.setTextColor(when (about?.tone) {
                CallerCheck.Tone.KNOWN -> MINT
                CallerCheck.Tone.WARNING -> ORANGE
                else -> Color.WHITE
            })
            detail.text = if (it.name.isEmpty()) about?.detail.orEmpty() else it.past?.let(::past).orEmpty()
            arrange()
            confirmCall.isEnabled = can(it.number)
            val hint = hint(it.number)
            confirmHint.text = hint.ifEmpty { if (from.isEmpty()) "" else context.getString(R.string.dial_costs) }
            confirmHint.setTextColor(if (hint.isEmpty()) SECONDARY else ORANGE)
        }
    }

    /** The lines stand across the card, or next to the photo at its middle. */
    private fun arrange() {
        val beside = photo.photo != null
        val x = if (beside) PHOTO_X + PHOTO + 28 else 20
        val top = if (beside && detail.text.isEmpty()) 98 else 76
        for ((line, y, h) in listOf(Triple(who, top, 62), Triple(under, top + 64, 36), Triple(detail, if (beside) top + 104 else 212, 30))) {
            line.besides(beside)
            line.layoutParams = LayoutParams(720 - x, h).apply { leftMargin = x; topMargin = y }
        }
    }

    private fun same(name: String, said: String): Boolean {
        val (one, other) = listOf(name, said).map { KanaIndex.hiragana(it).filterNot(Char::isWhitespace).lowercase() }
        return one in other || other in one
    }

    private fun can(number: String) = !asked && DialNumber.of(number).isNotEmpty() && !DialNumber.emergency(number) && actions()?.ready == true

    private fun hint(number: String) = when {
        asked -> R.string.dial_asked
        DialNumber.emergency(number) -> R.string.dial_emergency
        actions()?.ready != true -> R.string.iphone_not_connected
        failed -> R.string.dial_failed
        else -> 0
    }.let { if (it == 0) "" else context.getString(it) }

    private fun past(call: PastCall): String {
        val time = call.time.atZone(ZoneId.systemDefault())
        val day = if (time.toLocalDate() == LocalDate.now()) context.getString(R.string.dial_today, TIME.format(time)) else DAY.format(time)
        return context.getString(when (call.kind) {
            PastCall.Kind.MISSED -> R.string.dial_past_missed
            PastCall.Kind.INCOMING -> R.string.dial_past_incoming
            PastCall.Kind.OUTGOING -> R.string.dial_past_outgoing
        }, day)
    }

    /** Null while they are read. */
    private fun list(all: List<PhoneContact>?) = with(DisasterPanel) {
        val bitmap = Bitmap.createBitmap(MusePictures.WIDTH, MusePictures.HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.backButton(BACK_X, BACK_Y)
        canvas.text(context.getString(R.string.dial_contacts), HEAD, 44f, TITLE, bold = true)
        val parts = mutableListOf(DevicePanel.ARROW to BACK)
        if (all != null && KanaIndex.useful(all)) (KanaIndex.ROWS.map { it.toString() } + context.getString(R.string.dial_others)).forEachIndexed { i, kana ->
            val box = RectF(180f + i * 49.5f, 12f, 180f + i * 49.5f + 45, 54f)
            // Without anybody there, it leads to the next one.
            val first = all.indexOfFirst { (KanaIndex.of(it) ?: KanaIndex.ROWS.size) >= i }.takeIf { it >= 0 } ?: all.lastIndex
            canvas.drawRoundRect(box, 10f, 10f, fill(BUTTON))
            canvas.centered(kana, box.centerX(), 41f, 21f, Color.WHITE)
            parts += box to "r$first"
        }
        if (all.isNullOrEmpty()) canvas.text(context.getString(if (all == null) R.string.dial_reading else R.string.dial_no_contacts), EDGE, 100f, 21f, SOFT, maxWidth = WIDTH - 2 * EDGE)
        val tile = RectF(EDGE, 0f, WIDTH - EDGE, ROW - 6)
        val rows = if (all.isNullOrEmpty()) null else ScrolledRows(all.size, ROW, 6f, 62f, HEIGHT - 12f, open = { i, _ -> "c$i" }) {
            val one = all[it]
            drawRoundRect(tile, 12f, 12f, fill(TILE))
            text(one.name, tile.left + 18, 31f, 21f, bold = true, maxWidth = 620f)
            text("${one.label}  ${CallerNumber.of(one.number).ifEmpty { one.number }}".trim(), tile.left + 18, 61f, 18f, SOFT, maxWidth = 620f)
            arrow(tile.right - 25, tile.centerY(), true, Color.WHITE)
        }
        bitmap.density = Bitmap.DENSITY_NONE
        ContactList(context, bitmap, parts, rows)
    }

    private class ContactList(context: Context, bitmap: Bitmap, parts: List<Pair<RectF, String>>, rows: ScrolledRows?) : ScrolledPicture(context.resources, bitmap, parts, rows) {
        /** It is only on this card, so Muse never asks. */
        override fun facts(japanese: Boolean): JSONObject = JSONObject().put("type", "iphone")
    }

    private fun again() {
        removeCallbacks(look)
        if (dial != null && isAttachedToWindow) postDelayed(look, LOOK_MS)
    }

    /** Nobody should find a number here later. */
    private fun stay() {
        removeCallbacks(leave)
        if (dial != null) postDelayed(leave, LEAVE_MS)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        stay()
        if (event.actionMasked == MotionEvent.ACTION_DOWN) slide.settle()
        return super.dispatchTouchEvent(event)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        again()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(look)
        stopCheck()
        super.onDetachedFromWindow()
    }

    private fun page() = FrameLayout(context).also { addView(it, LayoutParams(MusePictures.WIDTH, MusePictures.HEIGHT)) }

    private fun title(size: Int, color: Int = Color.WHITE, bold: Boolean = true, align: Int = Gravity.CENTER_HORIZONTAL) = context.text(size, bold, color).apply {
        gravity = align or Gravity.CENTER_VERTICAL
        setAutoSizeTextTypeUniformWithConfiguration(size * 6 / 10, size, 1, TypedValue.COMPLEX_UNIT_PX)
    }

    private fun button(size: Int, name: String, action: () -> Unit): TextView = context.text(size, true).apply {
        gravity = Gravity.CENTER
        text = name
        background = fill(DisasterPanel.BUTTON, 12f)
        setOnClickListener { action() }
    }

    private fun FrameLayout.put(view: View, x: Int, y: Int, w: Int, h: Int) = addView(view, LayoutParams(w, h).apply { leftMargin = x; topMargin = y })

    override fun onDraw(canvas: Canvas) {
        // The list has its own shadow.
        if (page == Page.CONTACTS && !slide.running) return
        val edge = ROOM.toFloat()
        area.set(edge, edge, width - edge, height - edge)
        if (!bare) {
            raised.shadow(canvas, area)
            glass.draw(canvas, area)
        }
        raised.light(canvas, area)
    }

    /** Nothing behind it should get a touch. */
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        swipe.touch(event)
        return true
    }

    override fun onInterceptTouchEvent(event: MotionEvent) = swipe.intercept(event)

    companion object {
        /** Around the card, for its shadow. */
        const val ROOM = CallPictureView.ROOM
        private const val KEYS = "123456789*0#"
        private const val PHOTO_X = 60
        private const val PHOTO = 144
        private const val MAX_DIGITS = 24
        private const val ROW = 82f
        private const val BACK = "back"
        private const val LOOK_MS = 1_000L
        private const val LEAVE_MS = 60_000L
        /** The iPhone tells of the call within a moment. */
        const val GIVE_UP_MS = 10_000L
        private const val ORANGE = 0xFFFFB454.toInt()
        private val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
        private val DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("M/d HH:mm")
    }
}
