package jp.nuits.echomuse.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.view.View
import jp.nuits.echomuse.service.CallPhase
import jp.nuits.echomuse.service.ErrorSeverity
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/** Colors the double ring around Muse with the call phase. On the standby screen it shows problems, notices, and music. */
internal class MuseRingView(context: Context, private val rim: Int, margin: Int = MARGIN) : View(context) {
    private val outer = (margin - rim).toFloat()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val bounds = RectF()
    private var problem = ErrorSeverity.NONE
    private var phase = CallPhase.IDLE
    private var phaseStart = 0L
    private var countdownEnd = 0L
    private var muted = false
    private var notice = false
    /** The color of a waiting notice. */
    internal var noticeColor = COUNTDOWN
        private set
    var music = false
        private set
    private var glow = 0f
    private var glowAt = 0L

    /** How loud Muse's voice or the music is from 0 to 1, or null if that is unknown. */
    var level: () -> Float? = { null }

    fun showProblem(severity: ErrorSeverity) {
        if (problem == severity) return
        problem = severity
        invalidate()
    }

    /** Fades slowly in and out while a notice of Muse waits. [quiet] makes it gray. */
    fun showNotice(waiting: Boolean, quiet: Boolean) {
        noticeColor = if (quiet) GRAY else COUNTDOWN
        if (notice == waiting) return
        notice = waiting
        phaseStart = SystemClock.uptimeMillis()
        invalidate()
    }

    /** Lights up with the loudness of the music. */
    fun showMusic(playing: Boolean) {
        if (music == playing) return
        music = playing
        invalidate()
    }

    /** [micOff] makes the ring gray while Muse waits for the user. */
    fun showCall(newPhase: CallPhase, hangupSeconds: Int, micOff: Boolean) {
        if (muted != micOff) {
            muted = micOff
            invalidate()
        }
        if (phase != newPhase) {
            phase = newPhase
            phaseStart = SystemClock.uptimeMillis()
            invalidate()
        }
        val counting = newPhase == CallPhase.LISTENING && hangupSeconds > 0
        if (counting != (countdownEnd != 0L)) {
            countdownEnd = if (counting) SystemClock.uptimeMillis() + hangupSeconds * 1000L else 0L
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        when (problem) {
            ErrorSeverity.NONE -> {}
            ErrorSeverity.NETWORK_WARNING -> return drawRings(canvas, WARNING, 0.95f)
            ErrorSeverity.AUTH_REQUIRED -> return drawRings(canvas, ERROR, 0.95f)
        }
        val now = SystemClock.uptimeMillis()
        val t = (now - phaseStart) / 1000.0
        if (notice) {
            drawRings(canvas, noticeColor, wave(t, NOTICE_SECONDS, 0.35))
            postInvalidateDelayed(FRAME_MS)
            return
        }
        if (music) {
            drawMusic(canvas, level() ?: 0f, now)
            postInvalidateDelayed(FRAME_MS)
            return
        }
        if (countdownEnd != 0L) {
            val fraction = ((countdownEnd - now) / COUNTDOWN_MS).coerceIn(0f, 1f)
            val color = if (muted) GRAY else COUNTDOWN
            drawRings(canvas, color, 0.25f)
            // The gap opens at the top and grows clockwise.
            drawRings(canvas, color, 1f, 270f - 360f * fraction, 360f * fraction)
            if (fraction > 0f) postInvalidateDelayed(FRAME_MS)
            return
        }
        when (phase) {
            CallPhase.IDLE -> return
            // As steady as while listening. The outer ring would look thinner if it faded.
            CallPhase.CONNECTING, CallPhase.WAKING_VM, CallPhase.LISTENING -> {
                drawRings(canvas, if (phase == CallPhase.LISTENING && !muted) LISTENING else GRAY, 0.95f)
                return
            }
            CallPhase.THINKING -> {
                drawRings(canvas, THINKING, 0.55f)
                drawRings(canvas, THINKING_SWEEP, 0.95f, (t % 1.2 / 1.2 * 360).toFloat() - 90f, 80f)
            }
            CallPhase.SPEAKING -> {
                drawVoice(canvas, level() ?: wave(t, 0.9, 0.25), now)
            }
        }
        postInvalidateDelayed(FRAME_MS)
    }

    /** The voice only makes the rings brighter. In a pause, they have the plain color of this phase. */
    private fun drawVoice(canvas: Canvas, level: Float, now: Long) {
        follow(level, now)
        drawRings(canvas, mix(SPEAKING, SPEAKING_LOUD, glow), 0.95f, outerAlpha = OUTER_ALPHA + (0.9f - OUTER_ALPHA) * glow)
    }

    /** Lies on the thin rims of the standby screen and only makes them brighter, so silence looks the same as no music. */
    private fun drawMusic(canvas: Canvas, level: Float, now: Long) {
        follow(level, now)
        drawRings(canvas, MUSIC, 0.9f * glow, outerAlpha = 0.9f)
    }

    /** Follows a louder sound at once and fades slowly, which does not flicker. */
    private fun follow(level: Float, now: Long) {
        val passed = (now - glowAt).coerceIn(0L, 1_000L)
        glowAt = now
        glow += (level - glow) * (1f - exp(-passed / if (level > glow) RISE_MS else FALL_MS))
    }

    private fun mix(from: Int, to: Int, part: Float): Int {
        fun channel(shift: Int): Int {
            val a = from shr shift and 0xFF
            return (a + ((to shr shift and 0xFF) - a) * part).toInt() shl shift
        }
        return channel(16) or channel(8) or channel(0)
    }

    /** Swings between [low] and 1 once per [period] seconds. */
    private fun wave(t: Double, period: Double, low: Double) =
        (low + (1 - low) * (0.5 + 0.5 * sin(t * 2 * PI / period))).toFloat()

    private fun drawRings(
        canvas: Canvas, color: Int, alpha: Float, start: Float = 0f, sweep: Float = 360f, outerAlpha: Float = OUTER_ALPHA,
    ) {
        drawRing(canvas, color, alpha * outerAlpha, 0f, outer, start, sweep)
        // The rim reaches 1 px under the circle so that no gap shows between them.
        drawRing(canvas, color, alpha, outer, rim + 1f, start, sweep)
    }

    private fun drawRing(
        canvas: Canvas, color: Int, alpha: Float, inset: Float, thickness: Float, start: Float, sweep: Float,
    ) {
        val edge = inset + thickness / 2f
        bounds.set(edge, edge, width - edge, height - edge)
        paint.strokeWidth = thickness
        paint.color = (color and 0x00FFFFFF) or ((255 * alpha).toInt() shl 24)
        canvas.drawArc(bounds, start, sweep, false, paint)
    }

    companion object {
        /** Total width of both rings around Muse's circle. A thicker rim makes the outer ring thinner. */
        const val MARGIN = 14
        const val STANDBY_MARGIN = 8
        const val STANDBY_RIM = 3

        /** Thicker than on the standby screen so that the call phase is easy to see from a distance. */
        const val CALL_RIM = 10

        private const val OUTER_ALPHA = 0.4f

        private const val FRAME_MS = 33L
        private const val NOTICE_SECONDS = 3.6
        private const val COUNTDOWN_MS = 5000f

        /** While the user cannot talk: before the call is connected, and with the microphone off. Also for a notice while the avatar sleeps at night. */
        internal const val GRAY = 0x9CA3AF
        private const val LISTENING = 0x00D4FF
        private const val THINKING = 0xA78BFA
        private const val THINKING_SWEEP = 0xC4B5FD
        private const val SPEAKING = 0x34D399
        private const val SPEAKING_LOUD = 0xD6FFEE
        /** Like the thin rims, which look gray because they are translucent. */
        private const val MUSIC = 0xFFFFFF
        private const val RISE_MS = 40f
        private const val FALL_MS = 180f
        /** Also the color of the notices. */
        const val COUNTDOWN = 0xFFD38A
        private const val WARNING = 0xF59E0B
        private const val ERROR = 0xEF4444

        /** The color for text that names the call phase, matching the ring. */
        fun textColor(phase: CallPhase, countdown: Boolean, micOff: Boolean): Int {
            val color = when (phase) {
                CallPhase.IDLE, CallPhase.CONNECTING, CallPhase.WAKING_VM -> GRAY
                CallPhase.LISTENING -> if (micOff) GRAY else if (countdown) COUNTDOWN else LISTENING
                CallPhase.THINKING -> THINKING_SWEEP // Easier to read than the darker THINKING.
                CallPhase.SPEAKING -> SPEAKING
            }
            return 0xFF000000.toInt() or color
        }
    }
}
