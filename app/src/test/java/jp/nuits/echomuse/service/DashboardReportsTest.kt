package jp.nuits.echomuse.service

import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.File
import java.time.Instant
import java.time.LocalDate
import javax.xml.parsers.DocumentBuilderFactory

/** The files named "live" are reports of 2026-12-28 for few places, and those named "sample" are samples of the agency. */
class DashboardReportsTest {
    private val areas = File("src/main/assets/${MapAreas.ASSET}").useLines { MapAreas(it) }
    private val chiyoda = Region("1000001", "東京都", "千代田区", "Tokyo", "Chiyoda", 35.694, 139.762)
    private val now = Instant.parse("2026-12-28T12:00:00Z")
    private val today = LocalDate.of(2026, 12, 28)

    private fun lines(asset: String) = File("src/main/assets/$asset").readLines().asSequence()
    private fun file(name: String) = javaClass.getResource("/jma/$name")!!.readText()
    private fun report(name: String) = ReportNode.ofXml(file("$name.xml"))
    private fun place(region: Region) = ReportPlace.of(region, areas.at(region.latitude, region.longitude).code, lines(JmaReports.CITIES), lines(ReportPlace.FORECASTS))
    private val here = place(chiyoda)

    /** As AXIS writes it: attributes and text get names that end with "_", and what can repeat is a list. */
    private fun json(element: Element): Any {
        val children = (0 until element.childNodes.length).map(element.childNodes::item).filter { it.nodeType == Node.ELEMENT_NODE }.map { it as Element }
        val attributes = (0 until element.attributes.length).map(element.attributes::item).filter { !it.nodeName.startsWith("xmlns") }
        if (children.isEmpty() && attributes.isEmpty()) return element.textContent
        return JSONObject().apply {
            attributes.forEach { put(it.nodeName + if (it.nodeName == "type") "_" else "", it.nodeValue) }
            if (children.isEmpty()) put("valueOf_", element.textContent)
            children.groupBy { it.localName }.forEach { (name, same) -> put(name, if (same.size == 1 && name in listOf("Control", "Head", "Body")) json(same[0]) else JSONArray(same.map(::json))) }
        }
    }

    private fun axis(name: String, id: String, channel: String = "jmx-meteorology", edit: (String) -> String = { it }): String {
        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        val message = json(factory.newDocumentBuilder().parse(edit(file("$name.xml")).byteInputStream()).documentElement) as JSONObject
        return """{"channel": "$channel", "message": ${message.toString().dropLast(1)}, "uuid_": "20261228080818_0_$id"}}"""
    }

    private inner class Feed(region: Region = chiyoda) {
        val events = mutableListOf<DisasterEvent>()
        val pages = mutableMapOf(
            DisasterFeed.WARNINGS_FEED to "", DisasterFeed.QUAKES_FEED to "", DisasterFeed.FORECAST_FEED to "", DisasterFeed.LONG_FORECAST_FEED to "",
            DisasterFeed.VOLCANOES to "[]",
        )
        val feed = DisasterFeed(
            { areas }, { lines(JmaReports.CITIES) }, { lines(DisasterFeed.OFFICES) }, { areas }, { areas }, { lines(ReportPlace.FORECASTS) }, { lines(DisasterFeed.VOLCANO_LIST) },
            { region }, events::add, {}, {}, object : DisasterFeed.Mark { override var value = "" },
            { url: HttpUrl -> WebText.Reply(if (url.toString() in pages) 200 else 404, pages[url.toString()].orEmpty()) },
            { url, line -> pages.getValue(url.toString()).lineSequence().forEach(line) },
            { now },
        )

        fun publish(feed: String, id: String, name: String) {
            val address = "https://www.data.jma.go.jp/developer/xml/data/$id.xml"
            pages[feed] = pages[feed] + "<id>$address</id>\n"
            pages[address] = file("$name.xml")
        }
    }

    @Test
    fun findsThePlaceInTheReports() {
        assertEquals(listOf("130010", "1310100", "44132"), listOf(here.area, here.city, here.station))
        fun city(prefecture: String, city: String, latitude: Double, longitude: Double) =
            place(Region("", prefecture, city, "", "", latitude, longitude)).let { found -> lines(JmaReports.CITIES).first { it.startsWith(found.city) }.split('\t')[2] }
        assertEquals("横浜市北部", city("神奈川県", "横浜市西区", 35.45, 139.62))
        assertEquals("東海村", city("茨城県", "那珂郡東海村", 36.473, 140.568))
        assertEquals("静岡市南部", city("静岡県", "静岡市葵区", 34.975, 138.383))
        assertEquals(setOf("1410011", "1410012"), place(Region("", "神奈川県", "横浜市西区", "", "", 35.45, 139.62)).parts)
        assertEquals(setOf("0410001"), place(Region("", "宮城県", "仙台市青葉区", "", "", 38.268, 140.869)).parts)
        // Every area has a forecast.
        for (area in areas.all) assertTrue(area.code, lines(ReportPlace.FORECASTS).any { it.startsWith(area.code) } || area.code == "hoppo")
    }

    @Test
    fun readsTheForecast() {
        val parts = listOf("live_VPFD51", "live_VPFW50", "live_VPFD61", "live_VPFW60", "live_VPCK70").map { DashboardReports.forecast(report(it), here)!! }
        val week = DashboardReports.join(here.area, parts, today)!!
        assertTrue(week.days.size >= 7)
        assertEquals(week.days.indices.map { today.plusDays(it.toLong()) }, week.days.map { it.date })
        assertEquals("晴れ時々くもり", week.days[2].weather)
        assertEquals(10, week.days[2].rain)
        assertTrue(week.days.drop(1).all { it.high != null && it.low != null && it.high!! > it.low!! })
        assertEquals(Sky.RAIN, week.days[3].sky.let { if (it == Sky.CLOUDY) Sky.RAIN else it })
        assertTrue(week.trend!!.from > today && week.trend!!.to == week.trend!!.from.plusDays(4))
        assertEquals(week, WeekForecast.fromJson(JSONObject(week.toJson().toString())))
        assertEquals(today.plusDays(1), week.from(today.plusDays(1)).days.first().date)
        assertNull(DashboardReports.forecast(report("live_VPWP50"), here))
        // The report has only one station for eastern Hokkaido.
        val obihiro = ReportPlace("014030", "0120700", "20432", listOf("014030" to "20432", "014000" to "19432"))
        assertTrue(DashboardReports.forecast(ReportNode.ofXml(file("live_VPCK70.xml").replace("44132", "19432")), obihiro)!!.trend != null)
    }

    @Test
    fun readsThePossibleWarnings() {
        // Nothing was expected that day, so one is put in.
        val xml = file("live_VPFD61.xml").replaceFirst(Regex("""(refID="3" type="雪の警報級の可能性") condition="値なし"/>"""), "$1>高</jmx_eb:PossibilityRankOfWarning>")
        val risks = DashboardReports.forecast(ReportNode.ofXml(xml), here)!!.risks
        assertEquals(listOf(WeekForecast.Risk(LocalDate.of(2026, 12, 29), "大雪", true)), risks)
    }

    /** The report has nothing for the whole day, so some levels are put in. */
    private fun rainy(xml: String): String {
        fun set(xml: String, danger: String, step: Int, name: String) =
            xml.replaceFirst(Regex("""(<Significancy refID="$step" type="${danger}危険度">\s*<Name>)[^<]*"""), "$1$name")
        return set(set(set(xml, "大雨浸水", 2, "警戒レベル３"), "大雨浸水", 3, "警戒レベル２"), "雷", 3, "注意報級")
    }

    @Test
    fun readsTheComingHours() {
        val outlook = DashboardReports.outlook(ReportNode.ofXml(rainy(file("live_VPWP50.xml"))), here)!!
        assertEquals("1310100", outlook.city)
        assertEquals(8, outlook.times.size)
        assertEquals(Outlook.Row("大雨", true, listOf(0, 3, 2, 0, 0, 0, 0, 0)), outlook.rows.first { it.danger == "大雨" })
        assertEquals(listOf(0, 0, 2, 0, 0, 0, 0, 0), outlook.rows.first { it.danger == "雷" }.levels)
        assertFalse(outlook.rows.first { it.danger == "雷" }.numbered)
        assertEquals(outlook.times[1] to outlook.times[3], outlook.span(2))
        assertNull(outlook.span(4))
        // The second step has begun.
        assertEquals(listOf(3, 2), outlook.from(outlook.times[1].plusSeconds(60)).rows.first { it.danger == "大雨" }.levels.take(2))
        assertEquals(outlook, Outlook.fromJson(JSONObject(outlook.toJson().toString())))
        assertNull(DashboardReports.outlook(report("live_VPWP50"), place(Region("", "宮城県", "仙台市", "", "", 38.268, 140.869))))
    }

    @Test
    fun readsReportsInWords() {
        val toyama = place(Region("", "富山県", "高岡市", "", "", 36.75, 137.02))
        val tornado = DashboardReports.bulletin(report("live_VPHW51"), toyama)!!
        assertEquals("竜巻注意情報", tornado.name)
        assertEquals(Instant.parse("2026-12-28T10:30:00Z"), tornado.until)
        assertTrue(tornado.text.startsWith("富山県西部は"))
        // The report also names the area that has nothing.
        assertNull(DashboardReports.bulletin(report("live_VPHW51"), place(Region("", "富山県", "富山市", "", "", 36.7, 137.21))))
        assertEquals(tornado, Bulletin.fromJson(JSONObject(tornado.toJson().toString())))
        val tottori = place(Region("", "鳥取県", "鳥取市", "", "", 35.5, 134.235))
        val snow = listOf(tottori, place(Region("", "鳥取県", "米子市", "", "", 35.43, 133.33))).mapNotNull { DashboardReports.bulletin(report("live_VPBS50"), it) }
        assertEquals("短時間大雪", snow.first().name)
        assertNull(DashboardReports.bulletin(report("live_VPBS50"), here))
        val withdrawn = file("live_VPHW51.xml").replace("<InfoType>発表", "<InfoType>取消")
        assertEquals(tornado.reported, DashboardReports.bulletin(ReportNode.ofXml(withdrawn), toyama)!!.until)
    }

    @Test
    fun readsVolcanoes() {
        val asama = DashboardReports.volcanoes(report("sample_VFVO50"))!!.single()
        assertEquals(listOf("306", 3, true, "入山規制"), listOf(asama.code, asama.level, asama.numbered, asama.label))
        assertEquals(4, asama.towns.size)
        val inForce = DashboardReports.volcanoesInForce(file("live_volcanoes.json"))
        val iwoto = inForce.first { it.code == "329" }
        assertEquals(listOf(2, false, "火口周辺危険"), listOf(iwoto.level, iwoto.numbered, iwoto.label))
        assertEquals(listOf("1342100"), iwoto.towns)
        assertEquals("火口周辺規制", inForce.first { it.code == "508" }.label)
        val eruption = DashboardReports.eruption(report("sample_VFVO56"))!!
        assertEquals(listOf("312", "噴火", true), listOf(eruption.volcano, eruption.kind, eruption.urgent))
        assertEquals(Instant.parse("2014-09-27T02:53:00Z"), eruption.at)
        assertFalse(DashboardReports.eruption(report("sample_VFVO52"))!!.urgent)
        val miyazaki = place(Region("", "宮崎県", "都城市", "", "", 31.72, 131.06))
        assertEquals("火山灰、小さな噴石の落下", DashboardReports.ash(report("sample_VFVO53"), miyazaki)!!.falls)
        assertEquals("", DashboardReports.ash(report("sample_VFVO53"), here)!!.falls)
    }

    @Test
    fun readsMessagesOfAxis() = runBlocking {
        val test = Feed()
        assertTrue(test.feed.message(axis("live_VPWP50", "VPWP50_130000", edit = ::rainy)).used)
        assertEquals(DashboardReports.outlook(ReportNode.ofXml(rainy(file("live_VPWP50.xml"))), here), test.events.single())
        test.events.clear()
        // The trend for two weeks alone has no days to show.
        assertTrue(test.feed.message(axis("live_VPCK70", "VPCK70_010000")).used)
        assertTrue(test.events.isEmpty())
        test.feed.message(axis("live_VPFW50", "VPFW50_130000"))
        test.feed.message(axis("live_VPFD51", "VPFD51_130000"))
        val week = test.events.last() as WeekForecast
        assertEquals(today, week.days.first().date)
        assertEquals("晴れ", (test.events.first() as WeekForecast).days.first().weather)
        assertTrue(week.trend != null)
        // Of another prefecture.
        assertFalse(test.feed.message(axis("live_VPFW50", "VPFW50_140000")).used)
    }

    @Test
    fun readsNews() = runBlocking {
        val test = Feed()
        fun news(text: String) = """{"channel": "breaking-news", "message": {"Title": "見本", "Text": $text, "ReportDateTime": "2026-12-28T20:00:00+09:00"}}"""
        assertTrue(test.feed.message(news("""["見出し", " 本文 ", ""]""")).used)
        val flash = test.events.single() as NewsFlash
        assertEquals(NewsFlash("見本", Instant.parse("2026-12-28T11:00:00Z"), listOf("見出し", "本文")), flash)
        assertEquals(flash, NewsFlash.fromJson(JSONObject(flash.toJson().toString())))
        assertFalse(test.feed.message(news("[]")).used)
        assertFalse(test.feed.message("""{"channel": "breaking-news", "message": "text"}""").used)
    }

    @Test
    fun fillsTheDashboardFromTheFeeds() = runBlocking {
        val karuizawa = Region("", "長野県", "北佐久郡軽井沢町", "", "", 36.348, 138.597)
        val test = Feed(karuizawa)
        test.pages[DisasterFeed.VOLCANOES] = file("live_volcanoes.json")
        test.publish(DisasterFeed.QUAKES_FEED, "20261228054947_0_VFVO52_010000", "sample_VFVO52")
        // Before the first refill it is not known what else is in force.
        test.feed.message(axis("sample_VFVO50", "VFVO50_010000", "jmx-volcanology"))
        assertTrue(test.events.none { it is Volcanoes })
        test.feed.refill()
        val filled = test.events.filterIsInstance<Volcanoes>()
        assertTrue(filled.first().all.size > 100)
        assertEquals("浅間山" to true, filled.last().eruptions.single().let { it.name to it.near })
        test.feed.message(axis("sample_VFVO50", "VFVO50_010000", "jmx-volcanology") { it.replace("2020-05-22T13:03", "2026-12-28T20:55") })
        val raised = test.events.last() as Volcanoes
        assertEquals(listOf("浅間山", 3, true), raised.main!!.let { listOf(it.name, it.level, it.near) })
        assertEquals(raised, Volcanoes.fromJson(JSONObject(raised.toJson().toString())))
        assertEquals(DisasterReaction.ANNOUNCE, DisasterRules.react(raised, filled.last(), now, night = false))
    }

    @Test
    fun readsTheForecastFromTheFeeds() = runBlocking {
        val test = Feed()
        test.publish(DisasterFeed.FORECAST_FEED, "20261228073408_0_VPFD51_130000", "live_VPFD51")
        test.publish(DisasterFeed.LONG_FORECAST_FEED, "20261228074426_0_VPFW50_130000", "live_VPFW50")
        test.publish(DisasterFeed.LONG_FORECAST_FEED, "20261228053000_0_VPCK70_010000", "live_VPCK70")
        test.publish(DisasterFeed.LONG_FORECAST_FEED, "20261228140000_0_VPWP50_130000", "live_VPWP50")
        test.feed.refill()
        assertTrue(test.events.filterIsInstance<WeekForecast>().last().let { it.days.size >= 7 && it.trend != null })
        assertEquals(1, test.events.filterIsInstance<Outlook>().size)
    }

    private val kumamoto = Region("", "熊本県", "熊本市中央区", "", "", 32.803, 130.708)
    private val aso = Region("", "熊本県", "阿蘇市", "", "", 32.952, 131.121)
    private val sendai = Region("", "宮城県", "仙台市青葉区", "", "", 38.268, 140.872)

    /** From the XML and from the JSON of AXIS. Both must give the same. */
    private fun both(name: String, id: String, region: Region = chiyoda, channel: String = "jmx-meteorology", edit: (String) -> String = { it }): DisasterEvent? = runBlocking {
        val place = place(region)
        val office = lines(DisasterFeed.OFFICES).firstOrNull { it.startsWith(place.area + "\t") }?.substringAfter('\t').orEmpty()
        val report = ReportNode.ofXml(edit(file("$name.xml")), DashboardReports.wanted(id.substringBefore('_'), place))
        val event = HazardReports.greatQuake(report, place) ?: HazardReports.typhoon(report) ?: HazardReports.stormChance(report, place)
            ?: HazardReports.river(report, region, place, office) ?: HazardReports.heat(report, region, office)
        val test = Feed(region)
        test.feed.message(axis(name, id, channel, edit))
        assertEquals(event, test.events.singleOrNull())
        event
    }

    @Test
    fun readsReportsOnGreatEarthquakes() {
        fun nankai(region: Region = chiyoda, edit: (String) -> String = { it }) = both("sample_VYSE50", "VYSE50_010000", region, "jmx-seismology", edit) as GreatQuake
        val alert = nankai()
        assertEquals(listOf(GreatQuake.Sea.NANKAI, GreatQuake.Stage.ALERT, true), listOf(alert.sea, alert.stage, alert.near))
        assertTrue(alert.text.startsWith("本日") && "\n" !in alert.text)
        assertFalse(nankai(sendai).near)
        assertEquals(alert, GreatQuake.fromJson(JSONObject(alert.toJson().toString())))
        for ((code, stage) in listOf("111" to GreatQuake.Stage.INVESTIGATING, "130" to GreatQuake.Stage.CAUTION, "190" to GreatQuake.Stage.OVER)) {
            assertEquals(stage, nankai { it.replace("<Code>120</Code>", "<Code>$code</Code>") }.stage)
        }
        assertEquals(GreatQuake.Stage.OVER, (both("sample_VYSE50_withdrawn", "VYSE50_010000", channel = "jmx-seismology") as GreatQuake).stage)
        // An explanation does not replace the alert.
        val note = both("sample_VYSE51", "VYSE51_010000", channel = "jmx-seismology") as GreatQuake
        assertTrue(note.stage == GreatQuake.Stage.NOTE && note.subject != alert.subject)
        val north = both("sample_VYSE60", "VYSE60_010000", sendai, "jmx-seismology") as GreatQuake
        assertEquals(listOf(GreatQuake.Sea.NORTH, GreatQuake.Stage.CAUTION, true), listOf(north.sea, north.stage, north.near))
        // Drills are not real.
        assertNull(both("sample_VYSE50", "VYSE50_010000", channel = "jmx-seismology") { it.replace("<Status>通常", "<Status>訓練") })
    }

    @Test
    fun readsTheShakingOfHighBuildings() {
        val report = report("sample_VXSE62")
        val shaken = HazardReports.longShaking(report) { "220" }!!
        assertEquals(3 to 3, shaken.strongest to shaken.home)
        assertNull(HazardReports.longShaking(report) { "350" }!!.home)
        assertEquals(shaken, LongShaking.fromJson(JSONObject(shaken.toJson().toString())))
        assertEquals("long:" + report.text("Head", "EventID"), shaken.subject)
    }

    @Test
    fun readsTyphoons() {
        val typhoon = both("sample_VPTW60", "VPTW60_010000") as Typhoon
        assertEquals(listOf("台風18号", "タリム", 5), listOf(typhoon.title(japanese = true), typhoon.kana, typhoon.points.size))
        val now = typhoon.now
        assertEquals(listOf("非常に強い", 45, 60), listOf(now.strength, now.wind, now.gust))
        assertTrue(now.circle == null && now.storm!! in 50..400 && now.gale!! > now.storm!!)
        assertEquals(listOf(70, 240, 940), typhoon.points[1].let { listOf(it.circle, it.storm, it.pressure) })
        assertEquals(typhoon, Typhoon.fromJson(JSONObject(typhoon.toJson().toString())))
        // It passes Kyushu after 3 days.
        val (at, km) = typhoon.nearest(kumamoto.latitude, kumamoto.longitude, now.at)
        assertTrue("$at $km", km < 400 && java.time.Duration.between(now.at, at).toHours() in 48..96)
        val over = both("sample_VPTW60_over", "VPTW60_010000") as Typhoon
        assertTrue(over.over && over.subject == typhoon.subject)
    }

    @Test
    fun readsTheChanceOfAStorm() {
        assertEquals(setOf("130011"), here.districts)
        fun chance(region: Region) = both("sample_VPTA50", "VPTA50_010000", region) { it.replace("<Code>472000</Code>", "<Code>430011</Code>") } as StormChance?
        val tokyo = chance(chiyoda)!!
        assertEquals(5, tokyo.days.size)
        assertEquals(tokyo.days.sorted(), tokyo.days)
        assertEquals(tokyo.days.last() == 0, tokyo.peak == null)
        assertEquals(tokyo, StormChance.fromJson(JSONObject(tokyo.toJson().toString())))
        // The report lacks this place after the trimming.
        assertNull(chance(sendai))
    }

    @Test
    fun readsRivers() {
        val river = both("sample_VXKO", "VXKO50_430000", kumamoto) as RiverFlood
        assertEquals(listOf("緑川水系", 4, "レベル4氾濫危険警報", true), listOf(river.river, river.level, river.name, river.near))
        assertEquals("緑川水系では、急激な水位の上昇により、氾濫のおそれあり", river.text)
        val station = river.stations.first()
        assertEquals("城南" to "熊本市", station.name to station.place)
        assertEquals(listOf(3.63 to 1, 7.15 to 4, 7.89 to 5), station.waters.take(3).map { it.height to it.level })
        assertEquals(river, RiverFlood.fromJson(JSONObject(river.toJson().toString())))
        // Another city of the prefecture, and another prefecture.
        assertFalse((both("sample_VXKO", "VXKO50_430000", aso) as RiverFlood).near)
        assertNull(both("sample_VXKO", "VXKO50_430000", chiyoda))
        val kitami = Region("", "北海道", "北見市", "", "", 43.803, 143.896)
        assertEquals(0, (both("sample_VXKO_over", "VXKO50_013000", kitami) as RiverFlood).level)
        assertEquals(0, (both("sample_VXKO", "VXKO50_430000", kumamoto) { it.replace("<InfoType>発表", "<InfoType>取消") } as RiverFlood).level)
    }

    @Test
    fun readsAlertsAboutTheHeat() {
        val saitama = Region("", "埼玉県", "さいたま市浦和区", "", "", 35.861, 139.645)
        fun alert(region: Region = saitama, edit: (String) -> String = { it }) = both("sample_VPFT50", "VPFT50_110000", region, edit = edit) as HeatAlert?
        val today = alert()!!
        assertEquals(listOf("2024-08-11", 33, false), listOf(today.date.toString(), today.index, today.special))
        assertTrue(today.text.startsWith("埼玉県では、今日(11日)は") && "熱中症予防のための行動＞" !in today.text)
        assertEquals(today, HeatAlert.fromJson(JSONObject(today.toJson().toString())))
        assertNull(alert(chiyoda))
        // The first one comes in the evening before.
        assertEquals("2024-08-12", alert { it.replace("は、今日（１１日）は", "は、明日（１２日）は") }!!.date.toString())
        assertTrue(alert { it.replace("埼玉県熱中症警戒", "埼玉県熱中症特別警戒") }!!.special)
        val obihiro = Region("", "北海道", "帯広市", "", "", 42.924, 143.196)
        val amami = Region("", "鹿児島県", "奄美市", "", "", 28.377, 129.494)
        val kagoshima = Region("", "鹿児島県", "鹿児島市", "", "", 31.597, 130.557)
        fun at(area: String, region: Region) = alert(region) { it.replace("<Title>埼玉県", "<Title>$area") } != null
        assertTrue(at("十勝地方", obihiro) && !at("宗谷地方", obihiro))
        assertTrue(at("奄美地方", amami) && !at("鹿児島県（奄美地方除く）", amami))
        assertTrue(at("鹿児島県（奄美地方除く）", kagoshima) && !at("奄美地方", kagoshima))
    }

    @Test
    fun readsRareReportsFromTheFeeds() = runBlocking {
        val test = Feed(kumamoto)
        test.publish(DisasterFeed.WARNINGS_FEED, "20261228100000_0_VXKO50_430000", "sample_VXKO_over")
        test.publish(DisasterFeed.WARNINGS_FEED, "20261228110000_0_VXKO50_430000", "sample_VXKO")
        // Another prefecture, and one that is over for long.
        test.publish(DisasterFeed.WARNINGS_FEED, "20261228110000_0_VXKO50_130000", "sample_VXKO")
        test.publish(DisasterFeed.WARNINGS_FEED, "20261220110000_0_VPTW61_010000", "sample_VPTW60")
        test.publish(DisasterFeed.FORECAST_FEED, "20261228110000_0_VPTW60_010000", "sample_VPTW60")
        test.publish(DisasterFeed.QUAKES_FEED, "20261226110000_0_VYSE50_010000", "sample_VYSE50")
        test.publish(DisasterFeed.QUAKES_FEED, "20261226120000_0_VXSE62_010000", "sample_VXSE62")
        test.feed.refill()
        assertEquals(1, test.events.count { it is RiverFlood })
        assertEquals(1, test.events.count { it is Typhoon })
        assertEquals(1, test.events.count { it is GreatQuake })
        assertEquals(1, test.events.count { it is LongShaking })
    }
}
