package jp.nuits.echomuse.service

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException

class PostalCodesTest {
    private val asked = mutableListOf<String>()
    private val asset = File("src/main/assets/municipalities.tsv")

    private fun address(prefecture: String, city: String, prefectureEnglish: String, cityEnglish: String) =
        """{"ja": {"prefecture": "$prefecture", "address1": "$city", "address2": "x"},
            "en": {"prefecture": "$prefectureEnglish", "address1": "$cityEnglish"}}"""

    private fun find(vararg addresses: String, status: Int = 200) = find(status, """{"addresses": [${addresses.joinToString()}]}""")

    private fun find(status: Int, body: String) = runBlocking {
        PostalCodes({ asset.readLines().asSequence() }) { url ->
            asked += url.toString()
            WebText.Reply(status, body)
        }.find("1000001")
    }

    @Test fun findsTheCityAndItsPosition() {
        val tokyo = address("東京都", "千代田区", "Tokyo", "Chiyoda-ku")
        val region = find(tokyo, tokyo).single()
        assertEquals(listOf("https://jp-postal-code-api.ttskch.com/api/v1/1000001.json"), asked)
        assertEquals("東京都 千代田区", region.fullName(true))
        assertEquals("Chiyoda, Tokyo", region.fullName(false))
        assertEquals(35.69, region.latitude, 0.05)
        assertEquals(139.75, region.longitude, 0.05)
        assertEquals(region, Region.fromJson(region.toJson()))
    }

    @Test fun offersEveryCityOfASharedCode() {
        val regions = find(
            address("福岡県", "糟屋郡宇美町", "Fukuoka", "Umi-machi, Kasuya-gun"),
            address("埼玉県", "さいたま市大宮区", "Saitama", "Oomiya-ku, Saitama-shi"),
        )
        assertEquals(listOf("宇美町", "さいたま市大宮区"), regions.map { it.shortName(true) })
        assertEquals(listOf("Umi", "Oomiya, Saitama"), regions.map { it.shortName(false) })
    }

    @Test fun acceptsBothSpellingsOfACity() {
        assertEquals("茅ヶ崎市", find(address("神奈川県", "茅ヶ崎市", "Kanagawa", "Chigasaki-shi")).single().city)
    }

    @Test fun tellsUnknownCodesFromFailures() {
        assertEquals(emptyList<Region>(), find(404, "<html>"))
        for ((status, body) in listOf(500 to "", 200 to "<html>", 200 to """{"addresses": [{}]}""")) {
            assertThrows(body, IOException::class.java) { find(status, body) }
        }
    }

    @Test fun ignoresADamagedSetting() {
        assertNull(Region.fromJson("{}"))
        assertNull(Region.fromJson(""))
    }

    @Test fun bundlesAPositionInJapanForEveryCity() {
        val lines = asset.readLines().map { it.split('\t') }
        assertTrue(lines.size > 1800)
        assertEquals(lines.size, lines.distinctBy { it[0] }.size)
        for ((name, latitude, longitude) in lines) {
            assertTrue(name, latitude.toDouble() in 24.0..46.0 && longitude.toDouble() in 122.0..154.0)
            assertEquals(PostalCodes.key(name), name)
        }
    }
}
