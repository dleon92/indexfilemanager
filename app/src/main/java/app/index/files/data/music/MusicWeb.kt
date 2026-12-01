package app.index.files.data.music

import app.index.files.data.dl.Transfers
import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import app.index.files.data.AppDb
import app.index.files.data.Prefs
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Artista visto em fonte pública (Deezer): parecidos e mais tocados. */
class WebArtist(val name: String, val image: String)
class WebTop(val title: String, val album: String)

/** O que se achou de um artista em fontes públicas. */
class ArtistWeb(
    val found: Boolean,
    /** Foto (arquivo no app) ou "". */
    val image: String,
    val deezerId: Long,
    val bio: String,
    val bioUrl: String,
    val top: List<WebTop>,
    val related: List<WebArtist>,
    val deep: Boolean,
)

/**
 * Dados de fontes públicas para a página de músicas: fotos de artistas, capas que faltam,
 * mais tocadas e artistas parecidos (API pública do Deezer) e o resumo do artista (Wikipédia
 * em português). Só nomes de artista e de álbum saem do aparelho. Respostas ficam no banco
 * (30 dias; "não achou", 7 dias) e as imagens em arquivos do app. Fora da main thread.
 */
object MusicWeb {
    private const val UA = "IndexFileManager/0.30 (Android)"
    private const val TTL = 30L * 86_400_000
    private const val TTL_MISS = 7L * 86_400_000
    private val MUSIC_WORDS = Regex(
        "cantor|cantora|banda|músic|music|rapper|compositor|compositora|grupo|DJ|dupla|cantautor|instrumentista|" +
            "sertanej|funk|rock|pop|samba|pagode|forró|MC |álbum|singer|duo|trio|orquestra|vocalista|produtor musical",
        RegexOption.IGNORE_CASE,
    )

    fun enabled(ctx: Context) = Prefs.get(ctx).musicWeb

    private fun dir(ctx: Context) = File(ctx.filesDir, "music_web").apply { mkdirs() }

    // ---- Cache ----

    private fun cached(ctx: Context, key: String): JSONObject? =
        AppDb.get(ctx).readableDatabase.rawQuery("SELECT data, fetched_at FROM music_web WHERE key=?", arrayOf(key)).use { c ->
            if (!c.moveToFirst()) return null
            val o = runCatching { JSONObject(c.getString(0)) }.getOrNull() ?: return null
            val age = System.currentTimeMillis() - c.getLong(1)
            if (age > (if (o.optBoolean("found")) TTL else TTL_MISS)) null else o
        }

    private fun save(ctx: Context, key: String, o: JSONObject) {
        AppDb.get(ctx).writableDatabase.insertWithOnConflict("music_web", null, ContentValues(3).apply {
            put("key", key)
            put("data", o.toString())
            put("fetched_at", System.currentTimeMillis())
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }

    /** Só o que já está salvo (sem rede): a tela desenha na hora e busca o resto depois. */
    fun cachedArtist(ctx: Context, name: String): ArtistWeb? = cached(ctx, "artist:" + MusicIndex.keyOf(name))?.let(::toArtist)

    // ---- Artista ----

    /** Foto do artista (e, com [deep], resumo, mais tocadas e parecidos). Null = desligado ou sem rede. */
    fun artist(ctx: Context, name: String, deep: Boolean): ArtistWeb? {
        if (name.isBlank()) return null
        val key = "artist:" + MusicIndex.keyOf(name)
        cached(ctx, key)?.let { if (!deep || it.optBoolean("deep") || !it.optBoolean("found")) return toArtist(it) }
        if (!enabled(ctx)) return null
        return try {
            val o = cached(ctx, key) ?: fetchArtist(ctx, name)
            if (deep && o.optBoolean("found") && !o.optBoolean("deep")) fetchDeep(ctx, name, o)
            save(ctx, key, o)
            toArtist(o)
        } catch (e: Exception) {
            Log.w(TAG, "artista em fonte pública", e)
            null
        }
    }

    private fun fetchArtist(ctx: Context, name: String): JSONObject {
        val o = JSONObject().put("found", false)
        val data = get("https://api.deezer.com/search/artist?limit=5&q=" + enc(name))?.optJSONArray("data") ?: return o
        val want = MusicIndex.keyOf(name)
        var pick: JSONObject? = null
        for (i in 0 until data.length()) {
            val a = data.getJSONObject(i)
            if (MusicIndex.keyOf(a.optString("name")) == want) {
                pick = a
                break
            }
        }
        if (pick == null) return o
        o.put("found", true).put("id", pick.optLong("id"))
        val img = pick.optString("picture_xl").ifEmpty { pick.optString("picture_big") }
        // Sem foto o Deezer devolve um avatar genérico (".../artist//...").
        if (img.isNotEmpty() && !img.contains("/artist//")) o.put("image", download(ctx, img) ?: "")
        return o
    }

    private fun fetchDeep(ctx: Context, name: String, o: JSONObject) {
        val id = o.optLong("id")
        if (id > 0) {
            get("https://api.deezer.com/artist/$id/top?limit=10")?.optJSONArray("data")?.let { d ->
                val top = JSONArray()
                for (i in 0 until d.length()) {
                    val t = d.getJSONObject(i)
                    top.put(JSONObject().put("title", t.optString("title")).put("album", t.optJSONObject("album")?.optString("title").orEmpty()))
                }
                o.put("top", top)
            }
            get("https://api.deezer.com/artist/$id/related?limit=15")?.optJSONArray("data")?.let { d ->
                val rel = JSONArray()
                for (i in 0 until d.length()) {
                    val a = d.getJSONObject(i)
                    rel.put(JSONObject().put("name", a.optString("name")).put("image", a.optString("picture_medium")))
                }
                o.put("related", rel)
            }
        }
        wikipedia(name)?.let { (bio, url) -> o.put("bio", bio).put("bioUrl", url) }
        o.put("deep", true)
    }

    /** Resumo da Wikipédia em português, só se o artigo for de música (evita homônimos). */
    private fun wikipedia(name: String): Pair<String, String>? {
        val res = get("https://pt.wikipedia.org/w/api.php?action=query&list=search&srlimit=4&format=json&srsearch=" + enc(name))
            ?.optJSONObject("query")?.optJSONArray("search") ?: return null
        val want = MusicIndex.keyOf(name)
        for (i in 0 until res.length()) {
            val title = res.getJSONObject(i).optString("title")
            if (!MusicIndex.keyOf(title).startsWith(want)) continue
            val s = get("https://pt.wikipedia.org/api/rest_v1/page/summary/" + enc(title.replace(' ', '_')).replace("+", "%20")) ?: continue
            if (s.optString("type") != "standard") continue
            val extract = s.optString("extract")
            if (extract.length < 40 || !MUSIC_WORDS.containsMatchIn(extract)) continue
            val url = s.optJSONObject("content_urls")?.optJSONObject("mobile")?.optString("page").orEmpty()
            return extract to url
        }
        return null
    }

    private fun toArtist(o: JSONObject): ArtistWeb {
        val top = o.optJSONArray("top")?.let { a -> (0 until a.length()).map { WebTop(a.getJSONObject(it).optString("title"), a.getJSONObject(it).optString("album")) } }.orEmpty()
        val rel = o.optJSONArray("related")?.let { a -> (0 until a.length()).map { WebArtist(a.getJSONObject(it).optString("name"), a.getJSONObject(it).optString("image")) } }.orEmpty()
        return ArtistWeb(
            o.optBoolean("found"), o.optString("image"), o.optLong("id"), o.optString("bio"), o.optString("bioUrl"),
            top, rel, o.optBoolean("deep"),
        )
    }

    // ---- Álbum ----

    /** Capa de um álbum sem capa embutida (arquivo no app), ou null. */
    fun albumCover(ctx: Context, artist: String, album: String): String? =
        albumInfo(ctx, artist, album)?.optString("image")?.ifEmpty { null }

    /** Gênero do álbum no Deezer (nome em português), ou null. */
    fun albumGenre(ctx: Context, artist: String, album: String): String? =
        albumInfo(ctx, artist, album)?.optString("genre")?.ifEmpty { null }

    /**
     * Álbum no Deezer: capa e gênero. A busca avançada (artist:"" album:"") não responde mais;
     * busca por "artista álbum" e confere o título e o artista do resultado.
     */
    private fun albumInfo(ctx: Context, artist: String, album: String): JSONObject? {
        if (album.isBlank()) return null
        val key = "alb:" + MusicIndex.keyOf(album) + "|" + MusicIndex.keyOf(artist)
        cached(ctx, key)?.let { return it }
        if (!enabled(ctx)) return null
        return try {
            val o = JSONObject().put("found", false)
            val d = get("https://api.deezer.com/search/album?limit=8&q=" + enc("$artist $album".trim()))?.optJSONArray("data")
                ?: return null // sem rede: não guarda "não achou"
            val want = MusicIndex.keyOf(album)
            val who = MusicIndex.keyOf(artist)
            var pick: JSONObject? = null
            for (i in 0 until d.length()) {
                val x = d.getJSONObject(i)
                val t = MusicIndex.keyOf(x.optString("title"))
                if (!(t.startsWith(want.take(12)) || want.startsWith(t.take(12)))) continue
                val by = MusicIndex.keyOf(x.optJSONObject("artist")?.optString("name").orEmpty())
                if (who.isNotEmpty() && by.isNotEmpty() && !by.contains(who) && !who.contains(by)) continue
                pick = x
                break
            }
            if (pick != null) {
                o.put("found", true)
                val img = pick.optString("cover_xl").ifEmpty { pick.optString("cover_big") }
                if (img.isNotEmpty()) download(ctx, img)?.let { o.put("image", it) }
                genreName(ctx, pick.optInt("genre_id", -1))?.let { o.put("genre", it) }
            }
            save(ctx, key, o)
            o
        } catch (e: Exception) {
            Log.w(TAG, "álbum em fonte pública", e)
            null
        }
    }

    /** Capa do álbum de uma música, achada pelo artista e título (sem álbum nas tags), ou null. */
    fun trackCover(ctx: Context, artist: String, title: String): String? =
        trackInfo(ctx, artist, title)?.optString("image")?.ifEmpty { null }

    /** "Música (1998 Remastered Version) [Live]" → "Música". */
    private fun bareTitle(s: String) = s.replace(Regex("\\s*[(\\[].*?[)\\]]"), "").substringBefore(" - ").trim()

    /** Música no Deezer (busca "artista título", confere título e artista): capa e álbum. */
    private fun trackInfo(ctx: Context, artist: String, title: String): JSONObject? {
        val want = MusicIndex.keyOf(bareTitle(title)).ifEmpty { MusicIndex.keyOf(title) }
        if (want.isEmpty() || artist.isBlank()) return null
        val key = "trk:" + want + "|" + MusicIndex.keyOf(artist)
        cached(ctx, key)?.let { return it }
        if (!enabled(ctx)) return null
        return try {
            val o = JSONObject().put("found", false)
            val d = get("https://api.deezer.com/search/track?limit=10&q=" + enc("$artist ${bareTitle(title)}".trim()))?.optJSONArray("data")
                ?: return null // sem rede: não guarda "não achou"
            val who = MusicIndex.keyOf(artist)
            var pick: JSONObject? = null
            for (i in 0 until d.length()) {
                val x = d.getJSONObject(i)
                val t = MusicIndex.keyOf(bareTitle(x.optString("title_short").ifEmpty { x.optString("title") }))
                if (t.isEmpty() || !(t.startsWith(want.take(12)) || want.startsWith(t.take(12)))) continue
                val by = MusicIndex.keyOf(x.optJSONObject("artist")?.optString("name").orEmpty())
                if (by.isNotEmpty() && !by.contains(who) && !who.contains(by)) continue
                pick = x
                break
            }
            val alb = pick?.optJSONObject("album")
            if (alb != null) {
                o.put("found", true).put("album", alb.optString("title"))
                val img = alb.optString("cover_xl").ifEmpty { alb.optString("cover_big") }
                if (img.isNotEmpty()) download(ctx, img)?.let { o.put("image", it) }
            }
            save(ctx, key, o)
            o
        } catch (e: Exception) {
            Log.w(TAG, "música em fonte pública", e)
            null
        }
    }

    /** Gênero mais comum nos álbuns do artista no Deezer (para músicas sem álbum). */
    fun artistGenre(ctx: Context, name: String): String? {
        if (name.isBlank()) return null
        val key = "agenre:" + MusicIndex.keyOf(name)
        cached(ctx, key)?.let { return it.optString("genre").ifEmpty { null } }
        if (!enabled(ctx)) return null
        val id = (cached(ctx, "artist:" + MusicIndex.keyOf(name)) ?: runCatching { fetchArtist(ctx, name) }.getOrNull())
            ?.optLong("id") ?: 0L
        val o = JSONObject().put("found", false)
        if (id > 0) {
            val d = get("https://api.deezer.com/artist/$id/albums?limit=25")?.optJSONArray("data") ?: return null
            val count = HashMap<Int, Int>()
            for (i in 0 until d.length()) d.getJSONObject(i).optInt("genre_id", -1).takeIf { it > 0 }?.let { count[it] = (count[it] ?: 0) + 1 }
            count.maxByOrNull { it.value }?.key?.let { g -> genreName(ctx, g)?.let { o.put("found", true).put("genre", it) } }
        }
        save(ctx, key, o)
        return o.optString("genre").ifEmpty { null }
    }

    /** Nome do gênero do Deezer pelo id (lista inteira em cache; subgêneros um a um). */
    private fun genreName(ctx: Context, id: Int): String? {
        if (id <= 0) return null
        val list = cached(ctx, "genres") ?: run {
            val d = get("https://api.deezer.com/genre")?.optJSONArray("data") ?: return null
            val o = JSONObject().put("found", true)
            for (i in 0 until d.length()) d.getJSONObject(i).let { g -> o.put(g.optInt("id").toString(), g.optString("name")) }
            save(ctx, "genres", o)
            o
        }
        list.optString(id.toString()).ifEmpty { null }?.let { return it }
        val name = get("https://api.deezer.com/genre/$id")?.optString("name")?.ifEmpty { null } ?: return null
        list.put(id.toString(), name)
        save(ctx, "genres", list)
        return name
    }

    // ---- Rede ----

    /** Baixa uma imagem para os arquivos do app (uma vez por endereço). */
    fun download(ctx: Context, url: String): String? {
        if (!url.startsWith("https://")) return null
        val f = File(dir(ctx), MusicScanner.md5(url) + ".jpg")
        if (f.length() > 0) return f.path
        if (!enabled(ctx)) return null
        val c = open(url) ?: return null
        return try {
            if (c.responseCode != 200) return null
            val tmp = File(f.path + ".part")
            // Capa ou foto (cache): aparece no gerenciador de downloads enquanto baixa.
            Transfers.track(Transfers.COVER, "") { t ->
                c.inputStream.use { inp -> tmp.outputStream().use { t.count(inp).copyTo(it) } }
            }
            if (tmp.length() == 0L || !tmp.renameTo(f)) {
                tmp.delete()
                null
            } else {
                f.path
            }
        } catch (e: Exception) {
            null
        } finally {
            c.disconnect()
        }
    }

    private fun get(url: String): JSONObject? {
        val c = open(url) ?: return null
        return try {
            if (c.responseCode != 200) return null
            val text = c.inputStream.bufferedReader().use { it.readText() }
            JSONObject(text).takeIf { !it.has("error") }
        } catch (e: Exception) {
            null
        } finally {
            c.disconnect()
        }
    }

    private fun open(url: String): HttpURLConnection? = runCatching {
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8000
            readTimeout = 10000
            setRequestProperty("User-Agent", UA)
            setRequestProperty("Accept-Language", "pt-BR,pt;q=0.9")
        }
    }.getOrNull()

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    /** Apaga tudo o que veio de fontes públicas (configurações). */
    fun clear(ctx: Context) {
        AppDb.get(ctx).writableDatabase.delete("music_web", null, null)
        dir(ctx).deleteRecursively()
    }

    private const val TAG = "music"
}
