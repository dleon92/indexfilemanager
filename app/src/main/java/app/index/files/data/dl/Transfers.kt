package app.index.files.data.dl

import android.os.Handler
import android.os.Looper
import java.io.FilterInputStream
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Tudo o que o próprio Index baixa ou envia por conta própria (fora da lista de downloads do
 * usuário): miniaturas e capas (cache), arquivos do Drive baixados para abrir, streaming e
 * envios ao Drive. Só fica em memória; o gerenciador de downloads mostra o que está ativo e
 * cada item some ao terminar.
 */
object Transfers {
    /** Miniatura do Drive (cache). */
    const val THUMB = 0
    /** Capa ou foto de artista de fonte pública (cache). */
    const val COVER = 1
    /** Arquivo do Drive baixado para abrir (cache). */
    const val OPEN = 2
    /** Streaming de áudio ou vídeo do Drive (cache em memória). */
    const val STREAM = 3
    /** Envio de arquivo ao Drive. */
    const val UPLOAD = 4
    /** Arquivo de uma pasta mantida offline (aparece na linha da pasta, não sozinho). */
    const val OFFLINE = 5

    class Entry internal constructor(val key: Long, val kind: Int, val name: String, @Volatile var size: Long) {
        val started = System.currentTimeMillis()
        internal val bytes = AtomicLong()
        internal var last = 0L
        @Volatile var speed = 0L
            internal set
        /** Offline: marcação (pasta) a que o arquivo pertence. */
        @Volatile var tag = ""
        val done get() = bytes.get()
        val isCache get() = kind != UPLOAD && kind != OFFLINE
        val isUpload get() = kind == UPLOAD

        fun add(n: Long) {
            if (n <= 0) return
            bytes.addAndGet(n)
            // Medidores que sobrevivem ao arquivo: arquivos pequenos terminam antes da medição.
            meter(if (isUpload) "up" else "down").bytes.addAndGet(n)
            if (kind == OFFLINE && tag.isNotEmpty()) meter("pin:$tag").bytes.addAndGet(n)
        }

        fun set(total: Long) = bytes.set(total)

        /** Conta os bytes lidos de [input]. */
        fun count(input: InputStream): InputStream = object : FilterInputStream(input) {
            override fun read(): Int = super.read().also { if (it >= 0) add(1) }
            override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, len).also { if (it > 0) add(it.toLong()) }
            override fun skip(n: Long): Long = super.skip(n).also { add(it) }
        }
    }

    /** Bytes somados por direção ("down", "up") e por pasta offline ("pin:<id>"), medidos a cada segundo. */
    private class Meter {
        val bytes = AtomicLong()
        var last = 0L
        @Volatile var speed = 0L
        @Volatile var seenAt = System.currentTimeMillis()
    }

    private val meters = ConcurrentHashMap<String, Meter>()

    private fun meter(key: String): Meter = meters.getOrPut(key) { Meter() }

    private val seq = AtomicLong(1)
    private val active = ConcurrentHashMap<Long, Entry>()
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val main = Handler(Looper.getMainLooper())
    private val ticker = Executors.newSingleThreadScheduledExecutor { Thread(it, "transfers-tick").apply { isDaemon = true } }
    @Volatile private var posted = false

    init {
        ticker.scheduleWithFixedDelay({ runCatching { tick() } }, 1, 1, TimeUnit.SECONDS)
    }

    fun begin(kind: Int, name: String, size: Long = -1L): Entry {
        val e = Entry(seq.getAndIncrement(), kind, name, size)
        active[e.key] = e
        changed()
        return e
    }

    fun end(e: Entry?) {
        if (e == null) return
        if (active.remove(e.key) != null) changed()
    }

    /** Roda [block] registrado como transferência; sai da lista ao terminar (com ou sem erro). */
    inline fun <T> track(kind: Int, name: String, size: Long = -1L, block: (Entry) -> T): T {
        val e = begin(kind, name, size)
        try {
            return block(e)
        } finally {
            end(e)
        }
    }

    /** Ativos, mais antigos primeiro. */
    fun all(): List<Entry> = active.values.sortedBy { it.key }

    fun count() = active.size

    /** Velocidade somada (baixando, enviando) em bytes/s. */
    fun speeds(): Pair<Long, Long> = (meters["down"]?.speed ?: 0L) to (meters["up"]?.speed ?: 0L)

    /** Velocidade de uma pasta offline (todos os arquivos dela, mesmo os que terminam em instantes). */
    fun tagSpeed(tag: String): Long = meters["pin:$tag"]?.speed ?: 0L

    /** A pasta offline recebeu bytes nos últimos segundos (entre um arquivo e outro conta como baixando). */
    fun tagActive(tag: String): Boolean = meters["pin:$tag"]?.let { System.currentTimeMillis() - it.seenAt < 3000 } ?: false

    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }

    /** Agrupa avisos: no máximo um por quadro na thread principal. */
    private fun changed() {
        if (posted) return
        posted = true
        main.post {
            posted = false
            listeners.forEach { runCatching { it() } }
        }
    }

    private fun tick() {
        if (active.isEmpty() && meters.isEmpty()) return
        val now = System.currentTimeMillis()
        for ((key, m) in meters) {
            val b = m.bytes.get()
            val delta = (b - m.last).coerceAtLeast(0)
            m.last = b
            if (delta > 0) m.seenAt = now
            m.speed = if (m.speed == 0L) delta else (m.speed * 6 + delta * 4) / 10
            if (delta == 0L && m.speed < 1024) m.speed = 0L
            // Parado há um tempo: sai (volta ao primeiro byte).
            if (m.speed == 0L && now - m.seenAt > 10_000) meters.remove(key)
        }
        for (e in active.values) {
            val b = e.bytes.get()
            val delta = (b - e.last).coerceAtLeast(0)
            e.last = b
            e.speed = if (e.speed == 0L) delta else (e.speed * 6 + delta * 4) / 10
        }
        changed()
    }
}
