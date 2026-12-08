package app.index.files.data.music

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import app.index.files.data.AppDb
import app.index.files.data.FileItem
import app.index.files.data.FileSource
import app.index.files.data.ListingCache
import app.index.files.data.NaturalOrder
import app.index.files.data.Roots
import app.index.files.data.drive.DriveStreamProvider
import app.index.files.security.Vault
import java.io.File

/**
 * Uma música do player: raiz + id do arquivo (o mesmo das listagens). [rootId] 0 = arquivo
 * recebido de outro app ("Abrir com" → Index): [docId] é a Uri.
 */
class Track(val rootId: Long, val docId: String, val name: String, val mime: String, val size: Long) {
    val key get() = "$rootId|$docId"
    val title get() = name.substringBeforeLast('.').ifBlank { name }

    fun toItem() = FileItem(docId, name, mime, size, 0L, false)

    companion object {
        fun of(rootId: Long, item: FileItem) = Track(rootId, item.id, item.name, item.mime, item.size)
    }
}

/** Música na fila, com a capa da pasta (cover.jpg, folder.jpg…) quando houver. */
class QueueEntry(val track: Track, val cover: FileItem? = null, val coverUri: String? = null)

/** Arquivo de música achado nas pastas, com a capa da pasta dele. */
class LibFile(val rootId: Long, val item: FileItem, val cover: FileItem?)

/** [autoGenre]: chave do gênero de uma playlist automática ("" = comum). */
class Playlist(val id: Long, val name: String, val count: Int, val autoGenre: String = "") {
    /** Playlist automática de uma subpasta (opção "playlists das pastas"). */
    val fromFolder get() = FolderPlaylists.isFolder(autoGenre)
}

/** Pasta de leitura: as músicas dela (e das subpastas) formam a biblioteca do player. */
class MusicFolder(val id: Long, val rootId: Long, val folderId: String, val name: String, val path: String)

/** Arquivos que o player do app toca (WMA não: o Android não tem decodificador). */
val FileItem.inAudioPlayer: Boolean
    get() = !isDir && ext != "wma" && (kind == FileItem.KIND_AUDIO || ext in AUDIO_EXT)

private val AUDIO_EXT = setOf("mp3", "m4a", "aac", "flac", "ogg", "oga", "opus", "wav", "mka", "amr", "3ga", "mid", "midi")

/** Nomes de capa na pasta do álbum, em ordem de preferência. */
private val COVER_NAMES = listOf("cover", "folder", "front", "albumart", "album", "capa")
private val IMAGE_EXT = setOf("jpg", "jpeg", "png", "webp")

/** Capa da pasta entre os itens dela, ou null. */
fun coverAmong(items: List<FileItem>): FileItem? {
    val imgs = items.filter { !it.isDir && it.ext in IMAGE_EXT }
    if (imgs.isEmpty()) return null
    for (n in COVER_NAMES) {
        imgs.firstOrNull { it.name.substringBeforeLast('.').lowercase() == n }?.let { return it }
    }
    return imgs.firstOrNull { it.name.lowercase().startsWith("albumart") }
}

/** Playlists e pastas de leitura (tabelas do [AppDb] v5). Chamar fora da main thread. */
class MusicStore(ctx: Context) {
    private val app = ctx.applicationContext
    private val db = AppDb.get(ctx)

    fun playlists(): List<Playlist> =
        db.readableDatabase.rawQuery(
            "SELECT p.id, p.name, (SELECT COUNT(*) FROM playlist_tracks t WHERE t.playlist_id=p.id), p.auto_genre FROM playlists p ORDER BY p.played DESC, p.created DESC, p.id DESC",
            null,
        ).use { c ->
            val out = ArrayList<Playlist>(c.count)
            while (c.moveToNext()) out.add(Playlist(c.getLong(0), c.getString(1), c.getInt(2), c.getString(3)))
            out
        }

    fun createPlaylist(name: String): Long =
        db.writableDatabase.insert("playlists", null, ContentValues(2).apply {
            put("name", name)
            put("created", System.currentTimeMillis())
        })

    /** A playlist tocou agora: sobe para o topo da lista. */
    fun markPlayed(id: Long) {
        db.writableDatabase.update("playlists", ContentValues(1).apply { put("played", System.currentTimeMillis()) }, "id=?", arrayOf(id.toString()))
    }

    fun playlist(id: Long): Playlist? = playlists().firstOrNull { it.id == id }

    fun renamePlaylist(id: Long, name: String) {
        db.writableDatabase.update("playlists", ContentValues(1).apply { put("name", name) }, "id=?", arrayOf(id.toString()))
    }

    fun deletePlaylist(id: Long) {
        val w = db.writableDatabase
        // Playlist de pasta apagada: não volta na próxima varredura.
        w.rawQuery("SELECT auto_genre FROM playlists WHERE id=?", arrayOf(id.toString()))
            .use { if (it.moveToFirst()) FolderPlaylists.dismiss(app, it.getString(0)) }
        w.beginTransaction()
        try {
            w.delete("playlist_tracks", "playlist_id=?", arrayOf(id.toString()))
            w.delete("playlists", "id=?", arrayOf(id.toString()))
            w.setTransactionSuccessful()
        } finally {
            w.endTransaction()
        }
    }

    /** Músicas da playlist, na ordem; o par traz a posição (para remover uma). */
    fun tracks(playlistId: Long): List<Pair<Int, Track>> =
        db.readableDatabase.rawQuery(
            "SELECT pos, root_id, doc_id, name, mime, size FROM playlist_tracks WHERE playlist_id=? ORDER BY pos",
            arrayOf(playlistId.toString()),
        ).use { c ->
            val out = ArrayList<Pair<Int, Track>>(c.count)
            while (c.moveToNext()) {
                out.add(c.getInt(0) to Track(c.getLong(1), c.getString(2), c.getString(3), c.getString(4), c.getLong(5)))
            }
            out
        }

    /** Acrescenta no fim; devolve quantas entraram (as que já estavam não se repetem). */
    fun addTracks(playlistId: Long, tracks: List<Track>): Int {
        val w = db.writableDatabase
        val have = tracks(playlistId).map { it.second.key }.toHashSet()
        var pos = w.rawQuery("SELECT COALESCE(MAX(pos), -1) FROM playlist_tracks WHERE playlist_id=?", arrayOf(playlistId.toString()))
            .use { if (it.moveToFirst()) it.getInt(0) else -1 }
        var added = 0
        w.beginTransaction()
        try {
            for (t in tracks) {
                if (!have.add(t.key)) continue
                w.insert("playlist_tracks", null, ContentValues(7).apply {
                    put("playlist_id", playlistId)
                    put("pos", ++pos)
                    put("root_id", t.rootId)
                    put("doc_id", t.docId)
                    put("name", t.name)
                    put("mime", t.mime)
                    put("size", t.size)
                })
                added++
            }
            w.setTransactionSuccessful()
        } finally {
            w.endTransaction()
        }
        return added
    }

    fun removeTrack(playlistId: Long, pos: Int) {
        db.writableDatabase.delete("playlist_tracks", "playlist_id=? AND pos=?", arrayOf(playlistId.toString(), pos.toString()))
    }

    fun folders(): List<MusicFolder> =
        db.readableDatabase.rawQuery("SELECT id, root_id, folder_id, name, path FROM music_folders ORDER BY name COLLATE NOCASE", null).use { c ->
            val out = ArrayList<MusicFolder>(c.count)
            while (c.moveToNext()) out.add(MusicFolder(c.getLong(0), c.getLong(1), c.getString(2), c.getString(3), c.getString(4)))
            out
        }

    /** false = a pasta já era de leitura. */
    fun addFolder(rootId: Long, folderId: String, name: String, path: String): Boolean =
        (db.writableDatabase.insert("music_folders", null, ContentValues(4).apply {
            put("root_id", rootId)
            put("folder_id", folderId)
            put("name", name)
            put("path", path)
        }) != -1L).also { if (it) MusicScanner.start(app, 0) }

    fun removeFolder(id: Long) {
        db.writableDatabase.delete("music_folders", "id=?", arrayOf(id.toString()))
        MusicScanner.start(app, 0)
    }
}

/** Monta filas a partir das pastas e resolve as Uris tocáveis. Fora da main thread. */
object MusicLibrary {
    /** Limite de músicas numa fila de pasta (bibliotecas enormes não travam o player). */
    const val MAX_TRACKS = 5000

    /**
     * Músicas de [folderId] e subpastas: cada pasta em ordem natural do nome (faixas "01 …",
     * "02 …"), depois as subpastas. Usa a listagem salva; pasta nunca listada é lida na hora.
     */
    fun collect(ctx: Context, rootId: Long, folderId: String): List<QueueEntry> =
        collectFiles(ctx, rootId, folderId, MAX_TRACKS).map { QueueEntry(Track.of(rootId, it.item), it.cover) }

    /** Os arquivos de [collect], com data e tamanho (índice da página de músicas). */
    fun collectFiles(ctx: Context, rootId: Long, folderId: String, max: Int): List<LibFile> {
        val r = Roots.get(ctx, rootId) ?: return emptyList()
        if (Vault.isHiddenRoot(ctx, r)) return emptyList()
        val src = Roots.source(ctx, r)
        val cache = ListingCache(ctx)
        val out = ArrayList<LibFile>()
        val seen = HashSet<String>()
        fun walk(id: String, depth: Int) {
            if (out.size >= max || depth > 32 || !seen.add(id)) return
            val items = cache.read(rootId, id) ?: runCatching { src.listChildren(id) }.getOrNull() ?: return
            val visible = items.filter { !it.name.startsWith('.') }
            val cover = coverAmong(visible)
            visible.filter { it.inAudioPlayer }
                .sortedWith { a, b -> NaturalOrder.compare(a.sortKey, b.sortKey) }
                .forEach { if (out.size < max) out.add(LibFile(rootId, it, cover)) }
            visible.filter { it.isDir && !Vault.isHidden(ctx, rootId, it.id) }
                .sortedWith { a, b -> NaturalOrder.compare(a.sortKey, b.sortKey) }
                .forEach { walk(it.id, depth + 1) }
        }
        walk(folderId, 0)
        return out
    }

    /** Todas as pastas de leitura, uma depois da outra. */
    fun collectAll(ctx: Context): List<QueueEntry> {
        val out = ArrayList<QueueEntry>()
        val keys = HashSet<String>()
        for (f in MusicStore(ctx).folders()) {
            for (e in collect(ctx, f.rootId, f.folderId)) if (keys.add(e.track.key)) out.add(e)
            if (out.size >= MAX_TRACKS) break
        }
        return out
    }

    /** Resolve Uris de várias músicas reaproveitando a origem de cada raiz. */
    class Resolver(private val ctx: Context) {
        private val sources = HashMap<Long, FileSource?>()

        fun uriOf(rootId: Long, item: FileItem): Uri? {
            if (rootId == 0L) return Uri.parse(item.id)
            if (item.id.startsWith("/")) File(item.id).takeIf { it.isFile }?.let { return Uri.fromFile(it) }
            val src = sources.getOrPut(rootId) {
                Roots.get(ctx, rootId)?.takeIf { !Vault.isHiddenRoot(ctx, it) }?.let { Roots.source(ctx, it) }
            } ?: return null
            // Drive: o próprio link de streaming (o serviço do player mantém a rede viva).
            if (src.cacheTag.endsWith("drive")) {
                // Mantida offline: toca do aparelho (sem rede).
                app.index.files.data.drive.DriveOffline.localFile(ctx, item)?.let { return Uri.fromFile(it) }
                return if (item.size > 0) DriveStreamProvider.uriFor(ctx, item) else null
            }
            return runCatching { src.uriFor(item) }.getOrNull()
        }

        fun uriOf(t: Track): Uri? = uriOf(t.rootId, t.toItem())
    }
}
