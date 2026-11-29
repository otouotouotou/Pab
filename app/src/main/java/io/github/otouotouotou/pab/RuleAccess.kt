package io.github.otouotouotou.pab

import android.content.Context

/**
 * 設定アプリ専用: ルールファイル読み書きの窓口 (v0.5〜)。
 * v0.6 で保存先が Download/Pab/<pkg>.txt に移り、
 * AppRuleFiles の直接読み書きに一本化した (SAF 経由は廃止:
 * ピッカーから Android/data が隠されて届かなかったため)。
 *
 * フック側プロセスからは参照しないこと。
 */
object RuleAccess {

    data class Loaded(
        val generation: Int,
        val classNames: List<String>
    )

    fun load(context: Context, packageName: String): Loaded? {
        return AppRuleFiles.readRule(packageName)?.let {
            Loaded(it.first, it.second)
        }
    }

    fun save(
        context: Context,
        packageName: String,
        generation: Int,
        classNames: List<String>
    ): Boolean {
        return AppRuleFiles.writeRule(packageName, generation, classNames)
    }
}
