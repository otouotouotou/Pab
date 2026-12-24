package io.github.otouotouotou.pab

import android.content.Context

/**
 * 設定の保存とキーの定義 (v0.3〜)。
 *
 * 変遷:
 * - v0.1: Settings.System → targetSdk 31 以降の制限で書き込み不可
 * - v0.1.1〜v0.2.x: 自前 ContentProvider 経由 → 対象アプリのプロセス
 *   からプロバイダに届かず、HyperOS 3 の AppsFilter で
 *   "Unknown URI" になり保存も読み取りもできなかった (実機確認済み)
 * - v0.3: Remote Preferences 方式 (Asrish と同じ) に移行
 *
 * v0.3 の構成:
 * - 設定アプリはローカルの SharedPreferences に書き、接続時に
 *   RemoteConfig が Remote Preferences (グループ "config") へ同期する
 * - フック側は XposedModule.getRemotePreferences("config") で読む。
 *   キーはこの object の定義を両側で共有する (値は全て Int)
 * - ルール (消す View クラス名の一覧) は Remote Preferences には
 *   置かない。フック→設定アプリ方向の書き込み手段が無いため、
 *   ルール本体は対象アプリ内の HookState (端末内ファイル) に保存し、
 *   設定アプリからは「再キャプチャ世代」だけを送ってルール削除を
 *   指示する (世代が進んでいたらフック側がルールを消して
 *   キャプチャモードに入る)
 *
 * 注意: この object は libxposed のクラスを継承しないこと。
 * 設定アプリ (通常プロセス) からもフックからも使う共有コードのため、
 * MainHook (XposedModule 継承) の中に置いてはいけない
 * (AppSettingsResurrection v0.1.1 の NoClassDefFoundError の教訓)。
 */
object ConfigStore {
    /** Remote Preferences のグループ名 */
    const val GROUP = "config"

    /**
     * フローティングモード起動の印 (v0.31〜)。
     * 設定アプリが対象アプリの起動 Intent にこの extra (true) を
     * 付ける。フックは起動した画面の Intent から読む。
     */
    const val FLOAT_EXTRA = "io.github.otouotouotou.pab.FLOAT_BUTTON"

    /**
     * 透明化で隠すスイッチ (v0.35〜): 1 の間、そのアプリの枠は
     * GONE + 高さ 0 ではなく alpha = 0 で隠す。枠を消すと
     * レイアウトが崩れるアプリで、場所を残して見た目だけ消す
     * ための逃げ道。代償として枠のスペースは残る。アプリ別設定。
     */
    fun alphaHideKey(packageName: String) = "alpha_hide|$packageName"

    /**
     * 描画時再判定の間引き時間 ms (v0.36.6〜): アプリ別、
     * 0〜500。未設定は -1 で、フック側で既定 300ms に倒す。
     * 0 は間引きなし。重いアプリは長め、軽いアプリは短めに
     * 調整できるようにするための設定。
     */
    fun drawThrottleKey(packageName: String) = "draw_throttle|$packageName"

    const val DRAW_THROTTLE_DEFAULT = 300
    const val DRAW_THROTTLE_MAX = 500

    private const val PREFS_NAME = "afr_config"

    fun recaptureKey(packageName: String) = "recapture|$packageName"

    fun localPrefs(context: Context) =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** キャプチャ起動世代 (設定アプリがタップのたびに +1 する) */
    fun recaptureGeneration(context: Context, packageName: String): Int =
        localPrefs(context).getInt(recaptureKey(packageName), 0)

    fun bumpRecapture(context: Context, packageName: String): Int {
        val next = recaptureGeneration(context, packageName) + 1
        localPrefs(context).edit()
            .putInt(recaptureKey(packageName), next)
            .apply()
        return next
    }

    /** 透明化で隠すスイッチの読み書き。アプリ別、値は Int で Remote Preferences へ同期される */
    fun alphaHide(context: Context, packageName: String): Boolean =
        localPrefs(context).getInt(alphaHideKey(packageName), 0) == 1

    fun setAlphaHide(context: Context, packageName: String, on: Boolean) {
        localPrefs(context).edit()
            .putInt(alphaHideKey(packageName), if (on) 1 else 0)
            .apply()
    }

    /** 描画時再判定の間引き時間 ms。未設定は既定値 */
    fun drawThrottle(context: Context, packageName: String): Int {
        val v = localPrefs(context).getInt(drawThrottleKey(packageName), -1)
        return if (v < 0) DRAW_THROTTLE_DEFAULT else v.coerceIn(0, DRAW_THROTTLE_MAX)
    }

    fun setDrawThrottle(context: Context, packageName: String, ms: Int) {
        localPrefs(context).edit()
            .putInt(drawThrottleKey(packageName), ms.coerceIn(0, DRAW_THROTTLE_MAX))
            .apply()
    }
}
