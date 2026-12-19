package jp.urushihara.gatepassdroid

import android.app.Application
import android.content.Context
import android.os.Handler
import android.os.Looper
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        GitHub.cacheDir = cacheDir
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            // アプリが落ちた時も、次に開いた時にエラーの全文を出す
            try {
                saveCrash(this, fullText(e, "アプリが止まりました（スレッド: ${t.name}）"))
            } catch (_: Throwable) {
            }
            previous?.uncaughtException(t, e)
        }
    }

    companion object {
        private const val PREFS = "gatepass_crash"
        private const val KEY_CRASH = "last_crash"

        fun fullText(e: Throwable, title: String): String {
            val sw = StringWriter()
            e.printStackTrace(PrintWriter(sw))
            return buildString {
                append(title).append('\n')
                append(deviceLine()).append('\n')
                append(sw.toString().trimEnd())
            }
        }

        fun deviceLine(): String {
            val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.JAPAN).format(Date())
            return "ゲートパス v${BuildConfig.VERSION_NAME} / Android ${android.os.Build.VERSION.RELEASE}" +
                " (API ${android.os.Build.VERSION.SDK_INT}) / ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} / $time"
        }

        /**
         * Android 15 以降は画面が端まで広がる（ステータスバーの下に潜る）ので、その分だけ内側に寄せる。
         * Android 14 以下は今まで通り（何もしない）。
         */
        fun fitSystemBars(v: android.view.View) {
            if (android.os.Build.VERSION.SDK_INT < 35) return
            v.setOnApplyWindowInsetsListener { view, insets ->
                val i = insets.getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.ime())
                view.setPadding(i.left, i.top, i.right, i.bottom)
                insets
            }
        }

        fun saveCrash(c: Context, text: String) {
            c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_CRASH, text).commit()
        }

        fun takeCrash(c: Context): String? {
            val p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val s = p.getString(KEY_CRASH, null)
            if (s != null) p.edit().remove(KEY_CRASH).apply()
            return s
        }
    }
}

/** メイン画面の「ログ」。全文をそのまま持ち、画面に出す（アプリを閉じると消える） */
object LogBook {
    private val main = Handler(Looper.getMainLooper())
    private val sb = StringBuilder()
    var listener: ((String) -> Unit)? = null

    fun add(line: String) {
        val time = SimpleDateFormat("HH:mm:ss", Locale.JAPAN).format(Date())
        synchronized(sb) {
            sb.append(time).append("  ").append(line.trimEnd()).append('\n')
        }
        notifyChanged()
    }

    /** エラーは全文（スタックトレースまで）を出す */
    fun error(title: String, e: Throwable) {
        add("エラー: " + App.fullText(e, title))
    }

    fun text(): String = synchronized(sb) { sb.toString() }

    fun clear() {
        synchronized(sb) { sb.setLength(0) }
        notifyChanged()
    }

    private fun notifyChanged() {
        val t = text()
        main.post { listener?.invoke(t) }
    }
}
