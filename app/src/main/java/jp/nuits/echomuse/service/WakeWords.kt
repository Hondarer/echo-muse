package jp.nuits.echomuse.service

import android.content.res.AssetManager
import android.util.Log
import jp.nuits.muse.wakeword.WakeWordDetector
import org.json.JSONObject
import java.io.Closeable
import kotlin.math.roundToInt

/** Sensitivity choices in hundredths. The two engines score on different scales. */
data class WakeLevels(
    val low: Int,
    val default: Int,
    val high: Int,
    val min: Int,
    val max: Int,
    val step: Int,
    val chartMax: Float,
) {
    /**
     * A tenth more than [threshold], while a sound goes on that could be taken for the wake word.
     * Not above [max], which the user can choose too, so that the wake word can still be heard.
     */
    fun raised(threshold: Int): Float = minOf(threshold * 1.1f, max.toFloat()).coerceAtLeast(threshold.toFloat()).div(100f)
}

/**
 * A wake word to choose in Settings. [id] is its folder name and [model] is the asset path of its ONNX file.
 * [HEY_MUSE] has no model file because the SDK contains it.
 */
data class WakeWord(val id: String, val name: String, val model: String?, val threshold: Int) {
    val levels get() = if (model == null) SDK_LEVELS else CUSTOM_LEVELS

    companion object {
        private val SDK_LEVELS = WakeLevels(
            WakeTest.LOW, WakeTest.DEFAULT, WakeTest.HIGH, WakeTest.MIN_THRESHOLD, WakeTest.MAX_THRESHOLD, 1, 0.30f,
        )
        val CUSTOM_LEVELS = WakeLevels(low = 70, default = 50, high = 30, min = 10, max = 90, step = 5, chartMax = 1f)
        val HEY_MUSE = WakeWord("hey-muse", "Hey Muse", null, WakeTest.DEFAULT)
    }
}

/** Reads the `assets/wakewords/<id>/wakeword.json` files bundled at build time. */
internal object WakeWords {
    const val ROOT = "wakewords"
    const val CONFIG = "wakeword.json"

    fun parse(id: String, json: String): WakeWord {
        val config = JSONObject(json)
        val name = config.getString("name").trim()
        val model = config.getString("model")
        val levels = WakeWord.CUSTOM_LEVELS
        val threshold = (config.optDouble("threshold", levels.default / 100.0) * 100).roundToInt()
        require(id != WakeWord.HEY_MUSE.id) { "$id: folder name is reserved" }
        require(name.isNotEmpty()) { "$id: name is empty" }
        require(model.isNotEmpty() && '/' !in model) { "$id: model must be a file name in the same folder" }
        require(threshold in levels.min..levels.max) { "$id: threshold must be 0.10 to 0.90" }
        return WakeWord(id, name, "$ROOT/$id/$model", threshold)
    }

    /** Hey Muse first, then the bundled folders in name order. */
    fun load(assets: AssetManager): List<WakeWord> =
        listOf(WakeWord.HEY_MUSE) + assets.list(ROOT).orEmpty().sorted().mapNotNull { id ->
            try {
                parse(id, assets.open("$ROOT/$id/$CONFIG").bufferedReader().use { it.readText() })
            } catch (e: Exception) {
                Log.w("EchoMuse", "Skipping wake word $id: ${e.message}")
                null
            }
        }

    /** The saved choice, or the first bundled word, or Hey Muse when no folder was added. */
    fun choose(words: List<WakeWord>, saved: String?): WakeWord =
        words.find { it.id == saved } ?: words.firstOrNull { it.model != null } ?: WakeWord.HEY_MUSE
}

/** What the audio loop needs from either engine. Used from the audio thread only. */
internal interface WakeEngine : Closeable {
    /** Returns true if these samples triggered the wake word. */
    fun feed24k(pcm: ShortArray, frames: Int): Boolean

    /** The value compared with the threshold, for the latest frame. */
    fun takeScore(): Float
    fun takePeakScore(): Float
    fun resetWithThreshold(value: Float)

    /** Goes on with what it has heard so far, if the engine can. The one for Hey Muse cannot. */
    fun changeThreshold(value: Float) = resetWithThreshold(value)
    fun reset()
}

internal class HeyMuseEngine : WakeEngine {
    private val detector = WakeWordDetector()
    override fun feed24k(pcm: ShortArray, frames: Int) = detector.feed24k(pcm, frames)
    override fun takeScore() = detector.takePeakWindowMean()
    override fun takePeakScore() = detector.takePeakScore()
    override fun resetWithThreshold(value: Float) = detector.resetWithThreshold(value)
    override fun reset() = detector.reset()
    override fun close() = detector.close()
}
