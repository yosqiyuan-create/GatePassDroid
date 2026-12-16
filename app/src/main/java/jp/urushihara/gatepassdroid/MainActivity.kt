package jp.urushihara.gatepassdroid

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File

/**
 * メイン画面：アプリの一覧とボタン、ログだけ（説明文は置かない。説明は設定と README）。
 * 「インストールの許可」がオフの時だけ、設定画面へのボタンと手順を出す。
 */
class MainActivity : Activity() {

    companion object {
        @Volatile var current: MainActivity? = null
    }

    /** 1つのアプリの行 */
    private inner class Row(var entry: AppEntry) {
        var installed: String? = null
        var latest: GitHub.Release? = null
        var checkError: Boolean = false
        var checking = false
        var busy = false
        var progressText: String? = null
        var progress = -1

        val box = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL }
        val nameView = TextView(this@MainActivity)
        val badge = TextView(this@MainActivity)
        val versions = TextView(this@MainActivity)
        val button = Button(this@MainActivity)
        val bar = ProgressBar(this@MainActivity, null, android.R.attr.progressBarStyleHorizontal)
        val barText = TextView(this@MainActivity)
    }

    private val main = Handler(Looper.getMainLooper())
    private val rows = ArrayList<Row>()
    private lateinit var listBox: LinearLayout
    private lateinit var permitBox: LinearLayout
    private lateinit var logView: TextView
    private lateinit var checkButton: Button
    private var builtChangeCount = -1
    private var checkingAll = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        current = this
        setContentView(buildScreen())
        App.takeCrash(this)?.let { LogBook.add("エラー: 前回アプリが止まりました\n$it") }
        LogBook.listener = { logView.text = it }
        logView.text = LogBook.text()
        rebuildRows()
        // 画面を開いた時に最新を確かめる
        checkAll()
    }

    override fun onResume() {
        super.onResume()
        current = this
        LogBook.listener = { logView.text = it }
        logView.text = LogBook.text()
        updatePermitBox()
        if (Store.changeCount != builtChangeCount) {
            // 設定で一覧やユーザー名が変わった
            rebuildRows()
            checkAll()
        } else {
            refreshInstalled()
        }
    }

    override fun onDestroy() {
        if (current === this) current = null
        super.onDestroy()
    }

    // ---------- 画面 ----------

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun buildScreen(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
        }

        // 上の帯：「ゲートパス by Urushihara v1.0.0」「更新を確認」「設定」
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(8), dp(8))
        }
        val title = TextView(this).apply {
            text = "ゲートパス"
            textSize = 22f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#1565C0"))
        }
        val by = TextView(this).apply {
            text = "  by Urushihara  v${BuildConfig.VERSION_NAME}"
            textSize = 13f
            setTextColor(Color.parseColor("#455A64"))
        }
        val spacer = View(this)
        checkButton = Button(this).apply {
            text = "更新を確認"
            setOnClickListener { checkAll() }
        }
        val settings = Button(this).apply {
            text = "設定"
            setOnClickListener { startActivity(Intent(this@MainActivity, SettingsActivity::class.java)) }
        }
        bar.addView(title)
        bar.addView(by)
        bar.addView(spacer, LinearLayout.LayoutParams(0, 1, 1f))
        bar.addView(checkButton)
        bar.addView(settings)
        root.addView(bar)
        root.addView(View(this).apply { setBackgroundColor(Color.parseColor("#CFD8DC")) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)))

        val scroll = ScrollView(this)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(24))
        }
        permitBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(permitBox)
        content.addView(listBox)

        // ログ（全文）と「全コピー」
        val logHead = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(16), 0, dp(4))
        }
        logHead.addView(TextView(this).apply {
            text = "ログ"
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        logHead.addView(Button(this).apply {
            text = "全コピー"
            setOnClickListener { copy("ゲートパスのログ", LogBook.text()) }
        })
        logHead.addView(Button(this).apply {
            text = "消す"
            setOnClickListener { LogBook.clear() }
        })
        content.addView(logHead)
        logView = TextView(this).apply {
            textSize = 12f
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            setTextColor(Color.parseColor("#212121"))
            setPadding(dp(8), dp(8), dp(8), dp(8))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#F5F5F5"))
                cornerRadius = dp(6).toFloat()
            }
            minHeight = dp(120)
        }
        content.addView(logView)

        scroll.addView(content)
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        App.fitSystemBars(root)
        return root
    }

    /** 「このアプリからのインストールを許可」がオフの時だけ出す案内（手順を順番に、飛ばさずに） */
    private fun updatePermitBox() {
        val allowed = packageManager.canRequestPackageInstalls()
        permitBox.removeAllViews()
        if (allowed) {
            permitBox.visibility = View.GONE
            return
        }
        permitBox.visibility = View.VISIBLE
        permitBox.setPadding(dp(12), dp(10), dp(12), dp(10))
        permitBox.background = GradientDrawable().apply {
            setColor(Color.parseColor("#FFF3E0"))
            setStroke(dp(2), Color.parseColor("#E65100"))
            cornerRadius = dp(8).toFloat()
        }
        permitBox.addView(TextView(this).apply {
            text = "「このアプリからのインストール」が許可されていません"
            textSize = 16f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#BF360C"))
        })
        val steps = listOf(
            "1. 下の「設定画面を開く」を押す",
            "2. 開いた画面で「ゲートパス」が出ていることを確かめる",
            "3. 「この提供元のアプリを許可」（機種によっては「不明なアプリのインストールを許可」）のスイッチを押してオンにする",
            "4. 端末の「戻る」を押してゲートパスに戻る",
            "5. この案内が消えたら完了。入れたいアプリの「インストール」または「更新」をもう一度押す",
        )
        steps.forEach { s ->
            permitBox.addView(TextView(this).apply {
                text = s
                textSize = 15f
                setTextColor(Color.parseColor("#212121"))
                setPadding(0, dp(4), 0, 0)
            })
        }
        permitBox.addView(Button(this).apply {
            text = "設定画面を開く"
            setOnClickListener { openInstallPermission() }
        })
        (permitBox.layoutParams as? LinearLayout.LayoutParams)?.bottomMargin = dp(8)
    }

    private fun openInstallPermission() {
        try {
            startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
        } catch (e: Throwable) {
            LogBook.error("設定画面を開けませんでした", e)
            try {
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            } catch (_: Throwable) {
            }
        }
    }

    private fun rebuildRows() {
        val old = rows.associateBy { it.entry.repo }
        rows.clear()
        listBox.removeAllViews()
        for (e in Store.apps(this)) {
            val r = old[e.repo]?.also { it.entry = e } ?: makeRow(e)
            (r.box.parent as? ViewGroup)?.removeView(r.box)
            rows += r
            listBox.addView(r.box, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8)
            })
            r.installed = installedVersion(r.entry)
            render(r)
        }
        // 初めて開いた時は Store.apps() が最初の4つを保存して数が進むので、読み終わった後の数を覚える
        builtChangeCount = Store.changeCount
    }

    private fun makeRow(e: AppEntry): Row {
        val r = Row(e)
        r.box.setPadding(dp(12), dp(10), dp(12), dp(10))
        r.box.background = GradientDrawable().apply {
            setColor(Color.WHITE)
            setStroke(dp(1), Color.parseColor("#B0BEC5"))
            cornerRadius = dp(8).toFloat()
        }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        r.nameView.textSize = 18f
        r.nameView.setTypeface(r.nameView.typeface, Typeface.BOLD)
        r.nameView.setTextColor(Color.parseColor("#212121"))
        top.addView(r.nameView, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        r.badge.textSize = 14f
        r.badge.setTypeface(r.badge.typeface, Typeface.BOLD)
        r.badge.setPadding(dp(10), dp(4), dp(10), dp(4))
        top.addView(r.badge)
        r.box.addView(top)

        val mid = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        r.versions.textSize = 15f
        r.versions.setTextColor(Color.parseColor("#37474F"))
        mid.addView(r.versions, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        r.button.setOnClickListener { startInstall(r) }
        mid.addView(r.button)
        r.box.addView(mid)

        r.bar.max = 100
        r.box.addView(r.bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        r.barText.textSize = 13f
        r.barText.setTextColor(Color.parseColor("#1565C0"))
        r.box.addView(r.barText)
        return r
    }

    private fun badgeStyle(v: TextView, text: String, bg: String, fg: String = "#FFFFFF") {
        v.text = text
        v.setTextColor(Color.parseColor(fg))
        v.background = GradientDrawable().apply {
            setColor(Color.parseColor(bg))
            cornerRadius = dp(12).toFloat()
        }
        v.visibility = View.VISIBLE
    }

    private fun render(r: Row) {
        r.nameView.text = if (r.entry.name != r.entry.repo) "${r.entry.name}（${r.entry.repo}）" else r.entry.name
        val inst = when {
            r.installed != null -> r.installed!!
            r.entry.pkg == null -> "不明"
            else -> "なし"
        }
        val latest = when {
            r.latest != null -> r.latest!!.version
            r.checking -> "確認中…"
            r.checkError -> "確認できません"
            else -> "-"
        }
        r.versions.text = "入っている: $inst　　最新: $latest"

        val lt = r.latest
        val hasUpdate = lt != null && r.installed != null && GitHub.isNewer(lt.version, r.installed!!)
        when {
            r.busy -> badgeStyle(r.badge, "作業中", "#1565C0")
            r.checking && lt == null -> badgeStyle(r.badge, "確認中", "#90A4AE")
            r.installed == null && r.entry.pkg != null -> badgeStyle(r.badge, "未インストール", "#616161")
            r.installed == null -> badgeStyle(r.badge, "未インストール？", "#616161")
            r.checkError && lt == null -> badgeStyle(r.badge, "確認できません", "#C62828")
            hasUpdate -> badgeStyle(r.badge, "★ 更新あり", "#E65100")
            lt != null -> badgeStyle(r.badge, "最新", "#E8F5E9", "#2E7D32")
            else -> r.badge.visibility = View.INVISIBLE
        }
        if (hasUpdate) {
            (r.box.background as? GradientDrawable)?.apply {
                setColor(Color.parseColor("#FFF3E0")); setStroke(dp(2), Color.parseColor("#E65100"))
            }
        } else {
            (r.box.background as? GradientDrawable)?.apply {
                setColor(Color.WHITE); setStroke(dp(1), Color.parseColor("#B0BEC5"))
            }
        }

        val upToDate = lt != null && r.installed != null && !hasUpdate
        r.button.text = when {
            r.busy -> "作業中…"
            r.installed == null -> "インストール"
            upToDate -> "最新です"
            else -> "更新"
        }
        r.button.isEnabled = !r.busy && !upToDate

        if (r.progressText != null) {
            r.bar.visibility = View.VISIBLE
            r.barText.visibility = View.VISIBLE
            r.bar.isIndeterminate = r.progress < 0
            if (r.progress >= 0) r.bar.progress = r.progress
            r.barText.text = r.progressText
        } else {
            r.bar.visibility = View.GONE
            r.barText.visibility = View.GONE
        }
    }

    private fun installedVersion(e: AppEntry): String? =
        Installer.installedInfo(this, e.pkg)?.let { it.versionName ?: "?" }

    private fun refreshInstalled() {
        rows.forEach {
            it.installed = installedVersion(it.entry)
            render(it)
        }
    }

    // ---------- 更新の確認 ----------

    private fun checkAll() {
        if (checkingAll) return
        checkingAll = true
        checkButton.isEnabled = false
        val user = Store.user(this)
        val targets = rows.toList()
        targets.forEach { it.checking = true; it.checkError = false; render(it) }
        LogBook.add("更新を確認します（GitHub: $user、${targets.size}件）")
        Thread {
            for (r in targets) {
                try {
                    if (r.entry.pkg == null) {
                        val pkg = GitHub.findPackage(user, r.entry.repo)
                        if (pkg != null) {
                            Store.setPackage(this, r.entry.repo, pkg)
                            r.entry = r.entry.copy(pkg = pkg)
                        }
                    }
                    val rel = GitHub.latest(user, r.entry.repo)
                    main.post {
                        r.latest = rel
                        r.checking = false
                        r.installed = installedVersion(r.entry)
                        render(r)
                        val inst = r.installed ?: "なし"
                        val state = when {
                            r.installed == null -> "未インストール"
                            GitHub.isNewer(rel.version, r.installed!!) -> "更新あり"
                            else -> "最新"
                        }
                        LogBook.add("${r.entry.name}: 入っている $inst / 最新 ${rel.version} → $state")
                        if (rel.apkUrl == null) {
                            LogBook.add("エラー: " + noApkText(user, r.entry, rel))
                        }
                    }
                } catch (e: Throwable) {
                    main.post {
                        r.checking = false
                        r.checkError = true
                        render(r)
                    }
                    LogBook.error("${r.entry.name}（${r.entry.repo}）の最新を確認できませんでした", e)
                }
            }
            main.post {
                checkingAll = false
                checkButton.isEnabled = true
                LogBook.add("終了")
            }
        }.start()
    }

    private fun noApkText(user: String, e: AppEntry, rel: GitHub.Release): String =
        "「${e.name}」の最新リリース ${rel.tag} に APK がありません。\n" +
            "repo: https://github.com/$user/${e.repo}\n" +
            "リリース: ${rel.pageUrl}\n" +
            "添付ファイル: " + (if (rel.assetNames.isEmpty()) "（なし）" else rel.assetNames.joinToString(", ")) + "\n" +
            App.deviceLine()

    // ---------- インストールと更新 ----------

    private fun startInstall(r: Row) {
        if (r.busy) return
        val name = r.entry.name
        LogBook.add("「$name」を入れます")
        if (!packageManager.canRequestPackageInstalls()) {
            updatePermitBox()
            LogBook.add("エラー: このアプリからのインストールが許可されていません。画面の上の案内の手順で許可してから、もう一度押してください。")
            LogBook.add("終了")
            return
        }
        r.busy = true
        r.progress = -1
        r.progressText = "準備中…"
        render(r)
        val user = Store.user(this)
        val appCtx = applicationContext
        Thread {
            try {
                val rel = GitHub.latest(user, r.entry.repo)
                main.post { r.latest = rel; render(r) }
                val url = rel.apkUrl
                if (url == null) {
                    finishRow(r)
                    LogBook.add("エラー: " + noApkText(user, r.entry, rel))
                    LogBook.add("終了")
                    return@Thread
                }
                LogBook.add("ダウンロード開始: ${rel.apkName}（${mb(rel.size)}）\n$url")
                val dir = File(cacheDir, "apk").apply { mkdirs() }
                dir.listFiles()?.forEach { it.delete() }  // 前の APK は消す（端末の空きを使い切らないように）
                val apk = File(dir, "${r.entry.repo}.apk")
                Installer.download(url, rel.size, apk) { p, done ->
                    r.progress = p
                    r.progressText = if (p >= 0) "ダウンロード中 $p%（${mb(done)} / ${mb(rel.size)}）" else "ダウンロード中（${mb(done)}）"
                    render(r)
                }
                LogBook.add("ダウンロード完了: ${apk.name}（${mb(apk.length())}）")
                main.post { r.progress = -1; r.progressText = "確かめています…"; render(r) }

                val info = Installer.archiveInfo(appCtx, apk)
                LogBook.add("APK の中身: ${info.packageName} ${info.versionName}（versionCode ${Installer.versionCodeOf(info)}）")
                if (r.entry.pkg != null && r.entry.pkg != info.packageName) {
                    LogBook.add("注意: 一覧のパッケージ名（${r.entry.pkg}）と APK のパッケージ名（${info.packageName}）が違います。APK の方を使います")
                }
                if (r.entry.pkg != info.packageName) {
                    Store.setPackage(appCtx, r.entry.repo, info.packageName)
                    r.entry = r.entry.copy(pkg = info.packageName)
                }
                LogBook.add(Installer.check(appCtx, name, info))

                main.post { r.progressText = "インストールの確認画面を待っています…"; render(r) }
                if (info.packageName == packageName) LogBook.add("ゲートパス自身を更新します。入れ終わるとゲートパスは一度閉じます。開き直してください")
                Installer.install(appCtx, apk, info.packageName, r.entry.repo, name)
                // この後は InstallResultReceiver が結果をログに出し、installFinished を呼ぶ
            } catch (e: SignatureMismatchException) {
                finishRow(r)
                LogBook.add("警告: " + e.message)
                LogBook.add("終了")
                main.post { warn("署名が違うため止めました", e.message ?: "") }
            } catch (e: DowngradeException) {
                finishRow(r)
                LogBook.add("警告: " + e.message)
                LogBook.add("終了")
                main.post { warn("古い版のため止めました", e.message ?: "") }
            } catch (e: Throwable) {
                finishRow(r)
                LogBook.error("「$name」を入れられませんでした", e)
                LogBook.add("終了")
            }
        }.start()
    }

    private fun finishRow(r: Row) {
        main.post {
            r.busy = false
            r.progressText = null
            r.installed = installedVersion(r.entry)
            render(r)
        }
    }

    /** インストーラーの結果が来た時（InstallResultReceiver から） */
    fun installFinished(repo: String) {
        rows.firstOrNull { it.entry.repo == repo }?.let { finishRow(it) }
    }

    private fun warn(title: String, msg: String) {
        if (isFinishing) return
        AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(msg)
            .setPositiveButton("閉じる", null)
            .setNeutralButton("全文をコピー") { _, _ -> copy(title, msg) }
            .show()
    }

    private fun mb(bytes: Long): String =
        if (bytes < 0) "大きさ不明" else String.format("%.1f MB", bytes / 1024.0 / 1024.0)

    private fun copy(label: String, text: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText(label, text))
        Toast.makeText(this, "コピーしました（${text.length}文字）", Toast.LENGTH_SHORT).show()
    }
}
