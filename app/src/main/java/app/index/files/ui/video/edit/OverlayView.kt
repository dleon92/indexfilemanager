package app.index.files.ui.video.edit

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.util.LruCache
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Desenho dos textos e formas (igual na prévia e no arquivo). */
object Overlays {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.DEFAULT_BOLD }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.DEFAULT_BOLD
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
    }
    private val path = Path()
    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    /** Imagens sobrepostas já lidas (prévia e exportação usam as mesmas). */
    private val images = object : LruCache<String, Bitmap>(48 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    private fun image(o: Overlay): Bitmap? {
        val p = o.image ?: return null
        images.get(p)?.let { return it }
        return runCatching { BitmapFactory.decodeFile(p) }.getOrNull()?.also { images.put(p, it) }
    }

    /**
     * Retângulo ocupado por [o] num quadro [w]×[h], antes do giro (o giro é em volta do centro);
     * [stretched] = com o esticar do texto.
     */
    fun bounds(o: Overlay, w: Int, h: Int, out: RectF, stretched: Boolean = true) {
        val cx = o.x * w
        val cy = o.y * h
        if (o.kind == Overlay.TEXT) {
            fill.textSize = o.size * h
            val lines = o.text.ifEmpty { " " }.split('\n')
            val tw = lines.maxOf { fill.measureText(it) }
            val lh = fill.fontSpacing
            out.set(cx - tw / 2, cy - lh * lines.size / 2, cx + tw / 2, cy + lh * lines.size / 2)
            out.inset(-o.size * h * 0.2f, -o.size * h * 0.1f)
            if (stretched && o.sx != 1f) {
                val hw = out.width() / 2 * o.sx
                out.left = cx - hw
                out.right = cx + hw
            }
        } else {
            out.set(cx - o.w * w / 2, cy - o.h * h / 2, cx + o.w * w / 2, cy + o.h * h / 2)
        }
    }

    /** Ponto da tela ([x], [y]) no sistema do item (desfazendo o giro em volta do centro). */
    fun toLocal(o: Overlay, w: Int, h: Int, x: Float, y: Float, out: FloatArray) {
        val cx = o.x * w
        val cy = o.y * h
        val a = Math.toRadians(-o.rot.toDouble())
        val dx = x - cx
        val dy = y - cy
        out[0] = (cx + dx * cos(a) - dy * sin(a)).toFloat()
        out[1] = (cy + dx * sin(a) + dy * cos(a)).toFloat()
    }

    fun draw(c: Canvas, w: Int, h: Int, list: List<Overlay>) {
        val r = RectF()
        for (o in list) {
            c.save()
            if (o.rot != 0f) c.rotate(o.rot, o.x * w, o.y * h)
            if (o.kind == Overlay.TEXT && o.sx != 1f) c.scale(o.sx, 1f, o.x * w, o.y * h)
            drawOne(c, w, h, o, r)
            c.restore()
        }
    }

    private fun drawOne(c: Canvas, w: Int, h: Int, o: Overlay, r: RectF) {
        run {
            when (o.kind) {
                Overlay.IMAGE -> {
                    bounds(o, w, h, r)
                    image(o)?.let { c.drawBitmap(it, null, r, bmpPaint) }
                }
                Overlay.TEXT -> {
                    fill.textSize = o.size * h
                    fill.color = o.color
                    fill.textAlign = Paint.Align.CENTER
                    stroke.textSize = fill.textSize
                    stroke.textAlign = Paint.Align.CENTER
                    stroke.strokeWidth = fill.textSize * 0.12f
                    stroke.color = if (isLight(o.color)) 0xCC000000.toInt() else 0xCCFFFFFF.toInt()
                    val lines = o.text.split('\n')
                    val lh = fill.fontSpacing
                    var y = o.y * h - lh * lines.size / 2 - fill.ascent()
                    if (o.filled) {
                        bounds(o, w, h, r, stretched = false)
                        fill.color = 0x99000000.toInt()
                        c.drawRoundRect(r, lh * 0.2f, lh * 0.2f, fill)
                        fill.color = o.color
                    }
                    for (line in lines) {
                        if (!o.filled) c.drawText(line, o.x * w, y, stroke)
                        c.drawText(line, o.x * w, y, fill)
                        y += lh
                    }
                }
                else -> {
                    bounds(o, w, h, r)
                    val sw = max(2f, o.size * h * 0.12f)
                    stroke.strokeWidth = sw
                    stroke.color = o.color
                    fill.color = o.color
                    when (o.kind) {
                        Overlay.RECT -> {
                            if (o.filled) c.drawRect(r, fill) else c.drawRect(r, stroke)
                        }
                        Overlay.OVAL -> {
                            if (o.filled) c.drawOval(r, fill) else c.drawOval(r, stroke)
                        }
                        Overlay.LINE -> {
                            stroke.strokeCap = Paint.Cap.ROUND
                            c.drawLine(r.left, r.bottom, r.right, r.top, stroke)
                        }
                        Overlay.HEART -> {
                            val x = r.left
                            val y = r.top
                            val ww = r.width()
                            val hh = r.height()
                            path.reset()
                            path.moveTo(x + ww / 2, y + hh * 0.28f)
                            path.cubicTo(x + ww * 0.5f, y + hh * 0.02f, x, y, x, y + hh * 0.32f)
                            path.cubicTo(x, y + hh * 0.62f, x + ww * 0.42f, y + hh * 0.8f, x + ww / 2, y + hh)
                            path.cubicTo(x + ww * 0.58f, y + hh * 0.8f, x + ww, y + hh * 0.62f, x + ww, y + hh * 0.32f)
                            path.cubicTo(x + ww, y, x + ww * 0.5f, y + hh * 0.02f, x + ww / 2, y + hh * 0.28f)
                            path.close()
                            if (o.filled) c.drawPath(path, fill) else c.drawPath(path, stroke)
                        }
                        Overlay.STAR -> {
                            path.reset()
                            val cx = r.centerX()
                            val cy = r.centerY()
                            for (i in 0 until 10) {
                                val k = if (i % 2 == 0) 1f else 0.42f
                                val a = Math.toRadians(-90.0 + i * 36.0)
                                val px = cx + (cos(a) * r.width() / 2 * k).toFloat()
                                val py = cy + (sin(a) * r.height() / 2 * k).toFloat() + r.height() * 0.05f
                                if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
                            }
                            path.close()
                            stroke.strokeJoin = Paint.Join.ROUND
                            if (o.filled) c.drawPath(path, fill) else c.drawPath(path, stroke)
                        }
                        Overlay.CURVE -> {
                            // Da esquerda embaixo para a direita em cima, arqueada.
                            val x0 = r.left
                            val y0 = r.bottom
                            val x1 = r.right
                            val y1 = r.top
                            val len = hypot(x1 - x0, y1 - y0)
                            val nx = -(y1 - y0) / len
                            val ny = (x1 - x0) / len
                            val bend = o.amount * len
                            val qx = (x0 + x1) / 2 - nx * bend
                            val qy = (y0 + y1) / 2 - ny * bend
                            val a = atan2(y1 - qy, x1 - qx)
                            val head = max(sw * 3.5f, len * 0.16f)
                            val bx = x1 - cos(a) * head * 0.8f
                            val by = y1 - sin(a) * head * 0.8f
                            stroke.strokeCap = Paint.Cap.ROUND
                            path.reset()
                            path.moveTo(x0, y0)
                            path.quadTo(qx, qy, bx, by)
                            c.drawPath(path, stroke)
                            path.reset()
                            path.moveTo(x1, y1)
                            path.lineTo(x1 - cos(a - 0.45f) * head, y1 - sin(a - 0.45f) * head)
                            path.lineTo(x1 - cos(a + 0.45f) * head, y1 - sin(a + 0.45f) * head)
                            path.close()
                            c.drawPath(path, fill)
                        }
                        Overlay.ARROW -> {
                            // Da esquerda embaixo para a direita em cima, com ponta.
                            val x0 = r.left
                            val y0 = r.bottom
                            val x1 = r.right
                            val y1 = r.top
                            val a = atan2(y1 - y0, x1 - x0)
                            val head = max(sw * 3.5f, hypot(x1 - x0, y1 - y0) * 0.18f)
                            val bx = x1 - cos(a) * head * 0.8f
                            val by = y1 - sin(a) * head * 0.8f
                            stroke.strokeCap = Paint.Cap.ROUND
                            c.drawLine(x0, y0, bx, by, stroke)
                            path.reset()
                            path.moveTo(x1, y1)
                            path.lineTo(x1 - cos(a - 0.45f) * head, y1 - sin(a - 0.45f) * head)
                            path.lineTo(x1 - cos(a + 0.45f) * head, y1 - sin(a + 0.45f) * head)
                            path.close()
                            c.drawPath(path, fill)
                        }
                    }
                }
            }
        }
    }

    /** Tudo num bitmap transparente do tamanho do quadro final (para o arquivo). */
    fun bitmap(w: Int, h: Int, list: List<Overlay>): Bitmap? {
        if (list.isEmpty()) return null
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        draw(Canvas(b), w, h, list)
        return b
    }

    private fun isLight(c: Int): Boolean {
        val r = (c shr 16) and 0xFF
        val g = (c shr 8) and 0xFF
        val b = c and 0xFF
        return r * 299 + g * 587 + b * 114 > 140_000
    }
}

/**
 * Fica exatamente por cima do vídeo: mostra os textos e formas (tocar seleciona, arrastar move,
 * os quadradinhos dos cantos esticam livremente, o de fora muda o tamanho sem distorcer e a
 * bolinha de cima gira) ou, no modo recorte, o retângulo do recorte.
 */
class OverlayView(context: Context) : View(context) {

    interface Listener {
        fun onOverlaySelected(index: Int)
        /** Moveu ou mudou o tamanho ([done] = soltou o dedo). */
        fun onOverlayChanged(done: Boolean)
        fun onCropChanged(done: Boolean)
        /** Tocou no ✕ do item selecionado. */
        fun onOverlayDelete(index: Int) {}
        /** Tocou no ⏱ (duração) do item selecionado. */
        fun onOverlayDuration(index: Int) {}
        /** Tocou no ⏭ (próximo quadro levando o efeito) do item selecionado. */
        fun onOverlayNextFrame(index: Int) {}
        /** Segurou o ⏭ ([down]) ou soltou depois de segurar: toca normal enquanto segura. */
        fun onOverlayHoldNext(index: Int, down: Boolean) {}
        /** Ligou ou desligou o ímã (alinhar ao centro, ângulos retos, forma perfeita). */
        fun onOverlayMagnet(on: Boolean) {}
    }

    /** Ímã: desligado = movimento livre; ligado = gruda no centro, em ângulos retos e em forma perfeita. */
    var magnet = false
        set(v) {
            field = v
            invalidate()
        }

    var listener: Listener? = null
    var items: List<Overlay> = emptyList()
        set(v) {
            field = v
            invalidate()
        }
    var selected = -1
        set(v) {
            field = v
            invalidate()
        }
    /** Modo recorte: [crop] é editado em frações do quadro (esq, cima, dir, baixo). */
    var cropMode = false
        set(v) {
            field = v
            invalidate()
        }
    var crop = floatArrayOf(0f, 0f, 1f, 1f)
    /** Proporção do recorte (largura/altura em pixels) ou 0 = livre; e o tamanho do quadro. */
    var cropAspect = 0f
    var frameW = 1
    var frameH = 1
    /** Texto do ⏱ do item selecionado (null = sem contador). */
    var durationLabel: ((Overlay) -> String)? = null
    private val pill = RectF()
    private val pillText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
    }
    var showOverlays = true
        set(v) {
            field = v
            invalidate()
        }

    private val dp = resources.displayMetrics.density
    private val selPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xFFFFC107.toInt()
        strokeWidth = 2 * dp
        pathEffect = android.graphics.DashPathEffect(floatArrayOf(8 * dp, 5 * dp), 0f)
    }
    private val knob = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFC107.toInt() }
    private val xBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xE6202020.toInt() }
    private val xRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xFFFFC107.toInt()
        strokeWidth = 1.5f * dp
    }
    private val xLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        strokeWidth = 2.2f * dp
        strokeCap = Paint.Cap.ROUND
    }
    private val shade = Paint().apply { color = 0x99000000.toInt() }
    private val frame = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xFFFFFFFF.toInt()
        strokeWidth = 2 * dp
    }
    private val grid = Paint().apply {
        color = 0x66FFFFFF
        strokeWidth = 1 * dp
    }
    private val r = RectF()

    override fun onDraw(c: Canvas) {
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return
        if (cropMode) {
            val l = crop[0] * w
            val t = crop[1] * h
            val rr = crop[2] * w
            val b = crop[3] * h
            c.drawRect(0f, 0f, w.toFloat(), t, shade)
            c.drawRect(0f, b, w.toFloat(), h.toFloat(), shade)
            c.drawRect(0f, t, l, b, shade)
            c.drawRect(rr, t, w.toFloat(), b, shade)
            for (i in 1..2) {
                c.drawLine(l + (rr - l) * i / 3, t, l + (rr - l) * i / 3, b, grid)
                c.drawLine(l, t + (b - t) * i / 3, rr, t + (b - t) * i / 3, grid)
            }
            c.drawRect(l, t, rr, b, frame)
            for ((x, y) in listOf(l to t, rr to t, l to b, rr to b)) c.drawCircle(x, y, 9 * dp, knob)
            return
        }
        if (!showOverlays) return
        Overlays.draw(c, w, h, items)
        items.getOrNull(selected)?.let { o -> drawSelection(c, o) }
        if (mode != 0) {
            if (snapX) c.drawLine(w / 2f, 0f, w / 2f, h.toFloat(), guide)
            if (snapY) c.drawLine(0f, h / 2f, w.toFloat(), h / 2f, guide)
            items.getOrNull(selected)?.takeIf { snapSquare }?.let { o ->
                Overlays.bounds(o, w, h, r)
                guideText.textSize = 12 * dp
                c.drawText("1:1", o.x * w + 6 * dp, r.top - 8 * dp - outer, guideText)
            }
        }
    }

    // ---- Alças do item escolhido (no sistema do item: giram com ele) ----

    private val handleFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
    private val handleLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xFFFFC107.toInt()
        strokeWidth = 2 * dp
    }
    private val dark = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xFF000000.toInt()
        strokeWidth = 2 * dp
        strokeCap = Paint.Cap.ROUND
    }

    /** Distância das alças de fora (✕, ⏱, proporcional) até o canto, e da bolinha de girar. */
    private val outer = 22 * dp
    private val rotOut = 32 * dp

    private fun corner(i: Int) = when (i) {
        0 -> r.left to r.top
        1 -> r.right to r.top
        2 -> r.left to r.bottom
        else -> r.right to r.bottom
    }

    private fun drawSelection(c: Canvas, o: Overlay) {
        Overlays.bounds(o, width, height, r)
        r.inset(-4 * dp, -4 * dp)
        c.save()
        c.rotate(o.rot, o.x * width, o.y * height)
        c.drawRect(r, selPaint)
        // Girar: haste e bolinha em cima, no meio.
        val (cx, ry) = inside(o, r.centerX(), r.top - rotOut)
        c.drawLine(r.centerX(), r.top, cx, ry, handleLine)
        c.drawCircle(cx, ry, 9 * dp, handleFill)
        c.drawCircle(cx, ry, 9 * dp, handleLine)
        c.drawArc(cx - 4.5f * dp, ry - 4.5f * dp, cx + 4.5f * dp, ry + 4.5f * dp, -60f, 270f, false, dark.apply { strokeWidth = 1.6f * dp })
        dark.strokeWidth = 2 * dp
        // Cantos: quadradinhos para esticar livremente.
        val s = 6 * dp
        for (i in 0..3) {
            val (x, y) = corner(i)
            c.drawRect(x - s, y - s, x + s, y + s, handleFill)
            c.drawRect(x - s, y - s, x + s, y + s, handleLine)
        }
        // Tamanho sem distorcer: quadradinho âmbar fora do canto de baixo à direita.
        val (px, py) = inside(o, r.right + outer, r.bottom + outer)
        c.drawLine(r.right, r.bottom, px, py, handleLine)
        c.drawRect(px - 9 * dp, py - 9 * dp, px + 9 * dp, py + 9 * dp, knob)
        val a = 4 * dp
        c.drawLine(px - a, py - a, px + a, py + a, dark)
        c.drawLine(px - a, py - a, px - a, py - a + 3.5f * dp, dark)
        c.drawLine(px - a, py - a, px - a + 3.5f * dp, py - a, dark)
        c.drawLine(px + a, py + a, px + a, py + a - 3.5f * dp, dark)
        c.drawLine(px + a, py + a, px + a - 3.5f * dp, py + a, dark)
        // ✕ fora do canto de cima à direita.
        val k = 11 * dp
        val (xx, xy) = inside(o, r.right + outer, r.top - outer)
        c.drawCircle(xx, xy, k, xBg)
        c.drawCircle(xx, xy, k, xRing)
        val b = 4.5f * dp
        c.drawLine(xx - b, xy - b, xx + b, xy + b, xLine)
        c.drawLine(xx - b, xy + b, xx + b, xy - b, xLine)
        // ⏱ fora do canto de cima à esquerda.
        val label = durationLabel?.invoke(o)
        if (label != null) {
            val (tx, ty) = inside(o, r.left - outer, r.top - outer)
            c.drawCircle(tx, ty, k, xBg)
            c.drawCircle(tx, ty, k, xRing)
            pillText.textSize = 12 * dp
            c.drawText(label, tx, ty - (pillText.ascent() + pillText.descent()) / 2, pillText)
        }
        // Ímã embaixo, no meio: âmbar quando ligado.
        run {
            val (mx, my) = inside(o, r.centerX(), r.bottom + rotOut)
            c.drawLine(r.centerX(), r.bottom, mx, my, handleLine)
            c.drawCircle(mx, my, k, if (magnet) knob else xBg)
            c.drawCircle(mx, my, k, xRing)
            val m = if (magnet) dark else magnetOff
            val q = 4.5f * dp
            magnetPath.reset()
            magnetPath.moveTo(mx - q, my - q)
            magnetPath.lineTo(mx - q, my + q * 0.2f)
            magnetPath.arcTo(mx - q, my - q * 0.8f, mx + q, my + q * 1.2f, 180f, -180f, false)
            magnetPath.lineTo(mx + q, my - q)
            m.style = Paint.Style.STROKE
            c.drawPath(magnetPath, m)
            c.drawLine(mx - q - 1.5f * dp, my - q * 0.35f, mx - q + 1.5f * dp, my - q * 0.35f, m)
            c.drawLine(mx + q - 1.5f * dp, my - q * 0.35f, mx + q + 1.5f * dp, my - q * 0.35f, m)
        }
        // ⏭ fora do canto de baixo à esquerda (efeitos que acompanham o movimento).
        if (Overlay.tracked(o.kind)) {
            val (nx, ny) = inside(o, r.left - outer, r.bottom + outer)
            c.drawCircle(nx, ny, k, knob)
            val q = 4 * dp
            nextPath.reset()
            nextPath.moveTo(nx - q * 1.3f, ny - q)
            nextPath.lineTo(nx + q * 0.2f, ny)
            nextPath.lineTo(nx - q * 1.3f, ny + q)
            nextPath.close()
            c.drawPath(nextPath, darkFill)
            c.drawLine(nx + q * 0.9f, ny - q, nx + q * 0.9f, ny + q, dark)
        }
        c.restore()
    }

    /**
     * Alça de fora em ([lx], [ly]) no sistema do item, trazida para dentro da prévia quando
     * cairia fora dela (item encostado na borda); volta no sistema do item.
     */
    private fun inside(o: Overlay, lx: Float, ly: Float): Pair<Float, Float> {
        val cx = o.x * width
        val cy = o.y * height
        val a = Math.toRadians(o.rot.toDouble())
        val c = cos(a).toFloat()
        val s = sin(a).toFloat()
        val m = 14 * dp
        val sx = (cx + (lx - cx) * c - (ly - cy) * s).coerceIn(m, max(m, width - m))
        val sy = (cy + (lx - cx) * s + (ly - cy) * c).coerceIn(m, max(m, height - m))
        val dx = sx - cx
        val dy = sy - cy
        return (cx + dx * c + dy * s) to (cy - dx * s + dy * c)
    }

    private fun dist(lx: Float, ly: Float, p: Pair<Float, Float>) = hypot(lx - p.first, ly - p.second)

    /** Segurando o ⏭ (o vídeo toca até soltar). */
    private var holding = false
    private val holdNext = Runnable {
        if (mode == 15) {
            holding = true
            performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            listener?.onOverlayHoldNext(selected, true)
        }
    }

    private val nextPath = android.graphics.Path()
    private val magnetPath = android.graphics.Path()
    private val magnetOff = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        strokeWidth = 2 * dp
        strokeCap = Paint.Cap.ROUND
    }
    private val darkFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF000000.toInt() }

    // ---- Toque ----

    // 0 nada, 1 mover, 2 tamanho sem distorcer, 10..13 cantos, 14 girar, 8 ✕, 9 ⏱, 15 ⏭, 16 ímã;
    // recorte: 3 mover, 4..7 cantos
    private var mode = 0
    private var lastX = 0f
    private var lastY = 0f
    private var moved = false
    private var startSize = 0f
    private var startW = 0f
    private var startH = 0f
    private var startSx = 1f
    private var startDist = 1f
    private var freeX = 0f
    private var freeY = 0f
    /** Canto arrastado: o oposto fica parado ([anchorX], [anchorY] na tela). */
    private var anchorX = 0f
    private var anchorY = 0f
    private var signX = 1f
    private var signY = 1f
    private var startBW = 1f
    private var startBH = 1f
    private val loc = FloatArray(2)
    /** Ímãs ativos agora (para desenhar as guias enquanto arrasta). */
    private var snapX = false
    private var snapY = false
    private var snapSquare = false
    private val guide = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF00E5FF.toInt()
        strokeWidth = 1.5f * dp
        pathEffect = android.graphics.DashPathEffect(floatArrayOf(6 * dp, 4 * dp), 0f)
    }
    private val guideText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF00E5FF.toInt()
        typeface = Typeface.DEFAULT_BOLD
    }

    /** Qual alça está em ([lx], [ly]) no sistema do item (−1 = nenhuma). */
    private fun handleAt(o: Overlay, lx: Float, ly: Float): Int {
        Overlays.bounds(o, width, height, r)
        r.inset(-4 * dp, -4 * dp)
        val near = 20 * dp
        if (dist(lx, ly, inside(o, r.right + outer, r.top - outer)) < near) return 8
        if (durationLabel != null && dist(lx, ly, inside(o, r.left - outer, r.top - outer)) < near) return 9
        if (Overlay.tracked(o.kind) && dist(lx, ly, inside(o, r.left - outer, r.bottom + outer)) < near) return 15
        if (dist(lx, ly, inside(o, r.right + outer, r.bottom + outer)) < near) return 2
        if (dist(lx, ly, inside(o, r.centerX(), r.bottom + rotOut)) < near) return 16
        if (dist(lx, ly, inside(o, r.centerX(), r.top - rotOut)) < near) return 14
        var best = -1
        var bd = 18 * dp
        for (i in 0..3) {
            val (x, y) = corner(i)
            val d = hypot(lx - x, ly - y)
            if (d < bd) {
                bd = d
                best = 10 + i
            }
        }
        return best
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (width <= 0 || height <= 0) return false
        if (cropMode) return cropTouch(e)
        if (!showOverlays) return false
        val x = e.x
        val y = e.y
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                moved = false
                lastX = x
                lastY = y
                mode = 0
                val sel = items.getOrNull(selected)
                if (sel != null) {
                    Overlays.toLocal(sel, width, height, x, y, loc)
                    val hnd = handleAt(sel, loc[0], loc[1])
                    if (hnd >= 0) {
                        mode = hnd
                        if (hnd == 15) {
                            holding = false
                            postDelayed(holdNext, 350)
                        }
                        startSize = sel.size
                        startW = sel.w
                        startH = sel.h
                        startSx = sel.sx
                        startDist = hypot(x - sel.x * width, y - sel.y * height).coerceAtLeast(1f)
                        if (hnd in 10..13) {
                            // Sem a folga da moldura: o tamanho real do item.
                            Overlays.bounds(sel, width, height, r)
                            startBW = r.width().coerceAtLeast(1f)
                            startBH = r.height().coerceAtLeast(1f)
                            val i = hnd - 10
                            signX = if (i == 1 || i == 3) 1f else -1f
                            signY = if (i >= 2) 1f else -1f
                            // Canto oposto, girado para a tela.
                            val a = Math.toRadians(sel.rot.toDouble())
                            val dx = -signX * startBW / 2
                            val dy = -signY * startBH / 2
                            anchorX = (sel.x * width + dx * cos(a) - dy * sin(a)).toFloat()
                            anchorY = (sel.y * height + dx * sin(a) + dy * cos(a)).toFloat()
                        }
                        parent?.requestDisallowInterceptTouchEvent(true)
                        return true
                    }
                }
                val hit = hitTest(x, y)
                if (hit < 0) {
                    if (selected >= 0) {
                        selected = -1
                        listener?.onOverlaySelected(-1)
                    }
                    return false
                }
                if (hit != selected) {
                    selected = hit
                    listener?.onOverlaySelected(hit)
                }
                mode = 1
                items.getOrNull(selected)?.let {
                    freeX = it.x
                    freeY = it.y
                }
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE -> {
                if (mode == 8 || mode == 9 || mode == 15 || mode == 16 || mode == 0) return true
                val o = items.getOrNull(selected) ?: return true
                if (!moved && abs(x - lastX) < 4 * dp && abs(y - lastY) < 4 * dp) return true
                moved = true
                when (mode) {
                    1 -> {
                        // Posição "livre" segue o dedo; o ímã só ajusta o que aparece.
                        freeX = (freeX + (x - lastX) / width).coerceIn(0f, 1f)
                        freeY = (freeY + (y - lastY) / height).coerceIn(0f, 1f)
                        lastX = x
                        lastY = y
                        val near = 8 * dp
                        snapX = magnet && abs(freeX - 0.5f) * width < near
                        snapY = magnet && abs(freeY - 0.5f) * height < near
                        o.x = if (snapX) 0.5f else freeX
                        o.y = if (snapY) 0.5f else freeY
                    }
                    2 -> {
                        val k = (hypot(x - o.x * width, y - o.y * height) / startDist).coerceIn(0.1f, 10f)
                        if (o.kind == Overlay.TEXT) {
                            o.size = (startSize * k).coerceIn(0.02f, 0.5f)
                        } else {
                            o.w = (startW * k).coerceIn(0.03f, 1.5f)
                            o.h = (startH * k).coerceIn(0.03f, 1.5f)
                        }
                    }
                    in 10..13 -> stretch(o, x, y)
                    14 -> {
                        var deg = Math.toDegrees(atan2((y - o.y * height).toDouble(), (x - o.x * width).toDouble())).toFloat() + 90f
                        // Ímã nos ângulos retos.
                        val snap = Math.round(deg / 90f) * 90f
                        if (magnet && abs(deg - snap) < 6f) deg = snap
                        deg = ((deg % 360f) + 360f) % 360f
                        o.rot = if (deg > 180f) deg - 360f else deg
                    }
                }
                invalidate()
                listener?.onOverlayChanged(false)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (mode == 15) removeCallbacks(holdNext)
                if (mode == 15 && holding) {
                    holding = false
                    performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
                    listener?.onOverlayHoldNext(selected, false)
                    mode = 0
                    return true
                }
                if (mode == 8 || mode == 9 || mode == 15 || mode == 16) {
                    val sel = items.getOrNull(selected)
                    if (sel != null && e.actionMasked == MotionEvent.ACTION_UP) {
                        // Só se soltar ainda em cima da alça.
                        Overlays.toLocal(sel, width, height, x, y, loc)
                        if (handleAt(sel, loc[0], loc[1]) == mode) {
                            when (mode) {
                                8 -> listener?.onOverlayDelete(selected)
                                9 -> listener?.onOverlayDuration(selected)
                                16 -> {
                                    magnet = !magnet
                                    performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
                                    listener?.onOverlayMagnet(magnet)
                                }
                                else -> listener?.onOverlayNextFrame(selected)
                            }
                        }
                    }
                    mode = 0
                    return true
                }
                if (moved) listener?.onOverlayChanged(true)
                mode = 0
                snapX = false
                snapY = false
                snapSquare = false
                invalidate()
            }
        }
        return true
    }

    /** Canto arrastado com o oposto parado: muda largura e altura à vontade. */
    private fun stretch(o: Overlay, x: Float, y: Float) {
        val a = Math.toRadians(o.rot.toDouble())
        val vx = x - anchorX
        val vy = y - anchorY
        // Vetor do canto fixo até o dedo, no sistema do item.
        val lx = (vx * cos(-a) - vy * sin(-a)).toFloat()
        val ly = (vx * sin(-a) + vy * cos(-a)).toFloat()
        val min = 12 * dp
        var bw = (lx * signX).coerceAtLeast(min)
        var bh = (ly * signY).coerceAtLeast(min)
        // Ímã: quadrado e círculo perfeitos.
        snapSquare = false
        if (magnet && Overlay.squarish(o.kind) && abs(bw - bh) < 10 * dp) {
            val s = (bw + bh) / 2
            bw = s
            bh = s
            snapSquare = true
        }
        // Novo centro: metade do caminho a partir do canto fixo, girado de volta.
        val hx = signX * bw / 2
        val hy = signY * bh / 2
        val cx = anchorX + (hx * cos(a) - hy * sin(a)).toFloat()
        val cy = anchorY + (hx * sin(a) + hy * cos(a)).toFloat()
        o.x = (cx / width).coerceIn(-0.5f, 1.5f)
        o.y = (cy / height).coerceIn(-0.5f, 1.5f)
        if (o.kind == Overlay.TEXT) {
            // Altura pelo tamanho da letra; largura pelo esticar.
            val ky = bh / startBH
            val kx = bw / startBW
            o.size = (startSize * ky).coerceIn(0.02f, 0.5f)
            val realKy = o.size / startSize
            o.sx = (startSx * kx / realKy).coerceIn(0.2f, 5f)
        } else {
            o.w = (bw / width).coerceIn(0.02f, 2f)
            o.h = (bh / height).coerceIn(0.02f, 2f)
        }
    }

    private fun hitTest(x: Float, y: Float): Int {
        for (i in items.indices.reversed()) {
            val o = items[i]
            Overlays.toLocal(o, width, height, x, y, loc)
            Overlays.bounds(o, width, height, r)
            r.inset(-10 * dp, -10 * dp)
            if (r.contains(loc[0], loc[1])) return i
        }
        return -1
    }

    private fun cropTouch(e: MotionEvent): Boolean {
        val x = e.x / width
        val y = e.y / height
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                lastX = x
                lastY = y
                val corners = listOf(crop[0] to crop[1], crop[2] to crop[1], crop[0] to crop[3], crop[2] to crop[3])
                val slop = 28 * dp
                val near = corners.indices.minByOrNull { hypot((corners[it].first - x) * width, (corners[it].second - y) * height) }!!
                mode = when {
                    hypot((corners[near].first - x) * width, (corners[near].second - y) * height) < slop -> 4 + near
                    x in crop[0]..crop[2] && y in crop[1]..crop[3] -> 3
                    else -> 0
                }
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = x - lastX
                val dy = y - lastY
                lastX = x
                lastY = y
                when (mode) {
                    3 -> {
                        val cw = crop[2] - crop[0]
                        val ch = crop[3] - crop[1]
                        val nl = (crop[0] + dx).coerceIn(0f, 1 - cw)
                        val nt = (crop[1] + dy).coerceIn(0f, 1 - ch)
                        crop[0] = nl; crop[1] = nt; crop[2] = nl + cw; crop[3] = nt + ch
                    }
                    in 4..7 -> dragCorner(mode - 4, x.coerceIn(0f, 1f), y.coerceIn(0f, 1f))
                    else -> return true
                }
                invalidate()
                listener?.onCropChanged(false)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (mode != 0) listener?.onCropChanged(true)
                mode = 0
            }
        }
        return true
    }

    /** Arrasta um canto (0 esq-cima, 1 dir-cima, 2 esq-baixo, 3 dir-baixo) mantendo a proporção. */
    private fun dragCorner(i: Int, x: Float, y: Float) {
        val min = 0.08f
        val fixX = if (i == 0 || i == 2) crop[2] else crop[0]
        val fixY = if (i == 0 || i == 1) crop[3] else crop[1]
        var w = abs(x - fixX).coerceAtLeast(min)
        var h = abs(y - fixY).coerceAtLeast(min)
        if (cropAspect > 0f) {
            // Proporção em frações do quadro.
            val a = cropAspect * frameH / frameW
            if (w / h > a) w = h * a else h = w / a
            val maxW = if (i == 0 || i == 2) fixX else 1 - fixX
            val maxH = if (i == 0 || i == 1) fixY else 1 - fixY
            if (w > maxW) { w = maxW; h = w / a }
            if (h > maxH) { h = maxH; w = h * a }
        }
        if (i == 0 || i == 2) { crop[0] = (fixX - w).coerceAtLeast(0f); crop[2] = fixX } else { crop[0] = fixX; crop[2] = (fixX + w).coerceAtMost(1f) }
        if (i == 0 || i == 1) { crop[1] = (fixY - h).coerceAtLeast(0f); crop[3] = fixY } else { crop[1] = fixY; crop[3] = (fixY + h).coerceAtMost(1f) }
    }

    companion object {
        /** O maior recorte centrado com a proporção [aspect] (largura/altura em pixels). */
        fun centeredCrop(aspect: Float, frameW: Int, frameH: Int): FloatArray {
            if (aspect <= 0f) return floatArrayOf(0f, 0f, 1f, 1f)
            val a = aspect * frameH / frameW
            var w = 1f
            var h = w / a
            if (h > 1f) {
                h = 1f
                w = a
            }
            return floatArrayOf((1 - w) / 2, (1 - h) / 2, (1 + w) / 2, (1 + h) / 2)
        }
    }
}

/** Mantém o filho (vídeo e a camada de cima) na proporção [aspect], centralizado. */
class FitFrame(context: Context) : FrameLayout(context) {
    var aspect = 16f / 9f
        set(v) {
            if (v > 0 && abs(v - field) > 0.001f) {
                field = v
                requestLayout()
            }
        }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        setMeasuredDimension(w, h)
        var cw = w
        var ch = (w / aspect).toInt()
        if (ch > h) {
            ch = h
            cw = (h * aspect).toInt()
        }
        val ws = MeasureSpec.makeMeasureSpec(max(cw, 1), MeasureSpec.EXACTLY)
        val hs = MeasureSpec.makeMeasureSpec(max(ch, 1), MeasureSpec.EXACTLY)
        for (i in 0 until childCount) getChildAt(i).measure(ws, hs)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            val x = (r - l - c.measuredWidth) / 2
            val y = (b - t - c.measuredHeight) / 2
            c.layout(x, y, x + c.measuredWidth, y + c.measuredHeight)
        }
    }
}
