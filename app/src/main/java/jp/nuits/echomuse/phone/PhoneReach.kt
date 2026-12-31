package jp.nuits.echomuse.phone

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothProfile
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log

/** The connection of the phone over time. [due] says when to try next, in ms after now, or null while there is nothing to do. */
internal class ReachPlan {
    private var tries = 0
    var connected: Boolean? = null
        private set

    /** The phone was here and has gone, and Bluetooth has not started over since. */
    var stale = false
        private set

    /** Returns whether anything changed. */
    fun follow(connected: Boolean): Boolean {
        if (this.connected == connected) return false
        stale = this.connected == true
        this.connected = connected
        tries = 0
        return true
    }

    fun tried() { tries++ }

    fun startedOver() { stale = false }

    fun due(on: Boolean): Long? = if (!on || connected != false) null else if (tries == 0) FIRST_MS else EVERY_MS

    companion object {
        /** The phone often comes back by itself after a short break. */
        const val FIRST_MS = 20_000L
        /** Each try takes the Bluetooth of this device about 5 seconds when the phone is away. */
        const val EVERY_MS = 60_000L
    }
}

/**
 * Whether the connection for the contacts has got stuck while it ends. If it does not open within 10 seconds, Android 11 gives up, but
 * can then wait forever for the attempt that still goes on. Until Bluetooth starts over, it refuses every other attempt.
 */
internal class StuckBook {
    private var since: Long? = null
    private var last: Long? = null

    /** Whether to start over at [now], in ms. */
    fun due(ending: Boolean, now: Long): Boolean {
        if (!ending) since = null else if (since == null) since = now
        return since?.let { now - it >= STUCK_MS } == true && last?.let { now - it < AGAIN_MS } != true
    }

    fun startedOver(now: Long) {
        since = null
        last = now
    }

    companion object {
        /** Ending it takes 3 seconds at most when all is well. */
        const val STUCK_MS = 60_000L
        /** If it does not help, trying again and again would only disturb. */
        const val AGAIN_MS = 1_800_000L
    }
}

/**
 * Also starts Bluetooth over once each time the phone has gone. When the phone ends the connection, Android 11 can take a
 * device that does not exist for the one whose music it plays. It never lets go of that one, so the phone would stay silent here.
 *
 * Connects to the phone that was here last, when it comes home or this device restarts: an iPhone does not always do so by itself.
 * Only as a hands-free: with a connection for music, an iPhone would play its music here. The user asks for that one,
 * see [music]. Android allows this
 * only to a system app, so the helper of phone-calls/contacts-helper does it. Everything runs on the main thread.
 */
@SuppressLint("MissingPermission")
internal class PhoneReach(
    private val context: Context, private val busy: () -> Boolean,
    /** The phone is connected for its music, which would not come back by itself. */
    private val music: () -> Boolean,
) {
    private val main = Handler(Looper.getMainLooper())
    private val prefs = context.getSharedPreferences("phone_reach", Context.MODE_PRIVATE)
    private val plan = ReachPlan()
    private val book = StuckBook()
    /** For dumpsys. */
    @Volatile private var asked = 0
    @Volatile private var restarts = 0

    var on = prefs.getBoolean(ON, true)
        private set

    fun turn(on: Boolean) {
        prefs.edit().putBoolean(ON, on).apply()
        main.post {
            this.on = on
            next()
        }
    }

    /** The address of the phone that is connected, or null. */
    fun follow(address: String?) {
        // It stays on this device, and never goes to a log.
        if (address != null && address != prefs.getString(LAST, null)) prefs.edit().putString(LAST, address).apply()
        if (!plan.follow(address != null)) return
        next()
        main.removeCallbacks(startOver)
        if (plan.stale) main.postDelayed(startOver, START_OVER_MS)
        main.removeCallbacks(lookAtBook)
        if (address != null) main.postDelayed(lookAtBook, BOOK_MS)
    }

    init {
        // The app stopped between the two.
        if (prefs.getBoolean(OFF, false)) main.post { turnOn(TURN_ON_TRIES) }
    }

    private val startOver: Runnable = object : Runnable {
        override fun run() {
            val adapter = BluetoothAdapter.getDefaultAdapter() ?: return
            // The user may have turned it off, which does the same.
            if (!plan.stale || !adapter.isEnabled) return
            if (busy() || inUse(adapter)) {
                main.postDelayed(this, BUSY_MS)
                return
            }
            restart(adapter, "the phone has gone")
        }
    }

    private fun restart(adapter: BluetoothAdapter, why: String) {
        plan.startedOver()
        prefs.edit().putBoolean(OFF, true).commit()
        @Suppress("DEPRECATION")
        val taken = adapter.disable()
        Log.i(TAG, "$why: starting Bluetooth over, ${if (taken) "asked" else "refused"}")
        restarts++
        turnOn(TURN_ON_TRIES)
    }

    /** While the phone is here. It comes back only because this class asks it to, so not while that is off. */
    private val lookAtBook: Runnable = object : Runnable {
        override fun run() {
            if (plan.connected != true) return
            val adapter = BluetoothAdapter.getDefaultAdapter()
            val now = SystemClock.elapsedRealtime()
            if (adapter != null && adapter.isEnabled && book.due(adapter.getProfileConnectionState(PBAP_CLIENT) == BluetoothAdapter.STATE_DISCONNECTING, now) &&
                on && !busy() && !music() && !inUse(adapter)) {
                book.startedOver(now)
                return restart(adapter, "the contacts are stuck")
            }
            main.postDelayed(this, BOOK_MS)
        }
    }

    /** Another device is connected, or the user looks for one. */
    private fun inUse(adapter: BluetoothAdapter) = adapter.isDiscovering ||
        listOf(BluetoothProfile.A2DP, BluetoothProfile.HEADSET, HID_HOST).any { adapter.getProfileConnectionState(it) != BluetoothAdapter.STATE_DISCONNECTED }

    /** Android takes this only once Bluetooth is off for good, which takes a few seconds. */
    private fun turnOn(left: Int) {
        val adapter = BluetoothAdapter.getDefaultAdapter() ?: return
        @Suppress("DEPRECATION")
        if (adapter.state == BluetoothAdapter.STATE_OFF) adapter.enable()
        if (left == 0) Log.w(TAG, "Bluetooth did not start over in time")
        // Right after disable, the state can still be on.
        if (left == 0 || left < TURN_ON_TRIES - 2 && adapter.state == BluetoothAdapter.STATE_ON) prefs.edit().remove(OFF).apply()
        else main.postDelayed({ turnOn(left - 1) }, TURN_ON_STEP_MS)
    }

    private val attempt = Runnable {
        if (!busy()) reach()
        plan.tried()
        next()
    }

    private fun next() {
        main.removeCallbacks(attempt)
        plan.due(on)?.let { main.postDelayed(attempt, it) }
    }

    /** The phone is here only for calls. Its list of outputs does not show this device then. */
    fun music(on: Boolean) = main.post { if (plan.connected == true) reach(music = on) }

    /** With [music], connects or ends only that. */
    private fun reach(music: Boolean? = null) {
        val adapter = BluetoothAdapter.getDefaultAdapter()?.takeIf { it.isEnabled } ?: return
        val last = prefs.getString(LAST, null) ?: return
        if (adapter.bondedDevices.orEmpty().none { it.address.equals(last, ignoreCase = true) }) return
        if (music != null) Log.i(TAG, if (music) "asking the phone for its music" else "ending the music of the phone")
        else if (asked++ == 0) Log.i(TAG, "asking the phone to connect, every minute while it is away")
        context.sendBroadcast(Intent().setComponent(IphoneData.HELPER).addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
            .putExtra("reach", last).apply { if (music != null) putExtra("music", music) })
    }

    /** For dumpsys. It holds no address. */
    fun report(): String = "phone reach: ${if (on) "on" else "off"}, connected=${plan.connected}, " +
        "known=${prefs.contains(LAST)}, asked $asked times, Bluetooth started over $restarts times"

    companion object {
        private const val TAG = "EchoMusePhone"
        private const val ON = "on"
        private const val LAST = "last"
        /** While Bluetooth is off because of this class. */
        private const val OFF = "off"
        /** Soon, because the phone may come back within seconds. */
        private const val START_OVER_MS = 1_000L
        private const val BUSY_MS = 5_000L
        private const val BOOK_MS = 20_000L
        private const val TURN_ON_STEP_MS = 1_000L
        private const val TURN_ON_TRIES = 30
        /** Hidden in the public SDK. */
        private const val HID_HOST = 4
        private const val PBAP_CLIENT = 17
        /** The first version of the helper that can do it. */
        private const val HELPER_VERSION = 4L

        /** Whether scripts/setup-phone-calls.ps1 has set up the calls, with a helper that is new enough. */
        fun possible(context: Context): Boolean = CallAudioSocket.installed() && runCatching {
            context.packageManager.getPackageInfo(IphoneData.HELPER.packageName, 0).longVersionCode >= HELPER_VERSION
        }.getOrDefault(false)
    }
}
