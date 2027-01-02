package jp.nuits.echomuse.phone

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.os.Handler
import android.os.Looper
import java.io.IOException
import java.util.UUID

/** Reads only the calls from the iPhone, over a connection of its own that lasts for these few seconds. The one of Android with the contacts stays. */
internal object CallLists {
    private val LISTS = listOf("mch" to PastCall.Kind.MISSED, "ich" to PastCall.Kind.INCOMING, "och" to PastCall.Kind.OUTGOING)
    /** Of each list. The iPhone gives up to 100. */
    private const val COUNT = 50
    private const val LIMIT_MS = 20_000L

    /** The newest first, without names. Throws an [IOException] if one of the lists is missing. Not on the main thread. */
    @SuppressLint("MissingPermission")
    fun read(address: String): List<PastCall> {
        val adapter = BluetoothAdapter.getDefaultAdapter()?.takeIf { it.isEnabled } ?: throw IOException("Bluetooth is off")
        val socket = adapter.getRemoteDevice(address.uppercase()).createRfcommSocketToServiceRecord(UUID.fromString(PhoneBookAccess.UUID))
        val main = Handler(Looper.getMainLooper())
        // Only this ends a connection that does not answer.
        val giveUp = Runnable { Thread { runCatching { socket.close() } }.start() }
        main.postDelayed(giveUp, LIMIT_MS)
        try {
            socket.connect()
            val book = PhoneBookAccess(socket.inputStream, socket.outputStream)
            book.open()
            return joined(LISTS.map { (list, kind) -> CallCards.read(book.pull("telecom/$list.vcf", COUNT), kind) }).also { book.close() }
        } finally {
            main.removeCallbacks(giveUp)
            runCatching { socket.close() }
        }
    }

    /** A missed call can also be among the incoming ones, so the first of the [lists] with a call counts. */
    fun joined(lists: List<List<PastCall>>): List<PastCall> =
        lists.flatten().distinctBy { Triple(it.time, it.raw, it.kind == PastCall.Kind.OUTGOING) }.sortedByDescending { it.time }.take(COUNT)
}

/** When to read the calls again. All times are in milliseconds. */
internal class RefreshPlan {
    private var read: Long? = null
    private var failed: Long? = null

    /** Calls that are not older than [age] will do. */
    @Synchronized
    fun due(age: Long, now: Long) = read?.let { now - it < age } != true && failed?.let { now - it < minOf(age, RETRY_MS) } != true

    @Synchronized
    fun done(now: Long) { read = now; failed = null }

    @Synchronized
    fun failed(now: Long) { failed = now }

    companion object {
        const val RETRY_MS = 60_000L
    }
}
