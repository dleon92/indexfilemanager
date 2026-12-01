package app.index.files.audio

import android.app.PendingIntent
import android.content.Intent
import android.util.Log
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import app.index.files.Bg
import app.index.files.R
import app.index.files.data.Prefs
import app.index.files.data.music.MusicIndex
import app.index.files.data.music.MusicLibrary
import app.index.files.data.music.MusicScanner
import app.index.files.data.music.TagRename
import app.index.files.data.music.Track
import app.index.files.ui.MainActivity
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/**
 * Player de áudio em segundo plano (Media3). A sessão de mídia dá a notificação com os controles,
 * a tela de bloqueio, os botões de fones/Bluetooth e a central multimídia do carro. Toca enquanto
 * houver fila; parado e sem a tela do app, o sistema pode encerrar o serviço.
 */
class AudioService : MediaSessionService() {

    private var session: MediaSession? = null
    private lateinit var prefs: Prefs

    /** Música que tocou e tem nome novo pelas tags: renomeada quando sai da vez (não corta a música). */
    private class PendingRename(val mediaId: String, val track: Track, val name: String)
    private var pendingRename: PendingRename? = null

    /** Erros seguidos (faixas que não tocam): passa para a próxima até dar a volta na fila. */
    private var errors = 0

    override fun onCreate() {
        super.onCreate()
        running = true
        prefs = Prefs.get(this)
        val p = ExoPlayer.Builder(this)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
                true, // foco de áudio: pausa em ligações e quando outro app toca
            )
            .setHandleAudioBecomingNoisy(true) // fone desconectado: pausa
            .setWakeMode(C.WAKE_MODE_NETWORK) // tela apagada: CPU e Wi-Fi acordados (Drive)
            .build()
        p.repeatMode = prefs.audioRepeat
        p.shuffleModeEnabled = prefs.audioShuffle
        p.addListener(listener)
        SleepTimer.attach(p)

        val open = Intent(this, MainActivity::class.java)
            .setAction(MainActivity.ACTION_PLAYER)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val pi = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        session = MediaSession.Builder(this, p)
            .setSessionActivity(pi)
            .setCallback(callback)
            .build()
        setMediaNotificationProvider(
            object : DefaultMediaNotificationProvider(
                this,
                { NOTIF_ID },
                CHANNEL,
                R.string.audio_channel,
            ) {
                // Sem título nas tags: o nome do arquivo.
                override fun getNotificationContentTitle(metadata: MediaMetadata): CharSequence? =
                    metadata.title ?: metadata.displayTitle

                override fun getNotificationContentText(metadata: MediaMetadata): CharSequence? =
                    metadata.artist ?: metadata.albumArtist ?: metadata.albumTitle
            }.apply { setSmallIcon(R.drawable.ic_stat_music) },
        )
    }

    private val listener = object : Player.Listener {
        override fun onRepeatModeChanged(repeatMode: Int) {
            prefs.audioRepeat = repeatMode
        }

        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
            prefs.audioShuffle = shuffleModeEnabled
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            if (pendingRename?.mediaId != mediaItem?.mediaId) flushRename()
            // Histórico da página de músicas (tocadas recentemente / mais tocadas).
            val starting = reason != Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED || session?.player?.playWhenReady == true
            val t = mediaItem?.let { AudioPlayer.trackOf(it) }
            if (starting && t != null && t.rootId != 0L) {
                val ctx = applicationContext
                Bg.quiet({ MusicIndex(ctx).recordPlay(t.rootId, t.docId) }) {}
            }
            if (reason != Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) return
            errors = 0
        }

        override fun onMediaMetadataChanged(md: MediaMetadata) {
            val playing = session?.player?.currentMediaItem?.let { AudioPlayer.trackOf(it) }
            if (playing != null && playing.rootId != 0L && (md.artworkData != null || !md.albumTitle.isNullOrBlank())) {
                val ctx = applicationContext
                val pic = md.artworkData
                val album = md.albumTitle?.toString()
                val aa = (md.albumArtist ?: md.artist)?.toString()
                Bg.quiet({ MusicScanner.learn(ctx, playing.rootId, playing.docId, pic, album, aa) }) {}
            }
            if (!prefs.audioRenameByTags) return
            val item = session?.player?.currentMediaItem ?: return
            val t = AudioPlayer.trackOf(item) ?: return
            if (t.rootId == 0L) return // arquivo de outro app: não é do Index renomear
            if (pendingRename?.mediaId != item.mediaId) flushRename()
            val name = TagRename.build(md.artist ?: md.albumArtist, md.title, t.name) ?: return
            if (name == t.name) return
            pendingRename = PendingRename(item.mediaId, t, name)
        }

        override fun onPlaybackStateChanged(state: Int) {
            if (state == Player.STATE_ENDED) flushRename()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying) errors = 0
        }

        override fun onPlayerError(error: PlaybackException) {
            val p = session?.player ?: return
            Log.w(TAG, "faixa não tocou: ${error.errorCodeName}")
            errors++
            if (errors < p.mediaItemCount && (p.hasNextMediaItem() || p.repeatMode != Player.REPEAT_MODE_OFF)) {
                if (p.hasNextMediaItem()) p.seekToNextMediaItem() else p.seekToDefaultPosition(0)
                p.prepare()
                p.play()
            }
        }
    }

    private val callback = object : MediaSession.Callback {
        /**
         * Itens vindos do controle do próprio app: a Uri vai em requestMetadata (o caminho
         * garantido entre controle e sessão) e volta para o item aqui.
         */
        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> {
            val out = mediaItems.mapNotNullTo(ArrayList()) { m ->
                when {
                    m.localConfiguration != null -> m
                    m.requestMetadata.mediaUri != null -> m.buildUpon().setUri(m.requestMetadata.mediaUri).build()
                    else -> null
                }
            }
            return Futures.immediateFuture(out)
        }
    }

    /** Renomeia a música pendente e troca o item da fila pelo arquivo com o nome novo. */
    private fun flushRename() {
        val pr = pendingRename ?: return
        pendingRename = null
        val app = applicationContext
        Bg.quiet({
            val nt = TagRename.rename(app, pr.track, pr.name) ?: return@quiet null
            nt to MusicLibrary.Resolver(app).uriOf(nt)
        }) { res ->
            val (nt, uri) = res.getOrNull() ?: return@quiet
            Log.i(TAG, "renomeada pelas tags")
            val p = session?.player ?: return@quiet
            if (uri == null) return@quiet
            for (i in 0 until p.mediaItemCount) {
                val m = p.getMediaItemAt(i)
                if (m.mediaId != pr.mediaId) continue
                // A que está tocando agora (repetir uma) fica como está até sair da vez.
                if (i == p.currentMediaItemIndex && p.playbackState != Player.STATE_ENDED && p.playbackState != Player.STATE_IDLE) continue
                p.replaceMediaItem(i, AudioPlayer.itemFor(nt, uri, AudioPlayer.folderCover(m)))
            }
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    /** App fechado nos recentes: parado, encerra; tocando, continua (notificação). */
    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = session?.player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0 || p.playbackState == Player.STATE_ENDED) {
            p?.stop()
            stopSelf()
        }
    }

    override fun onDestroy() {
        running = false
        flushRename()
        session?.run {
            (player as? ExoPlayer)?.let { SleepTimer.detach(it) }
            player.removeListener(listener)
            player.release()
            release()
        }
        session = null
        super.onDestroy()
    }

    companion object {
        private const val TAG = "audio"
        private const val NOTIF_ID = 7301
        private const val CHANNEL = "audio_player"

        /** Serviço vivo neste processo (a tela do app se conecta a ele). */
        @Volatile var running = false
            private set
    }
}
