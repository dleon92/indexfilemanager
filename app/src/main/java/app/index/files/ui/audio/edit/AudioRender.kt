package app.index.files.ui.audio.edit

import java.io.File
import java.util.concurrent.CancellationException
import kotlin.math.abs
import kotlin.math.roundToInt

/** Forma de onda e gravação do resultado (MP3). Tempos da edição em milissegundos. */
object AudioRender {

    /** [levels]: pico de cada 10 ms (para achar silêncio). */
    class Waveform(
        val peaks: FloatArray, val durationMs: Long, val peak: Float, val rate: Int, val bitrate: Int,
        val levels: FloatArray,
    )

    /** Pico de cada 10 ms do som de um vídeo (ou áudio) aberto por [open]; para achar silêncios. */
    fun levels(open: (android.media.MediaExtractor) -> Unit, cancelled: () -> Boolean, progress: (Float) -> Unit): FloatArray {
        PcmDecoder(open).use { d ->
            val total = (d.durationUs * d.rate / 1_000_000).coerceAtLeast(1)
            var levels = FloatArray((d.durationUs / 10_000 + 2).toInt().coerceAtLeast(16))
            var n = 0
            var blocks = 0
            var last = 0L
            while (d.read { start, l, r, k ->
                    for (i in 0 until k) {
                        val v = maxOf(abs(l[i]), abs(r[i]))
                        val w = ((start + i) * 100 / d.rate).toInt()
                        if (w >= levels.size) levels = levels.copyOf(maxOf(w + 1, levels.size * 3 / 2))
                        if (v > levels[w]) levels[w] = v
                        if (w >= n) n = w + 1
                    }
                    last = start + k
                }) {
                if (++blocks % 32 == 0) {
                    if (cancelled()) throw CancellationException()
                    progress((last.toFloat() / total).coerceAtMost(1f))
                }
            }
            return levels.copyOf(n)
        }
    }

    /** Lê o arquivo inteiro e guarda o pico de cada um dos [buckets] trechos. */
    fun waveform(src: File, buckets: Int, cancelled: () -> Boolean, progress: (Float) -> Unit): Waveform {
        PcmDecoder(src.path).use { d ->
            val peaks = FloatArray(buckets)
            var durUs = d.durationUs
            var totalFrames = (durUs * d.rate / 1_000_000).coerceAtLeast(1)
            var last = 0L
            var max = 0f
            var blocks = 0
            var levels = FloatArray((durUs / 10_000 + 2).toInt().coerceAtLeast(16))
            var nLevels = 0
            while (d.read { start, l, r, n ->
                    if (start == 0L) totalFrames = (durUs * d.rate / 1_000_000).coerceAtLeast(1)
                    for (i in 0 until n) {
                        val b = ((start + i) * buckets / totalFrames).toInt().coerceIn(0, buckets - 1)
                        val v = maxOf(abs(l[i]), abs(r[i]))
                        if (v > peaks[b]) peaks[b] = v
                        if (v > max) max = v
                        val w = ((start + i) * 100 / d.rate).toInt()
                        if (w >= levels.size) levels = levels.copyOf(maxOf(w + 1, levels.size * 3 / 2))
                        if (v > levels[w]) levels[w] = v
                        if (w >= nLevels) nLevels = w + 1
                    }
                    last = start + n
                }) {
                if (++blocks % 32 == 0) {
                    if (cancelled()) throw CancellationException()
                    progress((last.toFloat() / totalFrames).coerceAtMost(1f))
                }
            }
            // Duração informada às vezes não bate com o decodificado: vale o que foi lido.
            if (last > 0) durUs = last * 1_000_000 / d.rate
            return Waveform(peaks, durUs / 1000, max, d.rate, d.bitrate, levels.copyOf(nLevels))
        }
    }

    /** Trechos mantidos: de [startMs] a [endMs], tirando os [cuts] (ordenados e sem sobreposição). */
    fun keepRanges(startMs: Long, endMs: Long, cuts: List<LongRange>): List<LongRange> {
        val out = ArrayList<LongRange>()
        var a = startMs
        for (c in cuts.sortedBy { it.first }) {
            if (c.last <= a) continue
            if (c.first >= endMs) break
            if (c.first > a) out.add(a until c.first)
            a = maxOf(a, c.last)
        }
        if (a < endMs) out.add(a until endMs)
        return out
    }

    /**
     * Silêncio: novo início e fim (sem o silêncio das pontas) e, com [middle], cortes nas pausas
     * de mais de 1,5 s (fica 0,25 s de cada lado). O limiar acompanha o chiado de fundo do
     * arquivo (entre −60 e −40 dBFS). Devolve null se não achar som.
     */
    fun silence(levels: FloatArray, startMs: Long, endMs: Long, middle: Boolean, minMs: Long = 1500, padMs: Long = 250): Triple<Long, Long, List<LongArray>>? {
        val a = (startMs / 10).toInt().coerceIn(0, levels.size)
        val b = (endMs / 10).toInt().coerceIn(a, levels.size)
        if (b - a < 2) return null
        val sorted = levels.copyOfRange(a, b).also { it.sort() }
        val thr = (sorted[sorted.size / 10] * 2.5f).coerceIn(0.001f, 0.01f)
        var first = -1
        var last = -1
        for (i in a until b) if (levels[i] > thr) {
            if (first < 0) first = i
            last = i
        }
        if (first < 0) return null
        val ns = maxOf(startMs, first * 10L - 100)
        val ne = minOf(endMs, last * 10L + 10 + 200)
        val cuts = ArrayList<LongArray>()
        if (middle) {
            var run = -1
            for (i in first..last + 1) {
                val quiet = i <= last && levels[i] <= thr
                if (quiet && run < 0) run = i
                if (!quiet && run >= 0) {
                    val ms0 = run * 10L
                    val ms1 = i * 10L
                    if (ms1 - ms0 >= minMs && ms1 - ms0 > 2 * padMs) cuts.add(longArrayOf(ms0 + padMs, ms1 - padMs))
                    run = -1
                }
            }
        }
        return Triple(ns, ne, cuts)
    }

    /** Quadros (na taxa [rate]) de trechos em ms. */
    fun toFrames(ranges: List<LongRange>, rate: Int): List<LongRange> =
        ranges.map { (it.first * rate / 1000) until ((it.last + 1) * rate / 1000) }

    /** Taxa de bits do MP3 novo a partir da do original. */
    fun kbpsFor(srcBitrate: Int, outRate: Int): Int {
        if (outRate < 32000) return 128 // MPEG-2: até 160
        val k = srcBitrate / 1000
        return when {
            k in 1..192 -> 192
            k in 193..256 -> 256
            else -> 320
        }
    }

    /**
     * Grava em [out] um MP3 com os trechos [keepMs] e os efeitos [fx]. [id3] vai no começo.
     * Com normalizar, o arquivo é lido duas vezes (a primeira só mede o pico).
     */
    fun toMp3(
        src: File, keepMs: List<LongRange>, fx: AudioFx, id3: ByteArray, srcBitrate: Int, out: File,
        cancelled: () -> Boolean, progress: (Float) -> Unit,
    ) {
        val passes = if (fx.normalize) 2 else 1
        var normGain = 1.0
        if (fx.normalize) {
            var peak = 0.0
            process(src, keepMs, fx, 1.0, cancelled, { progress(it / passes) }) { chain, l, r, n, _ ->
                for (i in 0 until n) {
                    val a = abs(chain.shape(0, l[i].toDouble()))
                    val b = if (r === l) a else abs(chain.shape(1, r[i].toDouble()))
                    if (a > peak) peak = a
                    if (b > peak) peak = b
                }
            }
            // Alvo −1 dBFS; no máximo +20 dB (silêncio não vira chiado).
            if (peak > 1e-6) normGain = (0.891 / peak).coerceAtMost(10.0)
        }
        out.outputStream().buffered(256 * 1024).use { o ->
            o.write(id3)
            var enc: Mp3Encoder? = null
            var post: PostChain? = null
            var li = IntArray(0)
            var ri = IntArray(0)
            var fl = FloatArray(0)
            var fr = FloatArray(0)
            process(src, keepMs, fx, normGain, cancelled, { progress(((passes - 1) + it) / passes) }) { chain, l, r, n, outPos ->
                val p = post ?: run {
                    val e = Mp3Encoder(chain.rate, chain.channels, kbpsFor(srcBitrate, Mp3Encoder.outRate(chain.rate))).also { enc = it }
                    PostChain(chain.rate, chain.channels, fx.noise, fx.speed, fx.pitchSemis) { pcm, frames ->
                        if (li.size < frames) {
                            li = IntArray(frames)
                            ri = IntArray(frames)
                        }
                        val ch = chain.channels
                        for (i in 0 until frames) {
                            li[i] = pcm[i * ch].toInt() shl 16
                            ri[i] = if (ch == 2) pcm[i * 2 + 1].toInt() shl 16 else li[i]
                        }
                        e.encode(li, ri, frames, o)
                    }.also { post = it }
                }
                if (fl.size < n) {
                    fl = FloatArray(n)
                    fr = FloatArray(n)
                }
                for (i in 0 until n) {
                    val env = chain.fx.envelope(outPos + i) * chain.fx.normGain
                    fl[i] = (chain.fx.shape(0, l[i].toDouble()) * env).toFloat()
                    if (chain.channels == 2) fr[i] = (chain.fx.shape(1, r[i].toDouble()) * env).toFloat()
                }
                p.feed(fl, if (chain.channels == 2) fr else fl, n)
            }
            post?.finish()
            (enc ?: throw java.io.IOException("nada para gravar")).finish(o)
        }
    }

    /** Cadeia já montada para a taxa e os canais do arquivo. */
    class Chain(val fx: FxChain, val rate: Int, val channels: Int) {
        fun shape(ch: Int, x: Double) = fx.shape(ch, x)
    }

    /**
     * Decodifica e entrega só os quadros mantidos, em sequência, já com a posição de saída.
     * Os quadros de um bloco que caem fora são descartados; o bloco é dividido nos cortes.
     */
    private fun process(
        src: File, keepMs: List<LongRange>, fx: AudioFx, normGain: Double,
        cancelled: () -> Boolean, progress: (Float) -> Unit,
        sink: (Chain, FloatArray, FloatArray, Int, Long) -> Unit,
    ) {
        PcmDecoder(src.path).use { d ->
            var chain: Chain? = null
            var keep: List<LongRange> = emptyList()
            var totalOut = 0L
            var ki = 0
            var outPos = 0L
            var bl = FloatArray(0)
            var br = FloatArray(0)
            var blocks = 0
            // Pula direto para o primeiro trecho (o começo cortado não precisa ser decodificado).
            val first = keepMs.firstOrNull()?.first ?: return
            if (first > 2000) d.seekTo((first - 1000) * 1000)
            while (d.read { start, l, r, n ->
                    val c = chain ?: run {
                        keep = toFrames(keepMs, d.rate)
                        totalOut = keep.sumOf { it.last - it.first + 1 }
                        val joins = LongArray(keep.size + 1)
                        var acc = 0L
                        for (i in keep.indices) {
                            joins[i] = acc
                            acc += keep[i].last - keep[i].first + 1
                        }
                        joins[keep.size] = acc
                        Chain(FxChain(fx, d.rate, d.channels, totalOut, joins, normGain), d.rate, d.channels).also { chain = it }
                    }
                    var i = 0
                    while (i < n && ki < keep.size) {
                        val f = start + i
                        val k = keep[ki]
                        if (f > k.last) {
                            ki++
                            continue
                        }
                        if (f < k.first) {
                            i += (k.first - f).coerceAtMost((n - i).toLong()).toInt()
                            continue
                        }
                        val m = minOf((k.last - f + 1), (n - i).toLong()).toInt()
                        if (bl.size < m) {
                            bl = FloatArray(m)
                            br = FloatArray(m)
                        }
                        System.arraycopy(l, i, bl, 0, m)
                        if (r !== l) System.arraycopy(r, i, br, 0, m)
                        sink(c, bl, if (r === l) bl else br, m, outPos)
                        outPos += m
                        i += m
                    }
                    if (++blocks % 32 == 0) {
                        if (cancelled()) throw CancellationException()
                        if (totalOut > 0) progress((outPos.toFloat() / totalOut).coerceAtMost(1f))
                    }
                }) {
                if (chain != null && ki >= keep.size) break
            }
        }
    }
}
