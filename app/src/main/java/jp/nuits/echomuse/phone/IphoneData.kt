package jp.nuits.echomuse.phone

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.CallLog
import android.provider.ContactsContract
import android.util.Log
import java.time.Instant

/** A message (SMS or iMessage) that the iPhone passed on. */
internal data class PhoneMessage(val handle: String, val sender: String, val text: String, val time: Instant) {
    /** Names and messages must not end up in a log. */
    override fun toString() = "PhoneMessage"
}

/** A call in the history of the iPhone. */
internal data class PastCall(val name: String, val number: String, val kind: Kind, val time: Instant) {
    enum class Kind { INCOMING, OUTGOING, MISSED }

    override fun toString() = "PastCall($kind)"

    companion object {
        /** [type] is one of the CallLog.Calls constants. */
        fun kindOf(type: Int): Kind = when (type) {
            CallLog.Calls.INCOMING_TYPE, CallLog.Calls.ANSWERED_EXTERNALLY_TYPE -> Kind.INCOMING
            CallLog.Calls.OUTGOING_TYPE -> Kind.OUTGOING
            else -> Kind.MISSED
        }
    }
}

/** The newest messages, newest first, each once. Only in memory. */
internal class MessageBox {
    private var kept = emptyList<PhoneMessage>()
    val messages: List<PhoneMessage> @Synchronized get() = kept

    @Synchronized
    fun add(message: PhoneMessage) {
        // Unread ones come again each time they are asked for.
        kept = (kept.filter { it.handle != message.handle } + message).sortedByDescending { it.time }.take(MAX)
    }

    /** The numbers of messages only hold while the iPhone stays connected. */
    @Synchronized
    fun clear() { kept = emptyList() }

    companion object {
        const val MAX = 50
    }
}

/**
 * The contacts, the call history and the messages of the connected iPhone. Android's Bluetooth fetches them once
 * scripts/setup-phone-calls.ps1 has turned that on. Muse gets calls and messages only when the user asks, see IphoneHistory. See docs/phone-calls.md.
 */
internal class IphoneData(private val context: Context) {
    private val main = Handler(Looper.getMainLooper())
    private val box = MessageBox()
    @Volatile var connected = false
        private set
    private val phoneBook = PhoneBook(context)

    /** The newest messages first. The contacts can arrive after a message. Takes a moment. */
    fun messages(): List<PhoneMessage> = names { name -> box.messages.map { if (CallerNumber.real(it.sender).isEmpty()) it else it.copy(sender = name(it.sender).ifEmpty { CallerNumber.of(it.sender) }) } }

    /** Looks up each number only once. */
    private fun <T> names(use: ((String) -> String) -> T): T {
        val known = HashMap<String, String>()
        return use { number -> known.getOrPut(number) { phoneBook.name(number) } }
    }

    /** The helper is only there after the setup. */
    fun ready() = runCatching { context.packageManager.getPackageInfo(HELPER.packageName, 0) }.isSuccess

    fun start() {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = arrived(intent)
        }
        val filter = IntentFilter(MESSAGE)
        // Only from an app that holds this permission of the system, so from Android's Bluetooth.
        if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(receiver, filter, FROM_BLUETOOTH, main, Context.RECEIVER_EXPORTED)
        else context.registerReceiver(receiver, filter, FROM_BLUETOOTH, main)
    }

    /** The iPhone came or went. It refuses until the user allows it there, so it is asked a few times. On the main thread. */
    fun follow(connected: Boolean) {
        if (this.connected == connected) return
        this.connected = connected
        main.removeCallbacks(ask)
        main.removeCallbacks(askOn)
        if (connected) {
            ASK_AFTER_MS.forEach { main.postDelayed(ask, it) }
            main.postDelayed(askOn, ASK_ON_MS)
        } else box.clear()
    }

    /** Without contacts, the helper only closes their connection, so it is asked once more to open it again. */
    private val ask = Runnable {
        val empty = contacts() == 0
        send(empty)
        if (empty) main.postDelayed({ if (connected) send(empty = false) }, REOPEN_MS)
    }

    /** The user can allow the contacts at any time, and a message may have been missed. */
    private val askOn: Runnable = object : Runnable {
        override fun run() {
            ask.run()
            main.postDelayed(this, ASK_ON_MS)
        }
    }

    private fun send(empty: Boolean) = context.sendBroadcast(
        Intent().setComponent(HELPER).addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES).putExtra("empty", empty))

    private fun arrived(intent: Intent) {
        val text = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim().orEmpty()
        if (text.isEmpty()) return
        val address = intent.getStringExtra("$EXTRA.SENDER_CONTACT_URI")?.let { Uri.parse(it).schemeSpecificPart }.orEmpty()
        val name = intent.getStringExtra("$EXTRA.SENDER_CONTACT_NAME").orEmpty().trim()
        val time = intent.getLongExtra("$EXTRA.MESSAGE_TIMESTAMP", 0L).takeIf { it > 0 } ?: System.currentTimeMillis()
        val handle = intent.getStringExtra("$EXTRA.MESSAGE_HANDLE").orEmpty()
        box.add(PhoneMessage(handle, name.ifEmpty { address }, text, Instant.ofEpochMilli(time)))
    }

    private fun may(permission: String) = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    /** How many contacts have been copied, or null without the permission. Takes a moment. */
    fun contacts(): Int? = if (!may(Manifest.permission.READ_CONTACTS)) null else runCatching {
        context.contentResolver.query(ContactsContract.Contacts.CONTENT_URI, arrayOf(ContactsContract.Contacts._ID), null, null, null)?.use { it.count }
    }.getOrNull()

    /** The newest calls first. Android copies them without the names, so those come from the contacts. Takes a moment. */
    fun calls(): List<PastCall> = names { name -> copied().map { call ->
        call.copy(name = call.name.ifEmpty { name(CallerNumber.real(call.number)) }, number = CallerNumber.of(call.number))
    } }

    @SuppressLint("MissingPermission")
    private fun copied(): List<PastCall> = if (!may(Manifest.permission.READ_CALL_LOG)) emptyList() else runCatching {
        val columns = arrayOf(CallLog.Calls.CACHED_NAME, CallLog.Calls.NUMBER, CallLog.Calls.TYPE, CallLog.Calls.DATE)
        context.contentResolver.query(CallLog.Calls.CONTENT_URI, columns, null, null, "${CallLog.Calls.DATE} DESC")?.use {
            buildList {
                while (size < MAX_CALLS && it.moveToNext()) add(PastCall(
                    it.getString(0).orEmpty().trim(), it.getString(1).orEmpty(), PastCall.kindOf(it.getInt(2)), Instant.ofEpochMilli(it.getLong(3)),
                ))
            }
        }
    }.onFailure { Log.w(TAG, "cannot read the calls: ${it.javaClass.simpleName}") }.getOrNull().orEmpty()

    /** For dumpsys. It holds no names, numbers or messages. */
    fun report(): String = "iPhone data: ${if (ready()) "set up" else "not set up"}, connected=$connected, " +
        "contacts=${contacts() ?: "not allowed"}, calls=${calls().let { all -> "${all.size} (${all.count { it.name.isNotEmpty() }} with a name)" }}, messages=${box.messages.size}, " +
        "may receive messages=${may(Manifest.permission.RECEIVE_SMS)}"

    companion object {
        private const val TAG = "EchoMusePhone"
        private const val MAX_CALLS = 50
        /** Hidden in the public SDK: names and extras of BluetoothMapClient. */
        private const val MESSAGE = "android.bluetooth.mapmce.profile.action.MESSAGE_RECEIVED"
        private const val EXTRA = "android.bluetooth.mapmce.profile.extra"
        private const val FROM_BLUETOOTH = "android.permission.BLUETOOTH_PRIVILEGED"
        /** The first once the connection for the sound has settled. */
        private val ASK_AFTER_MS = longArrayOf(5_000, 60_000, 300_000)
        private const val ASK_ON_MS = 900_000L
        private const val REOPEN_MS = 5_000L
        /** The system app of phone-calls/contacts-helper. */
        val HELPER = ComponentName("jp.nuits.echomuse.phonebook", "jp.nuits.echomuse.phonebook.ContactsReceiver")
    }
}
