package jp.nuits.echomuse.service

import android.graphics.Bitmap
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = android.app.Application::class)
class AppIconsTest {
    @get:Rule val folder = TemporaryFolder()
    private val picture = ByteArrayOutputStream().also { Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    private val asked = mutableListOf<String>()
    private var shown = AppIconSet()
    private var online = true
    private var now = System.currentTimeMillis()
    private var address = "https://is1-ssl.mzstatic.com/a.jpg"

    private fun icons() = AppIcons({ File(folder.root, "icons") }, { "JP" }, { shown = it }, { now }) { url ->
        asked += url.toString()
        if (!online) throw IOException("offline")
        if (url.host != "itunes.apple.com") picture
        else (if (url.queryParameter("bundleId") == "com.example.own") """{"resultCount":0,"results":[]}""" else """{"results":[{"artworkUrl100":"$address"}]}""").toByteArray()
    }

    private fun AppIcons.updateTo(vararg ids: String) = runBlocking { update { ids.toList() } }

    @Test fun readsEachIconOnceAndKeepsIt() {
        val icons = icons()
        icons.updateTo("jp.naver.line")
        assertEquals(listOf("https://itunes.apple.com/lookup?bundleId=jp.naver.line&country=JP", address), asked)
        assertNotNull(shown["jp.naver.line"])
        icons.updateTo("jp.naver.line")
        shown = AppIconSet()
        icons().updateTo("jp.naver.line")
        assertNotNull("after a restart", shown["jp.naver.line"])
        assertEquals(2, asked.size)
    }

    @Test fun anAppThatTheStoreDoesNotHaveIsAskedForAgainMuchLater() {
        icons().updateTo("com.example.own")
        icons().updateTo("com.example.own")
        assertEquals(1, asked.size)
        now += AppIcons.MISSING_MS + 60_000
        icons().updateTo("com.example.own")
        assertEquals(2, asked.size)
        assertNull(shown["com.example.own"])
    }

    @Test fun waitsAfterAFailure() {
        val icons = icons()
        online = false
        icons.updateTo("a.b", "c.d")
        assertEquals("the others would fail as well", 1, asked.size)
        online = true
        icons.updateTo("a.b", "c.d")
        assertEquals(1, asked.size)
        now += AppIcons.RETRY_MS
        icons.updateTo("a.b", "c.d")
        assertNotNull(shown["a.b"])
        assertNotNull(shown["c.d"])
    }

    @Test fun forgetsAppsThatHaveGone() {
        val icons = icons()
        icons.updateTo("a.b", "com.example.own")
        icons.updateTo()
        assertNull(shown["a.b"])
        assertEquals(emptyList<String>(), File(folder.root, "icons").list().orEmpty().toList())
    }

    @Test fun onlyAsksForIdsAndOnlyReadsPicturesOfTheStore() {
        icons().updateTo("../secret", "", "a b")
        assertEquals(emptyList<String>(), asked)
        for (other in listOf("http://is1-ssl.mzstatic.com/a.jpg", "https://mzstatic.com.example.com/a.jpg", "https://192.168.1.1/a.jpg")) {
            address = other
            icons().updateTo("app.${other.length}")
        }
        assertEquals(3, asked.size)
        assertFalse("a.b" in AppIconSet(mapOf("a.b" to Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888))).toString())
    }
}
