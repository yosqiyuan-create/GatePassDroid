package jp.urushihara.gatepassdroid

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import java.io.File
import java.io.IOException

/**
 * タブレットに入っている漆原さんのアプリ（パッケージID が jp.urushihara. で始まる物）を自動で一覧に足し、
 * その repo 名を GitHub のユーザーの公開 repo から探す（repo の app/build.gradle(.kts) の applicationId と照らし合わせる）。
 */
object AutoApps {
    /** 自動で一覧に足すパッケージID の頭 */
    val PREFIXES = listOf("jp.urushihara.", "com.urushihara.")

    /**
     * パッケージID → repo 名の対応（最初から入れておく物）。
     * データ蔵の repo の applicationId は jp.urushihara.datagura なので、両方入れておく。
     */
    val KNOWN: Map<String, String> = mapOf(
        "jp.urushihara.droidtoshokan" to "DroidToshokan",
        "jp.urushihara.dataguradroid" to "DataGuraDroid",
        "jp.urushihara.datagura" to "DataGuraDroid",
        "jp.urushihara.gatepassdroid" to "GatePassDroid",
        "jp.urushihara.mercolledroid" to "MercolleDroid",
        "jp.urushihara.handdraw" to "HandDraw",
        "com.urushihara.webtv" to "webtv-android",
    )

    /** 同じアプリの APK をほかの repo にも置いている物（一番新しい版を使う） */
    val KNOWN_ALTS: Map<String, List<String>> = mapOf(
        "com.urushihara.webtv" to listOf("WebTV"),
    )

    fun isOurs(pkg: String): Boolean = PREFIXES.any { pkg.startsWith(it) }

    /** パッケージID から思い当たる repo 名（対応に無ければ、パッケージID の最後の部分） */
    fun guessRepo(pkg: String): String = KNOWN[pkg] ?: pkg.substringAfterLast('.')

    /** 思い当たる repo 名を全部（ほかの repo も） */
    fun guessRepos(pkg: String): List<String> = listOf(guessRepo(pkg)) + (KNOWN_ALTS[pkg] ?: emptyList())

    /** 入っている jp.urushihara.* のうち、一覧に無く、消してもいない物を足す。足した物を返す */
    fun addInstalled(c: Context): List<AppEntry> {
        val pm = c.packageManager
        val installed = if (Build.VERSION.SDK_INT >= 33) pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(0))
        else @Suppress("DEPRECATION") pm.getInstalledPackages(0)
        val list = Store.apps(c)
        val known = list.mapNotNull { it.pkg }.toSet()
        val dismissed = Store.dismissed(c)
        val dismissedRepos = Store.dismissedRepos(c)
        // 一覧にある repo（パッケージID がまだ分からない物も）と同じアプリは足さない
        val listedRepos = list.filter { !it.repoUnknown }.map { it.repo.lowercase() }.toSet()
        val add = installed
            .filter { isOurs(it.packageName) && it.packageName !in known && it.packageName !in dismissed }
            .filter { p -> guessRepos(p.packageName).none { r -> r.lowercase() in dismissedRepos || r.lowercase() in listedRepos } }
            .sortedBy { it.packageName }
            .map { p ->
                val label = p.applicationInfo?.let { try { pm.getApplicationLabel(it).toString() } catch (_: Throwable) { null } }
                val name = label?.takeIf { it.isNotBlank() } ?: p.packageName
                // 対応表にある物は repo 名も入れて足す
                val repo = KNOWN[p.packageName]
                if (repo != null) AppEntry(repo, name, p.packageName, null, KNOWN_ALTS[p.packageName] ?: emptyList())
                else AppEntry("", name, p.packageName, null)
            }
        Store.addAuto(c, add)
        return add
    }

    /**
     * パッケージID の repo 名を探す（呼んだスレッドで通信する）。見つからない・一致しない時は null。
     * - 対応（KNOWN）にあれば、その repo。
     * - 無ければ、パッケージID の最後の部分と同じ名前の repo を探し、その repo の APK（無ければ build.gradle の applicationId）の
     *   パッケージID が一致した時だけ結び付ける。
     */
    fun findRepo(c: Context, user: String, pkg: String): String? {
        KNOWN[pkg]?.let { return it }
        val name = pkg.substringAfterLast('.')
        if (!Store.isValidRepo(name)) return null
        // 同じ名前の repo（大文字小文字の違いは GitHub が正しい名前に直して返す）
        val info = "https://api.github.com/repos/$user/$name"
        val (code, body) = GitHub.get(info)
        if (code == 404) return null
        if (code !in 200..299) throw IOException("repo を確認できませんでした（HTTP $code）\n$info\n$body")
        val repo = org.json.JSONObject(body).optString("name", name)
        // 見つかった APK のパッケージID を確かめる
        val rel = GitHub.latest(user, repo)
        val asset = Abi.choose(rel.apks) ?: rel.apks.firstOrNull()
        if (asset != null) {
            val f = File(c.cacheDir, "probe/${repo}.apk")
            try {
                Installer.download(asset.url, asset.size, f) { _, _ -> }
                val apkPkg = Installer.archiveInfo(c, f).packageName
                if (apkPkg == pkg) return repo
                LogBook.add("$user/$repo の APK のパッケージID（$apkPkg）が $pkg と違うので結び付けません")
                return null
            } finally {
                f.delete()
            }
        }
        // APK が無い時は build.gradle の applicationId で確かめる
        val id = GitHub.findPackage(user, repo)
        if (id == pkg) return repo
        LogBook.add("$user/$repo に $pkg の APK が見つからないので結び付けません")
        return null
    }
}
