package jp.nuits.echomuse.service

import jp.nuits.muse.protocol.LinkSession
import jp.nuits.muse.protocol.NoiseHeader
import jp.nuits.muse.protocol.NoiseServiceType
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** The SDK reads only the avatar from the identity of Muse. This tells what else is there, such as the colors of the Muse app. */
internal object MuseIdentity {
    private const val PATH = "/api/gadget/identity"
    private val color = Regex("#[0-9a-fA-F]{6}([0-9a-fA-F]{2})?")

    /** Field names, value types and colors, without any other value. */
    suspend fun describe(session: LinkSession): String {
        val headers = listOf(NoiseHeader("x-request-id", UUID.randomUUID().toString()), NoiseHeader("x-app-id", "musegadget"))
        val (status, body) = session.request("GET", PATH, ByteArray(0), headers, NoiseServiceType.GADGET, 15_000L)
        if (status != 200) return "identity status=$status"
        return describe(JSONObject(String(body)))
    }

    internal fun describe(identity: JSONObject) =
        (listOf("identity ${ChatWatchLog.shape(identity, 0)}") + colors(identity, "")).joinToString(" ")

    private fun colors(value: Any?, path: String): List<String> = when (value) {
        is JSONObject -> value.keys().asSequence().toList().sorted().flatMap { colors(value.opt(it), if (path.isEmpty()) it else "$path.$it") }
        is JSONArray -> (0 until value.length()).flatMap { colors(value.opt(it), "$path[$it]") }
        is String -> if (color.matches(value)) listOf("$path=$value") else emptyList()
        else -> emptyList()
    }
}
