# Design guide for cards

A card is a drawn picture of 740 x 364 pixels. It appears on the standby screen, opens in a call when Muse calls a command, and leads to other cards when it is touched. This guide says how the cards work now, how to add one, and where the present cards differ from the rules.

## Kinds of cards

| Kind | What it is | Examples |
| --- | --- | --- |
| Summary | The start of a group. It has one field for each page and no arrow. | 気象・災害情報まとめ, 本体の状態まとめ, iPhone まとめ |
| Page | One subject in detail. A field of the summary leads to it, and its arrow leads back. It can also take a turn on the standby screen. | 天気, 雨雲レーダー, 地震の情報, アプリのメモリ, 明るさと物音の推移 |
| Page behind a page | More about a page. | 警報・注意報の見通し, behind 警報・注意報 |
| Card of its own | Belongs to no summary, so it has no arrow. | The news flashes, a message from Muse |

The groups are `CardGroup`s: `DisasterCards` for the weather, disasters and news, `DeviceScreen` for the device, and `IphoneCards` for the iPhone. `EchoMuseService` only knows the groups. All drawn cards are `PagePicture`s, which know their touchable parts and where to return to.

## Choosing the kind

- Make it a page if it is about the same subject as a summary. Prefer this to a card of its own.
- Let a page also take a turn on the standby screen only if it is worth a look without being asked for, as the weather is.
- Make it a card of its own only if it has nothing in common with a summary, or arrives by itself and is read one at a time, as a news flash is.

## Titles

- The title of a summary ends with まとめ. In English it names the subject.
- The title of a page names its subject, without the name of the summary. For a course over time, it ends with の推移 if the subject alone could also mean the present value.
- If the content itself has a name, that name is the title, such as that of a typhoon or the sender of a news flash.
- The title is bold, 27 px, with its baseline at y = 44. It begins at x = 20 (`EDGE`) without an arrow and at x = 71 (`HEAD`) beside one.
- What the card is about, such as the place and the time, follows in 20 px and a softer color: beside the title, or below it if a map on the right leaves no room.
- The settings use a short name (`CardKind.label`), and a field of a summary may shorten the title further. Both have to use the words of the title.

## Going to other cards and back

- A field of a summary opens its page. The whole field takes the touch.
- The round arrow at the upper left of a page always leads to the summary, also if the page took its turn on the standby screen or was opened by Muse. It takes the touch in the corner of 88 x 72 pixels.
- A touch beside all parts leads back only if the user came from the summary (`PagePicture.back`). Otherwise it does nothing but hold the card.
- Buttons that change what a page shows, such as the time of the rain map or the hours of a graph, stay at the same place and open the same page again. The chosen one is white. The arrow still leads to the summary in one step.
- Buttons that go through items, such as earthquakes and news flashes, stand at the lower edge with the position, such as 1 / 10. A touch beside them does nothing, because it is easily meant for the button. Buttons with nowhere to go are dark and take the touch all the same.
- A new page behind a page leads back to the page that it was opened from, one step at a time: both the arrow and `back` name that page. It needs a visible button or field there. Do not go deeper than this.

## On the standby screen

The rules are in `StandbyDeck` and hold for every card. A new card needs nothing for them.

- The cards take turns in the order of `CardKind`, each for the time under **Change every** (10 to 60 seconds). A card without anything to show is left out.
- `always` in `CardKind` means that the card is there at all times, and puts it into the row **Always** of the settings instead of **When needed**.
- When the user returns to the screen, it first has no card for twice that time, but at least 30 seconds. A card that the user touches or opens stays for the same time, counted from the last touch.
- After an opened page comes the card after the last one that came by itself. Opening pages does not change the order.
- What arrives by itself (`CardArrival`) shows at once, also while the cards are off.
- In night mode there are no cards, except for what is important enough to arrive at night.
- In a call the same card opens in the call, with the same parts and the same way back.
- `echo_muse.standby.explain_card` gives Muse the `facts` of the card that was there when the call began, so they have to match the picture.
- What is private, such as a message, stands on a page and not on a card that takes a turn, and not in the `facts` either. See `IphoneCards`.

## Adding a page about the device

1. Write an object in [DevicePages.kt](../app/src/main/java/jp/nuits/echomuse/ui/DevicePages.kt): a `ResourcePage` for charts of the values in `ResourceHistory`, or a `DevicePage` that draws itself, such as `RoomPage`. It has the title, the icon, its field in the summary, the values for Muse and the drawing.
2. Add it to `DevicePages.ALL`.

The field, the way there and back, the buttons for the hours, the view of `echo_muse.device_status.show` and its description follow from the list. The `id` is part of the names of the views, so it has no underscore. The summary has two columns for up to five pages and three columns, without curves in the fields, for more.

## Adding a page to the weather and disasters

These pages come from reports of many forms, so there is no single list.

1. Add a `DisasterView` and draw it in `DisasterPanel`, beginning with `heading`. The compiler then points to every other place that has to know it, among them `CallCard.facts`.
2. Add its name to `VIEWS` and its data to `report` in `Disasters`, and describe it in the command.
3. Give it a field or a mark in the summary, in the parts of `DisasterPanel.draw`.
4. If it is worth a card while something is in force, add it to `hazardViews`.

## Letting a page take a turn, and adding a card of its own

1. Add a `CardKind` with a `key`, `always` and the `label`. The settings get their button from it. A new kind starts as on. The `key` is what is saved, so never change it, not even if the card gets another name or place.
2. For a page about the device, set `card`. For other cards, add the kind to `kinds` and `cards` of their group.
3. A card of its own has no arrow and no `back`. If it has several items, use the buttons that go through them.
4. A new group is a `CardGroup` in the list in `EchoMuseService.startCards`. The names of its views need a beginning of their own, and it has to stand before `DisasterCards`, which takes all other names.

## Where the present cards differ

Found on 2026-12-31. These are not changed yet, because the user decides on them.

| Card | Now | Proposal |
| --- | --- | --- |
| 警報・注意報の見通し | It opens from 警報・注意報, but the arrow and a touch lead to the summary, past the page before it. | Lead back to 警報・注意報 if it was opened from there. |
| 警報・注意報 | A touch anywhere opens the outlook, and nothing on the card shows that. On other pages, such a touch leads back. | Draw a button 見通し, and let a touch elsewhere lead back. |
| 地震の情報 | Opened from the summary, a touch beside its buttons does nothing, while on 雨雲レーダー and the graphs, which also have buttons, it leads back. | Keep it. It is the rule for buttons that go through items, above. |
| Summaries | The settings say 気象・災害まとめ and 本体まとめ, the cards 気象・災害情報まとめ and 本体の状態まとめ. | Use the short names on the cards too. |
| 地震の情報, 津波の情報, 火山の情報 | They end with の情報, while 天気, 警報・注意報 and the pages about the device do not. | Leave out の情報. |
