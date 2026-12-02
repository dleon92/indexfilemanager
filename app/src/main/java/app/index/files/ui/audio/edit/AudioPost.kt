package app.index.files.ui.audio.edit

import android.media.AudioFormat
import androidx.annotation.OptIn
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Fim da cadeia, em blocos: filtro de ruído → limitador → 16 bits → velocidade e tom (Sonic, do
 * Media3, o mesmo do player) → [sink] (amostras intercaladas, quadros).
 */
@OptIn(UnstableApi::class)
class PostChain(
    rate: Int,
    private val channels: Int,
    noise: Int,
    speed: Float,
    pitchSemis: Int,
    private val sink: (ShortArray, Int) -> Unit,
) {
    private val den = if (noise > 0) Denoiser(channels, noise) else null
    private val sonic: SonicAudioProcessor? =
        if (speed != 1f || pitchSemis != 0) SonicAudioProcessor().apply {
            setSpeed(speed)
            setPitch(2.0.pow(pitchSemis / 12.0).toFloat())
            configure(AudioProcessor.AudioFormat(rate, channels, AudioFormat.ENCODING_PCM_16BIT))
            flush()
        } else null
    private var pcm = ShortArray(0)
    private var bb: ByteBuffer = ByteBuffer.allocateDirect(0)
    private var outS = ShortArray(0)

    /** [l]/[r]: já com ganho, filtros e envelope (antes do limitador). Mono: r === l. */
    fun feed(l: FloatArray, r: FloatArray, n: Int) {
        val d = den
        if (d != null) d.process(l, r, n) { a, b, m -> emit(a, b, m) } else emit(l, r, n)
    }

    fun finish() {
        den?.flush { a, b, m -> emit(a, b, m) }
        sonic?.let {
            it.queueEndOfStream()
            drain(it)
        }
    }

    private fun emit(l: FloatArray, r: FloatArray, n: Int) {
        if (n <= 0) return
        val total = n * channels
        if (pcm.size < total) pcm = ShortArray(total)
        for (i in 0 until n) {
            pcm[i * channels] = (FxChain.limit(l[i].toDouble()) * 32767).roundToInt().toShort()
            if (channels == 2) pcm[i * 2 + 1] = (FxChain.limit(r[i].toDouble()) * 32767).roundToInt().toShort()
        }
        val s = sonic
        if (s == null) {
            sink(pcm, n)
            return
        }
        if (bb.capacity() < total * 2) bb = ByteBuffer.allocateDirect(total * 2).order(ByteOrder.nativeOrder())
        bb.clear()
        bb.asShortBuffer().put(pcm, 0, total)
        bb.limit(total * 2)
        while (bb.hasRemaining()) {
            s.queueInput(bb)
            drain(s)
        }
    }

    private fun drain(s: SonicAudioProcessor) {
        while (true) {
            val o = s.output
            if (!o.hasRemaining()) return
            val shorts = o.remaining() / 2
            if (outS.size < shorts) outS = ShortArray(shorts)
            o.order(ByteOrder.nativeOrder()).asShortBuffer().get(outS, 0, shorts)
            o.position(o.limit())
            sink(outS, shorts / channels)
        }
    }
}

/**
 * Redução de ruído por subtração espectral (STFT de 1024 pontos, salto de 512, janela raiz de
 * Hann). O ruído de cada faixa é o mínimo da energia nos últimos ~3 s (estatística de mínimos):
 * o que fica sempre por baixo (chiado, ventilador) sai; voz e instrumentos passam.
 * [strength]: 1 = leve, 2 = forte.
 */
class Denoiser(private val channels: Int, strength: Int) {
    private val n = 1024
    private val hop = n / 2
    private val bins = n / 2 + 1
    private val over = if (strength >= 2) 3.0 else 1.6
    private val floor = if (strength >= 2) 0.08 else 0.25
    private val win = DoubleArray(n) { sqrt(0.5 - 0.5 * cos(2 * PI * it / n)) }

    private inner class Ch {
        val inBuf = DoubleArray(n)
        var fill = n - hop // começa com zeros (atraso de n - hop)
        val acc = DoubleArray(n)
        val smooth = DoubleArray(bins)
        val gain = DoubleArray(bins) { 1.0 }
        val minCur = DoubleArray(bins) { Double.MAX_VALUE }
        val hist = Array(SUBS) { DoubleArray(bins) { Double.MAX_VALUE } }
        var frames = 0
        val re = DoubleArray(n)
        val im = DoubleArray(n)
    }

    private val ch = Array(channels) { Ch() }
    private var outL = FloatArray(hop)
    private var outR = FloatArray(hop)
    /** Amostras de saída a descartar (o atraso inicial) e quanto entrou/saiu, para o final. */
    private var skip = (n - hop).toLong()
    private var inCount = 0L
    private var outCount = 0L

    fun process(l: FloatArray, r: FloatArray, count: Int, out: (FloatArray, FloatArray, Int) -> Unit) {
        inCount += count
        var i = 0
        while (i < count) {
            val c0 = ch[0]
            val take = minOf(n - c0.fill, count - i)
            for (c in 0 until channels) {
                val src = if (c == 0) l else r
                val st = ch[c]
                for (k in 0 until take) st.inBuf[st.fill + k] = src[i + k].toDouble()
                st.fill += take
            }
            i += take
            if (c0.fill == n) frame(out)
        }
    }

    /** Empurra o que ficou no meio (com zeros) e entrega até o tamanho da entrada. */
    fun flush(out: (FloatArray, FloatArray, Int) -> Unit) {
        var guard = 0
        while (outCount < inCount && guard++ < 8) {
            val need = n - ch[0].fill
            for (st in ch) {
                for (k in 0 until need) st.inBuf[st.fill + k] = 0.0
                st.fill = n
            }
            frame(out)
        }
    }

    private fun frame(out: (FloatArray, FloatArray, Int) -> Unit) {
        for (c in 0 until channels) {
            val st = ch[c]
            for (k in 0 until n) {
                st.re[k] = st.inBuf[k] * win[k]
                st.im[k] = 0.0
            }
            fft(st.re, st.im, false)
            st.frames++
            val warm = (st.frames.toDouble() / (SUBS * SUB_LEN)).coerceAtMost(1.0)
            for (b in 0 until bins) {
                val p = st.re[b] * st.re[b] + st.im[b] * st.im[b]
                st.smooth[b] = 0.7 * st.smooth[b] + 0.3 * p
                if (st.smooth[b] < st.minCur[b]) st.minCur[b] = st.smooth[b]
                var mn = st.minCur[b]
                for (h in st.hist) if (h[b] < mn) mn = h[b]
                val noise = mn * 1.5 * warm
                val g = if (p <= 1e-20) floor else (1 - over * noise / p).coerceIn(floor, 1.0)
                // Suaviza no tempo (menos "ruído musical").
                st.gain[b] = 0.5 * st.gain[b] + 0.5 * g
                val gg = st.gain[b]
                st.re[b] *= gg
                st.im[b] *= gg
                if (b in 1 until n / 2) {
                    st.re[n - b] *= gg
                    st.im[n - b] *= gg
                }
            }
            if (st.frames % SUB_LEN == 0) {
                val h = st.hist[(st.frames / SUB_LEN) % SUBS]
                System.arraycopy(st.minCur, 0, h, 0, bins)
                java.util.Arrays.fill(st.minCur, Double.MAX_VALUE)
            }
            fft(st.re, st.im, true)
            for (k in 0 until n) st.acc[k] += st.re[k] * win[k]
            val dst = if (c == 0) outL else outR
            for (k in 0 until hop) dst[k] = st.acc[k].toFloat()
            System.arraycopy(st.acc, hop, st.acc, 0, n - hop)
            java.util.Arrays.fill(st.acc, n - hop, n, 0.0)
            System.arraycopy(st.inBuf, hop, st.inBuf, 0, n - hop)
            st.fill = n - hop
        }
        var off = 0
        var m = hop
        if (skip > 0) {
            off = minOf(skip, hop.toLong()).toInt()
            skip -= off
            m -= off
        }
        m = minOf(m.toLong(), inCount - outCount).toInt()
        if (m <= 0) return
        if (off > 0) {
            System.arraycopy(outL, off, outL, 0, m)
            if (channels == 2) System.arraycopy(outR, off, outR, 0, m)
        }
        outCount += m
        out(outL, if (channels == 2) outR else outL, m)
    }

    companion object {
        private const val SUBS = 8
        private const val SUB_LEN = 32

        /** FFT complexa radix-2 no lugar ([inverse] já divide por n). */
        fun fft(re: DoubleArray, im: DoubleArray, inverse: Boolean) {
            val n = re.size
            var j = 0
            for (i in 1 until n) {
                var bit = n shr 1
                while (j and bit != 0) {
                    j = j xor bit
                    bit = bit shr 1
                }
                j = j xor bit
                if (i < j) {
                    var t = re[i]; re[i] = re[j]; re[j] = t
                    t = im[i]; im[i] = im[j]; im[j] = t
                }
            }
            var len = 2
            while (len <= n) {
                val ang = 2 * PI / len * (if (inverse) 1 else -1)
                val wr = cos(ang)
                val wi = sin(ang)
                var i = 0
                while (i < n) {
                    var cr = 1.0
                    var ci = 0.0
                    for (k in 0 until len / 2) {
                        val ar = re[i + k + len / 2] * cr - im[i + k + len / 2] * ci
                        val ai = re[i + k + len / 2] * ci + im[i + k + len / 2] * cr
                        re[i + k + len / 2] = re[i + k] - ar
                        im[i + k + len / 2] = im[i + k] - ai
                        re[i + k] += ar
                        im[i + k] += ai
                        val nr = cr * wr - ci * wi
                        ci = cr * wi + ci * wr
                        cr = nr
                    }
                    i += len
                }
                len = len shl 1
            }
            if (inverse) for (i in 0 until n) {
                re[i] /= n
                im[i] /= n
            }
        }
    }
}
