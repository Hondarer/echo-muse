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
}
