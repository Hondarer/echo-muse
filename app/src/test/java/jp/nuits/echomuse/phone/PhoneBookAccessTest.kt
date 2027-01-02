package jp.nuits.echomuse.phone

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.time.Instant
import java.time.ZoneId

class PhoneBookAccessTest {
    private fun bytes(hex: String) = hex.replace(" ", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private val opened = bytes("A0 000C 10 00 2000 CB 00000007")

    @Test fun asksForOneListAndJoinsItsParts() {
        val sent = ByteArrayOutputStream()
        val access = PhoneBookAccess(ByteArrayInputStream(opened + bytes("90 0008 48 0005 4142") + bytes("A0 0007 49 0004 43") + bytes("A0 0003")), sent)
        access.open()
        assertArrayEquals(bytes("80 001A 10 00 2000 46 0013 796135f0f0c511d809660800200c9a66"), sent.toByteArray())
        sent.reset()
        assertEquals("ABC", access.pull("telecom/ich.vcf", 50))
        val request = sent.toByteArray()
        assertArrayEquals("only this list", bytes("83") + bytes("%04X".format(request.size - 8)) + bytes("CB 00000007 01 0023") + "telecom/ich.vcf\u0000".toByteArray(Charsets.UTF_16BE) +
            bytes("42 0012") + "x-bt/phonebook\u0000".toByteArray() + bytes("4C 000A 07 01 01 04 02 0032") + bytes("83 0008 CB 00000007"), request)
        access.close()
    }

    @Test fun aRefusalOrAnEndIsAnError() {
        fun access(answer: String) = PhoneBookAccess(ByteArrayInputStream(bytes(answer)), ByteArrayOutputStream())
        assertThrows(IOException::class.java) { access("C3 0007 10 00 2000").open() }
        assertThrows(IOException::class.java) { access("A0 00").open() }
        assertThrows(IOException::class.java) { access("C4 0003").pull("telecom/ich.vcf", 50) }
        assertThrows(IOException::class.java) { access("A0 0006 49 0009").pull("telecom/ich.vcf", 50) }
    }

    @Test fun readsTheCalls() {
        val cards = "BEGIN:VCARD\r\nVERSION:3.0\r\nN:;;;;\r\nTEL;TYPE=CELL:+81 90-0000-\r\n 0000\r\nX-IRMC-CALL-DATETIME;TYPE=RECEIVED:20270102T132755\r\nEND:VCARD\r\n" +
            "BEGIN:VCARD\r\nTEL:\r\nX-IRMC-CALL-DATETIME;RECEIVED:20270102T042755Z\r\nEND:VCARD\r\nBEGIN:VCARD\r\nTEL:117\r\nEND:VCARD\r\n"
        val calls = CallCards.read(cards, PastCall.Kind.INCOMING, ZoneId.of("Asia/Tokyo"))
        assertEquals(listOf("+81 90-0000-0000", ""), calls.map { it.raw })
        assertTrue(calls.all { it.time == Instant.parse("2027-01-02T04:27:55Z") && it.kind == PastCall.Kind.INCOMING })
    }
}
