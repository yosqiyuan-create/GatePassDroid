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
    data class Release(
        val tag: String,
        val version: String,
        val apkUrl: String?,
        val apkName: String?,
        val size: Long,
        val assetNames: List<String>,
        val pageUrl: String,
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

    /** 最新のリリースを調べる（呼んだスレッドで通信する） */
    fun latest(user: String, repo: String): Release {
        val api = "https://api.github.com/repos/$user/$repo/releases/latest"
        val (code, body) = get(api)
        if (code == 404) throw IOException("リリースがありません（HTTP 404）。repo 名・ユーザー名が合っているか、公開 repo か、リリースが出ているかを確かめてください。\n$api\n$body")
        if (code == 403 || code == 429) throw IOException("GitHub の回数制限に当たりました（HTTP $code）。しばらく（最大1時間）待ってから「更新を確認」を押してください。\n$api\n$body")
        if (code !in 200..299) throw IOException("GitHub のリリースを確認できませんでした（HTTP $code）\n$api\n$body")
        val j = JSONObject(body)
        val tag = j.getString("tag_name")
        val assets = j.getJSONArray("assets")
        val names = ArrayList<String>()
        var apkUrl: String? = null
        var apkName: String? = null
        var size = -1L
        for (i in 0 until assets.length()) {
            val a = assets.getJSONObject(i)
            val name = a.getString("name")
            names += name
            if (apkUrl == null && name.endsWith(".apk", ignoreCase = true)) {
                apkUrl = a.getString("browser_download_url")
                apkName = name
                size = a.optLong("size", -1)
            }
        }
        return Release(tag, cleanVersion(tag), apkUrl, apkName, size, names, j.optString("html_url", "https://github.com/$user/$repo/releases"))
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
