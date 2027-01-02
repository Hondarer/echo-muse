package jp.nuits.echomuse.phone

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * Asks a phone for one of its lists by the Phone Book Access Profile of Bluetooth (PBAP), which is OBEX over an open connection.
 * Android 11 has this only as one step that copies all contacts too. Blocks, so the caller closes the connection if it takes too long.
 */
internal class PhoneBookAccess(input: InputStream, private val output: OutputStream) : Closeable {
    private val input = DataInputStream(input)
    private var connection = ByteArray(0)
    private class Answer(val code: Int, val headers: Map<Int, ByteArray>)

    /** With [features], it also says what it can do, as a phone with version 1.2 of the profile may want. */
    fun open(features: Int? = null) {
        send(CONNECT, byteArrayOf(0x10, 0, (MAX_PACKET shr 8).toByte(), MAX_PACKET.toByte()) + header(TARGET, SERVICE) +
            (features?.let { header(PARAMETERS, byteArrayOf(0x10, 4) + ByteArray(4) { i -> (it shr (24 - 8 * i)).toByte() }) } ?: ByteArray(0)))
        val answer = receive(fixed = 4)
        if (answer.code != OK) throw IOException("the phone refused: ${answer.code.toString(16)}")
        connection = answer.headers[CONNECTION]?.let { byteArrayOf(CONNECTION.toByte()) + it } ?: ByteArray(0)
    }

    /** The newest [count] entries of the list at [path], such as telecom/ich.vcf, as vCards. */
    fun pull(path: String, count: Int): String {
        val name = (path + "\u0000").toByteArray(Charsets.UTF_16BE)
        // vCard 3.0, and at most so many.
        val wanted = byteArrayOf(0x07, 1, 1, 0x04, 2, (count shr 8).toByte(), count.toByte())
        var request = connection + header(NAME, name) + header(TYPE, "x-bt/phonebook\u0000".toByteArray()) + header(PARAMETERS, wanted)
        val all = ByteArrayOutputStream()
        while (true) {
            send(GET, request)
            val answer = receive()
            if (answer.code != OK && answer.code != CONTINUE) throw IOException("no list: ${answer.code.toString(16)}")
            answer.headers[BODY]?.let(all::write)
            answer.headers[END_OF_BODY]?.let(all::write)
            if (all.size() > MAX_LIST) throw IOException("the list is too long")
            if (answer.code == OK) return all.toString("UTF-8")
            request = connection
        }
    }

    override fun close() {
        runCatching {
            send(DISCONNECT, connection)
            receive()
        }
    }

    private fun header(id: Int, value: ByteArray) = (value.size + 3).let { byteArrayOf(id.toByte(), (it shr 8).toByte(), it.toByte()) } + value

    private fun send(code: Int, rest: ByteArray) {
        val size = rest.size + 3
        output.write(byteArrayOf(code.toByte(), (size shr 8).toByte(), size.toByte()) + rest)
        output.flush()
    }

    private fun receive(fixed: Int = 0): Answer {
        val code = input.readUnsignedByte()
        val rest = ByteArray((input.readUnsignedShort() - 3).also { if (it < 0) throw IOException("bad length") }).also(input::readFully)
        val headers = HashMap<Int, ByteArray>()
        var at = minOf(fixed, rest.size)
        while (at < rest.size) {
            val id = rest[at].toInt() and 0xFF
            // The two highest bits say how long the value is.
            val (skip, size) = when (id shr 6) {
                2 -> 1 to 1
                3 -> 1 to 4
                else -> if (at + 3 > rest.size) throw IOException("bad header") else 3 to ((rest[at + 1].toInt() and 0xFF shl 8) or (rest[at + 2].toInt() and 0xFF)) - 3
            }
            if (size < 0 || at + skip + size > rest.size) throw IOException("bad header")
            headers[id] = headers[id]?.plus(rest.copyOfRange(at + skip, at + skip + size)) ?: rest.copyOfRange(at + skip, at + skip + size)
            at += skip + size
        }
        return Answer(code, headers)
    }

    companion object {
        /** The service of a phone that gives its contacts and calls. */
        const val UUID = "0000112f-0000-1000-8000-00805f9b34fb"
        private const val CONNECT = 0x80
        private const val DISCONNECT = 0x81
        private const val GET = 0x83
        private const val OK = 0xA0
        private const val CONTINUE = 0x90
        private const val NAME = 0x01
        private const val TYPE = 0x42
        private const val TARGET = 0x46
        private const val BODY = 0x48
        private const val END_OF_BODY = 0x49
        private const val PARAMETERS = 0x4C
        private const val CONNECTION = 0xCB
        private const val MAX_PACKET = 0x2000
        private const val MAX_LIST = 16_000_000
        private val SERVICE = "796135f0f0c511d809660800200c9a66".chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    }
}

/** The calls in the vCards of a list of calls. */
internal object CallCards {
    private val TIME = Regex("""(\d{4})-?(\d{2})-?(\d{2})T(\d{2}):?(\d{2}):?(\d{2})(Z?)""")
    private val COMPACT = DateTimeFormatter.ofPattern("yyyyMMddHHmmss")

    /** [kind] is that of the list. Calls without a time are left out. */
    fun read(cards: String, kind: PastCall.Kind, zone: ZoneId = ZoneId.systemDefault()): List<PastCall> {
        val calls = mutableListOf<PastCall>()
        var number = ""
        var time: Instant? = null
        // A long line goes on in the next one after a space.
        for (line in cards.replace("\r\n", "\n").replace("\n ", "").replace("\n\t", "").lines()) {
            val property = line.substringBefore(':').substringBefore(';').substringAfter('.').uppercase()
            val value = line.substringAfter(':', "").trim()
            when (property) {
                "BEGIN" -> { number = ""; time = null }
                "TEL" -> if (number.isEmpty()) number = value.removePrefix("tel:")
                "X-IRMC-CALL-DATETIME" -> time = time(value, zone)
                "END" -> time?.let { calls += PastCall("", number, kind, it, CallerNumber.real(number)) }
            }
        }
        return calls
    }

    private fun time(text: String, zone: ZoneId): Instant? = TIME.matchEntire(text)?.let { match ->
        runCatching {
            val local = LocalDateTime.parse(match.groupValues.subList(1, 7).joinToString(""), COMPACT)
            local.atZone(if (match.groupValues[7].isEmpty()) zone else ZoneOffset.UTC).toInstant()
        }.getOrNull()
    }
}
