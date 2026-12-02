package app.index.files.ui.audio.edit

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/** Estilos (equalização em três ou quatro faixas, filtros RBJ). */
enum class AudioStyle(val bands: List<Band>) {
    NORMAL(emptyList()),
    JAZZ(listOf(Band.low(120.0, 3.0), Band.peak(1000.0, -1.0, 0.8), Band.peak(2500.0, 1.5, 1.0), Band.high(6000.0, 2.0))),
    METAL(listOf(Band.low(90.0, 5.0), Band.peak(800.0, -3.0, 0.9), Band.high(5000.0, 4.0))),
    BOSSA(listOf(Band.low(150.0, 2.0), Band.peak(3000.0, -1.5, 0.9), Band.high(10000.0, 1.5))),
    RADIO(listOf(Band.low(100.0, -3.0), Band.peak(2500.0, 3.0, 0.9), Band.high(6000.0, 5.0))),
    BASS(listOf(Band.low(100.0, 7.0), Band.peak(300.0, -1.0, 1.0))),
    VOICE(listOf(Band.low(120.0, -6.0), Band.peak(3000.0, 4.0, 1.0), Band.high(10000.0, -1.0))),
    ACOUSTIC(listOf(Band.low(100.0, 2.0), Band.peak(400.0, -1.5, 1.0), Band.peak(3000.0, 2.0, 1.0), Band.high(10000.0, 2.0))),
    ELECTRONIC(listOf(Band.low(60.0, 6.0), Band.peak(1000.0, -2.0, 0.9), Band.peak(5000.0, 1.0, 1.0), Band.high(8000.0, 4.0)));

    /** Redução antes dos filtros para os reforços não estourarem. */
    val preampDb: Double get() = -(bands.maxOfOrNull { it.gainDb }?.coerceAtLeast(0.0) ?: 0.0) * 0.6

    class Band(val type: Int, val freq: Double, val gainDb: Double, val q: Double) {
        companion object {
            const val LOW = 0
            const val PEAK = 1
            const val HIGH = 2
            fun low(f: Double, g: Double) = Band(LOW, f, g, 0.707)
            fun peak(f: Double, g: Double, q: Double) = Band(PEAK, f, g, q)
            fun high(f: Double, g: Double) = Band(HIGH, f, g, 0.707)
        }
    }
}

/** Biquad (forma direta I) de um canal. */
class Biquad(band: AudioStyle.Band, rate: Int) {
    private val b0: Double
    private val b1: Double
    private val b2: Double
    private val a1: Double
    private val a2: Double
    private var x1 = 0.0
    private var x2 = 0.0
    private var y1 = 0.0
    private var y2 = 0.0

    init {
        val f = band.freq.coerceAtMost(rate * 0.45)
        val a = 10.0.pow(band.gainDb / 40)
        val w = 2 * PI * f / rate
        val cw = cos(w)
        val alpha = sin(w) / (2 * band.q)
        val nb0: Double
        val nb1: Double
        val nb2: Double
        val na0: Double
        val na1: Double
        val na2: Double
        when (band.type) {
            AudioStyle.Band.LOW -> {
                val s = 2 * sqrt(a) * alpha
                nb0 = a * ((a + 1) - (a - 1) * cw + s)
                nb1 = 2 * a * ((a - 1) - (a + 1) * cw)
                nb2 = a * ((a + 1) - (a - 1) * cw - s)
                na0 = (a + 1) + (a - 1) * cw + s
                na1 = -2 * ((a - 1) + (a + 1) * cw)
                na2 = (a + 1) + (a - 1) * cw - s
            }
            AudioStyle.Band.HIGH -> {
                val s = 2 * sqrt(a) * alpha
                nb0 = a * ((a + 1) + (a - 1) * cw + s)
                nb1 = -2 * a * ((a - 1) + (a + 1) * cw)
                nb2 = a * ((a + 1) + (a - 1) * cw - s)
                na0 = (a + 1) - (a - 1) * cw + s
                na1 = 2 * ((a - 1) - (a + 1) * cw)
                na2 = (a + 1) - (a - 1) * cw - s
            }
            else -> {
                nb0 = 1 + alpha * a
                nb1 = -2 * cw
                nb2 = 1 - alpha * a
                na0 = 1 + alpha / a
                na1 = -2 * cw
                na2 = 1 - alpha / a
            }
        }
        b0 = nb0 / na0
        b1 = nb1 / na0
        b2 = nb2 / na0
        a1 = na1 / na0
        a2 = na2 / na0
    }

    fun process(x: Double): Double {
        val y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
        x2 = x1
        x1 = x
        y2 = y1
        y1 = y
        return y
    }

    fun reset() {
        x1 = 0.0; x2 = 0.0; y1 = 0.0; y2 = 0.0
    }
}

/** O que o editor aplica ao som (além dos cortes). */
data class AudioFx(
    val gainDb: Float = 0f,
    val style: AudioStyle = AudioStyle.NORMAL,
    val fadeInMs: Int = 0,
    val fadeOutMs: Int = 0,
    val normalize: Boolean = false,
    /** Velocidade (0,5 a 2) sem mudar o tom. */
    val speed: Float = 1f,
    /** Tom em semitons (sem mudar a velocidade). */
    val pitchSemis: Int = 0,
    /** Filtro de ruído: 0 = desligado, 1 = leve, 2 = forte. */
    val noise: Int = 0,
    /** Eco: atraso em ms (0 = sem eco) e intensidade 0..100. */
    val echoMs: Int = 0,
    val echoAmt: Int = 0,
    /** Reverb: tamanho da sala 0..100 e quantidade 0..100 (0 = sem reverb). */
    val reverbRoom: Int = 50,
    val reverbAmt: Int = 0,
) {
    val hasEcho get() = echoMs > 0 && echoAmt > 0
    val hasReverb get() = reverbAmt > 0

    /** Só cortes: um MP3 pode ser cortado sem regravar. */
    val isPlain: Boolean get() = gainDb == 0f && style == AudioStyle.NORMAL && fadeInMs == 0 && fadeOutMs == 0 &&
        !normalize && speed == 1f && pitchSemis == 0 && noise == 0 && !hasEcho && !hasReverb
}

/**
 * Cadeia de processamento, amostra a amostra, na linha do tempo de saída (já sem os cortes).
 * [totalOut] = quadros de saída (para o fade out); [joins] = posições de saída das emendas,
 * suavizadas em poucos milissegundos para não estalar.
 */
class FxChain(
    private val fx: AudioFx,
    private val rate: Int,
    private val channels: Int,
    private val totalOut: Long,
    private val joins: LongArray,
    /** Ganho extra da normalização (1 = nenhum). */
    var normGain: Double = 1.0,
) {
    private val filters = Array(channels) { fx.style.bands.map { Biquad(it, rate) } }
    private val echo = if (fx.hasEcho) Array(channels) { Echo(rate, fx.echoMs, fx.echoAmt) } else null
    private val reverb = if (fx.hasReverb) Array(channels) { Reverb(rate, fx.reverbRoom, fx.reverbAmt, it) } else null
    private val gain = 10.0.pow((fx.gainDb + fx.style.preampDb) / 20)
    private val fadeIn = fx.fadeInMs.toLong() * rate / 1000
    private val fadeOut = fx.fadeOutMs.toLong() * rate / 1000
    private val joinRamp = (rate * 0.006).toLong().coerceAtLeast(1)
    private var nextJoin = 0

    /** Ganho do envelope (fades e emendas) no quadro de saída [pos]. */
    fun envelope(pos: Long): Double {
        var e = 1.0
        if (fadeIn > 0 && pos < fadeIn) e *= pos.toDouble() / fadeIn
        if (fadeOut > 0 && pos >= totalOut - fadeOut) e *= ((totalOut - pos).toDouble() / fadeOut).coerceIn(0.0, 1.0)
        while (nextJoin < joins.size && joins[nextJoin] + joinRamp < pos) nextJoin++
        if (nextJoin < joins.size) {
            val d = abs(pos - joins[nextJoin])
            if (d < joinRamp) e *= d.toDouble() / joinRamp
        }
        return e
    }

    /** Filtros e ganho, sem envelope nem limitador (usado também para medir o pico). */
    fun shape(ch: Int, x: Double): Double {
        var y = x * gain
        for (f in filters[ch]) y = f.process(y)
        echo?.let { y = it[ch].process(y) }
        reverb?.let { y = it[ch].process(y) }
        return y
    }

    fun reset() {
        filters.forEach { l -> l.forEach { it.reset() } }
        nextJoin = 0
    }

    companion object {
        /** Limitador suave: linear até 0,9 e curva até 1. */
        fun limit(x: Double): Double {
            val a = abs(x)
            if (a <= 0.9) return x
            val y = 0.9 + 0.1 * tanh((a - 0.9) / 0.1)
            return if (x < 0) -y else y
        }
    }
}

/** Eco: atraso com realimentação (as repetições vão sumindo). */
class Echo(rate: Int, delayMs: Int, amount: Int) {
    private val buf = DoubleArray((rate.toLong() * delayMs / 1000).toInt().coerceAtLeast(1))
    private var i = 0
    private val mix = 0.7 * amount / 100
    private val fb = 0.65 * amount / 100

    fun process(x: Double): Double {
        val d = buf[i]
        buf[i] = x + d * fb
        if (++i == buf.size) i = 0
        return x + d * mix
    }
}

/**
 * Reverb de sala (Schroeder/Freeverb): 4 filtros pente com amortecimento em paralelo e 2 passa-tudo
 * em série. O canal direito usa atrasos um pouco diferentes (som mais aberto).
 */
class Reverb(rate: Int, room: Int, amount: Int, channel: Int) {
    private val scale = rate / 44100.0
    private val spread = if (channel == 1) 23 else 0
    private val combs = intArrayOf(1116, 1188, 1277, 1356).map { DoubleArray(((it + spread) * scale).toInt().coerceAtLeast(1)) }
    private val combPos = IntArray(4)
    private val combStore = DoubleArray(4)
    private val alls = intArrayOf(556, 441).map { DoubleArray(((it + spread) * scale).toInt().coerceAtLeast(1)) }
    private val allPos = IntArray(2)
    private val feedback = 0.70 + 0.28 * room / 100
    private val damp = 0.35
    private val wet = 1.2 * amount / 100

    fun process(x: Double): Double {
        val input = x * 0.05
        var out = 0.0
        for (k in 0 until 4) {
            val b = combs[k]
            val p = combPos[k]
            val y = b[p]
            combStore[k] = y * (1 - damp) + combStore[k] * damp
            b[p] = input + combStore[k] * feedback
            combPos[k] = if (p + 1 == b.size) 0 else p + 1
            out += y
        }
        for (k in 0 until 2) {
            val b = alls[k]
            val p = allPos[k]
            val bo = b[p]
            val y = -out + bo
            b[p] = out + bo * 0.5
            allPos[k] = if (p + 1 == b.size) 0 else p + 1
            out = y
        }
        return x + out * wet
    }
}
