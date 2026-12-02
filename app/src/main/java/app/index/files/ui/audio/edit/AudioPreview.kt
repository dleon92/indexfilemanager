package app.index.files.ui.audio.edit

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import java.io.File
import kotlin.math.roundToInt

/**
 * Prévia: toca do ponto [fromMs] até o fim, pulando os cortes e com os efeitos. A normalização é
 * aproximada pelo pico da forma de onda (a gravação mede de verdade).
 */
class AudioPreview(
    private val src: File,
    private val keepMs: List<LongRange>,
    private val fx: AudioFx,
    private val wavePeak: Float,
    private val fromMs: Long,
    private val onEnd: () -> Unit,
) {
    @Volatile private var stopped = false
    @Volatile private var track: AudioTrack? = null
    private val thread = Thread(::run, "audio-preview")

    /** (quadros já escritos no AudioTrack, quadro de origem correspondente) em cada emenda. */
    private val marks = ArrayList<LongArray>()
    @Volatile private var rate = 44100

    fun start() = thread.start()

    fun stop() {
        stopped = true
        runCatching { track?.pause() }
        runCatching { track?.flush() }
    }

    /** Posição tocando agora, em ms do arquivo original (−1 se ainda não começou). */
    fun positionMs(): Long {
        val t = track ?: return -1
        val head = runCatching { t.playbackHeadPosition.toLong() and 0xFFFFFFFFL }.getOrDefault(0L)
        synchronized(marks) {
            val m = marks.lastOrNull { it[0] <= head } ?: return -1
            return (m[1] + ((head - m[0]) * fx.speed).toLong()) * 1000 / rate
        }
    }

    private fun run() {
        try {
            PcmDecoder(src.path).use { d ->
                val startMs = keepMs.firstOrNull { it.last >= fromMs }?.let { maxOf(it.first, fromMs) } ?: return
                d.seekTo(startMs * 1000)
                var t: AudioTrack? = null
                var chain: FxChain? = null
                var keep: List<LongRange> = emptyList()
                var ki = 0
                var written = 0L
                var lastSrc = -2L
                var post: PostChain? = null
                var fl = FloatArray(0)
                var fr = FloatArray(0)
                /** Quadros de origem já entregues (a saída anda na proporção da velocidade). */
                var inFed = 0L
                val norm = if (fx.normalize && wavePeak > 1e-4f) (0.891 / wavePeak).coerceAtMost(10.0) else 1.0
                while (!stopped && d.read { start, l, r, n ->
                        val ch = d.channels
                        if (t == null) {
                            rate = d.rate
                            keep = AudioRender.toFrames(keepMs, d.rate)
                            val total = keep.sumOf { it.last - it.first + 1 }
                            val joins = LongArray(keep.size + 1)
                            var acc = 0L
                            for (i in keep.indices) {
                                joins[i] = acc
                                acc += keep[i].last - keep[i].first + 1
                            }
                            joins[keep.size] = acc
                            chain = FxChain(fx, d.rate, ch, total, joins, norm)
                            val fmt = AudioFormat.Builder()
                                .setSampleRate(d.rate)
                                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                .setChannelMask(if (ch == 2) AudioFormat.CHANNEL_OUT_STEREO else AudioFormat.CHANNEL_OUT_MONO)
                                .build()
                            val min = AudioTrack.getMinBufferSize(d.rate, if (ch == 2) AudioFormat.CHANNEL_OUT_STEREO else AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
                            t = AudioTrack.Builder()
                                .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                                .setAudioFormat(fmt)
                                .setBufferSizeInBytes(maxOf(min * 2, d.rate * ch))
                                .setTransferMode(AudioTrack.MODE_STREAM)
                                .build()
                            track = t
                            t!!.play()
                            val tr = t!!
                            post = PostChain(d.rate, ch, fx.noise, fx.speed, fx.pitchSemis) { pcm, frames ->
                                var off = 0
                                while (off < frames * ch && !stopped) {
                                    val w = tr.write(pcm, off, frames * ch - off)
                                    if (w <= 0) break
                                    off += w
                                }
                                written += frames
                            }
                        }
                        val c = chain!!
                        var i = 0
                        while (i < n && ki < keep.size && !stopped) {
                            val f = start + i
                            val k = keep[ki]
                            if (f > k.last) { ki++; continue }
                            val from = maxOf(k.first, startMs * d.rate / 1000)
                            if (f < from) {
                                i += (from - f).coerceAtMost((n - i).toLong()).toInt()
                                continue
                            }
                            // Posição de saída do quadro f (para fades e emendas).
                            val outPos = outBase(keep, ki) + (f - k.first)
                            val m = minOf(k.last - f + 1, (n - i).toLong()).toInt()
                            if (f != lastSrc + 1) synchronized(marks) { marks.add(longArrayOf((inFed / fx.speed).toLong(), f)) }
                            if (fl.size < m) {
                                fl = FloatArray(m)
                                fr = FloatArray(m)
                            }
                            for (j in 0 until m) {
                                val env = c.envelope(outPos + j) * c.normGain
                                fl[j] = (c.shape(0, l[i + j].toDouble()) * env).toFloat()
                                if (ch == 2) fr[j] = (c.shape(1, r[i + j].toDouble()) * env).toFloat()
                            }
                            post!!.feed(fl, if (ch == 2) fr else fl, m)
                            inFed += m
                            lastSrc = f + m - 1
                            i += m
                        }
                    } && ki < keep.size) Unit
                if (!stopped) post?.finish()
                // Espera o que ficou no buffer terminar de tocar.
                val tt = t
                if (tt != null && !stopped) {
                    var guard = 0
                    while (!stopped && (tt.playbackHeadPosition.toLong() and 0xFFFFFFFFL) < written && guard++ < 400) Thread.sleep(25)
                }
                runCatching { tt?.stop() }
                runCatching { tt?.release() }
                track = null
            }
        } catch (e: Exception) {
            e.printStackTrace()
        } finally {
            onEnd()
        }
    }

    private fun outBase(keep: List<LongRange>, ki: Int): Long {
        var acc = 0L
        for (i in 0 until ki) acc += keep[i].last - keep[i].first + 1
        return acc
    }
}
