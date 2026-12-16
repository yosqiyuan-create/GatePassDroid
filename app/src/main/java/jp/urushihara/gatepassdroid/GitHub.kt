package jp.urushihara.gatepassdroid

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * GitHub の公開 repo の Releases だけを見る（トークンは使わない）。
 * 通信先は api.github.com・github.com（APK の置き場）・raw.githubusercontent.com（パッケージ名を調べる時だけ）。
 */
object GitHub {
    /** リリースに付いている APK 1つ */
    data class Asset(val name: String, val url: String, val size: Long)

    data class Release(
        val tag: String,
        val version: String,
        /** 付いている APK（無ければ空） */
        val apks: List<Asset>,
        val assetNames: List<String>,
        val pageUrl: String,
        /** どこから見つけたか（「リリース」か「repo の中」） */
        val source: String = "リリース",
        /** repo の version.json に書いてある版（無ければ null） */
        val jsonVersion: String? = null,
    )

    private fun get(url: String, accept: String = "application/vnd.github+json"): Pair<Int, String> {
        val c = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000
            readTimeout = 20000
            setRequestProperty("Accept", accept)
            setRequestProperty("User-Agent", "GatePassDroid")
        }
        try {
            val code = c.responseCode
            val body = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            return code to body
        } finally {
            c.disconnect()
        }
    }

    private fun rateLimited(code: Int, url: String, body: String) =
        IOException("GitHub の回数制限に当たりました（HTTP $code）。しばらく（最大1時間）待ってから「更新を確認」を押してください。\n$url\n$body")

    /**
     * 最新を調べる（呼んだスレッドで通信する）。
     * 1. GitHub Releases の最新に APK があればそれ。
     * 2. リリースが無い（HTTP 404）・APK が付いていない・version.json の方が新しい時は、repo の中に置かれた APK を探す。
     *    版は APK のファイル名（…-v1.2.3.apk）と version.json の両方から読む。
     * 3. どちらにも APK が無ければ、apks が空の Release（画面に「APKがありません」）。
     */
    fun latest(user: String, repo: String): Release {
        val json = jsonVersion(user, repo)
        val rel = releaseLatest(user, repo)
        val relNewerOrSame = rel != null && rel.apks.isNotEmpty() && (json == null || !isNewer(json, rel.version))
        if (relNewerOrSame) return rel!!.copy(jsonVersion = json)
        val inRepo = repoApks(user, repo, json)
        if (inRepo != null && inRepo.apks.isNotEmpty()) {
            // リリースにも APK がある時は、新しい方を使う
            if (rel != null && rel.apks.isNotEmpty() && !isNewer(inRepo.version, rel.version)) return rel.copy(jsonVersion = json)
            return inRepo
        }
        if (rel != null) return rel.copy(jsonVersion = json)
        return inRepo ?: throw IOException("repo が見つかりません（HTTP 404）。ユーザー名・repo 名が合っているか、公開 repo かを確かめてください。\nhttps://github.com/$user/$repo")
    }

    /** Releases の最新。リリースが無ければ null */
    private fun releaseLatest(user: String, repo: String): Release? {
        val api = "https://api.github.com/repos/$user/$repo/releases/latest"
        val (code, body) = get(api)
        if (code == 404) return null
        if (code == 403 || code == 429) throw rateLimited(code, api, body)
        if (code !in 200..299) throw IOException("GitHub のリリースを確認できませんでした（HTTP $code）\n$api\n$body")
        val j = JSONObject(body)
        val tag = j.getString("tag_name")
        val assets = j.getJSONArray("assets")
        val names = ArrayList<String>()
        val apks = ArrayList<Asset>()
        for (i in 0 until assets.length()) {
            val a = assets.getJSONObject(i)
            val name = a.getString("name")
            names += name
            if (name.endsWith(".apk", ignoreCase = true)) {
                apks += Asset(name, a.getString("browser_download_url"), a.optLong("size", -1))
            }
        }
        return Release(tag, cleanVersion(tag), apks, names, j.optString("html_url", "https://github.com/$user/$repo/releases"))
    }

    /** repo の version.json の "version"。無ければ null（raw.githubusercontent.com から読むので回数制限に数えられない） */
    fun jsonVersion(user: String, repo: String): String? = try {
        val (code, body) = get("https://raw.githubusercontent.com/$user/$repo/HEAD/version.json", "text/plain")
        if (code in 200..299) JSONObject(body).optString("version", "").trim().ifBlank { null } else null
    } catch (_: Throwable) {
        null
    }

    /** ファイル名の版（GatePassDroid-v1.1.0.apk → 1.1.0）。無ければ null */
    fun versionInName(fileName: String): String? =
        Regex("(?<![0-9A-Za-z])[vV]?(\\d+(?:\\.\\d+)+)").findAll(fileName.substringAfterLast('/')).lastOrNull()?.groupValues?.get(1)

    /**
     * repo の中に置かれた APK を探す。repo が無ければ null。
     * 版がいちばん新しい APK だけを候補にする（CPU 違いで複数あれば全部）。
     */
    private fun repoApks(user: String, repo: String, json: String?): Release? {
        var api = "https://api.github.com/repos/$user/$repo/git/trees/HEAD?recursive=1"
        var (code, body) = get(api)
        if (code == 404 || code == 422) {
            // HEAD で引けない時は、既定のブランチ名で引き直す
            val info = "https://api.github.com/repos/$user/$repo"
            val (c2, b2) = get(info)
            if (c2 == 404) return null
            if (c2 == 403 || c2 == 429) throw rateLimited(c2, info, b2)
            if (c2 !in 200..299) throw IOException("repo を確認できませんでした（HTTP $c2）\n$info\n$b2")
            val branch = JSONObject(b2).optString("default_branch", "main")
            api = "https://api.github.com/repos/$user/$repo/git/trees/$branch?recursive=1"
            val r = get(api); code = r.first; body = r.second
        }
        if (code == 404) return null
        if (code == 409) {
            // 空の repo
            return Release("", json ?: "-", emptyList(), emptyList(), "https://github.com/$user/$repo", "repo の中", json)
        }
        if (code == 403 || code == 429) throw rateLimited(code, api, body)
        if (code !in 200..299) throw IOException("repo の中を確認できませんでした（HTTP $code）\n$api\n$body")
        val tree = JSONObject(body).getJSONArray("tree")
        val all = ArrayList<Pair<String, Long>>()
        for (i in 0 until tree.length()) {
            val t = tree.getJSONObject(i)
            val path = t.getString("path")
            if (t.optString("type") == "blob" && path.endsWith(".apk", ignoreCase = true)) all += path to t.optLong("size", -1)
        }
        val names = all.map { it.first }
        if (all.isEmpty()) {
            return Release("", json ?: "-", emptyList(), names, "https://github.com/$user/$repo", "repo の中", json)
        }
        val withVer = all.filter { versionInName(it.first) != null }
        val (version, picked) = if (withVer.isNotEmpty()) {
            val top = withVer.map { versionInName(it.first)!! }.reduce { a, b -> if (isNewer(b, a)) b else a }
            top to withVer.filter { !isNewer(top, versionInName(it.first)!!) && !isNewer(versionInName(it.first)!!, top) }
        } else {
            (json ?: "?") to all
        }
        val assets = picked.map { (path, size) ->
            val enc = path.split('/').joinToString("/") { java.net.URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
            // Git LFS で置かれた APK は raw だと中身でなく目印の小さいファイルなので、media の方から取る
            val url = if (size in 0..1023) "https://media.githubusercontent.com/media/$user/$repo/HEAD/$enc"
            else "https://raw.githubusercontent.com/$user/$repo/HEAD/$enc"
            Asset(path.substringAfterLast('/'), url, if (size in 0..1023) -1 else size)
        }
        return Release(version, version, assets, names, "https://github.com/$user/$repo", "repo の中", json)
    }

    /** "v1.2.18" → "1.2.18"、"MercolleDroid-v1.0" → "1.0" */
    fun cleanVersion(tag: String): String {
        val m = Regex("(\\d+(?:\\.\\d+)*)").find(tag)
        return m?.value ?: tag.removePrefix("v")
    }

    /**
     * repo の app/build.gradle(.kts) から applicationId を読んでパッケージ名を調べる。
     * 分からなければ null（その時は APK をダウンロードした後に APK から読む）。
     */
    fun findPackage(user: String, repo: String): String? {
        val paths = listOf("app/build.gradle.kts", "app/build.gradle")
        for (p in paths) {
            try {
                val (code, body) = get("https://raw.githubusercontent.com/$user/$repo/HEAD/$p", "text/plain")
                if (code !in 200..299) continue
                val m = Regex("applicationId\\s*=?\\s*[\"']([A-Za-z0-9_.]+)[\"']").find(body)
                if (m != null) return m.groupValues[1]
            } catch (_: Throwable) {
            }
        }
        return null
    }

    /** a が b より新しければ true（1.0.10 > 1.0.9 のように数字で比べる。1.0 と 1.0.0 は同じ） */
    fun isNewer(a: String, b: String): Boolean {
        val x = cleanVersion(a).split('.').map { it.toIntOrNull() ?: 0 }
        val y = cleanVersion(b).split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(x.size, y.size)) {
            val p = x.getOrElse(i) { 0 }
            val q = y.getOrElse(i) { 0 }
            if (p != q) return p > q
        }
        return false
    }
}
