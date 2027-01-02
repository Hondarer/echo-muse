# Design guide for cards

A card is a rendered 740 × 364 px image. It appears on the standby screen, opens during a call when Muse invokes a command, and navigates to other cards on touch. This guide describes how cards work and how to add new ones.

## Card types

Table: Card types and examples

| Type | Description | Examples |
| --- | --- | --- |
| Portal | Entry point of a group. Contains one tile per page and has no back arrow. | 気象・災害情報ポータル, Echo の状態ポータル, iPhone ポータル |
| Page | Detailed view for a single subject. Opened from a portal tile, with a back arrow returning to the portal. Can also rotate on the standby screen. | 天気, 雨雲レーダー, 地震の情報, アプリのメモリ, 明るさと物音の推移 |
| Sub-page | Additional detail behind a page. | 警報・注意報の見通し (behind 警報・注意報) |
| Standalone card | Belongs to no portal and has no back arrow. | News flashes, messages from Muse, Muse photos |

The groups are `CardGroup`s: `KeptSlides` and `KeptPhotos` for the pinned slides and photos of Muse (see [slides.md](slides.md) and [Pinned photos](#pinned-photos)), `DisasterCards` for the weather, disasters and news, `DeviceScreen` for the device, and `IphoneCards` for the iPhone. `EchoMuseService` only knows the groups. All drawn cards are `PagePicture`s, which know their touchable parts. `CardKind` has every card that can take a turn, with its title and the card above it (`parent`).

## Choosing the kind

- Make it a page if it is about the same subject as a portal. Prefer this to a card of its own.
- Every page can take a turn on the standby screen. Let it start as on only if it is worth a look without being asked for, as the weather is, and shows nothing private. The text of a message is private.
- Make it a card of its own only if it has nothing in common with a portal, or arrives by itself and is read one at a time, as a news flash is.

## Titles

- The title of a portal ends with ポータル. In English it names the subject.
- The title of a page names its subject, without the name of the portal. For a course over time, it ends with の推移 if the subject alone could also mean the present value.
- 気象・災害情報ポータル, Echo の状態ポータル, 地震の情報, 津波の情報 and 火山の情報 are the full names. Do not shorten them.
- If the content itself has a name, that name is the title, such as that of a typhoon or the sender of a news flash.
- The title is bold, 27 px, with its baseline at y = 44. It begins at x = 20 (`EDGE`) without an arrow and at x = 71 (`HEAD`) beside one, or beside the pin of a slide of Muse.
- What the card is about, such as the place and the time, follows in 20 px and a softer color: beside the title, or below it if a map on the right leaves no room.
- The settings use the title of the card (`CardKind.title`), never a short name. If the content gives the title, they name the subject, such as 台風の情報. A field or a button may shorten the title, with its words, such as 見通し.

## Background and colors

- A card draws no background. The view that shows it puts it on the `CardGlass`: gray, with 15% of the blurred scenery behind the card. The scenery is made as dark as the gray first, so that text is as easy to read on a bright picture. While cards slide, the background stands still.
- Fields are filled with `TILE` and buttons with `BUTTON`. Both are translucent white, so that the scenery can be seen in them. Do not draw one of them on another thing that should be hidden.
- Maps are opaque and gray. Colors are for what has a meaning, such as a warning, a curve or what is chosen.
- This is only for the cards. The lower row, the settings and the early warning, which fills the screen, have their own colors.

## Going to other cards and back

- A field of a portal opens its page. The whole field takes the touch.
- The round arrow **<** at the upper left always leads one step up: from a page to its portal, and from 警報・注意報の見通し to 警報・注意報. It does so also if the page took its turn on the standby screen or was opened by Muse. It takes the touch in the corner of 88 x 72 pixels.
- Nothing else leads back. A touch beside all parts only holds the card. This is the same on every card.
- On the standby screen, what is higher lies on the left. If the user goes on to a page, it comes from the right in 0.3 s, and what is above it comes back from the left (`CardSlide`). So it is with 警報・注意報の見通し, the whole text of an item of a list, and the card for calling somebody with its pages. A touch in the meantime ends the movement.
  - `PagePicture.depth` tells which card is higher. It is 0 without an arrow and 1 with one. A card behind a page overrides it with 2.
  - A card that comes by itself fades in. What the user changes within a card is there at once, so that they can compare it: the hours of a graph, the time of the rain map, the next earthquake or news flash, and a cleared list (`PagePicture.isChangeOf`). In a call with Muse, a touch changes the cards at once. So do the cards of a call of the iPhone.
- On the card for calling somebody, a finger that moves to the right leads to where the arrow does (`Swipe`, `CardSwipe`). On all other cards, a finger that moves to the left leads to the next card, and one that moves to the right to the one before. Only the arrow leads up there, so every page needs one. The card follows the finger. The next one comes from the right, and the one before from the left. After a fifth of the width or a fast movement, it goes there, and else the card comes back.
  - Fast means 400 px in a second over the last 100 ms, and at least 24 px. If the card above is not there yet when the finger goes up, it follows as soon as it is.
  - `SwipeFeel` has these values. To try others, set the share of the width, the speed, the least way, and how much more to the right than up or down, with `adb shell settings put global echo_muse_swipe 0.2,400,24,1.5`. They count from the next touch. `adb shell settings delete global echo_muse_swipe` brings back those of the app. `adb logcat -s EchoMuseSwipe` shows each swipe.
  - It does not work on a call of the iPhone and on an open message from Muse.
  - It has to begin on the card and go clearly to the side. Up and down scrolls. It does not begin on a `HoldButton`, nor within 32 px of the left or right edge of the screen, where Android has gestures of its own.
  - If there is nowhere to go, the card gives way a little and comes back.
- On the standby screen, the cards beside a card are those in the order of the turns (`StandbyDeck.beside`). The one that the user goes to stays as long as one that they touched, and then the turns go on after it.
  - On a page that the user opened, the next card and the one before are those beside the card from which the page was opened. From a card that has no turn, such as one that arrived or stayed after a call, a finger to the left leads to the card after the last one that came in its turn, and one to the right to that last one. A card that looks the same as the present one is left out.
  - If only one card has turns, it does not lead on from that card, nor from a page that the user opened from it. From any other card, such as one that arrived or stayed after a call, it leads to that one.
  - While the cards are off, there are none.
  - On the standby screen without a card, a finger to either side brings a card (`PlainStandby`, `StandbyChange.hold`). Muse, the clock and the buttons move to their new places with the finger, as they do when a card comes by itself, but Muse does not hop. The card slides in, and is only seen around its own place. From the side where Muse stands beside the card, it comes under the clock, Muse and the button, so there it stays faint until 60 % of the way and only then grows clear. To the left it brings the card whose turn is next, from the right, and to the right the last one that came in its turn, from the left (`StandbyDeck.beside` without a card). It can begin anywhere, also on the weather, the music or a notice, which only get touches. After a fifth of the width or a fast movement, the card stays (`StandbyDeck.goBeside`), and else the old screen comes back. If the card is not there yet when the finger goes up, it follows as soon as it is, but not after 1.5 s, and not if the user has touched the screen again meanwhile. Without any card to show, the screen gives way a little and comes back, and after a quick finger it moves a little and comes back on its own. While the cards are off and in night mode, nothing happens.
- In a call with Muse, they are what Muse has shown in this call, in the order in which it appeared (`ChatPictures.beside`), and never the cards of the standby screen. As soon as the call is over, a card that stays has the cards of the standby screen beside it.
  - After the last one comes the next of the same reply, even if its turn has not come yet.
  - Where the user goes, the card stays for 8 seconds. Then the photos and slides that have not had their turn follow, but none that the user has seen. The time of silence counts after that.
  - What Muse shows meanwhile comes at once if the user has gone back to an earlier one. Otherwise, the usual 8 seconds apply.
  - A page that the user opens belongs to the card from which it was opened.
- What opens another card looks like it: a field, or a button with an arrow to the right. Never use the whole card as a button.
- Buttons that change what a page shows, such as the time of the rain map or the hours of a graph, stay at the same place and open the same page again. The chosen one is filled with `MINT` and has dark text, like what is chosen in the settings. Always use that constant and never white. Where the fill already has a meaning, such as the field of a time in the rain map, the chosen one has a frame in `MINT` instead. The arrow still leads up in one step.
- Buttons that go through items, such as earthquakes and news flashes, stand at the lower edge with the position, such as 1 / 10. Buttons with nowhere to go are dark and take the touch all the same.
- A list of the same kind of items, such as the notifications, calls and messages, scrolls up and down below its heading instead (`ScrolledPicture`), the newest first. It has no buttons to go through pages.
  - The rows end 12 px above the lower edge of the card (y = 352), also in the middle of the list. Below that is only the background, so no row touches the edge.
  - A row that is cut off at the end and a bar at the right show that there is more. If all rows fit, there is no bar.
  - A finger that moves scrolls, and only one that does not move presses a part. The heading, with the arrow and any button for the whole list, stays.
  - A row that opens looks like it, with an arrow to the right. The way back leads to the same place in the list.
- A page behind a page needs a visible button or field on the page before it, and its `CardKind` has that page as the `parent`. Do not go deeper than this, except for the whole text of an item of a list.

## On the standby screen

The rules are in `StandbyDeck` and hold for every card. A new card needs nothing for them.

- The cards take turns in the order of `CardKind`, which is also that of the settings: a portal, its pages, and then the next portal. If a portal and its pages are both on, each has its turn. Each stays for the time under **Change every** (10 to 60 seconds). A card without anything to show is left out.
- `shown` in `CardKind` tells the user when the card has something to show. Keep it in step with what `cards` of the group does.
- When the user returns to the screen, it first has no card for twice that time, but at least 30 seconds. A card that the user touches or opens stays for the same time, counted from the last touch.
- After an opened page comes the card after the last one that came by itself. Opening pages does not change the order.
- What arrives by itself (`CardArrival`), such as a news flash or a slide that Muse pins, shows at once, also while the cards are off.
- In night mode there are no cards, except for what is important enough to arrive at night and what stays after a call.
- In a call the same card opens in the call, with the same parts and the same way back.
- If the user ends the call with the button, or it ends by itself after silence or at the limit for its length, while a card is open in it, the card stays on the standby screen (`StandbyDeck.keep`), at the same place, with all that was chosen in it, its list scrolled as far and still moving, and without a change that can be seen, as long as one that the user opened, also while the cards are off. So does a photo of Muse, but not one of the camera. A card does not stay after a call that ends by talking, because the bubbles have taken its place by then, nor after one that fails.
- `echo_muse.standby.explain_card` gives Muse the `facts` of the card that was there when the call began, so they have to match the picture.
- What is private, such as the text of a message, stands on a page and not on the portal, and never in the `facts`. Muse gets it only with a command that the user asks for. See `IphoneCards` and `IphoneHistory`.

## The photos of Muse

Each picture that Muse shows is a card (`PhotoPicture`). It has no title and no arrow. At the upper left, it has the same pin as a slide, on a gray ground that lets 45% of the photo through, more than that of the caption, and is still dark enough to see the pin on a white photo. A pinned one takes its turns on the standby screen, after the slides. See [Pinned photos](#pinned-photos).

- All of the photo is there, without a shadow or a line of light of its own. The line of the card lies over it. Where its shape leaves room, the same photo fills the card behind it, enlarged and blurred with a sigma of 32 px. If less than 3% would be cut off, it fills the card instead. A picture with transparent parts lies on the background of the cards.
- The caption of Muse is at the lower right, in 14 px, on the same translucent gray ground as the source of the rain map (`SHADE`). Without a caption, there is nothing.
- Photos that Muse shows at once have neither buttons nor a position, because these were too much on a photo. `PhotoCards.buttons` brings them back, at the lower left on the same ground, for such photos only. The tests still cover them.
- The next photo comes by itself, as Muse speaks, with at least 8 seconds for each. If Muse stops speaking before that, the rest still follows, and silence ends the call only after the last one has had its 8 seconds, too. If the card stays after the call, the next one follows after 8 seconds there, too, until the last. A touch does not stop this, because nothing else leads to the next photo. With the buttons, it does.

### Pinned photos

The device keeps the photos that Muse shows in `photos.db` (`KeptPhotos`), each as a card of its own, also if several come at once. The rules are those of the slides, because both are `KeptCards` with a `SlideStore`. But each has its own file with its own 20 pins and 50 cards in all, so photos never push out slides, nor the other way round.

- The photo itself is kept, in the size of the card, because its address can stop working. The caption and the address are kept with it. One that moves keeps moving if its file has at most 1 MiB. Of a larger one, the first image is kept.
- The `id` comes from the pixels. So the same photo keeps its `id` and its pin if Muse shows it again, also from another address.
- A photo is pinned for 32 hours, for other `hours`, `until` a local time or a date, or `until` "forever" (無期限). The touch on the pin is always for 32 hours.

Table: State transitions for pinned and earlier photos

| Event | Pinned photo | Earlier photo | Deleted or unknown `id` |
| --- | --- | --- | --- |
| Muse shows it, in a call or not | Stays pinned as it is | The last to be deleted | Kept as an earlier one |
| Muse shows it with `pin`, or `photo.pin` | Pinned for the new time from now, or for the same time as before without one. Same turn | Pinned, last turn. With 20 pinned: `limit` | By its `address`, it is loaded and pinned. Otherwise `not_found` |
| The same with `replace_oldest`, and 20 are pinned | As above, and no other one changes | Pinned. The one with the least time left becomes an earlier one. One without an end never does, and if all are like that: `limit` | As above |
| `extend_pin` | For the given time from now, or the same as before | `not_pinned` | `not_found` |
| The user chooses a time in the settings | For that time from now. Same turn | Pinned for that time, last turn. With 20 pinned, the button is off | Nothing happens |
| `unpin` | Becomes an earlier one, and the screen shows the next card | `not_pinned` | `not_found` |
| The user touches the pin | Becomes an earlier one, and stays on the screen for the time of a touched card | Pinned for 32 hours. With 20 pinned, a short text tells why not | A short text tells why not |
| Its time is over | Becomes an earlier one. One without an end stays | | |
| A new photo makes it more than 50 | Never deleted | The one that has been an earlier one for longest is deleted | |
| The user deletes it in the settings | Deleted, and the next card comes | Deleted | Nothing happens |

- `draw_file` and `draw_url` take `pin`, `hours` or `until`, and `replace_oldest`, for one photo. `caption` takes the same for all photos that Muse posts in the chat at once, also before they have arrived. For only some of them, or for different times, Muse calls `echo_muse.photo.pin` with the `address` or the `id` of each.
- `echo_muse.photo.list`, `.extend_pin`, `.unpin` and `.open` are as for the slides. If a photo cannot be pinned, it is shown all the same, with the reason in `pin_problem`.
- Outside a call, `draw_file`, `draw_url` and `photo.open` show a photo once on the standby screen, as [a slide](slides.md#slides-outside-a-call). Pictures in the chat and `caption` are only for calls.
- In the settings, the user chooses 32 hours, 3 days, a week, 30 days or no end for each photo, always from now. The choice takes the place of the buttons in the row until the user presses any button, also one of another photo, and the time that the photo has is marked. A time that Muse gave stays as it is until the user chooses another one. The button to pin a photo is for 32 hours.
- All drawings of a photo show the pin as it is now, so a touch in a call also changes the one on the standby screen.
- After a touch on the pin, the next photo of the same answer waits as long as any other card does.

## Opening without a wait

- A card that the user opens is drawn from what is already in memory. Read slow sources, such as the contacts of Android, ahead on a thread of their own and again when they change.
- A page only asks for what it shows, not for all of its group.
- Nothing of this runs on the main thread, and neither does what `dumpsys` prints.

## Adding a page about the device

1. Add a `CardKind` below `DEVICE`, as described below.
2. Write an object in [DevicePages.kt](../app/src/main/java/jp/nuits/echomuse/ui/DevicePages.kt): a `ResourcePage` for charts of the values in `ResourceHistory`, or a `DevicePage` that draws itself, such as `RoomPage`. It has the `CardKind`, whose title it takes, the icon, its field in the portal, the values for Muse and the drawing.
3. Add it to `DevicePages.ALL`.

The field, the way there and back, the buttons for the hours, the view of `echo_muse.device_status.show` and its description follow from the list. The `id` is part of the names of the views, so it has no underscore. The portal has two columns for up to five pages and three columns, without curves in the fields, for more.

## Adding a page to the weather and disasters

These pages come from reports of many forms, so there is no single list.

1. Add a `DisasterView` and draw it in `DisasterPanel`, beginning with `heading`. The compiler then points to every other place that has to know it, among them `CallCard.facts`.
2. Add its name to `VIEWS` and its data to `report` in `Disasters`, and describe it in the command.
3. Give it a field or a mark in the portal, in the parts of `DisasterPanel.draw`.
4. If it is worth a card while something is in force, add it to `hazardViews`, and its `CardKind` to `HAZARDS` in `DisasterCards`.

## Adding a `CardKind`

1. Add it below its `parent` and beside its siblings, because the order counts. It has a `key`, the `title` of the card, when it is `shown`, and `startsOn`. The settings and the count there follow from it. The `key` is what is saved, so never change it, not even if the card gets another name or place.
2. A page about the device names it as its `card`. In other groups, add it to `kinds` and `cards`.
3. A card without a `parent` needs an `icon` for the settings. If it is no portal, it has no arrow. If it has several items, use the buttons that go through them or a list that scrolls.
4. A new group is a `CardGroup` in the list in `EchoMuseService.startCards`. The names of its views need a beginning of their own, and it has to stand before `DisasterCards`, which takes all other names.

## Rows in the settings

A row tells what is chosen before the user opens anything.

Table: Settings row button styles and labels

| Button action | Display format | Examples |
| --- | --- | --- |
| Opens a screen of its own (`opens`) | What is chosen there, and an arrow to the right | 15 / 19 枚 ›, 標準 ›, 東京都千代田区 › |
| Opens a list to choose from | What is chosen, and ▾ | Hey Muse ▾ |
| Starts something | What it does. The state stands to its left | 登録済み, 変更 |

If several things are chosen there, show how many: n / m, or the number for each choice, such as 読み上げる 2 / 表示する 1 / 対象外 2. Never use a word such as 開く alone.
