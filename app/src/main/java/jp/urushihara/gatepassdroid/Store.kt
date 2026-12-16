package jp.urushihara.gatepassdroid

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * 一覧に並べるアプリ（GitHub の repo 名・表示名・パッケージ名・持ち主）。
 * owner が null の時は設定の GitHub ユーザー名の repo を見る（最初の4つ）。
 * URL（https://github.com/ユーザー名/repo名）で追加したアプリは owner を持つ（Git Getter で取ったアプリなど）。
 * pkg（パッケージID）は入力しない。repo の build.gradle、ダウンロードした APK、インストールの結果から自動で覚える。
 */
data class AppEntry(val repo: String, val name: String, val pkg: String?, val owner: String? = null) {
    /** 一覧の中で1つに決まる名前 */
    val key: String get() = (owner?.lowercase() ?: "@") + "/" + repo.lowercase()

    fun ownerOr(user: String): String = owner ?: user
}

/**
 * 端末に保存する設定（アプリの一覧・GitHub ユーザー名）。
 * 上書き更新してもアプリのデータ（SharedPreferences）は残るので、追加した一覧も残る。
 */
object Store {
    private const val PREFS = "gatepass"
    private const val KEY_APPS = "apps"
    private const val KEY_USER = "github_user"
    const val DEFAULT_USER = "yosqiyuan-create"

    val DEFAULTS = listOf(
        AppEntry("MercolleDroid", "メルコレドロイド", "jp.urushihara.mercolledroid"),
        AppEntry("DataGuraDroid", "データ蔵", "jp.urushihara.datagura"),
        AppEntry("HandDraw", "HandDraw", "jp.urushihara.handdraw"),
        AppEntry("GatePassDroid", "ゲートパス", "jp.urushihara.gatepassdroid"),
    )

    /** 一覧が変わるたびに増える（画面を作り直す目印） */
    @Volatile var changeCount = 0
        private set

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun user(c: Context): String = prefs(c).getString(KEY_USER, null)?.takeIf { it.isNotBlank() } ?: DEFAULT_USER

    fun setUser(c: Context, user: String) {
        prefs(c).edit().putString(KEY_USER, user.trim()).commit()
        changeCount++
    }

    fun apps(c: Context): List<AppEntry> {
        val p = prefs(c)
        val s = p.getString(KEY_APPS, null)
        if (s == null) {
            // 初めて開いた時だけ、最初の4つを入れて保存する
            save(c, DEFAULTS)
            return DEFAULTS
        }
        val arr = JSONArray(s)
        return (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            AppEntry(
                o.getString("repo"),
                o.optString("name", o.getString("repo")),
                o.optString("pkg", "").ifBlank { null },
                o.optString("owner", "").ifBlank { null },
            )
        }
    }

    private fun save(c: Context, list: List<AppEntry>, bump: Boolean = true) {
        val arr = JSONArray()
        list.forEach {
            arr.put(JSONObject().put("repo", it.repo).put("name", it.name).put("pkg", it.pkg ?: "").put("owner", it.owner ?: ""))
        }
        prefs(c).edit().putString(KEY_APPS, arr.toString()).commit()
        if (bump) changeCount++
    }

    /** 追加する。同じ repo（同じ持ち主）が既にあれば false */
    fun add(c: Context, e: AppEntry): Boolean {
        val list = apps(c)
        val u = user(c)
        if (list.any {
                it.repo.equals(e.repo, ignoreCase = true) && it.ownerOr(u).equals(e.ownerOr(u), ignoreCase = true)
            }) return false
        save(c, list + e)
        return true
    }

    fun remove(c: Context, key: String) {
        save(c, apps(c).filterNot { it.key == key })
    }

    /** パッケージ名が分かった時に覚えておく */
    fun setPackage(c: Context, key: String, pkg: String) {
        val list = apps(c)
        if (list.none { it.key == key && it.pkg != pkg }) return
        save(c, list.map { if (it.key == key) it.copy(pkg = pkg) else it }, bump = false)
    }

    /**
     * 入力を（持ち主, repo 名）にする。次のどれでも受け付ける：
     * 「https://github.com/ユーザー名/repo名」（後ろに /releases 等が付いていても可）、「github.com/ユーザー名/repo名」、
     * 「ユーザー名/repo名」、「repo名」だけ（この時の持ち主は null ＝ 設定のユーザー名）。
     * 読めない時は null。
     */
    fun parseRepo(input: String): Pair<String?, String>? {
        var s = input.trim().replace(Regex("\\s+"), "")
        s = s.substringBefore('?').substringBefore('#')
        val gh = Regex("(?i)^(?:https?://)?(?:www\\.)?github\\.com/").find(s)
        if (gh != null) s = s.substring(gh.range.last + 1)
        val parts = s.split('/').filter { it.isNotBlank() }
        val (owner, repo) = when {
            parts.isEmpty() -> return null
            gh != null && parts.size < 2 -> return null
            parts.size >= 2 -> parts[0] to parts[1]
            else -> null to parts[0]
        }
        val r = repo.removeSuffix(".git")
        if (!isValidRepo(r)) return null
        if (owner != null && !isValidUser(owner)) return null
        return owner to r
    }

    fun isValidUser(u: String): Boolean = Regex("^[A-Za-z0-9-]{1,39}$").matches(u)

    fun isValidRepo(repo: String): Boolean = Regex("^[A-Za-z0-9._-]{1,100}$").matches(repo)
}
