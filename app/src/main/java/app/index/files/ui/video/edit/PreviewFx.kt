package app.index.files.ui.video.edit

import android.content.Context
import android.graphics.Bitmap
import androidx.media3.common.Effect
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.ColorLut
import androidx.media3.effect.Crop
import androidx.media3.effect.GlShaderProgram
import androidx.media3.effect.ScaleAndRotateTransformation

/**
 * Efeitos da prévia que mudam sem remontar a lista do ExoPlayer: o espelho e as cores são lidos
 * a cada quadro. Trocar a lista inteira a cada ajuste (cores arrastando, troca de trecho)
 * reinicia o processador de efeitos e pode travar a prévia.
 */
@UnstableApi
class PreviewFx {

    /**
     * Cores do trecho em vista. Sempre no fim da lista: assim girar e espelhar também aparecem
     * (sem um efeito depois deles, o Media3 os junta à saída, que a prévia na tela ignora).
     */
    private class LiveLut : ColorLut {
        /** Tabela nova (bitmap N × N², como o Media3 guarda), trocada pela thread principal. */
        @Volatile var bitmap: Bitmap = bitmapOf(Render.cube(ColorFx()))
        private var uploaded: Bitmap? = null
        private var texId = -1
        /** A textura anterior, apagada só na troca seguinte. */
        private var oldTex = -1

        /**
         * Na thread do GL: a textura da tabela atual (refeita quando as cores mudam). A nova é
         * criada antes de apagar a velha: apagar primeiro faz o GL devolver o mesmo número e
         * alguns drivers desenham o quadro seguinte ainda com o conteúdo antigo (com a prévia
         * parada, a cor ficava um passo atrás).
         */
        override fun getLutTextureId(presentationTimeUs: Long): Int {
            val b = bitmap
            if (texId < 0 || uploaded !== b) {
                if (oldTex >= 0) runCatching { GlUtil.deleteTexture(oldTex) }
                oldTex = texId
                texId = GlUtil.createTexture(b)
                uploaded = b
                android.opengl.GLES20.glFlush()
            }
            return texId
        }

        override fun getLength(presentationTimeUs: Long) = N
        override fun isNoOp(inputWidth: Int, inputHeight: Int) = false

        override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram {
            getLutTextureId(0)
            return super.toGlShaderProgram(context, useHdr)
        }

        override fun release() {
            if (texId >= 0) runCatching { GlUtil.deleteTexture(texId) }
            if (oldTex >= 0) runCatching { GlUtil.deleteTexture(oldTex) }
            texId = -1
            oldTex = -1
            uploaded = null
        }
    }

    /** Lupas em vista (lidas a cada quadro). */
    val lens = LensEffect()

    /** Giro e espelho do trecho em vista. */
    private val turn = Render.SegTransform()
    /** Uma tabela por lista (a lista velha libera a dela sem mexer na nova). */
    private var lut = LiveLut()
    private var color: ColorFx = ColorFx()

    /** Muda espelho e cores; devolve true se algo mudou (para redesenhar o quadro parado). */
    fun update(s: SegFx): Boolean {
        var changed = s.flipH != turn.flipH || s.flipV != turn.flipV || s.rotation != turn.rotation
        turn.flipH = s.flipH
        turn.flipV = s.flipV
        turn.rotation = s.rotation
        if (s.color != color) {
            color = s.color
            lut.bitmap = bitmapOf(Render.cube(s.color))
            changed = true
        }
        return changed
    }

    /** A lista para o ExoPlayer: só muda com girar e recortar (o resto é lido a cada quadro). */
    fun effects(fx: VideoFx, withCrop: Boolean): List<Effect> {
        val out = ArrayList<Effect>()
        if (fx.rotation != 0) out.add(ScaleAndRotateTransformation.Builder().setRotationDegrees((360 - fx.rotation).toFloat()).build())
        out.add(turn)
        val c = fx.crop
        if (withCrop && c != null) out.add(Crop(-1 + 2 * c[0], -1 + 2 * c[2], 1 - 2 * c[3], 1 - 2 * c[1]))
        out.add(lens)
        lut = LiveLut().also { it.bitmap = bitmapOf(Render.cube(color)) }
        out.add(lut)
        return out
    }

    companion object {
        private const val N = 33

        /** Cubo [R][G][B] → bitmap N × N² (linha = G + N·R, coluna = B), o formato do Media3. */
        private fun bitmapOf(cube: Array<Array<IntArray>>): Bitmap {
            val px = IntArray(N * N * N)
            for (r in 0 until N) for (g in 0 until N) for (b in 0 until N) px[b + N * (g + N * r)] = cube[r][g][b]
            return Bitmap.createBitmap(px, N, N * N, Bitmap.Config.ARGB_8888)
        }
    }
}
