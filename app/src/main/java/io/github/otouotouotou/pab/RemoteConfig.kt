package io.github.otouotouotou.pab

import android.content.Context
import io.github.libxposed.service.XposedService

/**
 * 設定アプリ専用: LSPosed フレームワークとの接続を保持し、
 * ローカル保存 (ConfigStore) の内容を Remote Preferences へ同期する。
 * Asrish の RemoteConfig と同じ方式。
 *
 * フック側プロセスからは決して参照しないこと
 * (io.github.libxposed.service のクラスは設定アプリ側でのみ使う)。
 * 接続は PabApp が XposedServiceHelper 経由で受け取る。
 */
object RemoteConfig {

    @Volatile
    private var service: XposedService? = null

    fun bind(svc: XposedService) {
        service = svc
        onBound?.invoke()
    }

    fun unbind(svc: XposedService) {
        if (service == svc) service = null
    }

    fun isConnected(): Boolean = service != null

    /** 接続完了の通知 (一覧の再読み込み用に MainActivity が設定する) */
    @Volatile
    var onBound: (() -> Unit)? = null

    /**
     * LSPosed のスコープに入っているパッケージ一覧。
     * 一覧画面はこれだけを表示する (easy to use: 対象はスコープで
     * 決まるので、全アプリから探させない)。未接続なら空。
     */
    fun scopePackages(): Set<String> {
        val svc = service ?: return emptySet()
        return try {
            svc.scope?.toSet() ?: emptySet()
        } catch (t: Throwable) {
            emptySet()
        }
    }

    /**
     * ローカルの全設定を Remote Preferences へコピーする。
     * 未接続なら何もしない (次回接続時に PabApp が再実行する)。
     * ConfigStore の値は全て Int なので Int だけを同期する。
     */
    fun syncFromLocal(context: Context) {
        val svc = service ?: return
        try {
            val all = ConfigStore.localPrefs(context).all
            val editor = svc.getRemotePreferences(ConfigStore.GROUP).edit()
            for ((key, value) in all) {
                if (value is Int) editor.putInt(key, value)
            }
            editor.apply()
        } catch (t: Throwable) {
            // フレームワーク未有効化など。ローカルには保存済みなので
            // 次回接続時の同期で回復する
        }
    }
}
