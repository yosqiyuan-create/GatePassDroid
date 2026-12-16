package jp.urushihara.gatepassdroid

import android.os.Build
import java.io.File
import java.util.zip.ZipFile

/** 端末の CPU で動かない APK の時（勝手に入れない） */
class IncompatibleAbiException(message: String) : Exception(message)

/**
 * 端末の CPU（ABI）に合う APK を選ぶ。
 * リリースに APK が複数ある時は、ファイル名の「arm64-v8a」「armeabi-v7a」「x86_64」「x86」「universal」等から選ぶ。
 * 名前から決められない時は選ばずに、ファイル名の一覧を出して本人に選んでもらう。
 */
object Abi {
    const val UNIVERSAL = "universal"

    /** 端末が動かせる ABI（先頭がいちばん合う物） */
    val supported: List<String> get() = Build.SUPPORTED_ABIS.toList()

    /** ファイル名から ABI を読む。読めなければ null */
    fun ofName(fileName: String): String? {
        val n = fileName.lowercase()
        return when {
            Regex("arm64|aarch64|armv8").containsMatchIn(n) -> "arm64-v8a"
            Regex("armeabi[-_]?v7a|armv7|arm32|armhf").containsMatchIn(n) -> "armeabi-v7a"
            Regex("armeabi").containsMatchIn(n) -> "armeabi"
            Regex("x86[-_]64|x64|amd64").containsMatchIn(n) -> "x86_64"
            Regex("x86|i686|i386").containsMatchIn(n) -> "x86"
            Regex("universal|all[-_]?abi|fat").containsMatchIn(n) -> UNIVERSAL
            else -> null
        }
    }

    /** その APK がこの端末で動く見込みか（null＝名前からは分からない） */
    fun runsByName(fileName: String): Boolean? {
        val a = ofName(fileName) ?: return null
        return a == UNIVERSAL || a in supported
    }

    /** 一覧に出す説明 */
    fun describe(fileName: String): String {
        val a = ofName(fileName)
        return when {
            a == null -> "CPU の種類は名前から分かりません"
            a == UNIVERSAL -> "どの CPU でも動く版"
            a in supported -> "$a 向け・この端末で動く見込み"
            else -> "$a 向け・この端末では動かない見込み"
        }
    }

    /**
     * 自動で選べればその APK、選べなければ null（本人に選んでもらう）。
     * 動かない見込みの APK は自動では選ばない。
     */
    fun choose(apks: List<GitHub.Asset>): GitHub.Asset? {
        if (apks.isEmpty()) return null
        if (apks.size == 1) {
            val only = apks[0]
            return if (runsByName(only.name) == false) null else only
        }
        val sup = supported
        // 1. いちばん合う ABI 専用の物 → 2. どれでも動く版 → 3. ほかの動く ABI の物
        val order = listOfNotNull(sup.firstOrNull(), UNIVERSAL) + sup.drop(1)
        for (abi in order) {
            val m = apks.filter { ofName(it.name) == abi }
            if (m.size == 1) return m[0]
            if (m.size > 1) return null
        }
        return null
    }

    /** APK の中のネイティブライブラリの ABI（lib/<abi>/…）。無ければ空（どの CPU でも動く） */
    fun abisInApk(apk: File): Set<String> {
        val out = HashSet<String>()
        ZipFile(apk).use { z ->
            val e = z.entries()
            while (e.hasMoreElements()) {
                val n = e.nextElement().name
                if (n.startsWith("lib/")) {
                    val parts = n.split('/')
                    if (parts.size >= 3 && parts[1].isNotBlank()) out += parts[1]
                }
            }
        }
        return out
    }

    /** 入れる前の確かめ：中身がこの端末の CPU に無い時は止める */
    fun checkRuns(apk: File, name: String) {
        val abis = try { abisInApk(apk) } catch (_: Throwable) { return }
        if (abis.isEmpty()) return
        val sup = supported
        if (abis.none { it in sup }) {
            throw IncompatibleAbiException(
                "「$name」（${apk.name}）はこの端末の CPU では動かない APK です。入れずに止めました。\n" +
                    "APK の中の CPU の種類: ${abis.sorted().joinToString(", ")}\n" +
                    "この端末の CPU の種類: ${sup.joinToString(", ")}"
            )
        }
    }
}
