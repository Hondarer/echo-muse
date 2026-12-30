// Based on https://github.com/muserooms/android (MIT License), see THIRD_PARTY_NOTICES.md.
package jp.nuits.echomuse.phone

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.util.UUID

/**
 * Receives the notifications of the connected iPhone (Apple Notification Center Service). It needs no change to the
 * system: the iPhone shows "Share System Notifications" for this device once it was asked, and refuses until that is on.
 * A phone without the service is asked again now and then. [onNotice] and [onGone] come on the main thread.
 */
@SuppressLint("MissingPermission")
@Suppress("DEPRECATION") // The replacements came after Android 11.
internal class IphoneNotices(
    private val context: Context,
    onNotice: (PhoneNotice) -> Unit,
    onGone: (Int) -> Unit,
    /** The address of the phone that is connected, or null, and whether it is for its music, too. On the main thread. */
    private val onPhone: (String?, Boolean) -> Unit = { _, _ -> },
) {
    /** Where the link stands, for dumpsys and the watchdogs. */
    enum class Phase(private val text: String) {
        IDLE("idle"), CONNECTING("connecting"), CONNECTED("connected"), SUBSCRIBING("subscribing"),
        READING("reading"), RETRY("waiting to retry"), NO_SERVICE("no notice service");
        override fun toString() = text
    }

    private val main = Handler(Looper.getMainLooper())
    private var address: String? = null
    private var gatt: BluetoothGatt? = null
    private var unsupported = false
    private var retryMs = FIRST_RETRY_MS
    private val cccds = ArrayDeque<BluetoothGattDescriptor>()
    /** Commands for the control point, one written at a time. */
    private val asks = ArrayDeque<ByteArray>()
    private var asking = false
    /** Tries left for the command at the head of [asks] when the stack will not take it. */
    private var askTries = 0
    private val answer = Ancs.Answer()
    private val router = NoticeRouter(
        ask = { asks.addLast(it); gatt?.let(::askNext) },
        later = { ms, step -> main.postDelayed(step, ms) },
        onNotice = { counted++; onNotice(it) },
        onGone = onGone,
    )
    /** How many arrived, for dumpsys. */
    @Volatile private var counted = 0

    /** The last few things that happened, for dumpsys: the log drops lines when the app logs a lot. */
    private val events = ArrayDeque<String>()
    @Volatile var status = Phase.IDLE
        private set

    private fun note(what: String) {
        Log.i(TAG, what)
        val line = java.time.LocalTime.now().withNano(0).toString() + " " + what
        synchronized(events) { events.addLast(line); while (events.size > 12) events.removeFirst() }
    }

    /** For dumpsys. It holds no names or messages. */
    fun report(): List<String> = listOf("iPhone notices: $status, $counted received; ${router.counts}") + synchronized(events) { events.map { "  $it" } }

    /** Follows the phone whose music or calls come here. It can be connected for one of them alone. */
    fun start() {
        val adapter = BluetoothAdapter.getDefaultAdapter() ?: return
        val links = java.util.concurrent.ConcurrentHashMap<Int, BluetoothProfile>()
        fun look() {
            val phone = PHONE_LINKS.firstNotNullOfOrNull { id -> runCatching { links[id]?.connectedDevices?.firstOrNull()?.address }.getOrNull() }
            val music = phone != null && runCatching { links[A2DP_SINK]?.connectedDevices.orEmpty().any { it.address == phone } }.getOrDefault(false)
            main.post {
                onPhone(phone, music)
                apply(phone, phone != null)
            }
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = look()
        }
        val changes = IntentFilter(SINK_CHANGED).apply { addAction(HANDS_FREE_CHANGED) }
        // Any app could send this. It only looks again then.
        if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(receiver, changes, Context.RECEIVER_EXPORTED)
        else context.registerReceiver(receiver, changes)
        val listener = object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) { links[profile] = proxy; look() }
            override fun onServiceDisconnected(profile: Int) { links.remove(profile); look() }
        }
        // The hands-free never answers where the calls are not set up.
        for (id in PHONE_LINKS) if (!adapter.getProfileProxy(context, listener, id)) note("no Bluetooth service $id")
    }

    private fun apply(phone: String?, connected: Boolean) {
        val target = phone?.uppercase()?.takeIf { connected }
        if (target == address && gatt != null) return
        if (target != address) unsupported = false
        overLe = false
        close()
        address = target
        retryMs = FIRST_RETRY_MS
        if (target == null) status = Phase.IDLE
        else if (!unsupported) open()
        // Still no notice service on this phone: keep asking now and then.
        else main.postDelayed(retryUnsupported, UNSUPPORTED_RETRY_MS)
    }

    private fun open() {
        val addr = address ?: return
        val device = try { BluetoothAdapter.getDefaultAdapter()?.getRemoteDevice(addr) } catch (_: Exception) { null } ?: return
        note(if (overLe) "connecting over LE" else "connecting"); status = Phase.CONNECTING
        // An iPhone answers on LE only now and then, mostly while it is used. Its notices are also there over the link that
        // carries its sound (BR/EDR), which is up by now: that first, and LE for a phone that does not offer them there.
        gatt = device.connectGatt(context.applicationContext, overLe, callback,
            if (overLe) BluetoothDevice.TRANSPORT_LE else BluetoothDevice.TRANSPORT_BREDR)
        main.removeCallbacks(stuck)
        main.postDelayed(stuck, if (overLe) LE_WAIT_MS else CLASSIC_WAIT_MS)
    }

    private fun close() {
        main.removeCallbacks(setupStuck)
        discovering = false
        subscribeTries = 0
        main.removeCallbacks(reopen)
        main.removeCallbacks(stuck)
        main.removeCallbacks(retryUnsupported)
        main.removeCallbacks(writeStuck)
        refreshed = false
        gatt?.let { it.disconnect(); it.close() }
        gatt = null
        cccds.clear(); asks.clear(); asking = false; askTries = 0; answer.reset()
        router.reset()
    }

    private val reopen = Runnable { if (address != null && gatt == null && !unsupported) open() }
    /** Still not connected after a long while: start over. */
    private val stuck = Runnable {
        if (gatt != null && status == Phase.CONNECTING) {
            note("no answer")
            close()
            overLe = !overLe
            open()
        }
    }
    private var discovering = false

    private fun discover(g: BluetoothGatt, why: String) {
        discovering = true
        note("reading services ($why)")
        if (!g.discoverServices()) { note("could not read services"); dropped() }
    }

    /** Connected, but the notices never started: start over. */
    private val setupStuck = Runnable {
        if (gatt != null && status != Phase.READING) { note("setup stalled at $status; starting over"); dropped() }
    }

    /** Whether to ask the phone over LE this time, by waiting for it to show itself, instead of over the link of its sound. */
    private var overLe = false
    /** Whether this link already read its services afresh. */
    private var refreshed = false
    private val retryUnsupported = Runnable {
        if (address != null && gatt == null && unsupported) { unsupported = false; refreshed = false; overLe = false; open() }
    }

    /** BluetoothGatt.refresh, hidden in the SDK: drops the cached services so the next read is live. */
    private fun refresh(g: BluetoothGatt): Boolean =
        runCatching { g.javaClass.getMethod("refresh").invoke(g) as Boolean }.getOrDefault(false)

    private fun dropped() {
        close()
        overLe = false
        status = Phase.RETRY
        if (address == null || unsupported) return
        main.postDelayed(reopen, retryMs)
        retryMs = (retryMs * 2).coerceAtMost(MAX_RETRY_MS)
    }

    private fun subscribeNext(g: BluetoothGatt) {
        val d = cccds.removeFirstOrNull() ?: run { note("reading notices"); status = Phase.READING; retryMs = FIRST_RETRY_MS; return }
        subscribe(g, d)
    }

    private var subscribeTries = 0

    private fun subscribe(g: BluetoothGatt, d: BluetoothGattDescriptor) {
        g.setCharacteristicNotification(d.characteristic, true)
        d.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        if (!g.writeDescriptor(d)) dropped()
    }

    /**
     * Writes the next command to the control point, one at a time. A command the stack will not take
     * now is tried again shortly, a few times; a write that never completes is given up on, so the
     * commands after it still go.
     */
    private fun askNext(g: BluetoothGatt) {
        if (asking || g != gatt) return
        val ask = asks.firstOrNull() ?: return
        val cp = g.getService(SERVICE)?.getCharacteristic(CONTROL_POINT) ?: run { asks.clear(); return }
        cp.value = ask
        if (g.writeCharacteristic(cp)) {
            asks.removeFirst(); askTries = 0; asking = true
            main.removeCallbacks(writeStuck)
            main.postDelayed(writeStuck, WRITE_WAIT_MS)
        } else if (++askTries < ASK_TRIES) {
            main.postDelayed({ askNext(g) }, ASK_RETRY_MS)
        } else {
            note("a command was not taken; skipped")
            asks.removeFirst(); askTries = 0
            askNext(g)
        }
    }

    /** The phone never confirmed a write: go on with the next command, and drop a half answer. */
    private val writeStuck = Runnable {
        val g = gatt ?: return@Runnable
        if (!asking) return@Runnable
        note("a command went unanswered")
        asking = false; answer.reset()
        askNext(g)
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            main.post {
                if (g != gatt) return@post
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    main.removeCallbacks(stuck)
                    note("connected"); this@IphoneNotices.status = Phase.CONNECTED
                    // Bigger packets first; the answer does not always come, so read the services anyway soon.
                    if (!g.requestMtu(MTU)) discover(g, "no mtu")
                    else main.postDelayed({ if (g == gatt && !discovering) discover(g, "mtu unanswered") }, MTU_WAIT_MS)
                    main.postDelayed(setupStuck, SETUP_WAIT_MS)
                } else {
                    note("link closed ($status)")
                    dropped()
                }
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
            main.post {
                if (g == gatt && !discovering) discover(g, "mtu $mtu")
            }
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            main.post {
                if (g != gatt) return@post
                val service = g.getService(SERVICE)
                if (service == null) {
                    // The services may be an old copy: read them afresh once before deciding.
                    if (!refreshed && refresh(g)) {
                        refreshed = true
                        note("no notice service; reading services again")
                        main.postDelayed({ if (g == gatt) g.discoverServices() }, 600L)
                        return@post
                    }
                    if (!overLe) {
                        note("no notice service here; trying LE")
                        close()
                        overLe = true
                        open()
                        return@post
                    }
                    // Not an iPhone, or it shares no notifications yet: try again now and then.
                    note("the phone offers no notices")
                    unsupported = true
                    this@IphoneNotices.status = Phase.NO_SERVICE
                    close()
                    main.postDelayed(retryUnsupported, UNSUPPORTED_RETRY_MS)
                    return@post
                }
                listOf(DATA_SOURCE, NOTIFICATION_SOURCE).forEach { uuid ->
                    service.getCharacteristic(uuid)?.getDescriptor(CCCD)?.let { cccds.addLast(it) }
                }
                note("subscribing"); this@IphoneNotices.status = Phase.SUBSCRIBING
                subscribeNext(g)
            }
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            main.post {
                if (g != gatt) return@post
                if (status in OLD_TABLE && !refreshed && refresh(g)) {
                    // The stack may have kept an old table of the phone's services, as after the phone restarts:
                    // drop it and read them again.
                    refreshed = true
                    cccds.clear()
                    subscribeTries = 0
                    note("old service table; reading services again")
                    main.postDelayed({ if (g == gatt) discover(g, "fresh table") }, 600L)
                } else if (status != BluetoothGatt.GATT_SUCCESS) {
                    // Right after connecting, iOS can refuse while the link is still being encrypted:
                    // try the same subscription again a little later before giving up.
                    if (subscribeTries < SUBSCRIBE_TRIES) {
                        subscribeTries++
                        note("subscription refused ($status); trying again")
                        main.postDelayed({ if (g == gatt) subscribe(g, d) }, SUBSCRIBE_WAIT_MS)
                    } else {
                        // iOS keeps refusing until "Share System Notifications" is on for this device.
                        note("the phone does not share notifications ($status)")
                        dropped()
                    }
                } else { subscribeTries = 0; subscribeNext(g) }
            }
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) {
            main.post {
                if (g != gatt) return@post
                main.removeCallbacks(writeStuck)
                asking = false
                askNext(g)
            }
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            val v = c.value?.copyOf() ?: return
            main.post {
                    if (g != gatt) return@post
                    when (c.uuid) {
                        NOTIFICATION_SOURCE -> Ancs.event(v)?.let(router::onEvent)
                        DATA_SOURCE -> answer.add(v, android.os.SystemClock.elapsedRealtime())?.let(router::onReply)
                    }
            }
        }
    }

    companion object {
        private const val TAG = "EchoMusePhone"
        /** Hidden in the public SDK: A2DP_SINK and HEADSET_CLIENT of BluetoothProfile, and the changes of the two. */
        private const val A2DP_SINK = 11
        private val PHONE_LINKS = listOf(A2DP_SINK, 16)
        private const val HANDS_FREE_CHANGED = "android.bluetooth.headsetclient.profile.action.CONNECTION_STATE_CHANGED"
        private const val SINK_CHANGED = "android.bluetooth.a2dp-sink.profile.action.CONNECTION_STATE_CHANGED"
        private val SERVICE = UUID.fromString("7905F431-B5CE-4E99-A40F-4B1E122D00D0")
        private val NOTIFICATION_SOURCE = UUID.fromString("9FBF120D-6301-42D9-8C58-25E699A21DBD")
        private val CONTROL_POINT = UUID.fromString("69D1D8F3-45E1-49A8-9821-9BBDFDAAD9D9")
        private val DATA_SOURCE = UUID.fromString("22EAC6E9-24D6-4BB5-BE44-B36ACE7C7BFB")
        private val CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        private const val MTU = 185
        private const val WRITE_WAIT_MS = 5_000L
        private const val ASK_TRIES = 3
        private const val ASK_RETRY_MS = 500L
        /** A phone that showed no notice service is asked again this often. */
        private const val UNSUPPORTED_RETRY_MS = 600_000L
        private const val LE_WAIT_MS = 300_000L
        private const val CLASSIC_WAIT_MS = 30_000L
        private const val MTU_WAIT_MS = 3_000L
        private const val SUBSCRIBE_TRIES = 3
        /** ATT "invalid handle": the characteristic is not where the cached table says. */
        private const val GATT_INVALID_HANDLE = 1
        /** Also what the phone says when it does not share its notifications. */
        private const val GATT_WRITE_NOT_PERMITTED = 3
        /** Answers to a write that went to the wrong place, when the table of services is old. */
        private val OLD_TABLE = setOf(GATT_INVALID_HANDLE, GATT_WRITE_NOT_PERMITTED)
        private const val SUBSCRIBE_WAIT_MS = 2_000L
        private const val SETUP_WAIT_MS = 30_000L
        private const val FIRST_RETRY_MS = 10_000L
        private const val MAX_RETRY_MS = 300_000L
    }
}
