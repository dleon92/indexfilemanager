package app.index.files.ui.video.edit

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.net.Uri
import app.index.files.thumbs.Decode
import java.io.File
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Imagem usada como clipe: uma cópia JPEG já desvirada (EXIF) e de tamanho contido, que serve à
 * prévia, à exportação e às miniaturas; e os mesmos efeitos do vídeo feitos na CPU (a prévia do
 * ExoPlayer não passa imagens pelos efeitos de vídeo).
 */
object StillImage {
    /** Duração inicial de uma imagem na sequência. */
    const val DEFAULT_MS = 3000L
    const val MIN_MS = 500L
    const val MAX_MS = 600_000L

    /** Lado maior da cópia (cobre exportação até 4K). */
    private const val COPY_SIDE = 3840

    /** Grava a cópia em [out]; devolve o tamanho (largura, altura) ou null se não for imagem. */
    fun prepare(ctx: Context, uri: Uri, out: File): Pair<Int, Int>? {
        val b = Decode.image(ctx.contentResolver, uri, COPY_SIDE) ?: return null
        try {
            // Transparência vira fundo preto (como as faixas do vídeo).
            val o = Bitmap.createBitmap(b.width, b.height, Bitmap.Config.ARGB_8888)
            Canvas(o).apply {
                drawColor(Color.BLACK)
                drawBitmap(b, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG))
            }
            out.outputStream().use { o.compress(Bitmap.CompressFormat.JPEG, 92, it) }
            o.recycle()
            return b.width to b.height
        } finally {
            b.recycle()
        }
    }

    fun info(w: Int, h: Int, durationMs: Long) =
        VideoInfo(durationMs, w, h, 0, 30f, "image/jpeg", null, 0, false, null, image = true)

    /** A mesma imagem com outra duração. */
    fun withDuration(i: VideoInfo, durationMs: Long) = info(i.width, i.height, durationMs)

    /** A cópia lida de novo, com o lado maior até [maxSide]. */
    fun load(ctx: Context, uri: Uri, maxSide: Int): Bitmap {
        val b = Decode.image(ctx.contentResolver, uri, maxSide) ?: throw java.io.IOException("imagem ilegível")
        return if (b.config == Bitmap.Config.ARGB_8888) b else b.copy(Bitmap.Config.ARGB_8888, true).also { b.recycle() }
    }

    /**
     * Girar o vídeo inteiro, girar e espelhar o trecho (encaixado no quadro), recortar e cores:
     * na mesma ordem e com o mesmo resultado de [Render.visual]. Não mexe em [src].
     */
    fun render(src: Bitmap, fx: VideoFx, s: SegFx, withCrop: Boolean): Bitmap {
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        var b = src
        fun swap(n: Bitmap) {
            if (b !== src && b !== n) b.recycle()
            b = n
        }
        if (fx.rotation != 0) {
            swap(Bitmap.createBitmap(b, 0, 0, b.width, b.height, Matrix().apply { postRotate(fx.rotation.toFloat()) }, true))
        }
        if (s.rotation != 0 || s.flipH || s.flipV) {
            val w = b.width
            val h = b.height
            val turned = s.rotation % 180 == 90
            val rw = if (turned) h else w
            val rh = if (turned) w else h
            val k = min(w.toFloat() / rw, h.toFloat() / rh)
            val o = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            Canvas(o).apply {
                drawColor(Color.BLACK)
                drawBitmap(b, Matrix().apply {
                    postTranslate(-w / 2f, -h / 2f)
                    postRotate(s.rotation.toFloat())
                    postScale(if (s.flipH) -1f else 1f, if (s.flipV) -1f else 1f)
                    postScale(k, k)
                    postTranslate(w / 2f, h / 2f)
                }, paint)
            }
            swap(o)
        }
        val c = fx.crop
        if (withCrop && c != null) {
            val x = (c[0] * b.width).roundToInt().coerceIn(0, b.width - 2)
            val y = (c[1] * b.height).roundToInt().coerceIn(0, b.height - 2)
            val w = ((c[2] - c[0]) * b.width).roundToInt().coerceIn(2, b.width - x)
            val h = ((c[3] - c[1]) * b.height).roundToInt().coerceIn(2, b.height - y)
            swap(Bitmap.createBitmap(b, x, y, w, h))
        }
        if (!s.color.isPlain) {
            val o = if (b !== src && b.isMutable) b else b.copy(Bitmap.Config.ARGB_8888, true)
            lut(o, Render.cube(s.color))
            swap(o)
        }
        return if (b === src) src.copy(Bitmap.Config.ARGB_8888, true) else b
    }

    /** Aplica a tabela de cores (cubo [R][G][B]) com interpolação trilinear, no próprio bitmap. */
    private fun lut(b: Bitmap, cube: Array<Array<IntArray>>) {
        val n = cube.size
        val flat = IntArray(n * n * n)
        for (r in 0 until n) for (g in 0 until n) for (bb in 0 until n) flat[(r * n + g) * n + bb] = cube[r][g][bb]
        val i0 = IntArray(256)
        val fr = FloatArray(256)
        for (v in 0..255) {
            val p = v * (n - 1) / 255f
            val a = min(p.toInt(), n - 2)
            i0[v] = a
            fr[v] = p - a
        }
        val w = b.width
        val h = b.height
        val row = IntArray(w)
        for (y in 0 until h) {
            b.getPixels(row, 0, w, 0, y, w, 1)
            for (x in 0 until w) {
                val px = row[x]
                val rv = (px shr 16) and 255
                val gv = (px shr 8) and 255
                val bv = px and 255
                val r0 = i0[rv]; val g0 = i0[gv]; val b0 = i0[bv]
                val fr0 = fr[rv]; val fg = fr[gv]; val fb = fr[bv]
                var or = 0f
                var og = 0f
                var ob = 0f
                for (dr in 0..1) for (dg in 0..1) for (db in 0..1) {
                    val wgt = (if (dr == 0) 1 - fr0 else fr0) * (if (dg == 0) 1 - fg else fg) * (if (db == 0) 1 - fb else fb)
                    if (wgt == 0f) continue
                    val c = flat[((r0 + dr) * n + g0 + dg) * n + b0 + db]
                    or += ((c shr 16) and 255) * wgt
                    og += ((c shr 8) and 255) * wgt
                    ob += (c and 255) * wgt
                }
                row[x] = (px and -0x1000000) or (or.roundToInt().coerceIn(0, 255) shl 16) or
                    (og.roundToInt().coerceIn(0, 255) shl 8) or ob.roundToInt().coerceIn(0, 255)
            }
            b.setPixels(row, 0, w, 0, y, w, 1)
        }
    }

    /** Escala para caber em [w]×[h] (sem distorcer; faixas pretas). */
    fun fit(src: Bitmap, w: Int, h: Int): Bitmap {
        val o = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val k = min(w.toFloat() / src.width, h.toFloat() / src.height)
        val dw = src.width * k
        val dh = src.height * k
        Canvas(o).apply {
            drawColor(Color.BLACK)
            drawBitmap(src, null, android.graphics.RectF((w - dw) / 2, (h - dh) / 2, (w + dw) / 2, (h + dh) / 2), Paint(Paint.FILTER_BITMAP_FLAG))
        }
        return o
    }
}
