package io.github.otouotouotou.pab

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Asrish と共通の見た目の部品 (v0.7〜)。
 * - グループカード レイアウト
 * - ダークテーマは AMOLED 純黒 (#000000) 背景、
 *   主テキスト #FFFFFF / 副テキスト #AAAAAA (ユーザーのテーマ規則)
 * - ライトテーマは白カード + 明るい背景
 */
object Ui {

    fun isDark(context: Context): Boolean =
        (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

    fun bg(context: Context): Int =
        if (isDark(context)) Color.BLACK else Color.rgb(250, 250, 250)

    fun cardBg(context: Context): Int =
        if (isDark(context)) Color.rgb(26, 26, 26) else Color.WHITE

    fun text(context: Context): Int =
        if (isDark(context)) Color.WHITE else Color.rgb(26, 26, 26)

    fun subText(context: Context): Int =
        if (isDark(context)) Color.rgb(170, 170, 170) else Color.rgb(102, 102, 102)

    fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()

    /** 画面全体の背景色をテーマに合わせる */
    fun applyBackground(activity: Activity, root: ViewGroup) {
        root.setBackgroundColor(bg(activity))
        activity.window.decorView.setBackgroundColor(bg(activity))
    }

    /**
     * ステータスバー / ナビゲーションバーの高さ分だけ余白を足す。
     * targetSdk 35 ではコンテンツがバーの下に潜り込み、画面上部が
     * 隠れてしまうため (Asrish v0.1.2 で発生したのと同じ問題。
     * Pab では v0.13 でテーマを NoActionBar にした際に顕在化)。
     * root の基本パディングは 16dp 前提。
     */
    fun applySystemBarInsets(root: ViewGroup) {
        val base = dp(root.context, 16)
        root.setOnApplyWindowInsetsListener { v, insets ->
            v.setPadding(
                base,
                base + insets.systemWindowInsetTop,
                base,
                base + insets.systemWindowInsetBottom
            )
            insets
        }
    }

    /**
     * 角丸カード。title があれば見出しを付ける。
     * 返り値のレイアウトに中身を追加していく。
     */
    fun card(context: Context, title: String?): LinearLayout {
        val layout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(context, 16), dp(context, 12), dp(context, 16), dp(context, 12))
            background = GradientDrawable().apply {
                setColor(cardBg(context))
                cornerRadius = dp(context, 12).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                setMargins(0, 0, 0, dp(context, 12))
            }
        }
        if (title != null) {
            layout.addView(TextView(context).apply {
                text = title
                textSize = 15f
                setTextColor(text(context))
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setPadding(0, 0, 0, dp(context, 8))
            })
        }
        return layout
    }
}
