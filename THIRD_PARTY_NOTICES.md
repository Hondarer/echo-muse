# Third-Party Notices

`echo-muse` is licensed under the [MIT License](LICENSE).
`echo-muse` links third-party open-source components via Gradle (including [`nuitsjp/muse-gadget-android`](https://github.com/nuitsjp/muse-gadget-android) AARs that bundle `arm64-v8a` and `armeabi-v7a` native binaries `libmuse_opus.so` and `libmuse_wakeword.so`) governed by the licenses below.

---

## 1. `nuitsjp/muse-gadget-android`

- **Repository**: <https://github.com/nuitsjp/muse-gadget-android> (`com.github.nuitsjp.muse-gadget-android:media-rtc`, `wakeword`, and transitive `core`)
- **Used for**: Muse Gadget BLE pairing, Noise XX / Device API / Link protocol, Realtime voice & RTC video call, `sound.play` playback, `libmuse_opus.so`, and `libmuse_wakeword.so` (`arm64-v8a` and `armeabi-v7a`, bundling the Japanese and English `hey_muse_ja_en.pte` wake-word model and its training data credits in `assets/muse-gadget-android/wakeword/ATTRIBUTION.md`)
- **License**: MIT License, Copyright (c) 2026 Atsushi Nakamura (the MIT License text is in section 8)
- **Fork in use**: the submodule [`muse-gadget-android`](https://github.com/Hondarer/muse-gadget-android) is v0.5.1 with `UserSpeechListener` added.

---

## 2. Meta `muse-gadget-sdk`

- **Repository**: <https://github.com/meta/muse-gadget-sdk>
- **Used in** (via `com.github.nuitsjp.muse-gadget-android`):
  - `libmuse_wakeword.so` (`muse_wakeword` C/C++ runner and resampler)
  - Protocol interoperability implementation in `muse-gadget-android` (`core` and `media-rtc`)
- **License**: Apache License 2.0

```text
Copyright (c) Meta Platforms, Inc. and affiliates.

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

Unless required by applicable law or agreed to in writing, software
distributed under the License is distributed on an "AS IS" BASIS,
WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
See the License for the specific language governing permissions and
limitations under the License.
```

---

## 3. Xiph.Org `libopus` (1.5.2)

- **Repository**: <https://opus-codec.org/> (`https://downloads.xiph.org/releases/opus/opus-1.5.2.tar.gz`)
- **Used in**: `libmuse_opus.so` (bundled in `com.github.nuitsjp.muse-gadget-android:media-rtc`)
- **License**: BSD 3-Clause License

```text
Copyright 2001-2023 Xiph.Org, Skype Limited, Octasic,
                    Jean-Marc Valin, Timothy B. Terriberry,
                    CSIRO, Gregory Maxwell, Mark Borgerding,
                    Erik de Castro Lopo, Mozilla, Amazon

Redistribution and use in source and binary forms, with or without
modification, are permitted provided that the following conditions
are met:

- Redistributions of source code must retain the above copyright
notice, this list of conditions and the following disclaimer.

- Redistributions in binary form must reproduce the above copyright
notice, this list of conditions and the following disclaimer in the
documentation and/or other materials provided with the distribution.

- Neither the name of Internet Society, IETF or IETF Trust, nor the
names of specific contributors, may be used to endorse or promote
products derived from this software without specific prior written
permission.

THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS
``AS IS'' AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT
LIMITED TO, THE IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR
A PARTICULAR PURPOSE ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT OWNER
OR CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL,
EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT LIMITED TO,
PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES; LOSS OF USE, DATA, OR
PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON ANY THEORY OF
LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT (INCLUDING
NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS
SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.

Opus is subject to the royalty-free patent licenses which are
specified at:

Xiph.Org Foundation:
https://datatracker.ietf.org/ipr/1524/

Microsoft Corporation:
https://datatracker.ietf.org/ipr/1914/

Broadcom Corporation:
https://datatracker.ietf.org/ipr/1526/
```

---

## 4. PyTorch `ExecuTorch`

- **Repository**: <https://github.com/pytorch/executorch> (via ESP Component Registry `pytorch/executorch`)
- **Used in**: `libmuse_wakeword.so` (bundled in `com.github.nuitsjp.muse-gadget-android:wakeword`, including FlatBuffers headers under Apache License 2.0)
- **License**: BSD 3-Clause License

```text
BSD License

For "ExecuTorch" software

Copyright (c) Meta Platforms, Inc. and affiliates.
Copyright 2023 Arm Limited and/or its affiliates.
Copyright (c) Qualcomm Innovation Center, Inc.
Copyright (c) 2023 Apple Inc.
Copyright (c) 2024 MediaTek Inc.
Copyright (c) 2023 NXP
Copyright (c) 2025 Samsung Electronics Co. LTD
Copyright (c) Intel Corporation

Redistribution and use in source and binary forms, with or without modification,
are permitted provided that the following conditions are met:

 * Redistributions of source code must retain the above copyright notice, this
   list of conditions and the following disclaimer.

 * Redistributions in binary form must reproduce the above copyright notice,
   this list of conditions and the following disclaimer in the documentation
   and/or other materials provided with the distribution.

 * Neither the name Meta nor the names of its contributors may be used to
   endorse or promote products derived from this software without specific
   prior written permission.

THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS" AND
ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE IMPLIED
WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE ARE
DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT HOLDER OR CONTRIBUTORS BE LIABLE FOR
ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR CONSEQUENTIAL DAMAGES
(INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES;
LOSS OF USE, DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON
ANY THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT
(INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS
SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
```

---

## 5. Espressif `esp-nn` (1.5.0) & ESPHome `esp-micro-speech-features` (1.2.3)

- **Repositories**:
  - <https://github.com/espressif/esp-nn> (Copyright 2020-2024 Espressif Systems (Shanghai) CO LTD)
  - <https://github.com/esphome/esp-micro-speech-features> (Copyright The TensorFlow Authors / ESPHome)
- **Used in**: `libmuse_wakeword.so` (bundled in `com.github.nuitsjp.muse-gadget-android:wakeword`)
- **License**: Apache License 2.0 (<http://www.apache.org/licenses/LICENSE-2.0>)

---

## 6. Runtime Maven Dependencies (Fetched via Gradle)

- **Kotlin Standard Library** (`org.jetbrains.kotlin:kotlin-stdlib*`) and **JetBrains Annotations** (`org.jetbrains:annotations`) — Apache License 2.0
- **Kotlin Coroutines** (`org.jetbrains.kotlinx:kotlinx-coroutines-*`) — Apache License 2.0
- **Gson** (`com.google.code.gson:gson`, also transitive via `muse-gadget-android:core`) — Apache License 2.0
- **OkHttp** (`com.squareup.okhttp3:okhttp`, transitive via `muse-gadget-android:core`) — Apache License 2.0
- **Okio** (`com.squareup.okio:okio`, transitive via OkHttp) — Apache License 2.0
- **Bouncy Castle Provider** (`org.bouncycastle:bcprov-jdk18on`, transitive via `muse-gadget-android:core`) — MIT License, Copyright (c) 2000-2026 The Legion of the Bouncy Castle Inc. (<https://www.bouncycastle.org>)
- **ONNX Runtime** (`com.microsoft.onnxruntime:onnxruntime-android`) — MIT License, Copyright (c) Microsoft Corporation. Notices for the components inside it: <https://github.com/microsoft/onnxruntime/blob/v1.32.0/ThirdPartyNotices.txt>

The Apache License 2.0 is at <http://www.apache.org/licenses/LICENSE-2.0>. The MIT License text in section 8 also applies to the MIT components here, with the copyright notices above.

---

## 7. LiveKit WakeWord

- **Repository**: <https://github.com/livekit/livekit-wakeword> (Copyright 2026 LiveKit, Inc.)
- **Used in**: `app/src/main/assets/wakewords/moshimoshi-mofuko/model.onnx` (trained from its pretrained encoder) and `CustomWakeWord.kt` (Kotlin port of its streaming client and resampler)
- **License**: Apache License 2.0 (<http://www.apache.org/licenses/LICENSE-2.0>)

---

## 8. `muserooms/android`

- **Repository**: <https://github.com/muserooms/android>
- **Used in**: `CallVolume.kt` (lowering the music during a call and playing Muse's voice on the voice call stream), `BluetoothMusic.kt` (reading the track of a phone from the Bluetooth media browser service), `bt-cover-art-overlay` with `docs/bluetooth-cover-art.md` (turning on cover art in the Bluetooth app), and the `phone` package with its tests and `phone-calls/contacts-helper` (phone calls, contacts and notifications of an iPhone)
- **License**: MIT License

```text
MIT License

Copyright (c) 2026 Atsushi Nakamura
Copyright (c) 2026 Tsuyoshi Tsurushima

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

---

## 9. Open-Meteo

- **Website**: <https://open-meteo.com/>
- **Used for**: Weather on the standby screen, downloaded while the app runs. The weather card names the source.
- **License**: Weather data by [Open-Meteo.com](https://open-meteo.com/), [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/). The app rounds the temperatures and groups the weather codes into icons. The free service is for non-commercial use only ([terms](https://open-meteo.com/en/terms)).

---

## 10. Geolonia Japanese addresses

- **Repository**: <https://github.com/geolonia/japanese-addresses>
- **Used in**: `app/src/main/assets/municipalities.tsv`
- **License**: Geolonia 住所データ (Geolonia Japanese addresses), [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/). Changed: each city has the median position of its districts, some names follow the current postal code data, and a few missing positions were added.
- **Its sources**: [位置参照情報 (Ministry of Land, Infrastructure, Transport and Tourism)](https://nlftp.mlit.go.jp/cgi-bin/isj/dls/_choose_method.cgi) and [postal code data of Japan Post](https://www.post.japanpost.jp/zipcode/download.html)

---

## 11. `ttskch/jp-postal-code-api`

- **Repository**: <https://github.com/ttskch/jp-postal-code-api>
- **Used for**: Finding the city of a postal code, asked while the app runs. None of its code is included.
- **License**: MIT License, Copyright (c) 2024 Takashi Kanemoto. It serves the postal code data of Japan Post, which claims no copyright on that data.

---

## 12. Areas of the Japan Meteorological Agency

- **Website**: <https://www.jma.go.jp/>
- **Used in**: `areas.tsv`, `cities.tsv`, `offices.tsv`, `coasts.tsv`, `quake-areas.tsv`, `forecast.tsv` and `volcanoes.tsv` in `app/src/main/assets/disaster`, and the reports in `app/src/test/resources/jma`
- **Source**: 気象庁ホームページ, [class10s.json](https://www.jma.go.jp/bosai/common/const/geojson/class10s.json) (areas for forecasts), under the [terms of use](https://www.jma.go.jp/jma/kishou/info/coment.html) (公共データ利用規約 1.0). Changed: the outlines were simplified and rounded, and small islands were left out. The map names the source. `cities.tsv` and `offices.tsv` are taken from [area.json](https://www.jma.go.jp/bosai/common/const/area.json), `forecast.tsv` from the tables of the [forecast](https://www.jma.go.jp/bosai/forecast/), and `volcanoes.tsv` from [volcano_list.json](https://www.jma.go.jp/bosai/volcano/const/volcano_list.json). `coasts.tsv` (津波予報区) and `quake-areas.tsv` (地震情報／細分区域) come from the [GIS data](https://www.data.jma.go.jp/developer/gis.html) of 2024-05-20, simplified in the same way. The test reports are shortened, partly from the [samples](https://xml.kishou.go.jp/tec_material.html) of the agency, with the status changed. While the app runs, it also reads the [public feeds](https://xml.kishou.go.jp/) of the agency and the [volcanic warnings](https://www.jma.go.jp/bosai/volcano/) in force, and the [rain radar](https://www.jma.go.jp/bosai/nowc/) when the user asks for it. The map of the radar has a weaker color for rain below 1 mm/h.

---

## 13. Open Sans

- **Repository**: <https://github.com/googlefonts/opensans>
- **Used in**: `app/src/main/res/font/clock.ttf` (the clock of the standby screen)
- **License**: SIL Open Font License 1.1. Changed: the font is named "Echo Muse Clock" and has only the digits of Open Sans Light (width 95) and an original square colon, with a different line height.

```text
Copyright 2020 The Open Sans Project Authors (https://github.com/googlefonts/opensans)

This Font Software is licensed under the SIL Open Font License, Version 1.1.
This license is copied below, and is also available with a FAQ at:
https://scripts.sil.org/OFL

-----------------------------------------------------------
SIL OPEN FONT LICENSE Version 1.1 - 26 February 2007
-----------------------------------------------------------

PREAMBLE
The goals of the Open Font License (OFL) are to stimulate worldwide
development of collaborative font projects, to support the font
creation efforts of academic and linguistic communities, and to
provide a free and open framework in which fonts may be shared and
improved in partnership with others.

The OFL allows the licensed fonts to be used, studied, modified and
redistributed freely as long as they are not sold by themselves. The
fonts, including any derivative works, can be bundled, embedded,
redistributed and/or sold with any software provided that any reserved
names are not used by derivative works. The fonts and derivatives,
however, cannot be released under any other type of license. The
requirement for fonts to remain under this license does not apply to
any document created using the fonts or their derivatives.

DEFINITIONS
"Font Software" refers to the set of files released by the Copyright
Holder(s) under this license and clearly marked as such. This may
include source files, build scripts and documentation.

"Reserved Font Name" refers to any names specified as such after the
copyright statement(s).

"Original Version" refers to the collection of Font Software
components as distributed by the Copyright Holder(s).

"Modified Version" refers to any derivative made by adding to,
deleting, or substituting -- in part or in whole -- any of the
components of the Original Version, by changing formats or by porting
the Font Software to a new environment.

"Author" refers to any designer, engineer, programmer, technical
writer or other person who contributed to the Font Software.

PERMISSION & CONDITIONS
Permission is hereby granted, free of charge, to any person obtaining
a copy of the Font Software, to use, study, copy, merge, embed,
modify, redistribute, and sell modified and unmodified copies of the
Font Software, subject to the following conditions:

1) Neither the Font Software nor any of its individual components, in
Original or Modified Versions, may be sold by itself.

2) Original or Modified Versions of the Font Software may be bundled,
redistributed and/or sold with any software, provided that each copy
contains the above copyright notice and this license. These can be
included either as stand-alone text files, human-readable headers or
in the appropriate machine-readable metadata fields within text or
binary files as long as those fields can be easily viewed by the user.

3) No Modified Version of the Font Software may use the Reserved Font
Name(s) unless explicit written permission is granted by the
corresponding Copyright Holder. This restriction only applies to the
primary font name as presented to the users.

4) The name(s) of the Copyright Holder(s) or the Author(s) of the Font
Software shall not be used to promote, endorse or advertise any
Modified Version, except to acknowledge the contribution(s) of the
Copyright Holder(s) and the Author(s) or with their explicit written
permission.

5) The Font Software, modified or unmodified, in part or in whole,
must be distributed entirely under this license, and must not be
distributed under any other license. The requirement for fonts to
remain under this license does not apply to any document created using
the Font Software.

TERMINATION
This license becomes null and void if any of the above conditions are
not met.

DISCLAIMER
THE FONT SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND,
EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO ANY WARRANTIES OF
MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT
OF COPYRIGHT, PATENT, TRADEMARK, OR OTHER RIGHT. IN NO EVENT SHALL THE
COPYRIGHT HOLDER BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY,
INCLUDING ANY GENERAL, SPECIAL, INDIRECT, INCIDENTAL, OR CONSEQUENTIAL
DAMAGES, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING
FROM, OUT OF THE USE OR INABILITY TO USE THE FONT SOFTWARE OR FROM
OTHER DEALINGS IN THE FONT SOFTWARE.
```

---

## 14. Android Open Source Project (CellBroadcastReceiver)

- **Repository**: <https://android.googlesource.com/platform/packages/apps/CellBroadcastReceiver/> (branch `android11-release`, `res/raw`)
- **Used in**: `etws_default.ogg`, `etws_earthquake.ogg`, `etws_other_disaster.ogg`, `etws_tsunami.ogg` and `info.ogg` in `app/src/main/res/raw` (the sounds of disaster reports), unchanged
- **License**: Apache License 2.0 (<http://www.apache.org/licenses/LICENSE-2.0>), Copyright (c) 2005-2008, The Android Open Source Project

---

## 15. `muserooms/echo`

- **Repository**: <https://github.com/muserooms/echo>
- **Used in**: `phone-calls/callaudio`, `phone-calls/bluetooth-overlay`, `phone-calls/android-overlay`, `phone-calls/data-overlay`, `scripts/phone-calls-device.sh`, and `scripts/setup-phone-calls.ps1` (the sound of phone calls and the setup of the system)
- **License**: MIT License

```text
MIT License

Copyright (c) 2026 Tsuyoshi Tsurushima

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

---

## 16. `libphonenumber`

- **Repository**: <https://github.com/google/libphonenumber>, read through its Python port [`python-phonenumbers`](https://github.com/daviddrysdale/python-phonenumbers) 9.0.46
- **Used in**: `assets/phone/areas-jp.tsv`, which holds the names of the places of Japanese area codes, and the calling codes of countries in `NumberOrigin.kt`. Both were put into another form.
- **License**: Apache License 2.0, Copyright (C) The Libphonenumber Authors (the license text is referred to in section 2)
