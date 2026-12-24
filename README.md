# Pab

[English](#pab) | [日本語](#pab-1)

Peek a boo

An LSPosed module that hides selected views in an app, together
with the frames around them. Rules are made and edited in the
settings app.

Pab is a frame remover, not an ad blocker. Stopping ads is the
job of network-level tools; Pab hides the frames left behind —
the empty slot after an ad is blocked, promo cards, and other
frames the user chooses. Which frames to hide is up to the user:
Pab never decides what counts as an ad.

The design draws on two works: hiding a view together with its
frame comes from MinMinGuard, and picking elements on screen
comes from uBlock Origin's Element Picker. The code is an
original implementation.
Kotlin + Modern Xposed API (libxposed) 102.

XDA thread: https://xdaforums.com/t/module-lsposed-pab-hide-the-frames-you-choose.4810865/

## Requirements

- LSPosed framework with API 102 support
- Android 10 (API 29) or later
- "All files access" permission for the Pab app (to read and write
  the rule files in Download)

## How to use

1. Install the APK and enable the module in LSPosed.
2. Add the apps whose frames you want to hide to the scope.
3. Open a scoped app. If it has no rules yet, it opens in
   capture mode:
   - Every view is outlined with a colored frame.
   - Each tap cycles through the candidates at the spot you
     tapped.
   - Volume Up adds the candidate shown (one per press).
   - Volume Down saves and exits.
4. From the next launch, views matching the saved rules are
   hidden together with their frames.
5. Open the Pab app and only the scoped apps are listed. Tap an
   app to edit its rules (one rule per line) or use
   "Launch in capture mode". Existing rules are kept, and start out
   selected in capture mode.

Frames that only appear further down a scroll can also be
captured on the spot. Press "Launch with floating button" on the
settings screen and the target app opens with a small "Capture"
button showing. Scroll to the frame, press the button, and
capture mode starts on that screen. The button appears only for
that one launch and is gone once the app's screens are all
closed; normal launches never show it.

Saving with nothing selected is fine: the app then opens
normally from then on (no capture, nothing hidden).

## Notes

- Rules live in `Download/Pab/<package>.txt`. The file is created
  by the hook inside the target app; the Pab app only edits it.
- A rule saved in capture mode also holds the view's size, after
  the class name (e.g. `android.widget.TextView@1200x150`). Only
  views of that size are hidden, so other views with the same
  class name stay. A rule without a size matches by class name
  alone. Either side of the size can be `*` for "any" (e.g.
  `p.znw0@1104x*` matches width 1104 with any height), so
  frames of the same class with different heights fit in one
  rule. A class name ending in `*` matches by prefix (e.g.
  `p.znw*` matches `p.znw0` and `p.znw1`), one starting with
  `*` matches by suffix (e.g. `*.znw0`), and `*` on both ends
  matches anywhere in the name. A rule ending in `~` (e.g.
  `com.example.AdView@1104x*~`) makes only that frame
  transparent instead of removing it, so transparent frames
  and removed frames can mix in one app. With "Make
  transparent" turned on for the app, every rule is
  transparent.
- Apps that crash on launch just by being in the scope (PairIP
  detection) — that can't be fixed from the module side.
- Screens built with Jetpack Compose — everything is drawn
  inside one AndroidComposeView, so there are no separate views
  to hide. An ad embedded in Compose via AndroidView can still
  be hidden, but the empty space stays, because Compose owns
  the layout.
- Frames drawn inside the same view as the content itself, or
  into the background — they can't be separated from the content.
- Hiding a frame can shift the layout. That depends on how the
  app is built. When hiding a frame breaks the layout, turn on
  "Make transparent" in that app's settings — the
  space stays and only the frame becomes invisible, so the
  layout is kept.
- If the target app is already running (a resident app, for
  example), launching it may not pick up the new mode. Force-stop
  the app first, then press the launch button.
- Frames inserted after the screen is drawn are re-checked when a
  view attaches and on draw. The re-check interval can be set per
  app in its settings (0-500ms, default 300ms). Shorter catches
  frames sooner, longer is lighter. The setting is stored in the
  rule file, so it moves together with your rules.

## Disclaimer

This module is provided "as is", without any warranty. Use it
at your own risk. The author takes no responsibility for any
damage or malfunction caused by using this module.

## License

Apache License 2.0.

Ideas inspired by MinMinGuard (GPL-3.0) and uBlock Origin
(GPL-3.0); no code from either is included.
libxposed is Apache License 2.0.


---

# Pab

Peek a boo

アプリ内の選択したViewを枠ごと消すLSPosedモジュールです。
ルールの作成も編集も設定アプリでできます。

Pabは広告ブロッカーではなく、「枠除去」のモジュールです。
広告を止めるのは通信側ツールの仕事です。Pabはその後に残る
枠—広告がブロックされた後の空き枠、宣伝カードなど、
ユーザーが選んだ枠—を消します。何を消すかはユーザー次第で、
Pabは「広告かどうか」を判断しません。

開発発想元は2つです。Viewを枠ごと消すのはMinMinGuard、
画面上で要素を選ぶのは uBlock Originの要素ピッカーです。
コードは自前実装です。Kotlin + Modern Xposed API (libxposed) 102。

XDA スレッド: https://xdaforums.com/t/module-lsposed-pab-hide-the-frames-you-choose.4810865/

## 前提

- API 102対応のLSPosedフレームワーク
- Android 10 (API 29) 以上
- Pabアプリへの「すべてのファイルへのアクセス」許可
  (Download 内のルールファイルの読み書きに使います)

## 使い方

1. APKをインストールし、LSPosedでモジュールを有効化します。
2. 枠を消したいアプリをスコープに入れます。
3. 対象アプリを開きます。ルールがまだ無いアプリは
   キャプチャモードで開きます:
   - すべてのViewに色枠が付きます。
   - タップした場所の候補がタップのたびに切り替わります。
   - 音量上で、表示中の候補を 1 件追加します。
   - 音量下で保存して終了します。
4. 次回起動から、保存したルールに合うViewが枠ごと消えます。
5. Pab アプリを開くとスコープ内のアプリだけが並びます。
   アプリをタップするとルールの編集（1 行に 1 ルール）や、
   「キャプチャモードで起動」ができます。既存のルールは消えず、
   キャプチャでは最初から選択済みになります。

スクロールした先にだけ出てくる枠は、その場でキャプチャする
方法もあります。設定画面の「フローティングモードで起動」を
押すと、対象アプリに小さな「キャプチャ」ボタンが出た状態で
立ち上がります。枠のある場所までスクロールしてボタンを押すと、
その画面のままキャプチャモードに入ります。ボタンが出るのは
その起動の 1 回限りで、アプリの画面が全部閉じたら終わります。
通常の起動ではボタンは出ません。

何も選ばずに保存してもかまいません。そのアプリは以後ふつうに
開きます (キャプチャにもならず、何も消えません)。

## 補足

- ルールは `Download/Pab/<パッケージ名>.txt` にあります。
  ファイルを作るのは対象アプリ内のフックで、Pab アプリは
  編集だけを行います。
- キャプチャで保存したルールには、クラス名の後ろに View の
  サイズが付きます（例: `android.widget.TextView@1200x150`）。
  消えるのはそのサイズの View だけで、同じクラス名の他の表示は
  消えません。サイズの無いルールはクラス名だけで判定します。
  サイズの幅・高さはどちらか（または両方）を `*` にすると
  任意になります（例: `p.znw0@1104x*` は幅 1104 で高さ不問）。
  同じクラスで高さだけ違う枠を 1 行にまとめられます。
  クラス名の末尾を `*` にすると前方一致、先頭を `*` にすると
  後方一致、両端を `*` にすると部分一致になります
  （例: `p.znw*`、`*.znw0`）。ルール行末に `~` を付けると
  （例: `com.example.AdView@1104x*~`）、その枠だけ透明化に
  なり、枠消しと混在できます。アプリ設定の「透明化」が
  ON の時は全部透明化になります。
- スコープに入れて起動した瞬間に落ちるアプリ (PairIP の検知
  によるもの) は対応できません。
- Compose は AndroidComposeView に全ての要素が配置されている
  ので対応できません。ただし Compose の中に AndroidView で埋め込まれた
  広告 (View 製) は消せますが、箱の場所と大きさは Compose 側の
  レイアウトが握っているため空白は残ります。
- コンテンツ本体と同じ View の中に描かれる枠や、下地に描き
  込まれた枠は、本体と切り分けられないため対象外です。
- 枠を消すとレイアウトが崩れることがあります (アプリ側の
  レイアウト次第です)。枠を消すとレイアウトが崩れる時は、
  そのアプリの設定で「透明化」を ON にしてください。
  透明化でレイアウトを維持します。
- 対象アプリがすでに起動している場合 (常駐型など) は、起動して
  も状態を読み直さないためモードが切り替わらないことがあります。
  その場合は対象アプリを強制終了してから起動ボタンを押して
  ください。
- 画面が描かれた後から差し込まれた枠は、View が画面に付いた時と
  描画のタイミングで再判定します。再判定の間隔はアプリごとに
  設定できます (0〜500ms、既定 300ms)。短いほど早く消え、
  長いほど軽くなります。設定はルールファイルに保存されるため、
  ルールと一緒に移行できます。

## 免責事項

使用は自己責任でお願いします。
本モジュールの使用によって生じた不具合・損害に
ついて、作者は責任を負いません。

## ライセンス

Apache License 2.0。

発想の参考は MinMinGuard (GPL-3.0) と uBlock Origin
(GPL-3.0) ですが、どちらのコードも含みません。
libxposed は Apache License 2.0 です。
