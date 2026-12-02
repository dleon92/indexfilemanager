package app.index.files

import android.app.Activity
import android.app.Application
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteFullException
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.OperationCanceledException
import android.os.SystemClock
import android.util.Log
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InterruptedIOException
import java.lang.ref.WeakReference
import java.net.ConnectException
import java.net.SocketException
import java.net.UnknownHostException
import java.util.concurrent.CancellationException
import javax.net.ssl.SSLException

/**
 * O Index não fecha por erro: exceções sem tratamento na main thread (o laço de mensagens é
 * protegido) e em qualquer outra thread viram um aviso que explica o que houve, e o app segue.
 * Erro no meio da abertura de uma tela (ou vários seguidos) leva à tela de erro, que reabre o app.
 */
object CrashGuard {
    private const val TAG = "Index"
    private const val PREFS = "crash"

    private val main = Handler(Looper.getMainLooper())
    private var top: WeakReference<Activity>? = null
    private var dialogOpen = false
    private var lastText = ""
    private var lastAt = 0L
    private val recent = ArrayDeque<Long>()
    private lateinit var app: Application

    fun install(a: Application) {
        app = a
        a.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) {
                top = WeakReference(activity)
                pendingFromLastRun(activity)
            }
            override fun onActivityPaused(activity: Activity) {
                if (top?.get() === activity) top = null
            }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            if (t === Looper.getMainLooper().thread) {
                // Escapou do laço protegido (raro): guarda para explicar na próxima abertura.
                runCatching { save(e) }
                DiagLog.error("FATAL (main thread)", e)
                previous?.uncaughtException(t, e)
            } else {
                // Outras threads: a thread acaba, o app continua.
                report(e, "thread ${t.name}")
            }
        }
        // Laço de mensagens da main protegido: a exceção vira aviso e o laço continua.
        main.post {
            while (true) {
                try {
                    Looper.loop()
                } catch (e: Throwable) {
                    onMainCrash(e)
                }
            }
        }
    }

    /** Erro de qualquer lugar (qualquer thread): explica ao usuário e registra. */
    fun report(e: Throwable, where: String? = null) {
        if (ignorable(e)) {
            Log.i(TAG, "cancelado: ${e.javaClass.simpleName}")
            return
        }
        Log.e(TAG, "erro sem tratamento" + (where?.let { " ($it)" } ?: ""), e)
        DiagLog.error("sem tratamento" + (where?.let { " ($it)" } ?: ""), e)
        if (Looper.myLooper() === Looper.getMainLooper()) show(e) else main.post { show(e) }
    }

    private fun onMainCrash(e: Throwable) {
        Log.e(TAG, "erro na main thread", e)
        DiagLog.error("main thread", e)
        val now = SystemClock.elapsedRealtime()
        recent.addLast(now)
        while (recent.isNotEmpty() && now - recent.first() > 3000) recent.removeFirst()
        // Tela que não abriu ou erros em sequência (ex.: a cada quadro): tela de erro.
        if (inLifecycle(e) || recent.size >= 4) {
            recent.clear()
            fatal(e)
        } else if (!ignorable(e)) {
            show(e)
        }
    }

    /** Tela quebrada: fecha as telas do app e abre a de erro (que reabre o Index). */
    private fun fatal(e: Throwable) {
        runCatching {
            val i = Intent(app, ErrorActivity::class.java)
                .putExtra(ErrorActivity.EXTRA_TEXT, explain(app, e))
                .putExtra(ErrorActivity.EXTRA_DETAILS, details(e))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            app.startActivity(i)
        }.onFailure { show(e) }
    }

    private fun show(e: Throwable) {
        val text = explain(app, e)
        val now = SystemClock.elapsedRealtime()
        if (text == lastText && now - lastAt < 5000) return // o mesmo erro repetido
        lastText = text
        lastAt = now
        val act = top?.get()
        if (act == null || act.isFinishing || act.isDestroyed || dialogOpen) {
            Toast.makeText(app, text, Toast.LENGTH_LONG).show()
            return
        }
        runCatching {
            dialogOpen = true
            AlertDialog.Builder(act)
                .setTitle(R.string.crash_title)
                .setMessage(act.getString(R.string.crash_message, text))
                .setPositiveButton(android.R.string.ok, null)
                .setNeutralButton(R.string.crash_details) { _, _ -> showDetails(act, e) }
                .setOnDismissListener { dialogOpen = false }
                .show()
        }.onFailure {
            dialogOpen = false
            Toast.makeText(app, text, Toast.LENGTH_LONG).show()
        }
    }

    private fun showDetails(act: Activity, e: Throwable) {
        val d = details(e)
        runCatching {
            AlertDialog.Builder(act)
                .setTitle(R.string.crash_details)
                .setMessage(d)
                .setPositiveButton(android.R.string.ok, null)
                .setNeutralButton(R.string.crash_copy) { _, _ -> copy(act, d) }
                .show()
        }
    }

    fun copy(ctx: Context, text: String) {
        runCatching {
            ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Index", text))
            Toast.makeText(ctx, R.string.crash_copied, Toast.LENGTH_SHORT).show()
        }
    }

    /**
     * Cancelamentos não são erro; nem a resposta que chega depois que a tela foi fechada
     * (o usuário já saiu dali, não há o que mostrar).
     */
    private fun ignorable(e: Throwable): Boolean {
        if (e is OperationCanceledException || e is CancellationException || e is InterruptedException) return true
        if (e is InterruptedIOException && e !is java.net.SocketTimeoutException) return true
        val m = e.message.orEmpty()
        return e is IllegalStateException && (
            m.contains("not attached to") || m.contains("does not have a view") ||
                m.contains("after onSaveInstanceState") || m.contains("not associated with a fragment manager")
            )
    }

    private fun inLifecycle(e: Throwable): Boolean {
        val marks = listOf("performLaunchActivity", "handleLaunchActivity", "callActivityOnCreate", "performResumeActivity", "handleRelaunchActivity", "performStart")
        var t: Throwable? = e
        while (t != null) {
            if (t.stackTrace.any { f -> f.className.startsWith("android.app.") && marks.any { f.methodName.contains(it) } }) return true
            t = t.cause
        }
        return false
    }

    /** Explicação em português do que deu errado (sem nomes de arquivos). */
    fun explain(ctx: Context, e: Throwable): String {
        fun any(test: (Throwable) -> Boolean): Boolean {
            var t: Throwable? = e
            while (t != null) {
                if (test(t)) return true
                t = t.cause
            }
            return false
        }
        val id = when {
            any { it is OutOfMemoryError } -> R.string.crash_memory
            any { it.javaClass.simpleName == "AuthRequired" } -> R.string.crash_auth
            any { it is SecurityException } -> R.string.crash_permission
            any { it is UnknownHostException || it is ConnectException || it is java.net.SocketTimeoutException || it is SSLException || it is SocketException } -> R.string.crash_network
            any { it is SQLiteFullException } -> R.string.crash_no_space
            any { it is SQLiteException } -> R.string.crash_database
            any { it is FileNotFoundException } -> R.string.crash_not_found
            any { it is IOException && (it.message ?: "").contains("ENOSPC") } -> R.string.crash_no_space
            any { it is IOException } -> R.string.crash_io
            any { it is ActivityNotFoundException } -> R.string.crash_no_app
            any { it is NumberFormatException } -> R.string.crash_format
            else -> R.string.crash_unexpected
        }
        return ctx.getString(id)
    }

    fun details(e: Throwable): String = buildString {
        val ver = runCatching { app.packageManager.getPackageInfo(app.packageName, 0).versionName }.getOrNull().orEmpty()
        append("Index ").append(ver).append(" · Android ").append(android.os.Build.VERSION.RELEASE).append('\n')
        var t: Throwable? = e
        var depth = 0
        while (t != null && depth < 4) {
            if (depth > 0) append("\nCausa: ")
            append(t.javaClass.name).append(": ").append(t.message.orEmpty().take(300)).append('\n')
            t.stackTrace.take(14).forEach { append("  at ").append(it).append('\n') }
            t = t.cause
            depth++
        }
    }

    // ---- Erro que fechou o app (fora da proteção): explicado na próxima abertura ----

    private fun save(e: Throwable) {
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("text", explain(app, e))
            .putString("details", details(e))
            .commit()
    }

    private fun pendingFromLastRun(act: Activity) {
        val sp = act.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val text = sp.getString("text", null) ?: return
        val d = sp.getString("details", "").orEmpty()
        sp.edit().clear().apply()
        main.post {
            if (act.isFinishing || act.isDestroyed) return@post
            runCatching {
                AlertDialog.Builder(act)
                    .setTitle(R.string.crash_last_title)
                    .setMessage(act.getString(R.string.crash_message, text))
                    .setPositiveButton(android.R.string.ok, null)
                    .setNeutralButton(R.string.crash_copy) { _, _ -> copy(act, d) }
                    .show()
            }
        }
    }
}
