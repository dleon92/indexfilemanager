package app.index.files.ui.video.cast

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.mediarouter.media.MediaRouteSelector
import androidx.mediarouter.media.MediaRouter
import app.index.files.R
import com.google.android.gms.cast.CastMediaControlIntent
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaLoadRequestData
import com.google.android.gms.cast.MediaMetadata
import com.google.android.gms.cast.MediaSeekOptions
import com.google.android.gms.cast.MediaStatus
import com.google.android.gms.cast.MediaTrack
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastOptions
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.OptionsProvider
import com.google.android.gms.cast.framework.SessionManagerListener
import com.google.android.gms.cast.framework.SessionProvider
import com.google.android.gms.cast.framework.media.CastMediaOptions
import com.google.android.gms.cast.framework.media.RemoteMediaClient
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability

/**
 * Opções do Google Cast: receptor padrão do Google (sem registro) e sem a notificação/sessão de
 * mídia do próprio SDK (mostrariam o nome do vídeo); quem mantém o app vivo é o StreamService.
 */
class CastOptionsProvider : OptionsProvider {
    override fun getCastOptions(context: Context): CastOptions = CastOptions.Builder()
        .setReceiverApplicationId(CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID)
        .setCastMediaOptions(CastMediaOptions.Builder().setNotificationOptions(null).setMediaSessionEnabled(false).build())
        .setStopReceiverApplicationWhenEndingSession(true)
        .build()

    override fun getAdditionalSessionProviders(context: Context): List<SessionProvider>? = null
}

/** Descoberta dos Chromecasts pela MediaRouter (a mesma do botão de projetar do Android). */
object GoogleCast {
    /** Ids das legendas (as trilhas que a TV informa usam ids baixos). */
    private const val SUB_ID = 1000L

    /** null sem Google Play services (ex.: centrais multimídia): só DLNA. */
    fun context(ctx: Context): CastContext? {
        if (GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(ctx) != ConnectionResult.SUCCESS) return null
        @Suppress("DEPRECATION")
        return runCatching { CastContext.getSharedInstance(ctx.applicationContext) }.getOrNull()
    }

    private val selector by lazy {
        MediaRouteSelector.Builder()
            .addControlCategory(CastMediaControlIntent.categoryForCast(CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID))
            .build()
    }

    class Scan internal constructor(private val router: MediaRouter, private val cb: MediaRouter.Callback) {
        fun stop() = router.removeCallback(cb)
    }

    /** Procura e avisa a lista atual a cada mudança; null se o Cast não está disponível. */
    fun scan(ctx: Context, onChange: (List<CastDevice>) -> Unit): Scan? {
        val cast = context(ctx) ?: return null
        val router = MediaRouter.getInstance(ctx.applicationContext)
        fun publish() = onChange(
            router.routes.filter { !it.isDefault && it.isEnabled && it.matchesSelector(selector) }
                .map { Device(cast, router, it) },
        )
        val cb = object : MediaRouter.Callback() {
            override fun onRouteAdded(r: MediaRouter, route: MediaRouter.RouteInfo) = publish()
            override fun onRouteChanged(r: MediaRouter, route: MediaRouter.RouteInfo) = publish()
            override fun onRouteRemoved(r: MediaRouter, route: MediaRouter.RouteInfo) = publish()
        }
        router.addCallback(selector, cb, MediaRouter.CALLBACK_FLAG_PERFORM_ACTIVE_SCAN)
        publish()
        return Scan(router, cb)
    }

    private class Device(val cast: CastContext, val router: MediaRouter, val route: MediaRouter.RouteInfo) :
        CastDevice("cast:" + route.id, route.name) {
        override fun connect(media: CastMedia, listener: CastRemote.Listener): CastRemote = Remote(this, media, listener)
    }

    private class Remote(val dev: Device, first: CastMedia, val listener: CastRemote.Listener) : CastRemote {
        override val deviceName = dev.name
        override val isDlna = false
        private val main = Handler(Looper.getMainLooper())
        private var client: RemoteMediaClient? = null
        private var session: CastSession? = null
        private var current: CastMedia? = null
        private var pending: CastMedia? = first
        private var stopped = false

        private val progress = RemoteMediaClient.ProgressListener { _, _ -> report() }
        private val clientCb = object : RemoteMediaClient.Callback() {
            override fun onStatusUpdated() = report()
        }

        private val sessions = object : SessionManagerListener<CastSession> {
            override fun onSessionStarted(session: CastSession, sessionId: String) = attach(session)
            override fun onSessionResumed(session: CastSession, wasSuspended: Boolean) = attach(session)
            override fun onSessionStartFailed(session: CastSession, error: Int) = fail(R.string.cast_connect_failed)
            override fun onSessionResumeFailed(session: CastSession, error: Int) = fail(R.string.cast_connect_failed)
            override fun onSessionEnded(session: CastSession, error: Int) { if (!stopped) fail(R.string.cast_lost) }
            override fun onSessionSuspended(session: CastSession, reason: Int) {}
            override fun onSessionStarting(session: CastSession) {}
            override fun onSessionEnding(session: CastSession) {}
            override fun onSessionResuming(session: CastSession, sessionId: String) {}
        }

        init {
            val sm = dev.cast.sessionManager
            sm.addSessionManagerListener(sessions, CastSession::class.java)
            val cur = sm.currentCastSession
            if (cur != null && cur.isConnected && cur.castDevice?.deviceId == com.google.android.gms.cast.CastDevice.getFromBundle(dev.route.extras)?.deviceId) {
                attach(cur)
            } else {
                dev.router.selectRoute(dev.route)
            }
        }

        private fun attach(session: CastSession) {
            if (stopped) return
            this.session = session
            val c = session.remoteMediaClient ?: return fail(R.string.cast_connect_failed)
            if (client !== c) {
                client?.unregisterCallback(clientCb)
                client?.removeProgressListener(progress)
                client = c
                c.registerCallback(clientCb)
                c.addProgressListener(progress, 500)
            }
            pending?.let { pending = null; load(it) }
        }

        private fun fail(msg: Int) {
            if (stopped) return
            release()
            main.post { listener.onFailed(msg) }
        }

        private fun report() {
            val c = client ?: return
            val ended = c.playerState == MediaStatus.PLAYER_STATE_IDLE && c.idleReason == MediaStatus.IDLE_REASON_FINISHED
            listener.onState(c.approximateStreamPosition, c.streamDuration.coerceAtLeast(0), c.isPlaying || c.isBuffering, ended)
        }

        override val positionMs get() = client?.approximateStreamPosition ?: 0L
        override val durationMs get() = client?.streamDuration?.coerceAtLeast(0) ?: 0L
        override val playing get() = client?.let { it.isPlaying || it.isBuffering } == true

        override fun play() { client?.play() }
        override fun pause() { client?.pause() }
        override fun seek(ms: Long) { client?.seek(MediaSeekOptions.Builder().setPosition(ms).build()) }

        override fun load(media: CastMedia) {
            val c = client ?: run { pending = media; return }
            val meta = MediaMetadata(MediaMetadata.MEDIA_TYPE_MOVIE)
            if (media.title.isNotEmpty()) meta.putString(MediaMetadata.KEY_TITLE, media.title)
            val info = MediaInfo.Builder(media.url)
                .setContentUrl(media.url)
                .setStreamType(MediaInfo.STREAM_TYPE_BUFFERED)
                .setContentType(media.mime)
                .setMetadata(meta)
            current = media
            if (media.subs.isNotEmpty()) {
                info.setMediaTracks(media.subs.mapIndexed { i, sub ->
                    MediaTrack.Builder(SUB_ID + i, MediaTrack.TYPE_TEXT)
                        .setSubtype(MediaTrack.SUBTYPE_SUBTITLES)
                        .setContentId(sub.vttUrl)
                        .setContentType("text/vtt")
                        .setName(sub.label)
                        .build()
                })
            }
            val req = MediaLoadRequestData.Builder()
                .setMediaInfo(info.build())
                .setAutoplay(true)
                .setCurrentTime(media.startMs)
            if (media.sub in media.subs.indices) req.setActiveTrackIds(longArrayOf(SUB_ID + media.sub))
            c.load(req.build()).setResultCallback { r -> if (!r.status.isSuccess) fail(R.string.cast_load_failed) }
        }

        override val subsSupported get() = true

        override fun setSub(i: Int) {
            val c = client ?: return
            current = current?.withSub(i, 0)
            val keep = activeIds().filter { it < SUB_ID }
            val ids = if (i >= 0) keep + (SUB_ID + i) else keep
            c.setActiveMediaTracks(ids.toLongArray())
        }

        private fun activeIds(): List<Long> = client?.mediaStatus?.activeTrackIds?.toList() ?: emptyList()

        override fun audioTracks(): List<CastAudio> {
            val tracks = client?.mediaInfo?.mediaTracks ?: return emptyList()
            var n = 0
            return tracks.filter { it.type == MediaTrack.TYPE_AUDIO }.map { t ->
                n++
                val lang = t.language?.let { java.util.Locale.forLanguageTag(it).getDisplayLanguage(java.util.Locale("pt", "BR")) }
                CastAudio(t.id, listOfNotNull(t.name?.takeIf { it.isNotBlank() }, lang?.takeIf { it.isNotBlank() }).distinct().joinToString(" · ").ifEmpty { "Trilha $n" })
            }
        }

        override val activeAudio: Long?
            get() {
                val audio = audioTracks().map { it.id }.toSet()
                return activeIds().firstOrNull { it in audio }
            }

        override fun setAudio(id: Long) {
            val c = client ?: return
            val audio = audioTracks().map { it.id }.toSet()
            c.setActiveMediaTracks((activeIds().filter { it !in audio } + id).toLongArray())
        }

        override fun volume(step: Int): Boolean {
            val s = session ?: return false
            return runCatching { s.volume = (s.volume + step * 0.05).coerceIn(0.0, 1.0) }.isSuccess
        }

        override fun stop() {
            if (stopped) return
            client?.stop()
            release()
            runCatching { dev.cast.sessionManager.endCurrentSession(true) }
        }

        private fun release() {
            stopped = true
            client?.unregisterCallback(clientCb)
            client?.removeProgressListener(progress)
            client = null
            session = null
            dev.cast.sessionManager.removeSessionManagerListener(sessions, CastSession::class.java)
        }
    }
}
