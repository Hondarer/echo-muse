package jp.nuits.echomuse.phone

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** What a search found about the owner of a number. */
internal data class NumberFinding(
    val checkedMs: Long,
    /** Empty if nobody is known. */
    val organization: String = "",
    /** The device itself found the number and the name on a page of the organization. */
    val published: Boolean = false,
    /** How many different sites have reports about unwanted calls. */
    val reports: Int = 0,
    /** What these reports say, in a few words. */
    val about: String = "",
    val sources: List<String> = emptyList(),
) {
    val warned get() = reports >= 2

    fun fresh(now: Long) = now - checkedMs in 0 until DAY_MS * when {
        warned -> 30
        published -> 90
        else -> 7
    }

    override fun toString() = "NumberFinding(known=${organization.isNotEmpty()}, published=$published, reports=$reports)"

    internal companion object {
        const val DAY_MS = 86_400_000L
    }
}

/** [calledMs] is the last call with this number. [past] has the earlier findings that were different, the newest first. */
internal data class NumberRecord(val key: String, val finding: NumberFinding, val calledMs: Long, val past: List<NumberFinding> = emptyList()) {
    override fun toString() = "NumberRecord($finding)"
}

/** Makes the content of a file unreadable outside of the app. */
internal interface Sealer {
    fun seal(data: ByteArray): ByteArray
    fun open(sealed: ByteArray): ByteArray
}

/** With a key that never leaves the Android Keystore. */
internal class KeystoreSealer(private val alias: String) : Sealer {
    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }

    override fun seal(data: ByteArray): ByteArray = Cipher.getInstance(MODE).run {
        init(Cipher.ENCRYPT_MODE, key())
        iv + doFinal(data)
    }

    override fun open(sealed: ByteArray): ByteArray = Cipher.getInstance(MODE).run {
        init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, sealed, 0, IV_BYTES))
        doFinal(sealed, IV_BYTES, sealed.size - IV_BYTES)
    }

    private companion object {
        const val MODE = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
    }
}

/**
 * The findings about numbers that are not in the contacts, apart from those and from the history of calls. They stay on this device.
 * Not on the main thread, since it reads and writes a file.
 */
internal class NumberRecords(private val file: () -> File?, private val sealer: Sealer) {
    private class Kept(val thread: String, val records: Map<String, NumberRecord>)

    private var kept: Kept? = null

    /** Muse answers in this side chat. */
    @Synchronized
    fun thread(): String = load().also { if (file()?.exists() == false) save(it) }.thread

    @Synchronized
    fun get(key: String): NumberRecord? = load().records[key]

    @Synchronized
    fun count() = load().records.size

    /** A finding for a call at [calledMs]. */
    @Synchronized
    fun add(key: String, finding: NumberFinding, calledMs: Long): NumberRecord {
        val before = get(key)
        val earlier = before?.finding?.takeIf { it.copy(checkedMs = 0, sources = emptyList()) != finding.copy(checkedMs = 0, sources = emptyList()) }
        val record = NumberRecord(key, finding, maxOf(calledMs, before?.calledMs ?: 0), (listOfNotNull(earlier) + before?.past.orEmpty()).take(MAX_PAST))
        keep(record, calledMs)
        return record
    }

    /** Another call with a number that is known already. */
    @Synchronized
    fun called(key: String, now: Long) {
        get(key)?.let { keep(it.copy(calledMs = now), now) }
    }

    /** Also leaves the side chat for a new one. Returns false if the file is still there. */
    @Synchronized
    fun clear(): Boolean {
        kept = Kept(UUID.randomUUID().toString(), emptyMap())
        val file = file() ?: return true
        return !file.exists() || file.delete()
    }

    private fun keep(record: NumberRecord, now: Long) {
        val before = load()
        val all = (before.records - record.key + (record.key to record)).values
            .filter { now - it.calledMs < YEAR_MS }.sortedByDescending { it.calledMs }.take(MAX)
        save(Kept(before.thread, all.associateBy { it.key }))
    }

    private fun load(): Kept = kept ?: (read() ?: Kept(UUID.randomUUID().toString(), emptyMap())).also { kept = it }

    private fun read(): Kept? = try {
        file()?.takeIf { it.isFile }?.let { file ->
            val json = JSONObject(sealer.open(file.readBytes()).decodeToString())
            Kept(json.getString("thread"), json.getJSONArray("numbers").objects().map { item ->
                NumberRecord(item.getString("number"), finding(item), item.getLong("called"), item.getJSONArray("past").objects().map(::finding))
            }.associateBy { it.key })
        }
    } catch (e: Exception) {
        // Such as after the key was lost. The numbers can be looked up again.
        Log.w(TAG, "The findings about numbers cannot be read: ${e.javaClass.simpleName}")
        null
    }

    private fun save(next: Kept) {
        kept = next
        val file = file() ?: return
        try {
            val items = next.records.values.map { json(it.finding).put("number", it.key).put("called", it.calledMs).put("past", JSONArray(it.past.map(::json))) }
            val data = sealer.seal(JSONObject().put("thread", next.thread).put("numbers", JSONArray(items)).toString().encodeToByteArray())
            val fresh = File(file.path + ".new")
            fresh.writeBytes(data)
            if (!fresh.renameTo(file)) throw IOException("rename")
        } catch (e: IOException) {
            Log.w(TAG, "The findings about numbers were not saved: ${e.javaClass.simpleName}")
        } catch (e: GeneralSecurityException) {
            Log.w(TAG, "The findings about numbers were not saved: ${e.javaClass.simpleName}")
        }
    }

    private fun json(finding: NumberFinding) = JSONObject().put("checked", finding.checkedMs).put("organization", finding.organization)
        .put("published", finding.published).put("reports", finding.reports).put("about", finding.about).put("sources", JSONArray(finding.sources))

    private fun finding(json: JSONObject) = NumberFinding(
        json.getLong("checked"), json.getString("organization"), json.getBoolean("published"), json.getInt("reports"), json.getString("about"),
        json.getJSONArray("sources").let { all -> List(all.length(), all::getString) },
    )

    private fun JSONArray.objects() = List(length(), ::getJSONObject)

    private companion object {
        const val TAG = "EchoMusePhone"
        const val MAX = 500
        const val MAX_PAST = 5
        const val YEAR_MS = 365 * NumberFinding.DAY_MS
    }
}
