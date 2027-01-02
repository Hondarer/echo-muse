# Bluetooth の曲のジャケットを受け取る

スマートフォンから Bluetooth で流している曲のジャケット画像を、LineageOS 18.1 が受け取れるようにする手順です。  
画像を受け取る処理は OS の Bluetooth アプリに含まれていますが、既定では無効になっています。  
設定用の APK を 1 つ導入して有効にします。

届いた画像は、Echo Muse の待機画面で曲名の左に、届いた縦横比のまま表示します (16:9 より横長の画像は両端を切り取ります)。  
この APK を導入していない本体では、曲名とアーティスト名だけを表示します。

対象は、LineageOS 18.1 (Android 11) を入れた Echo Show 5 第 2 世代 (`C76N8S` / `cronos`) と、Windows の PC です。

2026-12-28 に、`18.1-20261101-UNOFFICIAL-cronos` の実機で手順 1 から手順 5 までを行い、スマートフォンから届いた画像を PC に保存できました。  
待機画面にも、曲に合わせてジャケットが表示されることを確かめました。  
「元に戻す」「起動しなくなったとき」の手順は、まだ実機で確かめていません。

## 仕組み

スマートフォンは、曲名とは別の通信で画像を送ります。  
Bluetooth の仕様では AVRCP のカバー アート (Cover Art) と呼びます。  
Apple は [iPhone が対応する機能](https://support.apple.com/HT204387) に、アルバムのカバー アートを挙げています。

有効にする対象は 2 つあり、両方が必要です。

Table: カバー アートの受信と他アプリへの提供を有効にする対象

| 対象 | 役割 | 有効にする方法 |
| - | - | - |
| 設定値 [`avrcp_controller_enable_cover_art`](https://github.com/LineageOS/android_packages_apps_Bluetooth/blob/lineage-18.1/res/values/config.xml) | 画像を受け取る | 設定用の APK を `system` 領域に配置する (手順 3) |
| 部品 [`AvrcpCoverArtProvider`](https://github.com/LineageOS/android_packages_apps_Bluetooth/blob/lineage-18.1/AndroidManifest.xml) | 受け取った画像をほかのアプリに渡す | `pm enable` を実行する (手順 4) |

設定用の APK は、別のアプリの設定値を上書きするだけのファイルです。  
Android ではオーバーレイ (overlay) と呼びます。  
部品の側は同じ設定値を参照していますが、Android 11 はアプリの構成を読むときにオーバーレイを使いません。  
そのため、APK を配置しただけでは部品が無効のまま残ります。

## 始める前に

`system` 領域に書き込みます。  
追加するのは新しいフォルダー 1 つで、元からあるファイルは変更しません。  
起動しなくなったときは、「起動しなくなったとき」の手順で取り除けます。

本体で「設定」→「システム」→「詳細設定」→「開発者向けオプション」を開き、「USB デバッグ」と「root 権限でのデバッグ」を ON にします。  
本体と PC を USB ケーブルでつなぎます。

以降のコマンドは、同じ PowerShell の画面で上から順に実行します。  
パスは自分の環境に読み替えてください。

## 手順 1: APK を作る

```powershell
cd D:\echo-muse
.\gradlew.bat :bt-cover-art-overlay:assembleDebug
$apk = 'D:\echo-muse\bt-cover-art-overlay\build\outputs\apk\debug\bt-cover-art-overlay-debug.apk'
Test-Path $apk
```

`BUILD SUCCESSFUL` と `True` が表示されれば完了です。  
Echo Muse のアプリとは別の APK であり、`adb install` では導入しません。

## 手順 2: 本体の状態を確かめる

ここでは何も書き換えません。

```powershell
$adb = 'D:\echo-unlock\platform-tools\adb.exe'
& $adb root
& $adb wait-for-device
& $adb shell id -u
& $adb shell getprop ro.lineage.version
& $adb shell 'ls -d /system/product/overlay; df -h /system/product'
& $adb shell cmd overlay lookup com.android.bluetooth com.android.bluetooth:bool/avrcp_controller_enable_cover_art
```

次のとおりであれば先へ進みます。  
一致しないときは中止します。

- `id -u` の結果が `0`。`2000` のときは、「root 権限でのデバッグ」が OFF です。
- 版が `18.1-` で始まり、`cronos` で終わる。
- `/system/product/overlay` が表示され、空き (`Avail`) が 1[MB] 以上ある。
- 最後の行が `false`。`true` のときは、すでに有効なため手順 4 へ進みます。

## 手順 3: APK を配置する

```powershell
& $adb push $apk /data/local/tmp/btcoverart.apk
& $adb shell 'mount -o rw,remount / && mkdir -p /system/product/overlay/EchoMuseBtCoverArt && cp /data/local/tmp/btcoverart.apk /system/product/overlay/EchoMuseBtCoverArt/EchoMuseBtCoverArt.apk && chmod 755 /system/product/overlay/EchoMuseBtCoverArt && chmod 644 /system/product/overlay/EchoMuseBtCoverArt/EchoMuseBtCoverArt.apk && chcon -R u:object_r:system_file:s0 /system/product/overlay/EchoMuseBtCoverArt && sync && echo OK'
& $adb shell 'mount -o ro,remount /; rm /data/local/tmp/btcoverart.apk; ls -lZ /system/product/overlay/EchoMuseBtCoverArt'
```

`OK` と `EchoMuseBtCoverArt.apk` の行が表示されれば書き込みは完了です。  
`OK` が表示されないときは再起動せず、「元に戻す」の手順でフォルダーを削除します。

再起動します。

```powershell
& $adb reboot
```

## 手順 4: 画像を渡す部品を有効にする

本体の画面が表示されてから実行します。  
Bluetooth アプリが再起動するため、接続しているスマートフォンは一度切断されます。  
この設定は再起動しても残ります。

```powershell
& $adb root
& $adb wait-for-device
& $adb shell pm enable com.android.bluetooth/.avrcpcontroller.AvrcpCoverArtProvider
```

`new state: enabled` と出力されれば成功です。  
Bluetooth が再起動するまで 10 秒ほど待ち、設定が有効になっているか確かめます。

```powershell
& $adb shell 'dumpsys bluetooth_manager | grep Cover.Artwork'
```

`Cover Artwork Enabled: True` と出力されれば準備は完了です。

## 手順 5: 画像が届くか確かめる

スマートフォンの Bluetooth を一度 OFF にしてから ON にし、本体につなぎ直します。  
画像の通信は、接続したときに始まるためです。  
ジャケットのある曲を流し、10 秒ほど待ってから次のコマンドを実行します。

```powershell
& $adb shell 'dumpsys bluetooth_manager | grep -A 12 CoverArtManager'
```

次のように、`CoverArtStorage` の下に機器のアドレスと英数字の番号が表示されれば、画像が届いています。

```text
  CoverArtManager:
    Download Scheme: thumbnail
    AA:BB:CC:DD:EE:FF:
      Client: <AvrcpBipClient device=AA:BB:CC:DD:EE:FF psm=4105 state=Connected>
      Handles:
        1000001 -> 0f8fad5b-d9cb-469f-a165-70867728950e
  CoverArtStorage:
  AA:BB:CC:DD:EE:FF (1):
    0f8fad5b-d9cb-469f-a165-70867728950e
```

届いた画像を PC に保存して開きます。  
`$device` と `$image` は、表示された値に置き換えます。

```powershell
$device = 'AA:BB:CC:DD:EE:FF'
$image = '0f8fad5b-d9cb-469f-a165-70867728950e'
& $adb shell "content read --uri 'content://com.android.bluetooth.avrcpcontroller.AvrcpCoverArtProvider?device=$device&uuid=$image' > /data/local/tmp/cover.png"
& $adb pull /data/local/tmp/cover.png "$HOME\Downloads\cover.png"
Invoke-Item "$HOME\Downloads\cover.png"
```

流している曲のジャケットが開けば成功です。  
終わったら root を解除し、本体の「root 権限でのデバッグ」も OFF に戻します。

```powershell
& $adb shell rm /data/local/tmp/cover.png
& $adb unroot
```

`CoverArtStorage` の下に番号が表示されないときは、どこまで進んでいるかを出力から見分けます。

- `Client` の行がない: 画像の通信が始まっていません。Bluetooth をつなぎ直します。変わらなければ、スマートフォンがこの機能を知らせていません。
- `Client` はあるが `Handles` の下が空: 流している曲の画像の番号が届いていません。別の曲や別の音楽アプリで試します。
- `Handles` の下に番号がある: 画像の取得に失敗しているか、取得の途中です。10 秒ほど待って、もう一度実行します。

## 元に戻す

```powershell
& $adb root
& $adb wait-for-device
& $adb shell pm default-state com.android.bluetooth/.avrcpcontroller.AvrcpCoverArtProvider
& $adb shell 'mount -o rw,remount / && rm -r /system/product/overlay/EchoMuseBtCoverArt && sync && echo OK; mount -o ro,remount /'
& $adb reboot
```

起動した後、手順 2 の最後のコマンドが `false` を返せば、元の状態です。

LineageOS を入れ直したときは、`system` 領域の APK が削除されます。  
手順 2 からやり直します。

## 起動しなくなったとき

TWRP から APK を取り除きます。  
電源と USB ケーブルを両方抜き、「音量 ＋」ボタンだけを押し続けながら電源アダプターを挿します。  
TWRP が表示されたら USB ケーブルをつなぎ、`Keep System Read only?` では「Keep Read Only」をタップします。

```powershell
$adb = 'D:\echo-unlock\platform-tools\adb.exe'
& $adb shell 'mkdir -p /tmp/sysmnt; umount /system_root 2>/dev/null; umount /system 2>/dev/null; mount -t ext4 -o rw /dev/block/by-name/system /tmp/sysmnt'
& $adb shell 'rm -r /tmp/sysmnt/system/product/overlay/EchoMuseBtCoverArt && sync && umount /tmp/sysmnt && echo OK'
& $adb reboot
```

`OK` が表示されてから再起動します。  
それでも起動しないときは、原因がこの APK ではない可能性があります。

## 参考にしたもの

[MuseRooms の手順](https://github.com/muserooms/android/blob/main/docs/ja/bluetooth-music.md) (MIT License) を参考にしました。  
著作権表示は [THIRD_PARTY_NOTICES.md](../THIRD_PARTY_NOTICES.md) にあります。
