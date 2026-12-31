package jp.nuits.echomuse.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DialTest {
    @Test fun onlyANumberIsDialed() {
        assertEquals("0900000000", DialNumber.of("090-000 0000"))
        assertEquals("+819000000000", DialNumber.of("+81 90-0000-0000"))
        for (number in listOf("117", "#9110", "1860300000000")) assertEquals(number, DialNumber.of(number))
        // Empty would call the last number again, and codes change settings.
        for (nothing in listOf("", "-1", "-", "+", "12", "*#06#", "**21*0300000000#", "Withheld", "030+000")) assertEquals(nothing, "", DialNumber.of(nothing))
    }

    @Test fun emergencyAndAbroad() {
        for (number in listOf("110", "118", "119", "112", "911", "1-1-9", "184110", "186119")) assertTrue(number, DialNumber.emergency(number))
        for (number in listOf("117", "184", "#9110", "0312345119", "1190")) assertFalse(number, DialNumber.emergency(number))
        for (number in listOf("+44 20 7946 0000", "010442079460000")) assertTrue(number, DialNumber.abroad(number))
        for (number in listOf("+81 3-0000-0000", "03-0000-0000", "0100")) assertEquals(number, number == "0100", DialNumber.abroad(number))
    }

    private fun one(name: String, reading: String = "") = PhoneContact(name, "03", "", reading)

    @Test fun contactsStandWhereTheyAreRead() {
        val rows = listOf("アオイ" to 0, "ヴェルデ" to 0, "がくと" to 1, "ザラ" to 2, "っば" to 3, "ぱく" to 5, "ミホン" to 6, "ゃ" to 7, "りん" to 8, "わ" to 9, "ん" to 9)
        for ((reading, row) in rows) assertEquals(reading, row, KanaIndex.of(one("漢字", reading)))
        assertEquals(6, KanaIndex.of(one("みほん")))
        assertEquals(null, KanaIndex.of(one("見本")))
        assertEquals(listOf("青木", "さくら", "見本", "Bob", "漢字").toSet(), KanaIndex.sorted(listOf(one("漢字"), one("Bob"), one("見本", "みほん"), one("さくら"), one("青木", "アオキ"))).map { it.name }.toSet())
        assertEquals(listOf("青木", "さくら", "見本"), KanaIndex.sorted(listOf(one("漢字"), one("Bob"), one("見本", "みほん"), one("さくら"), one("青木", "アオキ"))).map { it.name }.take(3))
        assertFalse(KanaIndex.useful(List(20) { one("見本") }))
        assertTrue("half of them", KanaIndex.useful(List(20) { one("見本", if (it % 2 == 0) "みほん" else "") }))
    }
}
