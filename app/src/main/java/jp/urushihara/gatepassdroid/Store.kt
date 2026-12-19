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
data class AppEntry(
    val repo: String,
    val name: String,
    val pkg: String?,
    val owner: String? = null,
    /** ほかにも同じアプリの APK を置く repo（例：Web TV は webtv-android と WebTV）。一番新しい物を使う */
    val alts: List<String> = emptyList(),
) {
    /** 最新を探す repo（先頭が本来の repo） */
    val repos: List<String> get() = listOf(repo) + alts.filterNot { it.equals(repo, ignoreCase = true) }

    /** 一覧の中で1つに決まる名前（repo 名が分からない物はパッケージID で） */
    val key: String get() = if (repo.isBlank()) "pkg:" + (pkg ?: "") else (owner?.lowercase() ?: "@") + "/" + repo.lowercase()

    /** タブレットに入っていたので自動で足した物で、まだ repo 名が分からない */
    val repoUnknown: Boolean get() = repo.isBlank()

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
        AppEntry("webtv-android", "Web TV", "com.urushihara.webtv", null, listOf("WebTV")),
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
                o.optJSONArray("alts")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList(),
            )
        }
    }

    private fun save(c: Context, list: List<AppEntry>, bump: Boolean = true) {
        val arr = JSONArray()
        list.forEach {
            arr.put(JSONObject().put("repo", it.repo).put("name", it.name).put("pkg", it.pkg ?: "").put("owner", it.owner ?: "")
                .put("alts", JSONArray(it.alts)))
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
        if (!e.repoUnknown) undismissRepo(c, e.repo)
        e.pkg?.let { pkg -> dismissed(c).let { d -> if (pkg in d) prefs(c).edit().putStringSet(KEY_DISMISSED, d - pkg).commit() } }
        save(c, list + e)
        return true
    }

    fun remove(c: Context, key: String) {
        val list = apps(c)
        // 自動で足した物を消した時は、次に自動で足し直さないように覚えておく
        list.firstOrNull { it.key == key }?.let { e ->
            e.pkg?.let { pkg ->
                val d = dismissed(c).toMutableSet().apply { add(pkg) }
                prefs(c).edit().putStringSet(KEY_DISMISSED, d).commit()
            }
            // パッケージID がまだ分からない物は repo 名で覚える（同じ repo のアプリを自動で戻さない）
            if (!e.repoUnknown) {
                val r = dismissedRepos(c).toMutableSet().apply { add(e.repo.lowercase()) }
                prefs(c).edit().putStringSet(KEY_DISMISSED_REPOS, r).commit()
            }
        }
        save(c, list.filterNot { it.key == key })
    }

    private const val KEY_DISMISSED = "dismissed_pkgs"
    private const val KEY_DISMISSED_REPOS = "dismissed_repos"

    /** 一覧から消した repo 名（小文字） */
    fun dismissedRepos(c: Context): Set<String> = prefs(c).getStringSet(KEY_DISMISSED_REPOS, emptySet()) ?: emptySet()

    /** 手で足し直した時は、消した印を外す */
    private fun undismissRepo(c: Context, repo: String) {
        val r = dismissedRepos(c)
        if (repo.lowercase() in r) prefs(c).edit().putStringSet(KEY_DISMISSED_REPOS, r - repo.lowercase()).commit()
    }

    /** 一覧から消したアプリのパッケージID（自動では足さない） */
    fun dismissed(c: Context): Set<String> = prefs(c).getStringSet(KEY_DISMISSED, emptySet()) ?: emptySet()

    /** タブレットに入っていたアプリを自動で足す（repo 名はまだ分からない形で） */
    fun addAuto(c: Context, entries: List<AppEntry>) {
        if (entries.isEmpty()) return
        save(c, apps(c) + entries)
    }

    /** 同じアプリの APK を置くほかの repo を入れる（パッケージID の対応表から） */
    fun setAlts(c: Context, key: String, alts: List<String>) {
        val list = apps(c)
        if (list.none { it.key == key && it.alts != alts }) return
        save(c, list.map { if (it.key == key) it.copy(alts = alts) else it }, bump = false)
    }

    // ---------- 見つけた最新版（APK の場所）を覚えておく ----------
    private const val KEY_REL = "release:"

    /** 見つけた最新版を覚える（インストールの時に GitHub を探し直さないため） */
    fun saveRelease(c: Context, key: String, r: GitHub.Release) {
        val o = JSONObject()
            .put("tag", r.tag).put("version", r.version).put("page", r.pageUrl).put("source", r.source)
            .put("json", r.jsonVersion ?: "").put("at", System.currentTimeMillis())
            .put("names", JSONArray(r.assetNames))
            .put("apks", JSONArray().apply { r.apks.forEach { put(JSONObject().put("name", it.name).put("url", it.url).put("size", it.size)) } })
        prefs(c).edit().putString(KEY_REL + key, o.toString()).apply()
    }

    /** 覚えている最新版と、見つけた時刻。無ければ null */
    fun loadRelease(c: Context, key: String): Pair<GitHub.Release, Long>? = try {
        prefs(c).getString(KEY_REL + key, null)?.let { s ->
            val o = JSONObject(s)
            val a = o.getJSONArray("apks")
            val n = o.optJSONArray("names") ?: JSONArray()
            GitHub.Release(
                o.getString("tag"), o.getString("version"),
                (0 until a.length()).map { a.getJSONObject(it).let { x -> GitHub.Asset(x.getString("name"), x.getString("url"), x.optLong("size", -1)) } },
                (0 until n.length()).map { n.getString(it) },
                o.optString("page"), o.optString("source", "リリース"), o.optString("json", "").ifBlank { null },
            ) to o.optLong("at", 0)
        }
    } catch (_: Throwable) {
        null
    }

    fun forgetRelease(c: Context, key: String) {
        prefs(c).edit().remove(KEY_REL + key).apply()
    }

    /** repo 名が分かった時に入れる */
    fun setRepo(c: Context, key: String, owner: String?, repo: String, alts: List<String> = emptyList()) {
        val list = apps(c)
        val u = user(c)
        val o = if (owner == null || owner.equals(u, ignoreCase = true)) null else owner
        // 同じ repo が既に一覧にあれば、自動で足した方は消す
        val target = list.firstOrNull { it.key == key } ?: return
        val dup = list.any { it !== target && it.repo.equals(repo, true) && it.ownerOr(u).equals(o ?: u, true) }
        save(c, if (dup) list.filterNot { it.key == key } else list.map { if (it.key == key) it.copy(repo = repo, owner = o, alts = alts) else it })
    }

    /** パッケージ名が分かった時に覚えておく */
    fun setPackage(c: Context, key: String, pkg: String) {
        val list = apps(c)
        if (list.none { it.key == key && it.pkg != pkg }) return
        // 自動で足した同じアプリ（repo 名不明）があれば、そちらは消す（二重に並ばないように）
        val dupAuto = list.any { it.repoUnknown && it.pkg == pkg && it.key != key }
        // 手で足した物にパッケージID が分かった時は、そのアプリの「消した印」を外す（一覧にあるので自動では足されない）
        val d = dismissed(c)
        if (pkg in d && list.any { it.key == key && !it.repoUnknown }) prefs(c).edit().putStringSet(KEY_DISMISSED, d - pkg).commit()
        save(c, list.filterNot { it.repoUnknown && it.pkg == pkg && it.key != key }
            .map { if (it.key == key) it.copy(pkg = pkg) else it }, bump = dupAuto)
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
