package jp.urushihara.gatepassdroid

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * メイン画面：アプリの一覧とボタン、ログだけ（説明文は置かない。説明は設定と README）。
 * 「インストールの許可」がオフの時だけ、設定画面へのボタンと手順を出す。
 */
class MainActivity : Activity() {

    companion object {
        @Volatile var current: MainActivity? = null
        /** ダウンロード済み・選んだ APK をインストールする時の目印 */
        const val FILE_KEY = "file:"
        private const val REQ_STORAGE = 11
        private const val REQ_PICK = 12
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
    /** GitHub の回数制限の解除時刻（ミリ秒。0＝当たっていない） */
    private var rateLimitUntil = 0L
    private lateinit var rateBox: TextView
    private lateinit var dlBox: LinearLayout
    private lateinit var scrollView: ScrollView
    private var dlVisible = false
    private var dlPermAsked = false
    private var dlBusy = false
    private var dlScanning = false
    private var dlItems: List<FoundApk> = emptyList()
    /** null＝まだ探していない、それ以外は画面に出す一言 */
    private var dlStatus: String? = null
    private var dlDenied = false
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
        updateRateBox()
        if (dlVisible && dlPermAsked) {
            // 「すべてのファイルへのアクセス」の設定画面から戻ってきた
            dlPermAsked = false
            if (Downloads.hasPermission(this)) scanDownloads() else downloadsDenied()
        }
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

        // 上の帯：「ゲートパス by Urushihara v1.2.2」、その下に「更新を確認」「ダウンロード済みを探す」「設定」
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
        val findButton = Button(this).apply {
            text = "ダウンロード済みを探す"
            setOnClickListener { openDownloads() }
        }
        bar.addView(title)
        bar.addView(by)
        bar.addView(spacer, LinearLayout.LayoutParams(0, 1, 1f))
        root.addView(bar)
        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
            setPadding(dp(8), 0, dp(8), dp(4))
        }
        buttons.addView(checkButton)
        buttons.addView(findButton)
        buttons.addView(settings)
        root.addView(buttons)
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
        dlBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        rateBox = TextView(this).apply {
            visibility = View.GONE
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#B71C1C"))
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#FFEBEE"))
                setStroke(dp(2), Color.parseColor("#C62828"))
                cornerRadius = dp(8).toFloat()
            }
            setTextIsSelectable(true)
        }
        content.addView(rateBox)
        content.addView(permitBox)
        content.addView(dlBox)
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
        scrollView = scroll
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
        val old = rows.associateBy { it.entry.key }
        rows.clear()
        listBox.removeAllViews()
        for (e in Store.apps(this)) {
            val r = old[e.key]?.also { it.entry = e } ?: makeRow(e)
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
        val where = when {
            r.entry.repoUnknown -> "repo名不明"
            r.entry.owner != null -> "${r.entry.owner}/${r.entry.repo}"
            else -> r.entry.repo
        }
        r.nameView.text = if (r.entry.name != where) "${r.entry.name}（$where）" else r.entry.name
        val inst = when {
            r.installed != null -> r.installed!!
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
            r.entry.repoUnknown -> badgeStyle(r.badge, "repo名が分かりません", "#90A4AE")
            r.busy -> badgeStyle(r.badge, "作業中", "#1565C0")
            r.checking && lt == null -> badgeStyle(r.badge, "確認中", "#90A4AE")
            lt != null && lt.apks.isEmpty() -> badgeStyle(r.badge, "APKがありません", "#C62828")
            r.installed == null -> badgeStyle(r.badge, "未インストール", "#616161")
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
        val noApk = lt != null && lt.apks.isEmpty()
        r.button.text = when {
            r.entry.repoUnknown -> "repo名不明"
            r.busy -> "作業中…"
            noApk -> "APKがありません"
            r.installed == null -> "インストール"
            upToDate -> "最新です"
            else -> "更新"
        }
        r.button.isEnabled = !r.busy && !upToDate && !noApk && !r.entry.repoUnknown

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
        rows.forEach { it.checking = true; it.checkError = false; render(it) }
        LogBook.add("更新を確認します（GitHub: $user）")
        val appCtx = applicationContext
        Thread {
            // 1. 手で足した物のパッケージID を先に調べる（自動で足す物と二重にならないように）
            for (e in Store.apps(appCtx)) {
                if (e.pkg == null && !e.repoUnknown) {
                    GitHub.findPackage(e.ownerOr(user), e.repo)?.let { Store.setPackage(appCtx, e.key, it) }
                }
            }
            // 1b. 対応表にある別の repo（例：Web TV の WebTV）を入れる
            for (e in Store.apps(appCtx)) {
                val alts = e.pkg?.let { AutoApps.KNOWN_ALTS[it] } ?: continue
                if (!e.repoUnknown && e.alts != alts) Store.setAlts(appCtx, e.key, alts)
            }
            // 2. タブレットに入っている jp.urushihara.* と com.urushihara.* で一覧に無い物を自動で足す
            try {
                AutoApps.addInstalled(appCtx).forEach { LogBook.add("自動で一覧に追加: ${it.name}（${it.pkg}）") }
            } catch (e: Throwable) {
                LogBook.error("入っているアプリを読めませんでした", e)
            }
            // 3. repo 名が分からない物は、GitHub のユーザーの repo から探す
            for (e in Store.apps(appCtx).filter { it.repoUnknown && it.pkg != null }) {
                try {
                    if (rateLimited()) break
                    val repo = AutoApps.findRepo(appCtx, user, e.pkg!!)
                    if (repo != null) {
                        Store.setRepo(appCtx, e.key, null, repo, AutoApps.KNOWN_ALTS[e.pkg] ?: emptyList())
                        LogBook.add("${e.name}（${e.pkg}）の repo 名が分かりました: $user/$repo")
                    }
                } catch (ex: GitHub.RateLimitException) {
                    hitRateLimit(ex)
                    break
                } catch (ex: Throwable) {
                    LogBook.error("${e.name}（${e.pkg}）の repo 名を探せませんでした", ex)
                }
            }
            val entries = Store.apps(appCtx)
            main.post {
                if (Store.changeCount != builtChangeCount) rebuildRows()
                rows.forEach { it.checking = !it.entry.repoUnknown; it.checkError = false; render(it) }
            }
            // 4. 最新を確かめる
            for (e in entries) {
                if (e.repoUnknown) {
                    LogBook.add("${e.name}（${e.pkg}）: 入っている ${installedVersion(e) ?: "なし"} / repo名が分かりません")
                    continue
                }
                val owner = e.ownerOr(user)
                try {
                    val rel: GitHub.Release
                    if (rateLimited()) {
                        // 回数制限の間は GitHub に聞かず、前に見つけた物を出す
                        val cached = Store.loadRelease(appCtx, e.key)
                        if (cached == null) {
                            LogBook.add("${e.name}: GitHub の回数制限中なので確認できません。${GitHub.resetText(rateLimitUntil)}")
                            main.post { rows.firstOrNull { it.entry.key == e.key }?.let { it.checking = false; it.checkError = true; render(it) } }
                            continue
                        }
                        rel = cached.first
                        LogBook.add("${e.name}: 回数制限中なので、${fmtTime(cached.second)} に見つけた版を出します")
                    } else {
                        rel = GitHub.latestOf(owner, e.repos)
                        Store.saveRelease(appCtx, e.key, rel)
                    }
                    main.post {
                        val r = rows.firstOrNull { it.entry.key == e.key } ?: return@post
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
                        val from = rel.source + (rel.jsonVersion?.let { "・version.json $it" } ?: "") +
                            (if (rel.apks.isNotEmpty()) "・${rel.apks.joinToString(", ") { it.name }}" else "")
                        LogBook.add("${r.entry.name}: 入っている $inst / 最新 ${rel.version}（$from）→ $state")
                        if (rel.jsonVersion != null && rel.apks.isNotEmpty() && rel.jsonVersion != rel.version &&
                            (GitHub.isNewer(rel.jsonVersion, rel.version) || GitHub.isNewer(rel.version, rel.jsonVersion))) {
                            LogBook.add("注意: ${r.entry.name} の version.json（${rel.jsonVersion}）と APK の版（${rel.version}）が違います。APK の版を使います")
                        }
                        if (rel.apks.isEmpty()) {
                            LogBook.add("エラー: APKがありません。" + noApkText(owner, r.entry, rel))
                        }
                    }
                } catch (ex: Throwable) {
                    if (ex is GitHub.RateLimitException) hitRateLimit(ex)
                    // 前に見つけた物があれば、それを出しておく
                    val cached = Store.loadRelease(appCtx, e.key)
                    main.post {
                        rows.firstOrNull { it.entry.key == e.key }?.let {
                            it.checking = false
                            it.checkError = cached == null
                            if (cached != null && it.latest == null) it.latest = cached.first
                            render(it)
                        }
                    }
                    LogBook.error("${e.name}（$owner/${e.repos.joinToString(", ")}）の最新を確認できませんでした", ex)
                    if (cached != null) LogBook.add("${e.name}: ${fmtTime(cached.second)} に見つけた版（${cached.first.version}）を出しておきます")
                }
            }
            main.post {
                checkingAll = false
                checkButton.isEnabled = true
                updateRateBox()
                LogBook.add("終了")
            }
        }.start()
    }

    private fun rateLimited(): Boolean = rateLimitUntil > System.currentTimeMillis()

    private fun hitRateLimit(e: GitHub.RateLimitException) {
        // 解除時刻が分からない時は1時間後とみなす
        rateLimitUntil = if (e.resetAt > 0) e.resetAt else System.currentTimeMillis() + 3600_000
        LogBook.add("エラー: " + (e.message ?: "GitHub の回数制限に当たりました"))
        main.post { updateRateBox() }
    }

    /** 回数制限の間だけ、解除される時刻を画面の上に出す */
    private fun updateRateBox() {
        if (!::rateBox.isInitialized) return
        if (rateLimited()) {
            rateBox.text = "GitHub の回数制限中です。${GitHub.resetText(rateLimitUntil)}"
            rateBox.visibility = View.VISIBLE
            (rateBox.layoutParams as? LinearLayout.LayoutParams)?.bottomMargin = dp(8)
            main.removeCallbacks(rateTick)
            main.postDelayed(rateTick, 30_000)
        } else {
            rateBox.visibility = View.GONE
            main.removeCallbacks(rateTick)
        }
    }

    private val rateTick = Runnable { updateRateBox() }

    private fun fmtTime(t: Long): String =
        if (t <= 0) "前に" else SimpleDateFormat("M/d HH:mm", Locale.JAPAN).format(Date(t))

    private fun noApkText(user: String, e: AppEntry, rel: GitHub.Release): String =
        "「${e.name}」は、GitHub のリリースにも repo の中にも APK がありません。止めました。\n" +
            "repo: https://github.com/$user/${e.repo}\n" +
            "見た所: ${rel.source}（${rel.pageUrl}）\n" +
            (if (rel.tag.isNotEmpty()) "リリース: ${rel.tag}\n" else "") +
            "version.json: ${rel.jsonVersion ?: "（なし）"}\n" +
            "ファイル: " + (if (rel.assetNames.isEmpty()) "（なし）" else rel.assetNames.joinToString(", ")) + "\n" +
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
        val user = r.entry.ownerOr(Store.user(this))
        val known = r.latest?.takeIf { it.apks.isNotEmpty() } ?: Store.loadRelease(this, r.entry.key)?.first?.takeIf { it.apks.isNotEmpty() }
        Thread {
            try {
                // 確認の時に見つけた APK の場所を使う（GitHub を探し直さない）。まだ無い時だけ探す
                val rel = if (known != null) {
                    LogBook.add("見つけてある最新版 ${known.version}（${known.source}）を使います")
                    known
                } else {
                    if (rateLimited()) throw GitHub.RateLimitException(rateLimitUntil, "GitHub の回数制限中です。${GitHub.resetText(rateLimitUntil)}。解除の後に「更新を確認」を押してください。")
                    GitHub.latestOf(user, r.entry.repos).also { Store.saveRelease(applicationContext, r.entry.key, it) }
                }
                main.post { r.latest = rel; render(r) }
                if (rel.apks.isEmpty()) {
                    finishRow(r)
                    LogBook.add("エラー: APKがありません。" + noApkText(user, r.entry, rel))
                    LogBook.add("終了")
                    return@Thread
                }
                val chosen = Abi.choose(rel.apks)
                if (chosen != null) {
                    if (rel.apks.size > 1) LogBook.add("APK が ${rel.apks.size}個あります。この端末の CPU（${Abi.supported.joinToString(", ")}）に合う ${chosen.name} を選びました")
                    downloadAndInstall(r, rel, chosen)
                } else {
                    LogBook.add("APK が ${rel.apks.size}個あり、この端末の CPU（${Abi.supported.joinToString(", ")}）に合う物を名前から決められません。一覧から選んでください")
                    main.post { chooseAsset(r, rel) }
                }
            } catch (e: Throwable) {
                if (e is GitHub.RateLimitException) hitRateLimit(e)
                finishRow(r)
                LogBook.error("「$name」を入れられませんでした", e)
                LogBook.add("終了")
            }
        }.start()
    }

    /** APK を名前から決められない時：ファイル名の一覧を出して選んでもらう */
    private fun chooseAsset(r: Row, rel: GitHub.Release) {
        if (isFinishing) { finishRow(r); return }
        r.progressText = "入れる APK を選んでください"
        render(r)
        val labels = rel.apks.map { "${it.name}\n（${Abi.describe(it.name)}・${mb(it.size)}）" }.toTypedArray()
        var picked = false
        AlertDialog.Builder(this)
            .setTitle("「${r.entry.name}」のどの APK を入れますか")
            .setItems(labels) { _, which ->
                picked = true
                val a = rel.apks[which]
                LogBook.add("選んだ APK: ${a.name}")
                Thread {
                    try {
                        downloadAndInstall(r, rel, a)
                    } catch (e: Throwable) {
                        finishRow(r)
                        LogBook.error("「${r.entry.name}」を入れられませんでした", e)
                        LogBook.add("終了")
                    }
                }.start()
            }
            .setNegativeButton("やめる", null)
            .setOnDismissListener {
                if (!picked) {
                    finishRow(r)
                    LogBook.add("APK を選ばずに止めました")
                    LogBook.add("終了")
                }
            }
            .show()
    }

    /** 選んだ APK をダウンロードして、確かめてからインストール画面を出す（呼んだスレッドで通信する） */
    private fun downloadAndInstall(r: Row, rel: GitHub.Release, asset: GitHub.Asset) {
        val name = r.entry.name
        val appCtx = applicationContext
        try {
            LogBook.add("ダウンロード開始: ${asset.name}（${mb(asset.size)}）\n${asset.url}")
            val dir = File(cacheDir, "apk").apply { mkdirs() }
            dir.listFiles()?.forEach { it.delete() }  // 前の APK は消す（端末の空きを使い切らないように）
            val apk = File(dir, "${r.entry.repo}.apk")
            var a = asset
            val progress: (Int, Long) -> Unit = { p, done ->
                r.progress = p
                r.progressText = if (p >= 0) "ダウンロード中 $p%（${mb(done)} / ${mb(a.size)}）" else "ダウンロード中（${mb(done)}）"
                render(r)
            }
            try {
                Installer.download(a.url, a.size, apk, progress)
            } catch (e: java.io.IOException) {
                // 覚えていた APK の場所が無くなっていた時（新しい版に替わった等）だけ、一度だけ探し直す
                if (e.message?.contains("（HTTP 404）") != true || rateLimited()) throw e
                LogBook.add("覚えていた APK の場所が無くなっていたので、GitHub で探し直します")
                val user = r.entry.ownerOr(Store.user(appCtx))
                val fresh = GitHub.latestOf(user, r.entry.repos)
                Store.saveRelease(appCtx, r.entry.key, fresh)
                main.post { r.latest = fresh; render(r) }
                a = fresh.apks.firstOrNull { it.name == asset.name } ?: Abi.choose(fresh.apks)
                    ?: throw java.io.IOException("探し直した最新版 ${fresh.version} に、この端末に合う APK を決められませんでした。もう一度「更新」を押すと一覧から選べます。\n${fresh.apks.joinToString(", ") { it.name }}")
                LogBook.add("ダウンロード開始: ${a.name}（${mb(a.size)}）\n${a.url}")
                Installer.download(a.url, a.size, apk, progress)
            }
            LogBook.add("ダウンロード完了: ${a.name}（${mb(apk.length())}）")
            main.post { r.progress = -1; r.progressText = "確かめています…"; render(r) }

            Abi.checkRuns(apk, name)
            val info = Installer.archiveInfo(appCtx, apk)
            LogBook.add("APK の中身: ${info.packageName} ${info.versionName}（versionCode ${Installer.versionCodeOf(info)}）")
            if (r.entry.pkg != null && r.entry.pkg != info.packageName) {
                LogBook.add("注意: 一覧のパッケージ名（${r.entry.pkg}）と APK のパッケージ名（${info.packageName}）が違います。APK の方を使います")
            }
            if (r.entry.pkg != info.packageName) {
                Store.setPackage(appCtx, r.entry.key, info.packageName)
                r.entry = r.entry.copy(pkg = info.packageName)
            }
            LogBook.add(Installer.check(appCtx, name, info))

            main.post { r.progressText = "インストールの確認画面を待っています…"; render(r) }
            if (info.packageName == packageName) LogBook.add("ゲートパス自身を更新します。入れ終わるとゲートパスは一度閉じます。開き直してください")
            Installer.install(appCtx, apk, info.packageName, r.entry.key, name)
            // この後は InstallResultReceiver が結果をログに出し、installFinished を呼ぶ
        } catch (e: SignatureMismatchException) {
            stopWithWarning(r, "署名が違うため止めました", e)
        } catch (e: DowngradeException) {
            stopWithWarning(r, "古い版のため止めました", e)
        } catch (e: IncompatibleAbiException) {
            stopWithWarning(r, "この端末の CPU では動きません", e)
        } catch (e: Throwable) {
            finishRow(r)
            LogBook.error("「$name」を入れられませんでした", e)
            LogBook.add("終了")
        }
    }

    private fun stopWithWarning(r: Row?, title: String, e: Throwable) {
        if (r != null) finishRow(r) else fileInstallFinished()
        LogBook.add("警告: " + e.message)
        LogBook.add("終了")
        main.post { warn(title, e.message ?: "") }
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
    fun installFinished(key: String) {
        rows.firstOrNull { it.entry.key == key }?.let { finishRow(it) }
        if (key.startsWith(FILE_KEY)) fileInstallFinished()
    }

    // ---------- ダウンロード済みの APK ----------

    private fun openDownloads() {
        dlVisible = true
        dlDenied = false
        if (Downloads.hasPermission(this)) {
            scanDownloads()
        } else {
            LogBook.add("ダウンロードフォルダを見る許可を求めます")
            dlStatus = "ダウンロードフォルダを見る許可を求めています…"
            renderDownloads()
            requestDownloadsPermission()
        }
        scrollView.post { scrollView.smoothScrollTo(0, dlBox.top) }
    }

    private fun requestDownloadsPermission() {
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                dlPermAsked = true
                try {
                    startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
                } catch (_: Throwable) {
                    startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                }
            } else {
                requestPermissions(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE), REQ_STORAGE)
            }
        } catch (e: Throwable) {
            dlPermAsked = false
            LogBook.error("許可を求める画面を開けませんでした", e)
            LogBook.add("終了")
            downloadsDenied()
        }
    }

    @Deprecated("Activity の古い呼び方。このアプリは外部ライブラリを使わないのでこちらを使う")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_STORAGE) return
        if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) scanDownloads()
        else downloadsDenied()
    }

    private fun downloadsDenied() {
        dlDenied = true
        dlStatus = null
        LogBook.add("ダウンロードフォルダを見る許可がありません（断られたか、まだオンになっていません）")
        LogBook.add("終了")
        renderDownloads()
    }

    private fun scanDownloads() {
        if (dlScanning) return
        dlVisible = true
        dlDenied = false
        dlScanning = true
        dlStatus = "探しています…（${Downloads.dir().path}）"
        renderDownloads()
        LogBook.add("ダウンロード済みの APK を探します: ${Downloads.dir().path}")
        val appCtx = applicationContext
        Thread {
            try {
                val list = Downloads.scan(appCtx)
                main.post {
                    dlScanning = false
                    // 自分で選んだファイルは一覧の先頭に残す
                    dlItems = dlItems.filter { it.picked } + list
                    dlStatus = if (list.isEmpty()) "見つかりませんでした" else "${list.size}件（新しい順）"
                    renderDownloads()
                }
                LogBook.add(if (list.isEmpty()) "APK は見つかりませんでした" else "APK が ${list.size}件 見つかりました")
            } catch (e: Throwable) {
                main.post {
                    dlScanning = false
                    dlStatus = "探せませんでした（ログに全文があります）"
                    renderDownloads()
                }
                LogBook.error("ダウンロード済みの APK を探せませんでした", e)
            }
            LogBook.add("終了")
        }.start()
    }

    private fun pickFile() {
        try {
            val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
                putExtra(Intent.EXTRA_MIME_TYPES, arrayOf(
                    "application/vnd.android.package-archive", "application/octet-stream",
                    "application/zip", "application/x-zip-compressed",
                ))
            }
            @Suppress("DEPRECATION") startActivityForResult(i, REQ_PICK)
        } catch (e: Throwable) {
            LogBook.error("ファイルを選ぶ画面を開けませんでした", e)
            LogBook.add("終了")
        }
    }

    @Deprecated("Activity の古い呼び方。このアプリは外部ライブラリを使わないのでこちらを使う")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION") super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_PICK) return
        val uri = data?.data ?: return
        dlVisible = true
        LogBook.add("選んだファイルを読みます: $uri")
        val appCtx = applicationContext
        Thread {
            try {
                val (file, name) = Downloads.copyPicked(appCtx, uri)
                val apk = if (name.endsWith(".zip", ignoreCase = true)) {
                    Downloads.fromZip(appCtx, file, File(appCtx.cacheDir, "picked/zip"), name, picked = true)
                        ?: throw java.io.IOException("選んだ ZIP（$name）の中に APK がありません")
                } else {
                    Downloads.describe(appCtx, file, name, picked = true)
                }
                main.post {
                    dlItems = listOf(apk) + dlItems.filterNot { it.picked }
                    renderDownloads()
                    installFile(apk)
                }
            } catch (e: Throwable) {
                LogBook.error("選んだファイルを読めませんでした", e)
                LogBook.add("終了")
            }
        }.start()
    }

    /** ダウンロード済み・選んだ APK を入れる（確かめ方はリリースから入れる時と同じ） */
    private fun installFile(f: FoundApk) {
        if (dlBusy) return
        if (f.isGroup) {
            chooseInZip(f)
            return
        }
        val name = f.label ?: f.shownName
        LogBook.add("「$name」を入れます（${f.shownName}）")
        if (f.error != null) {
            LogBook.add("エラー: ${f.shownName}: ${f.error}\n${f.file.path}\n${App.deviceLine()}")
            LogBook.add("終了")
            return
        }
        if (!packageManager.canRequestPackageInstalls()) {
            updatePermitBox()
            scrollView.post { scrollView.smoothScrollTo(0, 0) }
            LogBook.add("エラー: このアプリからのインストールが許可されていません。画面の上の案内の手順で許可してから、もう一度押してください。")
            LogBook.add("終了")
            return
        }
        dlBusy = true
        dlStatus = "「$name」を入れています…"
        renderDownloads()
        val appCtx = applicationContext
        Thread {
            try {
                if (f.zipPath != null) {
                    Downloads.ensureExtracted(f)
                    LogBook.add("ZIP から取り出しました: ${f.zipName} / ${f.entryName}")
                }
                Abi.checkRuns(f.file, name)
                val info = Installer.archiveInfo(appCtx, f.file)
                LogBook.add("APK の中身: ${info.packageName} ${info.versionName}（versionCode ${Installer.versionCodeOf(info)}）")
                LogBook.add(Installer.check(appCtx, name, info))
                if (info.packageName == packageName) LogBook.add("ゲートパス自身を入れ替えます。入れ終わるとゲートパスは一度閉じます。開き直してください")
                Installer.install(appCtx, f.file, info.packageName, FILE_KEY + f.file.path, name)
                // この後は InstallResultReceiver が結果をログに出し、installFinished を呼ぶ
            } catch (e: SignatureMismatchException) {
                stopWithWarning(null, "署名が違うため止めました", e)
            } catch (e: DowngradeException) {
                stopWithWarning(null, "古い版のため止めました", e)
            } catch (e: IncompatibleAbiException) {
                stopWithWarning(null, "この端末の CPU では動きません", e)
            } catch (e: Throwable) {
                fileInstallFinished()
                LogBook.error("「$name」を入れられませんでした", e)
                LogBook.add("終了")
            }
        }.start()
    }

    private fun fileInstallFinished() {
        main.post {
            dlBusy = false
            dlItems = dlItems.map { withInstalled(it) }
            if (dlStatus?.startsWith("「") == true) dlStatus = if (dlItems.none { !it.picked }) "見つかりませんでした" else "${dlItems.count { !it.picked }}件（新しい順）"
            renderDownloads()
            refreshInstalled()
        }
    }

    private fun withInstalled(f: FoundApk): FoundApk {
        val p = Installer.installedInfo(this, f.pkg)
        return f.copy(
            installed = p?.let { it.versionName ?: "?" },
            installedCode = p?.let { Installer.versionCodeOf(it) },
            children = f.children.map { withInstalled(it) },
        )
    }

    /** 入っている版との比べ（versionCode で比べる。分からなければ版の名前で） */
    private fun compareText(f: FoundApk): String {
        val inst = f.installed ?: return "入っているバージョン: なし（未インストール）"
        val ic = f.installedCode
        val cmp = when {
            ic != null && f.versionCode > 0 -> f.versionCode.compareTo(ic)
            f.versionName != null && GitHub.isNewer(f.versionName, inst) -> 1
            f.versionName != null && GitHub.isNewer(inst, f.versionName) -> -1
            else -> 0
        }
        val mark = when {
            cmp > 0 -> "この APK の方が新しい"
            cmp < 0 -> "入っている方が新しい"
            else -> "同じ版"
        }
        return "入っているバージョン: $inst　→ $mark"
    }

    /** APK が複数入った ZIP：どれを入れるか一覧で選ぶ */
    private fun chooseInZip(g: FoundApk) {
        val labels = g.children.map {
            val head = "${it.label ?: it.shownName}　${it.versionName ?: "?"}"
            val inst = if (it.error != null) it.error else compareText(it)
            "$head\n${it.entryName ?: it.shownName}\n$inst"
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("${g.shownName} のどの APK を入れますか")
            .setItems(labels) { _, which -> installFile(g.children[which]) }
            .setNegativeButton("やめる", null)
            .show()
    }

    private fun renderDownloads() {
        dlBox.removeAllViews()
        if (!dlVisible) {
            dlBox.visibility = View.GONE
            return
        }
        dlBox.visibility = View.VISIBLE
        dlBox.setPadding(dp(12), dp(10), dp(12), dp(10))
        dlBox.background = GradientDrawable().apply {
            setColor(Color.parseColor("#E3F2FD"))
            setStroke(dp(1), Color.parseColor("#1565C0"))
            cornerRadius = dp(8).toFloat()
        }
        (dlBox.layoutParams as? LinearLayout.LayoutParams)?.apply { topMargin = dp(8); bottomMargin = dp(4) }

        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        head.addView(TextView(this).apply {
            text = "ダウンロード済みの APK"
            textSize = 16f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#0D47A1"))
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(Button(this).apply {
            text = "閉じる"
            setOnClickListener { dlVisible = false; renderDownloads() }
        })
        dlBox.addView(head)

        val tools = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        tools.addView(Button(this).apply {
            text = "再度探す"
            isEnabled = !dlScanning && !dlBusy
            setOnClickListener { openDownloads() }
        })
        tools.addView(Button(this).apply {
            text = "ファイルを選ぶ"
            isEnabled = !dlBusy
            setOnClickListener { pickFile() }
        })
        dlBox.addView(tools)

        dlStatus?.let { st ->
            dlBox.addView(TextView(this).apply {
                text = st
                textSize = if (st == "見つかりませんでした") 17f else 14f
                if (st == "見つかりませんでした") setTypeface(typeface, Typeface.BOLD)
                setTextColor(Color.parseColor("#212121"))
                setPadding(0, dp(4), 0, dp(4))
            })
        }

        if (dlDenied) {
            val newApi = Build.VERSION.SDK_INT >= 30
            dlBox.addView(TextView(this).apply {
                text = "許可されていないため、ダウンロードフォルダを探せません"
                textSize = 16f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(Color.parseColor("#BF360C"))
                setPadding(0, dp(4), 0, dp(4))
            })
            val reason = if (newApi)
                "理由：APK は写真や動画ではないので、Android 11 以降はダウンロードフォルダの APK を探すのに「すべてのファイルへのアクセス」の許可が要ります。ゲートパスは APK を探して一覧に出すだけで、ファイルを外へ送ったり消したりはしません。"
            else
                "理由：ダウンロードフォルダの APK を探すのに「ストレージ」（「ファイルとメディア」）の許可が要ります。ゲートパスは APK を探して一覧に出すだけで、ファイルを外へ送ったり消したりはしません。"
            val steps = if (newApi) listOf(
                "もう一度許可する手順：",
                "1. 下の「もう一度許可する」を押す",
                "2. 開いた画面で「ゲートパス」が出ていることを確かめる",
                "3. 「すべてのファイルへのアクセスを許可」（機種によっては「全ファイルの管理を許可」「すべてのファイルの管理を許可」）のスイッチを押してオンにする",
                "4. 端末の「戻る」を押してゲートパスに戻る（自動で探し直します）",
                "許可しない時は「ファイルを選ぶ」で APK を1つずつ選んで入れられます。",
            ) else listOf(
                "もう一度許可する手順：",
                "1. 下の「もう一度許可する」を押す",
                "2. 出てきた確認で「許可」を押す（自動で探し直します）",
                "3. 確認が出ない時（前に「今後表示しない」を選んだ時）は「アプリの設定を開く」を押す",
                "4. 開いた画面で「権限」（「許可」）→「ストレージ」（「ファイルとメディア」）→「許可」を選ぶ",
                "5. 端末の「戻る」でゲートパスに戻り、「再度探す」を押す",
                "許可しない時は「ファイルを選ぶ」で APK を1つずつ選んで入れられます。",
            )
            dlBox.addView(TextView(this).apply {
                text = reason
                textSize = 14f
                setTextColor(Color.parseColor("#212121"))
            })
            steps.forEach { st ->
                dlBox.addView(TextView(this).apply {
                    text = st
                    textSize = 14f
                    setTextColor(Color.parseColor("#212121"))
                    setPadding(0, dp(3), 0, 0)
                })
            }
            val again = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            again.addView(Button(this).apply {
                text = "もう一度許可する"
                setOnClickListener { requestDownloadsPermission() }
            })
            if (!newApi) {
                again.addView(Button(this).apply {
                    text = "アプリの設定を開く"
                    setOnClickListener {
                        try {
                            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                        } catch (e: Throwable) {
                            LogBook.error("アプリの設定を開けませんでした", e)
                        }
                    }
                })
            }
            dlBox.addView(again)
        }

        val fmt = SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.JAPAN)
        for (f in dlItems) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(10), dp(8), dp(10), dp(8))
                background = GradientDrawable().apply {
                    setColor(Color.WHITE)
                    setStroke(dp(1), Color.parseColor("#90CAF9"))
                    cornerRadius = dp(6).toFloat()
                }
                isClickable = true
                isEnabled = !dlBusy
                setOnClickListener { installFile(f) }
            }
            card.addView(TextView(this).apply {
                text = (if (f.picked) "選んだファイル：" else "") + (if (f.zipName != null) "ZIP：${f.zipName}" else f.shownName)
                textSize = 16f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(Color.parseColor("#212121"))
            })
            when {
                f.isGroup -> {
                    card.addView(TextView(this).apply {
                        text = "中に APK が ${f.children.size}個あります（押すと選べます）"
                        textSize = 14f
                        setTextColor(Color.parseColor("#0D47A1"))
                    })
                    f.children.forEach { ch ->
                        card.addView(TextView(this).apply {
                            text = "・${ch.label ?: "?"} ${ch.versionName ?: "?"}（${ch.entryName ?: ch.shownName}）" +
                                (if (ch.error != null) "　${ch.error}" else "\n　" + compareText(ch))
                            textSize = 13f
                            setTextColor(Color.parseColor("#37474F"))
                        })
                    }
                }
                f.error == null -> {
                    if (f.zipName != null) {
                        card.addView(TextView(this).apply {
                            text = "ZIP の中の APK: ${f.entryName ?: f.shownName}"
                            textSize = 13f
                            setTextColor(Color.parseColor("#546E7A"))
                        })
                    }
                    card.addView(TextView(this).apply {
                        text = "アプリ名: ${f.label ?: "?"}　バージョン: ${f.versionName ?: "?"}（versionCode ${f.versionCode}）"
                        textSize = 14f
                        setTextColor(Color.parseColor("#37474F"))
                    })
                    val inst = f.installed
                    card.addView(TextView(this).apply {
                        text = compareText(f)
                        textSize = 14f
                        setTextColor(Color.parseColor(if (inst != null) "#1565C0" else "#616161"))
                    })
                }
                else -> {
                    card.addView(TextView(this).apply {
                        text = f.error
                        textSize = 14f
                        setTextColor(Color.parseColor("#C62828"))
                    })
                }
            }
            card.addView(TextView(this).apply {
                text = "ダウンロード: ${if (f.modified > 0) fmt.format(Date(f.modified)) else "不明"}　大きさ: ${mb(f.size)}"
                textSize = 13f
                setTextColor(Color.parseColor("#546E7A"))
            })
            if (!f.picked) {
                card.addView(TextView(this).apply {
                    text = (if (f.zipPath != null) File(f.zipPath).parentFile?.path else f.file.parentFile?.path) ?: ""
                    textSize = 11f
                    setTextColor(Color.parseColor("#90A4AE"))
                })
            }
            dlBox.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(6)
            })
        }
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
