package jp.nuits.echomuse.phone

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.util.Log

/** The connection of the phone over time. [due] says when to try next, in ms after now, or null while there is nothing to do. */
internal class ReachPlan {
    private var tries = 0
    var connected: Boolean? = null
        private set

    /** Returns whether anything changed. */
    fun follow(connected: Boolean): Boolean {
        if (this.connected == connected) return false
        this.connected = connected
        tries = 0
        return true
    }

    fun tried() { tries++ }

    fun due(on: Boolean): Long? = if (!on || connected != false) null else if (tries == 0) FIRST_MS else EVERY_MS

    companion object {
        /** The phone often comes back by itself after a short break. */
        const val FIRST_MS = 20_000L
        /** Each try takes the Bluetooth of this device about 5 seconds when the phone is away. */
        const val EVERY_MS = 60_000L
    }
}

/**
 * Connects to the phone that was here last, when it comes home or this device restarts: an iPhone does not always do so by itself.
 * Only as a hands-free, not for music, so that the music of the phone is not asked to come here. Android allows this
 * only to a system app, so the helper of phone-calls/contacts-helper does it. Everything runs on the main thread.
 */
@SuppressLint("MissingPermission")
internal class PhoneReach(private val context: Context, private val busy: () -> Boolean) {
    private val main = Handler(Looper.getMainLooper())
    private val prefs = context.getSharedPreferences("phone_reach", Context.MODE_PRIVATE)
    private val plan = ReachPlan()
    /** For dumpsys. */
    @Volatile private var asked = 0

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
        if (plan.follow(address != null)) next()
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

    private fun reach() {
        val adapter = BluetoothAdapter.getDefaultAdapter()?.takeIf { it.isEnabled } ?: return
        val last = prefs.getString(LAST, null) ?: return
        if (adapter.bondedDevices.orEmpty().none { it.address.equals(last, ignoreCase = true) }) return
        if (asked++ == 0) Log.i(TAG, "asking the phone to connect, every minute while it is away")
        context.sendBroadcast(Intent().setComponent(IphoneData.HELPER).addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES).putExtra("reach", last))
    }

    /** For dumpsys. It holds no address. */
    fun report(): String = "phone reach: ${if (on) "on" else "off"}, connected=${plan.connected}, " +
        "known=${prefs.contains(LAST)}, asked $asked times"

    companion object {
        private const val TAG = "EchoMusePhone"
        private const val ON = "on"
        private const val LAST = "last"
        /** The first version of the helper that can do it. */
        private const val HELPER_VERSION = 2L

        /** Whether scripts/setup-phone-calls.ps1 has set up the calls, with a helper that is new enough. */
        fun possible(context: Context): Boolean = CallAudioSocket.installed() && runCatching {
            context.packageManager.getPackageInfo(IphoneData.HELPER.packageName, 0).longVersionCode >= HELPER_VERSION
        }.getOrDefault(false)
    }
}
