package app.index.files.data.dl

import android.util.Log
import android.webkit.MimeTypeMap
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.nio.ByteBuffer
import java.util.Collections
import java.util.concurrent.atomic.AtomicLong

/**
 * Download por link (http/https) em várias partes ao mesmo tempo, quando o servidor aceita
 * pedir trechos (Range): cada parte grava no seu lugar do arquivo. Pausa e continua de onde
 * parou (as partes ficam no banco). Servidor sem Range: uma parte só, que recomeça do zero.
 */
class HttpGet(private val store: DlStore, private val dl: Dl, private val dir: File) {

    class Probe(val url: String, val size: Long, val ranges: Boolean, val name: String, val mime: String)

    /** Resultado: arquivo pronto, pausado (parado de fora) ou erro (exceção). */
    class Done(val file: File, val mime: String)

    @Volatile private var stopped = false
    private val conns = Collections.synchronizedSet(HashSet<HttpURLConnection>())
    private val total = AtomicLong(0)
    @Volatile var size = -1L
        private set

    val downloaded get() = total.get()

    /** Para agora (pausa ou remoção): fecha as conexões abertas. */
    fun stop() {
        stopped = true
        synchronized(conns) { conns.toList() }.forEach { runCatching { it.disconnect() } }
    }

    /** Baixa; null = parado por [stop]. */
    fun run(onName: (String, Long, String) -> Unit): Done? {
        val p = probe(dl.src)
        size = p.size
        val name = dl.name.ifEmpty { p.name }
        onName(name, p.size, p.mime)
        dir.mkdirs()
        val part = File(dir, safe(name) + ".part")
        var parts = store.parts(dl.id)
        val canSplit = p.ranges && p.size > 0
        if (!canSplit || parts.isEmpty() || parts.last().end != p.size - 1 || !part.exists()) {
            // Começo (ou o servidor mudou / sem Range): arquivo novo e partes novas.
            part.delete()
            val n = if (canSplit) dl.parts.coerceIn(1, 16).coerceAtMost(((p.size / (512 * 1024)).toInt()).coerceAtLeast(1)) else 1
            parts = if (canSplit) {
                val chunk = p.size / n
                (0 until n).map { i -> DlPart(i, i * chunk, if (i == n - 1) p.size - 1 else (i + 1) * chunk - 1, 0) }
            } else {
                listOf(DlPart(0, 0, -1, 0))
            }
            store.saveParts(dl.id, parts)
        }
        total.set(parts.sumOf { it.done })
        RandomAccessFile(part, "rw").use { raf ->
            if (canSplit && raf.length() != p.size) raf.setLength(p.size)
            val ch = raf.channel
            val errors = Collections.synchronizedList(ArrayList<Throwable>())
            val threads = parts.filter { it.end < 0 || it.start + it.done <= it.end }.map { pt ->
                Thread({
                    try {
                        fetchPart(p.url, pt, canSplit) { buf, at -> ch.write(buf, at) }
                    } catch (e: Throwable) {
                        if (!stopped) errors.add(e)
                    }
                }, "dl-${dl.id}-${pt.idx}").apply { start() }
            }
            var last = 0L
            while (threads.any { it.isAlive }) {
                threads.firstOrNull { it.isAlive }?.join(700)
                val now = System.currentTimeMillis()
                if (now - last > 2000) {
                    last = now
                    store.saveParts(dl.id, parts)
                }
                // Uma parte falhou de vez: para as outras (o erro vai para a tela).
                if (errors.isNotEmpty() && !stopped) stop()
            }
            store.saveParts(dl.id, parts)
            ch.force(false)
            if (errors.isNotEmpty()) throw errors.first()
            if (stopped) return null
        }
        if (canSplit && total.get() < p.size) throw IOException("download incompleto")
        val out = unique(File(dir, safe(name)))
        if (!part.renameTo(out)) throw IOException("não foi possível finalizar o arquivo")
        store.clearParts(dl.id)
        return Done(out, p.mime)
    }

    /** Baixa um trecho com até 6 tentativas (rede que cai no meio volta de onde parou). */
    private fun fetchPart(url: String, pt: DlPart, ranged: Boolean, write: (ByteBuffer, Long) -> Unit) {
        var tries = 0
        while (!stopped) {
            try {
                val from = pt.start + pt.done
                if (ranged && from > pt.end) return
                val c = open(url, if (ranged) "bytes=$from-${pt.end}" else if (pt.done > 0) "bytes=$from-" else null)
                conns.add(c)
                try {
                    val code = c.responseCode
                    if (code !in 200..299) throw HttpError(code)
                    if (!ranged && pt.done > 0 && code != 206) {
                        // Não deu para continuar: recomeça.
                        total.addAndGet(-pt.done)
                        pt.done = 0
                    }
                    c.inputStream.use { input ->
                        val arr = ByteArray(64 * 1024)
                        while (!stopped) {
                            val left = if (ranged) pt.end - (pt.start + pt.done) + 1 else Long.MAX_VALUE
                            if (left <= 0) break
                            val n = input.read(arr, 0, minOf(arr.size.toLong(), left).toInt())
                            if (n < 0) break
                            write(ByteBuffer.wrap(arr, 0, n), pt.start + pt.done)
                            pt.done += n
                            total.addAndGet(n.toLong())
                        }
                    }
                } finally {
                    conns.remove(c)
                    c.disconnect()
                }
                if (stopped) return
                if (!ranged || pt.start + pt.done > pt.end) return
                throw IOException("conexão fechou antes do fim")
            } catch (e: HttpError) {
                if (e.code in 400..499 && e.code != 408 && e.code != 429) throw e
                if (++tries > 6 || stopped) throw e
                Thread.sleep(1000L shl minOf(tries, 4))
            } catch (e: IOException) {
                if (stopped) return
                if (++tries > 6) throw e
                Log.i("Index", "download: tentando de novo (${e.javaClass.simpleName})")
                Thread.sleep(1000L shl minOf(tries, 4))
            }
        }
    }

    class HttpError(val code: Int) : IOException("o servidor respondeu $code")

    companion object {
        private const val UA = "Mozilla/5.0 (Linux; Android) IndexDownloads/1.0"

        /** Conexão seguindo redirecionamentos (inclusive http → https). */
        fun open(url: String, range: String?): HttpURLConnection {
            var u = url
            repeat(8) {
                val c = URL(u).openConnection() as HttpURLConnection
                c.instanceFollowRedirects = false
                c.connectTimeout = 20_000
                c.readTimeout = 30_000
                c.setRequestProperty("User-Agent", UA)
                c.setRequestProperty("Accept-Encoding", "identity")
                if (range != null) c.setRequestProperty("Range", range)
                val code = c.responseCode
                if (code in 300..399 && code != 304) {
                    val loc = c.getHeaderField("Location") ?: return c
                    c.disconnect()
                    u = URL(URL(u), loc).toString()
                } else {
                    return c
                }
            }
            throw IOException("redirecionamentos demais")
        }

        /** Tamanho, se aceita partes, nome e tipo (pede só o 1º byte). */
        fun probe(url: String): Probe {
            val c = open(url, "bytes=0-0")
            try {
                val code = c.responseCode
                if (code !in 200..299) throw HttpError(code)
                val finalUrl = c.url.toString()
                val ranges = code == 206
                val size = if (ranges) {
                    c.getHeaderField("Content-Range")?.substringAfter('/')?.trim()?.toLongOrNull() ?: -1L
                } else {
                    c.contentLengthLong
                }
                val mime = c.contentType?.substringBefore(';')?.trim()?.lowercase().orEmpty()
                return Probe(finalUrl, size, ranges && size > 0, nameOf(finalUrl, c.getHeaderField("Content-Disposition"), mime), mime)
            } finally {
                c.disconnect()
            }
        }

        fun nameOf(url: String, disposition: String?, mime: String): String {
            var n = disposition?.let { d ->
                Regex("filename\\*=(?:UTF-8'')?([^;]+)", RegexOption.IGNORE_CASE).find(d)?.groupValues?.get(1)?.trim('"', ' ')
                    ?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrNull() }
                    ?: Regex("filename=\"?([^\";]+)\"?", RegexOption.IGNORE_CASE).find(d)?.groupValues?.get(1)?.trim()
            }
            if (n.isNullOrBlank()) {
                n = runCatching { URLDecoder.decode(URL(url).path.substringAfterLast('/'), "UTF-8") }.getOrNull()
            }
            var name = safe(n.orEmpty().ifBlank { "download" })
            if (!name.contains('.')) {
                MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)?.let { name = "$name.$it" }
            }
            return name
        }

        fun safe(s: String) = s.replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001f]"), "_").trim().take(150).ifEmpty { "download" }

        /** "nome.ext" livre na pasta ("nome (1).ext"…). */
        fun unique(f: File): File {
            if (!f.exists()) return f
            val base = f.name.substringBeforeLast('.', f.name)
            val ext = f.name.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" }
            var i = 1
            while (true) {
                val c = File(f.parentFile, "$base ($i)$ext")
                if (!c.exists()) return c
                i++
            }
        }
    }
}
