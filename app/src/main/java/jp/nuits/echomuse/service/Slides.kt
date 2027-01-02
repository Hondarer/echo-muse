package jp.nuits.echomuse.service

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import jp.nuits.echomuse.ui.SlidePanel
import jp.nuits.echomuse.ui.SlideProblem
import jp.nuits.echomuse.ui.Usage
import jp.nuits.echomuse.ui.checkSlide
import jp.nuits.muse.protocol.Command
import jp.nuits.muse.protocol.JsonType
import jp.nuits.muse.protocol.LinkSession
import jp.nuits.muse.protocol.Parameter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.time.ZonedDateTime

internal class SlidePicture(resources: Resources, bitmap: Bitmap, private val slide: JSONObject, private val usage: JSONArray?) :
    PagePicture(resources, bitmap, emptyList()) {
    override fun facts(japanese: Boolean) = JSONObject().put("type", "slide").put("slide", slide).put("usage", usage)
}

/** One call owns the pictures, including while an image is still loading. */
internal class Slides(private val resources: Resources, private val showPanel: (Drawable) -> Boolean) {
    private val order = Mutex()
    @Volatile var recent = emptyList<SlidePicture>()
        private set
    val last get() = recent.lastOrNull()

    suspend fun show(slide: JSONObject?, active: () -> Boolean = { true }, load: suspend (String) -> Drawable): JSONObject = order.withLock {
        try {
            if (!active()) return@withLock refused("no_call")
            if (slide == null) throw SlideProblem("slide", "Give a slide object.")
            checkSlide(slide)
            val images = mutableMapOf<String, Bitmap>()
            val parts = slide.getJSONArray("parts")
            for (i in 0 until parts.length()) {
                val part = parts.getJSONObject(i)
                if (part.getString("type") != "image") continue
                val path = part.getString("path")
                val at = "parts[$i].path"
                val raw = MusePictures.rawPath(path) ?: throw SlideProblem(at, "Give a file path on this VM without ..")
                try {
                    val picture = load(raw)
                    if (!active()) return@withLock refused("no_call")
                    val (width, height) = MusePictures.fit(picture.intrinsicWidth, picture.intrinsicHeight)
                    images[path] = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
                        picture.setBounds(0, 0, width, height)
                        picture.draw(Canvas(it))
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    throw SlideProblem(at, "Check the VM path and image. Use at most 4 MiB and 50 megapixels.")
                }
            }
            val now = ZonedDateTime.now()
            val all = Usage.of(slide, now)
            val gone = all.filter { it.gone }.map { it.name }
            val present = if (gone.isEmpty()) slide else Usage.withoutGone(slide, now)
                ?: return@withLock refused("used_up").put("used_up", JSONArray(gone)).put("message", "Nothing is left of these, so there is nothing to show. Just say it.")
            val bitmap = SlidePanel(resources, now, images::get).draw(present)
            // Muse then speaks of the same targets that the slide shows.
            val rows = all.filterNot { it.gone }
            val usage = rows.map { it.facts() }.takeIf { it.isNotEmpty() }?.let { JSONArray(it) }
            val picture = SlidePicture(resources, bitmap, present, usage)
            if (!showPanel(picture)) return@withLock refused("too_many")
            recent = (recent + picture).takeLast(LIMIT)
            JSONObject().put("shown", true).put("usage", usage).put("hint", Usage.hint(rows))
                .put("used_up", gone.takeIf { it.isNotEmpty() }?.let { JSONArray(it) })
        } catch (e: CancellationException) {
            throw e
        } catch (e: SlideProblem) {
            refused("invalid_slide").put("at", e.at).put("message", e.message)
        } catch (_: Exception) {
            refused("invalid_slide").put("at", "slide").put("message", "Check the slide fields and simplify the slide.")
        }
    }

    companion object {
        const val LIMIT = 5
        const val SHOW = "echo_muse.slide.show"
        const val GUIDE = "echo_muse.slide.guide"
        const val TEXT = """Slides for the screen of this device, 740 x 364 pixels, seen from 1 to 2 m away. You give the content, the device chooses sizes, colors and places in its theme.

slide = {"title", "detail"?, "parts": [one or two parts, side by side], "left_percent"?: 30-70}
- title: up to 24 Japanese characters. detail: a few words beside it, such as the date, unit or source.
- Every part can have "title". It then stands in a box, which suits two things to compare.

Parts:
- {"type":"text","text"}
- {"type":"list","items":["..." or {"text","note"}]} up to 6, better 3 or 4. "steps" is the same with numbers.
- {"type":"numbers","items":[{"label","value","note"?,"tone"?}]} up to 3 large figures.
- {"type":"table","columns":[..5],"rows":[[..]..6],"mark"?:column from 1}
- {"type":"bars","unit"?,"items":[{"name","value"}..7],"mark"?:item from 1} to compare amounts.
- {"type":"line","labels":[..31],"series":[{"name","values"}..3],"unit"?,"from"?} for a course over time. null is a gap.
- {"type":"usage","items":[{"name","used" or "left","limit"?,"unit"?,"period":"5h"|"week"|"month"|"once","resets"?,"expires"?}..8]} for allowances, such as tokens. 8 fit in a slide, with or without a title of the part. One part takes all 8, and the device makes two columns from 5 on. Two parts side by side, such as for two services, take 4 each. Give every allowance its own item and never add some up, such as two bonuses. With more than 8, use several slides. Say the period in the name, such as "5 時間枠" or "週間・全モデル", because the device does not write it. used or left is percent, or an amount if you give limit and unit ("$"). The device shows all as used and, for 5h, week and month alike, draws a line at the target, which is even use up to now. The line needs resets, so give it whenever the service tells it: the next reset with its date, such as "2027-01-04T06:00" in local time. If the service only says "in about 29 days", work out the date. If the service tells no reset, as for an allowance that is not used yet, leave resets out and never make up a time. Some services give a time exactly one period from now instead, which moves each time you look. At 0 used, the device writes 未使用 for both and draws no line. Use once for what never starts again and only expires, such as a bonus or a one-time credit, even beside a monthly allowance: give expires instead of resets. It gets no target, and the device leaves it out when nothing is left and names it in used_up. The answer has the percentages.
- {"type":"image","path"} an image on this VM. It fills its half, so the edges can be cut off.
- {"type":"drawing","svg"} only for what no other part can show, such as how something works.

tone, and the colors in a drawing: ink, soft, accent, good, caution, bad, tile (boxes), line, background, and a, b, c for groups. Use good, caution and bad only with that meaning.

drawing: begin with <svg viewBox='0 0 700 288'> (342 wide in half a slide). Only g, rect, circle, ellipse, line, polyline, polygon, path and text, with fill, stroke, stroke-width, stroke-dasharray, opacity, transform, font-size (18 or more), font-weight, text-anchor. Color names only. Text does not wrap. No style, script, image, use or links.

How to write:
- One message for each slide. Say the details aloud and write only the key words, without full stops.
- Use real numbers only, with their source or date in detail. Never make them up.
- Several slides: send them in order in one reply, at most 5. Each gets its share of the time you speak, but at least 8 seconds, so talk about each for that long.
- On shown=false, correct what "at" and "message" say and send it once more. If it fails again, just say it.

Example: {"title":"週末の行き先","parts":[{"type":"list","title":"温泉","items":["車で 2 時間","雨でも平気"]},{"type":"list","title":"山歩き","items":["電車で 90 分","雨なら中止"]}]}"""

        private fun refused(reason: String) = JSONObject().put("shown", false).put("reason", reason)

        fun guide(allowed: () -> Unit) = Command(GUIDE, "Read this guide before the first slide of a chat.") {
            allowed()
            answerCommand(GUIDE) { JSONObject().put("guide", TEXT) }
        }

        suspend fun answer(current: () -> Slides?, slide: JSONObject?, load: suspend (String) -> Drawable): JSONObject {
            val call = current() ?: return refused("no_call")
            val answer = withContext(Dispatchers.Default) { call.show(slide, { current() === call }, load) }
            return if (current() === call) answer else refused("no_call")
        }

        fun command(session: LinkSession, allowed: () -> Unit, current: () -> Slides?) = Command(
            SHOW,
            "Show a slide that you write as data (list, steps, table, figures, chart, drawing) on this device in a call. " +
                "Use it, not a generated image, when a visual helps you explain. Read echo_muse.slide.guide once per chat first. Not for photos.",
            required = mapOf("slide" to Parameter(JsonType.OBJECT, "A slide as described by echo_muse.slide.guide.")),
        ) { args ->
            allowed()
            val result = answer(current, args.optJSONObject("slide")) { MusePictures.decode(MusePictures.download(session, it)) }
            CallDiagnostics.record(SHOW, when (result.optString("reason")) {
                "no_call" -> "no_call"
                "used_up" -> "ok"
                "" -> "ok"
                else -> "invalid_slide"
            })
            result
        }
    }
}
