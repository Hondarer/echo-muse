# Receiving disaster information through AXIS

[AXIS](https://axis.prioris.jp/) delivers reports from the Japan Meteorological Agency (JMA) and other sources over a WebSocket connection. The implementation spans [AxisLink.kt](../app/src/main/java/jp/nuits/echomuse/service/AxisLink.kt) (connection and token management), [DisasterFeed.kt](../app/src/main/java/jp/nuits/echomuse/service/DisasterFeed.kt) (active alerts and state), and [JmaReports.kt](../app/src/main/java/jp/nuits/echomuse/service/JmaReports.kt) (report parsing).

## AXIS usage rules

Reviewed on 2026-12-28 from the [subscribing](https://axis.prioris.jp/docs/stream/subscriber/), [authentication](https://axis.prioris.jp/docs/authentication/), and [signing up](https://axis.prioris.jp/accounts/signup/) pages. Violating these rules can result in account suspension, in some cases automatically.

- The data is strictly for private use, experiments, and research. Redistribution, copying elsewhere, and commercial use are prohibited.
- One account per person, with at most 2 concurrent connections.
- Endless reconnection loops are prohibited. The backoff interval must increase after each failure.
- The token renewal API must not be polled. Requests made while the token still has 7 days or more of validity are prohibited.
- If software that connects to AXIS is distributed, each user must obtain and use their own account.

## Token

- The token is a JWT. Its payload (user name, channels, and expiration) is only encoded, not encrypted, so it must never appear in a chat, a log, or the repository.
- It is sent as an `Authorization: Bearer` header when querying servers, connecting, and renewing.
- It remains valid until the end of the month. During the last 7 days, `https://axis.prioris.jp/api/token/refresh/` returns a token for the next month. It may also return the current token (`not due for refresh yet`, or when no contract exists for the next month), so only the expiration claim inside the token indicates whether it was renewed. An expired contract returns HTTP status 402.
- An expired token cannot be renewed; the user must issue a new one on the website. The same applies after changing subscribed channels, since they are embedded in the token.

## Device behavior

- The device requests token renewal at most once per day, and only when less than 7 days (minus 1 hour) remain. The last attempt timestamp persists across restarts. A renewed token does not interrupt the active connection.
- After a dropped connection, the device waits 5 seconds and doubles the interval after each failure, up to 30 minutes, plus random jitter. The backoff resets only after a connection lasts at least 10 minutes, and the state persists across restarts so that app crashes cannot trigger rapid reconnect loops. After `Connection limit exceeded`, it waits at least 10 minutes; after an authorization refusal (401, 402, or 403), it waits 6 hours or until a new token is configured.
- A WebSocket ping every 60 seconds keeps the connection alive.
- The token is stored in the app's private storage and sent only over TLS to `axis.prioris.jp` and the servers it specifies. Configure it with `scripts/set-axis-token.ps1`.
- Connection status is displayed in the settings. `scripts/set-axis-token.ps1 -Status` also shows message counts by type.

## Reports

- `jmx-meteorology`: warnings in the May 2026 format, titled `気象警報・注意報（Ｒ０６）（...）` (VPWW55 and later). Each hazard type is sent as a separate report, and the device combines the latest reports for the region's primary subdivision area (一次細分区域). If AXIS provides only the legacy format, the device reads the new reports from the JMA feeds instead.
- `jmx-seismology`: `震源・震度に関する情報` (VXSE53). The regional intensity is the maximum across the warning area, not just the city. The quick report (`震度速報`, VXSE51) arrives first, has no epicenter, and lists only areas with intensity 3 or higher. The subsequent report replaces it without triggering a new notification. Withdrawn (`取消`) reports are also removed from the screen.
- `jmx-seismology`: tsunami warnings (`津波警報・注意報・予報`, VTSE41) and tsunami information (`津波情報`, VTSE51). Both contain the complete list of coasts, so the latest report takes precedence. Nearby coasts are determined by distance from the city, because JMA does not provide a city-to-coast mapping table.
- `eew`: earthquake early warnings in AXIS JSON format, implemented in [EarlyWarnings.kt](../app/src/main/java/jp/nuits/echomuse/service/EarlyWarnings.kt). `Forecast` lists only areas with intensity 4 or higher; below that, the device uses the maximum intensity if the epicenter falls within an approximate radius scaled by magnitude. Drills and warnings older than one minute are discarded. AXIS marks this channel as experimental. Early warnings are not persisted.
- Reports with a status other than `通常` are treated as drills or tests and discarded.
- `jmx-meteorology` also carries dashboard reports, handled in [DashboardReports.kt](../app/src/main/java/jp/nuits/echomuse/service/DashboardReports.kt):
  - Upcoming hours (`気象警報・注意報時系列情報`, VPWP50) for the configured city. Because each prefecture's report exceeds 1 MB, only the configured region's report is parsed as a stream retaining that city. If JMA splits a city and the target part is ambiguous, the higher severity level is used.
  - Forecasts: today through the day after tomorrow (VPFD51), weekly (VPFW50), warning probabilities (VPFD61 and VPFW60), and two-week temperatures (VPCK70), combined into a single screen. Because JMA omits temperatures for parts of the day that have already passed, those values are supplemented from Open-Meteo.
  - Text advisories: `竜巻注意情報` (VPHW51) and `府県気象防災速報` (VPBS50, such as `線状降水帯` and `記録的短時間大雨`).
- Infrequent reports are parsed by [HazardReports.kt](../app/src/main/java/jp/nuits/echomuse/service/HazardReports.kt). They were implemented and tested against JMA's [sample XMLs](https://xml.kishou.go.jp/tec_material.html); delivery via AXIS is not yet confirmed because none were issued during testing:
  - `jmx-seismology`: `南海トラフ地震臨時情報` (VYSE50), its follow-up explanations (VYSE51 and VYSE52), `北海道・三陸沖後発地震注意情報` (VYSE60), and long-period ground motion reports (VXSE62), which are linked to earthquakes by `EventID`.
  - `jmx-meteorology`: typhoons (VPTW60 to VPTW65, one report per typhoon) and storm-wind probabilities (VPTA50 to VPTA55). Because the latter approaches 2 MB, it is streamed to retain only the city's area (`市町村等をまとめた地域`, the last column of `cities.tsv`). Closest-approach time is calculated from the centers of the forecast circles.
  - `jmx-meteorology`: major river flood forecasts (`指定河川洪水予報`, VXKO50 to VXKO89) for the region's prefecture. A river is considered nearby if the report lists the city among flood-prone municipalities; short-form reports omit city lists and are therefore not treated as nearby.
  - `jmx-meteorology`: `熱中症警戒アラート` (VPFT50), where only the title identifies the prefecture.
- `jmx-volcanology`: warnings and alert levels (VFVO50), eruptions (VFVO52 and `噴火速報` VFVO56), and ash fall (VFVO53 to VFVO55, titled `降灰予報` or `火山灰予報`). A volcano is considered nearby if the report names the city or if it is within 50 km. The volcano card map frames both the user's location and the volcano regardless of distance; earthquake and early-warning maps do the same with the epicenter. The early-warning map uses the same zoom margin as the volcano map and the gray palette of the other cards.
- `breaking-news`: timestamp, headline, and body of news flashes, retained for one day. AXIS marks this channel as experimental.
- Unhandled report types are discarded by their code in `uuid_` before JSON parsing, as are dashboard reports for other prefectures.
- `quake-one` messages are counted and discarded.
- AXIS does not replay alerts that are already in effect. After connecting or changing the region, the device therefore fetches JMA's public [XML feeds](https://xml.kishou.go.jp/) (covering roughly one week) for the region and up to 5 surrounding offices, at most once every 10 minutes. Because the warning feed is several megabytes, it is streamed line by line. Forecasts are loaded from the regular-report feed, and active volcano alerts from the [JMA volcano website](https://www.jma.go.jp/bosai/volcano/), as many were issued years ago. Infrequent reports are extracted from the same feeds in a single pass. No equivalent backfill source exists for breaking news. Until the initial feed load finishes, no warnings are shown because the state is incomplete.

## Rain radar

The rain radar does not come through AXIS. The device fetches map tiles backing JMA's [雨雲の動き](https://www.jma.go.jp/bosai/nowc/) (High-Resolution Precipitation Nowcast), verified on 2026-12-29:

- `https://www.jma.go.jp/bosai/jmatile/data/nowc/targetTimes_N2.json` lists forecasts for the next hour. Each entry contains the observation time (`basetime`) and forecast time (`validtime`), both in UTC. A new entry is published every 5 minutes.
- `.../nowc/{basetime}/none/{validtime}/surf/hrpns/{z}/{x}/{y}.png` returns a 256 px tile. Observation tiles use the same timestamp for both fields. Only zoom levels 4, 6, 8, and 10 contain precipitation data; other zoom levels return HTTP 200 with an empty tile, which appears dry. Unknown timestamps return HTTP 404.
- Tile colors represent precipitation rates of `< 1`, `1`, `5`, `10`, `20`, `30`, `50`, and `≥ 80` mm/h. Dry pixels are transparent.
- Because this interface is undocumented and subject to change without notice, the device minimizes requests: it fetches only tiles around the user (at most 32 files) and caches them for 5 minutes. Maps for 10, 20, 40, and 50 minutes ahead (at most 9 files each) are fetched in the background once the user opens or touches the radar.
- Touch interactions never block on network fetches: cached maps remain usable for up to 30 minutes with their original timestamps shown, and newer maps replace them in place. Land and border layers are bundled in the app rather than fetched over the network, and are rendered once per location. Timing is logged as `rain shown` (touch to display), `rain received` and `rain map_received` (fetch completion), and `rain updated` (in-place refresh). The portal requires only the single tile covering the city for each timestamp (8 files).
- Without [standby cards](muse-protocol-scope.md#standby-cards), the device fetches radar data only on demand. When the portal or rain card is enabled, it fetches the 8 tiles every 30 minutes. While rain is occurring or forecast in the city within the next hour, it fetches every 10 minutes (including map tiles if the rain card is enabled). After a failure, it backs off for 10 minutes. Background fetches for cards are suppressed in night mode, during calls, or when no region is set. These rules are implemented in [RainWatch.kt](../app/src/main/java/jp/nuits/echomuse/service/RainWatch.kt).
- JMA's [terms of use](https://www.jma.go.jp/jma/kishou/info/coment.html) require citing the source and noting modifications, which the rendered map includes.
