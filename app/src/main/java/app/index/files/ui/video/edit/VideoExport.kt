package app.index.files.ui.video.edit

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Composition
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import app.index.files.Bg
import app.index.files.DiagLog
import app.index.files.R
import java.io.File
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch

/**
 * Exportação em segundo plano: um trabalho por vez, num serviço em primeiro plano (notificação
 * com o progresso e "Cancelar"). Continua se o editor ou o app forem fechados. A notificação não
 * mostra nomes de arquivos.
 */
object VideoExport {

    class Job(val work: (Job) -> String) {
        @Volatile var progress = 0f
        /** Etapa mostrada (exportando, enviando...). */
        @Volatile var stage = R.string.ve_exporting
        @Volatile var cancelled = false
        @Volatile var finished = false
        @Volatile var result: String? = null
        @Volatile var error: Throwable? = null
        /** Resumo do que estava sendo feito, para o registro de erros (sem nomes de arquivos). */
        @Volatile var note: String = ""
        /** Chamado no fim (na thread principal) se alguém ainda estiver olhando. */
        var onDone: ((Job) -> Unit)? = null
        /** Cópias temporárias a apagar no fim (o editor fechou antes). */
        val tempsAfter: MutableSet<File> = java.util.Collections.synchronizedSet(HashSet())
        /** Transformer em andamento (para cancelar). */
        @Volatile internal var cancelHook: (() -> Unit)? = null

        fun cancel() {
            cancelled = true
            cancelHook?.invoke()
        }

        fun check() {
            if (cancelled) throw CancellationException()
        }
    }

    @Volatile var current: Job? = null
        private set

    val busy get() = current?.finished == false

    private const val CHANNEL = "video_export"
    private const val NOTIF_ID = 31
    private const val NOTIF_DONE_ID = 32
    private const val ACTION_CANCEL = "cancel"
    private val handler = Handler(Looper.getMainLooper())
    @Volatile private var appRef: Context? = null

    /** Começa [job] (falso se já houver uma exportação em andamento). */
    fun start(ctx: Context, job: Job): Boolean {
        if (busy) return false
        val app = ctx.applicationContext
        appRef = app
        current = job
        runCatching { app.getSystemService(NotificationManager::class.java).cancel(NOTIF_DONE_ID) }
        try {
            app.startForegroundService(Intent(app, VideoExportService::class.java))
        } catch (e: Exception) {
            Log.w("Index", "serviço de exportação não iniciou", e)
        }
        handler.post(tick)
        Thread({
            val wl = (app.getSystemService(Context.POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "index:video-export")
            wl.acquire(6 * 60 * 60 * 1000L)
            try {
                job.result = job.work(job)
            } catch (e: Throwable) {
                job.error = e
                if (e !is CancellationException) DiagLog.error("exportar vídeo" + job.note.takeIf { it.isNotEmpty() }?.let { "\n" + it }.orEmpty(), e)
            } finally {
                runCatching { wl.release() }
            }
            Bg.main.post { finish(app, job) }
        }, "video-export").start()
        return true
    }

    private val tick = object : Runnable {
        override fun run() {
            val a = appRef ?: return
            val j = current ?: return
            if (j.finished) return
            runCatching { a.getSystemService(NotificationManager::class.java).notify(NOTIF_ID, build(a, j)) }
            handler.postDelayed(this, 1000)
        }
    }

    private fun finish(app: Context, job: Job) {
        job.finished = true
        job.tempsAfter.forEach { it.delete() }
        handler.removeCallbacks(tick)
        app.stopService(Intent(app, VideoExportService::class.java))
        val text = when {
            job.error is CancellationException -> null
            job.error != null -> app.getString(R.string.ve_notif_failed)
            else -> app.getString(R.string.ve_notif_done)
        }
        val cb = job.onDone
        if (cb != null) {
            cb(job)
        } else if (text != null) {
            // Ninguém olhando (editor fechado): avisa pela notificação.
            val n = NotificationCompat.Builder(app, channel(app))
                .setSmallIcon(R.drawable.ic_stat_stream)
                .setContentTitle(text)
                .setAutoCancel(true)
                .setContentIntent(launch(app))
                .build()
            runCatching { app.getSystemService(NotificationManager::class.java).notify(NOTIF_DONE_ID, n) }
        }
    }

    internal fun channel(ctx: Context): String {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, ctx.getString(R.string.ve_channel), NotificationManager.IMPORTANCE_LOW))
        }
        return CHANNEL
    }

    private fun launch(ctx: Context): PendingIntent? =
        ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)?.let {
            PendingIntent.getActivity(ctx, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }

    internal fun build(ctx: Context, j: Job?): Notification {
        val cancel = PendingIntent.getService(
            ctx, 3, Intent(ctx, VideoExportService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val pct = ((j?.progress ?: 0f) * 100).toInt().coerceIn(0, 100)
        return NotificationCompat.Builder(ctx, channel(ctx))
            .setSmallIcon(R.drawable.ic_stat_stream)
            .setContentTitle(ctx.getString(j?.stage ?: R.string.ve_exporting, pct))
            .setSubText("$pct%")
            .setProgress(100, pct, false)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(launch(ctx))
            .addAction(0, ctx.getString(R.string.cancel), cancel)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    internal fun onCancelAction() {
        current?.takeIf { !it.finished }?.cancel()
    }

    internal const val CANCEL = ACTION_CANCEL

    internal val notifId get() = NOTIF_ID

    /**
     * Roda o Transformer numa thread com Looper e espera o fim (chamado de dentro do trabalho).
     * [progress] vai de 0 a 1.
     */
    @UnstableApi
    fun transform(make: (Transformer.Listener) -> Transformer, comp: Composition, out: File, job: Job, progress: (Float) -> Unit) {
        val ht = HandlerThread("transformer").apply { start() }
        val h = Handler(ht.looper)
        val latch = CountDownLatch(1)
        var err: Throwable? = null
        var t: Transformer? = null
        val holder = ProgressHolder()
        val poll = object : Runnable {
            override fun run() {
                val tr = t ?: return
                if (tr.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) progress(holder.progress / 100f)
                h.postDelayed(this, 300)
            }
        }
        h.post {
            try {
                t = make(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        latch.countDown()
                    }

                    override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                        err = exportException
                        latch.countDown()
                    }
                })
                t!!.start(comp, out.path)
                h.postDelayed(poll, 300)
            } catch (e: Throwable) {
                err = e
                latch.countDown()
            }
        }
        job.cancelHook = {
            h.post {
                runCatching { t?.cancel() }
                err = CancellationException()
                latch.countDown()
            }
        }
        try {
            latch.await()
        } finally {
            job.cancelHook = null
            h.removeCallbacksAndMessages(null)
            ht.quitSafely()
        }
        err?.let {
            out.delete()
            throw it
        }
        progress(1f)
    }
}

/** Serviço em primeiro plano só enquanto exporta. */
class VideoExportService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == VideoExport.CANCEL) {
            VideoExport.onCancelAction()
            return START_NOT_STICKY
        }
        ServiceCompat.startForeground(
            this, VideoExport.notifId, VideoExport.build(this, VideoExport.current),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
        )
        if (!VideoExport.busy) stopSelf()
        return START_NOT_STICKY
    }

    /** Android 15+: limite diário do dataSync. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        VideoExport.onCancelAction()
        stopSelf()
    }
}
