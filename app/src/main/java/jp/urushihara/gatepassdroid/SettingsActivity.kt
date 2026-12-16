package jp.urushihara.gatepassdroid

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/** 設定：GitHub ユーザー名、アプリの追加・削除、使い方の説明 */
class SettingsActivity : Activity() {

    private lateinit var listBox: LinearLayout

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.WHITE)
        }
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(8), dp(8))
        }
        bar.addView(TextView(this).apply {
            text = "設定"
            textSize = 20f
            setTypeface(typeface, Typeface.BOLD)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bar.addView(Button(this).apply {
            text = "戻る"
            setOnClickListener { finish() }
        })
        root.addView(bar)

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(32))
        }

        // GitHub ユーザー名
        content.addView(heading("GitHub のユーザー名"))
        val userEdit = EditText(this).apply {
            setText(Store.user(this@SettingsActivity))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            isSingleLine = true
        }
        content.addView(userEdit)
        content.addView(row(
            Button(this).apply {
                text = "保存"
                setOnClickListener {
                    val u = userEdit.text.toString().trim()
                    if (!Regex("^[A-Za-z0-9-]{1,39}$").matches(u)) {
                        toast("ユーザー名が正しくありません（英数字とハイフンだけ）")
                    } else {
                        Store.setUser(this@SettingsActivity, u)
                        toast("保存しました: $u")
                    }
                }
            },
            Button(this).apply {
                text = "初期値に戻す"
                setOnClickListener {
                    userEdit.setText(Store.DEFAULT_USER)
                    Store.setUser(this@SettingsActivity, Store.DEFAULT_USER)
                    toast("保存しました: ${Store.DEFAULT_USER}")
                }
            },
        ))

        // アプリの追加
        content.addView(heading("アプリを追加"))
        val repoEdit = EditText(this).apply {
            hint = "repo の URL（https://github.com/ユーザー名/repo名）か ユーザー名/repo名"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            isSingleLine = true
        }
        val nameEdit = EditText(this).apply {
            hint = "表示名（空なら repo 名）"
            inputType = InputType.TYPE_CLASS_TEXT
            isSingleLine = true
        }
        content.addView(repoEdit)
        content.addView(nameEdit)
        content.addView(Button(this).apply {
            text = "追加"
            setOnClickListener {
                val parsed = Store.parseRepo(repoEdit.text.toString())
                if (parsed == null) {
                    toast("読めませんでした。https://github.com/ユーザー名/repo名 か ユーザー名/repo名 の形で入れてください")
                    return@setOnClickListener
                }
                val (owner, repo) = parsed
                val name = nameEdit.text.toString().trim().ifBlank { repo }
                // パッケージIDは入れなくてよい（最新の確認・ダウンロード・インストールの時に自動で覚える）
                if (Store.add(this@SettingsActivity, AppEntry(repo, name, null, owner))) {
                    toast("追加しました: $name")
                    LogBook.add("一覧に追加: $name（${owner ?: Store.user(this@SettingsActivity)}/$repo）")
                    repoEdit.setText("")
                    nameEdit.setText("")
                    renderList()
                } else {
                    toast("もう一覧にあります: ${owner ?: Store.user(this@SettingsActivity)}/$repo")
                }
            }
        })

        // 一覧（削除）
        content.addView(heading("一覧のアプリ（削除）"))
        listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(listBox)
        renderList()

        // 説明（メイン画面には置かない）
        content.addView(heading("使い方"))
        content.addView(body(HELP))
        content.addView(body("ゲートパス by Urushihara v${BuildConfig.VERSION_NAME}"))

        val scroll = ScrollView(this)
        scroll.addView(content)
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        App.fitSystemBars(root)
        setContentView(root)
    }

    private fun renderList() {
        listBox.removeAllViews()
        for (e in Store.apps(this)) {
            val label = TextView(this).apply {
                val where = if (e.repoUnknown) "repo名不明・${e.pkg}" else "${e.ownerOr(Store.user(this@SettingsActivity))}/${e.repo}"
                text = "${e.name}（$where）"
                textSize = 15f
                setTextColor(Color.parseColor("#212121"))
            }
            val del = Button(this).apply {
                text = "削除"
                setOnClickListener {
                    AlertDialog.Builder(this@SettingsActivity)
                        .setTitle("一覧から削除")
                        .setMessage("「${e.name}」を一覧から外します。\n端末に入っているアプリ本体とそのデータはそのまま残ります。")
                        .setPositiveButton("削除") { _, _ ->
                            Store.remove(this@SettingsActivity, e.key)
                            LogBook.add("一覧から削除: ${e.name}（${e.repo}）")
                            renderList()
                        }
                        .setNegativeButton("やめる", null)
                        .show()
                }
            }
            val line = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(8), dp(2), dp(4), dp(2))
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#FAFAFA"))
                    setStroke(dp(1), Color.parseColor("#E0E0E0"))
                    cornerRadius = dp(6).toFloat()
                }
            }
            line.addView(label, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            line.addView(del)
            listBox.addView(line, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(4)
            })
        }
    }

    private fun heading(t: String) = TextView(this).apply {
        text = t
        textSize = 16f
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(Color.parseColor("#1565C0"))
        setPadding(0, dp(20), 0, dp(4))
    }

    private fun body(t: String) = TextView(this).apply {
        text = t
        textSize = 14f
        setTextColor(Color.parseColor("#37474F"))
        setLineSpacing(0f, 1.2f)
        setTextIsSelectable(true)
    }

    private fun row(vararg v: View) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        v.forEach { addView(it) }
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()

    companion object {
        private val HELP = """
            ・メイン画面に、アプリごとに「入っている版」と GitHub Releases の「最新」を並べます。新しい版があれば「★ 更新あり」、入っていなければ「未インストール」と出ます。
            ・最新の確認は、画面を開いた時と「更新を確認」を押した時にします。見るのは公開 repo の Releases だけで、トークンは使いません（GitHub の決まりで、確認は1時間に60回まで）。
            ・「インストール」「更新」を押すと、最新リリースの APK をダウンロードして（進み具合を表示）、Android のインストール画面を開きます。最後の「インストール」（「更新」）はご自分で押してください。勝手には入れません。
            ・上書き更新なので、そのアプリのデータは残ります。署名（作った人の鍵）が今入っている物と違う時は、データを消さないと入れられないので、警告を出して止まります。ゲートパスが勝手にアンインストールすることはありません。
            ・ゲートパス自身も一覧の「ゲートパス」から同じように更新できます。入れ終わると一度閉じるので、開き直してください。
            ・初めての時は「このアプリからのインストールを許可」が要ります。オフの時はメイン画面に手順と「設定画面を開く」が出ます。
            ・Google Play プロテクトが止めた時は「詳細」→「インストールする」を押してください（Google Play に出していない個人用アプリのため）。
            ・ログとエラーはメイン画面の下に全文で出ます。「全コピー」でまとめてコピーできます。作業が終わると「終了」と出ます。
            ・追加した一覧とユーザー名は端末に保存され、ゲートパスを更新しても残ります。一覧から削除しても、端末のアプリ本体とデータは消えません。
            ・アプリの追加は、repo の URL（https://github.com/ユーザー名/repo名）を貼り付けるか、「ユーザー名/repo名」を入れて「追加」。Git Getter で取ったアプリもこれで入れられます。repo 名だけの時は、上の GitHub ユーザー名の repo を見ます。
            ・タブレットに入っている漆原さんのアプリ（パッケージID が jp.urushihara. で始まる物）で一覧に無い物は、画面を開いた時と「更新を確認」の時に自動で一覧に足し、GitHub のユーザーの repo から repo 名を探して最新も確かめます。repo 名が分からない物は、入っているバージョンだけ出して、ログに「repo名が分かりません」と出します。自動で足した物を一覧から削除すると、次からは自動で足しません。
            ・パッケージID は入れなくて大丈夫です。repo の app/build.gradle(.kts) の applicationId、ダウンロードした APK、インストールの結果から自動で覚えます。分からない間は「未インストール」と出ます。
            ・「ダウンロード済みを探す」：端末のダウンロードフォルダの APK を新しい順に並べます（ファイル名・アプリ名・バージョン・ダウンロードした日時・大きさ、入っている時は入っているバージョン）。押すと Android のインストール画面が開きます。Android 11 以降は「すべてのファイルへのアクセス」、Android 10 以下は「ストレージ」の許可が要ります。許可しない時や見つからない時は「ファイルを選ぶ」で APK を選んで入れられます。
        """.trimIndent()
    }
}
