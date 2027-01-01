package jp.nuits.echomuse.service

import jp.nuits.muse.protocol.CommandFailure
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.Proxy
import java.net.UnknownHostException
import java.nio.charset.Charset
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Reads pictures from the web. Chat contents choose the address, so only public servers are contacted,
 * over https, without cookies, and within limits on redirects, size and time.
 */
internal class WebPictures(private val get: suspend (HttpUrl, Int) -> Reply = ::request) {
    /** [location] is set for a redirect only. [cut] means that the body was longer than the limit. */
    class Reply(val status: Int, val location: String?, val html: Boolean, val body: ByteArray, val cut: Boolean, val charset: Charset? = null)

    /** The bytes of an image, or of the preview image that a web page names. */
    suspend fun load(address: String): ByteArray = try {
        withTimeout(TIMEOUT_MS) {
            val start = httpsUrl(address) ?: throw CommandFailure("bad_params", "Provide an https:// address")
            val (url, reply) = follow(start)
            if (!reply.html) return@withTimeout image(reply)
            val preview = PageImage.find(reply.body.decodeToString(), url)
                ?: throw CommandFailure("no_image", "The page names no preview image. Provide the address of the image itself")
            val (_, picture) = follow(preview)
            if (picture.html) throw CommandFailure("not_image", "The address does not lead to an image")
            image(picture)
        }
    } catch (_: TimeoutCancellationException) {
        throw CommandFailure("timeout", "The web server took too long")
    } catch (_: BlockedAddress) {
        throw CommandFailure("blocked_address", "The address does not lead to a public web server")
    } catch (_: IOException) {
        throw CommandFailure("download_failed", "Could not download the image")
    }

    /** The address and the source of a web page, after its redirects. Only its start if it is long. */
    suspend fun page(address: String): Pair<HttpUrl, String> {
        val start = httpsUrl(address) ?: throw CommandFailure("bad_params", "Provide an https:// address")
        try {
            // Nothing but a page is of use, so the rest is not read.
            val (url, reply) = follow(start, maxBytes = 1)
            if (!reply.html) throw CommandFailure("not_page", "The address does not lead to a web page")
            return url to reply.body.toString(reply.charset ?: PageText.charset(reply.body))
        } catch (_: BlockedAddress) {
            throw CommandFailure("blocked_address", "The address does not lead to a public web server")
        } catch (_: IOException) {
            throw CommandFailure("download_failed", "Could not read the page")
        }
    }

    private fun image(reply: Reply): ByteArray {
        if (reply.cut) throw CommandFailure("too_large", "The image exceeds 4 MiB")
        return reply.body
    }

    private suspend fun follow(start: HttpUrl, maxBytes: Int = MusePictures.MAX_BYTES): Pair<HttpUrl, Reply> {
        var url = start
        repeat(MAX_REDIRECTS + 1) {
            WebAddress.checkLiteral(url.host)
            val reply = get(url, maxBytes)
            if (reply.location == null) {
                if (reply.status !in 200..299) {
                    throw CommandFailure("download_failed", "The web server returned HTTP ${reply.status}")
                }
                return url to reply
            }
            val next = url.resolve(reply.location)
            // A redirect to http is refused rather than changed, because the server asked for it.
            if (next == null || !allowed(next)) throw BlockedAddress()
            url = next
        }
        throw CommandFailure("download_failed", "Too many redirects")
    }

    companion object {
        const val MAX_REDIRECTS = 3
        const val TIMEOUT_MS = 25_000L
        /** Preview tags are near the start of a page, so the rest is not read. */
        private const val MAX_PAGE_BYTES = 1024 * 1024
        private const val MAX_ADDRESS = 4096

        private fun allowed(url: HttpUrl) =
            url.isHttps && url.port == 443 && url.username.isEmpty() && url.password.isEmpty()

        /** Pages often still name http addresses. They are read over https or not at all. */
        fun httpsUrl(address: String, base: HttpUrl? = null): HttpUrl? {
            if (address.length > MAX_ADDRESS) return null
            val url = (if (base == null) address.trim().toHttpUrlOrNull() else base.resolve(address.trim())) ?: return null
            val https = if (url.isHttps) url else if (url.port == 80) url.newBuilder().scheme("https").port(443).build() else return null
            return https.takeIf(::allowed)
        }

        private val client by lazy {
            OkHttpClient.Builder()
                .dns(object : Dns {
                    override fun lookup(hostname: String) = WebAddress.publicOnly(Dns.SYSTEM.lookup(hostname))
                })
                // A proxy would look up names itself and bypass the address check.
                .proxy(Proxy.NO_PROXY)
                .cookieJar(CookieJar.NO_COOKIES)
                .followRedirects(false)
                .followSslRedirects(false)
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(10, TimeUnit.SECONDS)
                .callTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .build()
        }

        private suspend fun request(url: HttpUrl, maxBytes: Int): Reply = suspendCancellableCoroutine { waiting ->
            val call = client.newCall(
                Request.Builder().url(url)
                    .header("Accept", "image/webp,image/png,image/jpeg,image/gif,text/html;q=0.8")
                    .header("User-Agent", "Mozilla/5.0 (compatible; EchoMuse)")
                    .build(),
            )
            waiting.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = waiting.resumeWithException(e)
                override fun onResponse(call: Call, response: Response) {
                    val reply = try {
                        response.use { read(it, maxBytes) }
                    } catch (e: IOException) {
                        return waiting.resumeWithException(e)
                    }
                    waiting.resume(reply)
                }
            })
        }

        private fun read(response: Response, maxBytes: Int): Reply {
            val location = if (response.isRedirect) response.header("Location") else null
            val type = response.body?.contentType()
            val html = type?.subtype?.contains("html") == true
            if (location != null || !response.isSuccessful) return Reply(response.code, location, html, ByteArray(0), false)
            val limit = if (html) MAX_PAGE_BYTES else maxBytes
            val (body, cut) = readUpTo(response.body?.byteStream() ?: ByteArray(0).inputStream(), limit)
            return Reply(response.code, null, html, body, cut, type?.charset())
        }

        fun readUpTo(input: InputStream, limit: Int): Pair<ByteArray, Boolean> {
            val data = ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) return data.toByteArray() to false
                val room = limit - data.size()
                data.write(buffer, 0, minOf(count, room))
                if (count > room) return data.toByteArray() to true
            }
        }
    }
}

internal class BlockedAddress : UnknownHostException("Not a public address")

/** Tells public servers from devices at home, so that a chat cannot make this device contact those. */
internal object WebAddress {
    /** OkHttp connects only to the returned addresses, so a second lookup cannot change the answer. */
    fun publicOnly(addresses: List<InetAddress>): List<InetAddress> =
        addresses.filter { isPublic(it) && !isOnLocalNetwork(it) }.ifEmpty { throw BlockedAddress() }

    /** OkHttp does not look up numeric hosts, so those are checked before each request. */
    fun checkLiteral(host: String) {
        if (':' in host || host.all { it.isDigit() || it == '.' }) publicOnly(listOf(InetAddress.getByName(host)))
    }

    fun isPublic(address: InetAddress): Boolean {
        val b = address.address.map { it.toInt() and 255 }
        if (address is Inet4Address) return isPublicV4(b)
        // NAT64 carries an IPv4 address in its last 4 bytes.
        if (b.take(12) == listOf(0, 0x64, 0xff, 0x9b, 0, 0, 0, 0, 0, 0, 0, 0)) return isPublicV4(b.drop(12))
        if (b[0] and 0xe0 != 0x20) return false
        // Tunnels (6to4, Teredo) can carry private IPv4 addresses. 2001:db8::/32 is for documentation.
        return !(b[0] == 0x20 && b[1] == 0x02) &&
            !(b[0] == 0x20 && b[1] == 0x01 && (b[2] < 2 || b[2] == 0x0d && b[3] == 0xb8))
    }

    private fun isPublicV4(b: List<Int>): Boolean = when (b[0]) {
        0, 10, 127 -> false
        100 -> b[1] !in 64..127
        169 -> b[1] != 254
        172 -> b[1] !in 16..31
        192 -> b[1] != 168 && !(b[1] == 0 && (b[2] == 0 || b[2] == 2))
        198 -> b[1] !in 18..19 && !(b[1] == 51 && b[2] == 100)
        203 -> !(b[1] == 0 && b[2] == 113)
        else -> b[0] < 224
    }

    /** With IPv6, devices at home also have public addresses. They share the prefix of this device. */
    private fun isOnLocalNetwork(address: InetAddress): Boolean =
        NetworkInterface.getNetworkInterfaces()?.asSequence().orEmpty()
            .flatMap { it.interfaceAddresses.asSequence() }
            .any { it.address != null && samePrefix(it.address.address, address.address, it.networkPrefixLength.toInt()) }

    fun samePrefix(a: ByteArray, b: ByteArray, bits: Int): Boolean {
        if (a.size != b.size || bits !in 1..a.size * 8) return false
        return (0 until bits).all { (a[it / 8].toInt() xor b[it / 8].toInt()) and (0x80 shr it % 8) == 0 }
    }
}

/** Finds the preview image that a web page names for link cards. */
internal object PageImage {
    private val tag = Regex("""<(?:meta|link)\s[^>]{1,8192}>""", RegexOption.IGNORE_CASE)
    private val attribute = Regex("""([a-zA-Z:-]{1,32})\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'>]+))""")
    private val names = listOf("og:image:secure_url", "og:image", "og:image:url", "twitter:image", "twitter:image:src", "image_src")

    fun find(html: String, page: HttpUrl): HttpUrl? {
        val found = mutableMapOf<String, HttpUrl>()
        for (match in tag.findAll(html)) {
            val attributes = attribute.findAll(match.value).associate { a ->
                a.groupValues[1].lowercase() to a.groupValues.drop(2).firstOrNull { it.isNotEmpty() }.orEmpty()
            }
            val name = listOf("property", "name", "rel").firstNotNullOfOrNull { attributes[it]?.lowercase()?.takeIf(names::contains) } ?: continue
            val address = attributes["content"] ?: attributes["href"] ?: continue
            if (address.isBlank() || name in found) continue
            WebPictures.httpsUrl(unescape(address), page)?.let { found[name] = it }
        }
        return names.firstNotNullOfOrNull(found::get)
    }

    private fun unescape(text: String) = text.replace("&quot;", "\"").replace("&#39;", "'")
        .replace("&#x2F;", "/", true).replace("&#47;", "/").replace("&#38;", "&").replace("&#x26;", "&", true).replace("&amp;", "&")
}
