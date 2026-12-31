package jp.nuits.echomuse.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import jp.nuits.echomuse.R
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ja-rJP-w960dp-h480dp-land-mdpi", application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SlidePanelTest {
    private val resources = RuntimeEnvironment.getApplication().resources
    private val panel = SlidePanel(resources) { if (it.endsWith("lake.jpg")) BitmapFactory.decodeResource(resources, R.drawable.lake) else null }

    @Test fun drawsTheSamples() {
        val samples = File("src/test/resources/slides").listFiles()!!.sorted()
        assertEquals(8, samples.size)
        for (file in samples) {
            val picture = panel.draw(JSONObject(file.readText()))
            assertEquals(740 to 364, picture.width to picture.height)
            System.getenv("SLIDE_OUT")?.let { out -> File(out, file.nameWithoutExtension + ".png").outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        }
    }

    private fun problem(parts: String) = assertThrows(SlideProblem::class.java) { panel.draw(JSONObject("""{"title":"見本","parts":[$parts]}""")) }.also { println("${it.at}: ${it.message}") }
    private fun drawing(svg: String) = problem(JSONObject().put("type", "drawing").put("svg", svg).toString())

    @Test fun tellsWhatToChange() {
        assertEquals("parts[0].text", problem("""{"type":"text","text":"${"長い説明の文章です。".repeat(40)}"}""").at)
        assertEquals("parts[0].items", problem("""{"type":"list","items":["a","b","c","d","e","f","g"]}""").at)
        assertEquals("parts[0].rows[0]", problem("""{"type":"table","columns":["a","b"],"rows":[["1"]]}""").at)
        assertEquals("parts[0].type", problem("""{"type":"html"}""").at)
        assertEquals("parts[0].series[0].values", problem("""{"type":"line","labels":["a","b"],"series":[{"values":[1]}]}""").at)
    }

    @Test fun refusesWhatIsNotAShape() {
        for (inner in listOf("<script>1</script>", "<image href='https://example.com/a.png'/>", "<foreignObject/>", "<use href='#a'/>", "<style>a{}</style>", "<animate/>",
            "<rect width='9' height='9' onclick='a()'/>", "<rect width='9' height='9' style='fill:red'/>", "<rect width='9' height='9' fill='url(#a)'/>", "<rect width='9' height='9' fill='#ff0000'/>")) {
            assertTrue(drawing("<svg viewBox='0 0 100 50'>$inner</svg>").message!!.isNotEmpty())
        }
        drawing("<!DOCTYPE svg [<!ENTITY a SYSTEM 'file:///etc/hosts'>]><svg viewBox='0 0 100 50'><text>&a;</text></svg>")
        drawing("<svg viewBox='0 0 700 288'><text x='10' y='20' font-size='8'>小さい</text></svg>")
        drawing("<svg viewBox='0 0 700 288'><text x='600' y='20'>はみ出す長い文字です</text></svg>")
        drawing("<svg viewBox='0 0 10 10'>" + "<rect width='1' height='1'/>".repeat(201) + "</svg>")
        drawing("<svg viewBox='0 0 10 10'><rect")
    }

    @Test fun rejectsWrongTypesAndEmptyFieldsAtTheirPaths() {
        val cases = mapOf(
            "false" to "",
            """{"type":"text","text":42}""" to ".text",
            """{"type":"text","text":" "}""" to ".text",
            """{"type":"list","title":"","items":["a"]}""" to ".title",
            """{"type":"list","items":[null]}""" to ".items[0]",
            """{"type":"steps","items":[{"text":""}]}""" to ".items[0].text",
            """{"type":"list","items":[""]}""" to ".items[0]",
            """{"type":"numbers","items":[3]}""" to ".items[0]",
            """{"type":"numbers","items":[{"label":"a","value":[] }]}""" to ".items[0].value",
            """{"type":"table","columns":["a"],"rows":[1]}""" to ".rows[0]",
            """{"type":"bars","items":[{"name":"a","value":"2"}]}""" to ".items[0].value",
            """{"type":"bars","items":[{"name":"a","value":-1}]}""" to ".items[0].value",
            """{"type":"image","path":true}""" to ".path",
            """{"type":"drawing","svg":{}}""" to ".svg",
        )
        for ((part, path) in cases) assertEquals("parts[0]$path", problem(part).at)
        val long = "x".repeat(100)
        assertTrue(long.take(41) !in problem("""{"type":"$long"}""").message!!)
        assertEquals("parts[0].title", problem("""{"type":"text","title":"$long","text":"a"}""").at)
    }

    @Test fun scalesFlatOddAndNegativeLinesAndRefusesBadRanges() {
        fun line(values: String, from: String) =
            """{"type":"line","labels":["a","b"],"series":[{"name":"s","values":[$values]}],"from":$from}"""
        for ((values, from) in listOf("0,0" to "0", "7,7" to "7", "-3.12,null" to "-4.1", "0.003,0.007" to "0", "1000000000000,1000000000000" to "1000000000000")) {
            panel.draw(JSONObject("""{"title":"a","parts":[${line(values, from)}]}"""))
        }
        for (values in listOf("1e300,0", "null,null", "true,2", "0,\"NaN\"", "0,\"Infinity\"")) problem(line(values, "0"))
        for (from in listOf("2", "1e300", "-1e300", "null", "\"1\"")) assertEquals("parts[0].from", problem(line("1,2", from)).at)
    }

    @Test fun boundsEverySvgNumberAndTransformedText() {
        fun svg(inner: String) = "<svg viewBox='0 0 700 288'>$inner</svg>"
        for (inner in listOf(
            "<path d='M0 0 L1e100 1'/>", "<path d='M0 0 X1 1'/>", "<polyline points='0,0 -100000,2'/>",
            "<circle r='100000'/>", "<g transform='translate(100000)'><rect/></g>",
            "<rect transform='scale(500) scale(500)'/>", "<rect transform='skewX(1)'/>",
            "<rect stroke-dasharray='1 1e9'/>", "<rect/>stray", "<svg/>", "<g fill='red'><line/></g>",
            "<text x='50' y='5'>top</text>", "<text x='50' y='288'>bottom</text>",
            "<text transform='scale(.5)' x='50' y='50'>small</text>",
            "<text transform='rotate(90 695 60)' x='695' y='60'>side</text>",
            "<text x='5' y='50'>&#65;</text>", "<rect xlink:href='a'/>", "<rect class='a'/>",
            "<g>".repeat(7) + "<rect/>" + "</g>".repeat(7), "<rect/>".repeat(201),
        )) assertEquals("parts[0].svg", drawing(svg(inner)).at)
        drawing("<svg viewBox='0 0 100000 10'><rect/></svg>")
        drawing("<svg viewBox='0 0 .001 .001'><rect/></svg>")
        drawing("<?bad a?>" + svg("<rect/>"))
        drawing(svg(" ".repeat(8000) + "<rect/>"))
        val good = svg("<g transform='translate(10 50)'><text font-size='15'>&lt;&amp;&gt;&quot;&apos;</text></g><ellipse/><polyline points='0 0 1 1'/>")
        panel.draw(JSONObject().put("title", "ok").put("parts", org.json.JSONArray().put(JSONObject().put("type", "drawing").put("svg", good))))
    }
}
