// Based on https://github.com/muserooms/android (MIT License), see THIRD_PARTY_NOTICES.md.
package jp.nuits.echomuse.phone

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import java.lang.reflect.InvocationTargetException
import java.time.Instant

/**
 * The Echo Show as the Bluetooth hands-free of the iPhone: answers and ends calls. Android 11 has all of it
 * (BluetoothHeadsetClient), but not in the public SDK, so scripts/setup-phone-calls.ps1 allows hidden interfaces.
 * Works on its own thread, as the Bluetooth service can take its time. [onChange] comes from there too, and [onEnded] with each call that is over.
 */
@SuppressLint("MissingPermission")
internal class HandsFree(private val context: Context, private val phoneBook: PhoneBook, private val onEnded: (PastCall) -> Unit, private val onChange: (PhoneCall?) -> Unit) {
    private val worker by lazy { Handler(HandlerThread("hands-free").apply { start() }.looper) }
    private var client: BluetoothProfile? = null
    private var call: PhoneCall? = null
    private val watch = CallWatch()

    /** For dumpsys: why calls do not work. */
    @Volatile var problem = "not started"
        private set

    fun start() {
        val adapter = BluetoothAdapter.getDefaultAdapter() ?: return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = look()
        }
        val changes = IntentFilter().apply { CHANGES.forEach(::addAction) }
        // Without Manifest.permission.BLUETOOTH on the sender, any app could wake this up. It only looks again then.
        if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(receiver, changes, null, worker, Context.RECEIVER_EXPORTED)
        else context.registerReceiver(receiver, changes, null, worker)
        problem = "waiting for the Bluetooth service"
        val asked = adapter.getProfileProxy(context, object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) { worker.post { client = proxy; look() } }
            override fun onServiceDisconnected(profile: Int) { worker.post { client = null; look() } }
        }, HEADSET_CLIENT)
        if (!asked) problem = "no hands-free service"
    }

    fun answer() = ask("answer") { hf, phone ->
        hf.javaClass.getMethod("acceptCall", BluetoothDevice::class.java, Int::class.javaPrimitiveType).invoke(hf, phone, 0)
    }

    fun decline() = ask("decline") { hf, phone -> hf.tell("rejectCall", phone) }

    fun hangUp() = ask("hang up") { hf, phone ->
        calls(hf, phone).filter { stateOf(it) != PhoneCall.ENDED }.forEach { call ->
            hf.javaClass.getMethod("terminateCall", BluetoothDevice::class.java, call.javaClass).invoke(hf, phone, call)
        }
    }

    /** The phone makes the call. The number is not in the log. */
    fun dial(number: String) = ask("dial") { hf, phone ->
        hf.javaClass.getMethod("dial", BluetoothDevice::class.java, String::class.java).invoke(hf, phone, number) != null
    }

    /** Moves the call's sound to the iPhone, or back here. */
    fun moveToPhone() = ask("move to the phone") { hf, phone -> hf.tell("disconnectAudio", phone) }
    fun moveHere() = ask("move here") { hf, phone -> hf.tell("connectAudio", phone) }

    /** Sends the tone of one of 0 to 9, * and # to the other end. Which one is not in the log. */
    fun press(key: Char) = ask("send a tone") { hf, phone ->
        hf.javaClass.getMethod("sendDTMF", BluetoothDevice::class.java, Byte::class.javaPrimitiveType).invoke(hf, phone, key.code.toByte())
    }

    private fun ask(what: String, step: (BluetoothProfile, BluetoothDevice) -> Any?) {
        worker.post {
            val hf = client
            val phone = hf?.connectedDevices?.firstOrNull()
            if (hf == null || phone == null) { Log.w(TAG, "cannot $what: no phone"); return@post }
            runCatching { step(hf, phone) }
                .onSuccess { Log.i(TAG, "$what: ${if (it == false) "refused" else "asked"}") }
                .onFailure { Log.w(TAG, "cannot $what: ${reason(it)}") }
        }
    }

    /** Reads everything anew: the broadcasts only say that something changed. */
    private fun look() {
        val next = try {
            val hf = client
            val device = hf?.connectedDevices?.firstOrNull()
            problem = if (hf == null) "no Bluetooth service" else if (device == null) "no phone connected" else ""
            val calls = if (hf == null || device == null) emptyList() else calls(hf, device)
            watch.follow(calls.map(::live), Instant.now()).forEach(onEnded)
            if (hf == null || device == null) null else read(hf, device, calls)
        } catch (e: Exception) {
            problem = "cannot read the call: ${reason(e)}"
            Log.w(TAG, problem)
            null
        }
        if (next == call) return
        call = next
        onChange(next)
    }

    private fun read(hf: BluetoothProfile, device: BluetoothDevice, calls: List<Any>): PhoneCall? {
        val (index, stage) = PhoneCall.chosen(calls.map(::stateOf)) ?: return null
        val number = numberOf(calls[index])
        val known = call?.takeIf { it.number == number }?.name.orEmpty()
        return PhoneCall(stage, number, known.ifEmpty { phoneBook.name(number) }, soundHere = hf.tell("getAudioState", device) == AUDIO_CONNECTED)
    }

    private fun BluetoothProfile.tell(method: String, phone: BluetoothDevice): Any? =
        javaClass.getMethod(method, BluetoothDevice::class.java).invoke(this, phone)

    private fun calls(hf: BluetoothProfile, phone: BluetoothDevice): List<Any> =
        (hf.tell("getCurrentCalls", phone) as? List<*>).orEmpty().filterNotNull()

    private fun stateOf(call: Any) = call.javaClass.getMethod("getState").invoke(call) as Int

    private fun rawOf(call: Any) = call.javaClass.getMethod("getNumber").invoke(call) as? String

    private fun numberOf(call: Any) = CallerNumber.of(rawOf(call))

    private fun live(call: Any) = LiveCall(
        call.javaClass.getMethod("getUUID").invoke(call)?.toString().orEmpty(), CallerNumber.real(rawOf(call)),
        call.javaClass.getMethod("isOutgoing").invoke(call) == true, stateOf(call),
    )

    private fun reason(e: Throwable) = ((e as? InvocationTargetException)?.targetException ?: e).javaClass.simpleName

    private companion object {
        const val TAG = "EchoMusePhone"
        /** Hidden in the public SDK: BluetoothProfile.HEADSET_CLIENT, and names and values of BluetoothHeadsetClient. */
        const val HEADSET_CLIENT = 16
        const val AUDIO_CONNECTED = 2
        val CHANGES = listOf("AG_CALL_CHANGED", "AUDIO_STATE_CHANGED", "CONNECTION_STATE_CHANGED")
            .map { "android.bluetooth.headsetclient.profile.action.$it" }
    }
}
