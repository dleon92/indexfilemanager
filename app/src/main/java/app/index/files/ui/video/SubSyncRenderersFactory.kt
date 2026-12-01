package app.index.files.ui.video

import android.content.Context
import android.os.Looper
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ForwardingRenderer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.text.TextOutput

/**
 * Fábrica de renderizadores com a legenda deslocável em tempo real: o renderizador de texto
 * recebe a posição do vídeo somada a [shiftUs]. Positivo = a legenda aparece antes; negativo =
 * aparece depois. Vale para legendas embutidas e para arquivos ao lado do vídeo, e muda na hora
 * (o valor é lido a cada quadro, na thread do player).
 */
@UnstableApi
class SubSyncRenderersFactory(ctx: Context) : DefaultRenderersFactory(ctx) {
    @Volatile var shiftUs = 0L

    override fun buildTextRenderers(
        context: Context, output: TextOutput, outputLooper: Looper, extensionRendererMode: Int, out: ArrayList<Renderer>,
    ) {
        val built = ArrayList<Renderer>()
        super.buildTextRenderers(context, output, outputLooper, extensionRendererMode, built)
        built.forEach { r ->
            out.add(object : ForwardingRenderer(r) {
                override fun render(positionUs: Long, elapsedRealtimeUs: Long) =
                    super.render(shifted(positionUs), elapsedRealtimeUs)

                override fun resetPosition(positionUs: Long) = super.resetPosition(shifted(positionUs))
            })
        }
    }

    private fun shifted(positionUs: Long) = (positionUs + shiftUs).coerceAtLeast(0)
}
