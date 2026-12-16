package jp.urushihara.gatepassdroid

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import org.json.JSONArray
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * タブレットに入っている漆原さんのアプリ（パッケージID が jp.urushihara. で始まる物）を自動で一覧に足し、
 * その repo 名を GitHub のユーザーの公開 repo から探す（repo の app/build.gradle(.kts) の applicationId と照らし合わせる）。
 */
object AutoApps {
    const val PREFIX = "jp.urushihara."

    /** repo 名 → applicationId（調べた物。アプリを閉じるまで覚える。null＝その repo には無い） */
    private val appIdCache = HashMap<String, String?>()
    private var reposCache: Pair<String, List<String>>? = null

    /** 入っている jp.urushihara.* のうち、一覧に無く、消してもいない物を足す。足した物を返す */
    fun addInstalled(c: Context): List<AppEntry> {
        val pm = c.packageManager
        val installed = if (Build.VERSION.SDK_INT >= 33) pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(0))
        else @Suppress("DEPRECATION") pm.getInstalledPackages(0)
        val list = Store.apps(c)
        val known = list.mapNotNull { it.pkg }.toSet()
        val dismissed = Store.dismissed(c)
        val add = installed
            .filter { it.packageName.startsWith(PREFIX) && it.packageName !in known && it.packageName !in dismissed }
            .sortedBy { it.packageName }
            .map { p ->
                val label = p.applicationInfo?.let { try { pm.getApplicationLabel(it).toString() } catch (_: Throwable) { null } }
                AppEntry("", label?.takeIf { it.isNotBlank() } ?: p.packageName, p.packageName, null)
            }
        Store.addAuto(c, add)
        return add
    }

    /** ユーザーの公開 repo の名前（最大 300 件） */
    private fun userRepos(user: String): List<String> {
        reposCache?.let { if (it.first.equals(user, true)) return it.second }
        val out = ArrayList<String>()
        for (page in 1..3) {
            val url = "https://api.github.com/users/$user/repos?per_page=100&type=owner&sort=pushed&page=$page"
            val c = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15000
                readTimeout = 20000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "GatePassDroid")
            }
            try {
                val code = c.responseCode
                val body = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
                if (code == 403 || code == 429) throw IOException("GitHub の回数制限に当たりました（HTTP $code）。しばらく待ってから「更新を確認」を押してください。\n$url\n$body")
                if (code !in 200..299) throw IOException("GitHub の repo の一覧を読めませんでした（HTTP $code）\n$url\n$body")
                val arr = JSONArray(body)
                for (i in 0 until arr.length()) out += arr.getJSONObject(i).getString("name")
                if (arr.length() < 100) break
            } finally {
                c.disconnect()
            }
        }
        reposCache = user to out
        return out
    }

    private fun norm(s: String) = s.lowercase().replace("-", "").replace("_", "").replace(".", "")

    /** パッケージID に名前が近い repo から順に並べる */
    private fun ordered(pkg: String, label: String, repos: List<String>): List<String> {
        val seg = norm(pkg.removePrefix(PREFIX))
        val lab = norm(label)
        fun score(r: String): Int {
            val n = norm(r)
            return when {
                n == seg || n == seg + "droid" || n.removeSuffix("droid") == seg.removeSuffix("droid") -> 0
                n == lab -> 1
                seg.length >= 4 && (n.contains(seg) || seg.contains(n.removeSuffix("droid"))) -> 2
                n.endsWith("droid") -> 3
                else -> 4
            }
        }
        return repos.sortedBy { score(it) }
    }

    /** パッケージID の repo 名を探す。見つからなければ null（呼んだスレッドで通信する） */
    fun findRepo(user: String, pkg: String, label: String): String? {
        val repos = userRepos(user)
        for (r in ordered(pkg, label, repos)) {
            val key = "$user/$r".lowercase()
            val id = if (appIdCache.containsKey(key)) appIdCache[key] else GitHub.findPackage(user, r).also { appIdCache[key] = it }
            if (id == pkg) return r
        }
        return null
    }
}
