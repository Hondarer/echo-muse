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
    /** Null means that nothing has been received, which is not the same as nothing in force. */
    data class Summary(
        val region: Region, val warnings: RegionWarnings?, val quake: Quake?, val tsunami: Tsunami?,
        val outlook: Outlook?, val bulletins: List<Bulletin>, val week: WeekForecast?, val volcanoes: Volcanoes?,
        val hazards: Hazards = Hazards(),
        val rain: Rain? = null,
        /** The radar is being read, so that a missing [rain] does not mean a failure. */
        val rainLoading: Boolean = false,
    ) : DisasterView
    data class Warnings(val region: Region, val report: RegionWarnings, val outlook: Outlook? = null) : DisasterView
    /** How the dangers change in the next hours. */
    data class Hours(val region: Region, val report: Outlook) : DisasterView
    data class Words(val region: Region, val report: Bulletin) : DisasterView
    data class Earthquake(val region: Region, val report: Quake, val long: LongShaking? = null, val place: CardPlace? = null) : DisasterView
    data class Sea(val region: Region, val report: Tsunami) : DisasterView
    data class Week(val region: Region, val report: WeekForecast, val heat: List<HeatAlert> = emptyList()) : DisasterView
    data class Mountains(val region: Region, val report: Volcanoes) : DisasterView
    data class News(val report: NewsFlash, val place: CardPlace? = null) : DisasterView
    /** The first one is the most urgent. */
    data class GreatQuakes(val region: Region, val reports: List<GreatQuake>) : DisasterView
    /** The first one comes nearest to the user. */
    data class Typhoons(val region: Region, val reports: List<Typhoon>, val chances: List<StormChance>) : DisasterView
    /** The first one is the most dangerous for the user. */
    data class Rivers(val region: Region, val reports: List<RiverFlood>) : DisasterView
    /** The map is of the time in [minutes] from the observation. Without [rain] nothing could be read. */
    data class Rainfall(val region: Region, val rain: Rain?, val minutes: Int) : DisasterView

    /** What is in force of the things that come only now and then. */
    data class Hazards(
        val greatQuakes: List<GreatQuake> = emptyList(), val typhoons: List<Typhoon> = emptyList(), val chances: List<StormChance> = emptyList(),
        val rivers: List<RiverFlood> = emptyList(), val heat: List<HeatAlert> = emptyList(),
    ) {
        val all: List<DisasterEvent> get() = greatQuakes + typhoons + chances + rivers + heat
    }
}

/** Where a quake or a news flash stands among the last ones. [number] 1 is the latest. [newer] and [older] are the ids of those beside it. */
internal data class CardPlace(val number: Int, val count: Int, val newer: String?, val older: String?)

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
    /** The code of the city, as the reports name it. */
    private val city: (Region) -> String,
    private val inCall: () -> Boolean,
    private val actions: Actions,
    private val japanese: () -> Boolean,
    private val clock: () -> Instant = Instant::now,
    private val timing: Timing = Timing(),
    private val rain: RainScreen,
    /** Draws a panel again that may be on the screen already. */
    private val redraw: (Drawable, DisasterView) -> Unit = { _, _ -> },
    /** Runs what the screen does not wait for. */
    private val later: (suspend () -> Unit) -> Unit = {},
    /** A news flash has just been sent. It is stored already. */
    private val newsArrived: (NewsFlash) -> Unit = {},
    /**
     * An earthquake was strong enough here for the time of day, or a report on such a one was taken back.
     * The second value tells whether it is so also for the night, which can begin while the card waits.
     */
    private val quakeArrived: (Quake, Boolean) -> Unit = { _, _ -> },
) {
    interface Actions {
        fun wakeScreen()
        suspend fun chime(sound: DisasterSound)
        /** Gets the explanation of Muse before the call. Never fails. */
        suspend fun prepare(briefing: DisasterBriefing): CallBriefing.Voice?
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

    /** Stores a report and lets [run] show it if it is important, but never during a call. Earthquakes and news have a card instead, see [CardArrival]. A report that cannot be stored is shown all the same. */
    fun receive(event: DisasterEvent) {
        var previous: DisasterEvent? = null
        var repeated = false
        try {
            // The source has no id for the news, so the same text can come again with another time.
            repeated = event is NewsFlash && !event.sample && latestNews().any { it.source == event.source && it.lines == event.lines }
            // A real report is news, whatever was tried before.
            previous = store.latest(event.subject)?.takeIf { event.sample || !it.sample }
            if (!store.save(event)) return
        } catch (_: Exception) {
            CallDiagnostics.record(OPERATION, "storage_error")
        }
        if (event is NewsFlash && !repeated && Duration.between(event.reported, clock()).toMillis() < DisasterRules.FRESH_MS) newsArrived(event)
        // Reports can arrive out of order, for example while a gap is filled.
        if (previous != null && previous.reported > event.reported) return
        val reaction = DisasterRules.react(event, previous, clock(), state.value.nightDimEnabled, state.value.run { if (nightDimEnabled) quakeNightFrom else quakeFrom })
        CallDiagnostics.record(OPERATION, if (reaction == DisasterReaction.NONE) "skipped" else "received")
        if (reaction == DisasterReaction.NONE) return
        if (event is Quake) return quakeArrived(event, DisasterRules.felt(event, state.value.quakeNightFrom))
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
        if (kind == Sample.RIVER) receive(samples.river(now).copy(reported = now.minusSeconds(1), level = 0))
        if (kind == Sample.GREAT_QUAKE) receive(samples.greatQuake(now).copy(reported = now.minusSeconds(1), stage = GreatQuake.Stage.OVER, near = false))
        when (kind) {
            Sample.TSUNAMI -> receive(samples.tsunami(now, warning = true))
            Sample.EARLY_QUAKE -> receive(samples.early(now))
            Sample.WARNING -> receive(samples.warnings(now, danger = false))
            Sample.DANGER -> receive(samples.warnings(now, danger = true))
            Sample.QUAKE -> receive(samples.quake(now, strong = false))
            Sample.STRONG_QUAKE -> receive(samples.quake(now, strong = true))
            // As after a power cut: these are stored, but do not open the screen.
            Sample.HISTORY -> for (days in 1L..9) receive(samples.quake(now.minus(Duration.ofDays(days)), strong = days == 5L, id = "sample-$days"))
            Sample.TORNADO -> receive(samples.tornado(now))
            // Muse does not explain these by itself, so they only show the screen.
            Sample.OUTLOOK -> samples.outlook(now, city(place)).also(store::save).let { open(DisasterView.Hours(place, it)) }
            Sample.FORECAST -> samples.forecast(now).also(store::save).let { open(DisasterView.Week(place, it)) }
            Sample.VOLCANO -> samples.volcanoes(now).also(store::save).let { open(DisasterView.Mountains(place, it)) }
            Sample.NEWS -> {
                samples.news(now).forEach(store::save)
                news("")?.let(::open)
            }
            Sample.NEWS_ARRIVAL -> receive(samples.news(now).first().copy(reported = now))
            Sample.GREAT_QUAKE -> receive(samples.greatQuake(now))
            Sample.RIVER -> receive(samples.river(now))
            Sample.TYPHOON -> {
                samples.stormChance(now).also(store::save)
                samples.typhoon(now).also(store::save)
                open(DisasterView.Typhoons(place, typhoons(place), chances()))
            }
            Sample.HEAT -> {
                samples.heat(now).also(store::save)
                samples.forecast(now).also(store::save).let { open(DisasterView.Week(place, it, heat())) }
            }
            Sample.LONG_SHAKING -> {
                val quake = samples.quake(now, strong = true).also(store::save)
                samples.longShaking(quake).also(store::save)
                open(earthquake(place, quake))
            }
            Sample.RAIN -> open(DisasterView.Rainfall(place, rain.makeUp(place), 0))
            Sample.SUMMARY -> open(summary(place).copy(rain = rain.makeUp(place)))
        }
    }

    private fun open(view: DisasterView) = panel(view).let { shown -> state.update { it.copy(alertPanel = shown) } }

    private fun summary(region: Region) =
        DisasterView.Summary(
            region, latestWarnings(region), store.latestQuake(), latestTsunami(), latestOutlook(region), store.bulletins(clock()),
            latestWeek(region), latestVolcanoes(), DisasterView.Hazards(greatQuakes(), typhoons(region), chances(), rivers(), heat()),
        )

    /** The radar takes a moment, so the summary comes first and gets the rain afterwards, unless it has been read just before. */
    private fun showSummary(region: Region, rain: Rain?, show: (Drawable) -> Boolean): Boolean {
        val view = summary(region).copy(rain = rain, rainLoading = rain == null)
        val shown = panel(view)
        if (!show(shown)) return false
        if (rain == null) later { redraw(shown, view.copy(rain = this.rain.radar.load(region, maps = false), rainLoading = false)) }
        return true
    }

    /** Explanations are left out, because they do not mean that something is in force. */
    private fun greatQuakes() = store.each(GreatQuake::class.java).filter { it.urgent && it.until > clock() }.sortedWith(compareByDescending<GreatQuake> { it.near }.thenByDescending { it.stage })

    private fun typhoons(region: Region) = store.each(Typhoon::class.java).filter { !it.over && it.reported.plus(Typhoon.LASTS) > clock() }
        .sortedBy { it.nearest(region.latitude, region.longitude, clock()).second }

    private fun chances() = store.each(StormChance::class.java).filter { it.reported.plus(Typhoon.LASTS) > clock() }

    private fun rivers() = store.each(RiverFlood::class.java).filter { it.level >= 2 && it.reported.plus(RiverFlood.LASTS) > clock() }
        .sortedWith(compareByDescending<RiverFlood> { it.near }.thenByDescending { it.level })

    private fun heat() = store.each(HeatAlert::class.java).filter { !it.withdrawn && it.date >= clock().japaneseDate() }.sortedBy { it.date }

    private fun long(quake: Quake) = store.latest(LongShaking.subject(quake.id)) as? LongShaking

    private fun earthquake(region: Region, quake: Quake, last: List<Quake> = store.lastQuakes(MAX_QUAKES)): DisasterView.Earthquake {
        val at = last.indexOfFirst { it.id == quake.id }
        val place = if (at < 0) null else CardPlace(at + 1, last.size, last.getOrNull(at - 1)?.id, last.getOrNull(at + 1)?.id)
        return DisasterView.Earthquake(region, quake, long(quake), place)
    }

    /** Null if all of it is over. */
    private fun latestOutlook(region: Region) = (store.latest("outlook:${city(region)}") as? Outlook)?.from(clock())?.takeIf { it.times.isNotEmpty() }

    private fun latestWeek(region: Region): WeekForecast? {
        val today = clock().japaneseDate()
        val report = (store.latest("forecast:${region.area()}") as? WeekForecast)?.from(today)?.takeIf { it.days.isNotEmpty() } ?: return null
        // The agency leaves out what is over, so the card of the standby screen has it.
        val now = state.value.weather.forecast ?: return report
        return report.copy(days = report.days.map { if (it.date == today) it.copy(high = it.high ?: now.high, low = it.low ?: now.low) else it })
    }

    private fun latestVolcanoes() = (store.latest(Volcanoes.SUBJECT) as? Volcanoes)?.let { report -> report.copy(ash = report.ash.filter { it.until > clock() }) }

    private fun latestNews() = store.news(clock().minus(NewsFlash.KEPT))

    /** Without an [id], the latest one. Null if it is not among the last ones. */
    private fun news(id: String, last: List<NewsFlash> = latestNews().take(MAX_NEWS)): DisasterView.News? {
        val at = if (id.isEmpty()) 0 else last.indexOfFirst { it.id == id }
        return last.getOrNull(at)?.let { DisasterView.News(it, CardPlace(at + 1, last.size, last.getOrNull(at - 1)?.id, last.getOrNull(at + 1)?.id)) }
    }

    private fun latestTsunami() = store.latest(Tsunami.SUBJECT) as? Tsunami

    private fun latestWarnings(region: Region) = store.latest("warnings:${region.area()}") as? RegionWarnings

    fun clearSamples() {
        store.clearSamples()
        sampleRegion = null
        rain.sample = null
        dismiss()
    }

    enum class Sample { WARNING, DANGER, QUAKE, STRONG_QUAKE, EARLY_QUAKE, TSUNAMI, HISTORY, TORNADO, OUTLOOK, FORECAST, VOLCANO, NEWS, NEWS_ARRIVAL, GREAT_QUAKE, RIVER, TYPHOON, HEAT, LONG_SHAKING, RAIN, SUMMARY }

    /**
     * The user pressed a part of a panel. [show] shows the next one during a call. Outside of a call it closes by itself.
     * Nothing happens without data for it.
     */
    suspend fun browse(name: String, show: (Drawable) -> Boolean) {
        var next: Drawable? = null
        val before = state.value.alertPanel
        val open = { panel: Drawable ->
            next = panel
            if (!show(panel)) state.update {
                // The radar takes a moment. What has appeared meanwhile stays.
                if (it.alertPanel != null && it.alertPanel === before) it.copy(alertPanel = panel) else it
            }
            true
        }
        when (name) {
            in RainScreen.VIEWS -> rain.browse(name, open)
            "weather" -> weather(open)
            else -> when {
                name.startsWith(QUAKE) -> quake(name.removePrefix(QUAKE), open)
                name.startsWith(NEWS_VIEW) -> {
                    val last = latestNews().take(MAX_NEWS)
                    // The oldest one can have left the list meanwhile.
                    (news(name.removePrefix(NEWS_VIEW), last) ?: last.lastOrNull()?.let { news(it.id, last) })?.let { open(panel(it)) }
                }
                else -> report(name, rain.sample, open)
            }
        }
        stay(next ?: return)
    }

    /** The user went back from the panel [from] to [to] outside of a call. Like any other, it closes by itself. */
    suspend fun goUp(from: Drawable, to: Drawable) {
        state.update { if (it.alertPanel === from) it.copy(alertPanel = to) else it }
        stay(to)
    }

    private suspend fun stay(shown: Drawable) {
        withTimeoutOrNull(timing.shownMs) { state.first { it.alertPanel !== shown } }
        state.update { if (it.alertPanel === shown) it.copy(alertPanel = null) else it }
    }

    /** The numbers move on when a new quake comes, so the buttons name the quake itself. */
    private fun quake(id: String, show: (Drawable) -> Boolean) {
        val region = region ?: return
        val last = store.lastQuakes(MAX_QUAKES)
        // The oldest one can have left the list meanwhile.
        val quake = last.firstOrNull { it.id == id } ?: last.lastOrNull() ?: return
        show(panel(earthquake(region, quake, last)))
    }

    fun dismiss() = state.update { it.copy(alertPanel = null) }

    /** The additions are left out if the store is broken. */
    private fun view(event: DisasterEvent): DisasterView? = region?.let {
        when (event) {
            is RegionWarnings -> DisasterView.Warnings(it, event, runCatching { latestOutlook(it) }.getOrNull())
            is Quake -> runCatching { earthquake(it, event) }.getOrElse { _ -> DisasterView.Earthquake(it, event) }
            is Tsunami -> DisasterView.Sea(it, event)
            is Volcanoes -> DisasterView.Mountains(it, event)
            is Bulletin -> DisasterView.Words(it, event)
            is Outlook -> DisasterView.Hours(it, event)
            is WeekForecast -> DisasterView.Week(it, event)
            is NewsFlash -> DisasterView.News(event)
            is GreatQuake -> DisasterView.GreatQuakes(it, listOf(event))
            is RiverFlood -> DisasterView.Rivers(it, listOf(event) + runCatching { rivers() }.getOrDefault(emptyList()).filter { other -> other.id != event.id })
            // These never open the screen by themselves.
            is LongShaking, is Typhoon, is StormChance, is HeatAlert -> null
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
            state.first { it.noCall && !it.wakeTuning }
            // Leaves room for the chime that ends the call.
            delay(timing.afterCallMs)
        }
        // A newer report may have arrived meanwhile, or everything may have been lifted.
        val report = runCatching { store.latest(event.subject) }.getOrNull()?.takeIf { it.reported >= event.reported } ?: event
        if (presented[report.subject] == report.key || report is RegionWarnings && report.level < 3 || report is Bulletin && report.until <= clock() || report is RiverFlood && report.level < 3) return
        presented[report.subject] = report.key
        val place = region ?: return
        val view = view(report) ?: return
        val shown = panel(view)
        val silent = quiet || state.value.nightDimEnabled && !DisasterRules.severe(report)
        state.update { it.copy(alertPanel = shown) }
        actions.wakeScreen()
        CallDiagnostics.record(OPERATION, if (silent) "silent" else "shown")
        if (!silent) {
            val facts = DisasterFacts.of(report, place, japanese()).toString()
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
        val voice = if (state.value.autoCalls) async { actions.prepare(briefing) } else null
        briefing.early = voice
        actions.chime(sound)
        // The user may have closed it, started a call, or turned such calls off.
        if (voice != null && state.value.autoCalls && state.value.alertPanel === briefing.panel && idle()) {
            if (actions.call(briefing)) {
                while (inCall()) delay(CHECK_MS)
            } else CallDiagnostics.record(OPERATION, "unavailable")
        }
        voice?.cancel()
    }

    private fun idle() = state.value.let { it.noCall && !it.wakeTuning } && !inCall()

    private fun chosenRegion() = region.orAsk()

    /** [quake] is the id of one of the last earthquakes. Without it, the latest one is shown. */
    fun show(name: String, quake: String = "", show: (Drawable) -> Boolean): JSONObject {
        if (quake.isNotEmpty() && name != "earthquake") throw CommandFailure("bad_params", "$QUAKE_ID is only for the view earthquake")
        rain.sample = null
        return report(name, null, show, quake)
    }

    private fun report(name: String, sample: Rain?, show: (Drawable) -> Boolean, wanted: String = ""): JSONObject {
        if (name !in VIEWS) throw CommandFailure("bad_params", "view must be one of ${VIEWS.joinToString()}")
        val region = chosenRegion()
        fun asked(vararg names: String) = name == "portal" || name in names
        val warnings = if (asked("warnings", "outlook")) latestWarnings(region) else null
        val outlook = if (asked("warnings", "outlook")) latestOutlook(region) else null
        val bulletins = if (asked("warnings", "outlook")) store.bulletins(clock()) else emptyList()
        val volcanoes = if (asked("volcano")) latestVolcanoes() else null
        val quakes = if (asked("earthquake")) store.lastQuakes(MAX_QUAKES) else emptyList()
        val quake = if (wanted.isEmpty()) quakes.firstOrNull() else quakes.firstOrNull { it.id == wanted }
        val latest = wanted.isEmpty() || quake != null && quake.id == quakes.first().id
        // An earthquake raises the question of a tsunami, but what is in force now does not belong to an earlier one.
        val tsunami = if (asked("tsunami", "earthquake") && latest) latestTsunami() else null
        val greatQuakes = if (asked("great_quake", "earthquake") && latest) greatQuakes() else emptyList()
        // Without anything in force, the last explanation tells more than nothing.
        val explained = if (name == "great_quake") greatQuakes.ifEmpty { store.each(GreatQuake::class.java).filter { it.until > clock() }.take(1) } else emptyList()
        val typhoons = if (asked("typhoon")) typhoons(region) else emptyList()
        val chances = if (asked("typhoon")) chances() else emptyList()
        val rivers = if (asked("flood", "warnings")) rivers() else emptyList()
        val long = quake?.let(::long)
        val view = when {
            explained.isNotEmpty() -> DisasterView.GreatQuakes(region, explained)
            name == "typhoon" && typhoons.isNotEmpty() -> DisasterView.Typhoons(region, typhoons, chances)
            name == "flood" && rivers.isNotEmpty() -> DisasterView.Rivers(region, rivers)
            name == "warnings" && warnings != null -> DisasterView.Warnings(region, warnings, outlook)
            name == "outlook" && outlook != null -> DisasterView.Hours(region, outlook)
            name == "volcano" && volcanoes != null -> DisasterView.Mountains(region, volcanoes)
            name == "earthquake" && quake != null -> earthquake(region, quake, quakes)
            name == "tsunami" && tsunami != null -> DisasterView.Sea(region, tsunami)
            else -> null
        }
        val received = when (name) {
            "warnings" -> warnings != null
            "earthquake" -> quake != null
            "tsunami" -> tsunami != null
            "outlook" -> outlook != null
            "volcano" -> volcanoes != null
            "great_quake" -> explained.isNotEmpty()
            "typhoon" -> typhoons.isNotEmpty()
            "flood" -> rivers.isNotEmpty()
            else -> true
        }
        val rain = if (name == "portal") sample ?: this.rain.radar.held(region) else null
        // Without the wanted one, the screen stays as it is. Another earthquake in its place would mislead.
        if (wanted.isNotEmpty() && quake == null) return JSONObject().put("shown", false).put("reason", "not_found")
            .put("message", "This earthquake is not or no longer among the last $MAX_QUAKES of this device. Tell the user so. last_earthquakes has those that can be shown now.").put("last_earthquakes", listed(quakes, region)).noted()
        val result = JSONObject().put("shown", received && if (view == null) showSummary(region, rain, show) else show(panel(view)))
        fun put(key: String, event: DisasterEvent?) = result.put(key, event?.let { DisasterFacts.of(it, region, japanese()) } ?: NOT_RECEIVED)
        if (asked("warnings", "outlook")) {
            put("warnings", warnings)
            put("next_hours", outlook)
            if (bulletins.isNotEmpty()) result.put("bulletins", JSONArray(bulletins.map { DisasterFacts.of(it, region, japanese()) }))
        }
        if (asked("volcano")) put("volcanoes", volcanoes)
        if (asked("earthquake")) put("earthquake", quake)
        if (name == "earthquake" && quake != null) result.put(QUAKE_ID, quake.id).put("last_earthquakes", listed(quakes, region))
        if (asked("tsunami", "earthquake") && latest) put("tsunami", tsunami)
        fun list(key: String, events: List<DisasterEvent>, always: Boolean) {
            if (events.isNotEmpty()) result.put(key, JSONArray(events.take(MAX_HAZARDS).map { DisasterFacts.of(it, region, japanese()) })) else if (always) result.put(key, NONE_RECEIVED)
        }
        if (long != null) put("long_period_ground_motion", long)
        list("great_earthquake_information", explained.ifEmpty { greatQuakes }, name == "great_quake")
        list("typhoons", typhoons, name == "typhoon")
        // Several typhoons can be there at once.
        for (chance in chances) typhoons.indexOfFirst { it.id == chance.typhoon }.takeIf { it in 0 until MAX_HAZARDS }
            ?.let { result.getJSONArray("typhoons").getJSONObject(it).put("storm_probability", DisasterFacts.of(chance, region, japanese())) }
        list("river_floods", rivers, name == "flood")
        if (name == "portal") {
            put("weather", latestWeek(region))
            result.put("rain", rain?.facts() ?: "Loading on the screen. If asked, call ${RainScreen.COMMAND}.")
            list("heat_alerts", heat(), always = false)
        }
        return result.noted()
    }

    /** Enough to choose one of them by its id. The position is what the card shows, and it changes with every new earthquake. */
    private fun listed(quakes: List<Quake>, region: Region) = JSONArray(quakes.mapIndexed { i, quake ->
        val facts = DisasterFacts.of(quake, region, japanese())
        JSONObject().put(QUAKE_ID, quake.id).put("position", i + 1).apply { for (key in LISTED) put(key, facts.opt(key)) }
    })

    private fun JSONObject.noted() = apply { problem(state.value.axis.phase)?.let { put("receiver", it) } }

    fun weather(show: (Drawable) -> Boolean): JSONObject {
        val region = chosenRegion()
        val week = latestWeek(region)
        val heat = heat()
        val now = state.value.weather.forecast
        return JSONObject().put("shown", week != null && show(panel(DisasterView.Week(region, week, heat))))
            .put("region", region.fullName(japanese()))
            .put("forecast", week?.let { DisasterFacts.of(it, region, japanese()) } ?: NOT_RECEIVED)
            .put("now", now?.let { JSONObject().put("sky", it.sky.name.lowercase()).put("temperature_c", it.temperature).put("source", "Open-Meteo") })
            .put("heat_alerts", if (heat.isEmpty()) null else JSONArray(heat.map { DisasterFacts.of(it, region, japanese()) }))
            .noted()
    }

    // The standby cards show the same views, but decide by themselves which and when.

    fun summaryView(rain: Rain?): DisasterView? = region?.let { summary(it).copy(rain = rain) }

    fun weatherView(): DisasterView? = region?.let { place -> latestWeek(place)?.let { DisasterView.Week(place, it, heat()) } }

    fun newsView(): DisasterView? = news("")

    /** The newest of the earthquakes that arrived, also if its report was taken back. */
    fun quakeView(arrived: List<DisasterEvent>): DisasterView? = newest(arrived).firstOrNull()?.let(::view)

    fun quakeSound(arrived: List<DisasterEvent>) = newest(arrived).map(DisasterRules::sound).minOrNull() ?: DisasterSound.INFO

    /** The facts of all of them for Muse. */
    fun quakeFacts(arrived: List<DisasterEvent>): String {
        val place = region ?: return ""
        val facts = newest(arrived).map { DisasterFacts.of(it, place, japanese()) }
        return (facts.singleOrNull() ?: JSONArray(facts)).toString()
    }

    /** Fuller reports may have come while they waited. */
    private fun newest(arrived: List<DisasterEvent>) = arrived.filterIsInstance<Quake>().sortedByDescending { it.reported }.distinctBy { it.id }
        .map { quake -> runCatching { store.latest(quake.subject) as? Quake }.getOrNull()?.takeIf { it.reported >= quake.reported } ?: quake }

    /** What is worth a look now, by the name of its view, the most urgent first. Advisories are in the summary only, because there is nearly always one. */
    fun hazardViews(): List<Pair<String, DisasterView>> {
        val place = region ?: return emptyList()
        val tsunami = latestTsunami()?.takeIf { it.coasts.any { coast -> coast.level > TsunamiLevel.FORECAST } && fresh(it) }
        val warnings = latestWarnings(place)?.takeIf { it.level >= 3 }
        val quake = store.latestQuake()?.takeIf(::fresh)
        val volcanoes = latestVolcanoes()?.takeIf { report -> report.main?.let { it.near && it.level >= 2 } == true }
        val great = greatQuakes()
        val typhoons = typhoons(place)
        val rivers = rivers()
        val outlook = warnings?.let { latestOutlook(place) }
        return listOfNotNull(
            tsunami?.let { "tsunami" to DisasterView.Sea(place, it) },
            if (great.isEmpty()) null else "great_quake" to DisasterView.GreatQuakes(place, great),
            warnings?.let { "warnings" to DisasterView.Warnings(place, it, outlook) },
            outlook?.let { "outlook" to DisasterView.Hours(place, it) },
        ) + store.bulletins(clock()).map { it.subject to DisasterView.Words(place, it) } + listOfNotNull(
            if (rivers.isEmpty()) null else "flood" to DisasterView.Rivers(place, rivers),
            if (typhoons.isEmpty()) null else "typhoon" to DisasterView.Typhoons(place, typhoons, chances()),
            volcanoes?.let { "volcano" to DisasterView.Mountains(place, it) },
            quake?.let { "earthquake" to earthquake(place, it) },
        )
    }

    private fun fresh(event: DisasterEvent) = event.reported.plus(FRESH) > clock()

    /** [id] is that of one of the last news flashes. Without it, the latest one is shown. */
    fun news(id: String = "", show: (Drawable) -> Boolean): JSONObject {
        val all = latestNews()
        val last = all.take(MAX_NEWS)
        val view = news(id, last)
        val place = region ?: SAMPLE_REGION
        val result = JSONObject().put("shown", view != null && show(panel(view)))
        // Without the wanted one, the screen stays as it is.
        if (view != null) result.put(NEWS_ID, view.report.id)
        else if (id.isNotEmpty()) result.put("reason", "not_found").put("message", "This news flash is not or no longer among the last $MAX_NEWS of this device. Tell the user so. news has those that can be shown now.")
        return result.put("count_in_24_hours", all.size)
            .put("news", JSONArray(last.mapIndexed { i, flash -> DisasterFacts.of(flash, place, japanese()).put(NEWS_ID, flash.id).put("position", i + 1) }))
            .noted()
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
        const val WEATHER = "echo_muse.weather.show"
        const val NEWS = "echo_muse.news.show"
        private val VIEWS = listOf("portal", "warnings", "outlook", "earthquake", "tsunami", "volcano", "great_quake", "typhoon", "flood")
        const val NOT_RECEIVED = "not_received"
        /** These reports come only when there is something, so that it is not known whether one is missing. */
        const val NONE_RECEIVED = "This device has received none that is in force now. Say only that, and not that there is no danger."
        /** How many of the last earthquakes the card and Muse can go through. */
        const val MAX_QUAKES = 10
        /** Begins the name of the view of one quake, before its id. */
        const val QUAKE = "earthquake/"
        /** The source gives an earthquake the same id in all of its reports. */
        const val QUAKE_ID = "earthquake_id"
        /** How many of the last news flashes the card and Muse can go through. */
        const val MAX_NEWS = 10
        /** Begins the name of the view of one news flash, before its id. */
        const val NEWS_VIEW = "news/"
        const val NEWS_ID = "news_id"
        private val LISTED = listOf("occurred", "epicenter", "magnitude", "max_intensity", "intensity_in_region", "sample")
        private const val MAX_HAZARDS = 3
        private const val CHECK_MS = 200L
        /** For how long an earthquake or a tsunami has a card on the standby screen. */
        private val FRESH: Duration = Duration.ofHours(24)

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
                    "how they will change in the next hours, the last $MAX_QUAKES earthquakes (地震), tsunami warnings (津波), volcanoes (火山), typhoons (台風), river floods (川の氾濫, 指定河川洪水予報), " +
                    "and 南海トラフ地震臨時情報 or 後発地震注意情報. " +
                    "Always call it first when the user asks about 防災情報, 気象災害ポータル (気象・災害情報ポータル), 天気のまとめ, or just the ポータル, まとめ or 一覧 (the name need not match exactly: choose the portal closest in meaning, echo_muse.device_status.show for the Echo or 本体, echo_muse.iphone.show for the iPhone), ダッシュボード, warnings, earthquakes, tsunami, volcanoes, typhoons, floods or disaster information, also in the middle of a call. " +
                    "The device receives official reports live, so do not search the web instead. Search only if the result lacks what was asked or the user asks for the web. " +
                    "Then explain it briefly in your own words. Use only the returned facts. " +
                    "If something is not_received, say that this device has no information on it. Never say then that there is no warning or no danger.",
                required = mapOf("view" to Parameter(JsonType.STRING, "\"portal\" for everything, \"warnings\" for those in force, \"outlook\" for how long they last, \"earthquake\", \"tsunami\", \"volcano\", \"typhoon\", \"flood\" for rivers, or \"great_quake\" for 南海トラフ and 後発地震")),
                optional = mapOf(QUAKE_ID to Parameter(JsonType.STRING, "Only for \"earthquake\": the $QUAKE_ID of one of the last $MAX_QUAKES. The latest one if left out. " +
                    "last_earthquakes in the result lists all of them, newest first, so for \"the one before\" or \"the one in Chiba\" find the $QUAKE_ID there and call this again. " +
                    "Never make one up. position is what the card shows, such as 3 of 10, and changes when a new earthquake comes.")),
            ) { args ->
                allowed()
                answerCommand(SHOW) { disasters().show(args.optString("view"), args.optString(QUAKE_ID), show) }
            },
            Command(
                WEATHER,
                "Show the weather forecast (天気予報) for the user's region on this device's screen and return it: today, the coming week, possible warnings, heat stroke alerts (熱中症警戒アラート), and the trend for two weeks. " +
                    "Call it first when the user asks about the weather, for example \"天気を出して\", also in the middle of a call. Do not search the web instead, unless the user asks about another place or the result lacks what was asked. " +
                    "Then answer briefly in your own words. If forecast is not_received, say so.",
            ) {
                allowed()
                answerCommand(WEATHER) { disasters().weather(show) }
            },
            Command(
                NEWS,
                "Show a news flash (ニュース速報) on this device's screen and return the last ones of 24 hours, at most $MAX_NEWS, newest first. Call it when the user asks for ニュース速報 or for news on this device. " +
                    "The screen has one at a time, the latest if $NEWS_ID is left out, and buttons for the others. To show another one, find its $NEWS_ID in the result and call this again. " +
                    "The list has only what this device received, so it can be empty. For more or other news, search the web.",
                optional = mapOf(NEWS_ID to Parameter(JsonType.STRING, "The $NEWS_ID of one of the returned news flashes. Never make one up. position is what the card shows, such as 3 of 10, and changes when a new one comes.")),
            ) { args ->
                allowed()
                answerCommand(NEWS) { disasters().news(args.optString(NEWS_ID), show) }
            },
            Command(
                HISTORY,
                "List earlier earthquakes or warnings that this device has received, newest first. " +
                    "Use it, and not the web, for questions about the past, such as \"were there any earthquakes of intensity 3 or more this week?\". " +
                    "To show one of the last $MAX_QUAKES earthquakes on the screen, use $SHOW with its $QUAKE_ID. " +
                    "The list can have gaps, so an empty list does not prove that nothing happened.",
                required = mapOf("kind" to Parameter(JsonType.STRING, "\"earthquake\" or \"warnings\"")),
                optional = mapOf(
                    "days" to Parameter(JsonType.INTEGER, "How many days back, from 1 to 365. 7 if left out."),
                    "min_intensity" to Parameter(JsonType.INTEGER, "Smallest maximum intensity (最大震度) from 1 to 7. 5 and 6 include 弱. 1 if left out."),
                ),
            ) { args ->
                allowed()
                answerCommand(HISTORY) { disasters().history(args.optString("kind"), args.optInt("days", 7), args.optInt("min_intensity", 1)) }
            },
        )
    }
}

/** For the commands that need the region of the user. */
internal fun Region?.orAsk(): Region = this
    ?: throw CommandFailure("no_region", "No region is set. Ask the user to choose one under Weather in the settings of this device.")

internal inline fun answerCommand(name: String, action: () -> JSONObject): JSONObject = try {
    action().also { CallDiagnostics.record(name, "ok") }
} catch (e: CommandFailure) {
    CallDiagnostics.record(name, e.code)
    // Muse gets no reason with a failure, and it can help the user with this one.
    if (e.code != "no_region") throw e
    JSONObject().put("shown", false).put("reason", e.code).put("message", e.message)
}
