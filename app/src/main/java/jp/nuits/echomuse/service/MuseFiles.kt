package jp.nuits.echomuse.service

import jp.nuits.muse.protocol.CommandFailure
import jp.nuits.muse.protocol.LinkSession
import jp.nuits.muse.protocol.NoiseHeader
import kotlinx.coroutines.TimeoutCancellationException
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.UUID

/** Saves files on the Muse VM, where Muse can open them. The official SDK's camera uses the same request. */
internal object MuseFiles {
    private const val PATH = "/fs/upload"
    private const val TIMEOUT_MS = 40_000L

    /** Returns the path under which the VM keeps the file. */
    suspend fun upload(session: LinkSession, path: String, type: String, bytes: ByteArray): String {
        val boundary = "echomuse-" + UUID.randomUUID()
        val headers = listOf(
            NoiseHeader("x-request-id", UUID.randomUUID().toString()),
            NoiseHeader("x-app-id", "musegadget"),
            NoiseHeader("Content-Type", "multipart/form-data; boundary=$boundary"),
        )
        val (status, answer) = try {
            session.request("POST", PATH, body(boundary, path, type, bytes), headers, timeoutMs = TIMEOUT_MS)
        } catch (_: TimeoutCancellationException) {
            throw failed("no answer in time")
        } catch (_: IOException) {
            throw failed("disconnected")
        }
        if (status !in 200..299) throw failed("HTTP $status")
        return savedPath(answer) ?: path
    }

    private fun failed(why: String) = CommandFailure("upload_failed", "Could not save the file on the VM: $why")

    fun body(boundary: String, path: String, type: String, bytes: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(bytes.size + 512)
        fun text(value: String) = out.write(value.toByteArray())
        text("--$boundary\r\nContent-Disposition: form-data; name=\"path\"\r\n\r\n$path\r\n")
        text("--$boundary\r\nContent-Disposition: form-data; name=\"overwrite\"\r\n\r\ntrue\r\n")
        text("--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"${path.substringAfterLast('/')}\"\r\n")
        text("Content-Type: $type\r\n\r\n")
        out.write(bytes)
        text("\r\n--$boundary--\r\n")
        return out.toByteArray()
    }

    /** The path in the answer of the VM, or null if it names none. */
    fun savedPath(answer: ByteArray): String? = try {
        val json = JSONObject(answer.decodeToString())
        ((json.optJSONObject("result") ?: json).opt("path") as? String)?.takeIf { it.isNotBlank() }
    } catch (_: JSONException) {
        null
    }
}
