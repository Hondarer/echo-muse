package jp.nuits.echomuse.service

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException

/** A Japanese city, ward, town or village found by its postal code. */
data class Region(
    val postalCode: String,
    val prefecture: String,
    val city: String,
    val prefectureEnglish: String,
    val cityEnglish: String,
    val latitude: Double,
    val longitude: Double,
) {
    /** The name for the weather card. Towns and villages leave out their county or island. */
    fun shortName(japanese: Boolean): String =
        if (japanese) city.replace(Regex("^(.+?郡|三宅島|八丈島)(?=.+[町村]$)"), "") else cityEnglish

    fun fullName(japanese: Boolean): String =
        if (japanese) "$prefecture $city" else "$cityEnglish, $prefectureEnglish"

    fun toJson(): String = JSONObject()
        .put("postalCode", postalCode).put("prefecture", prefecture).put("city", city)
        .put("prefectureEnglish", prefectureEnglish).put("cityEnglish", cityEnglish)
        .put("latitude", latitude).put("longitude", longitude).toString()

    companion object {
        fun fromJson(text: String): Region? = runCatching {
            val json = JSONObject(text)
            Region(
                json.getString("postalCode"), json.getString("prefecture"), json.getString("city"),
                json.getString("prefectureEnglish"), json.getString("cityEnglish"),
                json.getDouble("latitude"), json.getDouble("longitude"),
            )
        }.getOrNull()
    }
}

/**
 * Looks up postal codes. The web service returns names only, so [positions] adds the position of each
 * city. It reads lines of "prefecture and city, latitude, longitude", divided by tabs.
 */
internal class PostalCodes(
    private val positions: () -> Sequence<String>,
    private val get: suspend (HttpUrl) -> WebText.Reply = WebText::get,
) {
    /** The cities that share [code]. Empty when the code is not in use. */
    suspend fun find(code: String): List<Region> {
        require(code.length == LENGTH && code.all { it in '0'..'9' })
        val reply = get("https://jp-postal-code-api.ttskch.com/api/v1/$code.json".toHttpUrl())
        if (reply.status == 404) return emptyList()
        if (reply.status != 200) throw IOException("HTTP ${reply.status}")
        return try {
            regions(code, JSONObject(reply.body).getJSONArray("addresses"))
        } catch (e: JSONException) {
            throw IOException(e)
        }
    }

    private fun regions(code: String, addresses: JSONArray): List<Region> {
        val names = (0 until addresses.length()).map(addresses::getJSONObject)
            .distinctBy { it.getJSONObject("ja").run { getString("prefecture") + getString("address1") } }
        val keys = names.map { it.getJSONObject("ja").run { key(getString("prefecture") + getString("address1")) } }
        val found = positions().map { it.split('\t') }.filter { it.size == 3 && it[0] in keys }.associateBy { it[0] }
        return names.zip(keys).mapNotNull { (address, key) ->
            val position = found[key] ?: return@mapNotNull null
            val ja = address.getJSONObject("ja")
            val en = address.optJSONObject("en")
            val prefecture = ja.getString("prefecture")
            val city = ja.getString("address1")
            Region(
                code, prefecture, city,
                en?.optString("prefecture").orEmpty().ifBlank { prefecture },
                english(en?.optString("address1").orEmpty()).ifBlank { city },
                position[1].toDouble(), position[2].toDouble(),
            )
        }
    }

    companion object {
        const val LENGTH = 7

        /** The same city is written with either character, depending on the source. */
        fun key(name: String) = name.replace('ヶ', 'ケ').replace('惠', '恵')

        /** "Oomiya-ku, Saitama-shi" becomes "Oomiya, Saitama", and a county is left out. */
        fun english(name: String): String = name.split(',').map { it.trim() }
            .filter { it.isNotEmpty() && !it.endsWith("-gun") }
            .joinToString(", ") { it.replace(Regex("-(ku|shi|cho|chou|machi|mura|son)$"), "") }
    }
}
