# Slides that Muse writes

In a call or outside one, Muse can show a card of its own making, like a slide of a presentation. It sends only the content as data, and the device draws it in the theme of the app. There is no HTML and no image generation.

## Commands

| Command | What it does |
| --- | --- |
| `echo_muse.slide.show` | Takes `slide` (object, required), draws it and shows it, in a call or on the standby screen. With `pin` (true or false, false if missing), it is pinned as well, and `replace_oldest` is as for `pin`. |
| `echo_muse.slide.guide` | Returns `{"guide": "..."}`, the text below. Takes nothing. |
| `echo_muse.slide.pin` | Pins a kept slide (`id`) or a new one (`slide`) to the standby screen for 32 hours, also outside a call. With neither, the last one made. `replace_oldest` (true or false, false if missing) makes room if 20 are pinned. |
| `echo_muse.slide.update` | Replaces the content of a kept slide (`id`, `slide`), pinned or not, also outside a call. It keeps its `id`. The answer tells with `pinned` and `pinned_until` how it is now. |
| `echo_muse.slide.extend_pin`, `.unpin` | Let a pinned slide stay for 32 hours from now, or take it off. |
| `echo_muse.slide.list` | Lists the kept slides: `pins`, and `earlier` for the others. |
| `echo_muse.slide.read` | Returns the JSON of a kept slide. |
| `echo_muse.slide.open` | Opens a kept slide again, in a call or on the standby screen, and returns its JSON. |
| `echo_muse.slide.image` | Saves the picture of a kept slide as a PNG on the VM and returns its path, so that Muse can post it in the chat. The device never sends one by itself. |

- The description of `show` is at most 300 bytes, because Muse may cut a longer one (`Command.followsSkillRules` in the SDK): "Show a slide that you write as data (list, steps, table, figures, chart, drawing) on this device, also outside a call. Use it, not a generated image, when a visual helps you explain. Read echo_muse.slide.guide once per chat first. Not for photos."
- The description of `guide` says to read it before the first slide of a chat.
- Outside a call, the slide appears on the standby screen, see [Slides outside a call](#slides-outside-a-call).
- A slide of more than 16 KiB of JSON in UTF-8 is refused before anything is drawn.

## Refusals

Muse sees only `device_error: unknown` for a `CommandFailure`. So whatever is wrong with a slide is a normal result:

```json
{"shown": false, "reason": "invalid_slide", "at": "parts[0].text", "message": "Too long: 12 lines, but 10 fit. Keep about 350 of the 400 characters."}
```

- `at` is the path of the field. `message` says in English what to change, with numbers where possible.
- Every wrong form ends like this: a missing or wrong type, NaN, an infinite or huge number, broken XML. No other exception gets out of the drawing, and no input makes it run forever or take much memory.
- What is quoted from the input is cut to 40 characters.
- The diagnostics record only `ok`, `invalid_slide`, `no_call`, `night_mode` or `too_many`, never any content.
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
- It is an `ExplainedPicture`, so it stays on the standby screen when the user ends the call, as any card does (`StandbyDeck.keep` of #62). Its only part to touch is the pin, and it has no arrow. Its `facts` are `{"type": "slide", "slide": ...}`.
- `last_slide` can be one of the last 5 slides of the present call. All slides are also kept for later, see below.
- `echo_muse.standby.explain_card` takes an optional `which`: `before_call` for the card that was there when the call started, or `last_slide`. Without it, it is the last slide if there is one in this call, and else the card from before the call. Its description says so, and that 「さっきのカード」 can mean either.
- An `image` part is loaded with the same checks as `echo_muse.display.draw_file` (`MusePictures.download` and `decode`), before the slide is drawn. A slide has at most 2. If it cannot be loaded, that is a refusal at its `path`.

## Kept and pinned slides

Each slide that was shown or pinned gets an `id` and is kept in `slides.db` with its JSON, its images, its picture and the time at which it was made (`SlideStore`). Each time that it is shown, on the standby screen, in a call or for the phone, it is drawn again from the JSON and the images, as of the time at which it was made. So the usage and its targets never change, also if it is pinned later. The picture is for the list in the settings. It is also shown if a slide cannot be drawn again, for example after an update of the app, which `dumpsys activity service` lists as `slide.store not_redrawn`. Slides of the first version of the file have no images, so those with an image always use the picture. Pinned slides take turns on the standby screen as the first kind of card (`CardKind.PINNED`), with the time at which they were made, because their content does not change. The reports on disasters have another file, because a damaged file begins anew.

A kept slide is in one of two states. At most 20 are pinned, and together there are at most 50, so at least 30 earlier ones have room.

| What happens | Pinned slide | Earlier slide | Deleted or unknown `id` |
| --- | --- | --- | --- |
| `pin` with its `id` | Stays pinned, 32 hours from now, same turn | Becomes pinned, last turn. With 20 pinned: `limit` | `not_found` |
| `pin` with `replace_oldest`, and 20 are pinned | Stays pinned as above, and no other one changes | Becomes pinned, last turn. The pinned one with the least time left becomes an earlier one | `not_found`, and no other one changes |
| `update` | New content, 32 hours from now, same turn and `id` | New content, same `id`, not pinned, the last to be deleted | `not_found` |
| `update` with a slide that cannot be drawn | Nothing changes | Nothing changes | `not_found` |
| `extend_pin` | 32 hours from now | `not_pinned` | `not_found` |
| `unpin` | Becomes an earlier one | `not_pinned` | `not_found` |
| The user touches the pin | Becomes an earlier one, and the card stays for the time of a touched card | Becomes pinned for 32 hours, last turn. With 20 pinned, nothing changes, and a short text tells why | Nothing changes, and a short text tells why |
| The 32 hours are over | Becomes an earlier one | | |
| The user deletes it in the settings | Deleted, and the next card comes | Deleted | Nothing happens |
| A new slide makes it more than 50 | Never deleted | The one that has been an earlier one for longest is deleted | |
| `read`, `open`, `image` | Works | Works | `not_found` |

- A slide that stops being pinned counts as the newest of the earlier ones. It is not the next to be deleted, although it was made long before.
- Every access is one transaction: first the pinned slides that are over become earlier ones, then it does what was asked for, and last it deletes what is too much. Only a new slide, or the user, deletes anything. So it makes no difference if the app was off when a time ended.
- The order is counted and not taken from the clock. If the clock is wrong after a start, a pin can end too early or late, but no slide is lost by that.
- `update` gives the slide the time of its new content. If it is on the screen, in a call or not, it changes there without a sound. If the user deletes it, or its pin ends, while the new one is drawn, the state at the end counts. A new slide that cannot be pinned in the end is still kept as an earlier one, and the refusal has its `id`.
- With `replace_oldest`, the slide with the least time left makes room in the same transaction, so there is never one pin less without a new one. An update or `extend_pin` gives a slide new time, so it is not the oldest any more. `unpinned` in the answer has the `id` and `title` of the one that was taken off. Without it, the pin is refused.
- If Muse sends the same new slide again within 5 minutes, there is no second one. Any other command can be repeated as well.
- What is on the screen or on its way to Muse is a copy in memory, so it stays whole if the slide is deleted meanwhile. A pinned slide that ends while it is shown stays to the end of its turn.

A new slide that is pinned appears at once with the sound of a picture, and then takes its turns (`CardArrival.pinned`). It never starts a call. If Muse wants to talk as well, it has [`echo_muse.auto_call.start`](muse-protocol-scope.md#calls-that-the-device-starts-echo_museauto_call).

- In night mode it makes no sound and only takes its turn after it. During a phone call, a report on a disaster or while the settings are open, it waits for the end, at most 30 minutes. Of several, the last one appears.
- While the cards are off, it appears once. `takes_turns` and `note` tell Muse so.
- Outside a call, a slide that the user has seen before appears without a sound in its turn.
- In a call, each slide that Muse pins appears at once with the sound of a picture, also one that was made before, and not again after the call. If it is on the screen already, only the green pin and the sound come. If it still waits for its turn, it gets the pin there and makes its usual sound. It keeps the order and the 8 seconds of the other slides, so the time of silence counts as for them. If too many wait, a new one comes after the call.
- `show` with `pin` pins a slide and shows it with its pin from the start, with one sound. If it cannot be pinned, for example because 20 are, it is shown all the same, not pinned, with `pinned` false and the reason in `pin_problem`.
- Every slide has a button with a pin where other cards have the one to go back, in a call and on the standby screen, and its title is to the right of that. If the slide is pinned, the outline of the pin is mint green, and otherwise gray. The button looks like the one for automatic calls beside the cards, with the same colors. One touch pins the slide or takes it off, without the sound of a new card. No other card opens. The button carries what the user saw, so two quick touches do the same as one.
- On the standby screen, a touch on the pin holds the card like any other touch (`StandbyDeck.hold`): 30 seconds from then, or twice the time of a card if that is longer. So one that was taken off by mistake can be pinned again. One that Muse or the settings take off leaves the screen at once.
- Every slide has the time at which it was made at the upper right. If the title and the detail would reach it, they get smaller.

### Slides outside a call

`show` without `pin`, and `open`, also work outside a call (`CardArrival.once`). `echo_muse.display.draw_file`, `draw_url` and `echo_muse.photo.open` do the same for photos. The card appears once on the standby screen with the sound of a picture, also while the cards are off, and then it is only among the earlier ones. It takes no turns and never starts a call. `show` with `pin` does what `pin` does.

- It stays as long as a card that the user opened: 30 seconds, or twice the time of a card if that is longer. A touch on its pin pins it, so that it takes its turns from then on.
- Several appear one after another in their order, slides and photos alike, each for its whole time. One that Muse pins meanwhile waits for the end of that time, too, but then comes before the others. News flashes and reports do not wait.
- During a call, a report on a disaster or while the settings are open, it waits for the end, at most 30 minutes. If the device goes into night mode while it waits, it does not appear any more.
- It is always kept. If the user deletes it before it appears, it does not.

| The answer | When it appears |
| --- | --- |
| `shown: true`, `appears: now` | At once |
| `shown: true`, `appears: after_other_cards` | After the cards that came before it |
| `shown: true`, `appears: later` | After a call, a report or the settings |
| `shown: true`, `appears: in_call` | In the call that has started while it was drawn |
| `shown: false`, `reason: night_mode` | Never. It is only kept, without a sound, and does not appear in the morning |
| `shown: false`, `reason: too_many` | Never. 10 wait already, so it is only kept |

The photos of Muse follow the same rules in a file of their own, see [Pinned photos](cards.md#pinned-photos).

In **Settings → Standby cards → Kept cards**, the user has all of them, the slides and the photos in a list each (`KeptCardsPanel`), and can pin one, take it off, set a slide back to 32 hours, choose how long a photo stays, and delete it, with the same `SlideStore`. Deleting asks first, because it cannot be undone. With 20 pinned, the buttons to pin another one are off and a line above tells why. The rows keep their places while the list is open. Muse cannot delete slides.

## Look

The look is that of [cards.md](cards.md): 740 x 364 pixels, its title, tiles and colors. The sizes of text go down from 30 to 20 px until all fits. Two lists side by side have the same size of text. The samples in `app/src/test/resources/slides` show it.

## The guide for Muse

```text
Slides for the screen of this device, 740 x 364 pixels, seen from 1 to 2 m away. You give the content, the device chooses sizes, colors and places in its theme.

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

Example: {"title":"週末の行き先","parts":[{"type":"list","title":"温泉","items":["車で 2 時間","雨でも平気"]},{"type":"list","title":"山歩き","items":["電車で 90 分","雨なら中止"]}]}
```
