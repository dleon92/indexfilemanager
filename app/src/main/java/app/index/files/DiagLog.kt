package app.index.files

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Process
import android.util.Log
import androidx.core.content.FileProvider
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Registro de diagnóstico, sempre ligado: o logcat do próprio processo (só do Index; Android 7+
 * dispensa permissão para ler o próprio log) vai para arquivos com rodízio (5 × 512 KB), e cada
 * erro (tratado pelo [CrashGuard] ou fatal) é anotado também num arquivo só de erros. Fica na
 * pasta do app (Android/data/app.index.files/files/logs) até o usuário compartilhar.
 */
object DiagLog {
    private const val TAG = "Index"
    private const val ERRORS = "erros.log"
    private const val ERRORS_MAX = 512 * 1024L

    @Volatile private var dir: File? = null
    private var proc: java.lang.Process? = null

    fun dir(ctx: Context): File =
        (ctx.getExternalFilesDir("logs") ?: File(ctx.filesDir, "logs")).apply { mkdirs() }

    /** Liga a gravação (uma vez por processo). */
    fun start(ctx: Context) {
        if (proc != null) return
        val d = dir(ctx)
        dir = d
        val ver = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull().orEmpty()
        Thread({
            runCatching {
                proc = ProcessBuilder(
                    "logcat", "-v", "threadtime", "--pid=" + Process.myPid(),
                    "-f", File(d, "app.log").path, "-r", "512", "-n", "5",
                ).redirectErrorStream(true).start()
            }.onFailure { Log.w(TAG, "registro de diagnóstico não iniciou", it) }
            Log.i(TAG, "=== sessão: Index $ver · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · ${Build.MANUFACTURER} ${Build.MODEL} ===")
        }, "diag-log").start()
    }

    /** Anota um erro no arquivo de erros (síncrono: serve também para erro fatal). */
    fun error(where: String, e: Throwable) {
        val d = dir ?: return
        runCatching {
            val f = File(d, ERRORS)
            if (f.length() > ERRORS_MAX) {
                // Mantém a metade mais nova.
                val keep = f.readBytes().let { it.copyOfRange(it.size / 2, it.size) }
                f.writeBytes(keep)
            }
            val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
            f.appendText("---- $stamp · $where ----\n" + CrashGuard.details(e) + "\n\n")
        }
    }

    /**
     * Junta os registros num .zip e abre o compartilhar do Android. O usuário escolhe para onde
     * vai (os registros podem conter nomes de arquivos e pastas).
     */
    fun share(ctx: Context) {
        val d = dir(ctx)
        val out = File(File(ctx.cacheDir, "diag").apply { mkdirs() }, "index-registro.zip")
        ZipOutputStream(out.outputStream().buffered()).use { z ->
            d.listFiles()?.filter { it.isFile }?.sortedBy { it.name }?.forEach { f ->
                z.putNextEntry(ZipEntry(f.name))
                f.inputStream().use { it.copyTo(z) }
                z.closeEntry()
            }
        }
        val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", out)
        val send = Intent(Intent.ACTION_SEND)
            .setType("application/zip")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_SUBJECT, "Index: registro de diagnóstico")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        ctx.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** Tamanho total dos registros (para mostrar nas Configurações). */
    fun size(ctx: Context): Long = dir(ctx).listFiles()?.sumOf { it.length() } ?: 0L
}
