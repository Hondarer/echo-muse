package jp.nuits.echomuse.phonebook

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.lang.reflect.InvocationTargetException

/**
 * Connects to the contacts and the messages of the phone whose sound comes here. Android then copies the contacts and the
 * call history into its own, and sends each message on to apps that may receive SMS. Asked again once the messages are
 * connected, it has the unread ones sent as well. BluetoothPbapClient and BluetoothMapClient are hidden in the public SDK. From MuseRooms (MIT License), see THIRD_PARTY_NOTICES.md.
 */
@SuppressLint("MissingPermission")
class ContactsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val adapter = BluetoothAdapter.getDefaultAdapter() ?: return
        val pending = goAsync()
        val main = Handler(Looper.getMainLooper())
        val open = mutableMapOf<Int, BluetoothProfile>()
        val asked = mutableSetOf<Int>()
        val empty = intent.getBooleanExtra(EXTRA_EMPTY, false)
        var over = false
        fun finish() {
            if (over) return
            over = true
            open.forEach { (id, profile) -> adapter.closeProfileProxy(id, profile) }
            pending.finish()
        }
        val listener = object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
                if (over) return adapter.closeProfileProxy(profile, proxy)
                open[profile] = proxy
                val phone = (open[A2DP_SINK] ?: return).connectedDevices.firstOrNull()
                if (phone == null) Log.i(TAG, "no phone")
                else for (id in listOf(PBAP_CLIENT, MAP_CLIENT)) open[id]?.let { if (asked.add(id)) ask(id, it, phone, empty) }
                if (phone == null || open.size == PROFILES.size) finish()
            }

            override fun onServiceDisconnected(profile: Int) = Unit
        }
        // Never answers where the device has no such profile.
        main.postDelayed(::finish, WAIT_MS)
        for (profile in PROFILES) {
            if (!adapter.getProfileProxy(context.applicationContext, listener, profile)) Log.w(TAG, "no profile $profile")
        }
    }

    private fun ask(id: Int, book: BluetoothProfile, phone: BluetoothDevice, empty: Boolean) {
        val state = book.getConnectionState(phone)
        val type = book.javaClass
        if (id == MAP_CLIENT && state == BluetoothProfile.STATE_CONNECTED) {
            runCatching { type.getMethod("getUnreadMessages", BluetoothDevice::class.java).invoke(book, phone) }
                .onSuccess { Log.i(TAG, "unread messages: asked=$it") }
                .onFailure { Log.w(TAG, "no unread messages: ${reason(it)}") }
        }
        if (id == PBAP_CLIENT && empty && state == BluetoothProfile.STATE_CONNECTED) {
            // Connected before the user allowed the contacts, and Android copies them only when it connects.
            runCatching { type.getMethod("disconnect", BluetoothDevice::class.java).invoke(book, phone) }
            Log.i(TAG, "profile $id: closed to start over")
        }
        if (state != BluetoothProfile.STATE_DISCONNECTED) return
        val device = BluetoothDevice::class.java
        try {
            val asked = if (type.getMethod("getConnectionPolicy", device).invoke(book, phone) == UNDECIDED) {
                // Never decided for this phone. Allowing it also connects.
                type.getMethod("setConnectionPolicy", device, Int::class.javaPrimitiveType).invoke(book, phone, ALLOWED)
            } else {
                type.getMethod("connect", device).invoke(book, phone)
            }
            Log.i(TAG, "profile $id: ${if (asked == false) "refused" else "asked"}")
        } catch (e: Exception) {
            Log.w(TAG, "profile $id failed: ${reason(e)}")
        }
    }

    private fun reason(e: Throwable) = ((e as? InvocationTargetException)?.targetException ?: e).javaClass.simpleName

    private companion object {
        const val TAG = "EchoMuseContacts"
        const val WAIT_MS = 8_000L
        /** From Echo Muse: nothing has been copied yet. */
        const val EXTRA_EMPTY = "empty"
        /** Hidden constants of BluetoothProfile. */
        const val A2DP_SINK = 11
        const val PBAP_CLIENT = 17
        const val MAP_CLIENT = 18
        val PROFILES = listOf(A2DP_SINK, PBAP_CLIENT, MAP_CLIENT)
        const val UNDECIDED = -1
        const val ALLOWED = 100
    }
}
