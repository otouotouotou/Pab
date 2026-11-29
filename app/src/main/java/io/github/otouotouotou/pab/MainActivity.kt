package io.github.otouotouotou.pab

import android.app.Activity
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.PopupMenu
import android.widget.TextView

/**
 * Pab の設定画面 (アプリ側)。
 *
 * UI は Asrish 準拠 (v0.7〜): グループカード、ダーク時は
 * AMOLED 純黒、設定済みアプリは一覧の上段 + グレー行、
 * 並び順は ☰ メニューから切り替える。文言は日英対応 (v0.8〜)。
 *
 * - 一覧に出るのは LSPosed のスコープに入っているアプリだけ
 *   (v0.25〜、easy to use のための整理。それまでは全アプリ表示 +
 *   チェック式だった)。対象の追加/除外は LSPosed 側のスコープで
 *   行う。一覧に ON/OFF は無い
 * - ルールの実物は Download/Pab/<pkg>.txt (フック側が
 *   MediaStore 経由で作成、設定アプリは許可で直接読み書き)
 * - 行タップでアプリ別編集画面 (AppSettingsActivity) を開く
 */
class MainActivity : Activity() {

    data class AppEntry(
        val label: String,
        val packageName: String,
        /** ルールが 1 件以上あるか (グレー行と「設定済みを上に」用) */
        val configured: Boolean,
        val ruleCount: Int,
        val firstInstallTime: Long,
        val sizeBytes: Long
    )

    private lateinit var listView: ListView
    private lateinit var adapter: AppAdapter
    private lateinit var banner: TextView
    private var allApps: List<AppEntry> = emptyList()
    private var query: String = ""

    /** 並び順と「設定済みを上」(Asrish と同じ方式・同じ保存キー) */
    private var sortMode: Int = SORT_NAME
    private var configuredFirst: Boolean = true

    /** 純粋なシステムアプリを一覧に出すか (既定は隠す、v0.29〜) */
    private var showSystemApps: Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val uiPrefs = getSharedPreferences("ui_prefs", MODE_PRIVATE)
        sortMode = uiPrefs.getInt("sort_mode", SORT_NAME)
        configuredFirst = uiPrefs.getBoolean("configured_first", true)
        showSystemApps = uiPrefs.getBoolean("show_system_apps", false)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        Ui.applyBackground(this, root)
        Ui.applySystemBarInsets(root)

        // --- タイトル行 + ☰ メニュー ---
        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        titleRow.addView(TextView(this).apply {
            text = "Pab"
            textSize = 22f
            setTextColor(Ui.text(this@MainActivity))
            layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
            )
        })
        titleRow.addView(TextView(this).apply {
            text = "☰"
            textSize = 22f
            setTextColor(Ui.text(this@MainActivity))
            setPadding(dp(12), dp(4), dp(12), dp(4))
            setOnClickListener { showMenu(it) }
        })
        root.addView(titleRow)

        root.addView(TextView(this).apply {
            text = getString(R.string.main_description)
            textSize = 13f
            setTextColor(Ui.subText(this@MainActivity))
            setPadding(0, dp(4), 0, dp(12))
        })

        // --- 検索 (v0.5〜) ---
        root.addView(EditText(this).apply {
            hint = getString(R.string.search_hint)
            setTextColor(Ui.text(this@MainActivity))
            setHintTextColor(Ui.subText(this@MainActivity))
            textSize = 14f
            setSingleLine(true)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    query = s?.toString()?.trim().orEmpty()
                    applyFilter()
                }
            })
        })

        // --- ファイルアクセス許可のバナー ---
        banner = TextView(this).apply {
            text = getString(R.string.banner_files_access)
            textSize = 13f
            setTextColor(Ui.text(this@MainActivity))
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(Ui.cardBg(this@MainActivity))
                cornerRadius = dp(12).toFloat()
            }
            setOnClickListener { openFileAccessSettings() }
        }
        root.addView(banner)

        adapter = AppAdapter()
        listView = ListView(this).apply {
            adapter = this@MainActivity.adapter
            dividerHeight = 1
        }
        root.addView(listView)

        setContentView(root)

        // フレームワーク接続が完了したら一覧を取り直す
        // (接続前はスコープが分からず一覧が空になるため)
        RemoteConfig.onBound = {
            runOnUiThread { if (!isFinishing) loadApps() }
        }
    }

    override fun onDestroy() {
        RemoteConfig.onBound = null
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        banner.visibility = if (AppRuleFiles.hasFileAccess()) View.GONE else View.VISIBLE
        loadApps()
    }

    /**
     * ☰ メニュー (Asrish と同じ構成): 並び順はサブメニューで
     * ラジオ式に選択、「設定済みを上に」はソート順とは独立した
     * チェック項目。
     */
    private fun showMenu(anchor: View) {
        val popup = PopupMenu(this, anchor)
        val menu = popup.menu
        val sortSub = menu.addSubMenu(0, MENU_SORT, 0, getString(R.string.menu_sort_order))
        sortSub.add(GROUP_SORT, SORT_NAME, 0, getString(R.string.sort_name))
        sortSub.add(GROUP_SORT, SORT_DATE, 1, getString(R.string.sort_date))
        sortSub.add(GROUP_SORT, SORT_SIZE, 2, getString(R.string.sort_size))
        sortSub.setGroupCheckable(GROUP_SORT, true, true)
        sortSub.findItem(sortMode)?.isChecked = true
        val cf = menu.add(0, MENU_CONFIGURED_FIRST, 1, getString(R.string.menu_configured_first))
        cf.isCheckable = true
        cf.isChecked = configuredFirst
        val ss = menu.add(0, MENU_SHOW_SYSTEM, 2, getString(R.string.menu_show_system))
        ss.isCheckable = true
        ss.isChecked = showSystemApps
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                SORT_NAME, SORT_DATE, SORT_SIZE -> {
                    sortMode = item.itemId
                    getSharedPreferences("ui_prefs", MODE_PRIVATE)
                        .edit().putInt("sort_mode", sortMode).apply()
                    applyFilter()
                }
                MENU_CONFIGURED_FIRST -> {
                    configuredFirst = !configuredFirst
                    getSharedPreferences("ui_prefs", MODE_PRIVATE)
                        .edit().putBoolean("configured_first", configuredFirst).apply()
                    applyFilter()
                }
                MENU_SHOW_SYSTEM -> {
                    showSystemApps = !showSystemApps
                    getSharedPreferences("ui_prefs", MODE_PRIVATE)
                        .edit().putBoolean("show_system_apps", showSystemApps).apply()
                    loadApps()
                }
                else -> return@setOnMenuItemClickListener false
            }
            true
        }
        popup.show()
    }

    private fun loadApps() {
        val pm = packageManager
        // 一覧は LSPosed のスコープに入っているアプリだけ (v0.25〜)
        val scope = RemoteConfig.scopePackages()
        val entries = ArrayList<AppEntry>()
        for (pkg in scope) {
            // 自分自身は対象にしない
            if (pkg == packageName) continue
            val info = try {
                pm.getApplicationInfo(pkg, 0)
            } catch (t: Throwable) {
                continue // スコープに残っているが未インストール等
            }
            // 純粋なシステムアプリは既定で隠す (Asrish と同じ線引き。
            // ☰ の「システムアプリを表示」で切り替え、v0.29〜)
            if (!showSystemApps &&
                info.flags and ApplicationInfo.FLAG_SYSTEM != 0 &&
                info.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP == 0
            ) {
                continue
            }
            val label = pm.getApplicationLabel(info).toString()
            val installTime = try {
                pm.getPackageInfo(pkg, 0).firstInstallTime
            } catch (t: Throwable) {
                0L
            }
            val size = try {
                java.io.File(info.sourceDir).length()
            } catch (t: Throwable) {
                0L
            }
            val ruleCount = RuleAccess.load(this, pkg)?.classNames?.size ?: 0
            entries.add(
                AppEntry(
                    label = label,
                    packageName = pkg,
                    configured = ruleCount > 0,
                    ruleCount = ruleCount,
                    firstInstallTime = installTime,
                    sizeBytes = size
                )
            )
        }
        allApps = entries
        applyFilter()
    }

    /**
     * 検索で絞り込み、選んだ並び順で並べる (Asrish と同じ処理)。
     * 日付 = インストール日時の新しい順、サイズ = APK サイズの
     * 大きい順。「設定済みを上に」は並び順とは独立で、安定ソート
     * により選んだ並びを保ったまま設定済みだけが上に寄る。
     */
    private fun applyFilter() {
        val filtered = if (query.isEmpty()) {
            allApps
        } else {
            allApps.filter {
                it.label.contains(query, ignoreCase = true) ||
                    it.packageName.contains(query, ignoreCase = true)
            }
        }
        val baseSorted = when (sortMode) {
            SORT_DATE -> filtered.sortedByDescending { it.firstInstallTime }
            SORT_SIZE -> filtered.sortedByDescending { it.sizeBytes }
            else -> filtered.sortedWith(
                compareBy(String.CASE_INSENSITIVE_ORDER) { it.label }
            )
        }
        val sorted = if (configuredFirst) {
            baseSorted.sortedBy { if (it.configured) 0 else 1 }
        } else {
            baseSorted
        }
        adapter.submit(sorted)
    }

    private fun openFileAccessSettings() {
        val intent = Intent(
            Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
            Uri.parse("package:$packageName")
        )
        try {
            startActivity(intent)
        } catch (t: Throwable) {
            startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private inner class AppAdapter : BaseAdapter() {
        private var items: List<AppEntry> = emptyList()

        fun submit(newItems: List<AppEntry>) {
            items = newItems
            notifyDataSetChanged()
        }

        override fun getCount(): Int = items.size
        override fun getItem(position: Int): AppEntry = items[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val entry = items[position]
            val row = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(8), dp(10), dp(8), dp(10))
                // 設定済みアプリはグレー行 (Asrish v0.10.10 と同じ)
                if (entry.configured) {
                    setBackgroundColor(Ui.cardBg(this@MainActivity))
                }
            }

            // アプリアイコン (Asrish のアプリ選択画面と同じ並び)
            row.addView(ImageView(this@MainActivity).apply {
                layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)).apply {
                    marginEnd = dp(12)
                }
                try {
                    setImageDrawable(
                        packageManager.getApplicationIcon(entry.packageName)
                    )
                } catch (t: Throwable) {
                    // アイコンが取れないアプリは空欄のまま
                }
            })

            val texts = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
                )
            }
            texts.addView(TextView(this@MainActivity).apply {
                text = entry.label
                textSize = 16f
                setTextColor(Ui.text(this@MainActivity))
            })
            texts.addView(TextView(this@MainActivity).apply {
                text = entry.packageName + when {
                    entry.ruleCount > 0 -> "  " + getString(
                        R.string.row_rules_count, entry.ruleCount
                    )
                    AppRuleFiles.hasFileAccess() -> "  " + getString(R.string.row_no_rules)
                    else -> ""
                }
                textSize = 12f
                setTextColor(Ui.subText(this@MainActivity))
            })
            row.addView(texts)

            // 行タップでアプリ別編集画面を開く
            row.setOnClickListener {
                val intent = Intent(this@MainActivity, AppSettingsActivity::class.java)
                    .putExtra(AppSettingsActivity.EXTRA_PACKAGE, entry.packageName)
                startActivity(intent)
            }
            return row
        }
    }

    companion object {
        // Asrish と同じ値・同じ保存キー (sort_mode / configured_first)
        private const val SORT_NAME = 0
        private const val SORT_DATE = 1
        private const val SORT_SIZE = 2
        private const val GROUP_SORT = 1
        private const val MENU_SORT = 100
        private const val MENU_CONFIGURED_FIRST = 101
        private const val MENU_SHOW_SYSTEM = 102
    }
}
