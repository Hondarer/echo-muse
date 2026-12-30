# Scope of the Gadget SDK used by Echo Muse

Tracking specification changes in Meta's `muse-gadget-sdk`, verifying interoperability with the official test vectors and Python implementation, and building `libmuse_opus.so` / `libmuse_wakeword.so` are all handled in the [`nuitsjp/muse-gadget-android`](https://github.com/nuitsjp/muse-gadget-android) repository.
In `settings.gradle.kts`, `echo-muse` declares a JitPack repository restricted to the `com.github.nuitsjp.muse-gadget-android` group. It pulls in `media-rtc` (which transitively includes `core`) and `wakeword` at the versions specified in `app/build.gradle.kts`.

## Scope

- Echo Muse uses the public API of `muse-gadget-android` for communication and authentication (Noise XX, Protobuf, BLE Community Pairing v5, VM selection, Device API, Link, and crash report submission), voice and video calls (24 kHz PCM, Opus, ICE-lite STUN, SRTP/SRTCP, and MediaCodec H.264 decoding), avatar sync, sound effect playback (`sound.play`), and wake-word inference.
- Extracting chat message text, general-purpose remote device control, Wi-Fi configuration, and firmware for other models are out of scope. Echo Muse exposes `echo_muse.health` (including `sdk_version`, which returns the `muse-gadget-android` tag in use), `echo_muse.display.card`, `echo_muse.display.draw_file`, `echo_muse.camera.capture`, `echo_muse.camera.record`, `echo_muse.sensors.read`, `echo_muse.sensors.history`, `echo_muse.display.react`, `sound.play`, `device.guide`, and the device control commands below. `device.health` was renamed to `echo_muse.health` because `device.*` is a prefix reserved by the SDK.
- `SavedPairing` requires the `pairing_id` field. Old-format `pairing.json` files without `pairing_id` are not loaded, so re-pairing is required after updating.

## Playing sound effects and notification sounds (`sound.play`)

The `sound.play` command is exposed through `AndroidSoundPlayer` and `LinkSession.soundPlayCommand` in `muse-gadget-android`.

- It fetches an MP3 file from the Muse VM via `/fs/raw/` and plays it (up to 512 KiB and 30 seconds).
- Only one sound can play at a time; overlapping requests during playback return `busy`. When a voice call starts, the control connection ends, the device is unpaired, or the service stops, `AndroidSoundPlayer.close()` stops playback and releases resources.

## Showing pictures during a call (`echo_muse.display.draw_file`, `echo_muse.display.draw_url`)

The command name and its `path` argument follow the ESP32 version of Meta's `muse-gadget-sdk`. The implementation is in [MusePictures.kt](../app/src/main/java/jp/nuits/echomuse/service/MusePictures.kt).

- It fetches an image file from the Muse VM via `/fs/raw/` (up to 4 MiB and 50 megapixels) and shows it during a voice or video call. Meanwhile the captions are hidden, and the avatar, the name and the state make room for the picture. Outside a call it returns `no_call`.
- A picture appears when Muse starts to speak about it, which is the next time it speaks. If it arrives while Muse is speaking, it waits for the next words after a pause, for at most 4 seconds. If Muse stays silent, it appears after 4 seconds of listening, and after 30 seconds in any case. The command returns before that, once the picture is loaded.
- The picture stays while Muse goes on talking about it. It is removed when Muse starts its reply in the next turn, when another picture arrives, or when the call ends. In voice calls the turns come from the working notices. Video calls have no such notice, so the first speech after the picture keeps it, and speech after at least 3 seconds of silence removes it. If the next picture is already loading, the shown one stays until it is replaced.
- A short sound is played whenever a picture appears, also when it takes the place of another one, and another one when Muse's next reply removes it. The end of a call has its own sound only.
- `echo_muse.display.draw_url` shows a picture from the web in the same way. The device reads it directly. If the address leads to a web page, the preview image that the page names (`og:image` and similar) is shown. The implementation is in [WebPictures.kt](../app/src/main/java/jp/nuits/echomuse/service/WebPictures.kt).
- During a call, Echo Muse also subscribes to the call's chat and shows the pictures posted there, without a command from Muse: images and link cards in `delta.presentation`, and in the text of a finished reply Markdown images, addresses of image files, and links that stand alone on a line. The SDK does not document this format. [ChatPictures.kt](../app/src/main/java/jp/nuits/echomuse/service/ChatPictures.kt) follows [Issue #186](https://github.com/meta/muse-gadget-sdk/issues/186) and events recorded by [notch-muse](https://github.com/konaito/notch-muse) and [muse-cli](https://github.com/nikships/muse-cli/blob/main/docs/PROTOCOL.md).
- `device.guide` and the command descriptions ask Muse to post web pictures as cards in the chat, to use `echo_muse.display.draw_file` for pictures it made on the VM, and to use `echo_muse.display.draw_url` only when it cannot post a card. They also ask it to link the original image rather than a page, because the preview image of a page is often cropped to landscape, and not to crop pictures on its own. If the user asks for a crop, the description of `draw_file` recommends 2:1, which fills 728x364 of the 740x364 pixels for pictures. The area is the same in voice and video calls.
- Muse often shows one picture with a command and then posts several in the chat. The pictures of the chat then take its place, in the order of the chat. A single picture of the chat follows the one of the command in the same turn, unless it is the same. Pictures of the chat that arrive within 5 seconds of each other, or while Muse works on one turn of a voice call, are shown one after another (up to 8). Each of them gets an equal share of the time Muse speaks, because nothing tells which one it speaks about, and at least 3 seconds. While the length of the reply is unknown, which is usual, each picture gets 8 seconds. Pictures left at the end of the reply follow every 4 seconds, and the last one stays. A picture with the same content is shown once, and links in the text are used only when the reply has no other picture. The implementation is in [PictureSlides.kt](../app/src/main/java/jp/nuits/echomuse/service/PictureSlides.kt).
- The order of the chat is not the order of arrival: a card arrives while the text above it is still being written, and links in the text count only when it is finished. So the pictures in the text of a message come first, in the order of the text, and then its cards. A card that arrives while a text is being written belongs to that text, unless it names another message. A card waits up to 3 seconds for the end of its text, and up to 5 seconds for pictures before it that are still loading. If such a picture comes in later, the call screen goes back to the one that Muse should have reached by then. The pictures of a notice have the same order. The implementation is in [PictureOrder.kt](../app/src/main/java/jp/nuits/echomuse/service/PictureOrder.kt).
- Web access is limited to https on port 443, 3 redirects, 4 MiB per image, 1 MiB per page and 25 seconds. No cookies are sent. Addresses on the home network and other non-public addresses are refused, also after a redirect. The web server sees the public IP address of the home.
- `dumpsys activity service` lists the results as `chat.picture`, with whether a picture arrived as `landscape`, `portrait` or `square` (also for `echo_muse.display.draw_file`, which covers `draw_url` here), and the field names and value types of cards as `chat.shape`. It never contains message text, file names or addresses.
- While the call's chat reports that Muse is working (`agent.status`, `task.status`), or a picture of the chat is loading, silence does not end the call. `needs_approval` does not count as work, because Muse then waits for the user, possibly for a request from before the call. This adds at most 2 minutes per call, and the 5-minute limit still applies. Video calls carry no notice of work, so `agent.status` also shows there that Muse is working, once it lasts 2 seconds.
- While Muse works, the call screen shows `activity_text` of `agent.status`, or its own words without one. The text arrived only in English, always with the code `working`, and the SDK offers no choice of language. It seems to be worded to fit the task ("Creating illustration"), so it is shown as it is. Only "Responding" is translated. An emoji in `activity_emoji` appears in a wide badge with the color of the bubbles of Muse on the lower right edge of the bubble with what the user said, with a soft sound. The SDK does not document these fields. `dumpsys activity service` lists only the activity code, whether the text has Japanese letters, its length, and whether there was an emoji.

## Note of the last call on the standby screen (`echo_muse.display.card`)

The note is next to the date. Muse can write it at any time, also from the chat. The rules for calls are in [CallNote.kt](../app/src/main/java/jp/nuits/echomuse/service/CallNote.kt).

- `device.guide` and the description of the command ask Muse to note, without being asked, what is worth remembering from a call, such as a reminder it set. It should do so as soon as that comes up, not at the goodbye, because the device does not wait for a command before it ends the call. Whether Muse does it is up to Muse.
- When a call ends by talking or after silence, the note stays if Muse wrote it during that call. Otherwise it is removed, as long as the user said something. A call that starts by itself and gets no answer leaves the note alone.
- When the user ends the call with the button, the note is removed, even if Muse wrote it during that call. Before the user could talk, it stays.
- When a call fails, the note stays, because Muse may not have had the time to write.
- A note that arrives after the end of a call is shown as usual.

## Emoji reactions chosen by Muse (`echo_muse.display.react`)

`activity_emoji` arrives only while Muse works, so a quick reply has none. `echo_muse.display.react` is a command of Echo Muse that lets Muse react to what the user said at any time in a call. The implementation is in [MuseReactions.kt](../app/src/main/java/jp/nuits/echomuse/service/MuseReactions.kt).

- `device.guide` and the description of the command ask Muse to use it for roughly half of what the user says, along with the reply, and never to mention it. How often it reacts is still up to Muse. The description also gives examples: 🔍 for searching, 🔦 for looking for something, 👀 for having checked something, 🐇 or 🐰 for boasting or thanks.
- The command was first called `chat.react`. Asked for a reaction in a call, Muse said twice that it had set one, but no command arrived. Asked in the chat, Muse named the cause: it had called its own `muse.react_to_user_message`, which failed each time with `reaction_target_missing`. Renaming the command was not enough, because Muse reads the description only when it looks up the commands. The guide now names that tool as well.
- Muse said that it had not read `device.guide` by itself, only the list of commands, and that only when it needed it. Rules that matter therefore belong in the descriptions of the commands. The guide repeats them. For reactions without being asked, it helped to tell Muse in the chat to remember the command.
- For the same reason, the names of all commands of the app start with `echo_muse.`, and the guide says that they take priority over other tools for anything on this device. `sound.play` comes from the SDK, and `device.guide` and `device.health` are reserved, so these three keep their names.
- Called outside a call, the command failed with `no_call`, but Muse saw only `device_error: unknown`. It therefore returns `shown: false` with a `reason` instead of an error.
- In a later test call on the device, after the user had told Muse in the chat to remember `echo_muse.display.react`, Muse used it when asked for a reaction, about 2 seconds after the words. It did not use it for the 3 other lines of that call. The app adds no emoji of its own.
- The command returns at once. If the text of the user has not arrived yet, the emoji waits for it for up to 5 seconds. An emoji that Muse chose replaces that of its work on the same words, not the other way round.
- `dumpsys activity service` lists the results as `echo_muse.display.react`, without the emoji: `ok`, `no_call` outside a call, and `bad_params` for anything but an emoji.

## Taking photos and looking through the camera (`echo_muse.camera.capture`, `echo_muse.camera.record`)

During a call, "写真撮って" makes Muse take a photo, and "見て" makes it watch a short clip. The implementation is in [MuseCamera.kt](../app/src/main/java/jp/nuits/echomuse/service/MuseCamera.kt), [ClipWriter.kt](../app/src/main/java/jp/nuits/echomuse/service/ClipWriter.kt) and [MuseFiles.kt](../app/src/main/java/jp/nuits/echomuse/service/MuseFiles.kt).

- It is off until the user turns on the camera in the settings under "Conversation", which also asks for Android's camera permission. Until then the commands return `camera_off`.
- The camera works only while the live picture is on the screen, in the place of the pictures of a call. A tap on the live picture stops it, and so does the end of the call. In both cases nothing is saved on the VM.
- Muse saw only `device_error: unknown` for a failed command, so a refusal is a result with `taken: false`, a `reason` and a `message` for the user.
- The device cannot tell whether the user asked for it. The descriptions of the commands and `device.guide` tell Muse to use the camera only on request.
- Nobody presses a shutter. Muse says that it is about to, and 0.6 seconds after it stops speaking a countdown of 5 seconds starts. If Muse says nothing, the countdown starts after 3 seconds, and after 12 seconds in any case. The countdown and the seconds left of a clip are shown in a band at the top of the live picture. A sound marks the photo, and the start and the end of a clip.
- `echo_muse.camera.capture` follows the command of the same name in Meta's `muse-gadget-sdk`. Like the version for the AI Toy (`beken/components/aitoy_camera`), it saves a JPEG with `POST /fs/upload` in `workspace/devices/camera/` and returns its `path`. The files stay there until Muse or the user deletes them.
- `echo_muse.camera.record` is a command of Echo Muse. It records 2 to 10 seconds (5 by default), 640x480 at up to 10 frames per second, as an MP4 in `path`. Nothing in the SDK tells whether Muse can watch a video file, so `frames_path` also names a JPEG with 6 moments of the clip. If the clip cannot be encoded or saved, the moments are enough.
- The clip has the sound of the microphone as AAC, 24 kHz mono. Meanwhile the call gets silence. When the clip ends for any reason, the call gets the same sound at 3 times the speed, and the result of the command waits for that. So Muse hears the user's words, but does not talk into the clip. Muse on a gadget needed an additional component to understand the sound of a video, so the description of the command tells it to rely on the words from the call. If Muse speaks anyway, the clip is silent meanwhile, because the microphone would pick up the speaker. `sound` in the result tells whether the clip has any sound. According to Meta's [Model API](https://dev.meta.ai/docs/video-understanding), Muse Spark also reads the sound of an MP4, but its version 1.3 does not fully support it yet. It is unknown which version a gadget's Muse uses.
- `brightness` is the mean brightness from 0 to 255. Below 12, `hint` tells Muse that the slider may cover the lens or that the room is dark.
- With the slider over the lens, nothing is taken, and `reason` is `cover_closed`. [CameraCover.kt](../app/src/main/java/jp/nuits/echomuse/service/CameraCover.kt) reads the slider from the window manager after this setup. The first line turns on the switch of the slider, which LineageOS turns off, and the second lets the app read it. Android then opens the camera app whenever someone opens the slider. The third line turns that app off, and [CoverOpenedActivity.kt](../app/src/main/java/jp/nuits/echomuse/ui/CoverOpenedActivity.kt) takes its place without showing anything. Install a version of Echo Muse with it first: without any app to open, Android 11 fails before it notes that the slider is open. The camera in Echo Muse does not need the camera app.

  ```powershell
  & $adb shell setprop persist.sys.camera.shutter_launch 1
  & $adb shell pm grant jp.nuits.echomuse android.permission.DUMP
  & $adb shell pm disable-user --user 0 com.android.camera2
  ```

  To undo it:

  ```powershell
  & $adb shell setprop persist.sys.camera.shutter_launch 0
  & $adb shell pm enable com.android.camera2
  ```

- Without the setup, a black live picture after the countdown in a room with a light sensor value of 15 or more counts as a closed slider.
- The photo, or the last moment of the clip, then stays on the screen like a picture that Muse shows.
- `dumpsys activity service` lists the results as `echo_muse.camera.capture` and `echo_muse.camera.record`.

Without a call, the same two commands take pictures from afar: the user asks Muse in the chat, for example on a phone.

- This has a switch of its own in the settings under "Conversation", which is off at first and counts only while the camera is turned on. Until then the commands return `remote_off`.
- The people in the room notice it: the screen lights up, also in night mode, a chime plays, and the live picture and the countdown of 5 seconds appear with the note that the request came from afar. The sounds use the media volume, so at 0 there is only the screen. The ring around the avatar is gray, and the red button of a call is hidden, because there is no call to end. A tap on the live picture stops the camera, also while a clip is being recorded, and Muse then tells the user so.
- The picture stays on the screen for 5 seconds afterwards. `do` in the result asks Muse to post it in the chat. Whether Muse can post a video there is unknown, so it may post the 6 moments instead.
- The wake word keeps working. A call that starts meanwhile ends the camera (`call_started`), and so does an earthquake early warning (`warning`). Notices start no call while the camera is in use.
- The clip has the sound of the microphone, but no sound while the microphone is turned off.

## Light and sound around the device (`echo_muse.sensors.read`, `echo_muse.sensors.history`)

The implementation is in [RoomSensors.kt](../app/src/main/java/jp/nuits/echomuse/service/RoomSensors.kt).

- `light` has the present brightness as `level` from 0 to 100, on a logarithmic scale where 10,000 from the sensor is 100. The device keeps the values of the sensor as they are and converts them for the answer and the graph. `sound` has the levels that [RoomNoise.kt](../app/src/main/java/jp/nuits/echomuse/service/RoomNoise.kt) measures for the last 30 seconds. They are not decibels, and no sound leaves the device.
- `microphone.off` tells whether the button on top turned off the microphone, which then gives only zeros. `camera` has the two settings of the camera and `cover`, which is `closed`, `open`, or `unknown` without the setup under the camera above.
- During a call and while the microphone is turned off, there are no levels, and `reason` says so. The light can always be read.
- The light sensor of the Echo Show reports only changes, also after a start of the app. If it stays silent for 2 seconds, the last value holds. The app keeps that value, so night mode by brightness also starts in a room that is already dark.
- [RoomHistory.kt](../app/src/main/java/jp/nuits/echomuse/service/RoomHistory.kt) samples both every 30 seconds and keeps one record for every 5 minutes, for 48 hours, in `room-history.csv` in the private storage of the app. It always runs, and nothing leaves the device until Muse asks.
- `echo_muse.sensors.history` returns 1 to 48 hours (24 by default) as at most 96 points, with steps from 5 to 30 minutes. A step without a record has no point.
- The device draws the same data as a graph ([RoomChart.kt](../app/src/main/java/jp/nuits/echomuse/ui/RoomChart.kt)). In a call it takes the place of a picture. Otherwise it is saved as a PNG in `workspace/devices/sensors/`, and `do` asks Muse to post it in the chat.

## What the identity of Muse contains

The SDK reads the avatar from `/api/gadget/identity`. Once per start of the app, `dumpsys activity service` gets a `chat.watch` line with the field names and value types of that answer, and with values that are colors (`#rrggbb`). It shows whether Muse sends the colors of its app. No other value is recorded. The implementation is in [MuseIdentity.kt](../app/src/main/java/jp/nuits/echomuse/service/MuseIdentity.kt).

## Disaster information (`echo_muse.disaster.show`, `echo_muse.disaster.history`, `echo_muse.weather.show`, `echo_muse.news.show`)

These commands belong to Echo Muse. The implementation is in [Disasters.kt](../app/src/main/java/jp/nuits/echomuse/service/Disasters.kt). The real reports come through AXIS, as described in [axis.md](axis.md). The samples are described in the [README](../README.md#disaster-information).

- `echo_muse.disaster.show` puts a panel (`summary`, `warnings`, `outlook`, `earthquake`, `tsunami`, `volcano`, `typhoon`, `flood` or `great_quake`) in the place of a picture and returns its facts, so that Muse can explain them. Outside a call it returns the facts with `shown: false`. Data that never arrived is `not_received`, which differs from an empty list of warnings. Typhoons, river floods and 南海トラフ地震臨時情報 come only when there is something, so without any the result says that the device has received none, and not that there is none. While AXIS is not connected, `receiver` says so. Without a region the result has `reason: no_region`, because Muse does not get the reason of a failed command.
- `echo_muse.weather.show` does the same for the forecast, with 熱中症警戒アラート, and `echo_muse.news.show` for the news flashes of the last 24 hours.
- A touch on a field of the summary opens its screen. Every other screen has an arrow at the upper left that leads to the summary, however the screen was opened. If it was opened from the summary, a touch elsewhere returns as well, except on the warnings, where it opens the coming hours. Outside a call the screen closes after a minute.
- `device.guide` and the command descriptions ask Muse to call these commands first and to search the web only if the result lacks what was asked or the user asks for the web.
- `echo_muse.disaster.history` returns up to 20 earlier earthquakes or warnings from the device.
- The screen opens by itself for a new or raised warning (also when its name changes with the level) of level 3 or more in the region, and for an earthquake that shook the region with intensity 3 or more and was reported within the last 10 minutes. It also opens for a tsunami advisory or warning for a coast near the region, and when that is raised, lowered or lifted. The same goes for 竜巻注意情報 and 気象防災速報 for the region, for a volcano near the region whose level is raised, and for a 噴火速報 there. It also opens for a river flood warning of level 3 or more that can flood the city of the region, and for 南海トラフ地震臨時情報 and 北海道・三陸沖後発地震注意情報 if the prefecture is among those called on to prepare (also after a power cut, as long as they count, which is 7 days, or 14 days for 巨大地震警戒). Advisories for the weather, weaker earthquakes, other eruptions, the forecast, typhoons, 熱中症警戒アラート, long-period ground motion and news are only stored.
- A sound comes first. The early warning has `etws_earthquake`, a tsunami warning `etws_tsunami`, and `etws_other_disaster` is for a weather warning of level 4 or more, 線状降水帯, 記録的短時間大雨, a near volcano of level 4 or more, 噴火速報, and a near river flood of level 4 or more. These use the volume of alarms. Weather warnings of level 3, tsunami advisories, river floods of level 3, 巨大地震警戒, 巨大地震注意, 後発地震注意情報 and earthquakes with 5弱 or more at home have `etws_default`, and the rest has `info`. An early warning ends any other sound. The mapping is in [DisasterEvents.kt](../app/src/main/java/jp/nuits/echomuse/service/DisasterEvents.kt) (`DisasterRules.sound`).
- The device sends the facts as a chat message, as it does for unread notices, as soon as the panel is shown, and starts a call after the chime. Muse speaks as soon as the call is connected and the explanation has arrived. Until then the screen shows that Muse is thinking, the microphone is closed, and the sound that asks the user to talk is left out. It plays only if there is no explanation. The call ends by silence like any other. If Muse cannot be reached, the panel stays for a minute without a voice.
- If the user has turned off calls that the device starts, the panel opens with its sound, and nothing is sent to Muse.
- At night the panel opens dimmed and silent, unless the warning has level 4 or more, the intensity at home is 5弱 or more, or it is 巨大地震警戒.
- During a call, no report appears by itself. It opens after the call, or during it when the user asks and Muse calls `echo_muse.disaster.show`.
- The exception is an earthquake early warning. It fills the screen with an alarm at any time, also during a call, from the intensity in the settings. The alarm sounds once for each earthquake, and again if it rises to 5弱 or more. It uses the volume of alarms, raised to at least 60% while it sounds, and Muse is quieter meanwhile. Muse does not explain it, because there is no time. A tap closes it, and it closes by itself after a minute.
- Reports are stored in SQLite before they are shown, and shown even if that fails. The database uses write-ahead logging with `synchronous=FULL`, so that a power cut loses at most the report being written. It is checked when it is opened, and replaced with an empty one if it is damaged. Reports are deleted after a year, and news after a day. Of the forecast, the coming hours, the volcanoes, typhoons and rivers only the last one is kept.
- `dumpsys activity service` lists the results as `disaster`, `disaster.store` and `disaster.briefing`, without any place.

## Showing what the user said during a call

The SDK does not pass the transcript of the user's speech to the app. During a call, Echo Muse reads it from the call's chat instead, through the subscription that also delivers the pictures. The implementation is in [ChatUserLines.kt](../app/src/main/java/jp/nuits/echomuse/service/ChatUserLines.kt).

- It shows the text of `message.user` events in bubbles on the right, like in a chat. The replies of Muse are in dark bubbles on the left, one for each paragraph. The placeholder `[Voice note]` and attachment lines (`[file:...]`) are left out. If the text of a message changes, the caption changes, too.
- If the text arrives after Muse has started its reply, it is put before that reply. A message that arrives before the first turn waits for that turn, and is dropped if the turn starts more than 5 seconds later.
- Messages typed into the same chat from another device during the call look the same and are shown, too.
- Pictures stay on the screen when the user speaks. The caption is visible again when the picture is removed.
- Video calls show the captions, too. The call itself carries only sound and pictures, so Muse's replies are also read from the chat ([ChatReplyLines.kt](../app/src/main/java/jp/nuits/echomuse/service/ChatReplyLines.kt)) and their text can arrive at another time than the voice. `chat.reply received` and `chat.reply completed` give the times.
- `dumpsys activity service` lists the arrival as `chat.user`, never the text. `received` means a new text, `updated` a changed one, and `no_text` a message without text. `shown`, `shown_late` (put before a reply already on the screen) and `held` tell what happened to it. `call turn_started` and `call reply_started` give the times to compare with.

## Standby clips made by Muse (`echo_muse.standby.add_motion`)

The implementation is in [StandbyMotions.kt](../app/src/main/java/jp/nuits/echomuse/service/StandbyMotions.kt). It runs only while the user has turned it on.

- Echo Muse sends a request with `send_chat` to a side chat that it creates for this purpose. Muse saves the video on the VM and calls `echo_muse.standby.add_motion` with the `request_id` of the request and the `path`. The device reads the file via `/fs/raw/` (up to 4 MiB).
- The device accepts square H.264 clips of 4 to 30 seconds. It checks 7 frames: the chosen background color, white or black, along the top and the upper part of the sides, a visible character, and a first and last frame that match. If a clip fails, the error says what to correct, and Muse may deliver it once more.
- The device rolls the pose, the mood and the prop of each request from lists in the strings ([MotionScenes.kt](../app/src/main/java/jp/nuits/echomuse/service/MotionScenes.kt)). It saves the main idea with the clip, so that kept clips do not show the same one twice. About 8 of 10 requests with music also ask for headphones or earphones, with a type and a color from two more lists.
- One request in four asks for a sleeping avatar, and another one for an avatar that enjoys music. The device keeps this with the `request_id` and marks the clip that arrives for it. Muse sends no mark, and the device does not check the picture. Clips from before this was added count as awake.
- Only one request is open at a time. After 45 minutes without a clip, or after a failure, the device waits 1 hour before it asks again, and twice as long after each further failure, up to 24 hours.
- A clip that arrives during a call is checked after the call.
- The clips belong to the pairing and to the present avatar and its background color. When one of these changes, they are deleted.
- `dumpsys activity service` lists the results as `echo_muse.standby.add_motion`.

## Messages that Muse starts

Reminders and other messages that Muse starts itself appear on the standby screen. The implementation is in [ChatWatch.kt](../app/src/main/java/jp/nuits/echomuse/service/ChatWatch.kt), [MuseNotices.kt](../app/src/main/java/jp/nuits/echomuse/service/MuseNotices.kt) and [NoticeAnnouncer.kt](../app/src/main/java/jp/nuits/echomuse/service/NoticeAnnouncer.kt).

- While the device is paired, it keeps a connection of its own with a subscription to the main chat, and to the side chat selected for calls. Messages sent while that connection is down are not delivered later.
- The server does not mark these messages. In the events recorded so far, a reply has `chat_context.device_id` and a reminder has a `chat_context` without it, so that is the test. After a user message without a device ID, replies are not taken for reminders for 10 minutes.
- A card replaces the weather and the music, and the ring around Muse fades slowly in and out in orange. Tapping the card shows the whole text. The oldest notice is shown first, and closing it marks it as read and brings up the next, on the card and on the page with the whole text. The card also shows how many others wait. Up to 20 are kept until they are read or the app restarts.
- Pictures in such a message belong to the notice, up to four. A message with pictures only, or a picture card that does not tell whom it answers, joins the notice before it if that is less than 2 minutes old. Otherwise a message with pictures only is a notice of its own. The device loads the pictures at once and keeps them in memory until the notice is read. The card shows the text only, and the page with the whole text also shows the pictures. In the recorded events, a picture card (`delta.presentation` with `data.images` and `image_path`) arrives between the start and the end of the text, without `chat_context.device_id`. A card whose ID differs from that of the text joins the text that ends next. `chat.watch` lists the field names of picture cards, how the text names pictures as counts, and the number of pictures of each notice.
- A chime plays once. Music becomes quieter meanwhile. In night mode there is no sound. During a call, the chime waits for the end of the call. Muse does not read the text at this point: the SDK's `streamTts` failed for reminders on the device, and Meta documents it only for replies given in voice mode.
- If the room was quiet for the 30 seconds before the notice, the device starts a call after the chime, as it does for a report on a disaster, and Muse reads the notices one by one, as described below. The standby screen then shows neither the card nor the orange ring. It shows them after the call for what is still unread, and right away if no call starts. The user can turn this off, see [below](#calls-that-the-device-starts-echo_museauto_call).
- [RoomNoise.kt](../app/src/main/java/jp/nuits/echomuse/service/RoomNoise.kt) measures the level of the sound in which the device listens for the wake word, also while the wake word is off. It keeps levels only. Sound counts from the level of speech in a call (120). Loud moments with pauses of up to 500 ms between them are one noise. The room is quiet if no noise in the 30 seconds lasted longer than 1 second and all of them add up to 2 seconds at most, so knocks and doors do not count, but sentences do. The levels are not decibels. After a call, a restart, or while the microphone is muted, the 30 seconds start again. The last line of `dumpsys activity service` (`room`) gives the median, the maximum, the loud time and how long each noise lasted. When a notice arrives, the log of `chat.watch` keeps the same values, with `auto_call yes`, or `auto_call no` and the reason.
- There is only the chime while music plays over Bluetooth, while a report is on the screen, and if the call cannot start. In night mode nothing happens.

If there are unread notices when a call starts, Muse asks whether the user wants to hear them. The implementation is in [NoticeOffer.kt](../app/src/main/java/jp/nuits/echomuse/service/NoticeOffer.kt) and [UnreadNotices.kt](../app/src/main/java/jp/nuits/echomuse/service/UnreadNotices.kt).

- The SDK has no way to make Muse speak first in a call. The device therefore sends a message to the chat of the call. It starts by saying, in the language of the device, that it comes from the device (Echo Muse). It contains the unread notices and asks Muse to put the question. The message also appears in the Muse app, but not in the captions of the call.
- The device waits until it has been quiet for 2.5 seconds, so a request spoken right after the wake word is answered first. After an answer of Muse, it waits for 3 seconds.
- The message asks for a reply in voice mode, and the device plays that reply through `streamTts` while the microphone is closed. The microphone opens 250 ms after the last sound rather than at the end of the file, because the file ends with silence in which the user already answers. A "はい" that was probably cut off this way arrived as "Help". If the call itself speaks after the message, the device does not play the reply.
- Muse asks the user to answer with "お知らせを聞かせて" or "お知らせはいらない". A plain "確認して" was once taken for the topic before the call. The voice of the call probably does not know messages that reach the chat after the call has started, so the answer has to name the notices itself. The description of `echo_muse.notices.list` says the same, because Muse reads it when the call starts.
- The answer of the user goes to Muse through the call. Muse then reads the notices and calls `echo_muse.notices.mark_read` with the number of notices that were read or declined. `echo_muse.notices.list` returns the unread notices, oldest first. Without `echo_muse.notices.mark_read`, for example because the call ended without an answer, the notices stay unread and Muse asks again in the next call.
- With two or more notices, Muse first says how many there are, in both kinds of call. With one, it only says that there is a notice. `echo_muse.notices.list` asks for the same in its `opening` field, for when the user asks for the notices later in a call.
- In a call that the device started, the message contains only one notice and asks Muse to tell it at once, to show disaster information or the weather first if the notice is about that, and to ask the user to say "お知らせ分かった". Until Muse speaks, the screen shows that Muse is thinking, and the microphone is closed. The device always plays this reply itself. What the call says on its own until then is neither heard nor shown, and its rest is stopped (`notice.offer held`). On the device, a call once began to speak by itself, before the message was sent, while another notice was arriving. The reply was skipped then, and the user never heard the request to confirm.
- If the user agrees in any words, Muse calls `echo_muse.notices.mark_read`. Only then is the notice read, and the result has the next one, with what to do in its `do` field. After the last one the call goes on, and Muse asks whether there is anything else. In the first test on the device, Muse took the confirmation for the end and sent a `session_control` stop 1.7 seconds after `mark_read`, without a goodbye (`call remote_stop` without `call farewell_heard`). The SDK ends the call at that notice, so the message and the results now tell Muse not to end the call. If the user has said nothing since the notice was read, the command waits up to 2 seconds for the text of the answer and then returns `marked: false`.
- If the user refuses, Muse calls `echo_muse.notices.later`. The device ends the call after Muse's next words. Without an answer the call ends by silence. In both cases the notice stays unread. The next such call begins with the new notices and then repeats those that were not confirmed. Notices that waited when such a call began have no chime of their own after it.
- When Muse reads a notice with pictures aloud, the device shows them. The words of Muse are the only sign of which notice it reads, so [NoticeReading.kt](../app/src/main/java/jp/nuits/echomuse/service/NoticeReading.kt) looks for 7 Japanese or 14 Latin letters in a row from the text of the notice. The device therefore asks Muse to read such texts word for word. If Muse says it in other words, no picture appears.
- In the first test on the device, a real message had a picture that the device did not find, and the call showed it only after the user asked. For notices without a loaded picture, the device therefore asks Muse to show the picture with `echo_muse.display.draw_file` right before reading, if it sent one.
- If Muse waits for the user's approval (`agent.status` with `needs_approval`) when a call starts, the same message asks Muse to say so and to point to the Muse app, also without unread notices. Nothing is approved by voice. The user hears of the same approval again only after an hour. [PendingApprovals.kt](../app/src/main/java/jp/nuits/echomuse/service/PendingApprovals.kt) tells approvals apart by `approval_id` in the `pending_approvals` of `approvals.snapshot`, and without a snapshot by a rest (`idle` or `online`) in between. If the snapshot has no open approvals, nothing is said.
- `dumpsys activity service` lists the steps as `notice.offer`, never the text. `notice question end` gives the microphone level when the microphone opens, and `notice answer` when and how loud the first sound after it was. `http_` with a number is the status with which Muse refused the sound.
- `dumpsys activity service` lists what happened to a notice as `chat.notice`, the loading of its pictures as `notice.picture`, and the arrival of all messages as `chat.watch`. `user=` is the time since the last message of the user, `parent=` tells whether Muse's message names the one it answers, and `device=` whether it has a device ID.
- `shape` lines list the field names and value types of each new kind of event. For a few fields that may say who started a message, such as `source`, a single lowercase word is recorded, too. Message text, IDs and addresses are never recorded. The last 400 lines are kept in the app's private storage.

## Calls that the device starts (`echo_muse.auto_call.*`)

The device starts calls by itself for new notices in a quiet room and for reports on disasters. One switch covers both: the speech bubble button on the standby screen, **Settings → Conversation → Start calls for messages and disasters**, and `echo_muse.auto_call.set`. It is on by default and kept after a restart. The implementation is in [AutoCalls.kt](../app/src/main/java/jp/nuits/echomuse/service/AutoCalls.kt).

- When it is off, notices and reports still appear with their sound. No report starts a call, however severe. The earthquake early warning never starts a call, so its screen and alarm stay the same.
- `echo_muse.auto_call.status` returns `enabled`, `in_call`, and for `notices` and `disasters` each `can_call` and `blocked_by`. The reasons are `turned_off`, `night_mode`, `wake_word_setup`, for notices also `music_playing`, `report_on_screen`, `microphone_muted` and `room_not_quiet_for_30_seconds`, and for disasters `no_region_set`. During a call, the answer tells how it is after the call, without the noise in the room.
- With `night_mode`, the most severe reports still start a call, as described under disaster information.
- `echo_muse.auto_call.set` takes `enabled` (true or false) and returns the same as the status. Its description asks Muse to use it only when the user asks.
- `device.guide` names both commands. Results are listed by `dumpsys activity service` under the names of the commands.

## Reading the operation log (`echo_muse.log.read`)

Muse can read what the device did, to answer questions such as "why did that message not start a call?". The answer goes to Meta's servers, so [DeviceLog.kt](../app/src/main/java/jp/nuits/echomuse/service/DeviceLog.kt) passes on only lines of a known form. Anything else, also a new kind of line, stays on the device. The command changes nothing.

- `kind` is `notices` (messages that Muse starts, and `auto_call` with the reason and the noise in the room), `calls` (start and end), `audio` (gaps, with the strength and frequency of the Wi-Fi signal), `connection`, `commands`, `disasters`, `timeline` (steps within calls), or `all`, which leaves out `timeline`.
- `minutes` (60, up to 7 days) counts back from `until` (now). Times are in the local time of the device. `limit` (40, up to 100) keeps the newest entries, and `older_left_out` counts the others.
- The answer explains the entries it contains under `help`. `app_started` tells since when there are records. Only `auto_call`, the arrival of notices and the connection for chats are kept in a file and survive a restart of the app.
- `device.guide` has no room for this command, so only its description and that of `echo_muse.auto_call.status` tell Muse about it.
- Of the records of `dumpsys activity service`, these are never passed on: when messages were sent in the chats (`chat.watch user` and `reply`), field names of events (`shape`, `chat.shape`), the identity of Muse, and what Muse was working on (`timeline agent`). Text, sound, credentials, IDs, addresses, names of chats and Wi-Fi networks, and the region are not in the records at all.

## Ending a call with a goodbye

In a voice call, Muse sends a `session_control` stop when the user says goodbye, and the device ends the call. The SDK has no such notice for video calls. In voice calls, the stop can come late when Muse works on something after its goodbye, as with a reaction. Echo Muse therefore also reads what the user said from the call's chat and decides on the device. The implementation is in [CallFarewell.kt](../app/src/main/java/jp/nuits/echomuse/service/CallFarewell.kt).

- The call ends when the user's last line is or ends with a goodbye, such as "バイバイ", "またね", "おやすみ" or "Goodbye". Questions do not count.
- The device waits until Muse has been silent for 1.5 seconds after its reply. If Muse does not reply, the call ends after 8 seconds.
- When Muse ends the call, the SDK plays the rest of the reply first. The call screen then stays until 1.5 seconds after the last word.
- What the microphone hears during this time does not delay the end. If the text of an earlier line arrives and is not a goodbye, the call goes on.
- After a goodbye, `echo_muse.display.react` shows nothing and tells Muse to end the call. The 📞 of `activity_emoji` can still appear.
- `dumpsys activity service` lists `call farewell_heard` and `call farewell`, never the text.

## Media playback

When Echo Muse is allowed under "Notification access" in LineageOS, it can control the active MediaSession that Android gives the highest priority. Notification content is not used.

- `echo_muse.media.play`, `echo_muse.media.pause`, `echo_muse.media.next`, and `echo_muse.media.previous` ask the player to play, pause, skip to the next track, and return to the previous track. `sent` indicates that the action was sent.
- `echo_muse.media.now_playing` returns the playback state and the track title and artist name provided by the player.

None of these commands take arguments. If there is no active session, they return an error without launching an app.

## Volume and screen brightness

Both commands take an integer from 0 to 100 in `percent`.

- `echo_muse.audio.set_volume` rounds the media volume to the nearest available step and returns the resulting volume. 0 mutes the audio. During a call, it sets the volume of Muse's voice and the volume that the music returns to.
- `echo_muse.display.set_brightness` switches brightness for the entire device to manual. 0 represents the minimum brightness. While night dimming is active, the dimmed display takes precedence except during calls.

## Permissions required for actions and responses to Muse

Echo Muse checks the Android permission state each time it runs a command. `MODIFY_AUDIO_SETTINGS`, used to change the volume, is a normal permission and requires no additional user action. Brightness access is checked with [Settings.System.canWrite](https://developer.android.com/reference/android/provider/Settings.System#canWrite(android.content.Context)), and music app control with [NotificationManager.isNotificationListenerAccessGranted](https://developer.android.com/reference/android/app/NotificationManager#isNotificationListenerAccessGranted(android.content.ComponentName)).

The `echo_muse.media.*` commands control a phone connected over Bluetooth without notification access, through the media browser service of the LineageOS Bluetooth app. Access is requested only when no phone is connected and something plays on the device; otherwise the commands return `no_active_media_session`. Their descriptions and `device.guide` ask Muse to prefer these commands over Spotify and other services, unless the user names the service or asks for a particular song, artist or playlist.

1. Muse requests an action with `link.invoke`. If permission has already been granted, Echo Muse returns the execution result.
2. If permission has not been granted and Echo Muse is in the foreground, it opens "Modify system settings" or "Notification access" for the target app. If the screen cannot be opened, or Echo Muse is in the background, the action is not held as pending and the reason is returned.
3. As soon as the settings screen opens, Echo Muse returns one `link.result` with the same ID as the original request. The result has `done: false`, `permission_required` in `reason` and, in `message`, the required permission and a request to guide the user to grant it and return. It is not an error, because Muse saw only `device_error: unknown` for the error of a command. The descriptions of the commands also tell Muse not to repeat the action. The device cannot guarantee whether or when Muse will speak this guidance.
4. [CommandPermissions.kt](../app/src/main/java/jp/nuits/echomuse/service/CommandPermissions.kt) holds a single pending action in memory: the action name, requested brightness value, pairing identifier, and start time. While an action is pending, the same command or another permission request returns `permission_pending` as the reason and does not overwrite the earlier request.
5. [MainActivity.onResume](../app/src/main/java/jp/nuits/echomuse/ui/MainActivity.kt) takes the pending action exactly once. It runs the action if no more than 2 minutes have passed, the same pairing is still active, and permission has been granted. If permission was not granted or the time limit has expired, the action is canceled. Pending actions also do not survive termination of the app process. The result is shown on the device for 5 seconds, and no second result is sent to Muse.

### SDK findings

Commit `31cc6f6c244970e3c8ab7bbda42af8a4b1375822` of Meta's `muse-gadget-sdk` was reviewed on December 20, 2026.

- Under the [device description specification](https://github.com/meta/muse-gadget-sdk/blob/31cc6f6c244970e3c8ab7bbda42af8a4b1375822/protocols/DEVICE.md#L138-L150), a device can register a description for each command and provide usage guidance common to multiple actions in `device.guide`. The Android permission state is determined on the device.
- [Command handling in the Linux version](https://github.com/meta/muse-gadget-sdk/blob/31cc6f6c244970e3c8ab7bbda42af8a4b1375822/linux/src/musegadget/link_client.py#L921-L982) returns a result corresponding to the request ID. The [official example that handles approval](https://github.com/meta/muse-gadget-sdk/blob/31cc6f6c244970e3c8ab7bbda42af8a4b1375822/linux/examples/command_guard/README.md#L157-L168) does not define a procedure for pausing a running command for user approval and then resuming it. Echo Muse therefore completes the protocol request when the settings screen opens and manages the action after the user returns on the device side. The 2-minute time limit is Echo Muse's own setting.
- [send_chat](https://github.com/meta/muse-gadget-sdk/blob/31cc6f6c244970e3c8ab7bbda42af8a4b1375822/linux/src/musegadget/link_client.py#L427-L451) starts a new conversation turn from the device as a user message. With `output_modality="voice"`, the spoken reply can be retrieved through [stream_tts](https://github.com/meta/muse-gadget-sdk/blob/31cc6f6c244970e3c8ab7bbda42af8a4b1375822/linux/src/musegadget/link_client.py#L722-L735). No public mechanism was found for inserting a permission result into an ongoing real-time call and instructing Muse to speak. Chat messages are not used for permission guidance.

### Scope of on-device verification

Command handling was invoked from a test Android Instrumentation on an Echo Show 5 (2nd generation) running LineageOS 18.1 (Android 11). For both brightness changes and skipping to the next track, the following were verified: navigation to the relevant settings screen, suppression of duplicate requests, execution after permission was granted, cancellation when returning without permission, and display of the result. Returning again from another screen did not repeat the track skip.

During verification, permission states were switched with ADB shell commands, and a silent test MediaSession was used for track skipping. Actual voice requests, speech from Muse, and combinations with specific music apps have not been verified.

## Recovery guidance when the VM is suspended

- Echo Muse prompts the user to sign in to [muse.ai](https://muse.ai/) only when the target VM returns `vm_state=SUSPENDED`. A timeout or HTTP 502 alone is not treated as suspension. Accessing the website is not guaranteed to resume the VM.
- If HTTP 502, 503, or 504 is returned while connecting, Echo Muse attempts `POST /vm/wake` with the device token. The [official SDK change history](https://github.com/meta/muse-gadget-sdk/commit/781785734a5991f3ce74875c4de51aef50c6d888) states that the server rejects this request. [Issue #701](https://github.com/meta/muse-gadget-sdk/issues/701) reports a case in which reconnection succeeded after opening the official website.
- When control connection registration with the same VM succeeds, the guidance is cleared and the device returns to standby. No chat message is sent and no audio is played on recovery. An earlier suspension notice is not carried over when the device is unpaired, the pairing is switched, or the target VM changes.

## Communication constraints

The following constraints are implemented in `MuseTrustManager`, `MuseApi`, and `GadgetStateStore` (`refresh` / `wake`) in `muse-gadget-android`.

- The certificates and public keys in the path validated by Android are checked by SHA-256, and compromised roots are rejected. A root is not additionally rejected solely because it has been retired from the official PEM.
- Token-bearing API and WebSocket (`/v1/noise`) requests follow only same-origin redirects, up to 5 times. Refresh POST requests follow only 307 and 308. Proxy-Authorization is removed when a request is redirected. Refreshes are serialized, and the saved token is checked again. If the refresh record cannot be saved, the request is not sent. If a failure occurs before transmission of the request headers begins, the request can be retried immediately. If, after transmission begins, no response arrives, the response cannot be parsed, saving after the refresh fails, or a 5xx other than 503 is returned, the same token is not resent within the process for 300 seconds. If the request was not sent or 503 is returned, only the refresh record created for that attempt is deleted. If the refresh API returns 401, only the pairing that was active when the refresh began is removed, and the user is prompted to pair again.
- VM wake requests are spaced at least 30 seconds apart across all paths for the same pairing. Re-pairing resets the minimum interval and the per-VM wait times. After 401, 403, or 404, wake requests are suppressed for 600 seconds per VM. For 429 and 503, Retry-After is clamped to 30–3600 seconds; if it is absent, the wait starts at 60 seconds and doubles each time. Jitter of up to 25% is added to the wait time. Unlike the upstream Python implementation, a 503 without Retry-After is also subject to exponential backoff.
