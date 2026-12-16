package jp.urushihara.gatepassdroid

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** 一覧に並べるアプリ（GitHub の repo 名・表示名・パッケージ名） */
data class AppEntry(val repo: String, val name: String, val pkg: String?)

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
            AppEntry(o.getString("repo"), o.optString("name", o.getString("repo")), o.optString("pkg", "").ifBlank { null })
        }
    }

    private fun save(c: Context, list: List<AppEntry>, bump: Boolean = true) {
        val arr = JSONArray()
        list.forEach {
            arr.put(JSONObject().put("repo", it.repo).put("name", it.name).put("pkg", it.pkg ?: ""))
        }
        prefs(c).edit().putString(KEY_APPS, arr.toString()).commit()
        if (bump) changeCount++
    }

    /** 追加する。同じ repo が既にあれば false */
    fun add(c: Context, e: AppEntry): Boolean {
        val list = apps(c)
        if (list.any { it.repo.equals(e.repo, ignoreCase = true) }) return false
        save(c, list + e)
        return true
    }

    fun remove(c: Context, repo: String) {
        save(c, apps(c).filterNot { it.repo.equals(repo, ignoreCase = true) })
    }

    /** パッケージ名が分かった時に覚えておく */
    fun setPackage(c: Context, repo: String, pkg: String) {
        val list = apps(c)
        if (list.none { it.repo == repo && it.pkg != pkg }) return
        save(c, list.map { if (it.repo == repo) it.copy(pkg = pkg) else it }, bump = false)
    }

    /** 「MercolleDroid」「owner/MercolleDroid」「https://github.com/owner/MercolleDroid」のどれでも repo 名だけにする */
    fun normalizeRepo(input: String): String {
        var s = input.trim().removeSuffix("/").removeSuffix(".git")
        s = s.substringAfter("github.com/", s)
        val parts = s.split('/').filter { it.isNotBlank() }
        return when {
            parts.isEmpty() -> ""
            parts.size >= 2 -> parts[1]
            else -> parts[0]
        }
    }

    fun isValidRepo(repo: String): Boolean = Regex("^[A-Za-z0-9._-]{1,100}$").matches(repo)
}
