package jp.nuits.echomuse.phone

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.provider.CallLog
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant

/** A message (SMS or iMessage) that the iPhone passed on. */
internal data class PhoneMessage(val handle: String, val sender: String, val text: String, val time: Instant) {
    /** Names and messages must not end up in a log. */
    override fun toString() = "PhoneMessage"
}

/** A call in the history of the iPhone. */
data class PastCall(
    val name: String, val number: String, val kind: Kind, val time: Instant,
    /** The number as the network gave it, or empty if it was withheld. */
    val raw: String = "",
) {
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
 * The contacts, the call history and the messages of the connected iPhone. With version 1.4 of the helper, this app reads the contacts and the
 * calls by itself, see [CallLists], because Android copies both only together and only when it connects. With an older one, that copy has to do.
 * The messages come from Android's Bluetooth once scripts/setup-phone-calls.ps1 has turned that on. Muse gets calls and messages only when the user asks, see IphoneHistory. See docs/phone-calls.md.
 */
internal class IphoneData(private val context: Context, private val phoneBook: PhoneBook) {
    private val main = Handler(Looper.getMainLooper())
    private val box = MessageBox()
    @Volatile var connected = false
        private set
    /** Reading the contacts and calls can take seconds. */
    private val worker by lazy { Handler(HandlerThread("iphone-data").apply { start() }.looper) }
    @Volatile private var known: List<PastCall>? = null
    /** What Android had copied when it was last looked at. */
    private var copy: List<PastCall>? = null
    /** Read from the iPhone after Android had copied them, so they are newer. */
    private var fetched: List<PastCall>? = null
    /** When the iPhone told the calls. Those that ended here can be newer. */
    @Volatile var callsAt: Instant? = null
        private set
    @Volatile private var address: String? = null
    private val plan = RefreshPlan()
    private val reading = Any()
    /** This app reads the contacts and calls. Android is kept from doing so, as the iPhone takes only one of the two. */
    @Volatile private var own = false
    /** A call is going on or rings. */
    @Volatile var busy: () -> Boolean = { false }
    private var bookAt = 0L
    @Volatile private var lastRead = "never"
    private val ended = EndedCalls()
    private var watching = false
    private val callWatcher = object : ContentObserver(null) {
        override fun onChange(selfChange: Boolean) = changed()
    }

    /** The newest messages first. The contacts can arrive after a message. Not on the main thread. */
    fun messages(): List<PhoneMessage> = box.messages.map {
        if (CallerNumber.real(it.sender).isEmpty()) it else it.copy(sender = phoneBook.name(it.sender).ifEmpty { CallerNumber.of(it.sender) })
    }

    /** The helper is only there after the setup. */
    fun ready() = runCatching { context.packageManager.getPackageInfo(HELPER.packageName, 0) }.isSuccess

    fun start() {
        phoneBook.onChange = ::changed
        worker.post(readAhead)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = arrived(intent)
        }
        val filter = IntentFilter(MESSAGE)
        // Only from an app that holds this permission of the system, so from Android's Bluetooth.
        if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(receiver, filter, FROM_BLUETOOTH, main, Context.RECEIVER_EXPORTED)
        else context.registerReceiver(receiver, filter, FROM_BLUETOOTH, main)
    }

    /** The iPhone came or went. It refuses until the user allows it there, so it is asked a few times. On the main thread. */
    fun follow(address: String?) {
        this.address = address
        val connected = address != null
        if (this.connected == connected) return
        this.connected = connected
        if (!connected) box.clear()
        worker.post {
            if (connected) takeOver() else if (own) forget()
            worker.removeCallbacks(open)
            worker.removeCallbacks(ask)
            worker.removeCallbacks(askOn)
            if (connected) {
                worker.postDelayed(open, OPEN_AFTER_MS)
                ASK_AFTER_MS.forEach { worker.postDelayed(ask, it) }
                worker.postDelayed(askOn, ASK_ON_MS)
            }
        }
    }

    /**
     * Only opens what is closed. Android may already be copying the contacts, which can take longer than this. Closing their connection
     * then would lose them again.
     */
    private val open = Runnable {
        send(empty = false)
        if (own) readBook()
    }

    /** Without contacts, the helper only closes their connection, so it is asked once more to open it again. */
    private val ask = Runnable {
        // The helper can have been updated meanwhile.
        takeOver()
        if (own) {
            send(empty = false)
            readBook()
            return@Runnable
        }
        val empty = phoneBook.contacts() == 0
        send(empty)
        if (empty) worker.postDelayed({ if (connected) send(empty = false) }, REOPEN_MS)
    }

    /** The user can allow the contacts at any time, and a message may have been missed. */
    private val askOn: Runnable = object : Runnable {
        override fun run() {
            ask.run()
            worker.postDelayed(this, ASK_ON_MS)
        }
    }

    /** Copying makes many changes, so this waits for the last one. */
    private fun changed() {
        worker.removeCallbacks(readAhead)
        worker.postDelayed(readAhead, SETTLE_MS)
    }

    /** Has the names ready before a call or a card needs them. */
    private val readAhead = Runnable {
        phoneBook.refresh()
        readCalls()
    }

    private fun send(empty: Boolean) = context.sendBroadcast(
        Intent().setComponent(HELPER).addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES).putExtra("empty", empty).putExtra("book", !own))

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

    /** The newest calls first. They are kept in memory and read again after a change, so a card opens at once. Not on the main thread. */
    fun calls(): List<PastCall> = ended.with(known ?: readCalls(), phoneBook::name)

    /** A call has ended here. On any thread. */
    fun add(call: PastCall) = ended.add(call.copy(number = CallerNumber.of(call.raw)))

    /**
     * Reads only the calls from the iPhone, unless they are no older than [age] in ms, a call is going on, or it has just failed.
     * The old ones stay until the new ones are complete. Returns when it is done.
     */
    suspend fun refresh(age: Long) = withContext(Dispatchers.IO) { if (own) readLists(age) }

    private fun readLists(age: Long) {
        synchronized(reading) {
            val phone = address ?: return
            if (busy() || !plan.due(age, SystemClock.elapsedRealtime()) || !free()) return
            val start = SystemClock.elapsedRealtime()
            val asked = Instant.now()
            val calls = runCatching { CallLists.read(phone) }
            val now = SystemClock.elapsedRealtime()
            lastRead = calls.fold({ "${it.size} calls" }, { "failed (${it.javaClass.simpleName})" }) + " in ${now - start}[ms]"
            Log.i(TAG, "reading the calls: $lastRead")
            calls.onFailure { plan.failed(now) }.onSuccess {
                // It may have gone meanwhile, and another one come.
                if (address == phone) take(it, asked, now)
            }
        }
    }

    /** The contacts, and the calls with them. The user may allow it on the iPhone only later, so it is tried again with [ask]. */
    private fun readBook() {
        synchronized(reading) {
            val phone = address ?: return
            val start = SystemClock.elapsedRealtime()
            if (busy() || bookAt > 0 && start - bookAt < BOOK_AGE_MS || !free()) return
            runCatching { CallLists.contacts(phone) }.onSuccess {
                val now = SystemClock.elapsedRealtime()
                if (address != phone) return
                phoneBook.take(it, now - start)
                if (it.isNotEmpty()) bookAt = now
                Log.i(TAG, "read ${it.size} contacts in ${now - start}[ms]")
            }.onFailure { Log.w(TAG, "cannot read the contacts from the phone: ${it.javaClass.simpleName}") }
        }
        readLists(FRESH_MS)
        readCalls()
    }

    /** Waits until Android has let go of the contacts, which takes about a second after the helper has asked for it. */
    @Suppress("DEPRECATION")
    @SuppressLint("MissingPermission")
    private fun free(): Boolean {
        val adapter = BluetoothAdapter.getDefaultAdapter() ?: return false
        repeat(FREE_TRIES) {
            if (adapter.getProfileConnectionState(PBAP_CLIENT) == BluetoothAdapter.STATE_DISCONNECTED) return true
            Thread.sleep(FREE_STEP_MS)
        }
        Log.w(TAG, "Android still holds the contacts")
        return false
    }

    /** As Android does with its copy once the iPhone has gone. */
    @Synchronized
    private fun forget() {
        phoneBook.clear()
        ended.clear()
        fetched = null
        known = null
        callsAt = null
        copy = null
        bookAt = 0
        plan.forget()
    }

    private fun takeOver() {
        if (!own) own = mayRead()
        phoneBook.own = own
    }

    private fun mayRead() = runCatching { context.packageManager.getPackageInfo(HELPER.packageName, 0).longVersionCode >= HELPER_VERSION }.getOrDefault(false)

    @Synchronized
    private fun take(calls: List<PastCall>, asked: Instant, now: Long) {
        plan.done(now)
        fetched = calls
        callsAt = asked
        // The iPhone may need a moment to note a call.
        ended.drop(asked.minusMillis(NOTED_MS))
        readCalls()
    }

    /** The calls from the iPhone itself, until Android copies them anew or removes them because the iPhone has gone. */
    private fun latest(): List<PastCall>? {
        // Android removes its copy when it lets go, but that one is still good until the iPhone has told the calls.
        if (own) return fetched ?: copy ?: copied()?.also { copy = it }
        val now = copied() ?: return fetched
        if (now != copy) {
            copy = now
            fetched = null
            callsAt = Instant.now().takeIf { now.isNotEmpty() }
            if (now.isNotEmpty()) plan.done(SystemClock.elapsedRealtime())
        }
        return fetched ?: now
    }

    /** Android copies the calls without the names, so those come from the contacts. */
    @Synchronized
    private fun readCalls(): List<PastCall> = latest()?.map { call ->
        call.copy(name = call.name.ifEmpty { phoneBook.name(CallerNumber.real(call.number)) }, number = CallerNumber.of(call.number), raw = CallerNumber.real(call.number))
    }?.also {
        if (!own && it.isEmpty() && !known.isNullOrEmpty()) ended.clear()
        known = it
    }.orEmpty()

    @SuppressLint("MissingPermission")
    private fun copied(): List<PastCall>? = if (!may(Manifest.permission.READ_CALL_LOG)) null else runCatching {
        synchronized(callWatcher) {
            if (!watching) context.contentResolver.registerContentObserver(CallLog.Calls.CONTENT_URI, true, callWatcher)
            watching = true
        }
        val columns = arrayOf(CallLog.Calls.CACHED_NAME, CallLog.Calls.NUMBER, CallLog.Calls.TYPE, CallLog.Calls.DATE)
        context.contentResolver.query(CallLog.Calls.CONTENT_URI, columns, null, null, "${CallLog.Calls.DATE} DESC")?.use {
            buildList {
                while (size < MAX_CALLS && it.moveToNext()) add(PastCall(
                    it.getString(0).orEmpty().trim(), it.getString(1).orEmpty(), PastCall.kindOf(it.getInt(2)), Instant.ofEpochMilli(it.getLong(3)),
                ))
            }
        }
    }.onFailure { Log.w(TAG, "cannot read the calls: ${it.javaClass.simpleName}") }.getOrNull()

    /** For dumpsys, from what was read before, as that runs on the main thread. It holds no names, numbers or messages. */
    fun report(): String = "iPhone data: ${if (ready()) "set up" else "not set up"}, read by ${if (own) "this app" else "Android"}, connected=$connected, " +
        "contacts=${phoneBook.report()}, calls=${known?.let { all -> "${all.size} (${all.count { it.name.isNotEmpty() }} with a name)" } ?: "not read yet"}, read again: $lastRead, messages=${box.messages.size}, " +
        "may receive messages=${may(Manifest.permission.RECEIVE_SMS)}"

    companion object {
        private const val TAG = "EchoMusePhone"
        private const val MAX_CALLS = 50
        private const val NOTED_MS = 8_000L
        private const val FRESH_MS = 60_000L
        /** Changes of the contacts can wait, as they take seconds to read. */
        private const val BOOK_AGE_MS = 6 * 3_600_000L
        private const val FREE_TRIES = 40
        private const val FREE_STEP_MS = 250L
        /** Hidden in the public SDK. */
        private const val PBAP_CLIENT = 17
        /** The first version of the helper that can keep Android from the contacts. */
        private const val HELPER_VERSION = 5L
        /** Hidden in the public SDK: names and extras of BluetoothMapClient. */
        private const val MESSAGE = "android.bluetooth.mapmce.profile.action.MESSAGE_RECEIVED"
        private const val EXTRA = "android.bluetooth.mapmce.profile.extra"
        private const val FROM_BLUETOOTH = "android.permission.BLUETOOTH_PRIVILEGED"
        /** Once the connection for the sound has settled. */
        private const val OPEN_AFTER_MS = 5_000L
        private val ASK_AFTER_MS = longArrayOf(60_000, 300_000)
        private const val ASK_ON_MS = 900_000L
        private const val REOPEN_MS = 5_000L
        private const val SETTLE_MS = 5_000L
        /** The system app of phone-calls/contacts-helper. */
        val HELPER = ComponentName("jp.nuits.echomuse.phonebook", "jp.nuits.echomuse.phonebook.ContactsReceiver")
    }
}
