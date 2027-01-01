# Receiving disaster information through AXIS

[AXIS](https://axis.prioris.jp/) sends the reports of the Japan Meteorological Agency (JMA) and others over a WebSocket. The implementation is in [AxisLink.kt](../app/src/main/java/jp/nuits/echomuse/service/AxisLink.kt) (connection and token), [DisasterFeed.kt](../app/src/main/java/jp/nuits/echomuse/service/DisasterFeed.kt) (what is in force) and [JmaReports.kt](../app/src/main/java/jp/nuits/echomuse/service/JmaReports.kt) (format of the reports).

## Rules of AXIS

Read on 2026-12-28 from the pages on [subscribing](https://axis.prioris.jp/docs/stream/subscriber/), [authentication](https://axis.prioris.jp/docs/authentication/) and [signing up](https://axis.prioris.jp/accounts/signup/). Breaking them can block the account, partly automatically.

- The data is for private use, experiments and research. Passing it on, copying it elsewhere and commercial use are forbidden.
- One account per person, and at most 2 connections at a time.
- Endless reconnecting is forbidden. The wait has to grow with each failure.
- The token renewal API must not be polled. Calls while the token is valid for 7 days or more are forbidden.
- If software that connects to AXIS is distributed, each of its users needs an account of their own.

## Token

- The token is a JWT. Its contents (user name, channels, expiry) are only encoded, not encrypted, so it must not appear in a chat, a log or the repository.
- It is sent as `Authorization: Bearer` when asking for the servers, connecting and renewing.
- It is valid until the end of a month. In the last 7 days, `https://axis.prioris.jp/api/token/refresh/` returns one for the next month. It can also return the present token (`not due for refresh yet`, or no contract for the next month), so only the expiry inside the token tells whether it is new. An expired contract gives status 402.
- An expired token cannot be renewed. The user has to issue a new one on the website. The same is true after a change of the channels, which are part of the token.

## What the device does

- It asks for the renewal at most once a day, and only when less than 7 days (minus 1 hour) are left. The time is kept over a restart. A renewed token does not interrupt the connection.
- After a lost connection it waits 5 seconds, then twice as long after each failure, up to 30 minutes, plus a random part. The waits begin anew only after a connection that lasted 10 minutes, and are kept over a restart, so that a crash of the app cannot cause a series of connections. After `Connection limit exceeded` it waits at least 10 minutes, and after a refusal (401, 402, 403) 6 hours or until a new token is set.
- A WebSocket ping every 60 seconds keeps the connection open.
- The token is stored in the private files of the app and sent only to `axis.prioris.jp` and the servers it names, over TLS. It is set with `scripts/set-axis-token.ps1`.
- The state is shown in the settings. `scripts/set-axis-token.ps1 -Status` also gives the number of messages by kind.

## Reports

- `jmx-meteorology`: the warnings in the format of May 2026, titled `気象警報・注意報（Ｒ０６）（...）` (VPWW55 and later). There is one report for each kind of danger, and the device combines the last ones for the area of the region (一次細分区域). If AXIS has only the old format, the device reads the new reports from the feeds of JMA instead.
- `jmx-seismology`: `震源・震度に関する情報` (VXSE53). The intensity of the region is the strongest in the area that the warnings use, not only in the city. The quick report (震度速報, VXSE51) comes first, has no epicenter and names only areas with intensity 3 or more. The later report replaces it without a new notice. A report that is withdrawn (取消) is taken back on the screen, too.
- `jmx-seismology`: tsunami warnings (津波警報・注意報・予報, VTSE41) and information (津波情報, VTSE51). Both contain the whole list of coasts, so the last one counts. The coasts near the user are found by the distance from the city, because JMA has no table from cities to coasts.
- `eew`: earthquake early warnings, in the JSON of AXIS. The code is in [EarlyWarnings.kt](../app/src/main/java/jp/nuits/echomuse/service/EarlyWarnings.kt). `Forecast` lists only areas with intensity 4 or more. Below that, the device uses the strongest intensity, if the epicenter is within a rough reach that grows with the magnitude. Trainings, and warnings reported more than a minute ago, are dropped. AXIS calls this channel experimental. The warnings are not stored.
- Reports with a status other than `通常` are drills or tests and are dropped.
- `jmx-meteorology` also has the reports of the dashboard. Their code is in [DashboardReports.kt](../app/src/main/java/jp/nuits/echomuse/service/DashboardReports.kt):
  - The coming hours (`気象警報・注意報時系列情報`, VPWP50), for the city. It has more than 1 MB for each prefecture, so only the one of the region is read, as a stream that keeps one city. If the agency divides a city and it is not known which part is meant, the stronger level counts.
  - The forecast: today to the day after tomorrow (VPFD51), the week (VPFW50), possible warnings (VPFD61 and VPFW60), and the temperature for two weeks (VPCK70). They become one screen. The agency leaves out the temperatures of a day that are over, so those come from Open-Meteo.
  - Reports in words: `竜巻注意情報` (VPHW51) and `府県気象防災速報` (VPBS50, such as 線状降水帯 and 記録的短時間大雨).
- Reports that come only now and then are read by [HazardReports.kt](../app/src/main/java/jp/nuits/echomuse/service/HazardReports.kt). They were written and tested with the [samples](https://xml.kishou.go.jp/tec_material.html) of JMA. It is not confirmed yet that AXIS delivers them, because there were none in the meantime:
  - `jmx-seismology`: 南海トラフ地震臨時情報 (VYSE50), its explanations (VYSE51 and VYSE52), 北海道・三陸沖後発地震注意情報 (VYSE60), and the long-period ground motion of an earthquake (VXSE62), which is matched with the earthquake by its `EventID`.
  - `jmx-meteorology`: typhoons (VPTW60 to VPTW65), one report for each typhoon, and the probability of storm winds (VPTA50 to VPTA55). The latter has almost 2 MB, so it is read as a stream that keeps the area of the city (市町村等をまとめた地域, the last column of `cities.tsv`). The time when a typhoon is nearest is calculated from the middle of the forecast circles.
  - `jmx-meteorology`: floods of the larger rivers (指定河川洪水予報, VXKO50 to VXKO89), for the prefecture of the region. A river is near if the report names the city among those that can be flooded. The short form of the report has no cities, so then it is not near.
  - `jmx-meteorology`: 熱中症警戒アラート (VPFT50). Only its title tells the prefecture.
- `jmx-volcanology`: warnings and levels (VFVO50), eruptions (VFVO52 and 噴火速報 VFVO56) and ash (VFVO53 to VFVO55, called 降灰予報 or 火山灰予報). A volcano is near if the report names the city or it is within 50 km. The map of the volcano card shows both the place of the user and the volcano that the text is about, however far apart they are. The maps of earthquakes and early warnings do the same with the epicenter. The map of an early warning also has the same closeness as that of a volcano, and the gray of the other cards.
- `breaking-news`: the time, the headline and the text of news flashes. They are kept for a day. AXIS calls this channel experimental.
- Reports of other kinds are dropped by their code in `uuid_`, before the JSON is read, and so are those of the dashboard from other prefectures.
- `quake-one` is counted and dropped.
- AXIS does not send what is in force already. So after connecting, and when the region changes, the device reads the public [feeds of JMA](https://xml.kishou.go.jp/) (about a week) for the region and up to 5 offices around, at most every 10 minutes. The feed of warnings has several megabytes, so it is read line by line. The forecast comes from the feed of regular reports, and the volcanoes in force from the [website of the agency](https://www.jma.go.jp/bosai/volcano/), because many were reported years ago. The rarer reports are picked from the same feeds without reading them twice. There is no such source for news. Until then it shows no warnings, because it does not know all of them.

## Rain radar

The rain radar does not come through AXIS. The device reads the tiles behind [雨雲の動き](https://www.jma.go.jp/bosai/nowc/) (高解像度降水ナウキャスト) of the agency, checked on 2026-12-29:

- `https://www.jma.go.jp/bosai/jmatile/data/nowc/targetTimes_N2.json` lists the forecasts for the next hour. Each has the time of the observation it begins with in `basetime`, and its own time in `validtime`, both in UTC. A new one comes every 5 minutes.
- `.../nowc/{basetime}/none/{validtime}/surf/hrpns/{z}/{x}/{y}.png` is a tile of 256 pixels. The observation has the same time twice. Only the zooms 4, 6, 8 and 10 have rain. The others answer with status 200 and an empty tile, which looks like a dry day. An unknown time gives 404.
- The colors stand for less than 1 mm/h, and for 1, 5, 10, 20, 30, 50 and 80 mm/h or more. A pixel without rain is transparent.
- This is not a documented interface and can change without notice, so the device reads little: only the tiles around the user (at most 32 files), and it keeps them for 5 minutes. The maps of 10, 20, 40 and 50 minutes ahead (at most 9 files each) are read in the background once the user has opened the radar or touched it.
- A touch never waits for newer data: the last maps serve for up to 30 minutes, with their own times on the screen, and newer ones replace them in the same picture. The land and the borders come from the app itself, not from the network, and are drawn only once for a place. The log has the times: `rain shown` from the touch to the picture, `rain received` and `rain map_received` for the reading, and `rain updated` for the replacement. The portal needs only the tile of the city for each time, which is 8 files.
- Without the [standby cards](muse-protocol-scope.md#standby-cards), the device reads the radar only when somebody asks. With the portal or the rain among the cards, it reads the 8 files every 30 minutes. While it rains in the city or is expected to within the hour, it reads every 10 minutes, with the maps if the rain is among the cards. After a failure it waits 10 minutes. It reads nothing for the cards in night mode, during calls, or without a region. The rules are in [RainWatch.kt](../app/src/main/java/jp/nuits/echomuse/service/RainWatch.kt).
- The [terms of use](https://www.jma.go.jp/jma/kishou/info/coment.html) ask to name the source and that it was changed, which the map does.
