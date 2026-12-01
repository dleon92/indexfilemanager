package app.index.files.data.dl

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.SystemClock
import android.text.format.Formatter
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import app.index.files.R
import app.index.files.ui.MainActivity

/**
 * Mantém o app em primeiro plano (dataSync) enquanto há downloads, para continuar com a tela
 * apagada. A notificação mostra só a quantidade e os bytes (nunca nomes, o celular é compartilhado).
 */
class DownloadService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_PAUSE_ALL) {
            Downloads.pauseAll(this)
            return START_NOT_STICKY
        }
        ServiceCompat.startForeground(this, NOTIF_ID, build(this), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        synchronized(Companion) {
            foregrounded = true
            if (Downloads.activeCount == 0) {
                foregrounded = false
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    /** Android 15+: acabou o tempo diário do dataSync. Pausa tudo (continua ao tocar em continuar). */
    override fun onTimeout(startId: Int, fgsType: Int) {
        Downloads.pauseAll(this)
        synchronized(Companion) { foregrounded = false }
        stopSelf()
    }

    companion object {
        private const val CHANNEL = "downloads"
        private const val CHANNEL_DONE = "downloads_done"
        private const val NOTIF_ID = 7
        private const val ACTION_PAUSE_ALL = "pause_all"
        const val EXTRA_OPEN = "dl_open"
        const val EXTRA_SHOW = "dl_show"

        @Volatile private var foregrounded = false
        @Volatile private var lastNotify = 0L

        /** Liga ou desliga o serviço conforme haja downloads em andamento. */
        fun update(ctx: Context) {
            val app = ctx.applicationContext
            val active = Downloads.activeCount > 0
            synchronized(this) {
                if (active && !foregrounded) {
                    foregrounded = true
                    try {
                        app.startForegroundService(Intent(app, DownloadService::class.java))
                    } catch (e: Exception) {
                        // Sem permissão de iniciar em segundo plano: baixa enquanto o app estiver aberto.
                        foregrounded = false
                        Log.w("Downloads", "serviço não iniciado", e)
                    }
                } else if (!active && foregrounded) {
                    foregrounded = false
                    app.stopService(Intent(app, DownloadService::class.java))
                }
            }
            if (active) refresh(app)
        }

        fun refresh(ctx: Context) {
            if (!foregrounded || Downloads.activeCount == 0) return
            val now = SystemClock.elapsedRealtime()
            if (now - lastNotify < 900) return
            lastNotify = now
            runCatching { ctx.getSystemService(NotificationManager::class.java).notify(NOTIF_ID, build(ctx)) }
        }

        private fun channel(ctx: Context, id: String): String {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(id) == null) {
                val (name, imp) = if (id == CHANNEL) {
                    ctx.getString(R.string.dl_channel) to NotificationManager.IMPORTANCE_LOW
                } else {
                    ctx.getString(R.string.dl_channel_done) to NotificationManager.IMPORTANCE_DEFAULT
                }
                nm.createNotificationChannel(NotificationChannel(id, name, imp))
            }
            return id
        }

        private fun launch(ctx: Context, extra: String, id: Long, req: Int): PendingIntent =
            PendingIntent.getActivity(
                ctx, req,
                Intent(ctx, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    .putExtra(extra, id),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )

        private fun build(ctx: Context): Notification {
            val pause = PendingIntent.getService(
                ctx, 3,
                Intent(ctx, DownloadService::class.java).setAction(ACTION_PAUSE_ALL),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val n = Downloads.activeCount
            val (done, size, speed) = Downloads.totals()
            val pct = if (size > 0) (done * 100 / size).toInt().coerceIn(0, 100) else 0
            val text = if (size > 0) {
                ctx.getString(
                    R.string.dl_notif_text,
                    Formatter.formatShortFileSize(ctx, done), Formatter.formatShortFileSize(ctx, size), Formatter.formatShortFileSize(ctx, speed),
                )
            } else {
                ctx.getString(R.string.dl_notif_starting)
            }
            return NotificationCompat.Builder(ctx, channel(ctx, CHANNEL))
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle(ctx.resources.getQuantityString(R.plurals.dl_notif_title, n, n))
                .setContentText(text)
                .setSubText(if (size > 0) "$pct%" else null)
                .setProgress(100, pct, size <= 0)
                .setOngoing(true)
                .setSilent(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(launch(ctx, EXTRA_SHOW, 0, 10))
                .addAction(0, ctx.getString(R.string.dl_pause_all), pause)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
                .build()
        }

        private fun notifId(id: Long) = 1000 + (id % 100000).toInt()

        /** Aviso de concluído (sem o nome do arquivo); tocar abre o arquivo. */
        fun done(ctx: Context, d: Dl) {
            val app = ctx.applicationContext
            val n = NotificationCompat.Builder(app, channel(app, CHANNEL_DONE))
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle(app.getString(R.string.dl_done_title))
                .setContentText(app.getString(R.string.dl_done_text))
                .setAutoCancel(true)
                .setContentIntent(launch(app, EXTRA_OPEN, d.id, notifId(d.id)))
                .build()
            runCatching { app.getSystemService(NotificationManager::class.java).notify(notifId(d.id), n) }
        }

        fun failed(ctx: Context, id: Long) {
            val app = ctx.applicationContext
            val n = NotificationCompat.Builder(app, channel(app, CHANNEL_DONE))
                .setSmallIcon(android.R.drawable.stat_notify_error)
                .setContentTitle(app.getString(R.string.dl_failed_title))
                .setContentText(app.getString(R.string.dl_failed_text))
                .setAutoCancel(true)
                .setContentIntent(launch(app, EXTRA_SHOW, id, notifId(id)))
                .build()
            runCatching { app.getSystemService(NotificationManager::class.java).notify(notifId(id), n) }
        }

        fun clearResult(ctx: Context, id: Long) {
            runCatching { ctx.getSystemService(NotificationManager::class.java).cancel(notifId(id)) }
        }
    }
}
