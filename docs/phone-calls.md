# iPhone の通知、連絡先、メッセージ、電話を Echo Show で受ける (試用版)

iPhone を Bluetooth で Echo Show につなぎ、カーオーディオのように使うための手順です。次の 3 段階に分かれ、上から順に試せます。

| 段階 | できること | 本体のシステム |
| - | - | - |
| 通知 | 届いた通知と着信の相手を画面に出す | 変えない |
| 連絡先とメッセージ | 連絡先と通話の履歴を写し、SMS と iMessage を受け取る | ファイルを追加し、再起動する |
| 通話 | Echo Show で応答し、ハンズフリーで話す | 追加に加えて、既存の 2 ファイルを計 7 バイト書き換え、再起動する |

対象は、LineageOS 18.1 (Android 11) を入れた Echo Show 5 第 2 世代 (`C76N8S` / `cronos`) と、Windows の PC です。連絡先、通話の履歴、通話機能の接続までは実機で動きました。メッセージの受信と、通話でこちらの声が相手に届くことは、まだ実機で確かめていません。同じ方法を使う [MuseRooms](https://github.com/muserooms/echo) は、第 1 世代 (`checkers`) だけを対象にしています。

受け取った内容は、ログには渡しません。Muse には、声で読み上げる通知の文だけを、音声を作るために渡します。緊急通報には使わないでください。

## 通知を使う

iPhone に新しい通知が届くと、待受画面の下部に、アプリの名前、差出人、本文を 10 〜 20 秒間表示します。時間は本文の長さで決まります。表示と同時に、短く控えめな音を 1 回鳴らします。夜間モードのあいだは鳴らしません。音楽の再生中は、鳴らす間だけ音楽を小さくします。着信の表示では、Echo Muse は音を鳴らしません。Muse からのお知らせや「Echo で続ける」が出ているときは、それより優先して表示し、消えた後に元の表示へ戻ります。続けて届いたときは 1 件ずつ順番に表示し、次の通知は、前の読み上げが終わって 3 秒たってから出します。読まない通知は、3 秒たてば次に替わります。待つのは新しい 10 件までで、超えた分は表示も読み上げもしません。待っているあいだに物音がし始めたり、夜間モードになったりすると、残りは 3 秒ずつ表示するだけで読みません。通話が始まると、残りは表示もしません。着信は、止むまで表示します。触ると表示だけが閉じ、着信は切れません。設定画面を開いているあいだと、Muse との通話中は、着信も含めて表示しません。この機能は Echo Muse だけで動き、本体のシステムを変えません。

iPhone を Bluetooth で Echo Show につないだまま、数分待ちます。iPhone の「設定」→「Bluetooth」で Echo Show の横の情報ボタンを開き、「システム通知を共有」が出たら ON にします。ON にしてから表示が始まるまで、最大で 5 分ほどかかります。

通知の文は保存せず、ログにも渡しません。Muse に渡すのは、次の読み上げを使うときだけです。iPhone が「サイレント」の印を付けた通知と、つなぐ前からあった通知は表示しません。消音モードの iPhone の通知は表示します。Muse との通話中に届いた通知も表示しません。部屋にいる人から見えるため、見せたくないときはスイッチを OFF にします。

次のコマンドで接続の状態を見られます。差出人と本文は出ません。

```powershell
D:\echo-unlock\platform-tools\adb.exe shell "dumpsys activity service jp.nuits.echomuse | grep -A 12 'iPhone notices'"
```

待受画面でもふこが眠っているときに通知を表示すると、もふこが起きます。声を出さないときも起きます。そのあと 20 分間、通話、操作、新しいお知らせなどがなければ、また眠ります。夜間モードのあいだは、iPhone の通知では起きません。「対象外」のアプリの通知では、表示も音もなく、もふこも起きません。

### 通知を声で読み上げる

控えめな音のあとに、Muse に設定した声で「アプリの名前、差出人、本文」を読み上げます。本文は 100 文字までで、残りは「以下省略」と言います。アドレスは「リンク」と読み、絵文字は読みません。初めての文は、音声ができるまで数秒かかります。待受画面以外を開いているとき、Muse や iPhone で通話中のとき、夜間モードのとき、災害情報などを表示しているときは読みません。通知を閉じると、読み上げも止まり、待っている通知があれば次へ進みます。

周りで物音がしているあいだも読みません。画面の表示と控えめな音は、そのまま出ます。静かになっても、あとから読むことはしません。判定は、もふこのお知らせで会話を始めるとき (自動会話) と同じで、設定の「会話」にある「会話を始めない音の大きさ」と「会話の前の静かな時間」が両方に効きます。音楽の再生中と、マイクを消音しているあいだも読みません。自動会話を OFF にしても、読み上げは止まりません。Echo 自身の通知の音と読み上げは、物音に数えません。アプリを起動した直後と会話の直後は、「会話の前の静かな時間」がたつまで読みません。

部屋にいる人に聞こえます。認証コードも読みます。止めるには、設定の「iPhone」で「通知を声で読み上げる」を OFF にします。OFF のあいだは、通知の文を Muse に渡しません。

声の大きさは、すぐ下の「通知の読み上げの音量」で、本体の音量とは別に選べます。指を離すと、その大きさで見本の文を読みます。初めての見本は、音声ができるまで数秒かかります。Muse につながらないときは、代わりに音が鳴ります。動かすまでは、会話と同じ大きさです。50% は、本体の音量が 50% のときの会話の声と同じ大きさです。0% にすると読まず、文も Muse に渡しません。控えめな音の大きさは変わりません。本体の音量が 0 のときは、読み上げも鳴りません。

音声は、Muse のサーバーに置く小さなプログラム [server.py](../scripts/notice-voice/server.py) が作ります。Muse の会話の応答は使わず、チャットにも残りません。プログラムは、文を読んだらすぐ消し、音声は 1 時間後に消します。Muse のチャットで、次のように頼んで置きます。

```text
https://raw.githubusercontent.com/Hondarer/echo-muse/main/scripts/notice-voice/server.py を ~/workspace/echo-muse-tts/server.py に保存して、中身を確かめてから、会話が終わっても動き続ける形で起動してください。止まったときに戻るよう、180 秒ごとに起動するシェルの hook も登録してください。二重に起動しても 2 つ目はすぐ終わります。
```

消すときは「echo-muse-tts を止めて、hook とフォルダーも消して」と頼みます。プログラムがなければ、控えめな音だけが鳴ります。

Echo は音声を 100 個まで保存し、同じ文がまた届いたときに使います。100 個を超えると使った回数の少ないものから消し、30 日使わないものも消します。文の代わりにハッシュ値を記録するので、保存した記録から文は読めません。Muse の声を変えると、次の通知のときにすべて消します。ペアリングを解除したときも消します。大きさは 1 秒あたり約 25 KB で、100 個がすべて約 30 秒でも約 75 MB です。空きが 200 MB を下回ると保存しません。

次のコマンドで、保存した数と、直前の動きを見られます。文は出ません。

```powershell
D:\echo-unlock\platform-tools\adb.exe shell "dumpsys activity service jp.nuits.echomuse | grep -E 'notice voice|iphone.voice'"
```

### アプリごとに選ぶ

設定の「iPhone」にある「アプリごとの通知」で (ボタンには選んだアプリの数が出ます)、アプリごとに次の 3 つから選びます。

| 選択 | 動き |
| --- | --- |
| 読み上げる | 画面に出し、控えめな音を鳴らし、声で読む |
| 表示する | 画面に出し、控えめな音を鳴らす。文は Muse に渡さない |
| 対象外 | 何もしない |

iPhone は入っているアプリの一覧を教えないため、通知が届くたびにアプリを覚えて一覧に加えます。通話中などで画面に出なかった通知のアプリも加えます。初めてのアプリは「読み上げる」です。「通知を声で読み上げる」を OFF にすると、「読み上げる」のアプリも表示だけになります。着信の表示は、この選択では変わりません。

iPhone の Muse アプリ (`com.facebook.hatch`) は、Echo のお知らせと重なるため、最初から「対象外」です。ただし、Echo のお知らせは、メインチャットと、通話先に選んだサイドチャットだけを見ています。次の通知は Echo に出ないことがあります。必要なら「表示する」か「読み上げる」に変えます。

- 通話先に選んでいないサイドチャットのお知らせ
- iPhone で頼んだことへの返事と、承認の依頼
- Echo が Muse とつながっていないあいだに届いたお知らせ

「一覧を消す」は、覚えたアプリと、アプリごとの選択を消します。Muse は「対象外」に、ほかのアプリは「読み上げる」に戻ります。読み上げ用に保存した音声は残ります。Echo が覚えるのは、アプリの名前、識別子、選択だけです。100 個を超えると、選択を変えていない古いアプリから忘れます。

## 連絡先とメッセージを使う

待ち受けのカード「iPhone まとめ」で、通知、通話、メッセージの数と、新しいものの相手がわかります。欄に触れると、それぞれの一覧が開きます。もふこに「iPhone まとめを出して」「不在着信はある?」と頼んでも開きます。

- まとめに出すのは、アプリ名、差出人や題名、時刻だけです。本文は一覧で見ます。1 行に収まらない本文は、その行に触れると全体が出ます。
- 「通話」は、着信、発信、不在着信を 1 つの一覧に新しい順で並べます。上下に指を動かすとスクロールします。「通知」と「メッセージ」は 3 件ずつで、右下のボタンでページを送ります。
- 通知は、24 時間以内のものを 50 件まで、メモリーにだけ置きます。アプリを起動し直すと消えます。「通知を消す」に触れると、すぐに全部消えます。
- 「対象外」のアプリの通知は残しません。「対象外」に変えると、残っていた通知も消えます。
- 設定の「表示するカード」で「通知」「通話」「メッセージ」を ON にすると、一覧も待ち受けに順番に出ます。本文や相手の名前が見えるので、最初は OFF です。
- 夜間モードの間、カードは出ません。カードの中身はもふこに渡しません。

通話とメッセージは、新しい順に 50 件までです。どちらも、iPhone がつながっている間だけ見られます。メッセージはメモリーにだけ置きます。連絡先と履歴は、LineageOS が本体の連絡先と履歴に写し、接続が切れると消します。

メッセージの返信はできません。写真とリアクションは届きません。着信は、通知の機能で相手の名前を表示します。この段階では Echo Show がハンズフリー機器にならないため、通話の音声は iPhone に残ります。

### 追加するもの

既存のファイルは書き換えません。

| 対象 | 役割 |
| - | - |
| `/system/product/overlay/EchoMusePhoneData` | 連絡先 (PBAP) とメッセージ (MAP) を受け取る機能を有効にする設定用の APK |
| `/system/priv-app/EchoMusePhonebook` | iPhone に連絡先とメッセージを求める補助アプリ。システムのアプリにしか許されない操作のため、Echo Muse と分けている |
| `/system/etc/permissions/privapp-permissions-echomuse.xml` | 補助アプリに Bluetooth の権限を与える |
| `/system/etc/echomuse-phone-calls` | 設定値を変えたことの目印 |
| 設定値 `hidden_api_policy` | 通常のアプリに公開されていない Bluetooth の操作を呼べるようにする |
| Echo Muse の権限 3 つ | 連絡先、通話の履歴、メッセージの受信 |
| 補助アプリの権限 `READ_SMS` | つないだときに、iPhone の未読メッセージ (1 週間以内、50 件まで) を取り寄せる |

`hidden_api_policy` を変えると、本体に入れたほかのアプリも非公開の機能を呼べるようになります。各アプリの権限は変わりません。

### TWRP が開くことを先に確かめる

本体が起動しなくなったときは、修復用の画面 (TWRP) から戻します。入れる前に、一度開けることを確かめます。約 5 分かかり、その間 Echo Show は使えません。

1. 電源アダプターと USB ケーブルを両方抜きます。
2. 「音量 ＋」ボタンだけを押し続けながら、電源アダプターを挿します。TWRP の画面が出たら離します。
3. `Keep System Read only?` が出たら「Keep Read Only」をタップします。ほかの項目には触りません。「Wipe」と「Install」は、データやシステムを消したり書き換えたりします。
4. 「Reboot」→「System」をタップします。TWRP のアプリを入れるか聞かれたら「Do Not Install」を選びます。

普段の画面に戻れば終わりです。画面が動かないときは、電源アダプターを抜き、何も押さずに挿し直すと普段どおり起動します。TWRP が出なかったときは、システムへの追加に進みません。

### 本体に入れる

本体で「設定」→「システム」→「詳細設定」→「開発者向けオプション」を開き、「USB デバッグ」と「root 権限でのデバッグ」を ON にします。本体と PC を USB ケーブルでつなぎます。

USB ケーブルの代わりに、同じネットワークの Wi-Fi でもつなげます。次のコマンドの 1 行目で本体のアドレスを調べ、2 行目に入れます。

```powershell
D:\echo-unlock\platform-tools\adb.exe mdns services
D:\echo-unlock\platform-tools\adb.exe connect 192.168.0.10:5555
```

USB と Wi-Fi の両方でつながっているときは、環境変数 `ANDROID_SERIAL` に使うほうを設定します。Wi-Fi の接続は root への切り替えと再起動で切れますが、`setup-phone-calls.ps1` がつなぎ直します。再起動で本体のアドレスが変わると、つなぎ直せずに止まるので、もう一度調べてから同じコマンドを実行します。Wi-Fi でのシステムへの追加は、まだ実機で確かめていません。起動しなくなったときの復旧には USB ケーブルが必要なので、ケーブルは残しておきます。

次のコマンドで必要な APK を作り、Echo Muse を先に更新します。

```powershell
cd D:\echo-muse
.\gradlew.bat :app:assembleDebug :phone-calls:contacts-helper:assembleDebug :phone-calls:data-overlay:assembleDebug
D:\echo-unlock\platform-tools\adb.exe install -r app\build\outputs\apk\debug\app-debug.apk
```

先に `-Check` を付けて、入れられる状態かどうかを確かめます。システムは変えません。確認用のファイルを一時的に本体へ置き、終わると消します。`adb.exe` が見つからないと表示されたときは、環境変数 `ADB` にそのパスを設定します。

```powershell
powershell.exe -ExecutionPolicy Bypass -File .\scripts\setup-phone-calls.ps1 -Check
```

`??` は、TWRP があるかどうかを読み取りだけでは判断できなかったことを表します。前の節の操作で開けていれば問題ありません。`NG` がなければ、`-Check` を外して実行します。確認に `y` と答えると、本体に入れて再起動し、その後の状態も確かめます。

```powershell
powershell.exe -ExecutionPolicy Bypass -File .\scripts\setup-phone-calls.ps1
```

### iPhone で許可する

iPhone の「設定」→「Bluetooth」で Echo Show の横の情報ボタンを開きます。「連絡先を同期」と「メッセージの通知を表示」が出たら ON にします。出るまで数分かかることがあります。出ないときは、Bluetooth をつなぎ直します。それでも出ないときだけ、登録を解除してから、もう一度ペアリングします。

次のコマンドで状態を見られます。件数だけで、名前と本文は出ません。

```powershell
D:\echo-unlock\platform-tools\adb.exe shell "dumpsys activity service jp.nuits.echomuse | grep 'iPhone data'"
```

## 通話を使う

連絡先とメッセージに加えて、Echo Show を iPhone のハンズフリー機器にします。iPhone に着信すると、画面が点灯し、相手の名前と番号、「応答」と「拒否」が出ます。通話中は「消音」「iPhone で話す」「終了」を選べます。iPhone から発信した通話も、音が Echo Show に来ていれば同じ画面で話せます。通話は iPhone の回線を使い、Echo Show だけでは電話をかけられません。

着信中と通話中は、Muse が会話を聞かないように、Muse との通話を終え、呼びかけの聞き取りも止めます。お知らせ、ニュース、自動会話も電話が終わるまで待ちます。緊急地震速報だけは、電話中でも画面と音で知らせます。

### 自動でつなぎ直す

iPhone は、帰宅したときや Echo Show が起動し直したときに、自分からつながらないことがあります。設定の「iPhone」にある「近くに来たら自動でつなぐ」がオンのときは、最後につながっていた iPhone へ Echo Show からつなぎます。切れてから 20 秒後に最初の 1 回を試し、その後はつながるまで 1 分ごとに試します。通話中は試しません。初期値はオンです。

Echo Show が求めるのは電話の接続 (HFP) だけで、つながった後に連絡先とメッセージも求めます。音楽の接続 (A2DP) は求めないので、再生中の音楽は iPhone から鳴り続けます。iPhone が自分から音楽もつなぎ、出力先が Echo Show に変わることもあります。

電話だけがつながっている間は、iPhone の出力先の一覧に Echo Show が出ません。Echo Show で音楽を鳴らすときは、設定の「iPhone」にある「iPhone の音楽を Echo で鳴らす」の「スピーカーをつなぐ」を押すか、Muse に「スピーカーをつないで」または「音楽をかけて」と頼みます。

音楽の接続だけを切るときは、同じ場所の「スピーカーを切る」を押すか、Muse に「スピーカーを切って」と頼みます。電話、連絡先、通知の接続は切りません。

iPhone の設定で接続を手で切っても、近くにあれば再びつながります。切ったままにするときは、Echo Show の設定をオフにします。最後につながっていた iPhone のアドレスは、Echo Show の中だけに置きます。

LineageOS 18.1 の Bluetooth には、iPhone 側から接続が切れると「音を鳴らす相手」に存在しない機器を選ぶことがある不具合があります。一度そうなると、つなぎ直しても Echo Show から音楽が鳴りません。これを防ぐため、iPhone が離れるたびに、Echo Muse が本体の Bluetooth を数秒間オフにしてからオンに戻します。この動作は「近くに来たら自動でつなぐ」がオフでも行い、ほかの Bluetooth 機器がつながっている間と、Muse との通話中は待ちます。それでも鳴らなくなったときは、本体の Bluetooth をオフにして戻すか、電源を入れ直します。

この項目は、`-Calls` で通話を入れ、補助アプリが 1.3 以降のときだけ設定に出ます。

### 通話のために追加するもの

前の節のものに加えて、次のものを入れます。

| 対象 | 役割 |
| - | - |
| `/system/product/overlay` の `EchoMusePhoneBluetooth` と `EchoMusePhoneAndroid` | 電話を受ける機能 (HFP) を有効にする設定用の APK |
| `/system/bin/callaudio` と `/system/etc/init/callaudio.rc` | Bluetooth の部品と Echo Muse の間で通話の音声を中継する |
| `/system/vendor/lib/modules/mt76x8_bt.ko` の 1 バイト | 通話の音声を、本体の音声デバイスに流す |
| `/system/lib/libbluetooth.so` の 6 バイト | 高音質の通話音声 (mSBC) の変換を Bluetooth の部品に任せる |

2 つのファイルは、内容が想定と完全に一致するときだけ書き換えます。一致しなければ何も変えずに止まります。第 2 世代の `18.1-20261101-UNOFFICIAL-cronos` は、この 2 つの内容が第 1 世代と一致しました。スピーカーの部品は異なり、第 1 世代向けの `callaudio` をそのまま使うと、相手の声の約半分が失われました。そのため、同梱の `callaudio` は第 2 世代に合わせて、通話用の装置を途中で始め直さないようにしています。第 1 世代では動作を確かめていません。

`:phone-calls:bluetooth-overlay:assembleDebug` と `:phone-calls:android-overlay:assembleDebug` も作ってから、`-Calls` を付けて実行します。元の 2 ファイルを PC の `phone-calls\backup` に保存してから書き換えます。

```powershell
powershell.exe -ExecutionPolicy Bypass -File .\scripts\setup-phone-calls.ps1 -Calls -Check
powershell.exe -ExecutionPolicy Bypass -File .\scripts\setup-phone-calls.ps1 -Calls
```

別の電話から iPhone にかけて、着信の表示、名前、応答後の双方の声、「iPhone で話す」、終了を確かめます。うまく動かないときは、次のコマンドで状態を見ます。名前と番号は出ません。

```powershell
D:\echo-unlock\platform-tools\adb.exe shell "dumpsys activity service jp.nuits.echomuse | grep phone"
```

## 元に戻す

次のコマンドで、入れたものをすべて取り除いて再起動します。通話も入れていたときは、2 ファイルを元の内容に戻し、元のファイルと一致することも確かめます。

```powershell
powershell.exe -ExecutionPolicy Bypass -File .\scripts\setup-phone-calls.ps1 -Undo
```

LineageOS を更新するときは、先にこの手順で戻します。通知の機能は、そのまま使えます。

## 起動しなくなったとき

TWRP から、通話のために変えたものだけを元へ戻します。連絡先とメッセージの機能は残ります。この手順は、まだ実機で確かめていません。

1. 電源アダプターと USB ケーブルを両方抜きます。
2. 「音量 ＋」ボタンだけを押し続けながら電源アダプターを挿し、TWRP の画面が出たら離します。
3. `Keep System Read only?` が出たら「Keep Read Only」をタップします。
4. 本体と PC を USB ケーブルでつなぎ、PC で次のコマンドを実行します。

```powershell
$env:ADB = 'D:\echo-unlock\platform-tools\adb.exe'
powershell.exe -ExecutionPolicy Bypass -File D:\echo-muse\scripts\setup-phone-calls.ps1 -Rescue -Backup D:\echo-muse\phone-calls\backup
```

このコマンドは、`-Calls` のときに PC へ保存した元の 2 ファイルを書き戻し、内容が一致することを確かめ、追加したファイルを消してから再起動します。`Done.` と出たら、普段の画面が出るまで待ちます。`ERROR` と出たら再起動しないので、その表示を控えます。

連絡先とメッセージを入れた直後に起動しなくなったときは、TWRP を開いて USB ケーブルをつなぎ、次のコマンドで追加したファイルを消します。

```powershell
$adb = 'D:\echo-unlock\platform-tools\adb.exe'
& $adb shell 'mkdir -p /tmp/sysmnt; umount /system_root 2>/dev/null; umount /system 2>/dev/null; mount -t ext4 -o rw /dev/block/by-name/system /tmp/sysmnt'
& $adb shell 'cd /tmp/sysmnt/system && rm -rf priv-app/EchoMusePhonebook product/overlay/EchoMusePhoneData && sync && echo OK'
```

`OK` が出たら再起動します。

```powershell
& $adb shell 'umount /tmp/sysmnt'
& $adb reboot
```

どちらの場合も、起動したら「元に戻す」の手順で残りの設定を戻せます。

## 参考にしたもの

[muserooms/android](https://github.com/muserooms/android) と [muserooms/echo](https://github.com/muserooms/echo) (どちらも MIT License) を基にしました。著作権表示は [THIRD_PARTY_NOTICES.md](../THIRD_PARTY_NOTICES.md) にあります。
