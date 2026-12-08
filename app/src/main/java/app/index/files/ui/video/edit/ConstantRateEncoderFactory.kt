package app.index.files.ui.video.edit

import android.content.Context
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.metrics.LogSessionId
import android.util.Log
import androidx.media3.common.Format
import androidx.media3.common.util.MediaFormatUtil
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Codec
import androidx.media3.transformer.DefaultCodec
import androidx.media3.transformer.ExportException

/**
 * Codificador de vídeo com taxa constante. No Android 13+ a taxa variável tem um piso de
 * qualidade por resolução (o sistema sobe taxas baixas sozinho; ex.: 480p nunca abaixo de
 * ~1,5 Mbps), e o Media3 recusa pedir a constante quando o codificador não a anuncia (Tab S7+).
 * Aqui o Media3 escolhe o codificador, o tamanho e as cores como sempre; depois o mesmo
 * codificador é criado de novo com a taxa constante. Se ele não aceitar, volta ao normal.
 */
@UnstableApi
class ConstantRateEncoderFactory(
    private val ctx: Context,
    private val delegate: Codec.EncoderFactory,
    private val bitrate: Int,
    private val iFrameS: Float,
) : Codec.EncoderFactory {

    override fun createForAudioEncoding(format: Format, logSessionId: LogSessionId?): Codec =
        delegate.createForAudioEncoding(format, logSessionId)

    override fun createForVideoEncoding(format: Format, logSessionId: LogSessionId?): Codec {
        val probe = delegate.createForVideoEncoding(format, logSessionId)
        val cfg = probe.configurationFormat
        val name = probe.name
        val mime = cfg.sampleMimeType
        if (mime == null || cfg.width <= 0 || cfg.height <= 0) return probe
        probe.release()
        return try {
            val mf = MediaFormat.createVideoFormat(mime, cfg.width, cfg.height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
                setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)
                setFloat(MediaFormat.KEY_FRAME_RATE, if (cfg.frameRate > 0) cfg.frameRate else 30f)
                setFloat(MediaFormat.KEY_I_FRAME_INTERVAL, iFrameS)
                MediaFormatUtil.maybeSetColorInfo(this, cfg.colorInfo)
            }
            val out = cfg.buildUpon().setAverageBitrate(bitrate).build()
            DefaultCodec(ctx.applicationContext, out, mf, name, false, null).also {
                Log.i("Index", "vídeo com taxa constante: $name ${cfg.width}x${cfg.height} $bitrate bps")
            }
        } catch (e: ExportException) {
            Log.w("Index", "taxa constante recusada por $name; volta à variável", e)
            delegate.createForVideoEncoding(format, logSessionId)
        }
    }

    override fun audioNeedsEncoding() = delegate.audioNeedsEncoding()
    override fun videoNeedsEncoding() = delegate.videoNeedsEncoding()
}
