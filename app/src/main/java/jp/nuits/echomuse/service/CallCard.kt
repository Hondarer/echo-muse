package jp.nuits.echomuse.service

import android.graphics.drawable.Drawable
import jp.nuits.muse.protocol.Command
import jp.nuits.muse.protocol.JsonType
import jp.nuits.muse.protocol.Parameter
import org.json.JSONArray
import org.json.JSONObject
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** A picture that the device has drawn and can put into words for Muse. */
internal interface ExplainedPicture {
    fun facts(japanese: Boolean): JSONObject
}

/**
 * The card that was on the screen when a call started: a [picture] or an open [notice].
 * Most calls have nothing to do with it, so Muse learns of it only through [command], when the user asks.
 */
internal class CallCard private constructor(val picture: Drawable?, val notice: MuseNotice?) {
    private fun facts(japanese: Boolean): JSONObject = notice?.let {
        JSONObject().put("type", "message_from_you").put("text", it.text).put("received", TIME.format(it.time)).put("pictures", it.pictures.size)
    } ?: (picture as ExplainedPicture).facts(japanese)

    companion object {
        const val COMMAND = "echo_muse.standby.explain_card"
        /** As many as the other commands give. */
        private const val MAX_HAZARDS = 3
        private val TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

        /** What the user sees in [st], or null without a card. [briefing] is the panel that Muse explains in the call. */
        fun of(st: EchoMuseUiState, briefing: Drawable? = null): CallCard? {
            val panel = st.alertPanel ?: briefing
            if (panel == null) st.openNotice?.let { return CallCard(null, it) }
            // A photo opens in the same place, but it is not a card.
            return (panel ?: st.standbyCard)?.takeIf { it is ExplainedPicture }?.let { CallCard(it, null) }
        }

        /** What [view] shows. A missing report is not the same as nothing in force. */
        fun facts(view: DisasterView, japanese: Boolean): JSONObject {
            val result = JSONObject()
            fun list(key: String, region: Region, events: List<DisasterEvent>, most: Int = MAX_HAZARDS) {
                if (events.isNotEmpty()) result.put(key, JSONArray(events.take(most).map { DisasterFacts.of(it, region, japanese) }))
            }
            fun put(key: String, region: Region, event: DisasterEvent?) =
                result.put(key, event?.let { DisasterFacts.of(it, region, japanese) } ?: Disasters.NOT_RECEIVED)
            when (view) {
                is DisasterView.Summary -> {
                    val region = view.region
                    result.put("type", "summary")
                    put("warnings", region, view.warnings)
                    put("next_hours", region, view.outlook)
                    list("bulletins", region, view.bulletins)
                    put("weather", region, view.week)
                    result.put("rain", view.rain?.facts() ?: Disasters.NOT_RECEIVED)
                    put("earthquake", region, view.quake)
                    put("tsunami", region, view.tsunami)
                    put("volcanoes", region, view.volcanoes)
                    list("great_earthquake_information", region, view.hazards.greatQuakes)
                    list("typhoons", region, view.hazards.typhoons)
                    list("storm_probability", region, view.hazards.chances)
                    list("river_floods", region, view.hazards.rivers)
                    list("heat_alerts", region, view.hazards.heat)
                }
                is DisasterView.Warnings -> {
                    result.put("type", "warnings")
                    put("warnings", view.region, view.report)
                    if (view.outlook != null) put("next_hours", view.region, view.outlook)
                }
                is DisasterView.Hours -> return DisasterFacts.of(view.report, view.region, japanese)
                is DisasterView.Words -> return DisasterFacts.of(view.report, view.region, japanese)
                is DisasterView.Earthquake -> {
                    result.put("type", "earthquake")
                    put("earthquake", view.region, view.report)
                    // For the command that shows it.
                    result.put(Disasters.QUAKE_ID, view.report.id)
                    view.place?.let { result.put("position", it.number) }
                    if (view.long != null) put("long_period_ground_motion", view.region, view.long)
                }
                is DisasterView.Sea -> return DisasterFacts.of(view.report, view.region, japanese)
                is DisasterView.Week -> {
                    result.put("type", "weather").put("region", view.region.fullName(japanese))
                    put("forecast", view.region, view.report)
                    list("heat_alerts", view.region, view.heat)
                }
                is DisasterView.Mountains -> return DisasterFacts.of(view.report, view.region, japanese)
                is DisasterView.News -> {
                    val news = view.report
                    result.put("type", "news").put("source", news.source).put("text", news.lines.joinToString("\n")).put("reported", DisasterFacts.time(news.reported))
                        .put("sample", if (news.sample) DisasterFacts.SAMPLE else null)
                        // For the command that shows it.
                        .put(Disasters.NEWS_ID, news.id)
                    view.place?.let { result.put("position", it.number) }
                }
                is DisasterView.GreatQuakes -> {
                    result.put("type", "great_earthquake_information")
                    list("reports", view.region, view.reports)
                }
                is DisasterView.Typhoons -> {
                    result.put("type", "typhoons")
                    list("typhoons", view.region, view.reports)
                    list("storm_probability", view.region, view.chances)
                }
                is DisasterView.Rivers -> {
                    result.put("type", "river_floods")
                    list("river_floods", view.region, view.reports)
                }
                is DisasterView.Rainfall -> result.put("type", "rain_radar").put("region", view.region.fullName(japanese))
                    .put("map_minutes_ahead", view.minutes).put("rain", view.rain?.facts() ?: Disasters.NOT_RECEIVED)
            }
            return result
        }

        /** What the graph of the light and the noise shows. */
        fun facts(trend: RoomHistory.Trend, zone: ZoneId): JSONObject =
            RoomHistory.describe(trend, trend.points.firstOrNull()?.at, zone).put("type", "light_and_noise").put(
                "meaning", "A graph of the brightness and the noise around this device. points has one row for each step, named by columns. " +
                    "light is a level from 0 (dark) to 100 (bright daylight), sound_median and sound_max are microphone levels and NOT decibels, " +
                    "and noise_percent is the share of the time with noise. Tell the main changes with their times, not the list.",
            )

        /**
         * [draw] makes a picture of a notice, which has none of its own.
         * [show] shows a picture in the current call and returns false if that is not possible.
         */
        fun command(
            lastSlide: () -> SlidePicture?, allowed: () -> Unit, card: () -> CallCard?, japanese: () -> Boolean, draw: suspend (MuseNotice) -> Drawable?, show: (Drawable) -> Boolean,
        ) = Command(
            COMMAND,
            "Show again a card from before and return what is on it: the last slide of this call (last_slide), or the card that was on the standby screen of this device when the call started (before_call). " +
                "Always call it when the user asks about that card, for example \"さっきのカードを説明して\", \"さっきのカードを見せて\", \"さっきのカードは何?\" or \"explain the card from before\", also in the middle of a call. " +
                "さっきのカード can mean either. Without which, it is the last slide if there is one, and else the card from before the call. " +
                "You cannot know the card without this command, so do not guess it from the chat or ask which one is meant. " +
                "Then explain it in two or three short sentences. Use only the returned facts. If something is not_received, say that this device has no information on it, and never that there is no danger. " +
                "Most calls have nothing to do with the card, so do not call this command or mention the card unless the user does. " +
                "It is not the note of echo_muse.display.card.",
            optional = mapOf("which" to Parameter(JsonType.STRING, "before_call or last_slide")),
        ) { args ->
            allowed()
            answerCommand(COMMAND) { answer(select(args.optString("which"), card(), lastSlide()), japanese(), draw, show) }
        }

        fun select(which: String, before: CallCard?, last: SlidePicture?): CallCard? = when (which) {
            "before_call" -> before
            "last_slide" -> last?.let { CallCard(it, null) }
            "" -> last?.let { CallCard(it, null) } ?: before
            else -> null
        }

        suspend fun answer(card: CallCard?, japanese: Boolean, draw: suspend (MuseNotice) -> Drawable?, show: (Drawable) -> Boolean): JSONObject {
            if (card == null) return JSONObject().put("shown", false).put("reason", "no_card")
                .put("message", "There is no matching card or slide in this call. Tell the user so, and ask what they would like to see.")
            val picture = card.picture ?: card.notice?.let { draw(it) }
            return JSONObject().put("shown", picture != null && show(picture)).put("card", card.facts(japanese))
                .put("note", if (picture is SlidePicture) "This is the slide as shown." else "The card is as it was when the call started. For newer reports, use the command for them.")
        }
    }
}
