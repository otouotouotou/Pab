package io.github.otouotouotou.pab

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore

/**
 * フック側専用: 対象アプリの中に保存する状態。
 *
 * 保存先は Download/Pab/<対象パッケージ名>.txt の 1 つだけ。
 * 未公開の間は過去の保存先からの移行ロジックを持たない
 * (v0.9 で削除。開発中の移行は v0.8 までに完了済み)。
 *
 * Download を選んだ理由: HyperOS では他アプリの Android/data を、
 * 許可があっても設定アプリから読めず (SAF のファイル選択からも
 * data フォルダ自体が隠される)、実物を編集できなかった。
 * Download は通常の共有領域なので、設定アプリが許可
 * (All Files Access) で直接読み書きできる。
 *
 * フック側の読み書きは MediaStore 経由で行う。対象アプリは
 * 自分が作った MediaStore エントリには権限なしで読み書き
 * できるため、対象アプリに保存用権限は要らない。
 * 注意: ファイルの「作成」は必ずフック側 (対象アプリ) が行う。
 * 設定アプリが先に同名ファイルを作ると、そのファイルは
 * 対象アプリ側から見えなくなる (MediaStore の所有者単位の
 * 可視性のため)。そのため、状態が無い場合は読み込み時に
 * 空の状態を書き込んでファイルを作る。
 *
 * ファイル形式:
 *   1 行目: gen=<適用済みの再キャプチャ世代>
 *   2 行目以降: ルール (1 行に 1 つ)。「クラス名」または
 *   「クラス名@幅x高さ」(サイズ付きは v0.33〜。キャプチャで
 *   掴んだサイズも記録し、除去は両方一致する View だけに効く)
 */
object HookState {

    private const val DOWNLOAD_DIR = "Download/Pab"

    data class State(
        val generation: Int,
        val ruleClasses: List<String>,
        // 描画時再判定の間引き時間 ms (v0.36.8〜、ルール txt 併記)。
        // -1 は未設定で、フック側で既定 300ms に倒す
        val reftime: Int = -1
    )

    /** 直近の read の出所と場所 (診断用。MainHook がログに出す) */
    var lastSource: String = "none"
        private set
    var lastPath: String = ""
        private set

    private fun downloadDisplayName(context: Context): String =
        context.packageName + ".txt"

    /** 自分 (対象アプリ) が作った Download のエントリを探す */
    private fun findDownloadUri(context: Context): Uri? {
        if (Build.VERSION.SDK_INT < 29) return null
        return try {
            val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
            val projection = arrayOf(MediaStore.MediaColumns._ID)
            val selection = "${MediaStore.MediaColumns.RELATIVE_PATH}=? AND " +
                "${MediaStore.MediaColumns.DISPLAY_NAME}=?"
            val args = arrayOf("$DOWNLOAD_DIR/", downloadDisplayName(context))
            context.contentResolver.query(collection, projection, selection, args, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val id = cursor.getLong(0)
                        ContentUris.withAppendedId(collection, id)
                    } else {
                        null
                    }
                }
        } catch (t: Throwable) {
            null
        }
    }

    private fun readDownload(context: Context, uri: Uri): State? {
        return try {
            val text = context.contentResolver.openInputStream(uri)?.use { input ->
                input.readBytes().toString(Charsets.UTF_8)
            } ?: return null
            parseText(text)
        } catch (t: Throwable) {
            null
        }
    }

    private fun writeDownload(context: Context, state: State): Boolean {
        if (Build.VERSION.SDK_INT < 29) return false
        val text = formatText(state.generation, state.ruleClasses, state.reftime)
        return try {
            val resolver = context.contentResolver
            val existing = findDownloadUri(context)
            if (existing != null) {
                resolver.openOutputStream(existing, "wt")?.use { out ->
                    out.write(text.toByteArray(Charsets.UTF_8))
                } != null
            } else {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, downloadDisplayName(context))
                    put(MediaStore.MediaColumns.RELATIVE_PATH, "$DOWNLOAD_DIR/")
                    put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                    ?: return false
                val written = resolver.openOutputStream(uri, "wt")?.use { out ->
                    out.write(text.toByteArray(Charsets.UTF_8))
                } != null
                val clear = ContentValues().apply {
                    put(MediaStore.MediaColumns.IS_PENDING, 0)
                }
                resolver.update(uri, clear, null, null)
                written
            }
        } catch (t: Throwable) {
            false
        }
    }

    fun read(context: Context): State {
        lastPath = "$DOWNLOAD_DIR/${downloadDisplayName(context)} (mediastore)"

        findDownloadUri(context)?.let { uri ->
            readDownload(context, uri)?.let {
                lastSource = "download"
                return it
            }
        }

        // 何も無い: 空の状態を Download に作る (設定アプリが
        // 後から実物を編集できるよう、ファイルの作成は
        // 必ずこちら側で済ませておく)
        val empty = State(0, emptyList())
        lastSource = if (writeDownload(context, empty)) "download-created" else "none"
        return empty
    }

    fun write(
        context: Context,
        generation: Int,
        ruleClasses: Collection<String>,
        reftime: Int = -1
    ): Boolean {
        return writeDownload(context, State(generation, ruleClasses.toList(), reftime))
    }

    // ---- 形式 ----

    private fun parseText(text: String): State {
        var generation = 0
        var reftime = -1
        val classes = ArrayList<String>()
        for (line in text.lines()) {
            val trimmed = line.trim()
            when {
                trimmed.startsWith("gen=") ->
                    generation = trimmed.removePrefix("gen=").toIntOrNull() ?: 0
                trimmed.startsWith("reftime=") ->
                    reftime = trimmed.removePrefix("reftime=").toIntOrNull() ?: -1
                trimmed.isNotEmpty() -> classes.add(trimmed)
            }
        }
        return State(generation, classes, reftime)
    }

    private fun formatText(
        generation: Int,
        ruleClasses: List<String>,
        reftime: Int = -1
    ): String = buildString {
        append("gen=").append(generation).append('\n')
        if (reftime >= 0) append("reftime=").append(reftime).append('\n')
        for (name in ruleClasses) append(name).append('\n')
    }
}
