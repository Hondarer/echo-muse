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
 * Connects to the contacts of the phone that is connected for calls. Android then copies them into its own contacts.
 * BluetoothPbapClient is hidden in the public SDK. From MuseRooms (MIT License), see THIRD_PARTY_NOTICES.md.
 */
@SuppressLint("MissingPermission")
class ContactsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val adapter = BluetoothAdapter.getDefaultAdapter() ?: return
        val pending = goAsync()
        val main = Handler(Looper.getMainLooper())
        val open = mutableMapOf<Int, BluetoothProfile>()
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
                val calls = open[HEADSET_CLIENT] ?: return
                val book = open[PBAP_CLIENT] ?: return
                calls.connectedDevices.firstOrNull()?.let { ask(book, it) } ?: Log.i(TAG, "no phone")
                finish()
            }

            override fun onServiceDisconnected(profile: Int) = Unit
        }
        // Never answers where the device has no such profile.
        main.postDelayed(::finish, WAIT_MS)
        for (profile in listOf(HEADSET_CLIENT, PBAP_CLIENT)) {
            if (!adapter.getProfileProxy(context.applicationContext, listener, profile)) Log.w(TAG, "no profile $profile")
        }
    }

    private fun ask(book: BluetoothProfile, phone: BluetoothDevice) {
        if (book.getConnectionState(phone) != BluetoothProfile.STATE_DISCONNECTED) return
        val type = book.javaClass
        val device = BluetoothDevice::class.java
        try {
            val asked = if (type.getMethod("getConnectionPolicy", device).invoke(book, phone) == UNDECIDED) {
                // Never decided for this phone. Allowing it also connects.
                type.getMethod("setConnectionPolicy", device, Int::class.javaPrimitiveType).invoke(book, phone, ALLOWED)
            } else {
                type.getMethod("connect", device).invoke(book, phone)
            }
            Log.i(TAG, if (asked == false) "refused" else "asked")
        } catch (e: Exception) {
            Log.w(TAG, "failed: ${((e as? InvocationTargetException)?.targetException ?: e).javaClass.simpleName}")
        }
    }

    private companion object {
        const val TAG = "EchoMuseContacts"
        const val WAIT_MS = 8_000L
        /** Hidden constants of BluetoothProfile. */
        const val HEADSET_CLIENT = 16
        const val PBAP_CLIENT = 17
        const val UNDECIDED = -1
        const val ALLOWED = 100
    }
}
