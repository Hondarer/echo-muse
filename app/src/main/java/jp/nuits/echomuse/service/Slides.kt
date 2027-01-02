package jp.nuits.echomuse.service

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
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
import java.util.UUID

internal open class SlidePicture(
    resources: Resources, bitmap: Bitmap, val slide: JSONObject, val usage: JSONArray?,
    /** Muse names the slide with it. It stays the same if the slide is pinned. */
    val id: String = UUID.randomUUID().toString().take(8),
    parts: List<Pair<RectF, String>> = emptyList(),
    /** What it was drawn for and with, to draw it again in the same way. */
    val drawnAt: ZonedDateTime? = null, val images: Map<String, Bitmap> = emptyMap(),
) : PagePicture(resources, bitmap, parts) {
    override fun facts(japanese: Boolean) = JSONObject().put("type", "slide").put("slide", slide).put("usage", usage)
}

/** A slide, or null with the reason in [answer]. */
internal data class Made(val picture: SlidePicture?, val answer: JSONObject)

/** One call owns the pictures, including while an image is still loading. */
internal class Slides(
    private val resources: Resources,
    /** Gets each new slide, because Muse can still ask for it after the call. Returns it as it is shown, or null if it could not be kept, and then it has no id for Muse. */
    private val keep: (SlidePicture) -> SlidePicture? = { it },
    /** Pins a slide that was kept, and adds to the answer how that went. Returns new drawings of the slides whose pin has changed. */
    private val pin: (SlidePicture, replaceOldest: Boolean, JSONObject) -> List<SlidePicture> = { _, _, _ -> emptyList() },
    /** Puts a new drawing in the place of the same slide, if that is shown or waits. Returns whether it did. */
    private val redraw: (SlidePicture, sound: Boolean) -> Boolean = { _, _ -> false },
    private val showPanel: (Drawable) -> Boolean,
) {
    /** A new slide is pinned as well. */
    class Pin(val replaceOldest: Boolean = false)

    private val order = Mutex()
    @Volatile var recent = emptyList<SlidePicture>()
        private set
    val last get() = recent.lastOrNull()

    suspend fun show(slide: JSONObject?, active: () -> Boolean = { true }, pinned: Pin? = null, load: suspend (String) -> Drawable): JSONObject = order.withLock {
        val (picture, answer) = make(resources, slide, active, load)
        if (picture == null) return@withLock answer
        val kept = keep(picture)
        // It has its pin from the start.
        var first = kept ?: picture
        if (kept == null) {
            answer.remove("id")
            if (pinned != null) answer.put("pinned", false).put("pin_problem", JSONObject().put("reason", "storage_error"))
        } else if (pinned != null) {
            val changed = pin(picture, pinned.replaceOldest, answer)
            changed.find { it.id == picture.id }?.let { first = it }
            changed.filter { it !== first }.forEach { renew(it, sound = false) }
        }
        if (!open(first)) return@withLock if (kept == null) refused("too_many") else answer.put("shown", false).put("reason", "too_many")
            .put("message", "Too many slides wait. Do not send it again. Open it after these with ${KeptSlides.OPEN} and its id.")
        answer.put("shown", true)
    }

    /** Shows one that is there already. Returns false if too many wait. */
    suspend fun show(picture: SlidePicture): Boolean = order.withLock { open(picture) }

    /** What this call has shown has a new content. */
    suspend fun update(picture: SlidePicture) { order.withLock { renew(picture, sound = false) } }

    /** A slide was pinned. Its pin appears with a sound if it is there, and otherwise the slide does. Returns false if too many wait. */
    suspend fun pinned(picture: SlidePicture): Boolean = order.withLock { renew(picture, sound = true) || open(picture) }

    private fun renew(picture: SlidePicture, sound: Boolean): Boolean {
        recent = recent.map { if (it.id == picture.id) picture else it }
        return redraw(picture, sound)
    }

    private fun open(picture: SlidePicture) = showPanel(picture).also { if (it) recent = (recent.filter { old -> old.id != picture.id } + picture).takeLast(LIMIT) }

    companion object {
        const val LIMIT = 5
        const val SHOW = "echo_muse.slide.show"
        const val GUIDE = "echo_muse.slide.guide"
        const val TEXT = """Slides for the screen of this device, 740 x 364 pixels, seen from 1 to 2 m away. You give the content, the device chooses sizes, colors and places in its theme.

slide = {"title", "detail"?, "parts": [one or two parts, side by side], "left_percent"?: 30-70}
- title: up to 24 Japanese characters. detail: a few words beside it, such as the unit or source. The device writes the time at which you make the slide at the upper right, so do not repeat it in title or detail, and no "as of" (時点). Write a date only if the facts are of another time, such as yesterday's closing price.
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
- Use real numbers only, with their source in detail. Never make them up.
- Several slides: send them in order in one reply, at most 5. Each gets its share of the time you speak, but at least 8 seconds, so talk about each for that long.
- The device keeps your last slides, 30 or more, with the id that show returns, also after the call. echo_muse.slide.list has them all.
- Outside a call, show and open also work: the slide appears once on the standby screen with a sound, for 30 seconds or longer, several one after another, and no call starts. Do so only when the user asks for it, or for the result of a task that they asked for, and with nothing private. appears tells when: now, after_other_cards, or later, which is after a call, a warning or the settings. In night mode, shown is false with reason night_mode. The slide is then only kept, so do not send it again.
- To pin a slide (ピン止め) is to keep it among the cards of the standby screen for 32 hours. For a new slide, give show "pin":true, in a call or not. For a kept one, pass its id to echo_muse.slide.pin. In a call, the slide then appears at once. At most 20 are pinned. Use "replace_oldest":true only if the user wants the oldest one to go then. Pin only when the user asks for it, or for the result of a regular task that they asked for. Everybody in the room can see it, so pin nothing private unless asked to. A pinned slide stays as it was, with its time on it. To bring a kept slide up to date, pinned or not, use echo_muse.slide.update with its id, and never make a second one on the same subject. A pinned one then stays for another 32 hours.
- On shown=false with reason invalid_slide, correct what "at" and "message" say and send it once more. If it fails again, just say it.

Example: {"title":"週末の行き先","parts":[{"type":"list","title":"温泉","items":["車で 2 時間","雨でも平気"]},{"type":"list","title":"山歩き","items":["電車で 90 分","雨なら中止"]}]}"""

        /** Draws [slide]. [active] tells whether the slide is still wanted while its images load. */
        suspend fun make(resources: Resources, slide: JSONObject?, active: () -> Boolean = { true }, load: suspend (String) -> Drawable): Made {
            try {
                if (!active()) return Made(null, refused("no_call"))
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
                        if (!active()) return Made(null, refused("no_call"))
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
                    ?: return Made(null, refused("used_up").put("used_up", JSONArray(gone)).put("message", "Nothing is left of these, so there is nothing to show. Just say it."))
                val bitmap = SlidePanel(resources, now, images::get).draw(present)
                // Muse then speaks of the same targets that the slide shows.
                val rows = all.filterNot { it.gone }
                val usage = rows.map { it.facts() }.takeIf { it.isNotEmpty() }?.let { JSONArray(it) }
                val picture = SlidePicture(resources, bitmap, present, usage, drawnAt = now, images = images)
                return Made(picture, JSONObject().put("id", picture.id).put("usage", usage).put("hint", Usage.hint(rows))
                    .put("used_up", gone.takeIf { it.isNotEmpty() }?.let { JSONArray(it) }))
            } catch (e: CancellationException) {
                throw e
            } catch (e: SlideProblem) {
                return Made(null, refused("invalid_slide").put("at", e.at).put("message", e.message))
            } catch (_: Exception) {
                return Made(null, refused("invalid_slide").put("at", "slide").put("message", "Check the slide fields and simplify the slide."))
            }
        }

        private fun refused(reason: String) = JSONObject().put("shown", false).put("reason", reason)

        fun guide(allowed: () -> Unit) = Command(GUIDE, "Read this guide before the first slide of a chat.") {
            allowed()
            answerCommand(GUIDE) { JSONObject().put("guide", TEXT) }
        }

        suspend fun answer(
            current: () -> Slides?, slide: JSONObject?, pinned: Pin? = null,
            /** Shows it without a call. */
            outside: suspend () -> JSONObject = { refused("no_call") },
            load: suspend (String) -> Drawable,
        ): JSONObject {
            val call = current() ?: return withContext(Dispatchers.Default) { outside() }
            val answer = withContext(Dispatchers.Default) { call.show(slide, { current() === call }, pinned, load) }
            return if (current() === call) answer else refused("no_call").put("message", "The call has just ended. If the user should still see it, send it again for the standby screen.")
        }

        fun command(session: LinkSession, allowed: () -> Unit, kept: () -> KeptSlides?, current: () -> Slides?) = Command(
            SHOW,
            "Show a slide that you write as data (list, steps, table, figures, chart, drawing) on this device, also outside a call. " +
                "Use it, not a generated image, when a visual helps you explain. Read echo_muse.slide.guide once per chat first. Not for photos.",
            required = mapOf("slide" to Parameter(JsonType.OBJECT, "A slide as described by echo_muse.slide.guide.")),
            optional = mapOf("pin" to Parameter(JsonType.BOOLEAN, "true to pin it to the standby screen as well (ピン止め), see echo_muse.slide.guide. Not pinned if missing."), KeptCards.REPLACE to KeptCards.replace("slide")),
        ) { args ->
            allowed()
            val slide = args.optJSONObject("slide")
            val pinned = if (args.optBoolean("pin")) Pin(args.optBoolean(KeptCards.REPLACE)) else null
            val load: suspend (String) -> Drawable = { MusePictures.decode(MusePictures.download(session, it)) }
            val result = answer(current, slide, pinned, { kept()?.show(slide, pinned, current, load) ?: refused("no_call") }, load)
            CallDiagnostics.record(SHOW, when (result.optString("reason")) {
                "no_call", "night_mode", "too_many" -> result.getString("reason")
                "used_up" -> "ok"
                "" -> "ok"
                else -> "invalid_slide"
            })
            result
        }
    }
}
