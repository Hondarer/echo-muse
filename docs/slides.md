# Slides that Muse writes

In a call, Muse can show a card of its own making, like a slide of a presentation. It sends only the content as data, and the device draws it in the theme of the app. There is no HTML and no image generation.

## Commands

| Command | What it does |
| --- | --- |
| `echo_muse.slide.show` | Takes `slide` (object, required), draws it and shows it. |
| `echo_muse.slide.guide` | Returns `{"guide": "..."}`, the text below. Takes nothing. |

- The description of `show` is at most 300 bytes, because Muse may cut a longer one (`Command.followsSkillRules` in the SDK): "Show a slide that you write as data (list, steps, table, figures, chart, drawing) on this device in a call. Use it, not a generated image, when a visual helps you explain. Read echo_muse.slide.guide once per chat first. Not for photos."
- The description of `guide` says to read it before the first slide of a chat.
- Outside a call, `show` returns `shown: false` with `reason: no_call`.
- A slide of more than 16 KiB of JSON in UTF-8 is refused before anything is drawn.

## Refusals

Muse sees only `device_error: unknown` for a `CommandFailure`. So whatever is wrong with a slide is a normal result:

```json
{"shown": false, "reason": "invalid_slide", "at": "parts[0].text", "message": "Too long: 12 lines, but 10 fit. Keep about 350 of the 400 characters."}
```

- `at` is the path of the field. `message` says in English what to change, with numbers where possible.
- Every wrong form ends like this: a missing or wrong type, NaN, an infinite or huge number, broken XML. No other exception gets out of the drawing, and no input makes it run forever or take much memory.
- What is quoted from the input is cut to 40 characters.
- The diagnostics record only `ok`, `invalid_slide` or `no_call`, never any content.
- Nothing is ever cut off without a word: text that does not fit is a refusal.

## Drawings

`SlideDrawing` draws a small part of SVG itself, shape by shape. It uses no SVG library and no WebView, so there is nothing that could run a script or load a file. It works with a list of what is allowed. All else is refused by name, and never ignored.

- Elements: svg (once, outermost), g, rect, circle, ellipse, line, polyline, polygon, path, text.
- Attributes: those listed in the code. No `style`, `class`, `href`, `on...` and no namespace prefix.
- Colors: the names of the theme and `none`. No values and no `url()`.
- Refused as well: DOCTYPE, entities other than the five of XML, processing instructions, and text outside `<text>` that is not white space.
- Limits: 8,000 characters, 200 shapes, 8 levels, numbers below 100,000 in every place (also in `path`, `points`, `transform` and `viewBox`, and the scale that they result in).
- Every text stays inside the area, with all four corners after `transform`, and is at least 15 px high on the screen.

## Usage

`usage` shows how much of an allowance is used, in the same way for every service. `UsageGraph` draws it, and other cards of the app can use it with a list of `Usage`.

- Services tell it differently: as used or as left, in percent or as an amount. The device turns all into the percentage used.
- `period` is `5h`, `week`, `month` or `once`. The period starts that long before `resets`. A month is a calendar month, so it has 28 to 31 days.
- The target is the share of the period that is over, which is where even use would be now. With a reset on Monday at 6:00, it is 72% on Saturday at 7:21. Without `resets` there is no target, and `hint` in the result tells Muse for which names, and to send the slide again if it can work out the time. Some services begin a period only with the first use and tell no reset before, so `hint` also says never to make one up. Others tell a provisional one, always a whole period from now, as agy did at 10:54 (15:54) and 11:03 (16:03). So an allowance of any period with nothing used says 未使用, without a time and a target, if it has no reset or if its period would have begun less than 15 minutes ago. The result then has `unused: true`. A reset in the middle of a period is real and stays, also at 0%. With some use and no reset, that place stays empty.
- `once` is for what never starts again and only expires, such as a bonus. To expire is not to progress, so it has no target, no `hint` and no warning color. The bar is gray, as bright as the teal. With nothing left, the device leaves it out, and a part that has nothing else as well. `used_up` in the result names it. If the slide has nothing else, it is not shown: `shown: false` with `reason: used_up`. It takes `expires` instead of `resets`, and the slide says 期限 instead of リセット. The other field is refused.
- For the other periods, the bar is teal up to the target, yellow above it, and red from 100%. The white line, 2 px wide, is the target. Neither its percentage nor the period is written on the slide, so Muse puts the period in the name. The corners of the bar have a radius of 1 px. From five on, there are two columns of up to four, and the left one is read first. If a name has no room beside its amount, all amounts of the part stand below the bar, at the right. Four below each other in a box with a title are a little closer together, with a bar of 10 instead of 12 px and the same size of text. The text is 14 to 19 px, smaller than on other slides.
- A `resets` that is over, or more than one period ahead, is refused. 5 minutes are allowed for clocks that differ. A month can be 31 days ahead, because Muse may only know "in about 30 days".
- The target counts for the moment the slide is drawn, and does not move on the standby screen, because the usage does not either.
- The result and the `facts` have `usage`, a list of `name`, `used_percent` and `target_percent` (null without a reset and for `once`), so that Muse says what the slide shows.

## In a call

- A slide goes the way of the other panels (`showPanel`), so it appears when Muse speaks about it, and several slides of one reply share the time that Muse speaks. Each stays for at least 8 seconds, like a photo, also if Muse is faster or already sends the next one. The next ones wait and follow in their order, and `show` still answers at once. Only the next turn of the conversation drops the waiting ones. If Muse stops speaking before the last one has had its 8 seconds, the time after which silence ends the call starts only then. Warnings, the card for a phone call and what the user touches do not wait. At most 5 slides wait together. One more is refused with `reason: too_many`.
- It is an `ExplainedPicture`, so it stays on the standby screen when the user ends the call, as any card does (`StandbyDeck.keep` of #62). It has no parts to touch and no arrow. Its `facts` are `{"type": "slide", "slide": ...}`.
- The slides of the present call are remembered, the last 5, and are gone when the call ends. Nothing is saved.
- `echo_muse.standby.explain_card` takes an optional `which`: `before_call` for the card that was there when the call started, or `last_slide`. Without it, it is the last slide if there is one in this call, and else the card from before the call. Its description says so, and that 「さっきのカード」 can mean either.
- An `image` part is loaded with the same checks as `echo_muse.display.draw_file` (`MusePictures.download` and `decode`), before the slide is drawn. A slide has at most 2. If it cannot be loaded, that is a refusal at its `path`.

## Look

The look is that of [cards.md](cards.md): 740 x 364 pixels, its title, tiles and colors. The sizes of text go down from 30 to 20 px until all fits. Two lists side by side have the same size of text. The samples in `app/src/test/resources/slides` show it.

## The guide for Muse

```text
Slides for the screen of this device, 740 x 364 pixels, seen from 1 to 2 m away. You give the content, the device chooses sizes, colors and places in its theme.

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

Example: {"title":"週末の行き先","parts":[{"type":"list","title":"温泉","items":["車で 2 時間","雨でも平気"]},{"type":"list","title":"山歩き","items":["電車で 90 分","雨なら中止"]}]}
```
