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

        /** ✕ do item selecionado. */
        fun onObjectDelete(index: Int)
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

    private val selectable get() = tool == TOOL_NONE || tool == TOOL_TEXT || tool == TOOL_SHAPE || tool == TOOL_OBSCURE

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

    /** Camada da tela (só quando há área borrada: ela precisa do que está embaixo). */
    private var layer: Bitmap? = null

    override fun onDraw(c: Canvas) {
        val b = bitmap ?: return
        updateMatrix()
        val list = objects.mapIndexed { i, o -> if (i == selected) dragObj ?: o else o }
        if (list.any { it is EdObj.ObscureObj } && width > 0 && height > 0) {
            var l = layer
            if (l == null || l.width != width || l.height != height) {
                l?.recycle()
                l = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                layer = l
            }
            l!!.eraseColor(Color.TRANSPARENT)
            drawPhoto(Canvas(l), b)
            EditOp.drawObjects(l, m, list, max(b.width, b.height))
            c.drawBitmap(l, 0f, 0f, null)
        } else {
            layer?.recycle()
            layer = null
            drawPhoto(c, b)
            c.save()
            c.concat(m)
            list.forEach { it.draw(c) }
            c.restore()
        }

        c.save()
        c.concat(m)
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

        if (snapSquare) drawSnapLabel(c)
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

    /** "1:1" acima do quadrado/círculo perfeito (desenhando ou redimensionando). */
    private fun drawSnapLabel(c: Canvas) {
        val r: RectF = if (dragging && tool == TOOL_SHAPE) {
            RectF(min(sx, ex), min(sy, ey), max(sx, ex), max(sy, ey))
        } else {
            val o = dragObj ?: return
            val pts = o.corners()
            RectF(min(min(pts[0], pts[2]), min(pts[4], pts[6])), min(min(pts[1], pts[3]), min(pts[5], pts[7])), 0f, 0f).also {
                it.right = max(max(pts[0], pts[2]), max(pts[4], pts[6]))
                it.bottom = max(max(pts[1], pts[3]), max(pts[5], pts[7]))
            }
        }
        m.mapRect(r)
        snapText.textSize = 13 * density
        val tx = r.centerX()
        val ty = r.top - 14 * density
        val tw = snapText.measureText("1:1") / 2 + 8 * density
        c.drawRoundRect(tx - tw, ty - 14 * density, tx + tw, ty + 6 * density, 10 * density, 10 * density, snapBg)
        c.drawText("1:1", tx, ty, snapText)
    }

    private val snapText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        textAlign = Paint.Align.CENTER
        typeface = android.graphics.Typeface.DEFAULT_BOLD
    }
    private val snapBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFC107.toInt() }

    /** O ímã de 1:1 está segurando a forma agora (avisa com um toque ao encaixar). */
    private var snapSquare = false

    private fun setSnap(on: Boolean) {
        if (on && !snapSquare) performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
        snapSquare = on
    }

    private fun squarish(kind: Int) = kind == EditOp.SHAPE_RECT || kind == EditOp.SHAPE_OVAL || kind == EditOp.SHAPE_STAR

    private fun drawPhoto(c: Canvas, b: Bitmap) {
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
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        layer?.recycle()
        layer = null
    }

    private fun selectedObj(): EdObj? = if (selectable) objects.getOrNull(selected)?.let { dragObj ?: it } else null

    /**
     * Alças do item selecionado, na tela: (tipo, x, y). Linha/seta: as duas pontas. Os outros:
     * cantos (esticar livre), quadradinho de fora embaixo à direita (tamanho sem distorcer; texto
     * não tem: os cantos já mantêm a proporção), bolinha de girar em cima e ✕ em cima à direita.
     */
    private fun handles(o: EdObj): List<Triple<Int, Float, Float>> {
        val out = ArrayList<Triple<Int, Float, Float>>()
        fun add(kind: Int, x: Float, y: Float, local: Boolean) {
            val q = if (local) o.toImage(x, y) else floatArrayOf(x, y)
            m.mapPoints(q)
            out.add(Triple(kind, q[0], q[1]))
        }
        if (o is EdObj.ShapeObj && o.isSegment) {
            add(0, o.x0, o.y0, false)
            add(1, o.x1, o.y1, false)
            return out
        }
        val vs = viewScale()
        val r = o.box()
        val outer = 22 * density / vs
        add(0, r.left, r.top, true)
        add(1, r.right, r.top, true)
        add(2, r.left, r.bottom, true)
        add(3, r.right, r.bottom, true)
        if (o !is EdObj.TextObj) add(H_PROP, r.right + outer, r.bottom + outer, true)
        add(H_ROT, r.centerX(), r.top - 34 * density / vs, true)
        add(H_DEL, r.right + outer, r.top - outer, true)
        return out
    }

    private val knob = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFC107.toInt() }
    private val white = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFC107.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 2 * density
    }
    private val darkLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        style = Paint.Style.STROKE
        strokeWidth = 2 * density
        strokeCap = Paint.Cap.ROUND
    }
    private val xBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xE6202020.toInt() }
    private val xLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 2 * density
        strokeCap = Paint.Cap.ROUND
    }

    private fun drawSelection(c: Canvas) {
        val o = selectedObj() ?: return
        // Contorno tracejado, girado com o item.
        val r = o.bounds()
        val pad = 6 * density / viewScale()
        r.inset(-pad, -pad)
        val pts = floatArrayOf(r.left, r.top, r.right, r.top, r.right, r.bottom, r.left, r.bottom)
        for (i in 0 until 4) {
            val q = o.toImage(pts[i * 2], pts[i * 2 + 1])
            pts[i * 2] = q[0]
            pts[i * 2 + 1] = q[1]
        }
        m.mapPoints(pts)
        val path = android.graphics.Path().apply {
            moveTo(pts[0], pts[1]); lineTo(pts[2], pts[3]); lineTo(pts[4], pts[5]); lineTo(pts[6], pts[7]); close()
        }
        c.drawPath(path, dashed)
        val hs = handles(o)
        val segment = o is EdObj.ShapeObj && o.isSegment
        // Haste da bolinha de girar (do meio de cima).
        hs.firstOrNull { it.first == H_ROT }?.let { h ->
            val b = o.box()
            val q = o.toImage(b.centerX(), b.top)
            m.mapPoints(q)
            c.drawLine(q[0], q[1], h.second, h.third, ring)
        }
        val sq = 6 * density
        for ((k, x, y) in hs) {
            when {
                segment -> {
                    c.drawCircle(x, y, 9 * density, handle)
                    c.drawCircle(x, y, 9 * density, border)
                }
                k in 0..3 -> {
                    c.drawRect(x - sq, y - sq, x + sq, y + sq, white)
                    c.drawRect(x - sq, y - sq, x + sq, y + sq, ring)
                }
                k == H_PROP -> {
                    c.drawRect(x - 9 * density, y - 9 * density, x + 9 * density, y + 9 * density, knob)
                    val a = 4 * density
                    c.drawLine(x - a, y - a, x + a, y + a, darkLine)
                    c.drawLine(x - a, y - a, x - a, y - a + 3.5f * density, darkLine)
                    c.drawLine(x - a, y - a, x - a + 3.5f * density, y - a, darkLine)
                    c.drawLine(x + a, y + a, x + a, y + a - 3.5f * density, darkLine)
                    c.drawLine(x + a, y + a, x + a - 3.5f * density, y + a, darkLine)
                }
                k == H_ROT -> {
                    c.drawCircle(x, y, 10 * density, white)
                    c.drawCircle(x, y, 10 * density, ring)
                    val a = 4.5f * density
                    c.drawArc(x - a, y - a, x + a, y + a, -60f, 270f, false, darkLine)
                }
                k == H_DEL -> {
                    c.drawCircle(x, y, 11 * density, xBg)
                    c.drawCircle(x, y, 11 * density, ring)
                    val a = 4.5f * density
                    c.drawLine(x - a, y - a, x + a, y + a, xLine)
                    c.drawLine(x - a, y + a, x + a, y - a, xLine)
                }
            }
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
        snapSquare = false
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
                    if (objMode == OBJ_HANDLE0 + H_DEL) {
                        dragObj = null
                        if (!moved) listener?.onObjectDelete(selected)
                    } else if (objMode != OBJ_NONE) {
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
                // Ímã: quadrado e círculo perfeitos ao desenhar.
                if (tool == TOOL_SHAPE && squarish(shapeKind)) {
                    val w = abs(ex - sx)
                    val h = abs(ey - sy)
                    val near = abs(w - h) < 10 * density / viewScale()
                    if (near) {
                        val s = (w + h) / 2
                        ex = sx + if (ex >= sx) s else -s
                        ey = sy + if (ey >= sy) s else -s
                    }
                    setSnap(near)
                }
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
        val q = o.toLocal(x, y)
        return r.contains(q[0], q[1])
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
        // A alça mais perto do dedo (as de fora vêm primeiro: ficam perto dos cantos).
        val r = 26 * density
        var best = -1
        var bestD = Float.MAX_VALUE
        for ((k, hx, hy) in handles(o)) {
            val d = hypot(x - hx, y - hy)
            if (d <= r && d < bestD) {
                best = k
                bestD = d
            }
        }
        if (best >= 0) return OBJ_HANDLE0 + best
        val p = toImage(x, y)
        return if (hits(o, p[0], p[1], tol())) OBJ_MOVE else OBJ_NONE
    }

    private fun transformObj(x: Float, y: Float): EdObj? {
        val o = objStart ?: return null
        val p = toImage(x, y)
        val d = toImage(downX, downY)
        if (objMode == OBJ_MOVE) return o.moved(p[0] - d[0], p[1] - d[1])
        val k = objMode - OBJ_HANDLE0
        if (k == H_DEL) return null
        if (o is EdObj.ShapeObj && o.isSegment) {
            return if (k == 0) o.copy(x0 = p[0], y0 = p[1]) else o.copy(x1 = p[0], y1 = p[1])
        }
        if (k == H_ROT) {
            val cx = o.centerX()
            val cy = o.centerY()
            val a0 = Math.toDegrees(kotlin.math.atan2((d[1] - cy).toDouble(), (d[0] - cx).toDouble()))
            val a1 = Math.toDegrees(kotlin.math.atan2((p[1] - cy).toDouble(), (p[0] - cx).toDouble()))
            var r = (o.rot + (a1 - a0)).toFloat()
            r = ((r % 360f) + 540f) % 360f - 180f
            // Encaixa em 0°, 90°, 180°…
            val snap = Math.round(r / 90f) * 90f
            if (abs(r - snap) < 4f) r = snap
            return o.withRot(if (r == -180f) 180f else r)
        }
        if (o is EdObj.TextObj) {
            // Texto: os cantos mudam o tamanho da letra.
            val d0 = hypot(d[0] - o.x, d[1] - o.y).coerceAtLeast(1f)
            val d1 = hypot(p[0] - o.x, p[1] - o.y)
            return o.copy(size = (o.size * d1 / d0).coerceIn(6f, 4000f))
        }
        val b = o.box()
        val pl = o.toLocal(p[0], p[1])
        val minSide = max(4f, 16 * density / viewScale())
        val nr: RectF = if (k == H_PROP) {
            // Sem distorcer: o canto de cima à esquerda fica, o tamanho segue a distância.
            val sl = o.toLocal(d[0], d[1])
            val f = (hypot(pl[0] - b.left, pl[1] - b.top) / hypot(sl[0] - b.left, sl[1] - b.top).coerceAtLeast(1f))
                .coerceAtLeast(minSide / min(b.width(), b.height()).coerceAtLeast(1f))
            RectF(b.left, b.top, b.left + b.width() * f, b.top + b.height() * f)
        } else {
            // Canto arrastado livremente; o oposto fica parado.
            val fx = if (k == 0 || k == 2) b.right else b.left
            val fy = if (k == 0 || k == 1) b.bottom else b.top
            var nx = if (fx == b.right) min(pl[0], fx - minSide) else max(pl[0], fx + minSide)
            var ny = if (fy == b.bottom) min(pl[1], fy - minSide) else max(pl[1], fy + minSide)
            // Ímã: quadrado e círculo perfeitos.
            if (o is EdObj.ShapeObj && squarish(o.kind)) {
                val w = abs(nx - fx)
                val h = abs(ny - fy)
                val near = abs(w - h) < 10 * density / viewScale()
                if (near) {
                    val s = (w + h) / 2
                    nx = fx + if (nx >= fx) s else -s
                    ny = fy + if (ny >= fy) s else -s
                }
                setSnap(near)
            }
            RectF(min(fx, nx), min(fy, ny), max(fx, nx), max(fy, ny))
        }
        // O retângulo novo, girado em torno do centro antigo: o centro dele vai para a imagem.
        val c = o.toImage(nr.centerX(), nr.centerY())
        val hw = nr.width() / 2
        val hh = nr.height() / 2
        return o.withBox(RectF(c[0] - hw, c[1] - hh, c[0] + hw, c[1] + hh))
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

        // Alças além dos cantos (0..3) e das pontas da linha (0..1).
        private const val H_PROP = 4
        private const val H_ROT = 5
        private const val H_DEL = 6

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
