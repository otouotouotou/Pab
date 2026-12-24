package io.github.otouotouotou.pab

import android.app.Activity
import android.content.SharedPreferences
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Looper
import android.os.Process
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import io.github.libxposed.api.XposedInterface.ExceptionMode
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * AdFrameRemover — 選んだアプリの広告を「枠」ごと消す LSPosed モジュール。
 * Modern Xposed API (libxposed) 102 / Kotlin。
 *
 * 発想は MinMinGuard / 旧 Yay_NoAds と同じ (アプリを選んで広告枠を消す)
 * だが、コードは自前実装 (MinMinGuard は GPL-3.0 のため流用しない)。
 *
 * v0.1 の対象は AdMob (Google Mobile Ads) のバナー広告のみ:
 *  - AdView / BaseAdView / AdManagerAdView が宣言する loadAd を横取りし、
 *    有効なアプリでは広告の読み込み自体を止める
 *  - 同じクラス群のコンストラクタ直後に View を GONE + 高さ 0 にして、
 *    中身だけ消えて空白が残る状態にしない (枠ごと消す)
 *  対象クラスがアプリに存在しない場合は何もしない (ログに残る)。
 *
 * v0.2 でキャプチャモードとルール適用を追加 (ユーザー仕様 2026-11-28):
 *  - スコープに入れたアプリが対象
 *  - そのアプリのルール (消す View クラス名の一覧) がまだ無ければ
 *    キャプチャモードで起動する: 全 View を色付け表示し、タップで
 *    重なった候補を切り替えて表示、音量上で候補を 1 件ずつ追加、
 *    音量下でルールとして保存して対象アプリを終了させる (v0.19〜。
 *    v0.2〜v0.18 は「タップ切替 = そのまま選択、音量上 = 保存」で、
 *    同じ場所の候補を複数まとめられなかった)
 *  - ルールがあれば、起動時にルールを読み、クラス名が一致する View を
 *    枠ごと非表示にする (除去モード)
 *  v0.2.1: 広告の上に透明レイヤー (クリック shield 等) がかぶっている
 *  場合に備え、同じ場所のタップで重なった候補を順に切り替えられる
 *  ようにした。選択中のクラス名は画面上部に表示される。
 *  終了はプロセスごと落とすため、色付けの後始末は不要という設計。
 *
 * v0.3 で保存方式を変更 (実機のログで判明した問題への対処):
 *  v0.2.x は ConfigProvider 経由で保存していたが、対象アプリの
 *  プロセスからプロバイダに届かず "Unknown URI" になり保存でき
 *  なかった (HyperOS 3 の AppsFilter。読み取り側も同じ理由で不可)。
 *  - ルール本体: 対象アプリ内の HookState ファイルに保存する
 *    (読み書きともフックのプロセス内で完結する)
 *  - キャプチャ起動指示: Remote Preferences 経由
 *    (設定アプリ → フック方向。Asrish と同じ方式)
 *
 * v0.30 で AdMob 自動処理 (loadAd 遮断 + 自動非表示) は廃止。
 * 広告を止めるのは通信側 (AdGuard 等) の仕事で、Pab は
 * 「枠を消すモジュール」に一本化する (ユーザー決定 2026-11-29)。
 *
 * v0.31 でフローティングモードを追加 (ユーザー指定):
 * 設定画面の「フローティングモードで起動」から立ち上げた時だけ、
 * 除去モードの画面にキャプチャ開始ボタンが出る。スクロールした
 * 先の枠もその場でキャプチャできる。1 回限りで、画面が全部
 * 閉じたら終わる (普通の起動ではボタンは出ない)。
 *
 * v0.33 の変更:
 *  - フローティングボタンの初期位置がナビバーと被って押しにくい
 *    問題を修正 (外部フィードバック 2026-11-29)。下マージンに
 *    ナビバーの高さ (インセット) を加える。
 *  - キャプチャで追加するルールに、掴んだ View のサイズを記録
 *    する (形式: クラス名@幅x高さ)。除去モードではクラス名と
 *    サイズの両方が一致する View だけを消す。広告枠そのものが
 *    android.widget.TextView のような汎用クラスのアプリでは、
 *    クラス名だけのルールだとアプリ中の同名 View が全部消えて
 *    しまうため (2026-11-30 実機報告)。サイズの無い従来形式の
 *    ルールはクラス名のみで照合する (互換)。サイズ部分は編集
 *    画面で消せばクラス名だけのルールに戻せる。
 */
class MainHook : XposedModule() {

    private var hooksInstalled = false
    private var targetPackage: String = ""

    /** Remote Preferences (設定アプリ → フックの設定受け渡し) */
    @Volatile
    private var remotePrefs: SharedPreferences? = null

    private val hiddenViewCount = AtomicInteger(0)

    // --- v0.2: ルールとキャプチャ ---

    /** HookState と再キャプチャ世代を読み終えたか (プロセス内で一度だけ判定する) */
    @Volatile
    private var stateLoaded = false

    /** 適用済みのキャプチャ起動世代 (HookState の gen と対応) */
    @Volatile
    private var appliedGeneration = 0

    /**
     * 設定アプリからキャプチャモード起動が指示されたか (v0.26〜)。
     * ルールがあってもキャプチャモードに入る。ルール自体は消さず、
     * 既存ルールは選択済みとしてキャプチャに引き継ぐ。
     */
    @Volatile
    private var captureRequested = false

    /**
     * 保存済みルール (1 件 = 「クラス名」または「クラス名@幅x高さ」)。
     * 空なら「ルール無し」= キャプチャモード。サイズ付き形式は v0.33〜
     */
    @Volatile
    private var ruleClasses: Set<String> = emptySet()

    /** 描画時再判定の間引き時間 ms (ルール txt の reftime=、-1 は未設定) */
    private var loadedReftime: Int = -1

    /** ruleClasses を分解した照合用ルール (state 読み込み時に作る) */
    @Volatile
    private var parsedRules: List<ParsedRule> = emptyList()

    /**
     * 起動時点でルールファイルが既に存在したか (v0.28〜)。
     * ファイルがあるのに 0 件 = 「消すもの無しで確定済み」として
     * 除去モード (何も消さない) にする。ファイル自体が無い初回だけ
     * キャプチャモード。これが無いと、0 件保存したアプリが
     * 永遠にキャプチャモードで開いてしまう。
     */
    @Volatile
    private var stateFileExisted = false

    /**
     * キャプチャ中に確定済みの選択ルール (Activity をまたいで共有する)。
     * 中身は ruleClasses と同じ形式 (クラス名、またはクラス名@幅x高さ)
     */
    private val selectedClasses: MutableSet<String> =
        Collections.synchronizedSet(LinkedHashSet())

    /**
     * タップ切替で現在表示中の候補クラス (未確定)。
     * 音量上を押した時点で selectedClasses に追加される (v0.19〜。
     * それまではタップ切替がそのまま選択になっていたが、同じ場所の
     * 候補を複数まとめて追加できるよう、確定操作を分けた)。
     */
    @Volatile
    private var tentativeClass: String? = null

    /** 表示中の候補 View そのもの (ハイライト描画用、v0.20〜) */
    @Volatile
    private var tentativeView: java.lang.ref.WeakReference<View>? = null

    /**
     * 最後に表示した候補クラス (v0.22〜)。
     * 候補を一周すると tentativeClass は null になるが、その状態で
     * 音量上を押しても「最後に見た候補」を追加できるように保持する。
     * ChMate の実機ログで、一周直後の音量上が空振りして保存 0 件に
     * なる流れを確認したための対策。
     */
    @Volatile
    private var lastShownClass: String? = null

    /** 表示中の候補のサイズ (v0.33〜。ルールのサイズ部分になる) */
    @Volatile
    private var tentativeSize: Pair<Int, Int>? = null

    /** 最後に表示した候補のサイズ (v0.33〜。一周直後の追加用) */
    @Volatile
    private var lastShownSize: Pair<Int, Int>? = null

    /** キャプチャ画面の上部に出す状態表示 (候補や選択中のクラス名など) */
    @Volatile
    private var captureStatus: String = INITIAL_CAPTURE_STATUS

    /** キャプチャ用オーバーレイを付けた Activity */
    private val captureOverlays: MutableMap<Activity, CaptureOverlay> =
        Collections.synchronizedMap(WeakHashMap())

    /** 除去モードでレイアウト監視を付けた Activity */
    private val removalWatched: MutableSet<Activity> =
        Collections.newSetFromMap(WeakHashMap())

    /**
     * v0.36.1: attach 監視を付けた View。
     * OnGlobalLayoutListener だけでは、レイアウト済みの枠の中に
     * 後から差し込まれた広告 View (全体のレイアウトが起きない)
     * を拾えず、再描画まで漏れることがあった (ChMate スレ内
     * 広告、2026-12-23 実機報告)。View が画面に付いた瞬間にも
     * 再判定する。ポーリングは電池負荷のため使わない。
     */
    private val attachWatched: MutableSet<View> =
        Collections.newSetFromMap(WeakHashMap())

    /**
     * フローティングモード (v0.31〜、ユーザー指定):
     * 設定画面の「フローティングモードで起動」から立ち上げられた
     * プロセスでのみ true になる。起動 Intent の extra で判定する
     * ため、普通に起動した時はボタンは出ない。プロセスが死ねば
     * 自然に解除される (永続化しない)。
     */
    @Volatile
    private var floatMode = false

    /** フローティングモードで表示中のキャプチャ開始ボタン */
    private val captureButtons: MutableMap<Activity, View> =
        Collections.synchronizedMap(WeakHashMap())

    /** 生存中の画面 (フローティングモードの終了判定用) */
    private val liveActivities: MutableSet<Activity> =
        Collections.newSetFromMap(WeakHashMap())

    override fun onPackageReady(param: PackageReadyParam) {
        if (param.packageName == OWN_PACKAGE) return
        if (!param.isFirstPackage || hooksInstalled) return
        hooksInstalled = true
        targetPackage = param.packageName
        installActivityHooks()
    }

    /**
     * v0.2: Activity の onResume と dispatchKeyEvent をフックする。
     * onResume / dispatchKeyEvent は Activity 自身が宣言するメソッド
     * なので、基底クラスの Method をフックすれば各画面で発火する。
     */
    private fun installActivityHooks() {
        try {
            val onResume = Activity::class.java.getDeclaredMethod("onResume")
            onResume.isAccessible = true
            hook(onResume)
                .setId("adframeremover.activity.onResume")
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    val result = chain.proceed()
                    (chain.thisObject as? Activity)?.let { onActivityResumed(it) }
                    result
                }
        } catch (t: Throwable) {
            log(Log.WARN, TAG, "failed to hook Activity.onResume", t)
        }
        try {
            val onDestroy = Activity::class.java.getDeclaredMethod("onDestroy")
            onDestroy.isAccessible = true
            hook(onDestroy)
                .setId("adframeremover.activity.onDestroy")
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    val result = chain.proceed()
                    (chain.thisObject as? Activity)?.let { onActivityDestroyed(it) }
                    result
                }
        } catch (t: Throwable) {
            log(Log.WARN, TAG, "failed to hook Activity.onDestroy", t)
        }
        try {
            val dispatch = Activity::class.java.getDeclaredMethod(
                "dispatchKeyEvent", KeyEvent::class.java
            )
            dispatch.isAccessible = true
            hook(dispatch)
                .setId("adframeremover.activity.dispatchKeyEvent")
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    val activity = chain.thisObject as? Activity
                    val event = chain.getArg(0) as? KeyEvent
                    val capturing = activity != null &&
                        captureOverlays.containsKey(activity)
                    if (capturing && event != null &&
                        (event.keyCode == KeyEvent.KEYCODE_VOLUME_UP ||
                            event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN)
                    ) {
                        if (event.action == KeyEvent.ACTION_DOWN &&
                            event.repeatCount == 0
                        ) {
                            if (event.keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
                                // 音量上: 表示中の候補を 1 件追加する
                                // (押すたびに追加。v0.19〜のユーザー仕様)
                                addTentativeCandidate()
                            } else {
                                // 音量下: 保存して終了する (v0.19〜)
                                saveRuleAndExit(activity)
                            }
                        }
                        // 音量を変えずに握りつぶす (DOWN/UP 両方)
                        true
                    } else {
                        chain.proceed()
                    }
                }
        } catch (t: Throwable) {
            log(Log.WARN, TAG, "failed to hook Activity.dispatchKeyEvent", t)
        }
    }

    /** 画面が前面に来るたび: モードに応じてキャプチャ開始 or ルール適用 */
    private fun onActivityResumed(activity: Activity) {
        ensureStateLoaded(activity)
        liveActivities.add(activity)
        // フローティングモードで起動されたプロセスか (Intent の
        // extra で判定。普通の起動では付いていない)
        if (!floatMode &&
            activity.intent?.getBooleanExtra(ConfigStore.FLOAT_EXTRA, false) == true
        ) {
            floatMode = true
            log(Log.INFO, TAG, "floating mode started in $targetPackage")
        }
        val decor = activity.window?.decorView as? ViewGroup ?: return
        if ((ruleClasses.isNotEmpty() || stateFileExisted) && !captureRequested) {
            // 除去モード: 一致する View を消し、後から出る View 用に監視も付ける
            decor.post { applyRuleHiding(decor) }
            if (removalWatched.add(activity)) {
                decor.viewTreeObserver.addOnGlobalLayoutListener {
                    decor.post { applyRuleHiding(decor) }
                }
                watchAttach(decor)
                // v0.36.2: attach でも漏れる形 (付いた後に高さだけ
                // 後から決まり、レイアウトが起きない) への対処。
                // 描画のたびに判定するが、ツリー走査は重いので
                // 前回から間引き時間だけ空ける (既定 300ms、
                // アプリ別に 0〜500ms 設定可、v0.36.6〜)。
                // 描画が止まれば判定も止まるため、ポーリングと
                // 違い電池負荷は描画中だけ。
                var lastDrawCheck = 0L
                decor.viewTreeObserver.addOnDrawListener {
                    val throttle = drawThrottleMs()
                    if (throttle > 0) {
                        val now = System.currentTimeMillis()
                        if (now - lastDrawCheck < throttle) {
                            return@addOnDrawListener
                        }
                        lastDrawCheck = now
                    }
                    decor.post { applyRuleHiding(decor) }
                }
            }
            if (floatMode) showCaptureButton(activity, decor)
        } else {
            // キャプチャモード: オーバーレイを付ける (Activity ごとに 1 枚)
            removeCaptureButton(activity)
            startCapture(activity, decor)
        }
    }

    /** キャプチャ用オーバーレイを付ける (Activity ごとに 1 枚) */
    private fun startCapture(activity: Activity, decor: ViewGroup) {
        if (captureOverlays.containsKey(activity)) return
        val overlay = CaptureOverlay(activity, decor)
        captureOverlays[activity] = overlay
        decor.addView(
            overlay,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        overlay.bringToFront()
        log(Log.INFO, TAG, "capture mode started in $targetPackage")
    }

    /**
     * フローティングモードのキャプチャ開始ボタンを出す (v0.31〜)。
     * 右下の小さなボタン。ドラッグで移動でき、タップでその画面の
     * ままキャプチャモードに入る。スクロールした先などで広告枠を
     * 見つけた時に、その場でキャプチャするためのもの。
     */
    private fun showCaptureButton(activity: Activity, decor: ViewGroup) {
        if (captureButtons.containsKey(activity)) return
        val density = activity.resources.displayMetrics.density
        val btn = TextView(activity).apply {
            text = "キャプチャ"
            setTextColor(Color.WHITE)
            textSize = 13f
            val padH = (14f * density).toInt()
            val padV = (8f * density).toInt()
            setPadding(padH, padV, padH, padV)
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 999f
                setColor(Color.argb(215, 11, 35, 84)) // Pab の紺
            }
            var downRawX = 0f
            var downRawY = 0f
            var startTx = 0f
            var startTy = 0f
            var dragging = false
            setOnTouchListener { v, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downRawX = event.rawX
                        downRawY = event.rawY
                        startTx = v.translationX
                        startTy = v.translationY
                        dragging = false
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = event.rawX - downRawX
                        val dy = event.rawY - downRawY
                        val slop = 12f * density
                        if (dragging || dx * dx + dy * dy > slop * slop) {
                            dragging = true
                            v.translationX = startTx + dx
                            v.translationY = startTy + dy
                        }
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        if (!dragging) enterCaptureFromButton(activity)
                        true
                    }
                    else -> false
                }
            }
        }
        captureButtons[activity] = btn
        decor.post {
            val lp = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.END
            )
            lp.marginEnd = (16f * density).toInt()
            // ナビバーの高さ分を足す (v0.33)。固定値だけだと
            // ナビバー表示時にボタンが被って押しにくくなる
            lp.bottomMargin = (24f * density).toInt() + bottomInsetPx(decor)
            decor.addView(btn, lp)
            btn.bringToFront()
        }
    }

    /** ナビバーの高さ (フローティングボタンの初期位置用、v0.33) */
    private fun bottomInsetPx(view: View): Int {
        val insets = view.rootWindowInsets
        if (insets != null) {
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                return insets.getInsets(
                    android.view.WindowInsets.Type.navigationBars()
                ).bottom
            }
            @Suppress("DEPRECATION")
            return insets.systemWindowInsetBottom
        }
        val resId = view.resources.getIdentifier(
            "navigation_bar_height", "dimen", "android"
        )
        return if (resId > 0) view.resources.getDimensionPixelSize(resId) else 0
    }

    /** フローティングボタンを外す */
    private fun removeCaptureButton(activity: Activity) {
        val btn = captureButtons.remove(activity) ?: return
        (btn.parent as? ViewGroup)?.removeView(btn)
    }

    /**
     * フローティングボタンからキャプチャに入る (v0.31〜)。
     * 既存ルールは選択済みとして引き継ぎ、この画面のまま始める。
     */
    private fun enterCaptureFromButton(activity: Activity) {
        val decor = activity.window?.decorView as? ViewGroup ?: return
        captureRequested = true
        synchronized(selectedClasses) { selectedClasses.addAll(ruleClasses) }
        captureStatus = INITIAL_CAPTURE_STATUS
        removeCaptureButton(activity)
        startCapture(activity, decor)
        log(Log.INFO, TAG, "capture started from floating button in $targetPackage")
    }

    /**
     * 画面が閉じたら後始末をする。キャプチャ中の画面が全部閉じたら
     * キャプチャモードはそこで終了する (何も選ばずに閉じた場合も
     * 同じ)。同じプロセスで次に開いた時は除去モードに戻る
     * (v0.27〜、ユーザー指定)。画面回転などの構成変更は終了にしない。
     */
    private fun onActivityDestroyed(activity: Activity) {
        removalWatched.remove(activity)
        captureButtons.remove(activity)
        liveActivities.remove(activity)
        // フローティングモードは 1 回限り: 画面が全部閉じたら
        // 終了する (何もしなくても同じ。キャプチャモードの
        // 終了条件と揃える。構成変更は終了にしない)
        if (floatMode && liveActivities.isEmpty() &&
            !activity.isChangingConfigurations
        ) {
            floatMode = false
            log(Log.INFO, TAG, "floating mode ended in $targetPackage")
        }
        val wasCapturing = captureOverlays.remove(activity) != null
        if (wasCapturing && captureOverlays.isEmpty() && captureRequested &&
            !activity.isChangingConfigurations
        ) {
            captureRequested = false
            log(
                Log.INFO, TAG,
                "capture mode ended in $targetPackage (capture screens closed)"
            )
        }
    }

    /**
     * 状態の読み込み (プロセス内で一度だけ):
     * 対象アプリ内の HookState ファイルからルールを読み、設定アプリから
     * キャプチャモード起動の世代が進んでいたら、ルールは消さずに
     * キャプチャモードに入る (世代の適用は HookState 側に記録する)。
     * 既存ルールはキャプチャの選択済みとして引き継ぐ (v0.26〜)。
     */
    private fun ensureStateLoaded(activity: Activity) {
        if (stateLoaded) return
        val local = HookState.read(activity)
        val remoteGen = try {
            remotePrefs()?.getInt(ConfigStore.recaptureKey(targetPackage), 0) ?: 0
        } catch (t: Throwable) {
            0
        }
        ruleClasses = local.ruleClasses.toSet()
        // reftime が範囲外 (501 以上) なら 500 に書き戻す。
        // 手書きで大きな値を入れた場合に txt と実効値をそろえるため。
        // 負の値と未設定 (-1) はそのまま (既定 300ms 扱い)
        loadedReftime = if (local.reftime > ConfigStore.DRAW_THROTTLE_MAX) {
            ConfigStore.DRAW_THROTTLE_MAX
        } else {
            local.reftime
        }
        parsedRules = ruleClasses.map { parseRule(it) }
        stateFileExisted = HookState.lastSource == "download"
        if (remoteGen > local.generation) {
            appliedGeneration = remoteGen
            captureRequested = true
            // 世代の適用だけを記録する (ルールはそのまま残す)
            HookState.write(activity, remoteGen, local.ruleClasses, loadedReftime)
            log(
                Log.INFO, TAG,
                "capture requested for $targetPackage (gen $remoteGen): " +
                    "keeping ${ruleClasses.size} rule(s) as preselected"
            )
        } else {
            appliedGeneration = local.generation
            if (local.generation > remoteGen) {
                // 再インストール等で remote 世代が戻った場合の自己修復
                // (v0.36.9〜): txt の gen を remote にそろえる。
                // そろえないとキャプチャ指示が txt の世代を超えるまで
                // 効かなくなる。通常使用で gen が進むことはないため、
                // txt > remote はこのずれだけが原因になる
                appliedGeneration = remoteGen
                HookState.write(activity, remoteGen, local.ruleClasses, loadedReftime)
                log(
                    Log.INFO, TAG,
                    "generation resynced for $targetPackage: " +
                        "txt gen ${local.generation} -> remote gen $remoteGen"
                )
            } else if (loadedReftime != local.reftime) {
                // gen は合っているが reftime だけ範囲外だった場合の書き戻し
                HookState.write(activity, local.generation, local.ruleClasses, loadedReftime)
                log(
                    Log.INFO, TAG,
                    "reftime clamped for $targetPackage: " +
                        "${local.reftime} -> $loadedReftime"
                )
            }
        }
        if (ruleClasses.isEmpty() || captureRequested) {
            synchronized(selectedClasses) { selectedClasses.addAll(ruleClasses) }
        }
        stateLoaded = true
        log(Log.INFO, TAG, "state loaded for $targetPackage: rule=${ruleClasses.size} class(es), source=${HookState.lastSource}, path=${HookState.lastPath}")
    }

    /**
     * v0.36.1: decor 配下の View が画面に付いた瞬間に再判定する。
     * 既存ツリーの各 View に attach リスナーを付け、付いた View
     * 配下へもリスナーを広げてから、その部分木だけ判定する。
     * サイズ付きルールは attach 直後だと幅・高さが 0 のことが
     * あるため、post でレイアウト後に判定する。
     */
    private fun watchAttach(root: View) {
        collectViews(root) { view ->
            if (!attachWatched.add(view)) return@collectViews
            view.addOnAttachStateChangeListener(
                object : View.OnAttachStateChangeListener {
                    override fun onViewAttachedToWindow(v: View) {
                        watchAttach(v)
                        v.post { applyRuleHiding(v) }
                    }

                    override fun onViewDetachedFromWindow(v: View) {
                    }
                }
            )
        }
    }

    /**
     * 除去モード: ルールに一致する View を枠ごと消す。
     * サイズ付きルール (v0.33〜) はクラス名とサイズの両方が
     * 一致した時だけ消す。サイズ無しルールはクラス名のみ。
     * サイズの「*」とクラス名末尾の「*」(前方一致) は v0.35〜。
     */
    private fun applyRuleHiding(root: View) {
        if (parsedRules.isEmpty()) return
        // View ごとに「透明化で消すか」を決める。アプリ単位
        // スイッチ ON なら全部透明化。OFF の時は行末「~」の
        // ルールだけ透明化し、印なしは枠消し (混在、v0.36〜)。
        // 同じ View に両方当たったら透明化優先
        // (レイアウトを壊さない側)
        val appAlpha = alphaHideEnabled()
        val matches = ArrayList<Pair<View, Boolean>>()
        collectViews(root) { view ->
            if (view.visibility != View.VISIBLE) return@collectViews
            val name = view.javaClass.name
            var hit = false
            var alpha = appAlpha
            for (rule in parsedRules) {
                if (classNameMatches(rule.className, name) &&
                    (rule.width == null || view.width == rule.width) &&
                    (rule.height == null || view.height == rule.height)
                ) {
                    hit = true
                    if (rule.alphaHide) alpha = true
                }
            }
            if (hit) matches.add(view to alpha)
        }
        for ((view, alpha) in matches) hideWithParents(view, alpha)
        // Compose アプリでは枠の大きさを Compose 側が握っている
        // ため、消した後にレイアウトをやり直させないと空白の枠が
        // 残ることがある (v0.18)
        if (matches.isNotEmpty()) root.requestLayout()
    }

    /**
     * View を消し、空になった親コンテナも連鎖で消す (v0.3.1)。
     * 広告 View は高さを持ったラッパーコンテナの中に入っていることが
     * 多く、本体だけ消すと「広告は出ないけど枠 (空白) が残る」状態に
     * なるため。他に表示中の子が残っている親では止まる。
     *
     * ただし Compose アプリでは広告が AndroidView 経由で埋め込まれ、
     * ルートまで「子が 1 つだけ」のコンテナが連なるため、兄弟チェック
     * だけでは DecorView まで登って画面全体を消してしまう
     * (2026-11-29 tenki.jp で実機確認: アプリは落ちないが真っ暗に
     * なった)。そのため以下の親は絶対に消さない:
     *  - DecorView 本体と、その直下のルートレイアウト
     *  - 画面面積の 85% 以上を占める親 (全画面コンテナは広告枠ではない)
     */
    private fun hideWithParents(view: View, alphaHide: Boolean) {
        // 透明化ではスペースを潰さないので、親を連鎖で
        // 消す意味がない。本体だけ透明化して終わる。
        // 透明化した枠は表示中扱いのまま残るので、別の枠消しの
        // 親連鎖はそこで自然に止まる
        if (alphaHide) {
            hideViewNow(view, alphaHide = true)
            return
        }
        hideViewNow(view, alphaHide = false)
        val root = view.rootView
        val rootArea = root.width.toLong() * root.height.toLong()
        var current: View = view
        while (true) {
            val parent = current.parent as? View ?: break
            if (parent !is ViewGroup) break
            // 画面の根とルートレイアウトは消さない
            if (parent === root) break
            if (parent.parent === root) break
            // 全画面級の親は広告枠ではないので登らない
            // (例外: Compose の AndroidViewsHandler は埋め込み
            // AndroidView 専用の入れ物で、中の子が全部消えている
            // なら大きいままでも消してよい — v0.18、tenki.jp 対策)
            if (rootArea > 0) {
                val area = parent.width.toLong() * parent.height.toLong()
                if (area * 100 >= rootArea * 85 &&
                    parent.javaClass.name != COMPOSE_VIEWS_HANDLER
                ) {
                    break
                }
            }
            val hasVisibleSibling = (0 until parent.childCount).any { i ->
                val child = parent.getChildAt(i)
                child !== current &&
                    child.visibility != View.GONE &&
                    child.width > 0 && child.height > 0
            }
            if (hasVisibleSibling) break
            hideViewNow(parent, alphaHide = false)
            current = parent
        }
    }

    /** View ツリーをたどって各 View を visitor に渡す */
    private fun collectViews(root: View, visitor: (View) -> Unit) {
        visitor(root)
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                collectViews(root.getChildAt(i), visitor)
            }
        }
    }

    /** 透明化した枠とその子孫全部のタッチ・フォーカスを切る */
    private fun disableTouchTree(root: View) {
        collectViews(root) { view ->
            view.isClickable = false
            view.isFocusable = false
        }
    }

    /**
     * 音量上: タップ切替で表示中の候補を確定済みの選択に追加する。
     * オーバーレイの再描画はレイアウト監視側の invalidate に任せる
     * ため、ここでは状態表示の文言だけ更新する。
     */
    private fun addTentativeCandidate() {
        // 一周して表示が消えている場合は最後に表示した候補を追加する
        // (v0.22〜。ChMate 実機ログで一周直後の音量上が空振りする
        // 流れを確認した)
        val name = tentativeClass ?: lastShownClass
        if (name == null) {
            captureStatus = "候補が未選択です (先にタップで候補を表示)"
            log(Log.INFO, TAG, "capture add: no candidate shown yet")
            captureOverlays.values.forEach { it.refreshStatus() }
            return
        }
        // 掴んだサイズもルールに記録する (v0.33〜)。クラス名だけ
        // では汎用クラスの枠を絞れないため。除去側はクラス名と
        // サイズの両方で照合する
        val size = if (tentativeClass != null) tentativeSize else lastShownSize
        val rule = if (size != null) {
            "$name@${size.first}x${size.second}"
        } else {
            name
        }
        synchronized(selectedClasses) { selectedClasses.add(rule) }
        val count = synchronized(selectedClasses) { selectedClasses.size }
        captureStatus = "追加しました: $rule (追加済み $count 件)"
        log(Log.INFO, TAG, "capture add: $captureStatus")
        captureOverlays.values.forEach { it.refreshStatus() }
    }

    /**
     * キャプチャの保存: 選択したクラス名を対象アプリ内の HookState
     * ファイルに保存し、アプリを終了させる (v0.3〜。v0.2.x の
     * プロバイダ経由は AppsFilter で届かなかった)。
     */
    private fun saveRuleAndExit(activity: Activity) {
        val snapshot = synchronized(selectedClasses) { selectedClasses.toList() }
        val saved = HookState.write(activity, appliedGeneration, snapshot, loadedReftime)
        log(
            Log.INFO, TAG,
            "capture finished in $targetPackage: saved=$saved, classes=${snapshot.size}"
        )
        // 色付けの後始末はせず、プロセスごと終了する (仕様)
        Process.killProcess(Process.myPid())
    }

    /**
     * キャプチャ用オーバーレイ。全 View の位置に色枠を描き、タップで
     * その View のクラス名を選択/解除する。タッチは全てここで受ける
     * ため、キャプチャ中は対象アプリの操作はできない (仕様どおり)。
     */
    private inner class CaptureOverlay(
        private val activity: Activity,
        private val decor: ViewGroup
    ) : View(activity) {

        private val borderPaint = Paint().apply {
            style = Paint.Style.STROKE
            color = Color.argb(255, 255, 152, 0) // オレンジ
            strokeWidth = 2f * resources.displayMetrics.density
        }
        private val selectedFillPaint = Paint().apply {
            style = Paint.Style.FILL
            color = Color.argb(90, 244, 67, 54) // 赤の半透明
        }
        private val selectedBorderPaint = Paint().apply {
            style = Paint.Style.STROKE
            color = Color.argb(255, 244, 67, 54)
            strokeWidth = 3f * resources.displayMetrics.density
        }
        // 表示中の候補 (未確定): 白の太枠 + 黄色の薄い塗りで
        // 確定済み (赤) と見分けられるようにする (v0.19〜)
        private val tentativeFillPaint = Paint().apply {
            style = Paint.Style.FILL
            color = Color.argb(70, 255, 235, 59)
        }
        private val tentativeBorderPaint = Paint().apply {
            style = Paint.Style.STROKE
            color = Color.WHITE
            strokeWidth = 4f * resources.displayMetrics.density
        }
        private var downX = 0f
        private var downY = 0f

        // 状態表示専用の TextView (v0.24〜)。以前は状態文字も
        // オーバーレイの onDraw の中で描いていたため、枠描画が
        // 重い画面では文字の切り替わりまで遅れて「反応が遅い」
        // 体感になっていた。独立した View にして、タップ直後に
        // setText だけで即座に切り替わるようにする。
        private var statusView: TextView? = null

        /** 状態文字を即座に反映する (UI スレッドから呼ぶこと) */
        fun refreshStatus() {
            statusView?.text = captureStatus
        }

        init {
            isClickable = true
            // 対象アプリ側のレイアウト変化に追随して枠を描き直す
            viewTreeObserver.addOnGlobalLayoutListener {
                snapshotDirty = true
                requestThrottledInvalidate()
            }
            val density = resources.displayMetrics.density
            val tv = TextView(activity).apply {
                setTextColor(Color.WHITE)
                setBackgroundColor(Color.argb(170, 0, 0, 0))
                textSize = 13f
                val padH = (8f * density).toInt()
                val padV = (4f * density).toInt()
                setPadding(padH, padV, padH, padV)
                isClickable = false
                isFocusable = false
                text = captureStatus
            }
            statusView = tv
            decor.post {
                val lp = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP or Gravity.START
                )
                lp.topMargin = topInsetPx()
                decor.addView(tv, lp)
                tv.bringToFront()
            }
        }

        private var lastInvalidateMs = 0L
        private var trailingPosted = false

        /**
         * レイアウト変化のたびの再描画を間引く (v0.22〜)。
         * 広告の再読み込み等でレイアウトが変わり続けると、その都度
         * 全 View 走査の再描画が走ってメインスレッドを塞ぎ、タップ
         * への反応まで遅れる (ChMate で「反応が遅い」と実機報告)。
         * 背景の再描画は最大で約 120ms に 1 回に抑え、タップ時の
         * 再描画 (cycleAt からの invalidate) は即時のままにする。
         */
        fun requestThrottledInvalidate() {
            val now = android.os.SystemClock.uptimeMillis()
            val elapsed = now - lastInvalidateMs
            if (elapsed >= 120) {
                lastInvalidateMs = now
                invalidate()
            } else if (!trailingPosted) {
                trailingPosted = true
                postDelayed({
                    trailingPosted = false
                    lastInvalidateMs = android.os.SystemClock.uptimeMillis()
                    invalidate()
                }, 120 - elapsed)
            }
        }

        // View 矩形のキャッシュ (v0.23〜)。レイアウトが変わる
        // たびに作り直し、描画では使い回す。
        private var snapshot: List<Pair<View, Rect>>? = null
        private var snapshotDirty = true

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (snapshotDirty || snapshot == null) {
                snapshot = computeRects()
                snapshotDirty = false
            }
            val snap = snapshot ?: emptyList()
            var tentativeRect: Rect? = null
            val tView = tentativeView?.get()
            // 選択済みルールのクラス名部分 (サイズ付きルールは
            // クラス名で代表させる。ハイライトは目安のため)
            val selectedNames = synchronized(selectedClasses) {
                selectedClasses.mapTo(HashSet()) { parseRule(it).className }
            }
            for ((view, rect) in snap) {
                if (view === this) continue
                if (view === tView) tentativeRect = rect
                if (selectedNames.contains(view.javaClass.name)) {
                    canvas.drawRect(rect, selectedFillPaint)
                    canvas.drawRect(rect, selectedBorderPaint)
                } else {
                    canvas.drawRect(rect, borderPaint)
                }
            }
            // 表示中の候補は「その View の矩形」を直接ハイライトする
            // (v0.20〜)。難読化アプリではクラス名が o.〜 のような
            // 文字列で判別できず、同名クラスが複数あると関係ない
            // 場所まで光ってしまうため、クラスではなく個体で示す。
            val tr = tentativeRect
            if (tr != null) {
                canvas.drawRect(tr, tentativeFillPaint)
                canvas.drawRect(tr, tentativeBorderPaint)
            }
            // 状態文字は専用 TextView が表示する (v0.24〜)
        }

        /** ステータスバーの高さ (ラベル表示位置のオフセット用) */
        private fun topInsetPx(): Int {
            val insets = rootWindowInsets
            if (insets != null) {
                if (android.os.Build.VERSION.SDK_INT >= 30) {
                    return insets.getInsets(android.view.WindowInsets.Type.statusBars()).top
                }
                @Suppress("DEPRECATION")
                return insets.systemWindowInsetTop
            }
            val resId = resources.getIdentifier("status_bar_height", "dimen", "android")
            return if (resId > 0) resources.getDimensionPixelSize(resId) else 0
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.x
                    downY = event.y
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    val dx = event.x - downX
                    val dy = event.y - downY
                    val slop = 24f * resources.displayMetrics.density
                    if (dx * dx + dy * dy < slop * slop) {
                        cycleAt(event.x, event.y)
                    }
                    return true
                }
                else -> return true
            }
        }

        /**
         * タップ位置で重なっている View を候補として、タップのたびに
         * 次の候補へ切り替える (表示のみで、まだ選択には入らない)。
         *
         * 広告 View の上にはクリック shield 等の透明レイヤーが
         * かぶっていることがあり、一番上の 1 枚だけを拾う方式では
         * shield のクラス名 (大抵は汎用の android.view.View 等) を
         * 掴んでしまう。そのため同じ場所のタップで候補を一周させ、
         * 下の広告 View 本体までたどれるようにする。
         * 候補は面積の小さい順 (上に重なっているものほど手前) で、
         * クラス名が重複する入れ子は 1 候補にまとめる。
         * 表示中の候補を音量上で確定追加し、音量下で保存して
         * 終了する (v0.19〜)。これにより同じ場所の候補を複数
         * まとめてルールに入れられる。
         *
         * v0.20 の改善 (ChMate 実機フィードバック):
         *  - 候補から DecorView 自身と画面の 90% 以上を占める
         *    コンテナ、8dp 未満の微小 View (計測用ピクセル等) を
         *    除外し、候補の数を絞る
         *  - 状態表示の先頭に「番号/総数 [幅x高さ]」を出す。
         *    難読化でクラス名が判別できないアプリでも、形で
         *    候補を見分けられるように
         *
         * v0.21 の修正: v0.20 で入れた「同じ場所なら候補リストを
         * キャッシュする」方式は、タップ位置が少しずれるたびに
         * 先頭の候補に戻ってしまい、大きな広告をタップし続けて
         * も選択が進まなくなった (ChMate 実機ログで確認)。
         * 候補の前進は v0.19 と同じく「現在の候補クラスが新しい
         * 候補リストの何番目か」で決める。タップ位置がずれても
         * 同じ View 群が重なっている限り前進し続ける。
         */
        private fun cycleAt(x: Float, y: Float) {
            val density = resources.displayMetrics.density
            val decorArea = decor.width.toLong() * decor.height.toLong()
            val minSize = (8f * density).toInt()
            val found = ArrayList<View>()
            for ((view, rect) in computeRects()) {
                if (view === this || view === decor) continue
                if (view.width < minSize || view.height < minSize) continue
                // 画面の 90% 以上を占めるコンテナは候補にしない
                if (decorArea > 0 &&
                    view.width.toLong() * view.height.toLong() * 10 >=
                    decorArea * 9
                ) {
                    continue
                }
                if (rect.contains(x.toInt(), y.toInt())) {
                    found.add(view)
                }
            }
            if (found.isEmpty()) return
            found.sortBy { it.width.toLong() * it.height.toLong() }
            // クラス名が重複する入れ子は最小の 1 つにまとめる
            val seen = HashSet<String>()
            val candidates = found.filter { seen.add(it.javaClass.name) }
            val currentIdx = candidates.indexOfFirst {
                it.javaClass.name == tentativeClass
            }
            val nextIdx = currentIdx + 1
            if (nextIdx < candidates.size) {
                val view = candidates[nextIdx]
                val name = view.javaClass.name
                tentativeClass = name
                lastShownClass = name
                tentativeSize = view.width to view.height
                lastShownSize = tentativeSize
                tentativeView = java.lang.ref.WeakReference(view)
                val warn = if (name in GENERIC_CLASSES) " ※汎用クラス注意" else ""
                captureStatus =
                    "候補 ${nextIdx + 1}/${candidates.size} " +
                        "[${view.width}x${view.height}] $name$warn / 音量上で追加"
            } else {
                tentativeClass = null
                tentativeSize = null
                tentativeView = null
                captureStatus =
                    "候補を一周 (最後: ${lastShownClass ?: "-"}) " +
                        "/ 音量上で追加、タップで最初から"
            }
            log(Log.INFO, TAG, "capture cycle: $captureStatus")
            refreshStatus()
            snapshotDirty = true
            invalidate()
        }

        /**
         * 全 View の矩形をオーバーレイ座標系で計算する (v0.23〜)。
         * 以前は View ごとに getLocationInWindow を呼んでいたが、
         * これは祖先を毎回たどり直すため、View の多い画面
         * (ChMate の板一覧等) では描画もタップ判定も遅くなった。
         * 親からの相対位置 (left/top と scroll) を積み上げる
         * 1 パスの走査に変えて高速化した。
         * 注意: translationX/Y 等の変形は反映されない (広告 View の
         * 選択用途では実用上問題にならない)。
         * 非表示の部分木は画面に出ていないので辿らない。
         */
        private fun computeRects(): List<Pair<View, Rect>> {
            val list = ArrayList<Pair<View, Rect>>()
            val decorLoc = IntArray(2)
            decor.getLocationInWindow(decorLoc)
            val myLoc = IntArray(2)
            getLocationInWindow(myLoc)
            collectRects(
                decor,
                decorLoc[0] - myLoc[0] - decor.left,
                decorLoc[1] - myLoc[1] - decor.top,
                list
            )
            return list
        }

        private fun collectRects(
            view: View,
            parentX: Int,
            parentY: Int,
            out: ArrayList<Pair<View, Rect>>
        ) {
            val x = parentX + view.left
            val y = parentY + view.top
            if (view.width > 0 && view.height > 0) {
                out.add(view to Rect(x, y, x + view.width, y + view.height))
            }
            if (view is ViewGroup) {
                val childX = x - view.scrollX
                val childY = y - view.scrollY
                for (i in 0 until view.childCount) {
                    val child = view.getChildAt(i)
                    if (child.visibility != View.VISIBLE) continue
                    collectRects(child, childX, childY, out)
                }
            }
        }
    }

    /** 透明化で隠すスイッチがこのアプリで ON か。Remote Preferences から読む */
    private fun alphaHideEnabled(): Boolean {
        return try {
            remotePrefs()?.getInt(ConfigStore.alphaHideKey(targetPackage), 0) == 1
        } catch (t: Throwable) {
            false
        }
    }

    /** 描画時再判定の間引き時間 ms。ルール txt の reftime= が正
     *  (v0.36.8〜)。未設定は既定 300ms */
    private fun drawThrottleMs(): Int {
        val v = loadedReftime
        return if (v < 0) ConfigStore.DRAW_THROTTLE_DEFAULT
        else v.coerceIn(0, ConfigStore.DRAW_THROTTLE_MAX)
    }

    /** View を枠ごと消す実処理 (メインスレッドで呼ぶこと) */
    private fun hideViewNow(view: View, alphaHide: Boolean) {
        try {
            if (alphaHide) {
                // 透明化モード: 高さも visibility も触らず、alpha = 0
                // だけで隠す。枠の場所が残るのでレイアウトは崩れない。
                // 見えない枠がタッチを受け続けないよう、対象 View と
                // その子孫全部の clickable / focusable を切る
                // (子 View だけ切らないと、中のボタンが見えないまま
                // 押せてしまう。PabVerify で実機確認済み)
                val firstTime = view.alpha != 0f
                view.alpha = 0f
                disableTouchTree(view)
                if (firstTime) {
                    val n = hiddenViewCount.incrementAndGet()
                    if (n <= LOG_LIMIT) {
                        log(Log.INFO, TAG, "alpha-hid view in $targetPackage (#$n): ${view.javaClass.name}")
                    }
                }
                return
            }
            if (view.visibility == View.GONE) return
            view.visibility = View.GONE
            val lp = view.layoutParams
            if (lp != null && (lp.height != 0 || lp.width != 0)) {
                lp.height = 0
                lp.width = 0
                view.layoutParams = lp
            }
            val n = hiddenViewCount.incrementAndGet()
            if (n <= LOG_LIMIT) {
                log(Log.INFO, TAG, "hid view in $targetPackage (#$n): ${view.javaClass.name}")
            }
        } catch (t: Throwable) {
            log(Log.WARN, TAG, "hideViewNow failed", t)
        }
    }

    /** Remote Preferences を取る (フレームワーク経由。失敗したら null) */
    private fun remotePrefs(): SharedPreferences? {
        remotePrefs?.let { return it }
        val prefs = try {
            getRemotePreferences(ConfigStore.GROUP)
        } catch (t: Throwable) {
            null
        }
        if (prefs != null) remotePrefs = prefs
        return prefs
    }

    /**
     * 分解済みルール (v0.33〜)。width/height が null なら
     * クラス名のみで照合。alphaHide は行末「~」の印 (v0.36〜)
     */
    data class ParsedRule(
        val className: String,
        val width: Int?,
        val height: Int?,
        val alphaHide: Boolean = false
    )

    companion object {
        private const val TAG = "Pab"
        private const val OWN_PACKAGE = "io.github.otouotouotou.pab"
        private const val LOG_LIMIT = 10

        /** キャプチャ開始直後の状態表示 */
        private const val INITIAL_CAPTURE_STATUS =
            "タップで候補を切替 / 音量上で追加 / 音量下で保存して終了"

        /** Compose の埋め込み AndroidView 専用コンテナ */
        private const val COMPOSE_VIEWS_HANDLER =
            "androidx.compose.ui.platform.AndroidViewsHandler"

        /**
         * ルールのサイズ部分 (「1200x150」形式)。
         * 幅・高さのどちらか (または両方) は「*」で任意にできる
         * (v0.35〜)。例: 「p.znw0@1104x*」は幅 1104 で高さ不問。
         * 同じクラスで高さだけ違う枠を 1 行でまとめるためのもの。
         */
        private val SIZE_REGEX = Regex("""(\d+|\*)x(\d+|\*)""")

        /**
         * ルール文字列を分解する (v0.33〜)。
         * 「クラス名@幅x高さ」ならサイズ付き、それ以外は
         * クラス名のみのルールとして扱う (従来形式との互換)。
         * 「*」の側は null になり、照合ではその寸法を見ない。
         * 行末の「~」は透明化の印 (v0.36〜)。クラス名にも
         * サイズ指定にも現れない文字なので、末尾判定だけで
         * 既存ルールと衝突しない。例: 「com.example.AdView@1104x*~」
         */
        fun parseRule(rule: String): ParsedRule {
            val alphaHide = rule.endsWith("~")
            val body = if (alphaHide) rule.dropLast(1) else rule
            val at = body.lastIndexOf('@')
            if (at > 0) {
                val m = SIZE_REGEX.matchEntire(body.substring(at + 1))
                if (m != null) {
                    return ParsedRule(
                        body.substring(0, at),
                        m.groupValues[1].toIntOrNull(),
                        m.groupValues[2].toIntOrNull(),
                        alphaHide
                    )
                }
            }
            return ParsedRule(body, null, null, alphaHide)
        }

        /**
         * クラス名の照合 (v0.35〜)。
         * - 末尾が「*」: 前方一致 (「p.znw*」は p.znw0 にも p.znw1 にも当たる)
         * - 先頭が「*」: 後方一致 (「*.znw0」は p.znw0 にも q.znw0 にも当たる)
         * - 両端が「*」: 部分一致
         * 難読化名の一部だけ変わる更新に追随するためのもの。
         * それ以外は完全一致。
         */
        fun classNameMatches(ruleClassName: String, viewClassName: String): Boolean {
            val prefixWildcard = ruleClassName.startsWith("*")
            val suffixWildcard = ruleClassName.endsWith("*") && ruleClassName.length > 1
            val core = ruleClassName
                .removePrefix("*")
                .removeSuffix("*")
            return when {
                prefixWildcard && suffixWildcard -> viewClassName.contains(core)
                prefixWildcard -> viewClassName.endsWith(core)
                suffixWildcard -> viewClassName.startsWith(core)
                else -> ruleClassName == viewClassName
            }
        }

        /**
         * 汎用クラスの一例。ルールにすると対象アプリの同名クラスが
         * 全部消えてしまうため、キャプチャの状態表示で注意を出す。
         */
        private val GENERIC_CLASSES = setOf(
            "android.view.View",
            "android.view.ViewGroup",
            "android.widget.FrameLayout",
            "android.widget.LinearLayout",
            "android.widget.RelativeLayout",
            "android.widget.ScrollView",
            "androidx.recyclerview.widget.RecyclerView",
            // Compose の AndroidView 埋め込み用ホルダーも汎用
            // (広告以外の埋め込み View にも使われる)
            "androidx.compose.ui.viewinterop.ViewFactoryHolder",
            "androidx.compose.ui.platform.AndroidComposeView",
            "androidx.compose.ui.platform.ComposeView"
        )
    }
}
