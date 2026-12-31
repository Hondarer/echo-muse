package jp.nuits.echomuse.service

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.drawable.Drawable
import jp.nuits.echomuse.audio.DisasterSound
import jp.nuits.muse.protocol.CallSilenceTimer
import jp.nuits.muse.protocol.CommandFailure
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.Duration
import java.time.Instant

class DisastersTest {
    private val areas = File("src/main/assets/${MapAreas.ASSET}").useLines { MapAreas(it) }
    private val coasts = File("src/main/assets/${MapAreas.COASTS}").useLines { MapAreas(it) }
    private val tokyo = Region("1000001", "東京都", "千代田区", "Tokyo", "Chiyoda", 35.694, 139.762)
    private val now = Instant.parse("2026-12-28T10:00:00Z")
    private val rain = Warning("レベル3大雨警報", 3)
    private val thunder = Warning("雷注意報", 2)

    private fun warnings(vararg list: Warning, at: Instant = now) = RegionWarnings("130010", at, list.toList(), "夜まで", mapOf("130010" to 3))
    private fun quake(home: Shaking?, id: String = "q", at: Instant = now, strongest: Shaking = Shaking.FOUR) = Quake(
        id, at, at, "沖", 35.5, 141.0, 5.2, 40, strongest, home, listOf(ShakenPlace("千葉県", 35.7, 140.8, Shaking.FOUR)), "心配なし",
    )

    private fun early(home: Shaking?, id: String = "q", at: Instant = now) =
        quake(home, id, at).copy(place = "", latitude = null, longitude = null, magnitude = null, depthKm = null)
    private fun tsunami(level: TsunamiLevel?, at: Instant = now, near: List<String> = listOf("312")) = Tsunami(
        at, listOfNotNull(level?.let { CoastTsunami("312", "東京湾内湾", it, at.plusSeconds(1200), height = "1m") }, CoastTsunami("300", "茨城県", TsunamiLevel.WARNING, height = "3m")), near,
    )

    private class Picture(val view: DisasterView) : Drawable() {
        override fun draw(canvas: Canvas) = Unit
        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(filter: ColorFilter?) = Unit
        @Deprecated("Deprecated in Java")
        override fun getOpacity() = 0
    }

    private class MemoryStore(private val broken: Boolean = false) : DisasterStore {
        val events = mutableListOf<DisasterEvent>()
        private val newest get() = events.asReversed().sortedByDescending { it.reported }

        override fun save(event: DisasterEvent): Boolean {
            check(!broken)
            return (events.none { it.key == event.key }).also { if (it) events += event }
        }
        override fun latest(subject: String) = check(!broken).let { newest.firstOrNull { it.subject == subject } }
        override fun lastQuakes(count: Int) = newest.filterIsInstance<Quake>().distinctBy { it.id }.filter { !it.withdrawn }.sortedByDescending { it.occurred }.take(count)
        override fun quakes(since: Instant, atLeast: Shaking) =
            newest.filterIsInstance<Quake>().distinctBy { it.id }.filter { it.reported >= since && it.strongest >= atLeast && !it.withdrawn }
        override fun warnings(area: String, since: Instant) = newest.filterIsInstance<RegionWarnings>().filter { it.area == area && it.reported >= since }
        override fun bulletins(now: Instant) = newest.filterIsInstance<Bulletin>().distinctBy { it.subject }.filter { it.until > now }
        override fun news(since: Instant) = newest.filterIsInstance<NewsFlash>().filter { it.reported >= since }
        override fun <T : DisasterEvent> each(type: Class<T>): List<T> = newest.filterIsInstance(type).distinctBy { it.subject }
        override fun clearSamples() { events.removeAll { it.sample } }
    }

    private val state = MutableStateFlow(EchoMuseUiState(weather = WeatherState(region = tokyo)))
    private val log = mutableListOf<String>()
    private var callStarts = true
    private var heard = true
    private var calling = false
    private var prepared = 0

    private class Radar(var held: Rain? = null, private val answer: suspend (Boolean) -> Rain? = { null }) : RainSource {
        override fun held(region: Region) = held
        override suspend fun load(region: Region, maps: Boolean) = answer(maps)
    }

    private val arrived = mutableListOf<NewsFlash>()
    private val quakes = mutableListOf<Quake>()
    private val forNight = mutableListOf<Boolean>()
    private val redrawn = mutableListOf<Pair<Drawable, DisasterView>>()
    private val waiting = mutableListOf<suspend () -> Unit>()

    private fun rainScreen(radar: RainSource) = RainScreen(radar, { state.value.weather.region }, ::Picture, { true }, { now })

    private fun center(store: DisasterStore = MemoryStore(), radar: RainSource = Radar()) = Disasters(
        state, store, { areas }, { coasts }, ::Picture, { "1310100" }, { calling },
        object : Disasters.Actions {
            override fun wakeScreen() { log += "wake" }
            override suspend fun chime(sound: DisasterSound) { log += "chime" }
            override suspend fun prepare(briefing: DisasterBriefing): CallBriefing.Voice? {
                prepared++
                return null
            }
            override fun call(briefing: DisasterBriefing): Boolean {
                log += "call"
                assertSame(state.value.alertPanel, briefing.panel)
                briefing.heard = heard && callStarts
                return callStarts
            }
            override fun request(facts: String, sample: Boolean) = facts
        },
        { true }, { now }, Disasters.Timing(shownMs = 200, afterCallMs = 0), rainScreen(radar),
        redraw = { panel, view -> redrawn += panel to view }, later = { waiting += it }, newsArrived = { arrived += it }, quakeArrived = { quake, atNight ->
            quakes += quake
            forNight += atNight
        },
    )

    /** Handles the reports and returns what happened. */
    private fun present(vararg events: DisasterEvent, store: DisasterStore = MemoryStore(), during: suspend () -> Unit = {}): List<String> = runBlocking {
        val center = center(store)
        events.forEach(center::receive)
        val running = launch { center.run() }
        during()
        delay(400)
        running.cancel()
        assertNull(state.value.alertPanel)
        log
    }

    @Test fun findsTheAreaOfAPlace() {
        assertEquals("130010", areas.at(35.694, 139.762).code)
        assertEquals("270000", areas.at(34.694, 135.502).code)
        assertEquals(153, areas.all.size)
    }

    @Test fun keepsReportsAsJson() {
        for (event in listOf(warnings(rain, thunder), quake(Shaking.FIVE_LOW), quake(null).copy(magnitude = null, depthKm = null), early(Shaking.FOUR).copy(withdrawn = true))) {
            val json = org.json.JSONObject(event.toJson().toString())
            assertEquals(event, if (event is Quake) Quake.fromJson(json) else RegionWarnings.fromJson(json))
        }
    }

    @Test fun opensOnlyForWhatMatters() {
        fun react(event: DisasterEvent, previous: DisasterEvent? = null, night: Boolean = false) = DisasterRules.react(event, previous, now, night)
        assertEquals(DisasterReaction.NONE, react(warnings(thunder)))
        assertEquals(DisasterReaction.ANNOUNCE, react(warnings(rain, thunder)))
        assertEquals(DisasterReaction.NONE, react(warnings(rain, thunder), warnings(rain)))
        assertEquals(DisasterReaction.ANNOUNCE, react(warnings(rain.copy(level = 4)), warnings(rain)))
        // Still in force after a power cut.
        assertEquals(DisasterReaction.ANNOUNCE, react(warnings(rain, at = now.minus(Duration.ofHours(5)))))
        assertEquals(DisasterReaction.NONE, react(quake(Shaking.TWO)))
        assertEquals(DisasterReaction.NONE, react(quake(null)))
        fun from(shaking: Shaking, event: Quake, previous: Quake? = null) = DisasterRules.react(event, previous, now, night = false, quakeFrom = shaking)
        assertEquals(DisasterReaction.ANNOUNCE, from(Shaking.TWO, quake(Shaking.TWO)))
        assertEquals(DisasterReaction.NONE, from(Shaking.FOUR, quake(Shaking.THREE)))
        // A later report comes too, but only the first time that it is strong enough.
        assertEquals(DisasterReaction.ANNOUNCE, from(Shaking.FOUR, quake(Shaking.FOUR), quake(Shaking.THREE)))
        assertEquals(DisasterReaction.NONE, from(Shaking.THREE, quake(Shaking.FOUR), quake(Shaking.THREE)))
        // What shook elsewhere in the area need not have shaken here.
        assertEquals(DisasterReaction.NONE, react(early(Shaking.FOUR)))
        assertEquals(DisasterReaction.ANNOUNCE, react(quake(Shaking.THREE), early(Shaking.FOUR)))
        assertEquals(DisasterReaction.ANNOUNCE, react(early(Shaking.FIVE_LOW)))
        assertEquals(DisasterReaction.NONE, from(Shaking.SIX_LOW, early(Shaking.FIVE_LOW)))
        assertEquals(DisasterReaction.ANNOUNCE, react(quake(Shaking.THREE)))
        assertEquals(DisasterReaction.NONE, react(quake(Shaking.THREE), quake(Shaking.THREE)))
        assertEquals(DisasterReaction.NONE, react(quake(Shaking.SIX_LOW, at = now.minus(Duration.ofMinutes(11)))))
        assertEquals(DisasterReaction.SCREEN, react(warnings(rain), night = true))
        assertEquals(DisasterReaction.NONE, react(quake(Shaking.FOUR), night = true))
        assertEquals(DisasterReaction.ANNOUNCE, DisasterRules.react(quake(Shaking.FOUR), null, now, night = true, quakeFrom = Shaking.FOUR))
        assertEquals(DisasterReaction.ANNOUNCE, react(warnings(rain.copy(level = 4)), night = true))
        assertEquals(DisasterReaction.ANNOUNCE, react(quake(Shaking.FIVE_LOW), night = true))
    }

    @Test fun choosesTheSoundByTheDanger() {
        val events = mapOf(
            warnings(rain) to DisasterSound.WARNING,
            warnings(Warning("レベル4大雨危険警報", 4)) to DisasterSound.DANGER,
            quake(Shaking.FOUR) to DisasterSound.INFO,
            quake(Shaking.FIVE_LOW) to DisasterSound.WARNING,
            quake(Shaking.FIVE_LOW).copy(withdrawn = true) to DisasterSound.INFO,
            tsunami(TsunamiLevel.MAJOR) to DisasterSound.TSUNAMI,
            tsunami(TsunamiLevel.ADVISORY) to DisasterSound.WARNING,
            // Far away, or lifted.
            tsunami(null) to DisasterSound.INFO,
        )
        assertEquals(events.values.toList(), events.keys.map(DisasterRules::sound))
    }

    @Test fun opensForATsunamiNearTheUser() {
        fun react(event: Tsunami, previous: Tsunami? = null, night: Boolean = false) = DisasterRules.react(event, previous, now, night)
        assertEquals(DisasterReaction.NONE, react(tsunami(null)))
        assertEquals(DisasterReaction.NONE, react(tsunami(TsunamiLevel.FORECAST)))
        assertEquals(DisasterReaction.ANNOUNCE, react(tsunami(TsunamiLevel.ADVISORY)))
        assertEquals(DisasterReaction.SCREEN, react(tsunami(TsunamiLevel.ADVISORY), night = true))
        assertEquals(DisasterReaction.ANNOUNCE, react(tsunami(TsunamiLevel.WARNING), tsunami(TsunamiLevel.ADVISORY), night = true))
        assertEquals(DisasterReaction.NONE, react(tsunami(TsunamiLevel.WARNING), tsunami(TsunamiLevel.WARNING)))
        // Lifted, but not when that was hours ago or the user has moved.
        assertEquals(DisasterReaction.ANNOUNCE, react(tsunami(null), tsunami(TsunamiLevel.WARNING)))
        assertEquals(DisasterReaction.NONE, react(tsunami(null, now.minusSeconds(3600)), tsunami(TsunamiLevel.WARNING)))
        assertEquals(DisasterReaction.NONE, react(tsunami(null, near = listOf("320")), tsunami(TsunamiLevel.WARNING)))
    }

    @Test fun keepsTheNightAtOrAboveTheDay() {
        fun day(day: Shaking, night: Shaking) = DisasterRules.quakeFrom(day, night, changed = day)
        fun night(day: Shaking, night: Shaking) = DisasterRules.quakeFrom(day, night, changed = night)
        assertEquals(Shaking.TWO to Shaking.FOUR, day(Shaking.TWO, Shaking.FOUR))
        assertEquals(Shaking.FIVE_LOW to Shaking.FIVE_LOW, day(Shaking.FIVE_LOW, Shaking.FOUR))
        assertEquals(Shaking.TWO to Shaking.TWO, night(Shaking.THREE, Shaking.TWO))
        assertEquals(Shaking.THREE to Shaking.THREE, night(Shaking.THREE, Shaking.THREE))
    }

    @Test fun showsAnEarthquakeOnce() {
        val store = MemoryStore()
        val center = center(store)
        val first = early(Shaking.FIVE_LOW)
        val full = quake(Shaking.FIVE_LOW, at = now.plusSeconds(120))
        center.receive(first)
        center.receive(full)
        // Stronger than first reported, but it has been on the screen already.
        center.receive(quake(Shaking.FIVE_HIGH, at = now.plusSeconds(180)))
        assertEquals(listOf(first), quakes)
        // It is the card that shows it, with what is known by then.
        assertEquals(emptyList<String>(), present(quake(Shaking.FIVE_LOW, "other"), store = store))
        assertEquals(Shaking.FIVE_HIGH, (center.quakeView(listOf(first)) as DisasterView.Earthquake).report.home)
        assertEquals(DisasterSound.WARNING, center.quakeSound(listOf(quake(Shaking.THREE, "weak"), first)))
        assertEquals(2, JSONArray(center.quakeFacts(listOf(first, quake(Shaking.THREE, "weak")))).length())
    }

    @Test fun tellsThatAReportWasWithdrawn() {
        val store = MemoryStore()
        center(store).receive(early(Shaking.FOUR))
        log.clear()
        val center = center(store)
        center.withdraw(JmaReports.Withdrawal("other", now, early = true))
        center.withdraw(JmaReports.Withdrawal("q", now, early = true))
        assertNull(store.latestQuake())
        assertTrue((store.latest("quake:q") as Quake).withdrawn)
        // The full report outlives the withdrawal of the first one.
        store.save(quake(Shaking.FOUR, "full"))
        center.withdraw(JmaReports.Withdrawal("full", now, early = true))
        assertEquals("full", store.latestQuake()!!.id)
        val strong = early(Shaking.FIVE_LOW, "new")
        center.receive(strong)
        center.withdraw(JmaReports.Withdrawal("new", now, early = true))
        assertEquals(listOf(false, true), quakes.map { it.withdrawn })
        // The list leaves it out, but whoever saw the card has to see this.
        assertTrue((center.quakeView(quakes) as DisasterView.Earthquake).report.withdrawn)
        assertTrue("took this report back" in center.quakeFacts(quakes))
    }

    @Test fun answersAboutATsunami() {
        val store = MemoryStore()
        val center = center(store)
        assertEquals(Disasters.NOT_RECEIVED, center.show("tsunami") { true }.getString("tsunami"))
        store.save(tsunami(TsunamiLevel.WARNING))
        val facts = center.show("tsunami") { true }.getJSONObject("tsunami")
        assertEquals("津波警報", facts.getJSONArray("near_region").getJSONObject(0).getString("level"))
        assertEquals("茨城県", facts.getJSONObject("elsewhere").getJSONArray("津波警報").getString(0))
        assertTrue(facts.getString("advice").startsWith("Leave the shore"))
        assertTrue(center.show("earthquake") { true }.has("tsunami"))
    }

    @Test fun announcesOnceAndCloses() {
        val report = warnings(rain)
        assertEquals(listOf("wake", "chime", "call"), present(report, report))
    }

    @Test fun showsThePanelWithoutAVoice() {
        callStarts = false
        assertEquals(listOf("wake", "chime", "call"), present(warnings(rain)) { delay(100); assertTrue(state.value.alertPanel is Picture) })
    }

    @Test fun startsNoCallWhenTurnedOff() {
        state.update { it.copy(autoCalls = false) }
        // Not even for the most severe reports.
        assertEquals(listOf("wake", "chime"), present(tsunami(TsunamiLevel.MAJOR)) { delay(100); assertTrue(state.value.alertPanel is Picture) })
        // Muse is not asked for an explanation that nobody hears.
        assertEquals(0, prepared)
    }

    @Test fun staysSilentAtNight() {
        state.update { it.copy(nightDimEnabled = true) }
        assertEquals(listOf("wake"), present(warnings(rain)) { delay(50); assertTrue(state.value.alertPanel != null) })
        log.clear()
        val center = center()
        center.receive(quake(Shaking.FOUR))
        assertEquals(emptyList<Quake>(), quakes)
        // The user chose to hear of these also at night.
        state.update { it.copy(quakeNightFrom = Shaking.FOUR) }
        center.receive(quake(Shaking.FOUR, "next"))
        assertEquals(1, quakes.size)
        // By day, a weaker one comes too, but not if the night begins while it waits.
        state.update { it.copy(nightDimEnabled = false) }
        center.receive(quake(Shaking.THREE, "weak"))
        center.receive(quake(Shaking.FOUR, "strong"))
        assertEquals(listOf(true, false, true), forNight)
    }

    @Test fun showsWhatCannotBeStored() = assertEquals(listOf("wake", "chime", "call"), present(warnings(rain), store = MemoryStore(broken = true)))

    @Test fun showsAnEarthquakeThatCannotBeStored() {
        val center = center(MemoryStore(broken = true))
        center.receive(quake(Shaking.FOUR))
        assertEquals(Shaking.FOUR, (center.quakeView(quakes) as DisasterView.Earthquake).report.home)
    }

    @Test fun waitsForTheEndOfACall() {
        calling = true
        state.update { it.copy(callPhase = CallPhase.LISTENING) }
        assertEquals(listOf("wake", "chime", "call"), present(warnings(rain)) {
            delay(100)
            assertEquals(emptyList<String>(), log)
            calling = false
            state.update { it.copy(callPhase = CallPhase.IDLE) }
        })
    }

    @Test fun neverInterruptsACall() {
        calling = true
        center().receive(warnings(rain.copy(level = 5)))
        assertEquals(emptyList<String>(), log)
    }

    @Test fun showsTheNewestOfWaitingReportsOnce() {
        val store = MemoryStore()
        present(tsunami(TsunamiLevel.ADVISORY), tsunami(TsunamiLevel.WARNING, at = now.plusSeconds(60)), store = store)
        assertEquals(listOf("wake", "chime", "call"), log)
        log.clear()
        // Lifted before it could be shown.
        present(warnings(rain), warnings(at = now.plusSeconds(60)), store = store)
        assertEquals(emptyList<String>(), log)
    }

    @Test fun tellsMissingDataFromNoWarnings() {
        val store = MemoryStore()
        val center = center(store)
        val shown = mutableListOf<DisasterView>()
        fun show(view: String) = center.show(view) { shown += (it as Picture).view; true }
        assertEquals(Disasters.NOT_RECEIVED, show("warnings").getString("warnings"))
        assertFalse(show("warnings").getBoolean("shown"))
        assertEquals(emptyList<DisasterView>(), shown)
        store.save(warnings())
        assertEquals(0, show("warnings").getJSONObject("warnings").getJSONArray("in_force").length())
        assertEquals(Disasters.NOT_RECEIVED, show("summary").getString("earthquake"))
        assertTrue(shown[0] is DisasterView.Warnings && shown[1] is DisasterView.Summary)
        assertThrows(CommandFailure::class.java) { show("map") }
        state.update { it.copy(weather = WeatherState()) }
        assertEquals("no_region", assertThrows(CommandFailure::class.java) { show("summary") }.code)
    }

    private fun volcanoes(level: Int, near: Boolean = true, at: Instant = now, urgent: Boolean? = null) = Volcanoes(
        at, listOf(Volcanoes.Volcano("1", "山", "Yama", 35.0, 139.0, level, true, "入山規制", near, at)),
        listOfNotNull(urgent?.let { Volcanoes.Eruption("1", "山", "噴火", at, "", near, at, it) }),
    )

    @Test fun opensForDangerousVolcanoesAndBulletinsOnly() {
        fun react(event: DisasterEvent, previous: DisasterEvent? = null) = DisasterRules.react(event, previous, now, night = false)
        assertEquals(DisasterReaction.ANNOUNCE, react(volcanoes(2), volcanoes(1)))
        assertEquals(DisasterReaction.NONE, react(volcanoes(2), volcanoes(3)))
        assertEquals(DisasterReaction.NONE, react(volcanoes(3, near = false), volcanoes(1, near = false)))
        // In force for months when the app starts for the first time.
        assertEquals(DisasterReaction.NONE, react(volcanoes(3, at = now.minus(Duration.ofDays(90)))))
        // Some volcanoes erupt every day. Only a call to protect oneself opens the screen, and only once.
        assertEquals(DisasterReaction.NONE, react(volcanoes(1, urgent = false)))
        assertEquals(DisasterReaction.ANNOUNCE, react(volcanoes(1, urgent = true), volcanoes(1)))
        assertEquals(DisasterReaction.NONE, react(volcanoes(1, urgent = true), volcanoes(1, urgent = true)))
        val tornado = Bulletin("竜巻注意情報", now, "text", now.plusSeconds(3600))
        assertEquals(DisasterReaction.ANNOUNCE, react(tornado))
        assertEquals(DisasterReaction.NONE, react(tornado.copy(reported = now.plusSeconds(1800)), tornado))
        assertEquals(DisasterReaction.NONE, react(tornado.copy(until = now)))
        val quiet = listOf(NewsFlash("s", now, listOf("a")), Outlook("1", now, listOf(now), listOf(Outlook.Row("大雨", true, listOf(5)))), WeekForecast("130010", now, emptyList(), emptyList(), null))
        assertEquals(quiet.map { DisasterReaction.NONE }, quiet.map { react(it) })
        assertEquals(DisasterSound.DANGER, DisasterRules.sound(tornado.copy(name = "線状降水帯発生")))
        assertEquals(DisasterSound.WARNING, DisasterRules.sound(tornado))
        assertEquals(DisasterSound.DANGER, DisasterRules.sound(volcanoes(4)))
    }

    @Test fun showsEveryKindOfData() {
        val store = MemoryStore()
        val center = center(store)
        val samples = DisasterSamples(tokyo, areas, coasts) { it.name }
        var shown: DisasterView? = null
        val show = { picture: Drawable -> shown = (picture as Picture).view; true }
        assertEquals(Disasters.NOT_RECEIVED, center.weather(show).getString("forecast"))
        assertFalse(center.news(show = show).getBoolean("shown"))
        assertNull(shown)
        val events = listOf(samples.outlook(now, "1310100"), samples.forecast(now), samples.volcanoes(now), samples.tornado(now), samples.warnings(now, danger = false)) + samples.news(now)
        events.forEach(store::save)
        val summary = center.show("summary", show = show)
        val view = shown as DisasterView.Summary
        assertEquals(listOf(1, 7), listOf(view.bulletins.size, view.week!!.days.size))
        assertTrue(view.outlook != null && view.volcanoes!!.main!!.level == 2)
        assertFalse("the news has a card of its own", summary.has("news"))
        assertEquals("竜巻注意情報", summary.getJSONArray("bulletins").getJSONObject(0).getString("about"))
        assertEquals("advisory", center.show("outlook", show = show).getJSONObject("next_hours").getJSONArray("dangers").getJSONObject(0).getJSONArray("expected").getJSONObject(0).getString("as_strong_as"))
        assertTrue(shown is DisasterView.Hours)
        assertEquals(1, center.show("volcano", show = show).getJSONObject("volcanoes").getJSONArray("near_region").length())
        assertTrue(shown is DisasterView.Mountains)
        assertEquals(7, center.weather(show).getJSONObject("forecast").getJSONArray("days").length())
        assertTrue(shown is DisasterView.Week)
        assertEquals(3, center.news(show = show).getJSONArray("news").length())
        assertTrue(shown is DisasterView.News)
        for (event in events) assertEquals(DisasterFacts.SAMPLE, DisasterFacts.of(event, tokyo, japanese = true).getString("sample"))
    }

    @Test fun opensForGreatEarthquakesAndRiversNearTheUser() {
        fun react(event: DisasterEvent, previous: DisasterEvent? = null, night: Boolean = false) = DisasterRules.react(event, previous, now, night)
        val samples = DisasterSamples(tokyo, areas, coasts) { it.name }
        fun great(stage: GreatQuake.Stage, near: Boolean = true, at: Instant = now) = samples.greatQuake(at).copy(stage = stage, near = near)
        assertEquals(DisasterReaction.ANNOUNCE, react(great(GreatQuake.Stage.INVESTIGATING)))
        assertEquals(DisasterReaction.ANNOUNCE, react(great(GreatQuake.Stage.CAUTION), great(GreatQuake.Stage.INVESTIGATING)))
        assertEquals(DisasterReaction.NONE, react(great(GreatQuake.Stage.CAUTION), great(GreatQuake.Stage.CAUTION)))
        assertEquals(DisasterReaction.NONE, react(great(GreatQuake.Stage.CAUTION, near = false)))
        // Still in force after a power cut, and long over.
        assertEquals(DisasterReaction.ANNOUNCE, react(great(GreatQuake.Stage.CAUTION, at = now.minus(Duration.ofDays(2)))))
        assertEquals(DisasterReaction.NONE, react(great(GreatQuake.Stage.CAUTION, at = now.minus(Duration.ofDays(8)))))
        assertEquals(DisasterReaction.ANNOUNCE, react(great(GreatQuake.Stage.OVER), great(GreatQuake.Stage.INVESTIGATING)))
        assertEquals(DisasterReaction.NONE, react(great(GreatQuake.Stage.OVER)))
        assertEquals(DisasterReaction.NONE, react(great(GreatQuake.Stage.NOTE)))
        assertEquals(DisasterReaction.SCREEN, react(great(GreatQuake.Stage.CAUTION), night = true))
        assertEquals(DisasterReaction.ANNOUNCE, react(great(GreatQuake.Stage.ALERT), night = true))
        fun river(level: Int, near: Boolean = true) = samples.river(now).copy(level = level, near = near)
        assertEquals(DisasterReaction.ANNOUNCE, react(river(3)))
        assertEquals(DisasterReaction.ANNOUNCE, react(river(4), river(3), night = true))
        assertEquals(DisasterReaction.NONE, react(river(3), river(4)))
        assertEquals(DisasterReaction.NONE, react(river(2)))
        assertEquals(DisasterReaction.NONE, react(river(5, near = false)))
        val quiet = listOf(samples.typhoon(now), samples.stormChance(now), samples.heat(now), samples.longShaking(quake(Shaking.FOUR)))
        for (event in quiet) assertEquals(DisasterReaction.NONE, react(event))
    }

    @Test fun showsRareReports() {
        val store = MemoryStore()
        val center = center(store)
        val samples = DisasterSamples(tokyo, areas, coasts) { it.name }
        var shown: DisasterView? = null
        val show = { picture: Drawable -> shown = (picture as Picture).view; true }
        for ((view, key) in listOf("typhoon" to "typhoons", "flood" to "river_floods", "great_quake" to "great_earthquake_information")) {
            val empty = center.show(view, show = show)
            assertFalse(empty.getBoolean("shown"))
            assertEquals(Disasters.NONE_RECEIVED, empty.getString(key))
        }
        val quake = quake(Shaking.FOUR)
        val events = listOf(samples.typhoon(now), samples.stormChance(now), samples.river(now), samples.greatQuake(now), samples.heat(now), samples.forecast(now), quake, samples.longShaking(quake))
        events.forEach(store::save)
        val typhoon = center.show("typhoon", show = show).getJSONArray("typhoons").getJSONObject(0)
        assertEquals(5, typhoon.getJSONObject("storm_probability").getJSONArray("percent").length())
        assertTrue(typhoon.getJSONObject("nearest_to_user").getInt("km") < 100)
        assertTrue(shown is DisasterView.Typhoons)
        assertEquals(4, center.show("flood", show = show).getJSONArray("river_floods").getJSONObject(0).getInt("level"))
        assertTrue(shown is DisasterView.Rivers)
        assertTrue(center.show("great_quake", show = show).getBoolean("shown") && shown is DisasterView.GreatQuakes)
        assertEquals(3, center.show("earthquake", show = show).getJSONObject("long_period_ground_motion").getInt("max_class"))
        assertEquals(3, (shown as DisasterView.Earthquake).long!!.strongest)
        assertEquals(1, center.weather(show).getJSONArray("heat_alerts").length())
        assertEquals(1, (shown as DisasterView.Week).heat.size)
        val summary = center.show("summary", show = show)
        for (key in listOf("typhoons", "river_floods", "great_earthquake_information", "heat_alerts")) assertEquals(1, summary.getJSONArray(key).length())
        assertEquals(5, (shown as DisasterView.Summary).hazards.all.size)
        // What is over is not shown.
        store.save(samples.typhoon(now.plusSeconds(1)).copy(over = true))
        store.save(samples.river(now.plusSeconds(1)).copy(level = 0))
        store.save(samples.greatQuake(now.plusSeconds(1)).copy(stage = GreatQuake.Stage.OVER))
        center.show("summary", show = show)
        assertEquals(DisasterView.Hazards(chances = listOf(samples.stormChance(now)), heat = listOf(samples.heat(now))), (shown as DisasterView.Summary).hazards)
        for (event in events) if (event != quake) assertEquals(DisasterFacts.SAMPLE, DisasterFacts.of(event, tokyo, japanese = true).getString("sample"))
    }

    @Test fun opensAnotherViewWhenAPartIsPressed() = runBlocking {
        val store = MemoryStore()
        val center = center(store)
        val summary = Picture(DisasterView.News(NewsFlash("s", now, listOf("a"))))
        state.update { it.copy(alertPanel = summary) }
        // There is no data for it.
        center.browse("volcano") { false }
        assertSame(summary, state.value.alertPanel)
        store.save(volcanoes(2))
        val running = launch { center.browse("volcano") { false } }
        delay(50)
        assertTrue((state.value.alertPanel as Picture).view is DisasterView.Mountains)
        running.join()
        assertNull(state.value.alertPanel)
        // During a call the panel is the picture of the call.
        var shown: Drawable? = null
        center.browse("volcano") { shown = it; true }
        assertTrue(shown is Picture && state.value.alertPanel == null)
    }

    @Test fun goesThroughTheLastEarthquakes() = runBlocking {
        val store = MemoryStore()
        val center = center(store)
        for (hours in 0L..11) store.save(quake(Shaking.ONE, "q$hours", now.minus(Duration.ofHours(hours))))
        // A later report on an earlier quake does not make it the latest.
        store.save(quake(Shaking.TWO, "q3", now.minus(Duration.ofHours(3))).copy(reported = now.plusSeconds(60)))
        var shown: Drawable? = null
        fun view() = (shown as Picture).view as DisasterView.Earthquake
        val show = { panel: Drawable -> shown = panel; true }
        val first = center.show("earthquake", show = show)
        assertEquals("q0", view().report.id)
        assertEquals(CardPlace(1, 10, null, "q1"), view().place)
        assertTrue(first.has("tsunami"))
        val list = first.getJSONArray("last_earthquakes")
        assertEquals((1..10).toList(), (0 until list.length()).map { list.getJSONObject(it).getInt("position") })
        assertEquals("q0", first.getString(Disasters.QUAKE_ID))
        for (i in 0 until list.length()) {
            val id = list.getJSONObject(i).getString(Disasters.QUAKE_ID)
            assertEquals(id, center.show("earthquake", id, show).getString(Disasters.QUAKE_ID))
            assertEquals("q$i", view().report.id)
        }
        assertEquals(CardPlace(10, 10, "q8", null), view().place)
        assertEquals(10, CallCard.facts(view(), japanese = true).getInt("position"))
        assertEquals("q9", CallCard.facts(view(), japanese = true).getString(Disasters.QUAKE_ID))
        assertFalse("the tsunami of now is not that of an earlier quake", center.show("earthquake", "q1", show).has("tsunami"))
        center.browse(Disasters.QUAKE + "q2", show)
        assertEquals("q2", view().report.id)
        // It has left the list, so the oldest one takes its place.
        center.browse(Disasters.QUAKE + "q11", show)
        assertEquals("q9", view().report.id)
        // A new one moves the others on, but an id still means the same earthquake.
        store.save(quake(Shaking.ONE, "new", now.plusSeconds(900)))
        center.show("earthquake", "q2", show)
        assertEquals("q2" to 4, view().let { it.report.id to it.place!!.number })
        assertThrows(CommandFailure::class.java) { center.show("volcano", "q2", show) }
        Unit
    }

    @Test fun tellsOfNewsThatHasJustBeenSent() {
        val center = center()
        val flash = NewsFlash("s", now.minusSeconds(60), listOf("a"))
        center.receive(flash)
        center.receive(flash)
        // The same text once more, and what comes after the connection was lost.
        center.receive(flash.copy(reported = now))
        center.receive(flash.copy(reported = now.minusSeconds(601), lines = listOf("old")))
        assertEquals(listOf(flash), arrived)
        center.receive(flash.copy(reported = now, lines = listOf("b")))
        assertEquals(2, arrived.size)
        assertEquals(4, center.news { true }.getInt("count_in_24_hours"))
    }

    @Test fun goesThroughTheLastNews() = runBlocking {
        val store = MemoryStore()
        val center = center(store)
        val flashes = (0L..11).map { NewsFlash("s", now.minus(Duration.ofHours(it)), listOf("news $it")) }
        flashes.forEach(store::save)
        store.save(NewsFlash("s", now.minus(Duration.ofHours(25)), listOf("old")))
        var shown: DisasterView.News? = null
        val show = { panel: Drawable -> shown = (panel as Picture).view as DisasterView.News; true }
        val result = center.news(show = show)
        assertEquals(flashes[0], shown!!.report)
        assertEquals(CardPlace(1, 10, null, flashes[1].id), shown!!.place)
        assertEquals(shown, center.newsView())
        assertEquals(12, result.getInt("count_in_24_hours"))
        val list = result.getJSONArray("news")
        assertEquals(flashes.take(10).map { it.id }, (0 until list.length()).map { list.getJSONObject(it).getString(Disasters.NEWS_ID) })
        assertEquals(flashes[3].id, center.news(flashes[3].id, show).getString(Disasters.NEWS_ID))
        assertEquals(CardPlace(4, 10, flashes[2].id, flashes[4].id), shown!!.place)
        center.browse(Disasters.NEWS_VIEW + flashes[4].id, show)
        assertEquals(flashes[4], shown!!.report)
        // It has left the list, so the oldest one takes its place. Muse gets a reason instead.
        center.browse(Disasters.NEWS_VIEW + flashes[11].id, show)
        assertEquals(flashes[9], shown!!.report)
        val gone = center.news(flashes[11].id) { error("nothing to show") }
        assertEquals("not_found", gone.getString("reason"))
        assertFalse(gone.getBoolean("shown"))
    }

    @Test fun showsNoOtherEarthquakeForOneThatIsGone() {
        val store = MemoryStore()
        store.save(quake(Shaking.ONE, "only"))
        val answer = center(store).show("earthquake", "gone") { error("must not be shown") }
        assertEquals("not_found", answer.getString("reason"))
        assertFalse(answer.getBoolean("shown"))
        assertEquals(1, answer.getJSONArray("last_earthquakes").length())
    }

    @Test fun picksTheHazardsOfTheStandbyScreen() {
        val store = MemoryStore()
        val center = center(store)
        fun names() = center.hazardViews().map { it.first }
        assertEquals(emptyList<String>(), names())
        store.save(quake(null, "old", now.minusSeconds(25 * 3_600)))
        store.save(tsunami(null))
        assertEquals("only the sea of others", listOf("tsunami"), names())
        store.save(quake(null, "new", now))
        store.save(DisasterSamples(tokyo, areas, coasts) { it.name }.warnings(now, danger = false))
        assertEquals(listOf("tsunami", "warnings", "earthquake"), names())
        // All of it is over.
        store.save(tsunami(null, now.plusSeconds(60)).copy(coasts = emptyList()))
        store.save((store.latest("warnings:${areas.at(tokyo.latitude, tokyo.longitude).code}") as RegionWarnings).copy(reported = now.plusSeconds(60), warnings = emptyList()))
        assertEquals(listOf("earthquake"), names())
    }

    @Test fun showsTheRain() = runBlocking {
        state.update { it.copy(weather = it.weather.copy(region = tokyo)) }
        val rain = Rain(tokyo, listOf(RainFrame(0, now, emptyMap())))
        val shown = mutableListOf<DisasterView>()
        val show = { panel: Drawable -> shown.add((panel as Picture).view) }
        val result = rainScreen(Radar { rain }).show(30, show)
        assertTrue(result.getBoolean("shown"))
        assertEquals(0, result.getJSONObject("rain").get("mm_per_hour_now"))
        assertEquals(DisasterView.Rainfall(tokyo, rain, 30), shown.single())
        // The screen has to say it, too, so that nobody takes it for a dry day.
        assertEquals(Disasters.NOT_RECEIVED, rainScreen(Radar()).show(0, show).getString("rain"))
        assertEquals(DisasterView.Rainfall(tokyo, null, 0), shown.last())
        assertThrows(CommandFailure::class.java) { runBlocking { rainScreen(Radar()).show(20, show) } }
        Unit
    }

    @Test fun theSummaryDoesNotWaitForTheRain() = runBlocking {
        state.update { it.copy(weather = it.weather.copy(region = tokyo)) }
        val rain = Rain(tokyo, listOf(RainFrame(0, now, emptyMap())), maps = false)
        val asked = mutableListOf<Boolean>()
        val radar = Radar { maps -> rain.also { asked += maps } }
        val center = center(radar = radar)
        val shown = mutableListOf<Drawable>()
        center.show("summary") { shown.add(it) }
        val first = (shown.single() as Picture).view as DisasterView.Summary
        assertTrue(first.rain == null && first.rainLoading)
        waiting.single()()
        assertEquals(listOf(false), asked)
        assertSame(shown.single(), redrawn.single().first)
        val second = redrawn.single().second as DisasterView.Summary
        assertTrue(second.rain === rain && !second.rainLoading)
        // Nothing is read for a screen that nobody sees, or twice.
        center.show("summary") { false }
        radar.held = rain
        val facts = center.show("summary") { shown.add(it) }
        assertEquals(1, waiting.size)
        assertSame(rain, ((shown.last() as Picture).view as DisasterView.Summary).rain)
        assertEquals(0, facts.getJSONObject("rain").get("mm_per_hour_now"))
    }

    @Test fun aReportStaysWhileTheRadarLoads() = runBlocking {
        state.update { it.copy(weather = it.weather.copy(region = tokyo)) }
        val answer = CompletableDeferred<Rain?>()
        state.update { it.copy(alertPanel = Picture(DisasterView.Rainfall(tokyo, null, 0))) }
        val running = launch { center(radar = Radar { answer.await() }).browse("rain_30") { false } }
        delay(50)
        val report = Picture(DisasterView.News(NewsFlash("s", now, listOf("a"))))
        state.update { it.copy(alertPanel = report) }
        answer.complete(null)
        running.join()
        assertSame(report, state.value.alertPanel)
    }

    @Test fun theTimesOfTheRadarDoNotWaitForNewerRain() = runBlocking {
        state.update { it.copy(weather = it.weather.copy(region = tokyo)) }
        fun rain(at: Instant) = Rain(tokyo, listOf(0, 10).map { RainFrame(it, at.plusSeconds(it * 60L), emptyMap()) })
        val old = rain(now.minusSeconds(600))
        val new = rain(now)
        var renewed = false
        var filled = 0
        val radar = object : RainSource {
            override fun held(region: Region): Rain? = null
            override suspend fun load(region: Region, maps: Boolean) = new.also { renewed = true }
            override suspend fun load(region: Region, minutes: Int) = if (renewed) new else old
            override suspend fun fill(region: Region) { filled++ }
        }
        val after = mutableListOf<suspend () -> Unit>()
        val drawn = mutableListOf<Pair<Drawable, DisasterView>>()
        val screen = RainScreen(radar, { tokyo }, ::Picture, { true }, { now }, { shown, view -> drawn += shown to view }, { after += it })
        val shown = mutableListOf<Drawable>()
        screen.browse("rain_10") { shown.add(it) }
        // The panel has the times of what it shows.
        assertEquals(DisasterView.Rainfall(tokyo, old, 10), (shown.single() as Picture).view)
        assertTrue(!renewed)
        after.single()()
        assertSame(shown.single(), drawn.single().first)
        assertEquals(DisasterView.Rainfall(tokyo, new, 10), drawn.single().second)
        assertEquals(1, filled)
        // Nothing is drawn again without news, or for a panel that is no longer there.
        screen.browse("rain_0") { shown.add(it) }
        after.last()()
        renewed = false
        screen.browse("rain_0") { shown.add(it) }
        val left = after.last()
        screen.browse("rain_10") { shown.add(it) }
        left()
        assertEquals(1, drawn.size)
    }

    @Test fun listsTheHistory() {
        val store = MemoryStore()
        val center = center(store)
        store.save(quake(null, "old", now.minus(Duration.ofDays(9))))
        store.save(quake(Shaking.ONE, "weak", now.minus(Duration.ofDays(2)), strongest = Shaking.TWO))
        store.save(quake(Shaking.THREE, "strong", now.minus(Duration.ofDays(1)), strongest = Shaking.FIVE_LOW))
        assertEquals(2, center.history("earthquake", 7, 1).getInt("count"))
        val strong = center.history("earthquake", 30, 5)
        assertEquals(1, strong.getInt("count"))
        assertEquals("5弱", (strong.get("reports") as JSONArray).getJSONObject(0).getString("max_intensity"))
        assertThrows(CommandFailure::class.java) { center.history("earthquake", 0, 1) }
        assertThrows(CommandFailure::class.java) { center.history("storm", 7, 1) }
    }

    @Test fun announcesARepeatedSample() = runBlocking {
        val center = center()
        val running = launch { center.run() }
        repeat(2) {
            center.sample(Disasters.Sample.WARNING) { it.name }
            delay(100)
        }
        running.cancel()
        // The clock of the test stands still, so the second one is the same report.
        assertEquals(listOf("wake", "chime", "call"), log)
    }

    @Test fun marksSamples() {
        val samples = DisasterSamples(tokyo, areas, coasts) { it.name }
        val weak = samples.quake(now, strong = false)
        val strong = samples.quake(now, strong = true)
        assertEquals(Shaking.THREE to Shaking.FIVE_LOW, weak.home to strong.home)
        assertEquals("130010", samples.warnings(now, danger = false).area)
        for (event in listOf(weak, strong, samples.warnings(now, danger = true), samples.early(now), samples.tsunami(now, warning = true))) {
            assertTrue(event.sample)
            assertEquals(DisasterFacts.SAMPLE, DisasterFacts.of(event, tokyo, japanese = true).getString("sample"))
        }
        assertFalse(DisasterFacts.of(warnings(rain), tokyo, japanese = true).has("sample"))
    }

    @Test fun explainsAReportAtTheStartOfACall() = runBlocking {
        val briefing = DisasterBriefing(Picture(DisasterView.Warnings(tokyo, warnings(rain))), "facts")
        val opening = opening(briefing)
        val running = launch { opening.run() }
        delay(150)
        assertEquals(emptyList<String>(), log)
        state.update { it.copy(callPhase = CallPhase.LISTENING) }
        withTimeout(5_000) { running.join() }
        assertEquals(listOf("closed", "ask facts", "heard", "play r", "open", "ready"), log)
        // Connected a second time.
        opening.run()
        assertEquals("One ready sound", 6, log.size)
        assertTrue(briefing.heard)
    }

    @Test fun playsAnExplanationThatIsReadyWithoutAPause() = runBlocking {
        val briefing = DisasterBriefing(Picture(DisasterView.Warnings(tokyo, warnings(rain))), "facts")
        briefing.asked = true
        briefing.early = CompletableDeferred(CallBriefing.Voice(ReplyLine("early", "説明", done = true), MuseSpeech.Clip(ByteArray(1), null)))
        state.update { it.copy(callPhase = CallPhase.LISTENING) }
        withTimeout(1_000) { opening(briefing).run() }
        assertEquals(listOf("closed", "heard", "play early", "open", "ready"), log)
    }

    @Test fun letsTheUserTalkWithoutAnExplanation() = runBlocking {
        val briefing = DisasterBriefing(Picture(DisasterView.Warnings(tokyo, warnings(rain))), "facts")
        // Muse was asked, but did not answer. The message must not appear twice in the chat.
        briefing.asked = true
        briefing.early = CompletableDeferred(value = null)
        state.update { it.copy(callPhase = CallPhase.LISTENING) }
        withTimeout(5_000) { opening(briefing).run() }
        assertEquals(listOf("closed", "open", "ready"), log)
        assertFalse(briefing.heard)
    }

    @Test fun letsTheUserTalkIfTheExplanationTakesTooLong() = runBlocking {
        val briefing = DisasterBriefing(Picture(DisasterView.Warnings(tokyo, warnings(rain))), "facts")
        briefing.early = CompletableDeferred()
        state.update { it.copy(callPhase = CallPhase.LISTENING) }
        withTimeout(5_000) { opening(briefing, limitMs = 200).run() }
        assertEquals(listOf("closed", "open", "ready"), log)
        assertFalse(briefing.heard)
    }

    private fun opening(briefing: DisasterBriefing, limitMs: Long = 5_000) = BriefingOpening(
        briefing, state, CallSilence(CallSilenceTimer {}),
        ask = { log += "ask $it"; ReplyLine("r", "説明", done = true) },
        load = { MuseSpeech.Clip(ByteArray(1), null) },
        play = { line, _ -> log += "play ${line.id}" },
        heard = { log += "heard" },
        first = MuseFirst(
            "disaster.briefing", limitMs,
            preparing = { on ->
                log += if (on) "closed" else "open"
                state.update { it.copy(callPhase = if (on) CallPhase.THINKING else CallPhase.LISTENING) }
            },
            ready = { log += "ready" },
        ),
    )
}
