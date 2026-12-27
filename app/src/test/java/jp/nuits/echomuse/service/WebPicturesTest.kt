package jp.nuits.echomuse.service

import jp.nuits.muse.protocol.CommandFailure
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

class WebPicturesTest {
    private val asked = mutableListOf<String>()

    private fun web(vararg pages: Pair<String, WebPictures.Reply>) = WebPictures { url, _ ->
        asked += url.toString()
        pages.toMap()[url.toString()] ?: WebPictures.Reply(404, null, false, ByteArray(0), false)
    }

    private fun image(cut: Boolean = false) = WebPictures.Reply(200, null, false, byteArrayOf(1, 2), cut)
    private fun page(html: String) = WebPictures.Reply(200, null, true, html.toByteArray(), false)
    private fun redirect(to: String) = WebPictures.Reply(302, to, false, ByteArray(0), false)

    private fun failure(address: String, web: WebPictures) =
        assertThrows(CommandFailure::class.java) { runBlocking { web.load(address) } }.code

    @Test fun readsImagesAndThePreviewImageOfPages() = runBlocking<Unit> {
        val web = web(
            "https://a.example/i.jpg" to image(),
            "https://a.example/news" to page("""<head><meta content="/i.jpg" property="og:image"></head>"""),
            "https://a.example/old" to redirect("/news"),
        )
        for (address in listOf("https://a.example/i.jpg", "http://a.example/i.jpg", "https://a.example/news", "https://a.example/old")) {
            assertArrayEquals(address, byteArrayOf(1, 2), web.load(address))
        }
        assertTrue(asked.all { it.startsWith("https://") })
    }

    @Test fun refusesUnsafeAddressesBeforeContactingThem() {
        for (address in listOf("ftp://a.example/i.jpg", "https://a.example:8443/i.jpg", "https://user:pass@a.example/i.jpg", "file:///sdcard/a.jpg", "")) {
            assertEquals(address, "bad_params", failure(address, web()))
        }
        for (host in listOf("192.168.1.1", "127.0.0.1", "[::1]", "[fd00::1]", "169.254.169.254")) {
            assertEquals(host, "blocked_address", failure("https://$host/i.jpg", web()))
        }
        assertEquals(emptyList<String>(), asked)
        for (target in listOf("http://a.example/i.jpg", "https://192.168.1.1/i.jpg", "https://a.example:8080/i.jpg")) {
            asked.clear()
            assertEquals(target, "blocked_address", failure("https://a.example/", web("https://a.example/" to redirect(target))))
            assertEquals(listOf("https://a.example/"), asked)
        }
        val page = page("""<meta property="og:image" content="https://10.0.0.1/i.jpg">""")
        assertEquals("blocked_address", failure("https://a.example/", web("https://a.example/" to page)))
    }

    @Test fun limitsRedirectsAndSize() {
        assertEquals("download_failed", failure("https://a.example/", web("https://a.example/" to redirect("/"))))
        assertEquals(WebPictures.MAX_REDIRECTS + 1, asked.size)
        assertEquals("too_large", failure("https://a.example/", web("https://a.example/" to image(cut = true))))
        assertEquals("no_image", failure("https://a.example/", web("https://a.example/" to page("<p>none</p>"))))
        assertEquals("download_failed", failure("https://a.example/", web()))
        val (data, cut) = WebPictures.readUpTo(ByteArray(100_000).inputStream(), 40_000)
        assertEquals(40_000, data.size)
        assertTrue(cut)
        assertFalse(WebPictures.readUpTo(ByteArray(40_000).inputStream(), 40_000).second)
    }

    @Test fun findsThePreviewImage() {
        val page = "https://a.example/news/1".toHttpUrl()
        fun find(html: String) = PageImage.find(html, page)?.toString()
        assertEquals("https://a.example/i?a=1&b=2", find("""<meta property='og:image' content='http://a.example/i?a=1&amp;b=2'/>"""))
        assertEquals("https://a.example/og", find("""<META name="twitter:image" content="/tw"><meta property="og:image" content="/og">"""))
        assertEquals("https://a.example/news/s", find("""<link rel="image_src" href="s">"""))
        assertNull(find("""<link rel="icon" href="/favicon.ico"><meta property="og:image" content="">"""))
    }

    @Test fun onlyPublicServersAreAllowed() {
        fun public(address: String) = WebAddress.isPublic(InetAddress.getByName(address))
        for (address in listOf("8.8.8.8", "172.15.0.1", "2606:4700::1111", "64:ff9b::808:808", "2001:4860:4860::8888")) assertTrue(address, public(address))
        for (address in listOf(
            "0.0.0.0", "10.1.2.3", "100.64.0.1", "127.0.0.1", "169.254.1.1", "172.16.0.1", "192.168.0.1", "224.0.0.1", "255.255.255.255",
            "::", "::1", "::ffff:192.168.0.1", "fe80::1", "fc00::1", "ff02::1", "2002:c0a8:1::", "2001::1", "2001:db8::1", "64:ff9b::c0a8:1",
        )) assertFalse(address, public(address))
        val home = InetAddress.getByName("2400:1234:5678:9a00::1").address
        assertTrue(WebAddress.samePrefix(home, InetAddress.getByName("2400:1234:5678:9a00::99").address, 64))
        assertFalse(WebAddress.samePrefix(home, InetAddress.getByName("2400:1234:5678:9a01::99").address, 64))
    }
}
