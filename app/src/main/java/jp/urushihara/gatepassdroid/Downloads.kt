package jp.urushihara.gatepassdroid

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.OpenableColumns
import java.io.File
import java.io.IOException
import java.util.zip.ZipFile

/** ダウンロードフォルダで見つけた（または自分で選んだ）APK 1つ */
data class FoundApk(
    val file: File,
    val shownName: String,
    val label: String?,
    val pkg: String?,
    val versionName: String?,
    val versionCode: Long,
    val modified: Long,
    val size: Long,
    val installed: String?,
    val error: String?,
    val picked: Boolean = false,
    /** 入っている版の versionCode（入っていなければ null） */
    val installedCode: Long? = null,
    /** ZIP から取り出した APK の時：ZIP の名前・場所と、ZIP の中の場所 */
    val zipName: String? = null,
    val zipPath: String? = null,
    val entryName: String? = null,
    /** APK が複数入った ZIP の時：中の APK（押すと選ぶ一覧を出す） */
    val children: List<FoundApk> = emptyList(),
) {
    val isGroup: Boolean get() = children.isNotEmpty()
}

/**
 * 「ダウンロード済みを探す」：端末のダウンロードフォルダ（中のフォルダも）の APK と、APK が入った ZIP を探す。
 * Android 11 以降は APK を探すのに「すべてのファイルへのアクセス」の許可が要る（APK は写真や動画ではないため）。
 * Android 10 以下は「ストレージ」の許可。探すだけで、ファイルを外へ送ったり消したりはしない。
 */
object Downloads {
    private const val MAX_DEPTH = 4
    /** ZIP の中の APK をこれより大きければ取り出さない（端末の空きを使い切らないように） */
    private const val MAX_ENTRY = 1024L * 1024 * 1024

    fun dir(): File = @Suppress("DEPRECATION") Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)

    fun hasPermission(c: Context): Boolean =
        if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else c.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    /** 探して新しい順に並べる（呼んだスレッドで読む） */
    fun scan(c: Context): List<FoundApk> {
        val root = dir()
        if (!root.exists()) throw IOException("ダウンロードフォルダがありません: ${root.path}")
        val found = ArrayList<File>()
        val zips = ArrayList<File>()
        fun walk(d: File, depth: Int) {
            val list = d.listFiles() ?: return
            for (f in list) {
                if (f.isDirectory) {
                    if (depth < MAX_DEPTH && !f.name.startsWith(".")) walk(f, depth + 1)
                } else if (f.length() > 0 && f.name.endsWith(".apk", ignoreCase = true)) {
                    found += f
                } else if (f.length() > 0 && f.name.endsWith(".zip", ignoreCase = true)) {
                    zips += f
                }
            }
        }
        walk(root, 0)
        if (root.listFiles() == null) {
            throw IOException("ダウンロードフォルダの中を読めませんでした（許可が無いか、端末に止められました）: ${root.path}")
        }
        // ZIP から取り出した APK の置き場は毎回作り直す
        val zdir = File(c.cacheDir, "zipscan")
        zdir.deleteRecursively()
        val items = ArrayList<FoundApk>()
        found.forEach { items += describe(c, it) }
        zips.forEachIndexed { i, z ->
            try {
                fromZip(c, z, File(zdir, "z$i"))?.let { items += it }
            } catch (e: Throwable) {
                LogBook.add("ZIP を開けませんでした（飛ばします）: ${z.path}\n${e.javaClass.simpleName}: ${e.message}")
            }
        }
        return items.sortedByDescending { it.modified }
    }

    /**
     * ZIP の中の APK を取り出して読む。APK が無ければ null。
     * 1つならその APK の項目、複数なら「ZIP の項目（中の APK を選ぶ）」を返す。
     */
    fun fromZip(c: Context, zip: File, outDir: File, shownZipName: String = zip.name, picked: Boolean = false): FoundApk? {
        val apks = ArrayList<FoundApk>()
        ZipFile(zip).use { z ->
            val names = z.entries().toList()
                .filter { !it.isDirectory && it.name.endsWith(".apk", ignoreCase = true) && !it.name.contains("__MACOSX") }
            names.forEachIndexed { i, e ->
                val base = e.name.substringAfterLast('/')
                if (e.size > MAX_ENTRY) {
                    LogBook.add("ZIP の中の APK が大きすぎるので飛ばします: $shownZipName / ${e.name}（${e.size} バイト）")
                    return@forEachIndexed
                }
                outDir.mkdirs()
                val out = File(outDir, "$i-$base")
                z.getInputStream(e).use { ins -> out.outputStream().use { o -> ins.copyTo(o, 64 * 1024) } }
                val d = describe(c, out, base, picked)
                apks += d.copy(modified = zip.lastModified(), zipName = shownZipName, zipPath = zip.path, entryName = e.name)
            }
        }
        return when {
            apks.isEmpty() -> null
            apks.size == 1 -> apks[0]
            else -> FoundApk(zip, shownZipName, null, null, null, 0, zip.lastModified(), zip.length(), null, null,
                picked, null, shownZipName, zip.path, null, apks)
        }
    }

    /** ZIP から取り出した APK が消えていたら（端末が一時ファイルを掃除した時）、もう一度取り出す */
    fun ensureExtracted(f: FoundApk) {
        if (f.file.exists() || f.zipPath == null || f.entryName == null) return
        ZipFile(File(f.zipPath)).use { z ->
            val e = z.getEntry(f.entryName) ?: throw IOException("ZIP の中に ${f.entryName} がありません: ${f.zipPath}")
            f.file.parentFile?.mkdirs()
            z.getInputStream(e).use { ins -> f.file.outputStream().use { o -> ins.copyTo(o, 64 * 1024) } }
        }
    }

    /** APK の中身（アプリ名・版）と、入っている版を読む */
    fun describe(c: Context, f: File, shownName: String = f.name, picked: Boolean = false): FoundApk {
        val pm = c.packageManager
        return try {
            val info = if (Build.VERSION.SDK_INT >= 33) pm.getPackageArchiveInfo(f.path, PackageManager.PackageInfoFlags.of(0))
            else @Suppress("DEPRECATION") pm.getPackageArchiveInfo(f.path, 0)
            if (info == null) {
                FoundApk(f, shownName, null, null, null, 0, f.lastModified(), f.length(), null, "APK として読めません（壊れているか、ダウンロードの途中です）", picked)
            } else {
                val label = info.applicationInfo?.let {
                    it.sourceDir = f.path
                    it.publicSourceDir = f.path
                    try { pm.getApplicationLabel(it).toString() } catch (_: Throwable) { null }
                }
                val inst = Installer.installedInfo(c, info.packageName)
                FoundApk(f, shownName, label, info.packageName, info.versionName, Installer.versionCodeOf(info),
                    f.lastModified(), f.length(), inst?.let { it.versionName ?: "?" }, null, picked,
                    inst?.let { Installer.versionCodeOf(it) })
            }
        } catch (e: Throwable) {
            FoundApk(f, shownName, null, null, null, 0, f.lastModified(), f.length(), null,
                "APK を読めませんでした: ${e.javaClass.simpleName}: ${e.message}", picked)
        }
    }

    /** 「ファイルを選ぶ」で選んだファイルを、ゲートパスの中へ写してから読む（呼んだスレッドで読む） */
    fun copyPicked(c: Context, uri: Uri): Pair<File, String> {
        var name = "picked.apk"
        var modified = 0L
        c.contentResolver.query(uri, null, null, null, null)?.use { cur ->
            if (cur.moveToFirst()) {
                val i = cur.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (i >= 0) cur.getString(i)?.let { name = it }
                val m = cur.getColumnIndex("last_modified")
                if (m >= 0 && !cur.isNull(m)) modified = cur.getLong(m)
            }
        }
        val dir = File(c.cacheDir, "picked").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }  // 前に選んだ物は消す（ゲートパスの中の写しだけ。元のファイルは消さない）
        val safe = name.replace(Regex("[/\\\\:*?\"<>|]"), "_")
        val out = File(dir, if (safe.endsWith(".apk", true) || safe.endsWith(".zip", true)) safe else "$safe.apk")
        val ins = c.contentResolver.openInputStream(uri) ?: throw IOException("選んだファイルを開けませんでした: $uri")
        ins.use { i -> out.outputStream().use { o -> i.copyTo(o, 64 * 1024) } }
        if (modified > 0) out.setLastModified(modified)
        return out to name
    }
}
