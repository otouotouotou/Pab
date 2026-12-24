package io.github.otouotouotou.pab

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast

/**
 * アプリ別の編集画面 (v0.4〜)。一覧の行タップで開く。
 * UI は Asrish 準拠のグループカード (v0.7〜)、文言は日英対応 (v0.8〜)。
 *
 * ルールの実物は Download/Pab/<pkg>.txt (v0.7〜)。
 * 作成はフック側 (対象アプリが MediaStore 経由で作る) の担当で、
 * この画面は既存ファイルの読み書きだけを行う。そのため、
 * ファイルがまだ無いアプリでは編集できず、対象アプリを
 * 1 回開くよう案内する (開けば空のファイルが作られる)。
 *
 * 編集はクラス名だけが対象で、世代 (gen=) は保持する。
 */
class AppSettingsActivity : Activity() {

    private lateinit var targetPackage: String
    private lateinit var ruleEdit: EditText
    private lateinit var noteView: TextView
    private var loadedGeneration: Int = 0
    private var loadedReftime: Int = -1

    /** 最後にファイルから読み込んだ (または保存した) ルール本文。
     *  画面復帰時の再読み込みで、ユーザーの未保存編集と区別する */
    private var loadedText: String = ""

    /** 「許可が無いので無効」状態で、許可を取りに行った帰りか.
     *  画面復帰時の作り直しはこの場合だけにする (v0.30.1) */
    private var waitingForAccess: Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        targetPackage = intent.getStringExtra(EXTRA_PACKAGE) ?: run {
            finish()
            return
        }

        val pm = packageManager
        val label = try {
            pm.getApplicationLabel(pm.getApplicationInfo(targetPackage, 0)).toString()
        } catch (t: Throwable) {
            targetPackage
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        Ui.applyBackground(this, root)
        Ui.applySystemBarInsets(root)

        root.addView(TextView(this).apply {
            text = label
            textSize = 20f
            setTextColor(Ui.text(this@AppSettingsActivity))
        })
        root.addView(TextView(this).apply {
            text = targetPackage
            textSize = 12f
            setTextColor(Ui.subText(this@AppSettingsActivity))
            setPadding(0, 0, 0, dp(12))
        })

        // --- カード: ルール ---
        val ruleCard = Ui.card(this, getString(R.string.card_rules))
        ruleEdit = EditText(this).apply {
            hint = "com.example.ads.AdView"
            minLines = 6
            gravity = Gravity.TOP or Gravity.START
            textSize = 13f
            typeface = android.graphics.Typeface.MONOSPACE
            setTextColor(Ui.text(this@AppSettingsActivity))
            setHintTextColor(Ui.subText(this@AppSettingsActivity))
        }
        ruleCard.addView(ruleEdit)

        noteView = TextView(this).apply {
            textSize = 12f
            setTextColor(Ui.subText(this@AppSettingsActivity))
            setPadding(0, dp(8), 0, dp(8))
        }
        ruleCard.addView(noteView)

        val saveButton = Button(this).apply { text = getString(R.string.save_rules) }
        ruleCard.addView(saveButton)
        root.addView(ruleCard)

        val loaded = RuleAccess.load(this, targetPackage)
        when {
            loaded != null -> {
                loadedGeneration = loaded.generation
                loadedReftime = loaded.reftime
                loadedText = loaded.classNames.joinToString("\n")
                ruleEdit.setText(loadedText)
                noteView.text = getString(
                    R.string.note_saved_rules, loaded.classNames.size, targetPackage
                )
            }
            !AppRuleFiles.hasFileAccess() -> {
                waitingForAccess = true
                noteView.text = getString(R.string.note_need_access)
                ruleEdit.isEnabled = false
                saveButton.isEnabled = false
                ruleCard.addView(Button(this).apply {
                    text = getString(R.string.open_permission_settings)
                    setOnClickListener { openFileAccessSettings() }
                })
            }
            else -> {
                noteView.text = getString(R.string.note_not_created)
                ruleEdit.isEnabled = false
                saveButton.isEnabled = false
            }
        }
        saveButton.setOnClickListener {
            val classNames = ruleEdit.text.toString()
                .lines().map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            val ok = RuleAccess.save(
                this, targetPackage, loadedGeneration, classNames, loadedReftime
            )
            if (ok) loadedText = classNames.joinToString("\n")
            Toast.makeText(
                this,
                if (ok) getString(R.string.toast_saved)
                else getString(R.string.toast_save_failed),
                Toast.LENGTH_SHORT
            ).show()
        }

        // --- カード: キャプチャ ---
        val captureCard = Ui.card(this, getString(R.string.card_capture))
        captureCard.addView(Button(this).apply {
            text = getString(R.string.capture_start)
            setOnClickListener {
                // キャプチャモード起動の合図 (世代を進める)。
                // ルールは消さない: 既存ルールはキャプチャ側で
                // 「選択済み」として引き継がれる (v0.26〜)
                ConfigStore.bumpRecapture(this@AppSettingsActivity, targetPackage)
                RemoteConfig.syncFromLocal(this@AppSettingsActivity)
                // フローティングモードで起動と同じく、対象アプリを
                // そのまま起動する (v0.34〜)。起動 Intent が取れない
                // アプリでは従来どおり「次回開いた時にキャプチャ」に倒す
                val launch = packageManager.getLaunchIntentForPackage(targetPackage)
                if (launch == null) {
                    Toast.makeText(
                        this@AppSettingsActivity,
                        getString(R.string.toast_recapture),
                        Toast.LENGTH_SHORT
                    ).show()
                } else {
                    startActivity(launch)
                    Toast.makeText(
                        this@AppSettingsActivity,
                        getString(R.string.capture_started, label),
                        Toast.LENGTH_LONG
                    ).show()
                }
                finish()
            }
        })
        // フローティングモードで起動 (v0.31〜): 対象アプリを、
        // キャプチャ開始ボタン付きで立ち上げる。スクロールした
        // 先の枠をその場でキャプチャするための入口。起動 Intent の
        // extra が印で、1 回限り (普通の起動ではボタンは出ない)
        captureCard.addView(Button(this).apply {
            text = getString(R.string.floating_start)
            setOnClickListener {
                val launch = packageManager.getLaunchIntentForPackage(targetPackage)
                if (launch == null) {
                    Toast.makeText(
                        this@AppSettingsActivity,
                        getString(R.string.launch_failed, label),
                        Toast.LENGTH_LONG
                    ).show()
                    return@setOnClickListener
                }
                launch.putExtra(ConfigStore.FLOAT_EXTRA, true)
                startActivity(launch)
                Toast.makeText(
                    this@AppSettingsActivity,
                    getString(R.string.floating_started, label),
                    Toast.LENGTH_LONG
                ).show()
                finish()
            }
        })
        root.addView(captureCard)

        // 透明化で隠す (v0.35〜): ON の間、このアプリの枠は
        // GONE + 高さ 0 ではなく alpha = 0 で隠れる。枠を消すと
        // レイアウトが崩れるアプリ向けの逃げ道で、場所は残る。
        // 切り替えたら Remote Preferences へ同期する
        val hideStyleCard = Ui.card(this, getString(R.string.card_hide_style))
        hideStyleCard.addView(CheckBox(this).apply {
            text = getString(R.string.setting_alpha_hide)
            isChecked = ConfigStore.alphaHide(this@AppSettingsActivity, targetPackage)
            setOnCheckedChangeListener { _, checked ->
                ConfigStore.setAlphaHide(this@AppSettingsActivity, targetPackage, checked)
                RemoteConfig.syncFromLocal(this@AppSettingsActivity)
            }
        })
        hideStyleCard.addView(TextView(this).apply {
            text = getString(R.string.note_alpha_hide)
            textSize = 12f
            setTextColor(Ui.subText(this@AppSettingsActivity))
        })
        root.addView(hideStyleCard)

        // 描画時再判定の間引き (v0.36.6〜、保存先は v0.36.8〜
        // ルール txt の reftime= 行): 0〜500ms、既定 300ms。
        // スライダーは 50ms 刻み。0 は間引きなし。
        // ルールファイルが無いアプリでは保存先が無いため無効
        val throttleCard = Ui.card(this, getString(R.string.card_draw_throttle))
        val throttleValue = TextView(this).apply {
            textSize = 14f
        }
        fun showThrottle(ms: Int) {
            throttleValue.text = getString(R.string.draw_throttle_value, ms)
        }
        val initialThrottle = if (loadedReftime >= 0) {
            loadedReftime.coerceIn(0, ConfigStore.DRAW_THROTTLE_MAX)
        } else {
            ConfigStore.DRAW_THROTTLE_DEFAULT
        }
        showThrottle(initialThrottle)
        throttleCard.addView(throttleValue)
        throttleCard.addView(SeekBar(this).apply {
            max = ConfigStore.DRAW_THROTTLE_MAX / 50
            progress = initialThrottle / 50
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(
                    seekBar: SeekBar?, progress: Int, fromUser: Boolean
                ) {
                    val ms = progress * 50
                    showThrottle(ms)
                    if (fromUser) {
                        loadedReftime = ms
                        val current = RuleAccess.load(
                            this@AppSettingsActivity, targetPackage
                        )
                        if (current != null) {
                            RuleAccess.save(
                                this@AppSettingsActivity,
                                targetPackage,
                                current.generation,
                                current.classNames,
                                ms
                            )
                        }
                    }
                }

                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
        })
        throttleCard.addView(TextView(this).apply {
            text = getString(R.string.note_draw_throttle)
            textSize = 12f
            setTextColor(Ui.subText(this@AppSettingsActivity))
        })
        root.addView(throttleCard)

        setContentView(ScrollView(this).apply {
            setBackgroundColor(Ui.bg(this@AppSettingsActivity))
            addView(root)
        })
    }

    override fun onResume() {
        super.onResume()
        // 許可を取りに行って戻ってきた場合だけ画面を作り直す。
        // 「ファイル未作成」で無効な場合に作り直すと、同じ状態で
        // 無限に再作成し続けて画面が点滅する (v0.30.1 で修正。
        // Spotify のようにファイルがまだ無いアプリで発生した)
        if (waitingForAccess && AppRuleFiles.hasFileAccess()) {
            recreate()
            return
        }
        if (ruleEdit.isEnabled) reloadRuleText()
    }

    /**
     * キャプチャで追加された行などを、画面に戻ってきた時点で
     * 反映する (開き直さないと見えないと「あれ？」になる)。
     * ユーザーが編集中 (未保存の変更あり) の場合は上書きしない。
     */
    private fun reloadRuleText() {
        val loaded = RuleAccess.load(this, targetPackage) ?: return
        val fileText = loaded.classNames.joinToString("\n")
        if (fileText == loadedText) return
        if (ruleEdit.text.toString() != loadedText) return
        loadedGeneration = loaded.generation
        loadedReftime = loaded.reftime
        loadedText = fileText
        ruleEdit.setText(fileText)
        noteView.text = getString(
            R.string.note_saved_rules, loaded.classNames.size, targetPackage
        )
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

    companion object {
        const val EXTRA_PACKAGE = "package_name"
    }
}
