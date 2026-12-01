package app.index.files.audio

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import app.index.files.Bg
import app.index.files.R
import app.index.files.data.music.MusicLibrary
import app.index.files.data.music.QueueEntry
import app.index.files.data.music.Track
import com.google.common.util.concurrent.ListenableFuture

/**
 * Controle do [AudioService] para as telas do app: um MediaController único, conectado sob
 * demanda. Os itens levam a música ([Track]) nos extras, para salvar a fila como playlist.
 */
object AudioPlayer {
    private var future: ListenableFuture<MediaController>? = null
    var controller: MediaController? = null
        private set
    private val waiting = ArrayList<(MediaController) -> Unit>()

    /** Filas sendo montadas (a tela do player não abre nas pastas enquanto isso). */
    var starting = 0
        private set

    /** Há fila no player (o serviço está vivo e o controle conectado com itens). */
    val hasQueue get() = AudioService.running && (controller?.mediaItemCount ?: 0) > 0

    /** Conecta (ou reaproveita) o controle e chama [cb] na main thread. */
    fun connect(ctx: Context, cb: (MediaController) -> Unit) {
        controller?.let {
            if (it.isConnected) return cb(it)
            it.release()
            controller = null
        }
        waiting.add(cb)
        if (future != null) return
        val app = ctx.applicationContext
        val f = MediaController.Builder(app, SessionToken(app, ComponentName(app, AudioService::class.java))).buildAsync()
        future = f
        f.addListener({
            future = null
            val c = runCatching { f.get() }.onFailure { Log.w("audio", "sem conexão com o player", it) }.getOrNull()
            val w = ArrayList(waiting)
            waiting.clear()
            if (c == null) return@addListener
            controller = c
            w.forEach { it(c) }
        }, ContextCompat.getMainExecutor(app))
    }

    /**
     * Toca [entries] a partir de [start]. [shuffle] true/false liga/desliga o aleatório (null
     * mantém). [done] na main thread depois de começar (false = nada tocável).
     */
    fun play(ctx: Context, entries: List<QueueEntry>, start: Int, shuffle: Boolean? = null, done: (Boolean) -> Unit = {}) {
        val app = ctx.applicationContext
        starting++
        Bg.quiet({ build(app, entries, start) }) { res ->
            starting--
            val (items, idx) = res.getOrNull() ?: (emptyList<MediaItem>() to 0)
            if (items.isEmpty()) {
                Toast.makeText(app, R.string.audio_nothing, Toast.LENGTH_SHORT).show()
                return@quiet done(false)
            }
            connect(app) { c ->
                shuffle?.let { c.shuffleModeEnabled = it }
                c.setMediaItems(items, idx, 0L)
                c.prepare()
                c.play()
                done(true)
            }
        }
    }

    /** Acrescenta no fim da fila (ou começa a tocar, sem fila). */
    fun enqueue(ctx: Context, entries: List<QueueEntry>, done: (Int) -> Unit = {}) {
        if (!hasQueue) return play(ctx, entries, 0) { done(if (it) entries.size else 0) }
        val app = ctx.applicationContext
        Bg.quiet({ build(app, entries, 0).first }) { res ->
            val items = res.getOrNull().orEmpty()
            connect(app) { c ->
                c.addMediaItems(items)
                done(items.size)
            }
        }
    }

    /** Para, limpa a fila e encerra o serviço (some a notificação). */
    fun stop(ctx: Context) {
        controller?.run {
            stop()
            clearMediaItems()
            release()
        }
        controller = null
        ctx.stopService(Intent(ctx, AudioService::class.java))
    }

    /** Fora da main thread: Uris resolvidas; músicas sem acesso ficam de fora. */
    private fun build(ctx: Context, entries: List<QueueEntry>, start: Int): Pair<List<MediaItem>, Int> {
        val r = MusicLibrary.Resolver(ctx)
        val out = ArrayList<MediaItem>(entries.size)
        var idx = 0
        val covers = HashMap<String, String?>()
        entries.forEachIndexed { i, e ->
            val uri = r.uriOf(e.track) ?: return@forEachIndexed
            if (i == start) idx = out.size
            val cover = e.coverUri ?: e.cover?.let { c -> covers.getOrPut(e.track.rootId.toString() + "|" + c.id) { r.uriOf(e.track.rootId, c)?.toString() } }
            out.add(itemFor(e.track, uri, cover))
        }
        return out to idx
    }

    fun itemFor(t: Track, uri: android.net.Uri, cover: String?): MediaItem {
        val extras = Bundle().apply {
            putLong(X_ROOT, t.rootId)
            putString(X_DOC, t.docId)
            putString(X_NAME, t.name)
            putString(X_MIME, t.mime)
            putLong(X_SIZE, t.size)
            if (cover != null) putString(X_COVER, cover)
        }
        return MediaItem.Builder()
            .setMediaId(t.key)
            .setUri(uri)
            .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(uri).build())
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setDisplayTitle(t.title)
                    .setIsPlayable(true)
                    .setIsBrowsable(false)
                    .setExtras(extras)
                    .build(),
            )
            .build()
    }

    /** A música de um item da fila (dos extras), ou null. */
    fun trackOf(m: MediaItem): Track? {
        val x = m.mediaMetadata.extras ?: return null
        val doc = x.getString(X_DOC) ?: return null
        return Track(x.getLong(X_ROOT), doc, x.getString(X_NAME) ?: doc, x.getString(X_MIME) ?: "audio/*", x.getLong(X_SIZE))
    }

    /** Capa da pasta do item (Uri), quando a música não traz capa embutida. */
    fun folderCover(m: MediaItem): String? = m.mediaMetadata.extras?.getString(X_COVER)

    private const val X_ROOT = "idx_root"
    private const val X_DOC = "idx_doc"
    private const val X_NAME = "idx_name"
    private const val X_MIME = "idx_mime"
    private const val X_SIZE = "idx_size"
    private const val X_COVER = "idx_cover"
}
