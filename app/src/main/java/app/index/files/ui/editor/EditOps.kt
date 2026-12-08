package app.index.files.ui.editor

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Uma edição do editor de fotos, em coordenadas da imagem no momento em que foi feita.
 * O histórico é a lista delas: desfazer = refazer tudo a partir da foto original.
 */
sealed class EditOp {
    /** true = desenha por cima do próprio bitmap (rápido, na main); false = gera outro bitmap. */
    open val inPlace = false

    /** Aplica em [b] (mutável). Pode devolver o próprio [b] ou um bitmap novo. */
    abstract fun apply(b: Bitmap): Bitmap

    class Rotate90(private val clockwise: Boolean) : EditOp() {
        override fun apply(b: Bitmap): Bitmap =
            transformed(b, Matrix().apply { postRotate(if (clockwise) 90f else -90f) })
    }

    class Flip(private val horizontal: Boolean) : EditOp() {
        override fun apply(b: Bitmap): Bitmap =
            transformed(b, Matrix().apply { if (horizontal) postScale(-1f, 1f) else postScale(1f, -1f) })
    }

    /** Endireitar: gira [degrees] e corta as bordas vazias (maior retângulo de mesma proporção). */
    class Straighten(private val degrees: Float) : EditOp() {
        override fun apply(b: Bitmap): Bitmap {
            val s = straightenScale(b.width, b.height, degrees)
            val w = (b.width * s).roundToInt().coerceAtLeast(1)
            val h = (b.height * s).roundToInt().coerceAtLeast(1)
            val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val c = Canvas(out)
            c.translate(w / 2f, h / 2f)
            c.rotate(degrees)
            c.drawBitmap(b, -b.width / 2f, -b.height / 2f, Paint(Paint.FILTER_BITMAP_FLAG))
            return out
        }
    }

    class Crop(private val r: Rect) : EditOp() {
        override fun apply(b: Bitmap): Bitmap {
            val x = r.left.coerceIn(0, b.width - 1)
            val y = r.top.coerceIn(0, b.height - 1)
            val w = r.width().coerceIn(1, b.width - x)
            val h = r.height().coerceIn(1, b.height - y)
            val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            Canvas(out).drawBitmap(b, Rect(x, y, x + w, y + h), Rect(0, 0, w, h), null)
            return out
        }
    }

    /** Cores (ajustes, inverter): matriz 4x5 do Android. */
    class Colors(private val m: FloatArray) : EditOp() {
        override fun apply(b: Bitmap): Bitmap {
            val out = Bitmap.createBitmap(b.width, b.height, Bitmap.Config.ARGB_8888)
            Canvas(out).drawBitmap(b, 0f, 0f, Paint().apply { colorFilter = ColorMatrixColorFilter(ColorMatrix(m)) })
            return out
        }
    }

    /** Traço livre: [pts] = x0,y0,x1,y1... */
    class Stroke(private val pts: FloatArray, private val color: Int, private val width: Float) : EditOp() {
        override val inPlace = true
        override fun apply(b: Bitmap): Bitmap {
            Canvas(b).drawPath(strokePath(pts), strokePaint(color, width))
            return b
        }
    }

    /** Textos, formas e áreas borradas (objetos) gravados de vez na foto, na ordem das camadas. */
    class DrawObjects(private val objs: List<EdObj>) : EditOp() {
        override val inPlace = true
        override fun apply(b: Bitmap): Bitmap {
            drawObjects(b, Matrix(), objs, max(b.width, b.height))
            return b
        }
    }

    companion object {
        const val SHAPE_RECT = 0
        const val SHAPE_SQUARE = 1
        const val SHAPE_CIRCLE = 2
        const val SHAPE_OVAL = 3
        const val SHAPE_LINE = 4
        const val SHAPE_ARROW = 5
        const val SHAPE_STAR = 6

        /**
         * Desenha [objs] em [layer] (de baixo para cima). [toLayer] leva da imagem para a camada
         * (identidade ao gravar; a tela na prévia). Área borrada usa o que já está embaixo dela.
         */
        fun drawObjects(layer: Bitmap, toLayer: Matrix, objs: List<EdObj>, imgMax: Int) {
            val c = Canvas(layer)
            for (o in objs) {
                if (o is EdObj.ObscureObj) {
                    obscure(layer, c, toLayer, o, imgMax)
                } else {
                    c.save()
                    c.concat(toLayer)
                    o.draw(c)
                    c.restore()
                }
            }
        }

        /** Borra ou pixela a área (girada) de [o] em [layer]. */
        private fun obscure(layer: Bitmap, c: Canvas, toLayer: Matrix, o: EdObj.ObscureObj, imgMax: Int) {
            val pts = o.corners()
            toLayer.mapPoints(pts)
            val path = Path().apply {
                moveTo(pts[0], pts[1]); lineTo(pts[2], pts[3]); lineTo(pts[4], pts[5]); lineTo(pts[6], pts[7]); close()
            }
            val bf = RectF()
            path.computeBounds(bf, true)
            val area = Rect(kotlin.math.floor(bf.left).toInt(), kotlin.math.floor(bf.top).toInt(), kotlin.math.ceil(bf.right).toInt(), kotlin.math.ceil(bf.bottom).toInt())
            if (!area.intersect(0, 0, layer.width, layer.height) || area.width() < 2 || area.height() < 2) return
            // Tamanho do bloco ∝ intensidade e ao tamanho da foto (na escala da camada).
            val scale = toLayer.mapRadius(1f)
            val block = max(2, (imgMax / 1000f * (4 + o.strength * 0.6f) * scale).roundToInt())
            val part = Bitmap.createBitmap(layer, area.left, area.top, area.width(), area.height())
            val sw = max(1, area.width() / block)
            val sh = max(1, area.height() / block)
            var small = Bitmap.createScaledBitmap(part, sw, sh, true)
            if (!o.pixelate) {
                // Desfoque barato: reduz e amplia com filtro, duas vezes.
                val tiny = Bitmap.createScaledBitmap(small, max(1, sw / 2), max(1, sh / 2), true)
                val back = Bitmap.createScaledBitmap(tiny, sw, sh, true)
                if (tiny !== small && tiny !== back) tiny.recycle()
                if (small !== back) small.recycle()
                small = back
            }
            c.save()
            c.clipPath(path)
            c.drawBitmap(small, null, area, Paint().apply { isFilterBitmap = !o.pixelate })
            c.restore()
            if (part !== layer) part.recycle()
            small.recycle()
        }

        private fun transformed(b: Bitmap, m: Matrix): Bitmap {
            val out = Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, true)
            return if (out.isMutable) out else out.copy(Bitmap.Config.ARGB_8888, true)
        }

        /** Escala do recorte que tira as pontas vazias ao girar [deg] graus. */
        fun straightenScale(w: Int, h: Int, deg: Float): Float {
            val a = Math.toRadians(abs(deg).toDouble())
            val c = cos(a)
            val s = sin(a)
            return min(w / (w * c + h * s), h / (w * s + h * c)).toFloat()
        }

        fun strokePaint(color: Int, width: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = Paint.Style.STROKE
            strokeWidth = width
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        fun strokePath(pts: FloatArray): Path {
            val p = Path()
            if (pts.size < 2) return p
            p.moveTo(pts[0], pts[1])
            if (pts.size == 2) {
                p.lineTo(pts[0] + 0.1f, pts[1])
                return p
            }
            // Curvas pelos pontos médios: traço liso.
            var i = 2
            while (i + 1 < pts.size) {
                val mx = (pts[i - 2] + pts[i]) / 2
                val my = (pts[i - 1] + pts[i + 1]) / 2
                p.quadTo(pts[i - 2], pts[i - 1], mx, my)
                i += 2
            }
            p.lineTo(pts[pts.size - 2], pts[pts.size - 1])
            return p
        }

        /** Quadrado e círculo: lados iguais, para o lado em que o dedo foi. */
        fun squared(x0: Float, y0: Float, x1: Float, y1: Float): FloatArray {
            val d = max(abs(x1 - x0), abs(y1 - y0))
            return floatArrayOf(x0, y0, x0 + if (x1 >= x0) d else -d, y0 + if (y1 >= y0) d else -d)
        }

        fun drawShape(c: Canvas, kind: Int, ax: Float, ay: Float, bx: Float, by: Float, color: Int, width: Float, fill: Boolean) {
            var x0 = ax
            var y0 = ay
            var x1 = bx
            var y1 = by
            if (kind == SHAPE_SQUARE || kind == SHAPE_CIRCLE) {
                val q = squared(x0, y0, x1, y1)
                x1 = q[2]
                y1 = q[3]
            }
            val paint = strokePaint(color, width)
            if (fill && kind != SHAPE_LINE) paint.style = Paint.Style.FILL_AND_STROKE
            val r = RectF(min(x0, x1), min(y0, y1), max(x0, x1), max(y0, y1))
            when (kind) {
                SHAPE_RECT, SHAPE_SQUARE -> c.drawRect(r, paint)
                SHAPE_CIRCLE, SHAPE_OVAL -> c.drawOval(r, paint)
                SHAPE_LINE -> c.drawLine(x0, y0, x1, y1, paint)
                SHAPE_ARROW -> {
                    val p = arrowPath(x0, y0, x1, y1, width, fill) ?: return
                    c.drawPath(p, paint.apply { style = if (fill) Paint.Style.FILL_AND_STROKE else Paint.Style.STROKE })
                }
                SHAPE_STAR -> {
                    val cx = r.centerX()
                    val cy = r.centerY()
                    val rx = r.width() / 2
                    val ry = r.height() / 2
                    val p = Path()
                    for (i in 0 until 10) {
                        val k = if (i % 2 == 0) 1f else 0.42f
                        val a = (-Math.PI / 2 + i * Math.PI / 5).toFloat()
                        val px = cx + rx * k * cos(a)
                        val py = cy + ry * k * sin(a)
                        if (i == 0) p.moveTo(px, py) else p.lineTo(px, py)
                    }
                    p.close()
                    c.drawPath(p, paint)
                }
            }
        }

        /**
         * Seta como forma fechada (haste + ponta): contorno ou toda pintada. A espessura do
         * traço define o tamanho da ponta e da haste.
         */
        fun arrowPath(x0: Float, y0: Float, x1: Float, y1: Float, width: Float, fill: Boolean): Path? {
            val len = hypot(x1 - x0, y1 - y0)
            if (len < 1f) return null
            val head = min(len * 0.6f, if (fill) max(width * 4.5f, 18f) else max(width * 8f, 24f))
            val hh = head * 0.55f
            val sh = if (fill) max(width * 0.6f, 1f) else max(width * 2.2f, hh * 0.35f)
            val ang = atan2(y1 - y0, x1 - x0)
            val ca = cos(ang)
            val sa = sin(ang)
            val local = floatArrayOf(0f, -sh, len - head, -sh, len - head, -hh, len, 0f, len - head, hh, len - head, sh, 0f, sh)
            val p = Path()
            var i = 0
            while (i < local.size) {
                val px = x0 + local[i] * ca - local[i + 1] * sa
                val py = y0 + local[i] * sa + local[i + 1] * ca
                if (i == 0) p.moveTo(px, py) else p.lineTo(px, py)
                i += 2
            }
            p.close()
            return p
        }

        fun textPaint(size: Float, color: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            textSize = size
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
        }

        /** Texto centrado em ([x], [y]); várias linhas. */
        fun drawText(c: Canvas, text: String, x: Float, y: Float, size: Float, color: Int) {
            val p = textPaint(size, color)
            val lines = text.split('\n')
            val lh = size * 1.2f
            var top = y - lh * lines.size / 2 - p.ascent() - (lh - size) / 2
            for (line in lines) {
                c.drawText(line, x, top, p)
                top += lh
            }
        }

        /** Ajustes de cor: valores de -100 a 100. */
        fun adjustMatrix(brightness: Int, contrast: Int, saturation: Int, red: Int, green: Int, blue: Int): FloatArray {
            val m = ColorMatrix()
            m.setSaturation(1f + saturation / 100f)
            val f = 1f + contrast / 100f
            val off = 128f * (1f - f) + brightness * 1.28f
            m.postConcat(ColorMatrix(floatArrayOf(
                f, 0f, 0f, 0f, off,
                0f, f, 0f, 0f, off,
                0f, 0f, f, 0f, off,
                0f, 0f, 0f, 1f, 0f,
            )))
            m.postConcat(ColorMatrix(floatArrayOf(
                1f + red / 100f, 0f, 0f, 0f, 0f,
                0f, 1f + green / 100f, 0f, 0f, 0f,
                0f, 0f, 1f + blue / 100f, 0f, 0f,
                0f, 0f, 0f, 1f, 0f,
            )))
            return m.array
        }

        val INVERT = floatArrayOf(
            -1f, 0f, 0f, 0f, 255f,
            0f, -1f, 0f, 0f, 255f,
            0f, 0f, -1f, 0f, 255f,
            0f, 0f, 0f, 1f, 0f,
        )
    }
}

/**
 * Texto, forma ou área borrada que ainda pode ser tocado, movido, redimensionado e girado (fica
 * por cima da foto). A ordem na lista é a das camadas (o último fica na frente).
 */
sealed class EdObj {
    abstract val color: Int
    /** Giro em graus, em torno do centro de [box]. */
    abstract val rot: Float
    abstract fun draw(c: Canvas)

    /** Área ocupada sem o giro, em coordenadas da imagem. */
    abstract fun bounds(): RectF

    /** Retângulo das alças (sem a espessura do traço), sem o giro. */
    open fun box(): RectF = bounds()
    abstract fun moved(dx: Float, dy: Float): EdObj
    abstract fun withColor(c: Int): EdObj
    abstract fun withRot(r: Float): EdObj

    /** Novo retângulo (sem o giro). Texto não muda por aqui. */
    open fun withBox(r: RectF): EdObj = this

    fun centerX() = box().centerX()
    fun centerY() = box().centerY()

    /** Ponto da imagem no sistema do item (desfaz o giro). */
    fun toLocal(x: Float, y: Float): FloatArray = turn(x, y, -rot)

    /** Ponto do sistema do item na imagem (aplica o giro). */
    fun toImage(x: Float, y: Float): FloatArray = turn(x, y, rot)

    private fun turn(x: Float, y: Float, deg: Float): FloatArray {
        if (deg == 0f) return floatArrayOf(x, y)
        val cx = centerX()
        val cy = centerY()
        val a = Math.toRadians(deg.toDouble())
        val c = cos(a).toFloat()
        val s = sin(a).toFloat()
        val dx = x - cx
        val dy = y - cy
        return floatArrayOf(cx + dx * c - dy * s, cy + dx * s + dy * c)
    }

    /** Cantos de [box] já girados: esq-cima, dir-cima, dir-baixo, esq-baixo. */
    fun corners(): FloatArray {
        val r = box()
        val out = FloatArray(8)
        val pts = floatArrayOf(r.left, r.top, r.right, r.top, r.right, r.bottom, r.left, r.bottom)
        for (i in 0 until 4) {
            val q = toImage(pts[i * 2], pts[i * 2 + 1])
            out[i * 2] = q[0]
            out[i * 2 + 1] = q[1]
        }
        return out
    }

    protected inline fun rotated(c: Canvas, block: () -> Unit) {
        if (rot == 0f) {
            block()
            return
        }
        c.save()
        c.rotate(rot, centerX(), centerY())
        block()
        c.restore()
    }

    data class TextObj(
        val text: String, val x: Float, val y: Float, val size: Float, override val color: Int,
        override val rot: Float = 0f,
    ) : EdObj() {
        override fun draw(c: Canvas) = rotated(c) { EditOp.drawText(c, text, x, y, size, color) }
        override fun bounds(): RectF {
            val p = EditOp.textPaint(size, color)
            val lines = text.split('\n')
            val w = lines.maxOf { p.measureText(it) }
            val h = size * 1.2f * lines.size
            return RectF(x - w / 2, y - h / 2, x + w / 2, y + h / 2)
        }
        override fun moved(dx: Float, dy: Float) = copy(x = x + dx, y = y + dy)
        override fun withColor(c: Int) = copy(color = c)
        override fun withRot(r: Float) = copy(rot = r)
    }

    data class ShapeObj(
        val kind: Int, val x0: Float, val y0: Float, val x1: Float, val y1: Float,
        override val color: Int, val width: Float, val fill: Boolean,
        override val rot: Float = 0f,
    ) : EdObj() {
        /** Linha e seta: alças nas pontas (sem girar: as pontas já dão a direção); as outras, nos cantos. */
        val isSegment get() = kind == EditOp.SHAPE_LINE || kind == EditOp.SHAPE_ARROW

        override fun draw(c: Canvas) = rotated(c) { EditOp.drawShape(c, kind, x0, y0, x1, y1, color, width, fill) }

        /** Retângulo da forma (quadrado e círculo já com lados iguais), sem a espessura. */
        override fun box(): RectF {
            var bx = x1
            var by = y1
            if (kind == EditOp.SHAPE_SQUARE || kind == EditOp.SHAPE_CIRCLE) {
                val q = EditOp.squared(x0, y0, x1, y1)
                bx = q[2]
                by = q[3]
            }
            return RectF(min(x0, bx), min(y0, by), max(x0, bx), max(y0, by))
        }

        override fun bounds(): RectF {
            val r = box()
            val pad = if (kind == EditOp.SHAPE_ARROW) width * 5 else width / 2
            r.inset(-pad, -pad)
            return r
        }
        override fun moved(dx: Float, dy: Float) = copy(x0 = x0 + dx, y0 = y0 + dy, x1 = x1 + dx, y1 = y1 + dy)
        override fun withColor(c: Int) = copy(color = c)
        override fun withRot(r: Float) = if (isSegment) this else copy(rot = r)
        override fun withBox(r: RectF) = copy(x0 = r.left, y0 = r.top, x1 = r.right, y1 = r.bottom)
    }

    /** Área a borrar ou pixelar (placa, rosto, dados de um print); esconde o que está embaixo. */
    data class ObscureObj(
        val l: Float, val t: Float, val r: Float, val b: Float,
        val pixelate: Boolean, val strength: Int,
        override val rot: Float = 0f,
    ) : EdObj() {
        override val color: Int get() = 0

        /** Desenhada pela camada ([EditOp.drawObjects]), que lê o que está embaixo. */
        override fun draw(c: Canvas) {}
        override fun bounds() = RectF(l, t, r, b)
        override fun moved(dx: Float, dy: Float) = copy(l = l + dx, t = t + dy, r = r + dx, b = b + dy)
        override fun withColor(c: Int) = this
        override fun withRot(r: Float) = copy(rot = r)
        override fun withBox(r: RectF) = copy(l = r.left, t = r.top, r = r.right, b = r.bottom)
    }
}
