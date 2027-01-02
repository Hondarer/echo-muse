// Based on https://github.com/muserooms/android (MIT License), see THIRD_PARTY_NOTICES.md.
package jp.nuits.echomuse.phone

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.util.Log
import jp.nuits.echomuse.service.CallVolume
import java.util.concurrent.Executors

/** Phone calls on the Echo Show: the calls of the iPhone and their sound. See docs/phone-calls.md. */
internal class EchoPhone private constructor(
    private val context: Context,
    mic: MicLoan,
    private val phoneBook: PhoneBook,
    /** The call, or null after it. Comes from other threads. */
    private val onChange: (PhoneCall?) -> Unit,
    onEnded: (PastCall) -> Unit,
    /** The user calls somebody. [onChange] follows once the iPhone does it. */
    private val onDial: () -> Unit,
    private val lookUp: (String, (CallerCheck) -> Unit) -> () -> Unit,
    /** Silences Echo Muse's ringtone for the call that rings. Returns once it is silent. */
    private val ringOff: () -> Unit,
) : PhoneActions, DialActions {
    private val hands = HandsFree(context, phoneBook, onEnded, ::follow)
    private val voice = CallVoice(::CallAudioSocket, ::EchoSpeaker, { EchoMic(mic) }, ::noSound, ::note)
    private val main = Handler(Looper.getMainLooper())
    private val level = Runnable { CallVolume.matchVoice(context) }
    private val afterCall = Runnable { CallVolume.follow(context) }
    private var call: PhoneCall? = null
    @Volatile private var lastSound = "none"

    override fun answer() {
        ringOff()
        hands.answer()
    }

    override fun decline() {
        ringOff()
        hands.decline()
    }

    override fun hangUp() = hands.hangUp()
    override fun moveToPhone() = hands.moveToPhone()
    override fun moveHere() = hands.moveHere()
    override fun press(key: Char) = hands.press(key)

    /** Reading the contacts can take seconds. */
    private val reader by lazy { Executors.newSingleThreadExecutor() }
    override val ready get() = hands.problem.isEmpty()

    @Synchronized
    override fun dial(number: String): Boolean {
        val wanted = DialNumber.of(number)
        if (wanted.isEmpty() || DialNumber.emergency(wanted) || call != null || !ready) return false
        onDial()
        hands.dial(wanted)
        return true
    }

    override fun name(number: String, then: (String) -> Unit) = read(then) { phoneBook.name(number) }
    override fun photo(number: String, then: (Bitmap?) -> Unit) = read(then) { phoneBook.photo(number) }
    override fun contacts(then: (List<PhoneContact>) -> Unit) = read(then) { phoneBook.entries() }

    override fun check(number: String, then: (CallerCheck) -> Unit) = lookUp(number, then)

    private fun <T> read(then: (T) -> Unit, look: () -> T) = reader.execute { look().let { main.post { then(it) } } }

    @Synchronized
    override fun mute(on: Boolean) {
        val now = call ?: return
        voice.muted = on
        call = now.copy(muted = on)
        onChange(call)
    }

    @Synchronized
    private fun follow(next: PhoneCall?) {
        note("phone: $next")
        if (call == null) voice.muted = false
        call = next?.copy(muted = voice.muted, since = PhoneCall.since(call, next, System.nanoTime() / 1_000_000))
        if (PhoneCall.talksHere(next)) {
            if (!voice.running) {
                // The ringtone must not reach the other end, nor play over the voice.
                ringOff()
                // The late match of a call just before would override this one.
                main.removeCallbacks(afterCall)
                CallVolume.phoneBegins()
                voice.start()
                level.run()
                // Android sets the call volume to what the iPhone last had, also shortly after the answer.
                main.postDelayed(level, AFTER_PHONE_MS)
            }
        } else {
            main.removeCallbacks(level)
            voice.stop()
            // The voice stream still has the call's volume, and Android may set it once more shortly after.
            if (CallVolume.phoneEnds(context)) main.postDelayed(afterCall, AFTER_PHONE_MS)
        }
        onChange(call)
    }

    /** Nobody can talk here, and a call on the iPhone is better than a silent one. */
    private fun noSound() = hands.moveToPhone()

    private fun note(text: String) {
        Log.i(TAG, text)
        if (!text.startsWith("phone:")) lastSound = text
    }

    /** For dumpsys. It holds no names or numbers. */
    fun report(): String = "phone ${hands.problem.ifEmpty { "ready" }}; call=$call; contacts=${phoneBook.report()}; sound: $lastSound"

    companion object {
        private const val TAG = "EchoMusePhone"
        private const val AFTER_PHONE_MS = 1_000L

        /** Null on a device without callaudio, which scripts/setup-phone-calls.ps1 installs. */
        fun install(context: Context, mic: MicLoan, phoneBook: PhoneBook, onChange: (PhoneCall?) -> Unit, onEnded: (PastCall) -> Unit, onDial: () -> Unit, lookUp: (String, (CallerCheck) -> Unit) -> () -> Unit, ringOff: () -> Unit): EchoPhone? =
            if (CallAudioSocket.installed()) EchoPhone(context, mic, phoneBook, onChange, onEnded, onDial, lookUp, ringOff).also { it.hands.start() } else null
    }
}
