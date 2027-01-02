# echo-muse

[Echo Muse](https://echo-muse.dev/en/) · [Dev Notes & AI Prompts](https://echo-muse.dev/en/notes) · [RSS](https://echo-muse.dev/en/rss.xml) · [Updates (JSON, without prompts)](https://echo-muse.dev/en/updates.json)

Echo Muse is an Android smart display app that runs Meta's [muse-gadget-sdk](https://github.com/meta/muse-gadget-sdk) protocol and the "Hey Muse" wake-word engine natively on the Amazon Echo Show 5 (2nd generation / `C76N8S` / codename `cronos`, LineageOS 18.1). It provides Alexa-style hands-free voice conversations with live captions and the official avatar.

In calls, Muse can show [slides](docs/slides.md) with lists, tables, charts, usage of allowances, images and drawings.

This project is about the joy of building something yourself and making it your own, so no prebuilt APKs are distributed. Once you have built the app from source on your own computer and installed it, you can use the prompts in the [Dev Notes](https://echo-muse.dev/en/notes) or your own customizations to add features by installing over the existing app with the same signing key, without losing your pairing data.

## Repository layout

This repository is for developing the Android app. The website (echo-muse.dev) and the Dev Notes articles are managed in a separate repository.

The Muse Gadget protocol (BLE Community Pairing v5, the `Noise_XX_25519_AESGCM_SHA256` multiplexed transport, Device API, real-time voice/video calls, official avatar sync, `sound.play` MP3 playback, and the MediaCodec H.264 decoder) and the "Hey Muse" wake-word engine (`libmuse_opus.so` / `libmuse_wakeword.so`, bundled for both the `arm64-v8a` and `armeabi-v7a` ABIs) come from the `media-rtc` and `wakeword` modules of [`muse-gadget-android`](https://github.com/nuitsjp/muse-gadget-android), consumed via JitPack.

| Path | Role |
| --- | --- |
| `app/src/main/java/jp/nuits/echomuse/audio/` | Synthesized 24 kHz PCM chimes (`EarconPlayer`: app started, wake detected, connected, ended, and others) |
| `app/src/main/java/jp/nuits/echomuse/service/` | Resident ForegroundService (`EchoMuseService`), continuous 24 kHz input via the SDK’s `AndroidMic24kCapture` in `AudioCaptureLoop`, voice and video events in `CallCoordinator`, end-of-call retries in `PendingEndCalls`, cached targets and prewarmed sessions in `LinkCoordinator`, chat settings in `ChatController`, and `DeviceCommandHandler` for command integration for volume, brightness, media playback, display cards, pictures during calls (`echo_muse.display.draw_file` and `echo_muse.display.draw_url` in `MusePictures`, pictures of the chat in `ChatPictures`), device status (`echo_muse.health`), chat destinations (`chat.*`), and `sound.play`; `CommandPermissions`; `MediaControls`; and `AdminCommandReceiver` for control over ADB (protected by `android.permission.DUMP`) |
| `app/src/main/java/jp/nuits/echomuse/ui/` | UI for the Echo Show 5's 960×480 landscape touchscreen (signal rings around Muse, a two-column layout, burn-in prevention motion, and night dimming mode) |
| `app/src/main/java/jp/nuits/echomuse/phone/`, `phone-calls/`, `scripts/setup-phone-calls.ps1` | Phone calls of the iPhone: the part in the app, the parts for the system, and the script that installs and removes them. `scripts/test-phone-calls-device.sh` tests the part on the device in a pretend system |
| `scripts/notice-voice/server.py` | Program for the VM of Muse that turns the notifications of the iPhone into speech |
| `scripts/set-axis-token.ps1` | Helper script that sends an AXIS access token from the clipboard to the device over ADB |
| `scripts/set-sdk-token.ps1` | Helper script that registers an SDK token (`mgst_...`) and opens BLE pairing from a PC over ADB |
| `scripts/gpio-privacy-button.kl` | Key layout definition (`/system/usr/keylayout/gpio-privacy-button.kl`) that maps the microphone mute button on top of the device (`gpio-privacy-button` / `key 116`) to `WAKEUP`, preventing `Generic.kl` from assigning it to `POWER` (screen off and lock) |

The app UI follows the Android device language. English is the default, and Japanese is provided in `res/values-ja/strings.xml`. This document uses the English on-screen labels.

## First-time setup

### 0. Prepare the Echo Show 5 and your computer

[Getting Started with Echo Muse](https://echo-muse.dev/en/notes/getting-started) covers the equipment you need and the overall setup process. If you are starting with an Echo Show 5 (2nd generation / model `C76N8S`) in its out-of-the-box state, follow these articles in order:

1. [Unlocking the Echo Show 5 (2nd generation)](https://echo-muse.dev/en/notes/echo-show-startup) (unlocking the bootloader, installing TWRP, and making initial backups)
2. [Installing LineageOS 18.1 on the Echo Show 5 (2nd generation)](https://echo-muse.dev/en/notes/echo-show-lineageos) (flashing LineageOS 18.1, setting the Wi-Fi country code to `JP`, configuring the mute button, and enabling USB debugging)
3. [Installing Echo Muse on the Echo Show 5 (2nd generation)](https://echo-muse.dev/en/notes/echo-muse-install) (detailed steps from preparing a build environment on a Windows PC through installation and pairing, plus a Markdown version for AI tools)

Install the following tools on your computer. The Android NDK and Python are not required, because the SDK, a Git submodule in `muse-gadget-android`, includes prebuilt native libraries.

- **Git** and **JDK 17 or later** (for example, Eclipse Temurin 17)
- **Android SDK** (`platforms;android-35` and `build-tools;35.0.0`). Use the SDK bundled with Android Studio or install it with the Command Line Tools, then specify its path in the `ANDROID_HOME` environment variable or in `sdk.dir` in `local.properties` at the repository root.
- **Android SDK Platform-Tools (`adb`)**. You can use the copy already extracted to `C:\echo-unlock\platform-tools\adb.exe` in the steps above.

### 1. Get the source code (fork recommended; no account required)

- **If you have a GitHub account (recommended)**: **Fork** this repository, then `git clone` your own URL. This lets you keep your customization history in your own GitHub account.
- **If you do not have a GitHub account**: You can simply `git clone` the official repository and get started without creating an account. If you create one later, you can make a private repository or a fork and move your full history to it with `git remote set-url origin <your-repository-url>` followed by `git push -u origin main`.

```powershell
git clone --recurse-submodules https://github.com/Hondarer/echo-muse.git C:\echo-muse
cd C:\echo-muse
```

In a clone without `--recurse-submodules`, after a `git pull` that changes the SDK, and in a new worktree, run `git submodule update --init`.

If the `ANDROID_HOME` environment variable is not set, specify the Android SDK location in `local.properties` (this example assumes `C:\android-sdk`).

```powershell
Set-Content -LiteralPath C:\echo-muse\local.properties -Value 'sdk.dir=C:\\android-sdk' -Encoding ascii
```

### 2. Test, build, and install on the device

Run the unit tests and lint, and build the APK.

```powershell
cd C:\echo-muse
.\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

With the Echo Show 5 connected via USB debugging, install the debug APK with microphone and location permissions granted (`-g`). Then allow `SYSTEM_ALERT_WINDOW`, which the app needs to come to the foreground automatically after a reboot or when it hears the wake word, and launch the app. This example uses `C:\echo-unlock\platform-tools\adb.exe`.

```powershell
C:\echo-unlock\platform-tools\adb.exe install -r -g C:\echo-muse\app\build\outputs\apk\debug\app-debug.apk
C:\echo-unlock\platform-tools\adb.exe shell appops set jp.nuits.echomuse SYSTEM_ALERT_WINDOW allow
C:\echo-unlock\platform-tools\adb.exe shell am start -n jp.nuits.echomuse/.ui.MainActivity
```

To use the published version on a device, use a debug APK signed with your computer's debug signing key (`%USERPROFILE%\.android\debug.keystore`). An APK with a different signature, such as one built on another computer, cannot be installed over the existing app, and uninstalling the app also deletes its pairing data. Back up this signing key if you want to keep updating in place.

### 3. Initial setup (pair with the Muse app)

1. Create an SDK token (`mgst_...`, 48 characters) at [gadgets.muse.ai/settings/sdk-tokens](https://gadgets.muse.ai/settings/sdk-tokens).
2. Connect the Echo Show 5 over USB (or wireless ADB on the same LAN), then run the following to register the token and open BLE pairing for 10 minutes. You can also enter the token directly on the device. The script looks for `adb.exe` in `PATH`, then `C:\echo-unlock\platform-tools`, then the Android SDK.

```powershell
cd C:\echo-muse
powershell.exe -ExecutionPolicy Bypass -File .\scripts\set-sdk-token.ps1 mgst_xxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxxx -OpenPairing
```

3. Open the **Muse** app on your phone and enable **Allow community devices** under **Settings > Devices > Developer mode**.
4. Go to **Settings > Devices > + (Add Device)**, select the **`MuseGadgetXXXXXX`** name shown on the Echo Show 5 screen, and choose your current Wi-Fi connection when prompted to finish.

After pairing, the device switches to the standby clock screen. Just say **"Hey Muse"** or tap **"Talk with Muse"** on the screen (with the name of your Muse) to start a real-time voice conversation. We also recommend completing **STEP 3 (register for update notifications)** below once, so that Muse can notify you of important communication updates.

## Updating an existing installation (adding or updating the communication SDK)

Updates to the protocol implementation and native libraries (`libmuse_wakeword.so` / `libmuse_opus.so`), along with interoperability tests, are handled in the [`nuitsjp/muse-gadget-android`](https://github.com/nuitsjp/muse-gadget-android) repository. The developer verifies each version on a physical Echo Show 5 before its official release.

Use the following steps to migrate from an older setup that predates the communication component (the Muse Gadget SDK, hereafter "the SDK"), or to register for important update notifications. You will back up your current project, build the latest official version in a separate folder, and install it over the existing app on the Echo Show. **Customizations are not carried over automatically.** After confirming that the official version works, restore your own features from the backup in STEP 2.

| Step | For | What it does | Ask |
| --- | --- | --- | --- |
| [STEP 1](https://echo-muse.dev/en/notes/muse-gadget-android#step-1) | Anyone using the SDK for the first time | Back up and switch to the official version | A coding AI |
| [STEP 2](https://echo-muse.dev/en/notes/muse-gadget-android#step-2) | Anyone with customizations | Restore your own features | The same coding AI as in STEP 1 |
| [STEP 3](https://echo-muse.dev/en/notes/muse-gadget-android#step-3) | Anyone who wants notifications | Register for update notifications | [Muse](https://muse.ai/) |

You can copy the prompt for each step from its linked page. If you already have the SDK and only want to register for notifications, go straight to STEP 3.

**If the signatures differ in STEP 1, do not uninstall the app. Build it with the same signing key as before.** Uninstalling deletes the pairing data, which cannot be restored from a code backup.

Once you have confirmed that connection, calls, "Hey Muse", and sound effects work in the official version, continue to STEP 2 if you have customizations. Keep the backup until you have verified the restored features on the device. If you have no customizations, installation is complete after STEP 1.

To update an SDK you have already installed, check the [SDK releases](https://github.com/nuitsjp/muse-gadget-android/releases) and review the update instructions for every version newer than yours, from oldest to newest. The submodule follows the `main` branch of [`Hondarer/muse-gadget-android`](https://github.com/Hondarer/muse-gadget-android), which has changes that the official version does not have yet. Merge the target tag (the latest official version is at [`releases/latest`](https://github.com/nuitsjp/muse-gadget-android/releases/latest)) into that branch, then move the submodule to it, set `museGadgetSdkVersion` in `app/build.gradle.kts` to the tag, rebuild, and commit both changes.

```powershell
git submodule update --remote muse-gadget-android
```

If "Saved pairing data cannot be read" appears after an update, tap "Start re-pairing (10 min)" on the screen and register again using step 4 of the pairing instructions above. The previous registration is kept until the new one is complete. If no Wi-Fi networks are listed, check the Echo Show's connection and any on-screen errors, wait a moment, and search for your current connection again.

## Captions

During a call, the captions look like a chat: what you say is in bubbles on the right, and Muse's replies are on the left. As soon as the microphone hears you, three moving dots stand on your side until the text of what you said arrives. If none arrives, only the dots go away. While Muse works, such dots stand where its reply will appear. A few key strokes sound as the work begins, and again every 4 seconds. The Enter key sounds just before the reply. While a picture or a card is on the screen, the captions are smaller and below it, with room for about three lines. Choose the color of your bubbles in **Settings → Display → Color of your bubbles**. An emoji that Muse gives to what you said appears on the lower right edge of its bubble. Muse is asked to do that for roughly half of what you say.

## Transparent avatar background

The official avatar media has a white or black background. Choose which one to use in **Settings → Display → Avatar background** (white by default); black suits a pale character. If the avatar has no media on that color, the other one is used. The app removes the background on the device and shows the standby scenery or the call screen behind the character. Adjust it in **Settings → Display → Background transparency** from 0% (original circle) to 100% (default, only the two rings around the circle remain on the standby screen). The setting is kept across restarts.

Only the background color connected to the edge of the picture is removed, so areas of that color enclosed by the character, including gaps such as the space between an arm and the body, stay. If the device cannot process the video, the original circle is shown.

## Standby background

Put pictures in the device's **Pictures** folder and choose one in **Settings → Display → Standby background**. The built-in scenery stays available as **Default**. Calls show the same background, and it does not change during a call. The gray background of the cards lets a little of it through, blurred.

- Choose a picture to keep it on screen.
- Open a folder and choose **Rotate all** to show its pictures in name order, changing every 5 minutes. Pictures you add or remove are picked up at the next change. Subfolders are not included.

Pictures fill the screen, so the edges of a picture with a different shape are cut off. The app asks for storage access the first time you open the list. For example, copy a folder over USB debugging:

```powershell
C:\echo-unlock\platform-tools\adb.exe push C:\photos\family /sdcard/Pictures/
```

## New standby clips from Muse

Turn on **Settings → Display → Let Muse make new standby clips** to vary how the character moves on the standby screen. This is off by default, because each clip uses some of your Muse allowance.

- Muse makes 3 clips at first, one after the other, and then one a day. The first 3 show the character awake, asleep and enjoying music. The app picks an idea for the pose, the mood and something to hold at random, and does not repeat the main idea of a clip that it still keeps. The look always comes from your avatar. Muse chooses the details and the framing. Up to 40 clips are kept, and new ones replace the oldest.
- One clip in four shows the character asleep. After 20 minutes on the standby screen, in night mode or not, without a call, a touch or a new notice, only these clips take turns. Any of these wakes the character up, and the 20 minutes start again. So do a news flash, a report on a disaster and an early warning if they appear on the screen; in night mode only the important ones do. A notification of the iPhone that appears on the screen wakes it up as well, but not in night mode. The same goes for a notice of Muse: one that arrives in night mode does not wake the character, also not when the night mode ends. A notice that stays unread does not keep the character awake. The character also stays awake while music plays over Bluetooth or a sound goes on in the room, such as a video, and the 20 minutes start at the end of it. How loud that sound has to be is the same setting as for [calls from Muse](#messages-from-muse-in-a-quiet-room), and the device needs about 15 seconds to notice its start or end. While the microphone is off, only the music counts.
- Another clip in four shows the character enjoying music, in about 8 of 10 cases with headphones or earphones. While a phone plays music over Bluetooth, only these clips take turns, also after 20 minutes. While a paused track is still on the screen, for 2 minutes, the usual clips are shown. Until the first of these clips is there, the usual ones are shown.
- While the [camera](docs/muse-protocol-scope.md#taking-photos-and-looking-through-the-camera-echo_musecameracapture-echo_musecamerarecord) is turned on, Muse also makes two clips to go with it, right after the first 3: in one the character takes a photo, in the other it films. They play during the countdown and the shot, in calls and for pictures asked for from afar, and the character presses the button at the same moment as the device. They are made once and kept until you change the avatar or its background color. Without them, the character looks as usual. After 3 tries in vain, the app stops asking for that clip.
- Where the device can take calls of an iPhone, Muse makes two more clips of this sort: one repeats while the iPhone rings, the other one while a call goes on, also when you talk on the iPhone itself.
- **Settings → Special clips** lists these four. **Remake** asks Muse for a new one, and the present clip stays until it arrives. **Delete** goes back to the usual clips. A deleted clip is not made again, not even for a new avatar, until you press **Make**.
- Every 2 minutes the standby screen changes to another clip at random. The official clip stays in the rotation. Apart from the camera, calls with Muse use the official clips only.
- The requests go to a side chat of their own. Clips that do not have a plain background in the chosen color or do not repeat smoothly are not used.
- Clips are up to 4 MB each. None are requested while less than 200 MB of storage is free.
- If a clip does not arrive, for example because Muse has reached its weekly limit for videos, the app asks for nothing by itself for 7 days, and the settings say so. Once a day it asks Muse in the chat whether clips are possible again. After the 7 days it tries once more, and after that only when you ask for a special clip or turn the setting off and on.
- When you change the avatar or its background color, the clips are deleted and new ones are made. Turning the setting off keeps the clips but does not show them.

To test an idea, ask for a clip at once with adb. The setting must be on. The clip is kept like the others, and the standby screen shows it for 2 minutes as soon as it arrives, whatever its kind:

```powershell
adb shell "am broadcast -n jp.nuits.echomuse/.service.AdminCommandReceiver -a jp.nuits.echomuse.ACTION_MAKE_MOTION --es kind awake --es pose 'jumping rope' --es mood 'a happy smile'"
```

`kind` is `awake`, `asleep`, `music`, `photo` or `video`. With `photo` and `video`, the new clip replaces the one for the camera, the other options have no effect, and you see it with the next picture. `pose`, `prop` and `mood` are free text, and each may be left out. Without all three, the app picks an idea. With `music`, headphones or earphones are added in about 8 of 10 cases, unless you give a `prop`. Only one request is open at a time. Add `--ez replace true` to give up the open one.

## Weather on the standby screen

Weather for a region in Japan appears at the bottom of the standby screen. Tap **Set region** there, or open **Settings → Weather → Region**, and enter a 7-digit postal code. Turn it off with **Show weather on standby**.

- The forecast is refreshed every 30 minutes. Without music, the card also shows the coming hours in 3-hour steps.
- The postal code is sent once to [jp-postal-code-api](https://github.com/ttskch/jp-postal-code-api) to find the city. After that, only the position of the city is sent to [Open-Meteo](https://open-meteo.com/), whose free service is for non-commercial use.

## Cards on the standby screen

Turn on **Settings → Standby cards → Show cards in turn** to show the portal of the weather and disasters, the portal of the device and other cards one after another, with a smaller clock and avatar beside them. This is off by default. All but the portal of the device, the light and noise and the news need a region under **Settings → Weather → Region**.

- **Settings → Standby cards → Cards to show** has every card with its title and when it appears, and a portal has the pages that it leads to below it. The cards take turns in this order. Each has its own switch, so a portal and its pages can both be on or only one of them. The outlook of the warnings and the pages about the memory, the CPU, the threads and the storage start as off.
- The portal, the weather, the portal of the device (Echo の状態ポータル), and the light and noise of the last 24 hours are there at all times unless you turn them off. The rain radar comes while it rains or is expected to within the hour, hazards while warnings or the like are in force or for a day after an earthquake, and news flashes for 24 hours. The card of the news has one flash at a time, the latest first, with buttons for up to 10. **Change every** sets the time for each card.
- When the app starts, and after the settings or a call, the screen first has the large clock without a card. The first card comes after twice the time set under **Change every**, but at least 30 seconds. The same happens when you touch the time or the date beside a card. The cards then go on with the next one.
- Ask Muse to pin a slide (「ピン止めして」) and it takes its turn here for 32 hours, 20 at most. Muse can also update a slide, and a pinned one then stays for another 32 hours. Muse can also pin one outside a call, and then it appears with a sound, but not in night mode. It shows its content as of the time at the upper right. Touch the pin at the upper left of a slide to pin it or to take it off, also in a call, or ask Muse. A green pin means that it is pinned, a gray one that it is not. If 20 are pinned, Muse can take off the oldest one when you want that. The device keeps the last 50 slides, so you can also ask Muse to pin an earlier one or to send its picture to your phone. **Settings → Standby cards → Kept cards** has all of them, to pin, unpin, set back to 32 hours or delete. See [slides](docs/slides.md).
- Muse can also show a slide or a photo without a pin outside a call (「待ち受けに出して」). It appears once with a sound, for twice the time set under **Change every**, but at least 30 seconds, and several come one after another. In night mode it is only kept. See [slides outside a call](docs/slides.md#slides-outside-a-call).
- The photos that Muse shows have the same pin, each one of its own. They are kept apart from the slides, with 20 pins and 50 photos in all. Muse can also pin a photo for another time or without an end (「この写真を無期限でピン止めして」), and you can change the time of each photo under **Kept cards**. See [photos](docs/cards.md#pinned-photos).
- A news flash shows its card as soon as it arrives, also if the cards or the news are off, for twice the time set under **Change every**, but at least 30 seconds. A chime plays. If a message from Muse [would start a call](#messages-from-muse-in-a-quiet-room), so does the news: Muse reads it, and after a sound you can talk. In night mode nothing happens. During a call, the card waits for its end. The report of an earthquake does the same from [the intensity that you set](#disaster-information), and Muse explains it. In night mode it does so from the intensity set for the night.
- Touch one of the fields of a card to open more. The arrow at the upper left leads back, and a touch anywhere else opens nothing. A card that you touch or open stays for the same time, counted from your last touch, and the order of the cards stays the same. To see only the portal and open the rest when you need it, turn off the other cards.
- The note of Muse and the music are below the card, with the note always next to the avatar. The weather of the next hours stands in for a missing note or missing music if **Show weather on standby** is on. A message from Muse takes their place until you close it or touch it to read it. The clock and the avatar change sides every 5 to 10 minutes, as without cards.
- "Explain the card from before" (さっきのカードを説明して) in a call brings back the card, the opened view or the open message that was on the screen when the call started, and Muse explains it. Otherwise Muse takes no notice of the card.
- Turning off the cards of hazards here only takes them out of the turns. Warnings still open the screen by themselves.
- In night mode the large clock returns. While the character sleeps then, the weather, the notices and the music below the clock are hidden, except for an incoming call of the iPhone. They return when it wakes up, such as at a touch, or when the night mode ends. Until then, the ring around the character that tells of an unread message is gray. Messages from Muse that arrived in the meantime are still there, and notifications of the iPhone are in their card. While the cards are on, the device reads the rain radar by itself, every 30 minutes on a dry day and every 10 minutes when it rains.

## Status of the Echo

The card Echo の状態ポータル shows whether the app keeps using more and more memory, and leads to pages about its memory, its CPU and the temperature, its threads and open files, the free memory and the used storage of the device, and the light and noise around it. In a call you can ask for it, for example "show me the status of the Echo" or "is the memory growing?". Touch a field to open its page, and the arrow at the upper left to return.

- The device records these values every 5 minutes and keeps them for 14 days, about 300 KB. They are numbers and times only, and leave the device only when you ask Muse for them.
- Something counts as growing if its lowest value rose in each quarter of the last 24 hours, by more than 20 MB of memory, 20 threads or 50 open files in all. Calls and music are left out, because they need more for a while. The answer takes 25 hours after each start of the app.
- The device does not restart or warn by itself. The start and end of the app and what grew are also in the [operation log](docs/muse-protocol-scope.md#reading-the-operation-log-echo_muselogread), and `adb shell dumpsys activity service` for the service has the latest values.

For how the cards are built and how to add one, see the [design guide for cards](docs/cards.md).

## Disaster information

Echo Muse can show weather warnings and how they will change in the next hours, earthquakes, tsunami, earthquake early warnings, the weather forecast for a week, heat stroke alerts, volcanoes, typhoons, river floods, the state of alert for a megaquake (南海トラフ地震臨時情報 and 北海道・三陸沖後発地震注意情報) and news flashes for the region set under **Settings → Weather → Region**. When an important report arrives on the standby screen, a chime plays, the call screen opens with the report, and Muse explains it. Earthquakes and news flashes show [their card](#cards-on-the-standby-screen) instead. In a call you can ask for it, for example "show me the disaster information", "show the weather" or "were there any earthquakes this week?". The portal has everything on one screen. A megaquake alert, river floods and typhoons appear at the top only while there are any. Touch a field to open its screen. The arrow at the upper left of each screen leads to the portal, even if the screen opened by voice or by itself. The earthquake screen has the last 10 earthquakes: the arrows at its lower edge go through them, and in a call you can ask for any of them, for example "show me the third last earthquake".

The reports come from [AXIS](https://axis.prioris.jp/), a free beta service for private use. **Do not rely on this device alone.** AXIS can stop or be late, so keep the alerts of your phone on. The report of an earthquake appears about two minutes after the shaking, first without the epicenter. By itself it shows its card only from the intensity set under **Settings → Weather → Earthquake report from intensity** (1 to 6弱, 3 by default). In night mode nothing appears below the intensity of the setting under it (5弱 by default), which is never lower than that for the day. Both are the intensity of your city or ward. The first report has only the strongest intensity of a larger area, so it shows the card only from 5弱, and weaker shaking waits for the full report some minutes later.

An earthquake early warning fills the screen with an alarm sound, also during a call. The forecast never opens the screen by itself, and news only shows [its card](#cards-on-the-standby-screen). Nothing else interrupts a call: other reports wait for its end, unless you ask for them. **Settings → Weather** has the lowest intensity for the early warning (2 to 6弱, 4 by default) and a switch for its sound. The early warnings of AXIS are experimental and can come after the shaking. AXIS names areas only from intensity 4, so for 2 and 3 the device judges by the strongest intensity and a rough distance from the epicenter.

The sounds come from the emergency alerts of Android. Early warnings, tsunami warnings, and weather warnings of level 4 or more use the volume of alarms. Weaker warnings and reports have a shorter chime. To use another sound for the early warning, copy it to the device as `alarm.ogg`, `alarm.mp3` or `alarm.wav` (at most 10 seconds are played), and delete the file to return:

```powershell
adb push alarm.ogg /sdcard/Android/data/jp.nuits.echomuse/files/alarm.ogg
```

1. [Sign up for AXIS](https://axis.prioris.jp/accounts/signup/) with GitHub. Each user needs an account of their own.
2. Choose the channels `jmx-meteorology`, `jmx-seismology`, `jmx-volcanology`, `eew` and `breaking-news`. Others are ignored. `eew` and `breaking-news` are experimental. After a change of the channels, a new token is needed.
3. Issue an access token and copy it. It is as secret as a password.
4. Connect the device over ADB and run the script. It reads the token from the clipboard:

```powershell
powershell.exe -ExecutionPolicy Bypass -File .\scripts\set-axis-token.ps1
```

`-Status` shows the state of the connection, and so does **Settings → Weather → Disaster information (AXIS)**. The device renews the token in the last week of each month. If it is off all that week, the token expires, and you have to issue a new one. [docs/axis.md](docs/axis.md) has the details.

"Show me the rain radar" (雨雲レーダーを見せて, 雨雲を見せて or レーダーを見せて) in a call opens a map of the rain within about 80 km, with the next hour for the city of the region. Touch **In 30 min** or **In 1 hour** for the maps of the forecast, or one of the seven colored fields above them for the map of that time. The portal has a field with the rain of the next hour, too. The radar needs the region, but not AXIS: the device reads the [radar of the Japan Meteorological Agency](https://www.jma.go.jp/bosai/nowc/) when you ask or for the [standby cards](#cards-on-the-standby-screen), and draws it itself. The radar does not tell snow from rain.

To try the screens, made-up reports can be sent over ADB, each marked as a sample:

```powershell
adb shell am broadcast -n jp.nuits.echomuse/.service.AdminCommandReceiver -a jp.nuits.echomuse.ACTION_PREVIEW_UI --es mode disaster_warning
```

Other values of `mode` are `disaster_danger`, `disaster_early_warning`, `disaster_early_quake`, `disaster_quake`, `disaster_strong_quake`, `disaster_tsunami`, `disaster_tornado`, `disaster_outlook`, `disaster_forecast`, `disaster_volcano`, `disaster_news`, `disaster_news_arrival` (as if a news flash had just arrived: its card comes by itself, and a call starts if calls by itself are on and the room was quiet for the time in the settings), `disaster_great_quake`, `disaster_river`, `disaster_typhoon`, `disaster_heat`, `disaster_long_shaking`, `disaster_rain`, `disaster_history` (stores six older earthquakes without opening the screen), `disaster_portal`, and `disaster_clear` (deletes all samples and closes a card that came by itself). `rain` opens the real rain radar without a call. [docs/muse-protocol-scope.md](docs/muse-protocol-scope.md#disaster-information-echo_musedisastershow-echo_musedisasterhistory-echo_museweathershow-echo_musenewsshow) describes when the screen opens and how reports are stored. `disaster_quake` (3) and `disaster_strong_quake` (5弱) arrive in the same way as the news, if the intensity reaches your setting.

## Bluetooth music on the standby screen

While a phone plays music through the device over Bluetooth, the standby screen shows the title and artist with buttons for previous, play or pause, and next. A bar shows how far the track has played if the phone sends the position and the length; it cannot be dragged. The card disappears 2 minutes after the music is paused. It also disappears 2 seconds after the connection for music has ended, even if the phone stays connected for calls, and comes back once music sounds on the device again. The card appears about a second after the music starts to sound on the device. It stays away while a connected phone plays on its own speaker or elsewhere, and while a phone that has not played through the device yet is paused, because the phone may still name a very old track. If you pause the music on the device and then change only the output on the phone, the card stays for those 2 minutes, because the phone does not report the change. Muse is asked to prefer this music over Spotify, unless you name Spotify or a particular song. You can also ask Muse to pause, resume, skip, go back, or name the song, even after the card has disappeared. Choosing a particular song is not possible. No permission is needed. It relies on the Bluetooth app of LineageOS, and the phone decides which information it sends.

While the music plays, the thin ring around the avatar lights up with the loudness of the music. In silence, it looks the same as without music. The app measures the sound of the whole device for this, only while the standby screen shows the ring, and with the microphone permission that it already has. It does not store the sound. A notice or a connection problem takes the place of this effect.

The album cover appears to the left of the title when the phone sends one. LineageOS does not receive covers by default. [docs/bluetooth-cover-art.md](docs/bluetooth-cover-art.md) (Japanese) explains how to turn on receiving with a small overlay APK, which needs root. Without it, the card shows the title and artist only.

## Phone calls of the iPhone (trial)

With an iPhone connected over Bluetooth, new notifications of the iPhone show in the lower row of the standby screen for 10 to 20 seconds, in front of the notices of Muse. A short, soft sound plays once as they appear, but not in night mode. They do not show in the settings or during a call. Turn on "Share System Notifications" for this device in the Bluetooth settings of the iPhone. The texts are not stored. After the sound, the voice of Muse reads the app, the sender and up to 100 characters of the message aloud. It does so only while a message from Muse would start a call by itself: not with sound in the room, music, or a muted microphone. If you turn those calls off, nothing is read either. For this, the device sends the text to a small program on the VM of Muse ([scripts/notice-voice/server.py](scripts/notice-voice/server.py)), which you have to install once. Muse itself does not answer, and nothing appears in the chat. The device keeps up to 100 of these recordings for when the same text comes again. Turn it off with "Read notifications aloud" in the settings; the texts then stay on the device. "Notification voice volume" sets how loud it is, as a percentage of the volume of Echo Muse from 0% to 200%, but never above 100% of that volume. At 0%, nothing is read. "Notifications by app" chooses for each app whether to read its notifications aloud, only show them, or ignore them. The list grows as notifications arrive. Muse's own app is ignored at first, because the device shows most of its notices itself.

The icon of the app stands beside each notification and in the list of the apps. The iPhone does not pass icons on, so the device reads each one once from the [App Store](https://performance-partners.apple.com/search-api) and keeps it. Apple thereby learns the ID of the app, such as `jp.naver.line`, but nothing of the notification. An app that the App Store does not have gets a bell, and the device asks for it again after 30 days. "Clear list" also removes the icons.

The device can also copy the contacts and call history of the iPhone and receive its messages, and take its calls hands-free. On the 2nd generation (`cronos`), the contacts, the call history and the sound of a call were tried on a device; receiving messages and answering an incoming call were not yet. On the 1st generation (`checkers`), nothing was tried, and the setup only goes on with `-Untested`. They need root and change the Bluetooth of LineageOS, so they are off until you set them up. [docs/phone-calls.md](docs/phone-calls.md) (Japanese) explains how to set it up and how to undo it. Muse does not listen while the iPhone rings or is in a call. Do not rely on it for emergency calls.

## Choosing and adding wake words

Choose the wake word in **Settings → Wake word**. "Hey Muse" is always in the list. This fork also includes "もしもし、もふこ" and uses it until you choose another one. Each wake word keeps its own sensitivity.

To add one, create a folder and rebuild the app. No code changes are needed.

```text
app/src/main/assets/wakewords/
`-- moshimoshi-mofuko/
    |-- wakeword.json
    `-- model.onnx
```

```json
{
  "name": "もしもし、もふこ",
  "model": "model.onnx",
  "threshold": 0.5
}
```

- The folder name identifies the saved choice and sensitivity, so do not rename it later. Use lowercase letters, digits, and hyphens. `hey-muse` is reserved.
- `name` is shown on the screen, `model` is the ONNX file in the same folder, and `threshold` (0.10 to 0.90, 0.5 if omitted) is the initial threshold.
- The model must be a **standard** model from [LiveKit WakeWord](https://github.com/livekit/livekit-wakeword) 2.x. Other ONNX models do not work.
- `:app:testDebugUnitTest` loads every added model and fails if a config or model cannot be used.

Settings used for training are in `training/`. "もしもし、もふこ" was trained with livekit-wakeword 2.2.0 on Colab. To retrain it, copy `training/moshimoshi-mofuko.yaml` to your working folder as `もしもし_もふこ.yaml`, then run `livekit-wakeword setup` and `livekit-wakeword train` there with `--wakeword "もしもし、もふこ"`. Training is not deterministic, so check detection on the device again.

## Calling in a specific side chat

Conversations initially take place in the main chat. When you want to keep a topic separate, say something like "Create a side chat called Living Room, and let's talk there from next time" during a call. You do not need to find or enter an ID.

1. Tell Muse the name you want and that you want to switch. When you approve sending the first message, "This chat will be used for Echo Muse conversations." is sent to the new chat. If creation cannot be confirmed, the selection stays unchanged and the message is not resent automatically.
2. The current call continues as is. End it, then start the next call with "Hey Muse" or by tapping the screen to connect to the selected chat destination. This applies to both voice and video calls. Earlier conversations are not copied.
3. You can ask "Which chat are we using now, and which is next?", "List the chat destinations", or "Go back to Main from the next call". You can also switch from **Chat destination** in Settings. To create a chat on the screen, tap **+ New**, enter a local name, and tap **Create & Switch**.

The local name is used only on this device and is separate from the title in Muse. Choose a unique name of 1–32 characters. The list shows "Main" and the chat destinations created on this device during the current pairing. Your selection is kept when the app restarts, but is not carried over to a different pairing.

### If you cannot change the chat destination by voice

"Hey Muse" and tapping the screen use the same silence timer. To pick up quiet speech after the wake word as well, the app does not use the SDK's separate 5-second false-wake check. If there is no speech or response, the call ends 5 seconds after the ready sound, and the last 3 seconds are counted down on the screen. After the first words, it ends after 15 seconds of silence, or 30 seconds if Muse asked something. If photos or cards of Muse still follow one another by then, this time starts only after the last one has been shown for 8 seconds. In Settings, "Keep the mic closed during a reply" keeps it closed between the sentences of Muse in voice calls, and "Pause the wake word during sounds" does not listen for the wake word during `sound.play` and the sound that ends a call. Both are off at first. A call ends after 15 minutes at the latest, even in the middle of a conversation. In Settings, you can change this to 5, 10, 30 or 60 minutes, which applies from the next call on. The call screen shows how long you have been talking and the limit, such as `12:34 / 15:00`. The time turns orange after 90% of the limit and red after 95%, which is at 13:30 and 14:15 with 15 minutes. It is not known whether the server allows calls of more than 15 minutes. The time of day and the date are at the upper left, and stay there while a picture or a card is on the screen.

If you turn off the microphone with the button on top of the device during a call, the call goes on. While Muse waits for you, the screen says that the microphone is off, with a gray ring, and the call ends after about 2 minutes instead of 15 seconds. Turn the microphone on again to go on talking.

In **Settings → Wake word**, open the sensitivity screen and start a three-second test. Say the wake word once. The device keeps the audio local and pauses wake calls while this screen is open. For "Hey Muse", the score is the highest eligible five-inference average, and it must exceed the threshold to trigger a call. The raw peak alone cannot predict detection. For added wake words, the score is the highest 80 ms model score, and it must reach the threshold. Lowering the threshold makes detection easier and may cause accidental calls. While a sound goes on in the room, such as a video ([the level is a setting](#messages-from-muse-in-a-quiet-room)), the device adds 0.10 to the threshold, for example 0.60 instead of 0.50, whatever you have set. The row in the settings then shows it. The test uses the threshold on the screen. Retest after adjusting, then save to keep the setting across restarts or go back to discard it.

You can view the 200 most recent diagnostic entries from a PC connected over USB. They are held in the app's memory and disappear when the process ends. Times are in UTC. You can also ask Muse why the device did or did not do something: it can read a [part of these records](docs/muse-protocol-scope.md#reading-the-operation-log-echo_muselogread).

```powershell
adb shell dumpsys activity service jp.nuits.echomuse/.service.EchoMuseService
```

To watch entries as you use the device, run `adb logcat -T 1 -s EchoMuseChat:I` and press Ctrl+C to stop.

- `call wake` means a call started by the wake word, and `call manual` means one started by a tap or an admin command. `call idle_timeout` indicates the silence timer, `call overall_timeout` indicates the time limit of a call, and `call remote_stop` indicates a stop instruction from Muse.
- `control registered` means that control connection registration is complete. For chat destination and volume operations, `received` means the request was received, `started` means execution began after argument validation, and `ok` means processing succeeded on the device. If `invalid_params` appears before `started`, the SDK rejected the arguments. `echo_muse.chat.create confirmation_required` means creation was not attempted because approval to send the first message was not specified.
- Lines with `audio gap` appear when Muse's voice ran out during a call. In a video call, long `noAudio` and `noVideo` values together point to the network, and a long `decode` or `timer` value points to a busy device. `audio end` closes each call. These lines use local time.
- These diagnostics do not record conversation content, local names, IDs, credentials, or operation arguments. Chat destination changes made from the Settings screen are not included in the voice operation entries.

### Recording the screen with sound (admin use)

`adb shell screenrecord` records the screen without sound. This script also has Echo Muse record the sound, and makes one MP4 of both on the PC. Nothing has to be touched on the device. The PC needs [ffmpeg](https://ffmpeg.org/):

```powershell
powershell.exe -ExecutionPolicy Bypass -File .\scripts\record-screen.ps1 -Out talk.mp4
```

- Press Enter to stop. A recording ends after 3 minutes at the latest, the limit of `screenrecord` on Android 11. `-Seconds 30` sets a shorter time.
- The left channel is the microphone as the app hears it. The script measures each recording and makes it as loud as the right channel, at most 30 dB louder, so noises of the room grow as well. It also moves the microphone 114 ms earlier, the delay measured on the Echo Show 5 (2nd generation); `-MicLate` changes that. On the Echo Show 5 (2nd generation) hardly anything of Muse's voice from the speaker is in it. The right channel has Muse's voice and the sounds of the app, always at full level. Music from a phone, the sounds of disaster alerts other than the alarm of the app itself, and anything else that the app does not make itself are only on the left.
- The sound of a phone call is not recorded, but the picture shows the name or number of the caller.
- Only adb can start it: the command needs `android.permission.DUMP`, which other apps do not get. The device does not show that it records.
- The sound is kept on the device until the script has copied it. If that fails, it is deleted 10 minutes after the longest recording, or when the app starts again.

### Specifying a chat for a single call (admin use)

To start a call by directly specifying an existing chat's ID, replace `SIDE_CHAT_ID` below. Whether the call uses voice or video follows the app settings.

```powershell
adb shell am broadcast -n jp.nuits.echomuse/.service.AdminCommandReceiver -a jp.nuits.echomuse.ACTION_START_CALL --es thread_id SIDE_CHAT_ID
```

- The ID applies to one call only and is not carried over to the next. If you specify an empty string, no call is made. Admin operations require the existing `android.permission.DUMP` permission.
- Once the start request has been sent, the call is not retried even if there is no ready response. If the end of the call cannot be confirmed, wake-word listening is paused and only the end notification is resent, using the same pairing and VM. If the end still cannot be confirmed and listening does not resume, make sure the call has ended and then re-enable the wake word.
- To test this, ask a question in the target chat, start the call, and ask a follow-up question in the same chat afterward. Also check that nothing has leaked into the main chat or other chats. A successful call command only means that the start request was accepted. Confirm the connection and chat destination on the device.

## Messages from Muse in a quiet room

A message that Muse sends on its own, such as a reminder, comes with a chime and stays on the standby screen. If the room was quiet for the 30 seconds before it arrived (**Settings → Conversation → Quiet time before a call**, 15 to 120 seconds), Echo Muse instead goes from the chime straight to a call, and Muse reads the message aloud and shows its pictures or the disaster information it is about. After each message Muse asks you to say "お知らせ分かった". If you agree in any words, the message is marked as read and the next one follows. If the message offers options, Muse asks which one you pick instead, and any pick marks it as read. After the last one you can go on talking. If you refuse or do not answer, the call ends, and the message appears on the standby screen as unread.

Touch the message to read all of it in the place of a card, also while the cards are off. **<** and **>** lead to the earlier and later messages, and **OK** (確認) marks the shown one as read and goes on to the next. Back returns to the card or plain standby screen from before the message, which then stays for the time of **Change every**. 30 seconds without a touch lead to the next card or the plain standby screen. The message stays unread in both cases. The time is longer with a long **Change every** or a long message.

- In night mode the device stays silent, and while music plays over Bluetooth there is only the chime.
- The device compares the level of its microphone with that of speech. Noises of up to a second, such as a door, do not count unless they add up to more than 2 seconds. A lower sound that goes on, such as a video, keeps it from starting a call. **Settings → Conversation → No calls from this sound** sets how loud that has to be and shows the level now. It does not keep the sound. While the microphone is muted, it starts no call.
- The speech bubble on the standby screen is mint while a message would start a call, and gray while something prevents that, such as night mode, music or sound in the room.
- The speech bubble button, left of the moon or, beside a card, at the avatar, turns this off, together with the calls for disaster information. The messages, the reports and their sounds stay, and so does the earthquake early warning. **Settings → Conversation → Start calls for messages, news and disasters** is the same switch, and you can also ask Muse to turn it on or off. [docs/muse-protocol-scope.md](docs/muse-protocol-scope.md#messages-that-muse-starts) has the details.

## Going on with a talk from the phone

Say "続きは Echo で" to Muse on the phone. Muse hands the gist of the talk over, and the standby screen shows a card. Tap it, and Muse goes on with the talk in a new call. The call on the phone does not move, so end it yourself. This is a prototype, see [docs/muse-protocol-scope.md](docs/muse-protocol-scope.md#going-on-with-a-talk-from-the-phone-echo_musetalkhand_over-echo_musetalkread).

## Return from the settings

The settings and the screens that they open go back to the standby screen 2 minutes after the last touch. A new sensitivity of the wake word that you have not saved is dropped. The time does not run during a test of the wake word, while you enter the name of a chat, or while a screen of Android is in front.

## Automatic night mode

Turn on **Settings → Display → Night mode when the room is dark** to dim the screen from the ambient light sensor. It is off by default and unavailable on devices without a light sensor.

- Night mode starts after about 10 seconds at a light sensor value of 5 or less and ends after about 3 seconds at 15 or more. Values in between keep the current mode.
- The moon button on the standby screen still works. Your choice stays until the room next changes between dark and light.
- The screen returns to normal brightness during calls, as it does with manual night mode.

## Controlling volume, brightness, and music apps

Make these requests while Echo Muse is displayed on the screen. If Android settings open the first time you use a feature, review the required permission, allow it for Echo Muse, and use Back to return to the app **within 2 minutes**. The pending action runs once and its result appears on the screen. If you return without granting permission, the action is canceled.

| Example request | Required setting |
| --- | --- |
| "Set the volume to 30%", "A little louder" | No additional permission is required. |
| "Set the screen brightness to 40%" | Allow "Modify system settings". Brightness for the entire device switches to manual. |
| "Stop the music", "Next song", "What song is this?" | None for a phone connected over Bluetooth. For a music app on the device, allow "Notification access" when asked while it plays; the app needs a playback session. If both are there, the one that is playing is controlled, and otherwise the phone. Echo Muse does not read or send notification content. |

The volume of Echo Muse is how loud Muse's voice, notices and chimes are, in and out of a call. It changes only on the Echo, with the volume keys while Echo Muse is on the screen and with "Set the volume to 30%". Muse can read it, so "a little louder" starts from the volume you chose. The sound of a phone over Bluetooth, mostly music, follows it and becomes quieter during a call, also when it starts during the call. The phone changes only its own sound. Under **Settings → Conversation**, **Bluetooth volume** (10% to 100%, 100% at first) evens out music that sounds louder than Muse, and **Bluetooth volume in calls** sets how much of its volume the music keeps during a call, 25% at first. iPhone hands-free calls have a volume of their own. If `scripts/setup-phone-calls.ps1 -Calls` changed the seventh byte of the Bluetooth library ([docs/phone-calls.md](docs/phone-calls.md#7-つ目のバイト-iphone-の音量を-iphone-の側で効かせる), in Japanese), the app notices it at its start. The iPhone then lowers its sound before sending it, so lower it on the phone to make only the phone quieter, and the volume keys change the volume of Echo Muse also while another screen is in front. Without that byte, after an update the first change on the phone can make the music quieter than before. [docs/volume.md](docs/volume.md) (in Japanese) shows in a diagram which volume each sound goes through.

After you return from settings, the result is shown on the device. For details, see [Permissions and Gadget SDK findings](docs/muse-protocol-scope.md#permissions-required-for-actions-and-responses-to-muse).

## Sound when the app starts

After the app starts, a chord that swells tells that Echo Muse listens for the wake word. If the wake word or the microphone is off, it sounds as soon as the standby screen is ready. It has the volume of the other chimes. It does not sound when you switch screens or return from the settings.

It stays silent in night mode, in a dark room with automatic night mode on, during a call, while a warning, a picture or another chime has the attention, within 3 minutes after it last sounded, and if the device is not ready within a minute. A call or another chime that begins cuts it short. The line `app.start_sound` in the output of `dumpsys activity service jp.nuits.echomuse/.service.EchoMuseService` tells what happened.

The screen is black until the sound begins and then fades in with it. When the sound stays silent, for example in night mode, the screen fades in at the same moment without it. It appears earlier if the setup is not finished, if a call or a warning needs it, or when you touch it, and after 30 seconds at the latest. The line `app.start_screen` tells why.

## When Muse is suspended

If "Muse is suspended" appears, open [muse.ai](https://muse.ai/) on your phone or PC and sign in with the account you used for pairing. Echo Muse reconnects automatically once the VM resumes.

After reconnecting, the message disappears and the device returns to the standby screen. The inability of a gadget to resume the VM on its own has also been reported in [Muse Gadget SDK issue #701](https://github.com/meta/muse-gadget-sdk/issues/701).

## Radio regulations and operational notes

- When LineageOS is installed, `ro.boot.wificountrycode=JP` is set in `/system/vendor/build.prop` so that the device operates with `Wifi Country Code = JP`.
- Do not use the device's Wi-Fi tethering (SoftAP) feature, to avoid violating restrictions on outdoor and access point use in the 5 GHz band.

## License

The code in this repository is released under the [MIT License](LICENSE). For copyright notices and license terms covering the native libraries included via [`muse-gadget-android`](https://github.com/nuitsjp/muse-gadget-android) and other dependencies, see [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
