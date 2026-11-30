package io.github.otouotouotou.pab

import android.os.Environment
import java.io.File

/**
 * 設定アプリ専用: ルールファイルへの直接読み書き。
 *
 * v0.7〜 ルールファイルは Download/Pab/<pkg>.txt。
 * v0.4〜v0.5 は対象アプリの Android/data 配下に置いていたが、
 * HyperOS では許可 (All Files Access) があっても他アプリの
 * Android/data を読めず、SAF のファイル選択からも data
 * フォルダ自体が隠されて届かなかった。Download は通常の
 * 共有領域なので、許可があれば直接読み書きできる。
 *
 * ファイルの作成はフック側 (対象アプリ) が MediaStore 経由で
 * 行う決まり (HookState 参照)。ここでは既存ファイルの
 * 読み書きだけを担当する。
 *
 * ファイル形式は HookState と同じ:
 *   1 行目: gen=<世代>、2 行目以降: ルール (1 行に 1 つ)。
 *   ルールは「クラス名」または「クラス名@幅x高さ」(v0.33〜)
 * 編集では gen を保持したままルールだけを書き換える。
 * 行はそのまま通すだけなので、サイズ付き形式も壊さない。
 *
 * フック側プロセスからは参照しないこと。
 */
object AppRuleFiles {

    fun hasFileAccess(): Boolean = Environment.isExternalStorageManager()

    fun fileFor(packageName: String): File =
        File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "Pab/$packageName.txt"
        )

    /** ルールを (世代, クラス名一覧) で読む。ファイルが無ければ null */
    fun readRule(packageName: String): Pair<Int, List<String>>? {
        val file = fileFor(packageName)
        if (!file.exists()) return null
        return try {
            var generation = 0
            val classes = ArrayList<String>()
            for (line in file.readLines()) {
                val trimmed = line.trim()
                if (trimmed.startsWith("gen=")) {
                    generation = trimmed.removePrefix("gen=").toIntOrNull() ?: 0
                } else if (trimmed.isNotEmpty()) {
                    classes.add(trimmed)
                }
            }
            generation to classes
        } catch (t: Throwable) {
            null
        }
    }

    /** 世代を保持してクラス名だけを書き換える */
    fun writeRule(packageName: String, generation: Int, classNames: List<String>): Boolean {
        return try {
            val file = fileFor(packageName)
            file.parentFile?.mkdirs()
            val text = buildString {
                append("gen=").append(generation).append('\n')
                for (name in classNames) append(name).append('\n')
            }
            file.writeText(text)
            true
        } catch (t: Throwable) {
            false
        }
    }

}
