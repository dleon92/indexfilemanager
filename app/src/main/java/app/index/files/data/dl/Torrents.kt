package app.index.files.data.dl

import org.libtorrent4j.AddTorrentParams
import org.libtorrent4j.SessionManager
import org.libtorrent4j.SessionParams
import org.libtorrent4j.SettingsPack
import org.libtorrent4j.Sha1Hash
import org.libtorrent4j.TorrentHandle
import org.libtorrent4j.TorrentInfo
import org.libtorrent4j.TorrentStatus
import org.libtorrent4j.swig.torrent_flags_t
import java.io.File
import java.io.IOException

/**
 * Torrents e links magnet (libtorrent4j). Uma sessão só para o app, ligada enquanto houver
 * torrent baixando. Pausar tira o torrent da sessão (os pedaços ficam na pasta do download);
 * continuar o adiciona de novo e a biblioteca confere o que já foi baixado. Sem semear ao fim.
 */
object Torrents {
    private var sm: SessionManager? = null
    private var users = 0

    @Synchronized
    private fun acquire(): SessionManager {
        users++
        sm?.let { if (it.isRunning) return it }
        val s = SessionManager(false)
        val sp = SettingsPack()
            .activeDownloads(20)
            .activeSeeds(0)
            .activeLimit(40)
            .connectionsLimit(200)
        // Gravação comum (sem mmap): o mmap derrubava o serviço de armazenamento do Android (FUSE).
        val params = SessionParams(sp).apply { setPosixDiskIO() }
        s.start(params)
        sm = s
        return s
    }

    @Synchronized
    private fun release() {
        users--
        if (users <= 0) {
            users = 0
            val s = sm
            sm = null
            if (s != null) Thread({ runCatching { s.stop() } }, "torrent-stop").start()
        }
    }

    /** Nome do torrent ou "" (link magnet sem nome). Não usa rede. */
    fun nameOf(src: String): String = runCatching {
        if (src.startsWith("magnet:", true)) {
            Regex("[?&]dn=([^&]+)").find(src)?.groupValues?.get(1)?.let { java.net.URLDecoder.decode(it, "UTF-8") }.orEmpty()
        } else {
            TorrentInfo(File(src)).name()
        }
    }.getOrDefault("")

    /** Link magnet ou .torrent válido. */
    fun valid(src: String): Boolean = runCatching {
        if (src.startsWith("magnet:", true)) AddTorrentParams.parseMagnetUri(src).infoHashes.best != null
        else TorrentInfo(File(src)).numFiles() > 0
    }.getOrDefault(false)

    class Job(private val dl: Dl, private val dir: File) {
        @Volatile private var stopped = false
        @Volatile var done = 0L
        @Volatile var size = -1L
        @Volatile var speed = 0L
        @Volatile var up = 0L
        @Volatile var peers = 0
        @Volatile var metadata = false
        @Volatile var checking = false

        fun stop() {
            stopped = true
        }

        /** Baixa; devolve o arquivo ou a pasta pronta, ou null se foi parado. */
        fun run(onName: (String) -> Unit): File? {
            val s = acquire()
            var h: TorrentHandle? = null
            try {
                val save = File(dir, "files").apply { mkdirs() }
                val hash: Sha1Hash
                if (dl.src.startsWith("magnet:", true)) {
                    hash = AddTorrentParams.parseMagnetUri(dl.src).infoHashes.best
                    s.download(dl.src, save, torrent_flags_t())
                } else {
                    val ti = TorrentInfo(File(dl.src))
                    hash = ti.infoHash()
                    onName(ti.name())
                    s.download(ti, save)
                }
                val t0 = System.currentTimeMillis()
                while (!stopped) {
                    h = s.find(hash)
                    if (h != null && h.isValid) break
                    if (System.currentTimeMillis() - t0 > 30_000) throw IOException("não foi possível iniciar o torrent")
                    Thread.sleep(200)
                }
                val handle = h ?: return null
                var named = false
                while (!stopped) {
                    val st = handle.status()
                    val err = st.errorCode()
                    if (err != null && err.isError) throw IOException(err.message)
                    metadata = st.hasMetadata()
                    checking = st.state() == TorrentStatus.State.CHECKING_FILES || st.state() == TorrentStatus.State.CHECKING_RESUME_DATA
                    if (metadata) {
                        size = st.totalWanted()
                        done = st.totalWantedDone()
                        if (!named) {
                            named = true
                            onName(st.name())
                        }
                    }
                    speed = st.downloadRate().toLong()
                    up = st.uploadRate().toLong()
                    peers = st.numPeers()
                    if (metadata && (st.isFinished || st.isSeeding ||
                            st.state() == TorrentStatus.State.FINISHED || st.state() == TorrentStatus.State.SEEDING)
                    ) {
                        val name = handle.torrentFile()?.name() ?: st.name()
                        s.remove(handle)
                        h = null
                        val out = File(save, name)
                        if (!out.exists()) throw IOException("os arquivos do torrent não foram encontrados")
                        return out
                    }
                    Thread.sleep(1000)
                }
                return null
            } finally {
                h?.let { runCatching { if (it.isValid) s.remove(it) } }
                release()
            }
        }
    }
}
