package app.index.files.ui.video

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import app.index.files.R

/**
 * Mantém o player de vídeo vivo com o app minimizado ou a tela desligada: serviço em primeiro
 * plano (reprodução de mídia), com uma notificação discreta, sem o nome do vídeo, com
 * Pausar/Continuar e Fechar. Quem toca continua sendo o player da tela ([VideoFragment]).
 */
class VideoBgService : Service() {

    /** O player aberto: o serviço só conversa com ele por aqui. */
    interface Control {
        val playing: Boolean
        fun toggle()
        fun closeFromNotification()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val c = control
        when (intent?.action) {
            ACTION_TOGGLE -> c?.toggle()
            ACTION_CLOSE -> {
                c?.closeFromNotification()
                stopSelf()
                return START_NOT_STICKY
            }
        }
        if (c == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            ServiceCompat.startForeground(this, NOTIF_ID, notification(c.playing), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } catch (e: Exception) {
            Log.w(TAG, "não foi possível manter o vídeo em primeiro plano", e)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    private fun notification(playing: Boolean): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.video_bg_channel), NotificationManager.IMPORTANCE_LOW))
        }
        fun action(a: String, req: Int) = PendingIntent.getService(
            this, req, Intent(this, VideoBgService::class.java).setAction(a),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        // Tocar na notificação volta para o player (a janela do Index Cinema).
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, host ?: VideoWindow::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_stream)
            .setContentTitle(getString(R.string.video_bg_title))
            .setContentText(getString(if (playing) R.string.video_bg_playing else R.string.video_bg_paused))
            .setContentIntent(open)
            .setOngoing(true)
            .setSilent(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .addAction(
                if (playing) R.drawable.ic_pause else R.drawable.ic_play,
                getString(if (playing) R.string.video_bg_pause else R.string.video_bg_resume),
                action(ACTION_TOGGLE, 1),
            )
            .addAction(R.drawable.ic_close, getString(R.string.video_bg_close), action(ACTION_CLOSE, 2))
            .build()
    }

    private fun refreshNotification() {
        val c = control ?: return
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, notification(c.playing))
    }

    companion object {
        private const val TAG = "video"
        private const val CHANNEL = "video_bg"
        private const val NOTIF_ID = 41
        private const val ACTION_TOGGLE = "toggle"
        private const val ACTION_CLOSE = "close"

        @Volatile private var control: Control? = null
        /** A janela que mostra o player (Index Cinema ou o gerenciador). */
        @Volatile private var host: Class<*>? = null
        private var instance: VideoBgService? = null

        /** Com o app ainda visível (o Android só deixa iniciar o serviço assim). */
        fun start(ctx: Context, c: Control, hostActivity: Class<*>) {
            control = c
            host = hostActivity
            if (instance != null) {
                instance?.refreshNotification()
                return
            }
            try {
                ctx.startForegroundService(Intent(ctx, VideoBgService::class.java))
            } catch (e: Exception) {
                // Ex.: ForegroundServiceStartNotAllowedException: o vídeo toca, só sem a garantia fora da tela.
                Log.w(TAG, "não foi possível iniciar o serviço do vídeo", e)
            }
        }

        /** Tocar/pausar mudou: atualiza o botão da notificação. */
        fun changed(c: Control) {
            if (control === c) instance?.refreshNotification()
        }

        fun stop(ctx: Context, c: Control) {
            if (control !== c) return
            control = null
            ctx.stopService(Intent(ctx, VideoBgService::class.java))
        }
    }
}
