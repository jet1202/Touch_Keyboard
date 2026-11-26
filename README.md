# Touch Keyboard

Android のスマホ・タブレットを、USB ケーブルでつないだ Windows PC のキーボードとして使うアプリです。

- **スマホ側**: Android ネイティブアプリ（`android/`、Kotlin、外部ライブラリなし）
- **PC 側**: `server.py`（Python 標準ライブラリだけで動作）

```
[Android アプリ] --TCP 127.0.0.1:8765--> (adb reverse / USB) --> [server.py] --SendInput--> Windows
```

## ダウンロード

[Releases](https://github.com/jet1202/Touch_Keyboard/releases/latest) から次の 2 つをダウンロードします。

- `TouchKeyboard-vX.Y.Z.apk` … Android アプリ
- `TouchKeyboard-Server-vX.Y.Z.zip` … PC 側サーバー（Python 3.8 以上が必要）

## 使い方

1. Android の **USB デバッグ** を有効にする
   （設定 → デバイス情報 →「ビルド番号」を 7 回タップ → 設定 → システム → 開発者向けオプション → USB デバッグ）
2. USB で PC につなぎ、スマホに出る「USB デバッグを許可しますか？」で許可する
3. アプリをインストールする（初回のみ）
   ```
   adb install TouchKeyboard-v1.0.0.apk
   ```
   （スマホで APK を直接開いてインストールすることもできます。「提供元不明のアプリ」の許可が必要です）
4. PC で zip を展開し、`start.bat`（または `python server.py`）を実行する
   → USB 接続を自動で準備し、スマホのアプリも自動で起動します

画面左上の ● が緑なら接続中です。右の数値は PC との往復時間（RTT）です。

`adb` は [Android SDK Platform-Tools](https://developer.android.com/tools/releases/platform-tools) に含まれています（PATH に追加してください）。

## 画面

操作は右上の **⋮** だけです（上部のバーのどこをタップしても開きます）。
メニューでレイアウト・JIS/US 配列・キーリピート・振動を切り替えます。

| テンキーレス | 100% |
|---|---|
| ![テンキーレス](docs/screenshots/2_tkl.png) | ![100%](docs/screenshots/1_full.png) |
| **70%**（Fn+数字で F1〜F12 など） | **メニュー** |
| ![70%](docs/screenshots/3_70percent.png) | ![メニュー](docs/screenshots/7_menu.png) |
| **カスタム** | **カスタムの編集** |
| ![カスタム](docs/screenshots/5_custom.png) | ![編集](docs/screenshots/6_custom_edit.png) |

| テンキー（縦画面） |
|---|
| <img src="docs/screenshots/4_numpad.png" width="300"> |

- 100% / テンキーレス / 70% は横画面に固定、テンキーは端末の向きに従います
- 70% の Fn: 数字→F1〜F12、Esc→半角/全角（US は `）、Backspace→Del、矢印→Home/End/PgUp/PgDn、P→PrtSc

## カスタムレイアウト

カスタムレイアウトは**いくつでも保存**でき、メニューのレイアウト一覧にプリセットと並んで表示されます。

- 作成: メニュー →「＋ 新しいカスタムを作成…」→ 名前を入力（空のレイアウトで編集モードが始まります）
- 切り替え: メニューのレイアウト一覧から選ぶ
- 編集: そのレイアウトを選んで、メニュー →「『名前』を編集…」

- **空いている場所をドラッグ** → その範囲に長方形のボタンを作成（位置・大きさは自由、重ねて配置も可）
- **ボタンをドラッグ** → 移動
- **選択中のボタンの四隅をドラッグ** → 大きさを変更
- **ボタンをタップ** → キーの設定（キー、一緒に押す Ctrl/Shift/Alt/Win、表示名、削除）

![ボタン設定](docs/screenshots/8_button_dialog.png)

編集中は「完了」の左の **⋮** から、名前の変更・複製・プリセットから作り直す・縦/横画面の切り替え・ボタンをすべて削除・このレイアウトを削除 ができます。
縦/横画面の設定はレイアウトごとに保存されます。

![編集メニュー](docs/screenshots/9_edit_menu.png)

レイアウトはスマホ内に保存されます。以前のバージョンで作ったカスタムレイアウトは「カスタム1」として引き継がれます。

## 遅延を小さくする工夫

- 指が触れた瞬間（`ACTION_DOWN`）に送信。`requestUnbufferedDispatch` で画面更新待ちのまとめ処理を回避
- 全キーを 1 つの View に描画し、マルチタッチを直接処理（Shift+A などの同時押しも可）
- 1 イベント 3 バイトの生 TCP、TCP_NODELAY、送信専用の高優先度スレッド
- USB 経由（adb reverse）なので Wi-Fi の揺らぎなし。Pixel 7a で RTT 約 3〜15 ms
- PC 側はスキャンコードで `SendInput` するので、ゲームでも実キーボードと同じように認識されます
- キーリピートは PC 側で生成（Windows のリピート設定に従う）

## 安全のための動作

- 通信が切れたり、アプリが裏に回ったりしたら、押しっぱなしのキーは自動ですべて離されます
- PC 側は `127.0.0.1` だけで待ち受けるので、USB (adb) 以外からは接続できません

## ビルド

JDK 17 と Android SDK（platform 35）が必要です。

```
cd android
gradlew assembleDebug
```

`android/local.properties` に `sdk.dir=...` を書くか、環境変数 `ANDROID_HOME` を設定してください。

## サーバーのオプション

```
python server.py [--port 8765] [--no-launch] [--dry-run]
```

- `--no-launch` … USB 接続時にスマホのアプリを自動で起動しない
- `--dry-run` … 実際には入力せず、受け取ったキーをコンソールに表示するだけ（動作確認用）

## ライセンス

[MIT](LICENSE)

## 注意

- 管理者権限で動いているアプリ（タスクマネージャーなど）に入力するには、サーバーも管理者として起動する必要があります（Windows の仕様）
- Windows のログイン画面や UAC の確認画面には入力できません
