package app.index.files.ui

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.text.format.Formatter
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.pm.PackageInfoCompat
import androidx.fragment.app.FragmentActivity
import app.index.files.Bg
import app.index.files.R
import app.index.files.data.FileItem
import app.index.files.data.FileSource
import app.index.files.data.drive.AuthRequired
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Instala um APK aberto no Index: copia para o cache (o Drive baixa), mostra nome, ícone, versão e
 * se é instalação nova ou atualização, e instala por uma sessão do PackageInstaller (o Android
 * mostra a confirmação final). Exige "Instalar apps desconhecidos" liberado para o Index.
 */
object ApkInstaller {
    const val MIME = "application/vnd.android.package-archive"

    fun isApk(item: FileItem) = !item.isDir && (item.name.endsWith(".apk", ignoreCase = true) || item.mime == MIME)

    private class Apk(val file: File, val info: PackageInfo, val label: CharSequence, val icon: Drawable?, val installed: PackageInfo?)

    fun start(act: FragmentActivity, src: FileSource, item: FileItem) {
        val app = act.applicationContext
        val cancelled = AtomicBoolean(false)
        val wait = progressDialog(act) { cancelled.set(true) }
        wait.show()
        Bg.quiet({
            val dir = File(app.cacheDir, "apk_install").apply { mkdirs() }
            dir.listFiles()?.forEach { it.delete() }
            val f = File(dir, "app.apk")
            src.openRead(item).use { input ->
                f.outputStream().use { out ->
                    val buf = ByteArray(256 * 1024)
                    while (true) {
                        if (cancelled.get()) throw InterruptedException()
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                    }
                }
            }
            read(app, f)
        }) { res ->
            runCatching { wait.dismiss() }
            if (cancelled.get() || act.isFinishing || act.isDestroyed) {
                res.getOrNull()?.file?.delete()
                return@quiet
            }
            res.onSuccess { apk ->
                if (apk == null) Toast.makeText(app, R.string.apk_invalid, Toast.LENGTH_LONG).show()
                else confirm(act, item, apk)
            }.onFailure { e ->
                Log.w("Index", "preparar APK", e)
                if (e is AuthRequired) (act as? MainActivity)?.askConnect()
                else Toast.makeText(app, R.string.apk_read_failed, Toast.LENGTH_LONG).show()
            }
        }
    }

    /** Lê o pacote; null = não é um APK que o Android entende (ou é um pacote dividido incompleto). */
    private fun read(ctx: Context, f: File): Apk? {
        val pm = ctx.packageManager
        @Suppress("DEPRECATION")
        val info = pm.getPackageArchiveInfo(f.path, 0) ?: run { f.delete(); return null }
        val ai = info.applicationInfo
        var label: CharSequence = info.packageName
        var icon: Drawable? = null
        if (ai != null) {
            ai.sourceDir = f.path
            ai.publicSourceDir = f.path
            label = runCatching { pm.getApplicationLabel(ai) }.getOrDefault(info.packageName)
            icon = runCatching { pm.getApplicationIcon(ai) }.getOrNull()
        }
        val installed = try {
            pm.getPackageInfo(info.packageName, 0)
        } catch (e: PackageManager.NameNotFoundException) {
            null
        }
        return Apk(f, info, label, icon, installed)
    }

    private fun confirm(act: FragmentActivity, item: FileItem, apk: Apk) {
        val ctx = act
        val d = ctx.resources.displayMetrics.density
        val pad = (20 * d).toInt()
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(pad, pad, pad, 0)
        }
        val icon = ImageView(ctx).apply {
            setImageDrawable(apk.icon ?: ctx.getDrawable(R.drawable.ic_file))
        }
        box.addView(icon, LinearLayout.LayoutParams((56 * d).toInt(), (56 * d).toInt()).apply { marginEnd = (16 * d).toInt() })
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        box.addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        col.addView(TextView(ctx).apply {
            text = apk.label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setTextColor(attr(ctx, R.attr.idxText))
        })
        val version = apk.info.versionName ?: PackageInfoCompat.getLongVersionCode(apk.info).toString()
        val status = statusText(ctx, apk)
        col.addView(TextView(ctx).apply {
            text = buildString {
                append(apk.info.packageName).append('\n')
                append(ctx.getString(R.string.apk_version, version)).append(" · ")
                append(Formatter.formatShortFileSize(ctx, apk.file.length())).append("\n\n")
                append(status)
            }
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(attr(ctx, R.attr.idxTextSecondary))
            setPadding(0, (4 * d).toInt(), 0, 0)
        })
        val action = if (apk.installed == null) R.string.apk_install else R.string.apk_update
        var keep = false
        val dlg = AlertDialog.Builder(ctx)
            .setTitle(R.string.apk_title)
            .setView(box)
            .setPositiveButton(action, null)
            .setNegativeButton(R.string.cancel, null)
            .setOnDismissListener { if (!keep) apk.file.delete() }
            .create()
        dlg.setOnShowListener {
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                // Sem "Instalar apps desconhecidos": abre a tela do Android para liberar; a janela fica
                // aberta para tocar Instalar de novo na volta.
                if (!act.packageManager.canRequestPackageInstalls()) {
                    askUnknownSources(act)
                    return@setOnClickListener
                }
                keep = true
                dlg.dismiss()
                install(act, apk)
            }
        }
        dlg.show()
    }

    private fun statusText(ctx: Context, apk: Apk): String {
        val old = apk.installed ?: return ctx.getString(R.string.apk_new)
        val now = PackageInfoCompat.getLongVersionCode(apk.info)
        val cur = PackageInfoCompat.getLongVersionCode(old)
        val curName = old.versionName ?: cur.toString()
        return when {
            now > cur -> ctx.getString(R.string.apk_upgrade, curName)
            now == cur -> ctx.getString(R.string.apk_same)
            else -> ctx.getString(R.string.apk_older, curName)
        }
    }

    private fun askUnknownSources(act: FragmentActivity) {
        AlertDialog.Builder(act)
            .setTitle(R.string.apk_unknown_title)
            .setMessage(R.string.apk_unknown_msg)
            .setPositiveButton(R.string.apk_unknown_open) { _, _ ->
                try {
                    act.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + act.packageName)))
                } catch (e: Exception) {
                    act.startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS))
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun install(act: FragmentActivity, apk: Apk) {
        val app = act.applicationContext
        Toast.makeText(app, R.string.apk_installing, Toast.LENGTH_SHORT).show()
        Bg.quiet({
            val pi = app.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            params.setAppPackageName(apk.info.packageName)
            params.setSize(apk.file.length())
            if (Build.VERSION.SDK_INT >= 33) params.setPackageSource(PackageInstaller.PACKAGE_SOURCE_LOCAL_FILE)
            val id = pi.createSession(params)
            try {
                pi.openSession(id).use { s ->
                    s.openWrite("base.apk", 0, apk.file.length()).use { out ->
                        apk.file.inputStream().use { it.copyTo(out, 256 * 1024) }
                        s.fsync(out)
                    }
                    val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                        (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                    val intent = Intent(app, Result::class.java).setPackage(app.packageName)
                    s.commit(PendingIntent.getBroadcast(app, id, intent, flags).intentSender)
                }
            } catch (e: Exception) {
                runCatching { pi.abandonSession(id) }
                throw e
            } finally {
                apk.file.delete()
            }
        }) { res ->
            res.onFailure {
                Log.w("Index", "instalar APK", it)
                Toast.makeText(app, R.string.apk_failed, Toast.LENGTH_LONG).show()
            }
        }
    }

    /** Resposta do instalador: pede a confirmação do usuário, ou avisa o resultado. */
    class Result : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
                PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                    @Suppress("DEPRECATION")
                    val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                    confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    try {
                        ctx.startActivity(confirm)
                    } catch (e: Exception) {
                        Log.w("Index", "confirmação da instalação", e)
                        Toast.makeText(ctx, R.string.apk_failed, Toast.LENGTH_LONG).show()
                    }
                }
                PackageInstaller.STATUS_SUCCESS -> Toast.makeText(ctx, R.string.apk_done, Toast.LENGTH_LONG).show()
                PackageInstaller.STATUS_FAILURE_ABORTED -> Toast.makeText(ctx, R.string.apk_aborted, Toast.LENGTH_SHORT).show()
                else -> {
                    Log.w("Index", "instalação falhou: $status ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
                    val msg = when (status) {
                        PackageInstaller.STATUS_FAILURE_CONFLICT -> R.string.apk_conflict
                        PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> R.string.apk_incompatible
                        PackageInstaller.STATUS_FAILURE_STORAGE -> R.string.apk_storage
                        PackageInstaller.STATUS_FAILURE_BLOCKED -> R.string.apk_blocked
                        PackageInstaller.STATUS_FAILURE_INVALID -> R.string.apk_invalid
                        else -> R.string.apk_failed
                    }
                    Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun progressDialog(act: FragmentActivity, onCancel: () -> Unit): AlertDialog {
        val d = act.resources.displayMetrics.density
        val row = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val p = (24 * d).toInt()
            setPadding(p, p, p, p / 2)
        }
        row.addView(ProgressBar(act).apply { isIndeterminate = true }, LinearLayout.LayoutParams((36 * d).toInt(), (36 * d).toInt()))
        row.addView(TextView(act).apply {
            setText(R.string.apk_preparing)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(attr(act, R.attr.idxText))
            setPadding((16 * d).toInt(), 0, 0, 0)
        })
        return AlertDialog.Builder(act)
            .setView(row)
            .setNegativeButton(R.string.cancel) { _, _ -> onCancel() }
            .setOnCancelListener { onCancel() }
            .create()
    }

    private fun attr(ctx: Context, a: Int): Int {
        val tv = TypedValue()
        ctx.theme.resolveAttribute(a, tv, true)
        return tv.data
    }
}
