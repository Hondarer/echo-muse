package jp.nuits.echomuse.service

import org.json.JSONException
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class WakeWordsTest {
    /** Stops the build when a bundled folder has a bad config or a model that this app cannot run. */
    @Test fun everyBundledWakeWordLoadsAndStaysQuietOnSilence() {
        val assets = File("src/main/assets")
        val folders = File(assets, WakeWords.ROOT).listFiles { file -> file.isDirectory }.orEmpty()
        for (folder in folders) {
            val word = WakeWords.parse(folder.name, File(folder, WakeWords.CONFIG).readText())
            CustomWakeWordDetector(File(assets, word.model!!).readBytes()).use { detector ->
                detector.resetWithThreshold(word.threshold / 100f)
                assertFalse(word.id, detector.feed24k(ShortArray(24_000), 24_000))
            }
        }
    }

    @Test fun thresholdIsOptional() {
        val word = WakeWords.parse("hey", """{"name": " Hey ", "model": "a.onnx"}""")
        assertEquals(WakeWord("hey", "Hey", "wakewords/hey/a.onnx", 50), word)
        assertEquals(35, WakeWords.parse("hey", """{"name": "Hey", "model": "a.onnx", "threshold": 0.35}""").threshold)
    }

    @Test fun invalidConfigsAreRejected() {
        assertThrows(JSONException::class.java) { WakeWords.parse("x", """{"name": "Hey"}""") }
        for (json in listOf(
            """{"name": " ", "model": "a.onnx"}""",
            """{"name": "Hey", "model": "../a.onnx"}""",
            """{"name": "Hey", "model": "a.onnx", "threshold": 50}""",
        )) assertThrows(IllegalArgumentException::class.java) { WakeWords.parse("x", json) }
        assertThrows(IllegalArgumentException::class.java) {
            WakeWords.parse("hey-muse", """{"name": "Hey", "model": "a.onnx"}""")
        }
    }

    @Test fun savedChoiceWinsAndABundledWordComesBeforeHeyMuse() {
        val custom = WakeWord("a", "A", "wakewords/a/a.onnx", 50)
        val words = listOf(WakeWord.HEY_MUSE, custom)
        assertEquals(custom, WakeWords.choose(words, null))
        assertEquals(custom, WakeWords.choose(words, "removed"))
        assertEquals(WakeWord.HEY_MUSE, WakeWords.choose(words, "hey-muse"))
        assertEquals(WakeWord.HEY_MUSE, WakeWords.choose(listOf(WakeWord.HEY_MUSE), null))
    }
}
