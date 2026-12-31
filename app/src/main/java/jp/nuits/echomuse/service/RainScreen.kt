package jp.nuits.echomuse.service

import android.graphics.drawable.Drawable
import jp.nuits.muse.protocol.Command
import jp.nuits.muse.protocol.CommandFailure
import jp.nuits.muse.protocol.JsonType
import jp.nuits.muse.protocol.Parameter
import org.json.JSONObject
import java.time.Instant

/** The rain radar as a panel of the screen, and the command of Muse for it. It is weather, not disaster information. */
internal class RainScreen(
    val radar: RainSource,
    private val region: () -> Region?,
    private val panel: (DisasterView) -> Drawable,
    private val japanese: () -> Boolean,
    private val clock: () -> Instant = Instant::now,
) {
    /** Made-up rain. It serves the buttons of its own panel only, and never Muse. */
    @Volatile var sample: Rain? = null

    fun makeUp(region: Region): Rain = RainRadar.sample(region, clock()).also { sample = it }

    /** The panel with one of the names in [VIEWS]. */
    suspend fun panel(name: String): Drawable {
        val made = sample
        val place = made?.region ?: region().orAsk()
        val minutes = name.removePrefix(VIEW).toInt()
        val rain = if (made == null) radar.load(place, minutes) else if (made.lacks(minutes) == null) made
            else made.with(RainRadar.sample(place, made.time, minutes, whole = true)).also { sample = it }
        return panel(DisasterView.Rainfall(place, rain, minutes))
    }

    /** Shows the radar even without data, so that the screen says so and does not look as if it were dry. */
    suspend fun show(minutes: Int, show: (Drawable) -> Boolean): JSONObject {
        if (minutes !in RainRadar.MAPS) throw CommandFailure("bad_params", "minutes must be one of ${RainRadar.MAPS.joinToString()}")
        val place = region().orAsk()
        sample = null
        val rain = radar.load(place)
        return JSONObject().put("shown", show(panel(DisasterView.Rainfall(place, rain, minutes)))).put("region", place.fullName(japanese()))
            .put("rain", rain?.facts() ?: Disasters.NOT_RECEIVED)
    }

    companion object {
        const val COMMAND = "echo_muse.rain.show"
        /** The start of the names of the views, followed by the minutes. */
        const val VIEW = "rain_"
        val VIEWS = RainRadar.STEPS.map { "$VIEW$it" }

        /** [show] shows a panel in the current call and returns false if there is none. */
        fun command(screen: () -> RainScreen, allowed: () -> Unit, show: (Drawable) -> Boolean) = Command(
            COMMAND,
            "Show the rain radar (雨雲レーダー, 雨雲の動き) around the user's region on this device's screen and return the rain now and in the next hour. " +
                "Always call it when the user says \"雨雲レーダーを見せて\", \"雨雲を見せて\", \"レーダーを見せて\", or asks whether it is about to rain or to stop, also in the middle of a call. " +
                "The device draws it, so do not search the web, make a picture or post a link. " +
                "Then say in one or two short sentences what matters. Use only the returned facts. The radar does not tell snow from rain. " +
                "If rain is not_received, say that the radar could not be read, and never that it is dry.",
            optional = mapOf("minutes" to Parameter(JsonType.INTEGER, "0 for now (default), 30 or 60 for the map of the forecast.")),
        ) { args ->
            allowed()
            answerCommand(COMMAND) { screen().show(args.optInt("minutes", 0), show) }
        }
    }
}
