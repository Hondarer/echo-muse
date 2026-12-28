package jp.nuits.echomuse.service

import android.graphics.drawable.Drawable
import jp.nuits.echomuse.audio.DisasterSound
import jp.nuits.muse.protocol.Command
import jp.nuits.muse.protocol.CommandFailure
import jp.nuits.muse.protocol.JsonType
import jp.nuits.muse.protocol.Parameter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.time.Duration
import java.time.Instant

/** What a panel shows. */
internal sealed interface DisasterView {
    val region: Region

    /** Null means that nothing has been received, which is not the same as nothing in force. */
    data class Summary(override val region: Region, val warnings: RegionWarnings?, val quake: Quake?, val forecast: Forecast?, val tsunami: Tsunami?) : DisasterView
    data class Warnings(override val region: Region, val report: RegionWarnings) : DisasterView
    data class Earthquake(override val region: Region, val report: Quake) : DisasterView
    data class Sea(override val region: Region, val report: Tsunami) : DisasterView
}

/**
 * Keeps the reports, opens the screen by itself when an important one arrives, and answers Muse.
 * [DisasterFeed] brings the real reports, and [sample] makes some up.
 */
internal class Disasters(
    private val state: MutableStateFlow<EchoMuseUiState>,
    private val store: DisasterStore,
    private val areas: () -> MapAreas,
    private val coasts: () -> MapAreas,
    private val panel: (DisasterView) -> Drawable,
    private val inCall: () -> Boolean,
    private val actions: Actions,
    private val japanese: () -> Boolean,
    private val clock: () -> Instant = Instant::now,
    private val timing: Timing = Timing(),
) {
    interface Actions {
        fun wakeScreen()
        suspend fun chime(sound: DisasterSound)
        /** Gets the explanation of Muse before the call. Never fails. */
        suspend fun prepare(briefing: DisasterBriefing): DisasterBriefing.Voice?
        /** Starts a call in which Muse explains the report. Returns false if no call can be started now. */
        fun call(briefing: DisasterBriefing): Boolean
        /** What to ask of Muse, given the facts. */
        fun request(facts: String, sample: Boolean): String
    }

    class Timing(val shownMs: Long = 60_000L, val afterCallMs: Long = 1_500L)

    private class Item(val event: DisasterEvent, val silent: Boolean)

    private val waiting = Channel<Item>(Channel.UNLIMITED)
    /** The key of the report last shown, by subject. */
    private val presented = mutableMapOf<String, String>()
    /** Of the samples, if the user has not chosen a region. */
    @Volatile private var sampleRegion: Region? = null

    private val region: Region? get() = state.value.weather.region ?: sampleRegion

    private fun Region.area() = areas().at(latitude, longitude).code

    /** Stores a report and lets [run] show it if it is important, but never during a call. A report that cannot be stored is shown all the same. */
    fun receive(event: DisasterEvent) {
        var previous: DisasterEvent? = null
        try {
            // A real report is news, whatever was tried before.
            previous = store.latest(event.subject)?.takeIf { event.sample || !it.sample }
            if (!store.save(event)) return
        } catch (_: Exception) {
            CallDiagnostics.record(OPERATION, "storage_error")
        }
        // Reports can arrive out of order, for example while a gap is filled.
        if (previous != null && previous.reported > event.reported) return
        val reaction = DisasterRules.react(event, previous, clock(), state.value.nightDimEnabled)
        CallDiagnostics.record(OPERATION, if (reaction == DisasterReaction.NONE) "skipped" else "received")
        if (reaction == DisasterReaction.NONE) return
        waiting.trySend(Item(event, silent = reaction == DisasterReaction.SCREEN))
    }

    /** The agency takes a report on an earthquake back. */
    fun withdraw(withdrawal: JmaReports.Withdrawal) {
        val last = runCatching { store.latest("quake:${withdrawal.id}") }.getOrNull() as? Quake ?: return
        // A full report stays if only the first one was wrong.
        if (!last.withdrawn && (last.early || !withdrawal.early)) receive(last.copy(reported = maxOf(withdrawal.reported, last.reported), withdrawn = true))
    }

    fun sample(kind: Sample, text: (DisasterSamples.Text) -> String) {
        val place = region ?: SAMPLE_REGION
        sampleRegion = place
        val samples = DisasterSamples(place, areas(), coasts(), text)
        val now = clock()
        // Without this, a warning of the same level would not count as new when it is tried again.
        if (kind == Sample.WARNING || kind == Sample.DANGER) {
            receive(samples.warnings(now, danger = false).copy(reported = now.minusSeconds(1), warnings = emptyList(), around = emptyMap()))
        }
        if (kind == Sample.TSUNAMI) receive(samples.tsunami(now, warning = false).copy(reported = now.minusSeconds(1), coasts = emptyList()))
        when (kind) {
            Sample.TSUNAMI -> receive(samples.tsunami(now, warning = true))
            Sample.EARLY_QUAKE -> receive(samples.early(now))
            Sample.WARNING -> receive(samples.warnings(now, danger = false))
            Sample.DANGER -> receive(samples.warnings(now, danger = true))
            Sample.QUAKE -> receive(samples.quake(now, strong = false))
            Sample.STRONG_QUAKE -> receive(samples.quake(now, strong = true))
            // As after a power cut: these are stored, but do not open the screen.
            Sample.HISTORY -> for (days in 1L..6) receive(samples.quake(now.minus(Duration.ofDays(days)), strong = days == 5L, id = "sample-$days"))
            Sample.SUMMARY -> state.update { it.copy(alertPanel = panel(summary(place))) }
        }
    }

    private fun summary(region: Region) =
        DisasterView.Summary(region, latestWarnings(region), store.latestQuake(), state.value.weather.forecast, latestTsunami())

    private fun latestTsunami() = store.latest(Tsunami.SUBJECT) as? Tsunami

    private fun latestWarnings(region: Region) = store.latest("warnings:${region.area()}") as? RegionWarnings

    fun clearSamples() {
        store.clearSamples()
        sampleRegion = null
        dismiss()
    }

    enum class Sample { WARNING, DANGER, QUAKE, STRONG_QUAKE, EARLY_QUAKE, TSUNAMI, HISTORY, SUMMARY }

    fun dismiss() = state.update { it.copy(alertPanel = null) }

    private fun view(event: DisasterEvent): DisasterView? = region?.let {
        when (event) {
            is RegionWarnings -> DisasterView.Warnings(it, event)
            is Quake -> DisasterView.Earthquake(it, event)
            is Tsunami -> DisasterView.Sea(it, event)
        }
    }

    /** Shows the reports one after another. Runs until cancelled. */
    suspend fun run() {
        for (item in waiting) {
            try {
                present(item.event, item.silent)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                CallDiagnostics.record(OPERATION, "failed")
                dismiss()
            }
        }
    }

    private suspend fun present(event: DisasterEvent, quiet: Boolean) {
        while (!idle()) {
            state.first { it.callPhase == CallPhase.IDLE && !it.wakeTuning }
            // Leaves room for the chime that ends the call.
            delay(timing.afterCallMs)
        }
        // A newer report may have arrived meanwhile, or everything may have been lifted.
        val report = runCatching { store.latest(event.subject) }.getOrNull()?.takeIf { it.reported >= event.reported } ?: event
        if (presented[report.subject] == report.key || report is RegionWarnings && report.level < 3) return
        presented[report.subject] = report.key
        val view = view(report) ?: return
        val shown = panel(view)
        val silent = quiet || state.value.nightDimEnabled && !DisasterRules.severe(report)
        state.update { it.copy(alertPanel = shown) }
        actions.wakeScreen()
        CallDiagnostics.record(OPERATION, if (silent) "silent" else "shown")
        if (!silent) {
            val facts = DisasterFacts.of(report, view.region, japanese()).toString()
            val briefing = DisasterBriefing(shown, actions.request(facts, report.sample))
            explain(briefing, DisasterRules.sound(report))
            if (briefing.heard) return dismiss()
        }
        // Without a voice, the panel alone has to do.
        withTimeoutOrNull(timing.shownMs) { state.first { it.alertPanel !== shown } }
        state.update { if (it.alertPanel === shown) it.copy(alertPanel = null) else it }
    }

    /** Muse needs some seconds for the explanation, so it works on it during the chime and while the call connects. */
    private suspend fun explain(briefing: DisasterBriefing, sound: DisasterSound) = coroutineScope {
        val voice = async { actions.prepare(briefing) }
        briefing.early = voice
        actions.chime(sound)
        // The user may have closed it, or started a call.
        if (state.value.alertPanel === briefing.panel && idle()) {
            if (actions.call(briefing)) {
                while (inCall()) delay(CHECK_MS)
            } else CallDiagnostics.record(OPERATION, "unavailable")
        }
        voice.cancel()
    }

    private fun idle() = state.value.let { it.callPhase == CallPhase.IDLE && !it.wakeTuning } && !inCall()

    private fun chosenRegion() = region
        ?: throw CommandFailure("no_region", "No region is set. Ask the user to choose one under Weather in the settings of this device.")

    fun show(name: String, show: (Drawable) -> Boolean): JSONObject {
        if (name !in listOf("summary", "warnings", "earthquake", "tsunami")) {
            throw CommandFailure("bad_params", "view must be summary, warnings, earthquake or tsunami")
        }
        val region = chosenRegion()
        fun asked(vararg names: String) = name == "summary" || name in names
        val warnings = if (asked("warnings")) latestWarnings(region) else null
        val quake = if (asked("earthquake")) store.latestQuake() else null
        // An earthquake raises the question of a tsunami.
        val tsunami = if (asked("tsunami", "earthquake")) latestTsunami() else null
        val view = when {
            name == "warnings" && warnings != null -> DisasterView.Warnings(region, warnings)
            name == "earthquake" && quake != null -> DisasterView.Earthquake(region, quake)
            name == "tsunami" && tsunami != null -> DisasterView.Sea(region, tsunami)
            else -> summary(region)
        }
        val received = when (name) {
            "warnings" -> warnings != null
            "earthquake" -> quake != null
            "tsunami" -> tsunami != null
            else -> true
        }
        val result = JSONObject().put("shown", received && show(panel(view)))
        fun put(key: String, event: DisasterEvent?) = result.put(key, event?.let { DisasterFacts.of(it, region, japanese()) } ?: NOT_RECEIVED)
        if (asked("warnings")) put("warnings", warnings)
        if (asked("earthquake")) put("earthquake", quake)
        if (asked("tsunami", "earthquake")) put("tsunami", tsunami)
        problem(state.value.axis.phase)?.let { result.put("receiver", it) }
        return result
    }

    fun history(kind: String, days: Int, minIntensity: Int): JSONObject {
        if (days !in 1..365) throw CommandFailure("bad_params", "days must be from 1 to 365")
        val atLeast = if (minIntensity in 1..7) Shaking.entries.first { it.japanese.startsWith("$minIntensity") }
            else throw CommandFailure("bad_params", "min_intensity must be from 1 to 7")
        val region = chosenRegion()
        val since = clock().minus(Duration.ofDays(days.toLong()))
        val events = when (kind) {
            "earthquake" -> store.quakes(since, atLeast)
            "warnings" -> store.warnings(region.area(), since)
            else -> throw CommandFailure("bad_params", "kind must be earthquake or warnings")
        }
        return JSONObject().put("count", events.size).put("since", DisasterFacts.time(since))
            .put("reports", JSONArray(events.take(MAX_LISTED).map { DisasterFacts.of(it, region, japanese()) }))
            .apply { if (events.size > MAX_LISTED) put("listed", MAX_LISTED) }
    }

    companion object {
        const val OPERATION = "disaster"
        const val SHOW = "echo_muse.disaster.show"
        const val HISTORY = "echo_muse.disaster.history"
        const val NOT_RECEIVED = "not_received"
        private const val CHECK_MS = 200L

        /** Tells Muse that the facts can be out of date. */
        private fun problem(phase: AxisStatus.Phase): String? = when (phase) {
            AxisStatus.Phase.CONNECTED -> null
            AxisStatus.Phase.CONNECTING, AxisStatus.Phase.WAITING -> "Not connected now, so newer reports can be missing. It reconnects by itself."
            AxisStatus.Phase.EXPIRED, AxisStatus.Phase.REJECTED ->
                "Stopped, so newer reports are missing. Tell the user to issue a new AXIS token and set it on this device."
            AxisStatus.Phase.OFF -> "Not set up. No real reports arrive."
        }
        private const val MAX_LISTED = 20
        private val SAMPLE_REGION = Region("1000001", "東京都", "千代田区", "Tokyo", "Chiyoda", 35.694, 139.762)

        /** [show] shows a panel in the current call and returns false if there is none. */
        fun commands(disasters: () -> Disasters, allowed: () -> Unit, show: (Drawable) -> Boolean): List<Command> = listOf(
            Command(
                SHOW,
                "Show disaster information on this device's screen and return its facts: weather warnings and advisories (警報・注意報) for the user's region, " +
                    "the last earthquake (地震), and tsunami warnings (津波). Always call it first when the user asks about 防災情報, warnings, earthquakes, tsunami or disaster information, also in the middle of a call. " +
                    "The device receives official reports live, so do not search the web instead. Search only if the result lacks what was asked or the user asks for the web. " +
                    "Then explain it briefly in your own words. Use only the returned facts. " +
                    "If something is not_received, say that this device has no information on it. Never say then that there is no warning or no danger.",
                required = mapOf("view" to Parameter(JsonType.STRING, "\"summary\" for everything, \"warnings\", \"earthquake\" or \"tsunami\"")),
            ) { args ->
                allowed()
                answer(SHOW) { disasters().show(args.optString("view"), show) }
            },
            Command(
                HISTORY,
                "List earlier earthquakes or warnings that this device has received, newest first. " +
                    "Use it, and not the web, for questions about the past, such as \"were there any earthquakes of intensity 3 or more this week?\". " +
                    "The list can have gaps, so an empty list does not prove that nothing happened.",
                required = mapOf("kind" to Parameter(JsonType.STRING, "\"earthquake\" or \"warnings\"")),
                optional = mapOf(
                    "days" to Parameter(JsonType.INTEGER, "How many days back, from 1 to 365. 7 if left out."),
                    "min_intensity" to Parameter(JsonType.INTEGER, "Smallest maximum intensity (最大震度) from 1 to 7. 5 and 6 include 弱. 1 if left out."),
                ),
            ) { args ->
                allowed()
                answer(HISTORY) { disasters().history(args.optString("kind"), args.optInt("days", 7), args.optInt("min_intensity", 1)) }
            },
        )

        private fun answer(name: String, action: () -> JSONObject): JSONObject = try {
            action().also { CallDiagnostics.record(name, "ok") }
        } catch (e: CommandFailure) {
            CallDiagnostics.record(name, e.code)
            throw e
        }
    }
}
