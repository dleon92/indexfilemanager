package app.index.files.data.music

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import app.index.files.data.AppDb
import app.index.files.data.FileItem
import app.index.files.data.normalizeName
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.Executors

/** Música da biblioteca (pastas de leitura) com as tags lidas. */
class MTrack(
    val rootId: Long,
    val docId: String,
    val name: String,
    val mime: String,
    val size: Long,
    val title: String,
    val artist: String,
    val mainArtist: String,
    val artistKey: String,
    val album: String,
    val albumArtist: String,
    val albumKey: String,
    val year: Int,
    val trackNo: Int,
    val discNo: Int,
    val duration: Long,
    /** Capa (arquivo JPEG no app) ou "". */
    val art: String,
    /** Id da imagem de capa da pasta (cover.jpg…) ou "". */
    val folderCover: String,
    /** Gêneros ("Rock; Pop") ou "". */
    val genre: String = "",
    /** Data do arquivo (para "adicionadas recentemente"). */
    val modified: Long = 0,
) {
    val key get() = "$rootId|$docId"
    fun track() = Track(rootId, docId, name, mime, size)
    fun entry() = QueueEntry(
        track(),
        folderCover.takeIf { it.isNotEmpty() && art.isEmpty() }?.let { FileItem(it, "cover.jpg", "image/jpeg", 1, 0, false) },
        art.takeIf { it.isNotEmpty() }?.let { Uri.fromFile(File(it)).toString() },
    )
}

class MArtist(val key: String, val name: String, val tracks: Int, val albums: Int, val art: String, val plays: Int)

class MAlbum(
    val key: String, val title: String, val artist: String, val artistKey: String, val year: Int,
    val tracks: Int, val art: String, val plays: Int,
)

/**
 * Índice das músicas das pastas de leitura (tabelas do [AppDb] v6): tags, capas e histórico.
 * Consultas fora da main thread.
 */
class MusicIndex(private val ctx: Context) {
    private val db = AppDb.get(ctx)

    private fun track(c: Cursor, o: Int = 0) = MTrack(
        c.getLong(o), c.getString(o + 1), c.getString(o + 2), c.getString(o + 3), c.getLong(o + 4),
        c.getString(o + 5).ifEmpty { c.getString(o + 2).substringBeforeLast('.') }, c.getString(o + 6),
        c.getString(o + 7), c.getString(o + 8), c.getString(o + 9), c.getString(o + 10), c.getString(o + 11), c.getInt(o + 12), c.getInt(o + 13),
        c.getInt(o + 14), c.getLong(o + 15), c.getString(o + 16), c.getString(o + 17), c.getString(o + 18), c.getLong(o + 19),
    )

    private val cols = "t.root_id, t.doc_id, t.name, t.mime, t.size, t.title, t.artist, t.main_artist, t.artist_key, t.album, " +
        "t.album_artist, t.album_key, t.year, t.track_no, t.disc_no, t.duration, t.art, t.folder_cover, t.genre, t.modified"

    private fun tracks(sql: String, args: Array<String>? = null): List<MTrack> =
        db.readableDatabase.rawQuery(sql, args).use { c ->
            val out = ArrayList<MTrack>(c.count)
            while (c.moveToNext()) out.add(track(c))
            out
        }

    /** A música do índice (artista, álbum…), ou null se não está na biblioteca. */
    fun byKey(rootId: Long, docId: String): MTrack? =
        tracks("SELECT $cols FROM music_tracks t WHERE t.root_id=? AND t.doc_id=? LIMIT 1", arrayOf(rootId.toString(), docId)).firstOrNull()

    fun count(): Int = db.readableDatabase.rawQuery("SELECT COUNT(*) FROM music_tracks", null).use { if (it.moveToFirst()) it.getInt(0) else 0 }

    /**
     * Músicas da playlist na ordem, com a posição (para tirar uma). As que não estão (mais) no
     * índice vêm só com o nome do arquivo.
     */
    fun playlistTracks(playlistId: Long): List<Pair<Int, MTrack>> =
        db.readableDatabase.rawQuery(
            "SELECT p.pos, p.root_id, p.doc_id, p.name, p.mime, p.size, COALESCE(t.title,''), COALESCE(t.artist,''), " +
                "COALESCE(t.main_artist,''), COALESCE(t.artist_key,''), COALESCE(t.album,''), COALESCE(t.album_artist,''), " +
                "COALESCE(t.album_key,''), COALESCE(t.year,0), COALESCE(t.track_no,0), COALESCE(t.disc_no,0), COALESCE(t.duration,0), " +
                "COALESCE(t.art,''), COALESCE(t.folder_cover,''), COALESCE(t.genre,''), COALESCE(t.modified,0) " +
                "FROM playlist_tracks p LEFT JOIN music_tracks t ON t.root_id=p.root_id AND t.doc_id=p.doc_id " +
                "WHERE p.playlist_id=? ORDER BY p.pos",
            arrayOf(playlistId.toString()),
        ).use { c ->
            val out = ArrayList<Pair<Int, MTrack>>(c.count)
            while (c.moveToNext()) out.add(c.getInt(0) to track(c, 1))
            out
        }

    fun allTracks(): List<MTrack> = tracks("SELECT $cols FROM music_tracks t ORDER BY t.title COLLATE NOCASE")

    fun artistTracks(key: String): List<MTrack> =
        tracks("SELECT $cols FROM music_tracks t WHERE t.artist_key=? ORDER BY t.album_key, t.disc_no, t.track_no, t.title COLLATE NOCASE", arrayOf(key))

    fun albumTracks(key: String): List<MTrack> =
        tracks("SELECT $cols FROM music_tracks t WHERE t.album_key=? ORDER BY t.disc_no, t.track_no, t.title COLLATE NOCASE", arrayOf(key))

    /**
     * Imagem para a miniatura de uma música: capa embutida (ou do álbum), imagem da pasta,
     * ou a capa do álbum em fonte pública. Null = sem capa. Pode ir à rede.
     */
    fun coverOf(rootId: Long, docId: String): String? {
        val row = db.readableDatabase.rawQuery(
            "SELECT art, folder_cover, album, album_artist, main_artist, title FROM music_tracks WHERE root_id=? AND doc_id=?",
            arrayOf(rootId.toString(), docId),
        ).use { c -> if (c.moveToFirst()) (0..5).map { c.getString(it) } else null } ?: return null
        row[0].ifEmpty { null }?.let { return it }
        row[1].ifEmpty { null }?.let { id ->
            MusicLibrary.Resolver(ctx).uriOf(rootId, FileItem(id, "cover.jpg", "image/jpeg", 1, 0, false))?.let { return it.toString() }
        }
        if (row[2].isNotEmpty()) MusicWeb.albumCover(ctx, row[3], row[2])?.let { return it }
        return MusicWeb.trackCover(ctx, row[4], row[5])
    }

    /** Músicas de um gênero (pela chave), por artista, álbum e faixa. */
    fun genreTracks(key: String): List<MTrack> =
        tracks(
            "SELECT $cols FROM music_tracks t WHERE t.genre_keys LIKE ? ORDER BY t.main_artist COLLATE NOCASE, t.album_key, t.disc_no, t.track_no, t.title COLLATE NOCASE",
            arrayOf("%;$key;%"),
        )

    /** Músicas em que o artista participa (sem ser o principal). */
    fun guestTracks(name: String, key: String): List<MTrack> =
        tracks("SELECT $cols FROM music_tracks t WHERE t.artist_key<>? AND t.artist LIKE ? ORDER BY t.title COLLATE NOCASE LIMIT 50", arrayOf(key, "%$name%"))

    private val plays90 get() = (System.currentTimeMillis() - 90L * 86_400_000).toString()

    fun artists(limit: Int = 10_000): List<MArtist> =
        db.readableDatabase.rawQuery(
            """SELECT t.artist_key, MAX(t.main_artist), COUNT(*), COUNT(DISTINCT NULLIF(t.album_key,'')), MAX(t.art),
                 (SELECT COUNT(*) FROM music_plays p JOIN music_tracks u ON u.root_id=p.root_id AND u.doc_id=p.doc_id
                  WHERE u.artist_key=t.artist_key AND p.played_at>?)
               FROM music_tracks t WHERE t.artist_key<>'' GROUP BY t.artist_key
               ORDER BY 6 DESC, 3 DESC, 2 COLLATE NOCASE LIMIT $limit""",
            arrayOf(plays90),
        ).use { c ->
            val out = ArrayList<MArtist>(c.count)
            while (c.moveToNext()) out.add(MArtist(c.getString(0), c.getString(1), c.getInt(2), c.getInt(3), c.getString(4), c.getInt(5)))
            out
        }

    fun albums(artistKey: String? = null, limit: Int = 10_000, byName: Boolean = false): List<MAlbum> {
        val where = if (artistKey != null) "AND t.album_key IN (SELECT album_key FROM music_tracks WHERE artist_key=?)" else ""
        val args = if (artistKey != null) arrayOf(plays90, artistKey) else arrayOf(plays90)
        val order = if (byName) "2 COLLATE NOCASE" else if (artistKey != null) "5 DESC, 2 COLLATE NOCASE" else "8 DESC, 6 DESC, 2 COLLATE NOCASE"
        return db.readableDatabase.rawQuery(
            """SELECT t.album_key, MAX(t.album), MAX(t.album_artist), MAX(t.artist_key), MAX(t.year), COUNT(*), MAX(t.art),
                 (SELECT COUNT(*) FROM music_plays p JOIN music_tracks u ON u.root_id=p.root_id AND u.doc_id=p.doc_id
                  WHERE u.album_key=t.album_key AND p.played_at>?)
               FROM music_tracks t WHERE t.album_key<>'' $where GROUP BY t.album_key
               ORDER BY $order LIMIT $limit""",
            args,
        ).use { c ->
            val out = ArrayList<MAlbum>(c.count)
            while (c.moveToNext()) {
                out.add(MAlbum(c.getString(0), c.getString(1), c.getString(2), c.getString(3), c.getInt(4), c.getInt(5), c.getString(6), c.getInt(7)))
            }
            out
        }
    }

    /** Músicas tocadas por último (cada uma uma vez, mais recente primeiro). */
    fun recentTracks(limit: Int): List<MTrack> =
        tracks(
            """SELECT $cols FROM music_tracks t JOIN
                 (SELECT root_id, doc_id, MAX(played_at) AS at FROM music_plays GROUP BY root_id, doc_id) p
                 ON p.root_id=t.root_id AND p.doc_id=t.doc_id ORDER BY p.at DESC LIMIT $limit""",
        )

    /** Mais tocadas nos últimos 90 dias. */
    fun topTracks(limit: Int): List<MTrack> =
        tracks(
            """SELECT $cols FROM music_tracks t JOIN
                 (SELECT root_id, doc_id, COUNT(*) AS n FROM music_plays WHERE played_at>? GROUP BY root_id, doc_id) p
                 ON p.root_id=t.root_id AND p.doc_id=t.doc_id ORDER BY p.n DESC LIMIT $limit""",
            arrayOf(plays90),
        )

    /** Adicionadas por último (data do arquivo). */
    fun newestAlbums(limit: Int): List<MAlbum> {
        val keys = db.readableDatabase.rawQuery(
            "SELECT album_key FROM music_tracks WHERE album_key<>'' GROUP BY album_key ORDER BY MAX(modified) DESC LIMIT $limit", null,
        ).use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
        val all = albums().associateBy { it.key }
        return keys.mapNotNull { all[it] }
    }

    fun album(key: String): MAlbum? = albums().firstOrNull { it.key == key }
    fun artist(key: String): MArtist? = artists().firstOrNull { it.key == key }

    /** Busca na biblioteca: músicas, artistas e álbuns pelo nome. */
    fun search(q: String, limit: Int = 50): List<MTrack> {
        val like = "%" + q.trim() + "%"
        return tracks(
            "SELECT $cols FROM music_tracks t WHERE t.title LIKE ? OR t.artist LIKE ? OR t.album LIKE ? OR t.name LIKE ? ORDER BY t.title COLLATE NOCASE LIMIT $limit",
            arrayOf(like, like, like, like),
        )
    }

    fun recordPlay(rootId: Long, docId: String) {
        db.writableDatabase.insert("music_plays", null, ContentValues(3).apply {
            put("root_id", rootId)
            put("doc_id", docId)
            put("played_at", System.currentTimeMillis())
        })
    }

    /** Música renomeada (pelas tags): índice e histórico seguem o arquivo. */
    fun renamed(rootId: Long, oldDoc: String, newDoc: String, newName: String) {
        val w = db.writableDatabase
        w.update("music_tracks", ContentValues(2).apply { put("doc_id", newDoc); put("name", newName) },
            "root_id=? AND doc_id=?", arrayOf(rootId.toString(), oldDoc))
        w.update("music_plays", ContentValues(1).apply { put("doc_id", newDoc) },
            "root_id=? AND doc_id=?", arrayOf(rootId.toString(), oldDoc))
    }

    companion object {
        /** Chave de agrupamento: sem acentos, minúsculas, só letras e números. */
        fun keyOf(s: String) = normalizeName(s).replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
    }
}

/**
 * Lê as tags das músicas das pastas de leitura e guarda no [MusicIndex]: só as novas ou
 * alteradas (tamanho/data). Drive: as tags exigiriam baixar o arquivo; usa o nome
 * ("Artista - Música", o formato do renomear pelas tags). Uma varredura por vez.
 */
object MusicScanner {
    fun interface Listener {
        fun onScan(running: Boolean, done: Int, total: Int)
    }

    private val exec = Executors.newSingleThreadExecutor { r -> Thread(r, "index-music").apply { priority = Thread.MIN_PRIORITY } }
    private val main = Handler(Looper.getMainLooper())
    private val listeners = LinkedHashSet<Listener>()

    @Volatile var running = false
        private set
    @Volatile var done = 0
        private set
    @Volatile var total = 0
        private set
    private var lastScan = 0L

    fun addListener(l: Listener) = listeners.add(l)
    fun removeListener(l: Listener) = listeners.remove(l)

    private fun notify(running: Boolean) {
        val d = done
        val t = total
        main.post { listeners.toList().forEach { it.onScan(running, d, t) } }
    }

    /** Varre se a última foi há mais de [minGapMs] (0 = sempre). */
    fun start(ctx: Context, minGapMs: Long = 10 * 60_000L) {
        val app = ctx.applicationContext
        if (running || System.currentTimeMillis() - lastScan < minGapMs) return
        running = true
        done = 0
        total = 0
        notify(true)
        exec.execute {
            try {
                scan(app)
                runCatching { Genres.fillFromWeb(app) }.onFailure { Log.w(TAG, "gêneros em fonte pública", it) }
                Genres.refreshPlaylists(app)
                runCatching { FolderPlaylists.sync(app) }.onFailure { Log.w(TAG, "playlists das pastas", it) }
            } catch (e: Exception) {
                Log.w(TAG, "varredura de músicas", e)
            } finally {
                lastScan = System.currentTimeMillis()
                running = false
                notify(false)
            }
        }
    }

    private fun scan(ctx: Context) {
        val db = AppDb.get(ctx).writableDatabase
        val files = ArrayList<LibFile>()
        val keys = HashSet<String>()
        for (f in MusicStore(ctx).folders()) {
            for (lf in MusicLibrary.collectFiles(ctx, f.rootId, f.folderId, 30_000)) {
                if (keys.add("${lf.rootId}|${lf.item.id}")) files.add(lf)
            }
        }
        val known = HashMap<String, Pair<Long, Long>>()
        db.rawQuery("SELECT root_id, doc_id, size, modified FROM music_tracks", null).use { c ->
            while (c.moveToNext()) known["${c.getLong(0)}|${c.getString(1)}"] = c.getLong(2) to c.getLong(3)
        }
        // Fora das pastas de leitura (tirada, apagada, renomeada fora do Index): sai do índice.
        val gone = known.keys - keys
        if (gone.isNotEmpty()) {
            db.beginTransaction()
            try {
                for (k in gone) db.delete("music_tracks", "root_id=? AND doc_id=?", arrayOf(k.substringBefore('|'), k.substringAfter('|')))
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }
        val todo = files.filter { lf -> known["${lf.rootId}|${lf.item.id}"]?.let { it.first != lf.item.size || it.second != lf.item.modified } ?: true }
        total = todo.size
        notify(true)
        if (todo.isEmpty()) return dropMixedCovers(db)
        val resolver = MusicLibrary.Resolver(ctx)
        val artDir = File(ctx.filesDir, "music_art").apply { mkdirs() }
        val albumArt = HashMap<String, String>()
        db.rawQuery("SELECT album_key, MAX(art) FROM music_tracks WHERE art<>'' AND album_key<>'' GROUP BY album_key", null).use { c ->
            while (c.moveToNext()) albumArt[c.getString(0)] = c.getString(1)
        }
        val batch = ArrayList<ContentValues>()
        fun flush() {
            if (batch.isEmpty()) return
            db.beginTransaction()
            try {
                batch.forEach { db.insertWithOnConflict("music_tracks", null, it, android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE) }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
            batch.clear()
            notify(true)
        }
        for (lf in todo) {
            val tags = runCatching { readTags(ctx, resolver, lf) }.getOrNull() ?: Tags()
            val fromName = parseName(lf.item.name)
            val title = tags.title ?: fromName.second
            val artist = tags.artist ?: fromName.first ?: ""
            val main = TagRename.mainArtist(artist)
            val album = tags.album.orEmpty()
            val albumArtist = tags.albumArtist?.let { TagRename.mainArtist(it) }?.takeIf { it.isNotEmpty() } ?: main
            val albumKey = if (album.isEmpty()) "" else MusicIndex.keyOf(album) + "|" + MusicIndex.keyOf(albumArtist)
            var art = if (albumKey.isEmpty()) "" else albumArt[albumKey].orEmpty()
            if (art.isEmpty() && tags.picture != null) {
                val f = File(artDir, md5(albumKey.ifEmpty { "${lf.rootId}|${lf.item.id}" }) + ".jpg")
                if (savePicture(tags.picture, f)) {
                    art = f.path
                    if (albumKey.isNotEmpty()) albumArt[albumKey] = art
                }
            }
            val genres = Genres.fromTag(tags.genre)
            val (genreName, genreKeys) = Genres.columns(genres)
            batch.add(ContentValues(22).apply {
                put("genre", genreName)
                put("genre_keys", genreKeys)
                put("genre_src", if (genres.isEmpty()) 0 else 1)
                put("root_id", lf.rootId)
                put("doc_id", lf.item.id)
                put("name", lf.item.name)
                put("mime", lf.item.mime)
                put("size", lf.item.size)
                put("modified", lf.item.modified)
                put("title", title)
                put("artist", artist)
                put("main_artist", main)
                put("artist_key", MusicIndex.keyOf(main))
                put("album", album)
                put("album_artist", albumArtist)
                put("album_key", albumKey)
                put("year", tags.year)
                put("track_no", tags.track)
                put("disc_no", tags.disc)
                put("duration", tags.duration)
                put("art", art)
                put("folder_cover", lf.cover?.id.orEmpty())
            })
            done++
            if (batch.size >= 50) flush()
        }
        flush()
        // Faixas do mesmo álbum sem gênero na tag ficam com o das outras faixas do álbum.
        db.execSQL(
            """UPDATE music_tracks SET genre=(SELECT MAX(a.genre) FROM music_tracks a WHERE a.album_key=music_tracks.album_key AND a.genre_src=1),
                 genre_keys=(SELECT MAX(a.genre_keys) FROM music_tracks a WHERE a.album_key=music_tracks.album_key AND a.genre_src=1), genre_src=1
               WHERE genre_src<>1 AND album_key<>'' AND EXISTS(SELECT 1 FROM music_tracks a WHERE a.album_key=music_tracks.album_key AND a.genre_src=1)""",
        )
        // Faixas do mesmo álbum sem capa embutida ficam com a do álbum.
        db.execSQL(
            """UPDATE music_tracks SET art=(SELECT MAX(a.art) FROM music_tracks a WHERE a.album_key=music_tracks.album_key AND a.art<>'')
               WHERE art='' AND album_key<>'' AND EXISTS(SELECT 1 FROM music_tracks a WHERE a.album_key=music_tracks.album_key AND a.art<>'')""",
        )
        dropMixedCovers(db)
    }

    /**
     * A imagem da pasta (cover.jpg…) só vale para pasta de um álbum: numa pasta com músicas
     * de vários álbuns (ou de vários artistas sem álbum) ela seria a capa errada de todas.
     */
    private fun dropMixedCovers(db: android.database.sqlite.SQLiteDatabase) {
        db.execSQL(
            """UPDATE music_tracks SET folder_cover='' WHERE folder_cover<>'' AND (root_id || '|' || folder_cover) IN (
                 SELECT root_id || '|' || folder_cover FROM music_tracks WHERE folder_cover<>'' GROUP BY root_id, folder_cover
                 HAVING COUNT(DISTINCT NULLIF(album_key, '')) > 1 OR (MAX(album_key)='' AND COUNT(DISTINCT artist_key) > 1))""",
        )
    }

    /**
     * O player leu as tags da música tocando (inclusive do Drive, que a varredura não lê):
     * guarda a capa embutida e o álbum se o índice ainda não tem.
     */
    fun learn(ctx: Context, rootId: Long, docId: String, picture: ByteArray?, album: String?, albumArtist: String?) {
        val db = AppDb.get(ctx).writableDatabase
        val row = db.rawQuery("SELECT art, album, main_artist FROM music_tracks WHERE root_id=? AND doc_id=?", arrayOf(rootId.toString(), docId))
            .use { c -> if (c.moveToFirst()) Triple(c.getString(0), c.getString(1), c.getString(2)) else null } ?: return
        val cv = ContentValues()
        var albumKey = ""
        if (row.second.isEmpty() && !album.isNullOrBlank()) {
            val aa = albumArtist?.let { TagRename.mainArtist(it) }?.takeIf { it.isNotEmpty() } ?: row.third
            albumKey = MusicIndex.keyOf(album) + "|" + MusicIndex.keyOf(aa)
            cv.put("album", album.trim())
            cv.put("album_artist", aa)
            cv.put("album_key", albumKey)
        }
        if (row.first.isEmpty() && picture != null) {
            val f = File(File(ctx.filesDir, "music_art").apply { mkdirs() }, md5(albumKey.ifEmpty { "$rootId|$docId" }) + ".jpg")
            if (savePicture(picture, f)) cv.put("art", f.path)
        }
        if (cv.size() > 0) db.update("music_tracks", cv, "root_id=? AND doc_id=?", arrayOf(rootId.toString(), docId))
    }

    private class Tags(
        val title: String? = null, val artist: String? = null, val album: String? = null, val albumArtist: String? = null,
        val year: Int = 0, val track: Int = 0, val disc: Int = 0, val duration: Long = 0, val picture: ByteArray? = null,
        val genre: String? = null,
    )

    private fun readTags(ctx: Context, resolver: MusicLibrary.Resolver, lf: LibFile): Tags? {
        val uri = resolver.uriOf(lf.rootId, lf.item) ?: return null
        if (uri.authority?.endsWith(".stream") == true) return null // Drive: só o nome
        val r = MediaMetadataRetriever()
        try {
            if (uri.scheme == "file") {
                r.setDataSource(uri.path)
            } else {
                ctx.contentResolver.openFileDescriptor(uri, "r")?.use { r.setDataSource(it.fileDescriptor) } ?: return null
            }
            fun s(k: Int) = r.extractMetadata(k)?.trim()?.takeIf { it.isNotEmpty() }
            fun n(k: Int) = s(k)?.substringBefore('/')?.trim()?.toIntOrNull() ?: 0
            val year = (s(MediaMetadataRetriever.METADATA_KEY_YEAR) ?: s(MediaMetadataRetriever.METADATA_KEY_DATE))
                ?.take(4)?.toIntOrNull()?.takeIf { it in 1000..2999 } ?: 0
            return Tags(
                s(MediaMetadataRetriever.METADATA_KEY_TITLE),
                s(MediaMetadataRetriever.METADATA_KEY_ARTIST),
                s(MediaMetadataRetriever.METADATA_KEY_ALBUM),
                s(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST),
                year,
                n(MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER),
                n(MediaMetadataRetriever.METADATA_KEY_DISC_NUMBER),
                s(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L,
                r.embeddedPicture,
                s(MediaMetadataRetriever.METADATA_KEY_GENRE),
            )
        } finally {
            runCatching { r.release() }
        }
    }

    /** "Artista - Música (…)" → (artista, música); sem " - ": (null, nome sem extensão). */
    fun parseName(name: String): Pair<String?, String> {
        val base = name.substringBeforeLast('.').trim()
        val i = base.indexOf(" - ")
        return if (i > 0) base.substring(0, i).trim() to base.substring(i + 3).trim() else null to base
    }

    private fun savePicture(bytes: ByteArray, f: File): Boolean {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        if (o.outWidth <= 0) return false
        var s = 1
        while (maxOf(o.outWidth, o.outHeight) / (s * 2) >= 600) s *= 2
        val b = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = s }) ?: return false
        return try {
            f.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 88, it) }
            true
        } catch (e: Exception) {
            false
        } finally {
            b.recycle()
        }
    }

    fun md5(s: String): String =
        MessageDigest.getInstance("MD5").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    private const val TAG = "music"
}
