# iPhone の電話を Echo Show で受ける (試用版)

iPhone を Bluetooth で Echo Show につなぎ、カーオーディオのように着信の表示、応答、ハンズフリー通話をするための手順です。発信者の名前は、iPhone の連絡先から表示します。

対象は、LineageOS 18.1 (Android 11) を入れた Echo Show 5 第 2 世代 (`C76N8S` / `cronos`) と、Windows の PC です。

この機能は、まだ実機で確かめていません。同じ方法を使う [MuseRooms](https://github.com/muserooms/echo) は、第 1 世代 (`checkers`) だけを対象にしています。第 2 世代の `18.1-20261101-UNOFFICIAL-cronos` は、書き換える 2 つのファイルの内容が第 1 世代と一致しました。スピーカーの部品は異なるため、音が出るかどうかは試して確かめます。

緊急通報には使わないでください。通話は iPhone の回線を使い、Echo Show だけでは電話をかけられません。

## できること

iPhone に着信すると、画面が点灯し、相手の名前と番号、「応答」と「拒否」が出ます。通話中は「消音」「iPhone で話す」「終了」を選べます。iPhone から発信した通話も、音が Echo Show に来ていれば同じ画面で話せます。

着信中と通話中は、Muse が会話を聞かないように、Muse との通話を終え、呼びかけの聞き取りも止めます。電話が終わると元に戻ります。お知らせ、ニュース、自動会話も電話が終わるまで待ちます。緊急地震速報だけは、電話中でも画面と音で知らせます。名前と番号は、アプリの記録 (ログ) に残しません。

## iPhone の通知だけを使う

iPhone に新しい通知が届くと、画面の上部に、アプリの名前、差出人、本文を 10 秒間表示します。着信は、止むまで表示します。この機能は Echo Muse だけで動き、本体のシステムを書き換えません。以下の手順も不要です。

iPhone を Bluetooth で Echo Show につないだまま、数分待ちます。iPhone の「設定」→「Bluetooth」で Echo Show の横の情報ボタンを開き、「システム通知を共有」が出たら ON にします。ON にしてから表示が始まるまで、最大で 5 分ほどかかります。

通知は画面に出すだけで、保存せず、Muse にもログにも渡しません。サイレントの通知と、つなぐ前からあった通知は表示しません。Muse との通話中に届いた通知も表示しません。部屋にいる人から見えるため、見せたくないときはスイッチを OFF にします。

次のコマンドで接続の状態を見られます。差出人と本文は出ません。

```powershell
D:\echo-unlock\platform-tools\adb.exe shell "dumpsys activity service jp.nuits.echomuse | grep -A 12 'iPhone notices'"
```

## 仕組み

LineageOS には、電話を受ける側の機能と連絡先を受け取る機能が入っていますが、初期設定で無効になっています。Bluetooth の仕様では、それぞれ HFP (Hands-Free Profile) と PBAP (Phone Book Access Profile) と呼びます。これを有効にするほか、通話の音声を流すために次のものを本体へ入れます。

| 対象 | 役割 |
| - | - |
| 設定用の APK 2 つ (`/system/product/overlay`) | 電話と連絡先を受け取る機能を有効にする |
| `callaudio` (`/system/bin`) | Bluetooth の部品と Echo Muse の間で通話の音声を中継する |
| 補助アプリ (`/system/priv-app/EchoMusePhonebook`) | iPhone に連絡先を求める。システムのアプリにしか許されない操作のため、Echo Muse と分けている |
| `mt76x8_bt.ko` の 1 バイト | 通話の音声を、本体の音声デバイスに流す |
| `libbluetooth.so` の 6 バイト | 高音質の通話音声 (mSBC) の変換を Bluetooth の部品に任せる |
| 設定値 `hidden_api_policy` | 通常のアプリに公開されていない電話の操作を、Echo Muse が呼べるようにする |

`hidden_api_policy` を変えると、本体に入れたほかのアプリも非公開の機能を呼べるようになります。各アプリの権限は変わりません。

2 つのファイルは、内容が想定と完全に一致するときだけ書き換えます。一致しなければ何も変えずに止まります。

## 始める前に

本体で「設定」→「システム」→「詳細設定」→「開発者向けオプション」を開き、「USB デバッグ」と「root 権限でのデバッグ」を ON にします。本体と PC を USB ケーブルでつなぎます。

次のコマンドで必要な APK を作り、Echo Muse を先に更新します。`callaudio` は作成済みのファイルが [`phone-calls/callaudio/prebuilt`](../phone-calls/callaudio/prebuilt) にあります。

```powershell
cd D:\echo-muse
.\gradlew.bat :app:assembleDebug :phone-calls:contacts-helper:assembleDebug :phone-calls:bluetooth-overlay:assembleDebug :phone-calls:android-overlay:assembleDebug
D:\echo-unlock\platform-tools\adb.exe install -r -g app\build\outputs\apk\debug\app-debug.apk
```

`adb.exe` が見つからないと表示されたときは、環境変数 `ADB` にそのパスを設定します。

## 本体に入れる

先に `-Check` を付けて、入れられる状態かどうかを確かめます。何も書き換えません。

```powershell
powershell.exe -ExecutionPolicy Bypass -File .\scripts\setup-phone-calls.ps1 -Check
```

`??` は、TWRP があるかどうかを読み取りだけでは判断できなかったことを表します。その場合は、「起動しなくなったとき」のボタン操作で TWRP が開くことを先に確かめます。

`NG` がなければ、`-Check` を外して実行します。確認に `y` と答えると、元の 2 ファイルを PC の `phone-calls\backup` に保存し、本体に入れて再起動します。再起動した後の状態も確かめます。

```powershell
powershell.exe -ExecutionPolicy Bypass -File .\scripts\setup-phone-calls.ps1
```

## iPhone をつなぐ

iPhone の「設定」→「Bluetooth」で Echo Show を選びます。以前に登録していて電話がつながらないときは、登録を削除してから、もう一度ペアリングします。Echo Show の横の情報ボタンを開き、「連絡先を同期」を ON にします。

別の電話から iPhone にかけて、着信の表示、名前、応答後の双方の声、「iPhone で話す」、終了を確かめます。うまく動かないときは、次のコマンドで状態を見ます。名前と番号は出ません。

```powershell
D:\echo-unlock\platform-tools\adb.exe shell "dumpsys activity service jp.nuits.echomuse | grep phone"
```

## 元に戻す

次のコマンドで、入れたものをすべて取り除き、2 ファイルを元の内容に戻して再起動します。元のファイルと一致することも確かめます。

```powershell
powershell.exe -ExecutionPolicy Bypass -File .\scripts\setup-phone-calls.ps1 -Undo
```

LineageOS を更新するときは、先にこの手順で戻します。Echo Muse は、`callaudio` がない本体では電話の機能を使わないので、そのまま使えます。

## 起動しなくなったとき

TWRP から取り除きます。この手順は、まだ実機で確かめていません。電源と USB ケーブルを両方抜き、「音量 ＋」ボタンだけを押し続けながら電源アダプターを挿します。TWRP が出たら USB ケーブルをつなぎ、`Keep System Read only?` では「Keep Read Only」をタップします。

```powershell
cd D:\echo-muse
$adb = 'D:\echo-unlock\platform-tools\adb.exe'
& $adb push phone-calls\backup\mt76x8_bt.ko /tmp/mt76x8_bt.ko
& $adb push phone-calls\backup\libbluetooth.so /tmp/libbluetooth.so
& $adb shell 'mkdir -p /tmp/sysmnt; umount /system_root 2>/dev/null; umount /system 2>/dev/null; mount -t ext4 -o rw /dev/block/by-name/system /tmp/sysmnt'
& $adb shell 'cd /tmp/sysmnt/system && rm -rf priv-app/EchoMusePhonebook product/overlay/EchoMusePhoneBluetooth product/overlay/EchoMusePhoneAndroid && rm -f bin/callaudio etc/init/callaudio.rc && cat /tmp/mt76x8_bt.ko > vendor/lib/modules/mt76x8_bt.ko && cat /tmp/libbluetooth.so > lib/libbluetooth.so && cd / && sync && umount /tmp/sysmnt && echo OK'
& $adb reboot
```

`OK` が出てから再起動します。起動したら「元に戻す」の手順も実行し、残りの設定を戻します。

## 参考にしたもの

[muserooms/android](https://github.com/muserooms/android) と [muserooms/echo](https://github.com/muserooms/echo) (どちらも MIT License) を基にしました。著作権表示は [THIRD_PARTY_NOTICES.md](../THIRD_PARTY_NOTICES.md) にあります。
