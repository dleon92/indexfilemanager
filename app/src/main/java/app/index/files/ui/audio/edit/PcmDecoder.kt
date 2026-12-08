package app.index.files.ui.audio.edit

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.Closeable
import java.io.IOException
import java.nio.ByteOrder

/**
 * Decodifica a trilha de áudio de um arquivo para PCM em float (−1..1), no máximo dois canais
 * (mais que isso é mixado para estéreo). Lê em blocos, em ordem; [seekTo] pula para um ponto.
 */
class PcmDecoder(open: (MediaExtractor) -> Unit) : Closeable {

    constructor(path: String) : this({ it.setDataSource(path) })


    private val ex = MediaExtractor()
    private val codec: MediaCodec
    private val info = MediaCodec.BufferInfo()
    private var inputDone = false
    private var outputDone = false
    private var floatPcm = false
    private var srcChannels: Int

    var rate: Int
        private set
    /** Canais na saída (1 ou 2). */
    var channels: Int
        private set
    val durationUs: Long
    /** Taxa de bits do original (bit/s), 0 se não informada. */
    val bitrate: Int
    val mime: String

    /** Quadro (amostra por canal) do próximo bloco. -1 = pegar do tempo do bloco (depois de seek). */
    private var nextFrame = 0L

    private var left = FloatArray(0)
    private var right = FloatArray(0)

    init {
        open(ex)
        var track = -1
        for (i in 0 until ex.trackCount) {
            if (ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                track = i
                break
            }
        }
        if (track < 0) {
            ex.release()
            throw IOException("sem trilha de áudio")
        }
        ex.selectTrack(track)
        val f = ex.getTrackFormat(track)
        mime = f.getString(MediaFormat.KEY_MIME)!!
        rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        srcChannels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        channels = srcChannels.coerceIn(1, 2)
        durationUs = if (f.containsKey(MediaFormat.KEY_DURATION)) f.getLong(MediaFormat.KEY_DURATION) else 0L
        bitrate = if (f.containsKey(MediaFormat.KEY_BIT_RATE)) f.getInteger(MediaFormat.KEY_BIT_RATE) else 0
        codec = try {
            MediaCodec.createDecoderByType(mime)
        } catch (e: Exception) {
            ex.release()
            throw IOException("formato de áudio sem decodificador ($mime)")
        }
        try {
            codec.configure(f, null, null, 0)
            codec.start()
        } catch (e: Exception) {
            codec.release()
            ex.release()
            throw IOException("não foi possível decodificar ($mime)")
        }
    }

    /** Vai para [us] (ou um pouco antes: o próximo bloco diz onde começa). */
    fun seekTo(us: Long) {
        ex.seekTo(us, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        codec.flush()
        inputDone = false
        outputDone = false
        nextFrame = -1
    }

    /**
     * Entrega o próximo bloco: [block](primeiro quadro, esquerdo, direito, quantidade).
     * Mono: direito é o mesmo vetor do esquerdo. Devolve false no fim do arquivo.
     */
    fun read(block: (Long, FloatArray, FloatArray, Int) -> Unit): Boolean {
        while (!outputDone) {
            if (!inputDone) {
                val ii = codec.dequeueInputBuffer(5_000)
                if (ii >= 0) {
                    val buf = codec.getInputBuffer(ii)!!
                    val n = ex.readSampleData(buf, 0)
                    if (n < 0) {
                        codec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        codec.queueInputBuffer(ii, 0, n, ex.sampleTime, 0)
                        ex.advance()
                    }
                }
            }
            val oi = codec.dequeueOutputBuffer(info, 5_000)
            when {
                oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val of = codec.outputFormat
                    rate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    srcChannels = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    channels = srcChannels.coerceIn(1, 2)
                    floatPcm = of.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                        of.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                }
                oi >= 0 -> {
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    val buf = codec.getOutputBuffer(oi)
                    var frames = 0
                    if (buf != null && info.size > 0) {
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        buf.order(ByteOrder.nativeOrder())
                        val bytesPer = if (floatPcm) 4 else 2
                        frames = info.size / (bytesPer * srcChannels)
                        if (left.size < frames) {
                            left = FloatArray(frames)
                            right = FloatArray(frames)
                        }
                        if (floatPcm) {
                            val fb = buf.asFloatBuffer()
                            for (i in 0 until frames) mix(i) { fb.get() }
                        } else {
                            val sb = buf.asShortBuffer()
                            for (i in 0 until frames) mix(i) { sb.get() / 32768f }
                        }
                    }
                    codec.releaseOutputBuffer(oi, false)
                    if (frames > 0) {
                        if (nextFrame < 0) nextFrame = info.presentationTimeUs * rate / 1_000_000
                        val start = nextFrame
                        nextFrame += frames
                        block(start, left, if (channels == 1) left else right, frames)
                        return true
                    }
                }
            }
        }
        return false
    }

    /** Junta os canais do quadro [i] em um ou dois. */
    private inline fun mix(i: Int, next: () -> Float) {
        when (srcChannels) {
            1 -> left[i] = next()
            2 -> {
                left[i] = next()
                right[i] = next()
            }
            else -> {
                // 5.1 e afins: pares alternados para cada lado, e o resto dividido.
                var l = 0f
                var r = 0f
                for (c in 0 until srcChannels) {
                    val v = next()
                    when {
                        c == 0 -> l += v
                        c == 1 -> r += v
                        c % 2 == 0 -> l += v * 0.5f
                        else -> r += v * 0.5f
                    }
                }
                left[i] = l.coerceIn(-1f, 1f)
                right[i] = r.coerceIn(-1f, 1f)
            }
        }
    }

    override fun close() {
        runCatching { codec.stop() }
        runCatching { codec.release() }
        runCatching { ex.release() }
    }
}
