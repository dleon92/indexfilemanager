package app.index.files.ui.video.edit

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.CancellationException

/**
 * Corte rápido, sem recodificar: copia as amostras do vídeo e do som (MediaExtractor →
 * MediaMuxer). Cada trecho começa no quadro-chave anterior ao ponto pedido; é quase tão rápido
 * quanto copiar o arquivo e não perde qualidade. Junta trechos de vários arquivos quando eles
 * têm exatamente o mesmo formato.
 */
object FastCut {

    class Seg(val uri: Uri, val fromMs: Long, val toMs: Long)

    /** Contêiner de saída do corte rápido para o vídeo [mime] (e extensão). */
    fun container(videoMime: String, audioOnly: Boolean): Pair<Int, String> = when {
        audioOnly -> MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4 to "m4a"
        videoMime == "video/x-vnd.on2.vp8" || videoMime == "video/x-vnd.on2.vp9" ->
            MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM to "webm"
        videoMime == "video/3gpp" -> MediaMuxer.OutputFormat.MUXER_OUTPUT_3GPP to "3gp"
        else -> MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4 to "mp4"
    }

    /** O vídeo dá para cortar sem recodificar? (codecs que o MediaMuxer grava) */
    fun supports(info: VideoInfo): Boolean {
        val v = info.videoMime in setOf(
            "video/avc", "video/hevc", "video/mp4v-es", "video/3gpp", "video/x-vnd.on2.vp8", "video/x-vnd.on2.vp9",
        )
        val webm = info.videoMime.startsWith("video/x-vnd.on2")
        val a = info.audioMime == null || if (webm) info.audioMime in setOf("audio/vorbis", "audio/opus")
        else info.audioMime in setOf("audio/mp4a-latm", "audio/3gpp", "audio/amr-wb")
        return v && a
    }

    /** O som pode ir para .m4a sem recodificar? (AAC) */
    fun audioCopyOk(info: VideoInfo) = info.audioMime == "audio/mp4a-latm"

    /** Vários arquivos podem ser juntados sem recodificar? (mesmos codecs e parâmetros) */
    fun sameFormat(ctx: Context, uris: List<Uri>): Boolean {
        if (uris.size < 2) return true
        val sigs = uris.distinct().map { signature(ctx, it) ?: return false }
        return sigs.all { it == sigs[0] }
    }

    private fun signature(ctx: Context, uri: Uri): String? {
        val ex = MediaExtractor()
        return try {
            ex.setDataSource(ctx, uri, null)
            val sb = StringBuilder()
            for (i in 0 until ex.trackCount) {
                val f = ex.getTrackFormat(i)
                val m = f.getString(MediaFormat.KEY_MIME) ?: continue
                if (!m.startsWith("video/") && !m.startsWith("audio/")) continue
                sb.append(m).append('|')
                for (k in listOf(MediaFormat.KEY_WIDTH, MediaFormat.KEY_HEIGHT, MediaFormat.KEY_SAMPLE_RATE, MediaFormat.KEY_CHANNEL_COUNT, "rotation-degrees")) {
                    if (f.containsKey(k)) sb.append(k).append('=').append(f.getInteger(k)).append('|')
                }
                for (k in listOf("csd-0", "csd-1", "csd-2")) {
                    f.getByteBuffer(k)?.let { b ->
                        val d = ByteArray(b.remaining())
                        b.duplicate().get(d)
                        sb.append(k).append('=').append(d.contentHashCode()).append('|')
                    }
                }
            }
            sb.toString()
        } catch (_: Exception) {
            null
        } finally {
            ex.release()
        }
    }

    /** Onde o trecho começaria de fato (quadro-chave anterior a [ms]). */
    fun keyframeBefore(ctx: Context, uri: Uri, ms: Long): Long {
        if (ms <= 0) return 0
        val ex = MediaExtractor()
        return try {
            ex.setDataSource(ctx, uri, null)
            val vi = (0 until ex.trackCount).firstOrNull { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true } ?: return ms
            ex.selectTrack(vi)
            ex.seekTo(ms * 1000, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            val t = ex.sampleTime
            if (t >= 0) t / 1000 else ms
        } catch (_: Exception) {
            ms
        } finally {
            ex.release()
        }
    }

    /**
     * Grava [segs] em [out]. [rotation]: rotação final (a do arquivo + a escolhida), em graus.
     * [video]/[audio]: quais faixas levar. [location]: "+12.34-56.78/" do original.
     */
    fun run(
        ctx: Context, segs: List<Seg>, out: File, format: Int, rotation: Int,
        video: Boolean, audio: Boolean, location: String?,
        cancelled: () -> Boolean, progress: (Float) -> Unit,
    ) {
        require(segs.isNotEmpty())
        val totalUs = segs.sumOf { (it.toMs - it.fromMs) * 1000 }.coerceAtLeast(1)
        var muxer: MediaMuxer? = null
        var started = false
        try {
            muxer = MediaMuxer(out.path, format)
            // Faixas do primeiro trecho (os outros têm o mesmo formato).
            var outV = -1
            var outA = -1
            var maxIn = 1 shl 20
            MediaExtractor().run {
                try {
                    setDataSource(ctx, segs[0].uri, null)
                    for (i in 0 until trackCount) {
                        val f = getTrackFormat(i)
                        val m = f.getString(MediaFormat.KEY_MIME) ?: continue
                        if (f.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) maxIn = maxOf(maxIn, f.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE))
                        if (m.startsWith("video/") && video && outV < 0) outV = muxer.addTrack(clean(f))
                        else if (m.startsWith("audio/") && audio && outA < 0) outA = muxer.addTrack(clean(f))
                    }
                } finally {
                    release()
                }
            }
            if (outV < 0 && outA < 0) throw java.io.IOException("sem faixas para gravar")
            if (outV >= 0 && rotation != 0) muxer.setOrientationHint(((rotation % 360) + 360) % 360)
            location?.let { parseLocation(it) }?.let { (lat, lon) -> runCatching { muxer.setLocation(lat, lon) } }
            muxer.start()
            started = true

            val buf = ByteBuffer.allocateDirect(maxOf(maxIn + (64 shl 10), 2 shl 20))
            val info = MediaCodec.BufferInfo()
            var offsetUs = 0L
            var doneUs = 0L
            for (seg in segs) {
                val ex = MediaExtractor()
                try {
                    ex.setDataSource(ctx, seg.uri, null)
                    var inV = -1
                    var inA = -1
                    for (i in 0 until ex.trackCount) {
                        val m = ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: continue
                        if (m.startsWith("video/") && inV < 0 && outV >= 0) inV = i
                        if (m.startsWith("audio/") && inA < 0 && outA >= 0) inA = i
                    }
                    if (inV >= 0) ex.selectTrack(inV)
                    if (inA >= 0) ex.selectTrack(inA)
                    val fromUs = seg.fromMs * 1000
                    val toUs = seg.toMs * 1000
                    ex.seekTo(fromUs, if (inV >= 0) MediaExtractor.SEEK_TO_PREVIOUS_SYNC else MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                    // Base do trecho: o primeiro quadro-chave (ou o ponto pedido, só som).
                    var base = -1L
                    var vDone = inV < 0
                    var aDone = inA < 0
                    var vLast = -1L
                    var aLast = -1L
                    var vStep = 33_333L
                    var aStep = 21_333L
                    // Som que chega antes do primeiro quadro: guarda até saber a base.
                    while (!(vDone && aDone)) {
                        if (cancelled()) throw CancellationException()
                        val t = ex.sampleTrackIndex
                        if (t < 0) break
                        val pts = ex.sampleTime
                        val isV = t == inV
                        if (isV && vDone || !isV && aDone) {
                            ex.advance()
                            continue
                        }
                        if (base < 0) {
                            if (isV) {
                                base = pts
                            } else if (inV < 0) {
                                base = maxOf(pts, fromUs)
                            } else {
                                // Som antes do primeiro quadro de vídeo: descarta.
                                ex.advance()
                                continue
                            }
                        }
                        if (pts >= toUs) {
                            if (isV) vDone = true else aDone = true
                            ex.advance()
                            continue
                        }
                        // Quadros anteriores à base (GOP aberto) ou som antes dela: fora.
                        if (pts < base) {
                            ex.advance()
                            continue
                        }
                        val size = ex.readSampleData(buf, 0)
                        if (size < 0) break
                        info.offset = 0
                        info.size = size
                        info.presentationTimeUs = pts - base + offsetUs
                        info.flags = if (ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                        muxer.writeSampleData(if (isV) outV else outA, buf, info)
                        if (isV) {
                            if (vLast >= 0 && pts > vLast) vStep = pts - vLast
                            vLast = maxOf(vLast, pts)
                        } else {
                            if (aLast >= 0 && pts > aLast) aStep = pts - aLast
                            aLast = maxOf(aLast, pts)
                        }
                        val now = doneUs + (pts - fromUs).coerceIn(0, toUs - fromUs)
                        progress((now.toFloat() / totalUs).coerceIn(0f, 1f))
                        ex.advance()
                    }
                    if (base >= 0) {
                        val endV = if (vLast >= 0) vLast + vStep else 0
                        val endA = if (aLast >= 0) aLast + aStep else 0
                        offsetUs += (maxOf(endV, endA) - base).coerceAtLeast(0)
                    }
                    doneUs += toUs - fromUs
                } finally {
                    ex.release()
                }
            }
            muxer.stop()
            started = false
            muxer.release()
            muxer = null
            progress(1f)
        } catch (e: Throwable) {
            runCatching { if (started) muxer?.stop() }
            runCatching { muxer?.release() }
            out.delete()
            throw e
        }
    }

    /** Formato para o muxer: sem a rotação (vai pelo setOrientationHint). */
    private fun clean(f: MediaFormat): MediaFormat {
        if (f.containsKey("rotation-degrees")) f.setInteger("rotation-degrees", 0)
        return f
    }

    /** "+37.4219-122.0840/" → (37.4219, -122.084). */
    private fun parseLocation(s: String): Pair<Float, Float>? {
        val m = Regex("""([+-]\d+(?:\.\d+)?)([+-]\d+(?:\.\d+)?)""").find(s) ?: return null
        val lat = m.groupValues[1].toFloatOrNull() ?: return null
        val lon = m.groupValues[2].toFloatOrNull() ?: return null
        if (lat !in -90f..90f || lon !in -180f..180f) return null
        return lat to lon
    }
}
