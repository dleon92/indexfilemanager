package app.index.files.data.subs

import android.content.Context
import android.os.ParcelFileDescriptor
import app.index.files.data.Prefs
import org.json.JSONObject
import java.io.FileInputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

/**
 * Busca e baixa legendas no OpenSubtitles.com (API REST v1) com a chave que o usuário colou nas
 * Configurações. Só roda quando o usuário toca em "Buscar legenda": envia o nome do vídeo (sem a
 * extensão) e, se o arquivo estiver no aparelho, o "hash" do OpenSubtitles (tamanho + 64 KB do
 * começo e do fim), que acha legendas feitas para aquela versão exata do vídeo.
 * Tudo bloqueante: fora da main thread.
 */
object OpenSubtitles {
    private const val API = "https://api.opensubtitles.com/api/v1"

    /** Idiomas da busca padrão (o diálogo oferece "todos os idiomas"). */
    const val DEFAULT_LANGS = "en,es,pt-br,pt-pt"

    class Result(
        val fileId: Long,
        /** Código como vem da API: "pt-BR", "pt-PT", "en"... */
        val language: String,
        val release: String,
        val downloads: Int,
        /** Feita para este arquivo (mesmo hash). */
        val exact: Boolean,
        val hearingImpaired: Boolean,
        val machine: Boolean,
    )

    /** Chave recusada pelo serviço. */
    class BadKey : IOException("bad key")

    /** Limite de downloads do dia acabou; [resetIn] = texto da API ("23 hours"...) se houver. */
    class Quota(val resetIn: String) : IOException("quota")

    class Downloaded(val bytes: ByteArray, val remaining: Int)

    fun hasKey(ctx: Context) = Prefs.get(ctx).openSubtitlesKey.isNotEmpty()

    /**
     * Busca pelo nome (e pelo hash, se houver). Ordem: feitas para este arquivo primeiro, depois
     * português do Brasil, português, inglês e os outros; dentro de cada grupo, as mais baixadas.
     */
    fun search(ctx: Context, name: String, hash: String?, langs: String?): List<Result> {
        val params = sortedMapOf<String, String>()
        params["query"] = name.lowercase(Locale.ROOT)
        if (hash != null) params["moviehash"] = hash
        if (langs != null) params["languages"] = langs
        val qs = params.entries.joinToString("&") { (k, v) -> k + "=" + URLEncoder.encode(v, "UTF-8").replace("+", "%20") }
        val json = call(ctx, "GET", "$API/subtitles?$qs", null)
        val data = json.optJSONArray("data") ?: return emptyList()
        val out = ArrayList<Result>()
        for (i in 0 until data.length()) {
            val a = data.optJSONObject(i)?.optJSONObject("attributes") ?: continue
            val file = a.optJSONArray("files")?.optJSONObject(0) ?: continue
            val id = file.optLong("file_id", -1)
            if (id < 0) continue
            out.add(
                Result(
                    id, a.optString("language"), a.optString("release").ifEmpty { file.optString("file_name") },
                    a.optInt("download_count"), a.optBoolean("moviehash_match"),
                    a.optBoolean("hearing_impaired"), a.optBoolean("machine_translated") || a.optBoolean("ai_translated"),
                ),
            )
        }
        return out.sortedWith(compareBy<Result>({ !it.exact }, { langRank(it.language) }, { it.machine }, { -it.downloads }))
    }

    private fun langRank(l: String) = when (l.lowercase(Locale.ROOT)) {
        "pt-br" -> 0
        "pt-pt", "pt" -> 1
        "en" -> 2
        else -> 3
    }

    /** Pede o link (conta no limite diário) e baixa o .srt. */
    fun download(ctx: Context, fileId: Long): Downloaded {
        val body = JSONObject().put("file_id", fileId).put("sub_format", "srt").toString()
        val json = call(ctx, "POST", "$API/download", body)
        val link = json.optString("link").ifEmpty { throw IOException("no link") }
        val c = (URL(link).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 20_000
            setRequestProperty("User-Agent", ua(ctx))
        }
        try {
            if (c.responseCode != 200) throw IOException("http ${c.responseCode}")
            val bytes = c.inputStream.use { it.readBytes() }
            if (bytes.isEmpty()) throw IOException("empty")
            return Downloaded(bytes, json.optInt("remaining", -1))
        } finally {
            c.disconnect()
        }
    }

    /** Hash do OpenSubtitles: tamanho + soma (64 bits, little-endian) dos primeiros e últimos 64 KB. */
    fun hash(fd: ParcelFileDescriptor, size: Long): String? {
        val chunk = 65536L
        if (size < chunk * 2) return null
        return FileInputStream(fd.fileDescriptor).channel.use { ch ->
            var h = size
            for (start in longArrayOf(0, size - chunk)) {
                val buf = ByteBuffer.allocate(chunk.toInt()).order(ByteOrder.LITTLE_ENDIAN)
                var pos = start
                while (buf.hasRemaining()) {
                    val n = ch.read(buf, pos)
                    if (n <= 0) return@use null
                    pos += n
                }
                buf.flip()
                val longs = buf.asLongBuffer()
                while (longs.hasRemaining()) h += longs.get()
            }
            String.format(Locale.ROOT, "%016x", h)
        }
    }

    private fun ua(ctx: Context): String {
        val v = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: "1"
        // Mesmo nome do "API consumer" criado no OpenSubtitles.
        return "IndexFileManager v$v"
    }

    private fun call(ctx: Context, method: String, url: String, body: String?): JSONObject {
        val key = Prefs.get(ctx).openSubtitlesKey
        if (key.isEmpty()) throw BadKey()
        val c = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 10_000
            readTimeout = 20_000
            instanceFollowRedirects = true
            setRequestProperty("Api-Key", key)
            setRequestProperty("User-Agent", ua(ctx))
            setRequestProperty("Accept", "application/json")
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
        }
        try {
            if (body != null) c.outputStream.use { it.write(body.toByteArray()) }
            val code = c.responseCode
            val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            val json = runCatching { JSONObject(text) }.getOrElse { JSONObject() }
            when {
                code == 401 || code == 403 -> throw BadKey()
                code == 406 || code == 429 -> throw Quota(json.optString("reset_time"))
                code !in 200..299 -> throw IOException("http $code")
            }
            return json
        } finally {
            c.disconnect()
        }
    }
}
