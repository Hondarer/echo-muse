package jp.nuits.echomuse.service

import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.time.Instant

/** The files in `resources/jma` are real reports or, if named "sample", samples of the agency, without parts that the app does not read. */
class DisasterFeedTest {
    private val areas = File("src/main/assets/${MapAreas.ASSET}").useLines { MapAreas(it) }
    private val quakeAreas = File("src/main/assets/${MapAreas.QUAKE_AREAS}").useLines { MapAreas(it) }
    private val coasts = File("src/main/assets/${MapAreas.COASTS}").useLines { MapAreas(it) }
    private fun place(region: Region) = ReportPlace.of(region, areas.at(region.latitude, region.longitude).code, lines(JmaReports.CITIES), lines(ReportPlace.FORECASTS))
    private val reports = JmaReports(areas, lines(JmaReports.CITIES), { quakeAreas }, { coasts })
    private val sendai = Region("9800000", "宮城県", "仙台市", "Miyagi", "Sendai", 38.268, 140.869)
    private val chiyoda = Region("1000001", "東京都", "千代田区", "Tokyo", "Chiyoda", 35.694, 139.762)
    private val numazu = Region("4100000", "静岡県", "沼津市", "Shizuoka", "Numazu", 35.095, 138.863)
    private val nemuro = Region("0870000", "北海道", "根室市", "Hokkaido", "Nemuro", 43.33, 145.583)
    private val akita = Region("0100000", "秋田県", "秋田市", "Akita", "Akita", 39.72, 140.103)
    private val tokai = Region("3191100", "茨城県", "那珂郡東海村", "Ibaraki", "Tokai", 36.473, 140.568)

    private fun lines(asset: String) = File("src/main/assets/$asset").readLines().asSequence()
    private fun file(name: String) = javaClass.getResource("/jma/$name.xml")!!.readText()
    private fun report(name: String) = ReportNode.ofXml(file(name))

    private val storm = "20261225111543_0_VPWW57_014100"
    private val other = "20261228113640_0_VPWW61_050000"
    private val snow = "20261228071325_0_VPWW60_020000"
    private val quake = "20261227150652_0_VXSE53_010000"

    private class Saved(override var value: String = "") : DisasterFeed.Mark

    private inner class Feed(region: Region?, val pages: MutableMap<String, String> = mutableMapOf(), val saved: Saved = Saved()) {
        val events = mutableListOf<DisasterEvent>()
        val early = mutableListOf<EarlyWarning>()
        val withdrawn = mutableListOf<JmaReports.Withdrawal>()
        val warnings get() = events.filterIsInstance<RegionWarnings>()
        var place = region
        val asked = mutableListOf<String>()
        val feed = DisasterFeed({ areas }, { lines(JmaReports.CITIES) }, { lines(DisasterFeed.OFFICES) }, { quakeAreas }, { coasts }, { lines(ReportPlace.FORECASTS) }, { lines(DisasterFeed.VOLCANO_LIST) }, { place }, events::add, withdrawn::add, early::add, saved, { url: HttpUrl ->
            asked += url.toString()
            pages[url.toString()]?.let { WebText.Reply(200, it) } ?: WebText.Reply(404, "")
        }, { url, line ->
            asked += url.toString()
            (pages[url.toString()] ?: throw IOException("HTTP 404")).lineSequence().forEach(line)
        }, { Instant.parse("2026-12-28T12:00:00Z") })

        fun publish(vararg names: String) = apply {
            val address = "https://www.data.jma.go.jp/developer/xml/data/"
            val (quakes, warnings) = names.partition { "VXSE" in it || "VTSE" in it }
            pages[DisasterFeed.FORECAST_FEED] = ""
            pages[DisasterFeed.LONG_FORECAST_FEED] = ""
            pages[DisasterFeed.VOLCANOES] = "[]"
            pages[DisasterFeed.WARNINGS_FEED] = warnings.joinToString("\n") { "<entry><id>$address$it.xml</id></entry>" }
            pages[DisasterFeed.QUAKES_FEED] = quakes.joinToString("\n") { "<entry><id>$address$it.xml</id></entry>" }
            names.forEach { pages["$address$it.xml"] = file(it) }
        }
    }

    /** As AXIS writes it: some names end with "_", and what can repeat is a list. */
    private fun axis(title: String, warning: Triple<String, String, String>?, at: String, status: String = "通常", channel: String = "jmx-meteorology") = JSONObject()
        .put("channel", channel).put("message", JSONObject()
            .put("Control", JSONObject().put("Status", status).put("Title", title))
            .put("Head", JSONObject().put("InfoType", "発表").put("ReportDateTime", at))
            .put("Body", JSONObject().put("Warning", JSONArray().put(JSONObject().put("type_", "気象警報・注意報（一次細分区域等）")
                .put("Item", JSONArray().put(JSONObject()
                    .put("Kind", JSONArray().put(warning?.let { JSONObject().put("Name", it.first).put("Status", it.second) } ?: JSONObject().put("Status", "発表警報・注意報はなし")))
                    .put("Area", JSONObject().put("Code", warning?.third ?: "014010"))))))))
        .toString()

    @Test
    fun readsWarnings() {
        val warnings = reports.warnings(report(storm))!!
        assertEquals(listOf(Warning("レベル４高潮危険警報", 4)), warnings.byArea["014010"])
        assertEquals(emptyList<Warning>(), warnings.byArea["014020"])
        assertEquals(Instant.parse("2026-12-25T11:15:00Z"), warnings.reported)
        // One was lifted and three continue.
        assertEquals(
            listOf("なだれ注意報", "低温注意報", "着雪注意報"),
            reports.warnings(report(other))!!.byArea["050010"]!!.map { it.name },
        )
    }

    @Test
    fun readsEarthquake() {
        val event = reports.quake(report(quake), tokai, place(tokai))!!
        assertEquals("20261228000330", event.id)
        assertEquals("茨城県沖", event.place)
        assertEquals(36.4, event.latitude!!, 0.0)
        assertEquals(140.7, event.longitude!!, 0.0)
        assertEquals(3.8, event.magnitude!!, 0.0)
        assertEquals(50, event.depthKm)
        assertEquals(Shaking.THREE, event.strongest)
        assertEquals(Shaking.THREE, event.home)
        assertEquals("この地震による津波の心配はありません。", event.tsunami)
        assertTrue(event.places.size > 1)
        assertNull(reports.quake(report(quake), nemuro, place(nemuro))!!.home)
    }

    @Test
    fun readsEarthquakeFromJson() {
        val message = JSONObject("""{"Control": {"Status": "通常", "Title": "震源・震度に関する情報"},
            "Head": {"EventID": "1", "InfoType": "発表", "ReportDateTime": "2026-12-28T00:06:00+09:00"},
            "Body": {"Earthquake": [{"OriginTime": "2026-12-28T00:03:00+09:00", "Magnitude": [{"type_": "Mj", "valueOf_": "NaN"}],
              "Hypocenter": {"Area": {"Name": "神奈川県東部", "Coordinate": [{"valueOf_": "+35.4+139.5/"}]}}}],
             "Intensity": {"Observation": {"MaxInt": "5-", "Pref": [{"Area": [{"City": [
               {"Code": "1410100", "Name": "横浜鶴見区", "MaxInt": "5-"}, {"Code": "2210200", "MaxInt": "1"}, {"Code": "0920600", "MaxInt": "2"}, {"Code": "1320100", "Condition": "未入電"}]}]}]}}}}""")
        val yokohama = Region("", "神奈川県", "横浜市鶴見区", "", "", 35.45, 139.63)
        val event = reports.quake(ReportNode.ofJson(message.toString()), yokohama, place(yokohama))!!
        assertNull(event.magnitude)
        assertNull(event.depthKm)
        assertEquals(Shaking.FIVE_LOW, event.home)
        // A ward of Yokohama, one of Shizuoka, and Nikko, which the list divides.
        assertEquals(3, event.places.size)
    }

    @Test
    fun readsTheIntensityOfTheCity() {
        fun home(prefecture: String, city: String, latitude: Double, longitude: Double, vararg cities: String): Shaking? {
            val region = Region("", prefecture, city, "", "", latitude, longitude)
            val message = """{"Control": {"Status": "通常", "Title": "震源・震度に関する情報"},
                "Head": {"EventID": "1", "InfoType": "発表", "ReportDateTime": "2026-12-28T00:06:00+09:00"},
                "Body": {"Earthquake": [{"OriginTime": "2026-12-28T00:03:00+09:00", "Hypocenter": {"Area": {"Name": "沖", "Coordinate": [{"valueOf_": "+35.4+139.5/"}]}}}],
                 "Intensity": {"Observation": {"MaxInt": "5-", "Pref": [{"Area": [{"City": [${cities.joinToString()}]}]}]}}}}"""
            return reports.quake(ReportNode.ofJson(message), region, place(region))!!.home
        }
        val chiyoda = """{"Code": "1310100", "Name": "東京千代田区", "MaxInt": "2"}"""
        val hachioji = """{"Code": "1320100", "Name": "八王子市", "MaxInt": "4"}"""
        // Both are in 東京地方.
        assertEquals(Shaking.TWO, home("東京都", "千代田区", 35.694, 139.762, chiyoda, hachioji))
        assertNull(home("東京都", "港区", 35.658, 139.751, chiyoda, hachioji))
        val konan = """{"Code": "1411100", "Name": "横浜港南区", "MaxInt": "4"}"""
        val minami = """{"Code": "1410500", "Name": "横浜南区", "MaxInt": "3"}"""
        assertEquals(Shaking.THREE, home("神奈川県", "横浜市南区", 35.431, 139.609, konan, minami))
        assertEquals(Shaking.FOUR, home("大阪府", "堺市堺区", 34.573, 135.483, """{"Code": "2714100", "Name": "大阪堺市堺区", "MaxInt": "4"}"""))
        assertEquals(Shaking.TWO, home("北海道", "沙流郡日高町", 42.48, 142.07, """{"Code": "0160100", "Name": "日高地方日高町", "MaxInt": "2"}"""))
        assertEquals(Shaking.FIVE_LOW, home("東京都", "千代田区", 35.694, 139.762, """{"Code": "1310100", "Name": "東京千代田区", "Condition": "震度５弱以上未入電"}"""))
    }

    @Test
    fun readsTheFirstReportOnAnEarthquake() {
        val event = reports.earlyQuake(report("sample_VXSE51"), sendai)!!
        assertEquals("20110311144640", event.id)
        assertEquals(Instant.parse("2011-03-11T05:46:00Z"), event.occurred)
        assertTrue(event.early)
        assertEquals(Shaking.SIX_HIGH, event.strongest)
        // 宮城県中部
        assertEquals(Shaking.SIX_HIGH, event.home)
        assertTrue(event.places.size > 10)
        assertNull(reports.earlyQuake(report("sample_VXSE51"), nemuro)!!.home)
        assertNull(reports.quake(report("sample_VXSE51"), sendai, place(sendai)))
        val withdrawal = reports.withdrawal(ReportNode.ofXml(file("sample_VXSE51").replace("<InfoType>発表", "<InfoType>取消")))!!
        assertEquals("20110311144640" to true, withdrawal.id to withdrawal.early)
        assertNull(reports.withdrawal(report(quake)))
    }

    @Test
    fun findsTheCoastsOfAPlace() {
        fun names(region: Region) = coasts.coastsOf(region.latitude, region.longitude).map { it.name }
        assertEquals(listOf("東京湾内湾"), names(chiyoda))
        assertEquals(listOf("静岡県"), names(numazu))
        assertEquals(listOf("宮城県"), names(sendai))
        // 九十九里 has a long straight coast.
        assertEquals(listOf("千葉県九十九里・外房"), names(chiyoda.copy(latitude = 35.53, longitude = 140.44)))
        assertEquals(emptyList<String>(), names(chiyoda.copy(latitude = 36.65, longitude = 138.18)))
        assertEquals(66, coasts.all.size)
    }

    @Test
    fun readsTsunami() {
        val warnings = reports.tsunami(report("sample_VTSE41"), numazu)!!
        assertEquals(Instant.parse("2016-08-31T22:13:00Z"), warnings.reported)
        assertTrue(warnings.coasts.isNotEmpty())
        val event = reports.tsunami(report("sample_VTSE51"), numazu)!!
        assertEquals("静岡県", event.home!!.name)
        assertEquals(TsunamiLevel.MAJOR, event.home!!.level)
        assertEquals("舞阪 8.2m", event.home!!.measured)
        assertEquals("10m超", event.home!!.height)
        assertEquals(event, Tsunami.fromJson(JSONObject(event.toJson().toString())))
        // Inland nothing concerns the user.
        assertNull(reports.tsunami(report("sample_VTSE51"), sendai.copy(latitude = 36.65, longitude = 138.18))!!.home)
        val withdrawn = reports.tsunami(report("sample_VTSE41_withdrawn"), numazu)!!
        assertTrue(withdrawn.withdrawn && withdrawn.coasts.isEmpty())
        assertNull(reports.tsunami(ReportNode.ofXml(file("sample_VTSE41").replace("<Status>通常</Status>", "<Status>訓練</Status>")), numazu))
    }

    @Test
    fun readsTheFeedForATsunami() = runBlocking {
        val warnings = "20261228081300_0_VTSE41_010000"
        val details = "20261228083000_0_VTSE51_010000"
        val test = Feed(numazu).publish()
        val address = "https://www.data.jma.go.jp/developer/xml/data/"
        // Newest first, as in the feed.
        test.pages[DisasterFeed.QUAKES_FEED] = listOf(details, warnings).joinToString("\n") { "<entry><id>$address$it.xml</id></entry>" }
        test.pages["$address$warnings.xml"] = file("sample_VTSE41")
        test.pages["$address$details.xml"] = file("sample_VTSE51")
        test.feed.refill()
        assertEquals(listOf("", "舞阪 8.2m"), test.events.filterIsInstance<Tsunami>().map { it.home!!.measured })
        test.events.clear()
        // A week later.
        test.publish().feed.refill()
        assertEquals(emptyList<CoastTsunami>(), test.events.filterIsInstance<Tsunami>().single().coasts)
    }

    @Test
    fun readsTheFirstReportOnlyWithoutAFullOne() = runBlocking {
        val early = "20261227150400_0_VXSE51_010000"
        val address = "https://www.data.jma.go.jp/developer/xml/data/"
        val test = Feed(sendai).publish(quake)
        val both = "<id>$address$quake.xml</id>\n<id>$address$early.xml</id>"
        test.pages[DisasterFeed.QUAKES_FEED] = both
        test.pages["$address$early.xml"] = file("sample_VXSE51")
        test.feed.refill()
        assertEquals(listOf(false), test.events.filterIsInstance<Quake>().map { it.early })
        test.pages[DisasterFeed.QUAKES_FEED] = both.replace("20261227150400", "20261227160400")
        test.pages["${address}20261227160400_0_VXSE51_010000.xml"] = file("sample_VXSE51")
        test.feed.refill()
        assertEquals(listOf(false, true), test.events.filterIsInstance<Quake>().map { it.early })
    }

    @Test
    fun ignoresDrills() {
        assertNull(reports.warnings(ReportNode.ofXml(file(storm).replace("<Status>通常</Status>", "<Status>訓練</Status>"))))
        assertNull(reports.quake(ReportNode.ofXml(file(quake).replace("<Status>通常</Status>", "<Status>試験</Status>")), tokai, place(tokai)))
        assertNull(reports.quake(ReportNode.ofXml(file(quake).replace("<InfoType>発表", "<InfoType>取消")), tokai, place(tokai)))
    }

    @Test
    fun combinesKindsOfDanger() = runBlocking {
        val test = Feed(nemuro).publish(storm)
        val wind = "気象警報・注意報（Ｒ０６）（暴風）"
        // Nothing is shown until it is known what else is in force.
        assertEquals(DisasterFeed.Received(wind, used = true), test.feed.message(axis(wind, Triple("暴風警報", "発表", "014010"), "2026-12-28T20:00:00+09:00")))
        assertTrue(test.events.isEmpty())
        test.feed.refill()
        assertEquals(listOf("レベル４高潮危険警報", "暴風警報"), test.warnings.single().warnings.map { it.name })
        assertEquals(4, test.warnings.single().around["014010"])
        // Lifting one leaves the other. An older report changes nothing.
        test.feed.message(axis(wind, Triple("暴風警報", "解除", "014010"), "2026-12-28T21:00:00+09:00"))
        test.feed.message(axis(wind, Triple("暴風警報", "継続", "014010"), "2026-12-28T20:30:00+09:00"))
        assertEquals(listOf("レベル４高潮危険警報"), test.warnings.last().warnings.map { it.name })
    }

    @Test
    fun showsNoWarningsOnlyWhenTheFeedWasRead() = runBlocking {
        val test = Feed(nemuro)
        assertThrows(IOException::class.java) { runBlocking { test.feed.refill() } }
        assertTrue(test.events.isEmpty())
        test.publish(snow)
        test.feed.refill()
        assertEquals(emptyList<Warning>(), test.warnings.single().warnings)
        // Aomori is far away.
        assertFalse(test.asked.any { snow in it })
    }

    @Test
    fun readsEachEarthquakeOnce() = runBlocking {
        val test = Feed(tokai).publish(quake)
        test.feed.refill()
        test.feed.refill()
        assertEquals(1, test.events.filterIsInstance<Quake>().size)
        assertEquals("20261227150652", test.saved.value)
    }

    @Test
    fun leavesOtherChannelsAlone() = runBlocking {
        val test = Feed(nemuro).publish()
        test.feed.refill()
        test.events.clear()
        for (channel in listOf("eew", "breaking-news", "quake-one")) {
            assertFalse(test.feed.message(axis("気象警報・注意報（Ｒ０６）（暴風）", Triple("暴風警報", "発表", "014010"), "2026-12-28T21:00:00+09:00", channel = channel)).used)
        }
        assertFalse(test.feed.message("""{"channel": "eew", "message": "text"}""").used)
        assertTrue(test.early.isEmpty())
        assertFalse(test.feed.message(axis("気象警報・注意報（Ｒ０６）（暴風）", Triple("暴風警報", "発表", "014010"), "2026-12-28T21:00:00+09:00", status = "訓練")).used)
        assertTrue(test.events.isEmpty())
    }

    @Test
    fun dropsLargeReportsUnread() = runBlocking {
        val test = Feed(nemuro)
        // Not even JSON, so reading them would throw.
        assertEquals(DisasterFeed.Received("VPWS50"), test.feed.message("""{ "message": {"uuid_": "20261228080818_0_VPWS50_010000", """))
        // From an office that is not the one of the user.
        assertEquals(DisasterFeed.Received("VPWP50"), test.feed.message("""{ "message": {"uuid_": "20261228080818_0_VPWP50_130000", """))
        assertEquals(DisasterFeed.Received("large"), test.feed.message("{" + "x".repeat(600_000)))
    }

    @Test
    fun oldFormatAsksForTheFeed() = runBlocking {
        val old = "気象警報・注意報（Ｈ２７）"
        val test = Feed(nemuro)
        assertEquals(DisasterFeed.Received(old, used = true, refill = true), test.feed.message(axis(old, null, "2026-12-28T21:00:00+09:00")))
        test.place = akita
        assertFalse(test.feed.message(axis(old, null, "2026-12-28T21:00:00+09:00")).used)
        test.place = nemuro
        test.feed.message(axis("気象警報・注意報（Ｒ０６）（暴風）", null, "2026-12-28T21:00:00+09:00"))
        assertFalse(test.feed.message(axis(old, null, "2026-12-28T21:00:00+09:00")).used)
    }

    @Test
    fun lowerLevelIsNotNews() {
        fun report(name: String, level: Int) = RegionWarnings("014010", Instant.EPOCH, listOf(Warning(name, level)))
        val three = report("レベル３高潮警報", 3)
        val four = report("レベル４高潮危険警報", 4)
        assertEquals(DisasterReaction.ANNOUNCE, DisasterRules.react(four, three, Instant.EPOCH, night = false))
        assertEquals(DisasterReaction.NONE, DisasterRules.react(three, four, Instant.EPOCH, night = false))
    }
}
