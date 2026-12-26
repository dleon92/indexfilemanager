package app.index.files.ui.video.cast

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.Xml
import app.index.files.R
import org.xmlpull.v1.XmlPullParser
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * TVs DLNA/UPnP (Samsung, LG, Sony…): acha pelo SSDP (M-SEARCH por AVTransport) e controla por
 * SOAP (SetAVTransportURI, Play, Pause, Seek, Stop; posição por GetPositionInfo a cada segundo).
 * Sem biblioteca. Legenda: só nas Samsung (CaptionInfo.sec com SRT).
 */
object Dlna {
    private const val TAG = "Cast"
    private const val AVT = "urn:schemas-upnp-org:service:AVTransport:1"
    private const val RC = "urn:schemas-upnp-org:service:RenderingControl:1"

    class Scan internal constructor() {
        @Volatile var running = true
        fun stop() { running = false }
    }

    /** Procura por ~8 s (repetindo o pedido) e avisa a lista a cada TV nova, na thread principal. */
    fun scan(ctx: Context, onChange: (List<CastDevice>) -> Unit): Scan {
        val scan = Scan()
        val app = ctx.applicationContext
        val main = Handler(Looper.getMainLooper())
        val found = ConcurrentHashMap<String, CastDevice>()
        val seen = ConcurrentHashMap.newKeySet<String>()
        Thread({
            val wifi = app.getSystemService(WifiManager::class.java)
            val lock = runCatching { wifi?.createMulticastLock("index-cast")?.apply { setReferenceCounted(false); acquire() } }.getOrNull()
            val fetch = Executors.newFixedThreadPool(3)
            try {
                DatagramSocket().use { sock ->
                    Lan.bind(app, sock) // Wi-Fi sem internet: não sair pelos dados móveis
                    sock.soTimeout = 500
                    val msg = ("M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\n" +
                        "MX: 2\r\nST: $AVT\r\n\r\n").toByteArray()
                    val group = InetAddress.getByName("239.255.255.250")
                    val buf = ByteArray(2048)
                    val t0 = System.currentTimeMillis()
                    var sent = 0
                    while (scan.running && System.currentTimeMillis() - t0 < 8000) {
                        if (sent < 3 && System.currentTimeMillis() - t0 >= sent * 1500L) {
                            runCatching { sock.send(DatagramPacket(msg, msg.size, group, 1900)) }
                            sent++
                        }
                        val p = DatagramPacket(buf, buf.size)
                        try { sock.receive(p) } catch (_: SocketTimeoutException) { continue }
                        val text = String(p.data, 0, p.length, Charsets.ISO_8859_1)
                        val loc = text.lineSequence().firstOrNull { it.startsWith("location:", true) }
                            ?.substringAfter(':')?.trim() ?: continue
                        if (!seen.add(loc)) continue
                        fetch.execute {
                            val dev = runCatching { describe(loc) }.getOrNull() ?: return@execute
                            if (found.putIfAbsent(dev.id, dev) == null && scan.running) {
                                val list = found.values.sortedBy { it.name.lowercase() }
                                main.post { if (scan.running) onChange(list) }
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "busca DLNA falhou: ${e.javaClass.simpleName}")
            } finally {
                fetch.shutdown()
                fetch.awaitTermination(5, TimeUnit.SECONDS)
                runCatching { lock?.release() }
            }
        }, "dlna-scan").apply { isDaemon = true }.start()
        return scan
    }

    /** Lê a descrição da TV: nome e endereço de controle do AVTransport. */
    private fun describe(location: String): Device? {
        val c = Lan.open(location)
        c.connectTimeout = 3000
        c.readTimeout = 3000
        val xml = c.inputStream.use { it.readBytes() }
        c.disconnect()
        val p = Xml.newPullParser()
        p.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        p.setInput(xml.inputStream(), null)
        var name: String? = null
        var udn: String? = null
        var base: String? = null
        var type: String? = null
        var control: String? = null
        var avt: String? = null
        var rc: String? = null
        var tag = ""
        while (p.next() != XmlPullParser.END_DOCUMENT) {
            when (p.eventType) {
                XmlPullParser.START_TAG -> {
                    tag = p.name.substringAfter(':')
                    if (tag == "service") { type = null; control = null }
                }
                XmlPullParser.TEXT -> {
                    val t = p.text.trim()
                    if (t.isEmpty()) continue
                    when (tag) {
                        "friendlyName" -> if (name == null) name = t
                        "UDN" -> if (udn == null) udn = t
                        "URLBase" -> base = t
                        "serviceType" -> type = t
                        "controlURL" -> control = t
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (p.name.substringAfter(':') == "service" && type?.startsWith("urn:schemas-upnp-org:service:AVTransport:") == true && avt == null) {
                        avt = control
                    }
                    if (p.name.substringAfter(':') == "service" && type?.startsWith("urn:schemas-upnp-org:service:RenderingControl:") == true && rc == null) {
                        rc = control
                    }
                    tag = ""
                }
            }
        }
        val ctl = avt ?: return null
        val root = URL(base ?: location)
        return Device(udn ?: location, name ?: URL(location).host, URL(root, ctl).toString(), rc?.let { URL(root, it).toString() })
    }

    private class Device(id: String, name: String, val control: String, val rendering: String?) : CastDevice("dlna:$id", name) {
        override fun connect(media: CastMedia, listener: CastRemote.Listener): CastRemote = Remote(this, media, listener)
    }

    private class Remote(val dev: Device, first: CastMedia, val listener: CastRemote.Listener) : CastRemote {
        override val deviceName = dev.name
        override val isDlna = true
        private val main = Handler(Looper.getMainLooper())
        private val io = Executors.newSingleThreadExecutor()
        @Volatile private var stopped = false
        @Volatile override var positionMs = 0L
        @Volatile override var durationMs = 0L
        @Volatile override var playing = false
        /** Depois de um comando, o estado da TV demora: segura o que o usuário pediu por um instante. */
        @Volatile private var holdUntil = 0L
        @Volatile private var sawPlaying = false
        private var fails = 0

        private val poll = object : Runnable {
            override fun run() {
                if (stopped) return
                io.execute { refresh() }
                main.postDelayed(this, 1000)
            }
        }

        init {
            load(first)
            main.postDelayed(poll, 1500)
        }

        private var current: CastMedia = first

        override fun load(media: CastMedia) {
            current = media
            sawPlaying = false
            positionMs = media.startMs
            durationMs = 0
            playing = true
            holdUntil = System.currentTimeMillis() + 4000
            CastServer.samsungCaption = media.subs.getOrNull(media.sub)?.srtUrl
            io.execute {
                val ok = runCatching {
                    runCatching { soap("Stop", "") }
                    soap("SetAVTransportURI", "<CurrentURI>${esc(media.url)}</CurrentURI><CurrentURIMetaData>${esc(didl(media))}</CurrentURIMetaData>")
                    soap("Play", "<Speed>1</Speed>")
                    if (media.startMs > 2000) {
                        // Algumas TVs só aceitam o salto depois de começar a tocar.
                        repeat(10) {
                            Thread.sleep(700)
                            if (stopped) return@runCatching
                            if (state() == "PLAYING") {
                                runCatching { soap("Seek", "<Unit>REL_TIME</Unit><Target>${hms(media.startMs)}</Target>") }
                                return@runCatching
                            }
                        }
                    }
                }.isSuccess
                if (!ok) failed(R.string.cast_load_failed)
            }
        }

        override fun play() = command(true) { soap("Play", "<Speed>1</Speed>") }
        override fun pause() = command(false) { soap("Pause", "") }

        override fun seek(ms: Long) {
            positionMs = ms
            holdUntil = System.currentTimeMillis() + 2500
            io.execute { runCatching { soap("Seek", "<Unit>REL_TIME</Unit><Target>${hms(ms)}</Target>") } }
        }

        private fun command(play: Boolean, block: () -> Unit) {
            playing = play
            holdUntil = System.currentTimeMillis() + 2500
            io.execute { runCatching(block) }
            main.post { listener.onState(positionMs, durationMs, playing, false) }
        }

        // Legenda: só as Samsung leem (CaptionInfo); trocar recarrega o vídeo no mesmo ponto.
        override val subsSupported get() = true
        override fun setSub(i: Int) = load(current.withSub(i, positionMs))

        override fun audioTracks(): List<CastAudio> = emptyList()
        override val activeAudio: Long? get() = null
        override fun setAudio(id: Long) {}

        override fun volume(step: Int): Boolean {
            val url = dev.rendering ?: return false
            io.execute {
                runCatching {
                    val cur = tagOf(soap(url, RC, "GetVolume", "<Channel>Master</Channel>"), "CurrentVolume")?.toIntOrNull() ?: return@runCatching
                    val v = (cur + step * 2).coerceIn(0, 100)
                    soap(url, RC, "SetVolume", "<Channel>Master</Channel><DesiredVolume>$v</DesiredVolume>")
                }
            }
            return true
        }

        override fun stop() {
            if (stopped) return
            stopped = true
            main.removeCallbacks(poll)
            io.execute { runCatching { soap("Stop", "") } }
            io.shutdown()
            CastServer.samsungCaption = null
        }

        private fun failed(msg: Int) {
            if (stopped) return
            stop()
            main.post { listener.onFailed(msg) }
        }

        private fun refresh() {
            if (stopped) return
            try {
                val st = state()
                val info = soap("GetPositionInfo", "")
                fails = 0
                val rel = parseHms(tagOf(info, "RelTime"))
                val dur = parseHms(tagOf(info, "TrackDuration"))
                val hold = System.currentTimeMillis() < holdUntil
                if (st == "PLAYING") sawPlaying = true
                if (!hold) {
                    rel?.let { positionMs = it }
                    playing = st == "PLAYING" || st == "TRANSITIONING"
                }
                if (dur != null && dur > 0) durationMs = dur
                val ended = !hold && sawPlaying && (st == "STOPPED" || st == "NO_MEDIA_PRESENT")
                main.post { if (!stopped) listener.onState(positionMs, durationMs, playing, ended) }
            } catch (e: Exception) {
                if (++fails >= 5) failed(R.string.cast_lost)
            }
        }

        private fun state(): String? = tagOf(soap("GetTransportInfo", ""), "CurrentTransportState")

        private fun soap(action: String, args: String): String = soap(dev.control, AVT, action, args)

        private fun soap(url: String, service: String, action: String, args: String): String {
            val body = "<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
                "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">" +
                "<s:Body><u:$action xmlns:u=\"$service\"><InstanceID>0</InstanceID>$args</u:$action></s:Body></s:Envelope>"
            val c = Lan.open(url)
            try {
                c.connectTimeout = 4000
                c.readTimeout = 6000
                c.requestMethod = "POST"
                c.doOutput = true
                c.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"")
                c.setRequestProperty("SOAPACTION", "\"$service#$action\"")
                c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                val code = c.responseCode
                val text = (if (code in 200..299) c.inputStream else c.errorStream)?.use { String(it.readBytes(), Charsets.UTF_8) } ?: ""
                if (code !in 200..299) throw java.io.IOException("$action: HTTP $code")
                return text
            } finally {
                c.disconnect()
            }
        }

        private fun didl(m: CastMedia): String {
            val title = esc(m.title.ifEmpty { "Index" })
            val caption = m.subs.getOrNull(m.sub)?.srtUrl?.let { "<sec:CaptionInfoEx sec:type=\"srt\">${esc(it)}</sec:CaptionInfoEx><sec:CaptionInfo sec:type=\"srt\">${esc(it)}</sec:CaptionInfo>" } ?: ""
            return "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" xmlns:dc=\"http://purl.org/dc/elements/1.1/\" " +
                "xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\" xmlns:sec=\"http://www.sec.co.kr/\">" +
                "<item id=\"0\" parentID=\"-1\" restricted=\"1\"><dc:title>$title</dc:title>" +
                "<upnp:class>object.item.videoItem</upnp:class>" +
                "<res protocolInfo=\"http-get:*:${m.mime}:DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000\">${esc(m.url)}</res>" +
                caption + "</item></DIDL-Lite>"
        }
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    private fun tagOf(xml: String, tag: String): String? {
        val m = Regex("<(?:[A-Za-z0-9]+:)?$tag(?:\\s[^>]*)?>([^<]*)</").find(xml) ?: return null
        return m.groupValues[1].trim()
    }

    private fun hms(ms: Long): String {
        val t = ms / 1000
        return "%d:%02d:%02d".format(t / 3600, t / 60 % 60, t % 60)
    }

    /** "1:02:03", "01:02:03.500"; "NOT_IMPLEMENTED" → null. */
    private fun parseHms(s: String?): Long? {
        val p = s?.split(':') ?: return null
        if (p.size != 3) return null
        val h = p[0].toLongOrNull() ?: return null
        val m = p[1].toLongOrNull() ?: return null
        val sec = p[2].toDoubleOrNull() ?: return null
        return ((h * 3600 + m * 60) * 1000 + sec * 1000).toLong()
    }
}
