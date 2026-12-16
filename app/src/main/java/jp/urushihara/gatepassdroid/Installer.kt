package jp.urushihara.gatepassdroid

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** 署名が今入っている物と違う時（データを消さないと入れられない） */
class SignatureMismatchException(message: String) : Exception(message)

/** 今入っている物より古い版の時（そのままでは入れられない） */
class DowngradeException(message: String) : Exception(message)

object Installer {
    private val main = Handler(Looper.getMainLooper())
    const val EXTRA_REPO = "repo"
    const val EXTRA_NAME = "name"

    /** 入っている版（versionName）。入っていなければ null */
    fun installedInfo(c: Context, pkg: String?): PackageInfo? {
        if (pkg.isNullOrBlank()) return null
        return try {
            if (Build.VERSION.SDK_INT >= 33) c.packageManager.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0))
            else @Suppress("DEPRECATION") c.packageManager.getPackageInfo(pkg, 0)
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }
    }

    @Suppress("DEPRECATION")
    fun versionCodeOf(p: PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= 28) p.longVersionCode else p.versionCode.toLong()

    /** APK をファイルにダウンロードする（呼んだスレッドで通信する）。progress は 0〜100（大きさ不明なら -1） */
    fun download(url: String, size: Long, dest: File, progress: (Int, Long) -> Unit) {
        dest.parentFile?.mkdirs()
        val tmp = File(dest.path + ".part")
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000
            readTimeout = 30000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "GatePassDroid")
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                val body = conn.errorStream?.bufferedReader()?.use { it.readText() } ?: ""
                throw IOException("APK をダウンロードできませんでした（HTTP $code）\n$url\n$body")
            }
            val total = if (size > 0) size else conn.contentLengthLong
            conn.inputStream.use { ins ->
                FileOutputStream(tmp).use { out ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    var last = -2
                    while (true) {
                        val n = ins.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        val p = if (total > 0) (done * 100 / total).toInt().coerceIn(0, 100) else -1
                        if (p != last) {
                            last = p
                            val d = done
                            main.post { progress(p, d) }
                        }
                    }
                    out.fd.sync()
                }
            }
            if (dest.exists()) dest.delete()
            if (!tmp.renameTo(dest)) throw IOException("ダウンロードしたファイルを置けませんでした: ${dest.path}")
        } finally {
            conn.disconnect()
            if (tmp.exists()) tmp.delete()
        }
    }

    /** APK の中身（パッケージ名・版・署名）を読む */
    @Suppress("DEPRECATION")
    fun archiveInfo(c: Context, apk: File): PackageInfo {
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val info = if (Build.VERSION.SDK_INT >= 33) {
            c.packageManager.getPackageArchiveInfo(apk.path, PackageManager.PackageInfoFlags.of(flags.toLong()))
        } else {
            c.packageManager.getPackageArchiveInfo(apk.path, flags)
        }
        return info ?: throw IOException("ダウンロードした APK を読めませんでした（壊れているか APK ではありません）: ${apk.name}（${apk.length()} バイト）")
    }

    @Suppress("DEPRECATION")
    private fun installedWithSigs(c: Context, pkg: String): PackageInfo? {
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        return try {
            if (Build.VERSION.SDK_INT >= 33) c.packageManager.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(flags.toLong()))
            else c.packageManager.getPackageInfo(pkg, flags)
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }
    }

    /** 署名の指紋（SHA-256）。読めなければ空 */
    @Suppress("DEPRECATION")
    fun signerHashes(p: PackageInfo): Set<String> {
        val sigs: Array<Signature>? = if (Build.VERSION.SDK_INT >= 28) {
            val si = p.signingInfo ?: return emptySet()
            if (si.hasMultipleSigners()) si.apkContentsSigners else si.signingCertificateHistory
        } else {
            p.signatures
        }
        return sigs?.map { sha256(it.toByteArray()) }?.toSet() ?: emptySet()
    }

    private fun sha256(b: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(b).joinToString(":") { "%02X".format(it) }

    /**
     * 入れる前の確かめ：署名が違う・古い版、の時は例外で止める（勝手にアンインストールはしない）。
     * 戻り値はログに出す一言。
     */
    fun check(c: Context, name: String, archive: PackageInfo): String {
        val installed = installedWithSigs(c, archive.packageName) ?: return "まだ入っていません（新しく入れます）"
        val newSigs = signerHashes(archive)
        val oldSigs = signerHashes(installed)
        if (newSigs.isNotEmpty() && oldSigs.isNotEmpty()) {
            // 署名の履歴（キーの付け替え）も見る：新しい APK の履歴に今の署名が入っていれば上書きできる
            val ok = oldSigs.any { it in newSigs } || newSigs.any { it in oldSigs }
            if (!ok) {
                throw SignatureMismatchException(
                    "「$name」は署名（作った人の鍵）が今入っている物と違うため、このままでは入れられません。\n" +
                    "入れるには今の「$name」をアンインストールする必要があり、その時「$name」のデータは消えます。\n" +
                    "ゲートパスは勝手にアンインストールしません。ここで止めました。\n" +
                    "パッケージ: ${archive.packageName}\n" +
                    "今入っている署名: ${oldSigs.joinToString(", ")}\n" +
                    "新しい APK の署名: ${newSigs.joinToString(", ")}"
                )
            }
        }
        val oldCode = versionCodeOf(installed)
        val newCode = versionCodeOf(archive)
        if (newCode < oldCode) {
            throw DowngradeException(
                "「$name」の新しい APK（${archive.versionName} / versionCode $newCode）は、今入っている物（${installed.versionName} / versionCode $oldCode）より古いため、上書きできません。ここで止めました。"
            )
        }
        return if (newSigs.isEmpty() || oldSigs.isEmpty()) "署名を読めなかったので、確かめはインストーラーに任せます"
        else "署名は今入っている物と同じです（データは残ります）"
    }

    /** ダウンロードした APK をインストーラーに渡し、インストールの確認画面を出す（最後の「インストール」は本人が押す） */
    fun install(c: Context, apk: File, pkg: String, repo: String, name: String) {
        val pi = c.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(pkg)
        params.setSize(apk.length())
        val sessionId = pi.createSession(params)
        val session = pi.openSession(sessionId)
        try {
            apk.inputStream().use { ins ->
                session.openWrite("base.apk", 0, apk.length()).use { out ->
                    ins.copyTo(out, 64 * 1024)
                    session.fsync(out)
                }
            }
            val flags = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            else PendingIntent.FLAG_UPDATE_CURRENT
            val intent = Intent(c, InstallResultReceiver::class.java)
                .setPackage(c.packageName)
                .putExtra(EXTRA_REPO, repo)
                .putExtra(EXTRA_NAME, name)
            val pending = PendingIntent.getBroadcast(c, sessionId, intent, flags)
            session.commit(pending.intentSender)
        } catch (e: Throwable) {
            try { session.abandon() } catch (_: Throwable) {}
            throw e
        } finally {
            session.close()
        }
    }
}

/** インストーラーからの結果。確認画面が要る時は出し、結果はログに全文で出す */
class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val name = intent.getStringExtra(Installer.EXTRA_NAME) ?: "?"
        val repo = intent.getStringExtra(Installer.EXTRA_REPO) ?: ""
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm: Intent? = if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }
                LogBook.add("「$name」インストールの確認画面を開きます。「インストール」（または「更新」）を押してください")
                if (confirm != null) {
                    val a = MainActivity.current
                    try {
                        if (a != null) a.startActivity(confirm) else c.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    } catch (e: Throwable) {
                        LogBook.error("「$name」インストールの確認画面を開けませんでした", e)
                        LogBook.add("終了")
                        MainActivity.current?.installFinished(repo)
                    }
                }
            }
            PackageInstaller.STATUS_SUCCESS -> {
                // インストールした後に、パッケージIDを自動で覚える（一覧のアプリの時）
                val pkg = intent.getStringExtra(PackageInstaller.EXTRA_PACKAGE_NAME)
                if (pkg != null && repo.isNotEmpty() && !repo.startsWith(MainActivity.FILE_KEY)) Store.setPackage(c, repo, pkg)
                LogBook.add("「$name」のインストールが終わりました")
                LogBook.add("終了")
                MainActivity.current?.installFinished(repo)
            }
            PackageInstaller.STATUS_FAILURE_ABORTED -> {
                LogBook.add("「$name」のインストールは取り消されました（確認画面で「キャンセル」）")
                LogBook.add("終了")
                MainActivity.current?.installFinished(repo)
            }
            else -> {
                val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: ""
                val other = intent.getStringExtra(PackageInstaller.EXTRA_OTHER_PACKAGE_NAME)
                val hint = when (status) {
                    PackageInstaller.STATUS_FAILURE_CONFLICT ->
                        "\n署名が今入っている物と違うか、同じ名前の別アプリがあります。入れるにはアンインストール（データが消えます）が必要です。ゲートパスは勝手にアンインストールしません。"
                    PackageInstaller.STATUS_FAILURE_STORAGE -> "\n端末の空き容量が足りません。"
                    PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "\nこの端末の Android では動かない APK です。"
                    PackageInstaller.STATUS_FAILURE_BLOCKED -> "\n端末（Play プロテクト等）に止められました。"
                    else -> ""
                }
                LogBook.add(
                    "エラー: 「$name」をインストールできませんでした\n" + App.deviceLine() +
                        "\nstatus=$status\n$msg" + (other?.let { "\n相手のパッケージ: $it" } ?: "") + hint
                )
                LogBook.add("終了")
                MainActivity.current?.installFinished(repo)
            }
        }
    }
}
