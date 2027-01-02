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
 * Connects to the contacts and the messages of the phone whose music or calls come here. Android then copies the contacts and the
 * call history into its own, and sends each message on to apps that may receive SMS. Asked again once the messages are
 * connected, it has the unread ones sent as well. Without [EXTRA_BOOK], it ends and forbids the connection to the contacts instead, because Echo Muse reads them itself and the phone takes only one. With [EXTRA_REACH] it only connects to that phone
 * as its hands-free or, with [EXTRA_MUSIC], connects or ends its music. BluetoothPbapClient and BluetoothMapClient are hidden in the public SDK. From MuseRooms (MIT License), see THIRD_PARTY_NOTICES.md.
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
        val book = intent.getBooleanExtra(EXTRA_BOOK, true)
        val reach = intent.getStringExtra(EXTRA_REACH)
        val wanted = if (reach == null) PROFILES else listOf(if (intent.hasExtra(EXTRA_MUSIC)) A2DP_SINK else HEADSET_CLIENT)
        val end = !intent.getBooleanExtra(EXTRA_MUSIC, true)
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
                if (reach != null) {
                    // Only a phone that the user has paired, and never a second one beside the one that is here.
                    val phone = adapter.bondedDevices.orEmpty().firstOrNull { it.address.equals(reach, ignoreCase = true) }
                    if (phone != null && end) disconnect(profile, proxy, phone)
                    else if (phone != null && proxy.connectedDevices.isEmpty()) connect(profile, proxy, phone)
                    return finish()
                }
                // It can be connected for one of the two alone.
                val phone = listOf(A2DP_SINK, HEADSET_CLIENT).firstNotNullOfOrNull { open[it]?.connectedDevices?.firstOrNull() }
                if (phone != null) for (id in listOf(PBAP_CLIENT, MAP_CLIENT)) open[id]?.let { if (asked.add(id)) { if (id == PBAP_CLIENT && !book) forbid(id, it, phone) else ask(id, it, phone, empty) } }
                if (open.size == wanted.size || asked.size == 2) {
                    if (phone == null) Log.i(TAG, "no phone")
                    finish()
                }
            }

            override fun onServiceDisconnected(profile: Int) = Unit
        }
        // Never answers where the device has no such profile.
        main.postDelayed(::finish, WAIT_MS)
        for (profile in wanted) {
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
        connect(id, book, phone)
    }

    /** Android also connects by itself what is allowed. */
    private fun forbid(id: Int, book: BluetoothProfile, phone: BluetoothDevice) {
        val type = book.javaClass
        val device = BluetoothDevice::class.java
        runCatching {
            if (type.getMethod("getConnectionPolicy", device).invoke(book, phone) != FORBIDDEN)
                type.getMethod("setConnectionPolicy", device, Int::class.javaPrimitiveType).invoke(book, phone, FORBIDDEN)
            if (book.getConnectionState(phone) == BluetoothProfile.STATE_CONNECTED) type.getMethod("disconnect", device).invoke(book, phone)
        }.onSuccess { Log.i(TAG, "profile $id: left to Echo Muse") }.onFailure { Log.w(TAG, "profile $id not ended: ${reason(it)}") }
    }

    private fun disconnect(id: Int, profile: BluetoothProfile, phone: BluetoothDevice) {
        runCatching { profile.javaClass.getMethod("disconnect", BluetoothDevice::class.java).invoke(profile, phone) }
            .onSuccess { Log.i(TAG, "profile $id: ${if (it == false) "not ended" else "ending"}") }
            .onFailure { Log.w(TAG, "profile $id not ended: ${reason(it)}") }
    }

    private fun connect(id: Int, book: BluetoothProfile, phone: BluetoothDevice) {
        if (book.getConnectionState(phone) != BluetoothProfile.STATE_DISCONNECTED) return
        val type = book.javaClass
        val device = BluetoothDevice::class.java
        try {
            val asked = if (type.getMethod("getConnectionPolicy", device).invoke(book, phone) in listOf(UNDECIDED, FORBIDDEN)) {
                // Never decided for this phone, or forbidden for a later version of Echo Muse. Allowing it also connects.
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
        /** From Echo Muse: false if Android shall leave the contacts alone. */
        const val EXTRA_BOOK = "book"
        /** From Echo Muse: the address of a phone to connect to. */
        const val EXTRA_REACH = "reach"
        /** With it: true to connect the music of that phone, false to end it. */
        const val EXTRA_MUSIC = "music"
        /** Hidden constants of BluetoothProfile. */
        const val A2DP_SINK = 11
        const val HEADSET_CLIENT = 16
        const val PBAP_CLIENT = 17
        const val MAP_CLIENT = 18
        val PROFILES = listOf(A2DP_SINK, HEADSET_CLIENT, PBAP_CLIENT, MAP_CLIENT)
        const val UNDECIDED = -1
        const val FORBIDDEN = 0
        const val ALLOWED = 100
    }
}
