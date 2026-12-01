package app.index.files.data.drive

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.text.format.Formatter
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import app.index.files.R

/**
 * Mantém o app em primeiro plano (dataSync) enquanto os arquivos "offline" do Drive baixam,
 * para continuar com a tela apagada. A notificação mostra só a contagem, nunca nomes.
 */
class OfflineService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            DriveOffline.cancel()
            return START_NOT_STICKY
        }
        ServiceCompat.startForeground(this, NOTIF_ID, build(this), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        synchronized(Companion) {
            foregrounded = true
            if (!active) {
                foregrounded = false
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    /** Android 15+: limite diário do dataSync. Para; o resto baixa na próxima vez. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        DriveOffline.cancel()
        synchronized(Companion) { foregrounded = false }
        stopSelf()
    }

    companion object {
        private const val TAG = "Drive"
        private const val CHANNEL = "offline"
        private const val NOTIF_ID = 5
        private const val NOTIF_RESULT_ID = 6
        private const val ACTION_CANCEL = "cancel"

        @Volatile private var active = false
        @Volatile private var foregrounded = false
        @Volatile private var done = 0
        @Volatile private var total = 0
        @Volatile private var lastNotify = 0L
        private val handler = Handler(Looper.getMainLooper())
        @Volatile private var appRef: Context? = null

        /** Enquanto baixa: a notificação acompanha os bytes do arquivo em andamento. */
        private val tick = object : Runnable {
            override fun run() {
                val a = appRef ?: return
                if (!active) return
                runCatching { a.getSystemService(NotificationManager::class.java).notify(NOTIF_ID, build(a)) }
                handler.postDelayed(this, 1000)
            }
        }

        fun start(ctx: Context) {
            done = 0
            total = 0
            synchronized(this) { active = true }
            val app = ctx.applicationContext
            appRef = app
            handler.removeCallbacks(tick)
            handler.postDelayed(tick, 1000)
            app.getSystemService(NotificationManager::class.java).cancel(NOTIF_RESULT_ID)
            try {
                app.startForegroundService(Intent(app, OfflineService::class.java))
            } catch (e: Exception) {
                Log.w(TAG, "não foi possível iniciar o serviço offline", e)
            }
        }

        fun progress(ctx: Context, done: Int, total: Int) {
            this.done = done
            this.total = total
            val now = SystemClock.elapsedRealtime()
            if (!active || now - lastNotify < 1000) return
            lastNotify = now
            val app = ctx.applicationContext
            runCatching { app.getSystemService(NotificationManager::class.java).notify(NOTIF_ID, build(app)) }
        }

        fun finish(ctx: Context, result: Int) {
            val app = ctx.applicationContext
            handler.removeCallbacks(tick)
            synchronized(this) {
                active = false
                if (foregrounded) {
                    foregrounded = false
                    app.stopService(Intent(app, OfflineService::class.java))
                }
            }
            // Aviso só do que pede atenção (sem espaço, falha, esperando Wi-Fi) ou de downloads feitos.
            val text = when (result) {
                DriveOffline.RESULT_OK -> if (total > 0) app.resources.getQuantityString(R.plurals.offline_done, total, total) else null
                DriveOffline.RESULT_NO_SPACE -> app.getString(R.string.offline_no_space)
                DriveOffline.RESULT_FAILED -> app.getString(R.string.offline_failed)
                DriveOffline.RESULT_WAIT_WIFI -> app.getString(R.string.offline_wait_wifi)
                else -> null
            } ?: return
            val n = NotificationCompat.Builder(app, channel(app))
                .setSmallIcon(R.drawable.ic_stat_stream)
                .setContentTitle(text)
                .setAutoCancel(true)
                .setContentIntent(launch(app))
                .build()
            runCatching { app.getSystemService(NotificationManager::class.java).notify(NOTIF_RESULT_ID, n) }
        }

        private fun channel(ctx: Context): String {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL) == null) {
                nm.createNotificationChannel(NotificationChannel(CHANNEL, ctx.getString(R.string.offline_channel), NotificationManager.IMPORTANCE_LOW))
            }
            return CHANNEL
        }

        private fun launch(ctx: Context): PendingIntent? =
            ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)?.let {
                PendingIntent.getActivity(ctx, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            }

        private fun build(ctx: Context): Notification {
            val cancel = PendingIntent.getService(
                ctx, 2,
                Intent(ctx, OfflineService::class.java).setAction(ACTION_CANCEL),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val t = total
            val d = done
            val all = DriveOffline.status.bytesTotal
            val now = DriveOffline.bytesNow()
            val pct = if (all > 0) (now * 100 / all).toInt().coerceIn(0, 100) else if (t > 0) d * 100 / t else 0
            val text = if (t > 0) {
                ctx.getString(R.string.offline_notif_bytes, d, t, Formatter.formatShortFileSize(ctx, now), Formatter.formatShortFileSize(ctx, all))
            } else {
                ctx.getString(R.string.offline_notif_checking)
            }
            return NotificationCompat.Builder(ctx, channel(ctx))
                .setSmallIcon(R.drawable.ic_stat_stream)
                .setContentTitle(ctx.getString(R.string.offline_notif_title))
                .setContentText(text)
                .setSubText(if (t > 0) "$pct%" else null)
                .setProgress(if (t > 0) 100 else 1, pct, t == 0)
                .setOngoing(true)
                .setSilent(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(launch(ctx))
                .addAction(0, ctx.getString(R.string.cancel), cancel)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
                .build()
        }
    }
}
