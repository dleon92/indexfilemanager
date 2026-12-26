package app.index.files.ui.video.cast

import android.content.Context
import android.net.Uri
import android.util.Log
import app.index.files.data.drive.StreamService
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Servidor HTTP mínimo da projeção: entrega à TV (Chromecast ou DLNA) o vídeo aberto e a legenda,
 * com Range (a TV pula para qualquer ponto). Liga só enquanto projeta; cada arquivo tem um
 * endereço com um código aleatório de 128 bits, que some ao parar. Nada fica gravado.
 */
object CastServer {
    private const val TAG = "Cast"

    private class Entry(val uri: Uri, val mime: String, val bytes: ByteArray? = null)

    private val entries = ConcurrentHashMap<String, Entry>()
    private val rnd = SecureRandom()
    @Volatile private var server: ServerSocket? = null
    private var pool = Executors.newCachedThreadPool()
    private lateinit var app: Context

    /** Liga (se preciso) e devolve "http://ip:porta" na rede local, ou null sem Wi-Fi/rede local. */
    @Synchronized
    fun start(ctx: Context): String? {
        app = ctx.applicationContext
        val ip = localIp(app) ?: return null
        val s = server ?: ServerSocket(0, 16, null).also { ss ->
            server = ss
            if (pool.isShutdown) pool = Executors.newCachedThreadPool()
            val p = pool
            Thread({
                while (!ss.isClosed) {
                    val c = try { ss.accept() } catch (_: Exception) { break }
                    p.execute { handle(c) }
                }
            }, "cast-http").apply { isDaemon = true }.start()
            StreamService.start(app, StreamService.MODE_CAST)
            StreamService.streamOpened()
        }
        return "http://${ip.hostAddress}:${s.localPort}"
    }

    /** Publica um arquivo e devolve o caminho dele no servidor (com o código). */
    fun publish(uri: Uri, mime: String, ext: String): String {
        val token = token()
        entries[token] = Entry(uri, mime)
        return "/m/$token/video.$ext"
    }

    /** Publica um texto já pronto (legenda convertida para WebVTT ou SRT). */
    fun publishText(text: String, mime: String, ext: String): String {
        val token = token()
        entries[token] = Entry(Uri.EMPTY, mime, text.toByteArray(Charsets.UTF_8))
        return "/m/$token/sub.$ext"
    }

    @Synchronized
    fun stop() {
        entries.clear()
        val s = server ?: return
        server = null
        runCatching { s.close() }
        pool.shutdownNow()
        StreamService.streamClosed()
    }

    private fun token(): String {
        val b = ByteArray(16)
        rnd.nextBytes(b)
        return b.joinToString("") { "%02x".format(it) }
    }

    // ---- HTTP ----

    private fun handle(c: Socket) {
        c.use { sock ->
            runCatching {
                sock.soTimeout = 30_000
                val input = BufferedInputStream(sock.getInputStream())
                val line = readLine(input) ?: return
                val headers = HashMap<String, String>()
                while (true) {
                    val h = readLine(input) ?: break
                    if (h.isEmpty()) break
                    val i = h.indexOf(':')
                    if (i > 0) headers[h.substring(0, i).trim().lowercase()] = h.substring(i + 1).trim()
                }
                val parts = line.split(' ')
                val method = parts.getOrNull(0) ?: return
                val path = parts.getOrNull(1) ?: return
                val out = sock.getOutputStream()
                val token = path.removePrefix("/m/").substringBefore('/')
                val e = entries[token]
                if (!path.startsWith("/m/") || e == null) return send(out, "404 Not Found", emptyMap(), null)
                if (method == "OPTIONS") return send(out, "200 OK", cors(), null)
                if (method != "GET" && method != "HEAD") return send(out, "405 Method Not Allowed", emptyMap(), null)
                serve(out, e, headers["range"], method == "HEAD", headers.containsKey("getcaptioninfo.sec"))
            }.onFailure { if (it !is java.net.SocketException) Log.w(TAG, "requisição falhou: ${it.javaClass.simpleName}") }
        }
    }

    /** Legenda SRT para TVs Samsung (DLNA): o endereço vem no cabeçalho CaptionInfo.sec. */
    @Volatile var samsungCaption: String? = null

    private fun cors() = mapOf(
        "Access-Control-Allow-Origin" to "*",
        "Access-Control-Allow-Headers" to "Content-Type, Range",
        "Access-Control-Expose-Headers" to "Content-Range, Content-Length",
    )

    private fun serve(out: OutputStream, e: Entry, range: String?, head: Boolean, wantsCaption: Boolean) {
        val bytes = e.bytes
        val h = LinkedHashMap(cors())
        h["Content-Type"] = e.mime
        h["Accept-Ranges"] = "bytes"
        if (bytes != null) {
            h["Content-Length"] = bytes.size.toString()
            send(out, "200 OK", h, if (head) null else bytes)
            return
        }
        // DLNA: modo de transferência e "pode pular" (OP=01) para as TVs aceitarem o Range.
        h["transferMode.dlna.org"] = "Streaming"
        h["contentFeatures.dlna.org"] = "DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000"
        if (wantsCaption) samsungCaption?.let { h["CaptionInfo.sec"] = it }
        open(e.uri).use { ch ->
            val size = ch.size()
            var start = 0L
            var end = size - 1
            var status = "200 OK"
            if (range != null && range.startsWith("bytes=")) {
                val r = range.removePrefix("bytes=").substringBefore(',')
                val a = r.substringBefore('-').trim()
                val b = r.substringAfter('-', "").trim()
                if (a.isEmpty() && b.isNotEmpty()) {
                    start = (size - b.toLong()).coerceAtLeast(0)
                } else {
                    start = a.toLongOrNull() ?: 0L
                    if (b.isNotEmpty()) end = minOf(b.toLong(), size - 1)
                }
                if (start >= size) {
                    h["Content-Range"] = "bytes */$size"
                    return send(out, "416 Range Not Satisfiable", h, null)
                }
                status = "206 Partial Content"
                h["Content-Range"] = "bytes $start-$end/$size"
            }
            h["Content-Length"] = (end - start + 1).toString()
            send(out, status, h, null)
            if (head) return
            val buf = ByteBuffer.allocate(64 * 1024)
            val sink = Channels.newChannel(out)
            var pos = start
            while (pos <= end) {
                buf.clear()
                val want = minOf(buf.capacity().toLong(), end - pos + 1).toInt()
                buf.limit(want)
                val n = ch.read(buf, pos)
                if (n <= 0) break
                buf.flip()
                while (buf.hasRemaining()) sink.write(buf)
                pos += n
                StreamService.touch()
            }
            out.flush()
        }
    }

    private fun open(uri: Uri): FileChannel =
        if (uri.scheme == "file") FileInputStream(File(uri.path!!)).channel
        else android.os.ParcelFileDescriptor.AutoCloseInputStream(app.contentResolver.openFileDescriptor(uri, "r")!!).channel

    private fun send(out: OutputStream, status: String, headers: Map<String, String>, body: ByteArray?) {
        val sb = StringBuilder("HTTP/1.1 ").append(status).append("\r\n")
        headers.forEach { (k, v) -> sb.append(k).append(": ").append(v).append("\r\n") }
        if (!headers.containsKey("Content-Length")) sb.append("Content-Length: ").append(body?.size ?: 0).append("\r\n")
        sb.append("Connection: close\r\n\r\n")
        out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
        body?.let { out.write(it) }
        out.flush()
    }

    private fun readLine(input: BufferedInputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val b = input.read()
            if (b < 0) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) return sb.toString().trimEnd('\r')
            if (sb.length > 8192) return null
            sb.append(b.toChar())
        }
    }

    // ---- Rede ----

    /** IPv4 da rede local (Wi-Fi ou cabo) por onde a TV alcança o aparelho, com ou sem internet. */
    fun localIp(ctx: Context): InetAddress? = Lan.localIp(ctx) ?: runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback && (it.name.startsWith("wlan") || it.name.startsWith("eth")) }
            .flatMap { it.inetAddresses.toList() }
            .firstOrNull { it is Inet4Address && it.isSiteLocalAddress }
    }.getOrNull()
}
