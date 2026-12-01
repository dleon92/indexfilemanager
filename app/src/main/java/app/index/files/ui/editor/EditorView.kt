package app.index.files.ui.editor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * Tela do editor: mostra a foto em edição (zoom com dois dedos) e trata o dedo conforme a
 * ferramenta: traço, forma, área a borrar, toque para texto ou as alças do recorte.
 * Tudo o que sai daqui está em coordenadas da imagem.
 */
class EditorView(ctx: Context) : View(ctx) {

    interface Listener {
        fun onStroke(pts: FloatArray)
        fun onShape(x0: Float, y0: Float, x1: Float, y1: Float)
        fun onObscure(r: RectF)
        fun onTextTap(x: Float, y: Float)

        /** Toque num texto/forma (-1 = toque fora: tira a seleção). */
        fun onSelect(index: Int)

        /** Texto/forma movido ou redimensionado. */
        fun onObjectEdited(index: Int, obj: EdObj)

        /** Toque no item já selecionado (texto: editar o conteúdo). */
        fun onObjectTap(index: Int)
    }

    /** Textos e formas por cima da foto (ainda ajustáveis). */
    var objects: List<EdObj> = emptyList()
        set(v) {
            field = v
            if (selected >= v.size) selected = -1
            invalidate()
        }

    var selected = -1
        set(v) {
            field = v
            dragObj = null
            invalidate()
        }

    /** Versão em ajuste do item selecionado (arrastando ou mexendo nos controles). */
    private var dragObj: EdObj? = null

    fun previewSelected(o: EdObj?) {
        dragObj = o
        invalidate()
    }

    private val selectable get() = tool == TOOL_NONE || tool == TOOL_TEXT || tool == TOOL_SHAPE

    var listener: Listener? = null

    var bitmap: Bitmap? = null
        private set

    var tool = TOOL_NONE
        set(v) {
            field = v
            cancelGesture()
            invalidate()
        }

    // Parâmetros das ferramentas (a tela do editor ajusta).
    var color = Color.RED
    var strokeWidthImg = 8f
    var shapeKind = EditOp.SHAPE_RECT
    var shapeFill = false

    /** Prévia dos ajustes de cor (null = sem). */
    var previewColors: FloatArray? = null
        set(v) {
            field = v
            imagePaint.colorFilter = v?.let { ColorMatrixColorFilter(ColorMatrix(it)) }
            invalidate()
        }

    /** Prévia do endireitar, em graus. */
    var previewAngle = 0f
        set(v) {
            field = v
            invalidate()
        }

    /** Recorte em coordenadas da imagem. */
    val crop = RectF()
    private var cropRatio = 0f

    private val density = resources.displayMetrics.density
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop.toFloat()

    private val imagePaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val dim = Paint().apply { color = 0x99000000.toInt() }
    private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 2 * density
    }
    private val grid = Paint().apply {
        color = 0x80FFFFFF.toInt()
        strokeWidth = density
    }
    private val handle = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFC107.toInt() }
    private val dashed = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 2 * density
        pathEffect = DashPathEffect(floatArrayOf(8 * density, 6 * density), 0f)
    }

    // Enquadramento: escala base (caber na tela) × zoom do usuário, deslocado por pan.
    private var zoom = 1f
    private var panX = 0f
    private var panY = 0f
    private val m = Matrix()
    private val inv = Matrix()
    private val dest = RectF()

    fun setBitmap(b: Bitmap?, resetView: Boolean) {
        val sizeChanged = b == null || bitmap == null || b.width != bitmap!!.width || b.height != bitmap!!.height
        bitmap = b
        if (resetView || sizeChanged) {
            zoom = 1f
            panX = 0f
            panY = 0f
            if (b != null) resetCrop()
        }
        invalidate()
    }

    private fun updateMatrix() {
        val b = bitmap ?: return
        val pad = 20 * density
        val fit = min((width - 2 * pad) / b.width, (height - 2 * pad) / b.height).coerceAtLeast(0.0001f)
        val s = fit * zoom
        val w = b.width * s
        val h = b.height * s
        // Sem zoom, centralizado; com zoom, o pan não deixa a foto sair toda da tela.
        val maxX = max(0f, (w - width) / 2 + pad)
        val maxY = max(0f, (h - height) / 2 + pad)
        panX = panX.coerceIn(-maxX, maxX)
        panY = panY.coerceIn(-maxY, maxY)
        val l = (width - w) / 2 + panX
        val t = (height - h) / 2 + panY
        m.reset()
        m.postScale(s, s)
        m.postTranslate(l, t)
        m.invert(inv)
        dest.set(l, t, l + w, t + h)
    }

    /** Pixels da imagem por pixel de tela (para o traço ter a espessura vista). */
    fun viewScale(): Float {
        updateMatrix()
        val v = floatArrayOf(1f, 0f)
        m.mapVectors(v)
        return v[0]
    }

    // ---- Recorte ----

    fun setCropRatio(ratio: Float) {
        cropRatio = ratio
        resetCrop()
        invalidate()
    }

    private fun resetCrop() {
        val b = bitmap ?: return
        val bw = b.width.toFloat()
        val bh = b.height.toFloat()
        if (cropRatio <= 0f) {
            crop.set(0f, 0f, bw, bh)
        } else {
            var w = bw
            var h = w / cropRatio
            if (h > bh) {
                h = bh
                w = h * cropRatio
            }
            crop.set((bw - w) / 2, (bh - h) / 2, (bw + w) / 2, (bh + h) / 2)
        }
    }

    fun cropIsFull(): Boolean {
        val b = bitmap ?: return true
        return crop.left <= 0.5f && crop.top <= 0.5f && crop.right >= b.width - 0.5f && crop.bottom >= b.height - 0.5f
    }

    // ---- Desenho ----

    override fun onDraw(c: Canvas) {
        val b = bitmap ?: return
        updateMatrix()
        if (tool == TOOL_STRAIGHTEN && previewAngle != 0f) {
            val s = EditOp.straightenScale(b.width, b.height, previewAngle)
            c.save()
            c.clipRect(dest)
            c.translate(dest.centerX(), dest.centerY())
            c.rotate(previewAngle)
            c.scale(1f / s, 1f / s)
            c.translate(-dest.centerX(), -dest.centerY())
            c.drawBitmap(b, m, imagePaint)
            c.restore()
        } else {
            c.drawBitmap(b, m, imagePaint)
        }

        c.save()
        c.concat(m)
        objects.forEachIndexed { i, o -> (if (i == selected) dragObj ?: o else o).draw(c) }
        when (tool) {
            TOOL_DRAW -> if (stroke.size >= 2) {
                c.drawPath(EditOp.strokePath(stroke.toFloatArray()), EditOp.strokePaint(color, strokeWidthImg))
            }
            TOOL_SHAPE -> if (dragging) {
                EditOp.drawShape(c, shapeKind, sx, sy, ex, ey, color, strokeWidthImg, shapeFill)
            }
            else -> {}
        }
        c.restore()

        when (tool) {
            TOOL_OBSCURE -> if (dragging) {
                val r = RectF(min(sx, ex), min(sy, ey), max(sx, ex), max(sy, ey))
                m.mapRect(r)
                c.drawRect(r, dashed)
            }
            TOOL_CROP -> drawCrop(c)
            TOOL_STRAIGHTEN -> drawGrid(c, dest, 6)
            else -> {}
        }
        drawSelection(c)
    }

    private fun selectedObj(): EdObj? = if (selectable) objects.getOrNull(selected)?.let { dragObj ?: it } else null

    /** Pontos das alças do item selecionado, na tela. */
    private fun handles(o: EdObj): FloatArray {
        val pts = if (o is EdObj.ShapeObj && o.isSegment) floatArrayOf(o.x0, o.y0, o.x1, o.y1)
        else {
            val r = if (o is EdObj.ShapeObj) o.box() else o.bounds()
            floatArrayOf(r.left, r.top, r.right, r.top, r.left, r.bottom, r.right, r.bottom)
        }
        m.mapPoints(pts)
        return pts
    }

    private fun drawSelection(c: Canvas) {
        val o = selectedObj() ?: return
        val r = o.bounds()
        m.mapRect(r)
        r.inset(-6 * density, -6 * density)
        c.drawRect(r, dashed)
        val h = handles(o)
        var i = 0
        while (i < h.size) {
            c.drawCircle(h[i], h[i + 1], 9 * density, handle)
            c.drawCircle(h[i], h[i + 1], 9 * density, border)
            i += 2
        }
    }

    private fun drawCrop(c: Canvas) {
        val r = RectF(crop)
        m.mapRect(r)
        // Escurece fora do recorte.
        c.drawRect(dest.left, dest.top, dest.right, r.top, dim)
        c.drawRect(dest.left, r.bottom, dest.right, dest.bottom, dim)
        c.drawRect(dest.left, r.top, r.left, r.bottom, dim)
        c.drawRect(r.right, r.top, dest.right, r.bottom, dim)
        drawGrid(c, r, 3)
        c.drawRect(r, border)
        val hr = 7 * density
        for ((x, y) in listOf(r.left to r.top, r.right to r.top, r.left to r.bottom, r.right to r.bottom)) {
            c.drawCircle(x, y, hr, handle)
        }
    }

    private fun drawGrid(c: Canvas, r: RectF, n: Int) {
        for (i in 1 until n) {
            val x = r.left + r.width() * i / n
            val y = r.top + r.height() * i / n
            c.drawLine(x, r.top, x, r.bottom, grid)
            c.drawLine(r.left, y, r.right, y, grid)
        }
    }

    // ---- Toque ----

    private val stroke = ArrayList<Float>()
    private var dragging = false
    private var sx = 0f
    private var sy = 0f
    private var ex = 0f
    private var ey = 0f
    private var downX = 0f
    private var downY = 0f
    private var moved = false
    private var pinching = false
    private var pinchDist = 0f
    private var pinchMidX = 0f
    private var pinchMidY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var cropMode = CROP_NONE
    private val cropStart = RectF()

    private var objMode = OBJ_NONE
    private var objStart: EdObj? = null

    private fun cancelGesture() {
        objMode = OBJ_NONE
        objStart = null
        dragObj = null
        stroke.clear()
        dragging = false
        cropMode = CROP_NONE
    }

    private fun toImage(x: Float, y: Float): FloatArray {
        val p = floatArrayOf(x, y)
        inv.mapPoints(p)
        return p
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val b = bitmap ?: return false
        updateMatrix()
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                pinching = false
                moved = false
                downX = e.x
                downY = e.y
                lastX = e.x
                lastY = e.y
                objMode = hitSelection(e.x, e.y)
                if (objMode != OBJ_NONE) objStart = objects.getOrNull(selected) else startTool(e.x, e.y, b)
            }
            MotionEvent.ACTION_POINTER_DOWN -> if (e.pointerCount == 2) {
                // Dois dedos: zoom/arrastar; o que o primeiro dedo começava é descartado.
                cancelGesture()
                pinching = true
                pinchDist = dist(e)
                pinchMidX = (e.getX(0) + e.getX(1)) / 2
                pinchMidY = (e.getY(0) + e.getY(1)) / 2
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                if (pinching && e.pointerCount >= 2) {
                    val d = dist(e)
                    val mx = (e.getX(0) + e.getX(1)) / 2
                    val my = (e.getY(0) + e.getY(1)) / 2
                    if (pinchDist > 0) zoomBy(d / pinchDist, mx, my)
                    panX += mx - pinchMidX
                    panY += my - pinchMidY
                    pinchDist = d
                    pinchMidX = mx
                    pinchMidY = my
                    invalidate()
                } else if (!pinching) {
                    if (abs(e.x - downX) > slop || abs(e.y - downY) > slop) moved = true
                    if (objMode != OBJ_NONE) {
                        if (moved) {
                            dragObj = transformObj(e.x, e.y)
                            invalidate()
                        }
                    } else moveTool(e.x, e.y, b)
                    lastX = e.x
                    lastY = e.y
                }
            }
            MotionEvent.ACTION_UP -> {
                if (!pinching) {
                    if (objMode != OBJ_NONE) {
                        val o = dragObj
                        val i = selected
                        dragObj = null
                        if (moved && o != null) listener?.onObjectEdited(i, o) else if (!moved) listener?.onObjectTap(i)
                    } else if (!moved && selectable && tapSelect(e.x, e.y)) {
                        // Toque escolheu (ou soltou) um texto/forma.
                    } else endTool(e.x, e.y, b)
                }
                cancelGesture()
                pinching = false
                invalidate()
            }
            MotionEvent.ACTION_CANCEL -> {
                cancelGesture()
                pinching = false
                invalidate()
            }
        }
        return true
    }

    private fun dist(e: MotionEvent) = hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1))

    private fun zoomBy(f: Float, fx: Float, fy: Float) {
        val nz = (zoom * f).coerceIn(1f, 12f)
        val k = nz / zoom
        // Mantém o ponto entre os dedos no lugar.
        val cx = width / 2f + panX
        val cy = height / 2f + panY
        panX += (fx - cx) * (1 - k)
        panY += (fy - cy) * (1 - k)
        zoom = nz
    }

    private fun startTool(x: Float, y: Float, b: Bitmap) {
        val p = toImage(x, y)
        when (tool) {
            TOOL_DRAW -> {
                stroke.clear()
                stroke.add(p[0]); stroke.add(p[1])
            }
            TOOL_SHAPE, TOOL_OBSCURE -> {
                sx = p[0].coerceIn(0f, b.width.toFloat()); sy = p[1].coerceIn(0f, b.height.toFloat())
                ex = sx; ey = sy
                dragging = false
            }
            TOOL_CROP -> {
                cropMode = hitCrop(x, y)
                cropStart.set(crop)
            }
        }
    }

    private fun moveTool(x: Float, y: Float, b: Bitmap) {
        val p = toImage(x, y)
        when (tool) {
            TOOL_DRAW -> {
                stroke.add(p[0]); stroke.add(p[1])
                invalidate()
            }
            TOOL_SHAPE, TOOL_OBSCURE -> if (moved) {
                dragging = true
                ex = p[0].coerceIn(0f, b.width.toFloat()); ey = p[1].coerceIn(0f, b.height.toFloat())
                invalidate()
            }
            TOOL_CROP -> if (cropMode != CROP_NONE) {
                dragCrop(x, y, b)
                invalidate()
            } else panBy(x, y)
            else -> panBy(x, y)
        }
    }

    private fun panBy(x: Float, y: Float) {
        if (zoom <= 1f) return
        panX += x - lastX
        panY += y - lastY
        invalidate()
    }

    private fun endTool(x: Float, y: Float, b: Bitmap) {
        when (tool) {
            TOOL_DRAW -> if (stroke.size >= 2) listener?.onStroke(stroke.toFloatArray())
            TOOL_SHAPE -> if (dragging && (abs(ex - sx) > 2 || abs(ey - sy) > 2)) listener?.onShape(sx, sy, ex, ey)
            TOOL_OBSCURE -> if (dragging && abs(ex - sx) > 4 && abs(ey - sy) > 4) {
                listener?.onObscure(RectF(min(sx, ex), min(sy, ey), max(sx, ex), max(sy, ey)))
            }
            TOOL_TEXT -> if (!moved) {
                val p = toImage(x, y)
                if (p[0] in 0f..b.width.toFloat() && p[1] in 0f..b.height.toFloat()) listener?.onTextTap(p[0], p[1])
            }
        }
    }

    // ---- Textos e formas ----

    private fun tol() = 24 * density / viewScale()

    private fun hits(o: EdObj, x: Float, y: Float, tol: Float): Boolean {
        if (o is EdObj.ShapeObj && o.isSegment) {
            val extra = if (o.kind == EditOp.SHAPE_ARROW) o.width * 4 else o.width / 2
            return segDist(x, y, o.x0, o.y0, o.x1, o.y1) <= tol + extra
        }
        val r = o.bounds()
        r.inset(-tol, -tol)
        return r.contains(x, y)
    }

    private fun segDist(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
        val dx = bx - ax
        val dy = by - ay
        val l2 = dx * dx + dy * dy
        val t = if (l2 <= 0f) 0f else (((px - ax) * dx + (py - ay) * dy) / l2).coerceIn(0f, 1f)
        return hypot(px - (ax + t * dx), py - (ay + t * dy))
    }

    /** Toque simples: escolhe o item de cima no ponto; fora de todos, tira a seleção. */
    private fun tapSelect(x: Float, y: Float): Boolean {
        val p = toImage(x, y)
        val t = tol()
        for (i in objects.indices.reversed()) {
            if (hits(objects[i], p[0], p[1], t)) {
                listener?.onSelect(i)
                return true
            }
        }
        if (selected >= 0) {
            listener?.onSelect(-1)
            return true
        }
        return false
    }

    /** O dedo pegou uma alça ou o corpo do item selecionado? */
    private fun hitSelection(x: Float, y: Float): Int {
        if (!selectable) return OBJ_NONE
        val o = objects.getOrNull(selected) ?: return OBJ_NONE
        val h = handles(o)
        val r = 28 * density
        var i = 0
        while (i < h.size) {
            if (hypot(x - h[i], y - h[i + 1]) <= r) return OBJ_HANDLE0 + i / 2
            i += 2
        }
        val p = toImage(x, y)
        return if (hits(o, p[0], p[1], tol())) OBJ_MOVE else OBJ_NONE
    }

    private fun transformObj(x: Float, y: Float): EdObj? {
        val o = objStart ?: return null
        val p = toImage(x, y)
        val d = toImage(downX, downY)
        if (objMode == OBJ_MOVE) return o.moved(p[0] - d[0], p[1] - d[1])
        val k = objMode - OBJ_HANDLE0
        return when (o) {
            is EdObj.TextObj -> {
                val d0 = hypot(d[0] - o.x, d[1] - o.y).coerceAtLeast(1f)
                val d1 = hypot(p[0] - o.x, p[1] - o.y)
                o.copy(size = (o.size * d1 / d0).coerceIn(6f, 4000f))
            }
            is EdObj.ShapeObj -> if (o.isSegment) {
                if (k == 0) o.copy(x0 = p[0], y0 = p[1]) else o.copy(x1 = p[0], y1 = p[1])
            } else {
                // Canto arrastado; o oposto fica parado.
                val r = o.box()
                val fx = if (k == 0 || k == 2) r.right else r.left
                val fy = if (k == 0 || k == 1) r.bottom else r.top
                o.copy(x0 = fx, y0 = fy, x1 = p[0], y1 = p[1])
            }
        }
    }

    // Alças do recorte: cantos, bordas (só livre) e o meio (mover).
    private fun hitCrop(x: Float, y: Float): Int {
        val r = RectF(crop)
        m.mapRect(r)
        val t = 28 * density
        val nearL = abs(x - r.left) < t
        val nearR = abs(x - r.right) < t
        val nearT = abs(y - r.top) < t
        val nearB = abs(y - r.bottom) < t
        return when {
            nearL && nearT -> CROP_TL
            nearR && nearT -> CROP_TR
            nearL && nearB -> CROP_BL
            nearR && nearB -> CROP_BR
            cropRatio <= 0f && nearL && y in r.top..r.bottom -> CROP_L
            cropRatio <= 0f && nearR && y in r.top..r.bottom -> CROP_R
            cropRatio <= 0f && nearT && x in r.left..r.right -> CROP_T
            cropRatio <= 0f && nearB && x in r.left..r.right -> CROP_B
            r.contains(x, y) -> CROP_MOVE
            else -> CROP_NONE
        }
    }

    private fun dragCrop(x: Float, y: Float, b: Bitmap) {
        val p = toImage(x, y)
        val d = toImage(downX, downY)
        val bw = b.width.toFloat()
        val bh = b.height.toFloat()
        val minSide = max(16f, 48 * density / viewScale())
        val px = p[0].coerceIn(0f, bw)
        val py = p[1].coerceIn(0f, bh)
        val s = cropStart
        when (cropMode) {
            CROP_MOVE -> {
                val dx = (p[0] - d[0]).coerceIn(-s.left, bw - s.right)
                val dy = (p[1] - d[1]).coerceIn(-s.top, bh - s.bottom)
                crop.set(s.left + dx, s.top + dy, s.right + dx, s.bottom + dy)
            }
            CROP_L -> crop.left = min(px, s.right - minSide)
            CROP_R -> crop.right = max(px, s.left + minSide)
            CROP_T -> crop.top = min(py, s.bottom - minSide)
            CROP_B -> crop.bottom = max(py, s.top + minSide)
            else -> {
                // Canto: o oposto fica parado.
                val ax = if (cropMode == CROP_TL || cropMode == CROP_BL) s.right else s.left
                val ay = if (cropMode == CROP_TL || cropMode == CROP_TR) s.bottom else s.top
                val dirX = if (ax == s.right) -1f else 1f
                val dirY = if (ay == s.bottom) -1f else 1f
                var w = max(minSide, (px - ax) * dirX)
                var h = max(minSide, (py - ay) * dirY)
                if (cropRatio > 0f) {
                    if (w / h > cropRatio) w = h * cropRatio else h = w / cropRatio
                    // Não passa da borda da foto.
                    val maxW = if (dirX > 0) bw - ax else ax
                    val maxH = if (dirY > 0) bh - ay else ay
                    if (w > maxW) { w = maxW; h = w / cropRatio }
                    if (h > maxH) { h = maxH; w = h * cropRatio }
                }
                val x2 = ax + dirX * w
                val y2 = ay + dirY * h
                crop.set(min(ax, x2), min(ay, y2), max(ax, x2), max(ay, y2))
            }
        }
    }

    companion object {
        const val TOOL_NONE = 0
        const val TOOL_CROP = 1
        const val TOOL_DRAW = 2
        const val TOOL_TEXT = 3
        const val TOOL_SHAPE = 4
        const val TOOL_OBSCURE = 5
        const val TOOL_STRAIGHTEN = 6
        const val TOOL_ADJUST = 7

        private const val OBJ_NONE = 0
        private const val OBJ_MOVE = 1
        private const val OBJ_HANDLE0 = 10

        private const val CROP_NONE = 0
        private const val CROP_MOVE = 1
        private const val CROP_TL = 2
        private const val CROP_TR = 3
        private const val CROP_BL = 4
        private const val CROP_BR = 5
        private const val CROP_L = 6
        private const val CROP_R = 7
        private const val CROP_T = 8
        private const val CROP_B = 9
    }
}
