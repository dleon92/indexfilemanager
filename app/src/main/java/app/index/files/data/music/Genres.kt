package app.index.files.data.music

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import app.index.files.data.AppDb

/** Gênero da biblioteca: chave de agrupamento, nome mais usado, músicas e uma capa. */
class MGenre(val key: String, val name: String, val tracks: Int, val art: String)

/**
 * Gêneros das músicas das pastas de leitura: vêm da tag (ID3/Vorbis/MP4) e, sem tag, do
 * álbum ou do artista em fonte pública (Deezer). Playlists automáticas por gênero são
 * refeitas a cada varredura com as músicas atuais do gênero.
 */
object Genres {
    private const val TAG = "music"

    /** Gêneros do ID3v1 (a tag às vezes traz só o número, "(17)" ou "17"). */
    private val ID3 = listOf(
        "Blues", "Classic Rock", "Country", "Dance", "Disco", "Funk", "Grunge", "Hip-Hop", "Jazz", "Metal",
        "New Age", "Oldies", "Other", "Pop", "R&B", "Rap", "Reggae", "Rock", "Techno", "Industrial",
        "Alternative", "Ska", "Death Metal", "Pranks", "Soundtrack", "Euro-Techno", "Ambient", "Trip-Hop", "Vocal", "Jazz+Funk",
        "Fusion", "Trance", "Classical", "Instrumental", "Acid", "House", "Game", "Sound Clip", "Gospel", "Noise",
        "Alternative Rock", "Bass", "Soul", "Punk", "Space", "Meditative", "Instrumental Pop", "Instrumental Rock", "Ethnic", "Gothic",
        "Darkwave", "Techno-Industrial", "Electronic", "Pop-Folk", "Eurodance", "Dream", "Southern Rock", "Comedy", "Cult", "Gangsta",
        "Top 40", "Christian Rap", "Pop/Funk", "Jungle", "Native American", "Cabaret", "New Wave", "Psychedelic", "Rave", "Showtunes",
        "Trailer", "Lo-Fi", "Tribal", "Acid Punk", "Acid Jazz", "Polka", "Retro", "Musical", "Rock & Roll", "Hard Rock",
    )

    /** Grafias diferentes do mesmo gênero (pela chave). */
    private val ALIASES = mapOf(
        "hiphop" to "hip hop", "hip hop rap" to "hip hop", "rap hip hop" to "hip hop",
        "rnb" to "r b", "r n b" to "r b", "rhythm and blues" to "r b",
        "electronica" to "electronic", "eletronica" to "electronic", "electro" to "electronic", "eletronic" to "electronic",
        "alternativo" to "alternative", "classica" to "classical", "musica classica" to "classical",
        "trilha sonora" to "soundtrack", "ost" to "soundtrack", "sertanejo universitario" to "sertanejo",
        "rock and roll" to "rock n roll", "rock roll" to "rock n roll", "gospel e religioso" to "gospel", "musica religiosa" to "gospel",
    )

    /** Sem sentido como gênero (vira "sem gênero"). */
    private val IGNORE = setOf("", "other", "outros", "unknown", "desconhecido", "genre", "genero", "none", "misc", "various", "default")

    fun keyOf(name: String): String {
        val k = MusicIndex.keyOf(name)
        return ALIASES[k] ?: k
    }

    /** Lista de gêneros de uma tag ("Pop/Rock; Indie", "(17)", "Rock\u0000Pop"…). */
    fun fromTag(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        val out = LinkedHashMap<String, String>()
        for (part0 in raw.split(';', ',', '|', '/', '\u0000', '\\')) {
            var part = part0.trim()
            // "(17)", "17" ou "(17)Rock": número do ID3v1.
            val m = Regex("^\\((\\d{1,3})\\)(.*)$").find(part)
            if (m != null) part = m.groupValues[2].trim().ifEmpty { ID3.getOrNull(m.groupValues[1].toInt()).orEmpty() }
            else if (part.all { it.isDigit() } && part.isNotEmpty()) part = ID3.getOrNull(part.toInt()).orEmpty()
            val k = keyOf(part)
            if (k in IGNORE || k.length > 40) continue
            out.putIfAbsent(k, tidy(part))
        }
        return out.values.toList()
    }

    /** "rock alternativo" → "Rock alternativo"; mantém siglas e o que já vem com maiúsculas. */
    private fun tidy(s: String): String {
        val t = s.trim().replace(Regex("\\s+"), " ")
        return if (t == t.lowercase()) t.replaceFirstChar { it.titlecase() } else t
    }

    /** Colunas da música: nome para exibir ("Rock; Pop") e chaves (";rock;pop;"). */
    fun columns(names: List<String>): Pair<String, String> =
        names.joinToString("; ") to (if (names.isEmpty()) "" else names.joinToString(";", ";", ";") { keyOf(it) })

    // ---- Consultas ----

    /** Gêneros com quantas músicas cada um tem (mais músicas primeiro). Fora da main thread. */
    fun list(ctx: Context): List<MGenre> {
        class Acc(var n: Int = 0, var art: String = "") { val names = HashMap<String, Int>() }
        val acc = LinkedHashMap<String, Acc>()
        AppDb.get(ctx).readableDatabase.rawQuery("SELECT genre, art FROM music_tracks WHERE genre_keys<>''", null).use { c ->
            while (c.moveToNext()) {
                val art = c.getString(1)
                for (name in c.getString(0).split("; ")) {
                    if (name.isBlank()) continue
                    val a = acc.getOrPut(keyOf(name)) { Acc() }
                    a.n++
                    a.names[name] = (a.names[name] ?: 0) + 1
                    if (a.art.isEmpty() && art.isNotEmpty()) a.art = art
                }
            }
        }
        return acc.map { (k, a) -> MGenre(k, a.names.maxByOrNull { it.value }!!.key, a.n, a.art) }
            .sortedWith(compareByDescending<MGenre> { it.tracks }.thenBy { it.name.lowercase() })
    }

    // ---- Completar pela fonte pública ----

    /**
     * Músicas sem gênero na tag: o gênero do álbum (ou, sem álbum, o mais comum nos álbuns do
     * artista) no Deezer. Só nomes de álbum e de artista saem do aparelho; respostas em cache.
     * Chamado no fim da varredura (thread da varredura).
     */
    fun fillFromWeb(ctx: Context, max: Int = 400) {
        if (!MusicWeb.enabled(ctx)) return
        val db = AppDb.get(ctx).writableDatabase
        val albums = ArrayList<Triple<String, String, String>>() // album_key, album, artista
        db.rawQuery(
            "SELECT album_key, MAX(album), MAX(album_artist) FROM music_tracks WHERE genre_src<>1 AND genre_keys='' AND album_key<>'' GROUP BY album_key LIMIT $max",
            null,
        ).use { c -> while (c.moveToNext()) albums.add(Triple(c.getString(0), c.getString(1), c.getString(2))) }
        var asked = 0
        for ((key, album, artist) in albums) {
            val g = runCatching { MusicWeb.albumGenre(ctx, artist, album) }.getOrNull() ?: continue
            asked++
            set(db, "album_key=? AND genre_src<>1", arrayOf(key), g)
        }
        val artists = ArrayList<Pair<String, String>>()
        db.rawQuery(
            "SELECT artist_key, MAX(main_artist) FROM music_tracks WHERE genre_src<>1 AND genre_keys='' AND artist_key<>'' GROUP BY artist_key LIMIT ${(max - asked).coerceAtLeast(0)}",
            null,
        ).use { c -> while (c.moveToNext()) artists.add(c.getString(0) to c.getString(1)) }
        for ((key, name) in artists) {
            val g = runCatching { MusicWeb.artistGenre(ctx, name) }.getOrNull() ?: continue
            set(db, "artist_key=? AND genre_src<>1 AND genre_keys=''", arrayOf(key), g)
        }
    }

    private fun set(db: SQLiteDatabase, where: String, args: Array<String>, genre: String) {
        val (name, keys) = columns(listOf(genre))
        db.update("music_tracks", ContentValues(3).apply {
            put("genre", name)
            put("genre_keys", keys)
            put("genre_src", 2)
        }, where, args)
    }

    // ---- Playlists automáticas ----

    /**
     * Cria (ou reaproveita) uma playlist automática para cada gênero e enche com as músicas
     * dele. Devolve quantas foram criadas agora. Fora da main thread.
     */
    fun createPlaylists(ctx: Context, genres: List<MGenre>): Int {
        val db = AppDb.get(ctx).writableDatabase
        var created = 0
        for (g in genres) {
            val existing = db.rawQuery("SELECT id FROM playlists WHERE auto_genre=?", arrayOf(g.key)).use { if (it.moveToFirst()) it.getLong(0) else -1L }
            val id = if (existing >= 0) existing else db.insert("playlists", null, ContentValues(3).apply {
                put("name", g.name)
                put("created", System.currentTimeMillis())
                put("auto_genre", g.key)
            }).also { created++ }
            if (id >= 0) fill(ctx, id, g.key)
        }
        return created
    }

    /** Refaz todas as playlists automáticas (fim da varredura: músicas novas, tiradas ou com outro gênero). */
    fun refreshPlaylists(ctx: Context) {
        val db = AppDb.get(ctx).writableDatabase
        val autos = db.rawQuery("SELECT id, auto_genre FROM playlists WHERE auto_genre<>'' AND auto_genre NOT LIKE '${FolderPlaylists.PREFIX}%'", null).use { c ->
            buildList { while (c.moveToNext()) add(c.getLong(0) to c.getString(1)) }
        }
        for ((id, key) in autos) runCatching { fill(ctx, id, key) }.onFailure { Log.w(TAG, "playlist automática", it) }
    }

    /** Transforma em playlist comum (não é mais refeita a cada varredura). */
    fun detach(ctx: Context, playlistId: Long) {
        // Playlist de pasta solta: a subpasta não ganha outra automática.
        AppDb.get(ctx).readableDatabase.rawQuery("SELECT auto_genre FROM playlists WHERE id=?", arrayOf(playlistId.toString()))
            .use { if (it.moveToFirst()) FolderPlaylists.dismiss(ctx, it.getString(0)) }
        AppDb.get(ctx).writableDatabase.update("playlists", ContentValues(1).apply { put("auto_genre", "") }, "id=?", arrayOf(playlistId.toString()))
    }

    private fun fill(ctx: Context, playlistId: Long, key: String) {
        val tracks = MusicIndex(ctx).genreTracks(key)
        val w = AppDb.get(ctx).writableDatabase
        w.beginTransaction()
        try {
            w.delete("playlist_tracks", "playlist_id=?", arrayOf(playlistId.toString()))
            tracks.forEachIndexed { i, t ->
                w.insert("playlist_tracks", null, ContentValues(7).apply {
                    put("playlist_id", playlistId)
                    put("pos", i)
                    put("root_id", t.rootId)
                    put("doc_id", t.docId)
                    put("name", t.name)
                    put("mime", t.mime)
                    put("size", t.size)
                })
            }
            w.setTransactionSuccessful()
        } finally {
            w.endTransaction()
        }
    }
}
