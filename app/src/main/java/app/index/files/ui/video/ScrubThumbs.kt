package app.index.files.ui.video

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.TreeMap
import kotlin.math.roundToLong

/**
 * Miniaturas da linha do tempo do player, geradas por subdivisão (potências de 2).
 *
 * - Assim que o vídeo fica pronto, carrega 2^[initialLevel] pontos igualmente espaçados
 *   (16 no aparelho, 8 no Drive), na ordem que cobre o vídeo por igual desde o começo
 *   (0, 1/2, 1/4, 3/4, 1/8…).
 * - Enquanto o dedo está na linha do tempo, refina só perto dele: em cada nível seguinte
 *   (o dobro de pontos), o ponto mais próximo do dedo e os dois vizinhos. Os pontos de um
 *   nível continuam valendo no seguinte; nada é refeito.
 * - Para de dividir onde não adianta: se os dois pontos prontos em volta de um candidato vieram
 *   do mesmo quadro-chave (mesma imagem), tudo entre eles também viria. E nunca abaixo de
 *   [MIN_STEP_MS] entre pontos.
 * - Pausa enquanto o player está carregando (a internet fica para o vídeo), exceto com o dedo
 *   na linha do tempo.
 * - Com [cacheKey], o que foi gerado fica em disco (cacheDir/scrub) e volta ao reabrir o vídeo.
 *   Sem ele (pasta bloqueada), fica só na memória.
 */
class ScrubThumbs(
    ctx: Context,
    private val uri: Uri,
    private val cacheKey: String?,
    private val initialLevel: Int,
    private val onNew: () -> Unit,
) {
    private class Pt(val jpeg: ByteArray, val hash: Int)

    private val app = ctx.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val lock = Object()
    private val points = TreeMap<Long, Pt>() // sob [lock]
    private val failed = HashSet<Long>() // sob [lock]
    private val decoded = LruCache<Long, Bitmap>(24) // só na thread principal

    @Volatile private var duration = 0L
    @Volatile private var finger = -1L
    @Volatile private var closed = false
    @Volatile var playerBuffering = false
        set(v) {
            field = v
            wake()
        }
    private var thread: Thread? = null
    private var unsaved = 0

    /** Começa a gerar (uma vez só); chamar quando o vídeo já está pronto para não atrasar o início. */
    fun start() {
        if (thread != null || closed) return
        thread = Thread({ loop() }, "scrub-thumbs").apply {
            priority = Thread.MIN_PRIORITY
            isDaemon = true
            start()
        }
    }

    /** Dedo na linha do tempo em [ms]: refina perto daí. */
    fun scrub(ms: Long) {
        finger = ms
        wake()
    }

    fun scrubEnd() {
        finger = -1
    }

    fun close() {
        closed = true
        wake()
    }

    private fun wake() = synchronized(lock) { lock.notifyAll() }

    /** Miniatura pronta mais perto de [ms] (thread principal). */
    fun nearest(ms: Long): Bitmap? {
        val (t, pt) = synchronized(lock) {
            val lo = points.floorEntry(ms)
            val hi = points.ceilingEntry(ms)
            val e = when {
                lo == null -> hi
                hi == null -> lo
                ms - lo.key <= hi.key - ms -> lo
                else -> hi
            } ?: return null
            e.key to e.value
        }
        decoded.get(t)?.let { return it }
        val b = BitmapFactory.decodeByteArray(pt.jpeg, 0, pt.jpeg.size) ?: return null
        decoded.put(t, b)
        return b
    }

    // ---- Geração ----

    private fun at(k: Long, level: Int): Long = (k * (duration.toDouble() / (1L shl level))).toLong()

    /** Inverte os [bits] bits de [i]: 0, 4, 2, 6, 1, 5, 3, 7 para 3 bits. */
    private fun reversed(i: Int, bits: Int): Int {
        var r = 0
        var x = i
        repeat(bits) {
            r = (r shl 1) or (x and 1)
            x = x shr 1
        }
        return r
    }

    /** Próximo ponto a gerar, ou null (nada a fazer agora). Chamar sob [lock]. */
    private fun next(): Long? {
        val f = finger
        if (f < 0 && playerBuffering) return null
        val n = 1 shl initialLevel
        for (i in 0 until n) {
            val t = at(reversed(i, initialLevel).toLong(), initialLevel)
            if (t !in points && t !in failed) return t
        }
        if (f < 0) return null
        for (level in initialLevel + 1..MAX_LEVEL) {
            val step = duration.toDouble() / (1L shl level)
            if (step < MIN_STEP_MS) break
            val k = (f / step).roundToLong()
            for (dk in DELTAS) {
                val kk = k + dk
                if (kk < 0 || kk >= (1L shl level)) continue
                val t = at(kk, level)
                if (t in points || t in failed || dead(t)) continue
                return t
            }
        }
        return null
    }

    /** Os pontos prontos dos dois lados de [t] vieram do mesmo quadro-chave: dividir ali não muda nada. */
    private fun dead(t: Long): Boolean {
        val lo = points.lowerEntry(t) ?: return false
        val hi = points.higherEntry(t) ?: return false
        return lo.value.hash == hi.value.hash
    }

    private fun loop() {
        val mmr = MediaMetadataRetriever()
        try {
            mmr.setDataSource(app, uri)
            duration = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            if (duration <= 0 || closed) return
            if (load()) main.post { if (!closed) onNew() }
            while (!closed) {
                val t = synchronized(lock) {
                    var c: Long? = null
                    while (!closed) {
                        c = next()
                        if (c != null) break
                        lock.wait(1000)
                    }
                    c
                } ?: break
                val b = runCatching { frame(mmr, t) }.getOrNull()
                if (b == null) {
                    synchronized(lock) { failed.add(t) }
                    continue
                }
                val hash = hashOf(b)
                val jpeg = ByteArrayOutputStream(16 * 1024).also { b.compress(Bitmap.CompressFormat.JPEG, 72, it) }.toByteArray()
                b.recycle()
                synchronized(lock) { points[t] = Pt(jpeg, hash) }
                if (++unsaved >= 16) save()
                main.post { if (!closed) onNew() }
            }
        } catch (_: Throwable) {
        } finally {
            save()
            runCatching { mmr.release() }
        }
    }

    private fun frame(mmr: MediaMetadataRetriever, t: Long): Bitmap? {
        val us = t * 1000
        if (Build.VERSION.SDK_INT >= 27) {
            return mmr.getScaledFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, MAX_SIDE, MAX_SIDE)
        }
        val full = mmr.getFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: return null
        val s = MAX_SIDE.toFloat() / maxOf(full.width, full.height)
        if (s >= 1f) return full
        return Bitmap.createScaledBitmap(full, (full.width * s).toInt().coerceAtLeast(1), (full.height * s).toInt().coerceAtLeast(1), true)
            .also { if (it !== full) full.recycle() }
    }

    /** Impressão digital da imagem: o mesmo quadro-chave decodificado dá o mesmo valor. */
    private fun hashOf(b: Bitmap): Int {
        var h = b.width * 31 + b.height
        val n = 16
        for (y in 0 until n) for (x in 0 until n) {
            h = h * 31 + b.getPixel(x * (b.width - 1) / (n - 1), y * (b.height - 1) / (n - 1))
        }
        return h
    }

    // ---- Disco ----

    private fun file(): File? {
        val k = cacheKey ?: return null
        val md = MessageDigest.getInstance("SHA-1").digest(k.toByteArray())
        val name = md.joinToString("") { "%02x".format(it) }
        return File(File(app.cacheDir, DIR), "$name.bin")
    }

    /** Lê o que já foi gerado antes; true se veio algo. */
    private fun load(): Boolean {
        val f = file() ?: return false
        if (!f.isFile) return false
        return runCatching {
            DataInputStream(f.inputStream().buffered()).use { inp ->
                if (inp.readInt() != MAGIC || inp.readLong() != duration) return false
                val n = inp.readInt()
                val got = TreeMap<Long, Pt>()
                repeat(n) {
                    val t = inp.readLong()
                    val h = inp.readInt()
                    val len = inp.readInt()
                    if (len !in 1..MAX_JPEG) return false
                    val bytes = ByteArray(len)
                    inp.readFully(bytes)
                    got[t] = Pt(bytes, h)
                }
                synchronized(lock) { points.putAll(got) }
                f.setLastModified(System.currentTimeMillis())
                got.isNotEmpty()
            }
        }.getOrDefault(false)
    }

    private fun save() {
        if (unsaved == 0) return
        unsaved = 0
        val f = file() ?: return
        val snap = synchronized(lock) { TreeMap(points) }
        runCatching {
            f.parentFile?.mkdirs()
            val tmp = File(f.parentFile, f.name + ".tmp")
            DataOutputStream(tmp.outputStream().buffered()).use { out ->
                out.writeInt(MAGIC)
                out.writeLong(duration)
                out.writeInt(snap.size)
                for ((t, p) in snap) {
                    out.writeLong(t)
                    out.writeInt(p.hash)
                    out.writeInt(p.jpeg.size)
                    out.write(p.jpeg)
                }
            }
            if (!tmp.renameTo(f)) {
                f.delete()
                tmp.renameTo(f)
            }
            trim(f.parentFile!!)
        }
    }

    /** Mantém a pasta abaixo de [MAX_DIR_BYTES], apagando os vídeos vistos há mais tempo. */
    private fun trim(dir: File) {
        val files = dir.listFiles { x -> x.name.endsWith(".bin") }?.sortedByDescending { it.lastModified() } ?: return
        var total = 0L
        for (x in files) {
            total += x.length()
            if (total > MAX_DIR_BYTES) x.delete()
        }
    }

    companion object {
        private const val DIR = "scrub"
        private const val MAGIC = 0x53435242 // "SCRB"
        private const val MAX_SIDE = 256
        private const val MAX_LEVEL = 14
        private const val MIN_STEP_MS = 1000.0
        private const val MAX_JPEG = 512 * 1024
        private const val MAX_DIR_BYTES = 64L * 1024 * 1024
        private val DELTAS = longArrayOf(0, -1, 1)

        /** Apaga todas as miniaturas da linha do tempo guardadas (ex.: ao limpar o cache). */
        fun clearAll(ctx: Context) {
            File(ctx.cacheDir, DIR).deleteRecursively()
        }
    }
}
