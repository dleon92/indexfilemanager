package app.index.files.ui.audio.edit

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.max

/**
 * Linha do tempo do arquivo inteiro (como no WhatsApp): forma de onda, alças de início e fim,
 * cortes no meio (selecionar, arrastar as bordas) e o ponto de reprodução. Tempos em ms.
 * Zoom: pinça com dois dedos (e arrastar com dois dedos anda), ou [zoomIn]/[zoomOut].
 */
class WaveformView(context: Context) : View(context) {

    interface Listener {
        /** Início, fim ou cortes mudaram ([done] = soltou o dedo). */
        fun onRangeChanged(done: Boolean)
        fun onSeek(ms: Long)
        fun onCutSelected(index: Int)
        /** Arrastando: posição e nível do ajuste fino (0 = normal; n = 1/2^n). [level] -1 = soltou. */
        fun onFine(ms: Long, level: Int)
        /** Toque simples (sem arrastar) em [ms], fora dos cortes. */
        fun onTap(ms: Long) {}
    }

    var listener: Listener? = null

    /** Fundo no lugar da forma de onda (editor de vídeo: miniaturas). */
    interface Painter {
        fun draw(c: Canvas, left: Float, top: Float, right: Float, bottom: Float, viewStartMs: Double, viewSpanMs: Double)
    }

    var painter: Painter? = null
        set(v) {
            field = v
            invalidate()
        }

    private var peaks = FloatArray(0)
    /** Pico de cada 10 ms (desenho com zoom). */
    private var levels = FloatArray(0)
    /** Janela visível: começo e largura em ms. */
    private var viewStart = 0.0
    private var viewSpan = 1.0
    val zoomed get() = viewSpan < durationMs - 1
    /** Parte à vista (para quem desenha alinhado embaixo, como as faixas de efeitos). */
    val viewStartMs get() = viewStart
    val viewSpanMs get() = viewSpan
    val edgePad get() = pad
    /** Chamado a cada desenho (zoom, rolagem, trechos). */
    var onDrawn: (() -> Unit)? = null
    var durationMs = 0L
        private set
    var startMs = 0L
        private set
    var endMs = 0L
        private set
    /** Cortes no meio: [início, fim) em ms, ordenados. */
    val cuts = ArrayList<LongArray>()
    var selectedCut = -1
        private set
    var playheadMs = 0L
        set(v) {
            field = v
            invalidate()
        }
    /** Começo de um corte marcado (linha tracejada vermelha), ou -1. */
    var markMs = -1L
        set(v) {
            field = v
            invalidate()
        }

    /** Editor de vídeo: divisões entre trechos, trechos apagados e o trecho selecionado. */
    var bounds = LongArray(0)
    var removed: List<LongArray> = emptyList()
    var selA = -1L
    var selB = -1L

    fun setSegments(b: LongArray, rm: List<LongArray>, a: Long, z: Long) {
        bounds = b
        removed = rm
        selA = a
        selB = z
        invalidate()
    }

    private val dp = resources.displayMetrics.density
    private val barKept = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = AMBER }
    private val barOut = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF555555.toInt() }
    private val shade = Paint().apply { color = 0x99000000.toInt() }
    private val cutFill = Paint().apply { color = 0x66F44336 }
    private val cutSel = Paint().apply { color = 0x99F44336.toInt() }
    private val cutEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFF44336.toInt(); strokeWidth = 2 * dp }
    private val handle = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = AMBER }
    private val grip = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF000000.toInt(); strokeWidth = 1.5f * dp }
    private val head = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt(); strokeWidth = 2 * dp }
    private val frame = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = AMBER; style = Paint.Style.STROKE; strokeWidth = 2 * dp }
    private val segLine = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xCCFFFFFF.toInt(); strokeWidth = 2 * dp }
    private val segRemoved = Paint().apply { color = 0xB0000000.toInt() }
    private val segRemovedX = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFF44336.toInt(); strokeWidth = 1.5f * dp }
    private val segSel = Paint().apply { color = 0x40FFC107 }
    private val segSelEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFC107.toInt(); strokeWidth = 3 * dp }
    private val overview = Paint().apply { color = 0x55FFFFFF }
    private val overviewWin = Paint().apply { color = AMBER }
    private val r = RectF()

    private val pad get() = 14 * dp

    fun setWave(p: FloatArray, durMs: Long, lv: FloatArray = levels) {
        peaks = p
        levels = lv
        durationMs = durMs
        viewStart = 0.0
        viewSpan = durMs.coerceAtLeast(1).toDouble()
        startMs = 0
        endMs = durMs
        cuts.clear()
        selectedCut = -1
        playheadMs = 0
        invalidate()
    }

    fun setRange(start: Long, end: Long, newCuts: List<LongArray>) {
        startMs = start
        endMs = end
        cuts.clear()
        newCuts.forEach { cuts.add(it.clone()) }
        if (selectedCut >= cuts.size) selectedCut = -1
        invalidate()
        listener?.onCutSelected(selectedCut)
    }

    /** Novo corte de [lenMs] centrado em [atMs] (dentro do trecho mantido). Devolve o índice. */
    fun addCut(atMs: Long, lenMs: Long): Int {
        if (durationMs <= 0) return -1
        val half = lenMs / 2
        var a = (atMs - half).coerceIn(startMs, endMs)
        var b = (a + lenMs).coerceAtMost(endMs)
        if (b - a < MIN_CUT) {
            a = (b - MIN_CUT).coerceAtLeast(startMs)
            b = (a + MIN_CUT).coerceAtMost(endMs)
        }
        if (b - a < MIN_CUT) return -1
        cuts.add(longArrayOf(a, b))
        normalizeCuts()
        selectedCut = cuts.indexOfFirst { it[0] <= a && it[1] >= b }
        invalidate()
        listener?.onCutSelected(selectedCut)
        return selectedCut
    }

    /** Início e fim novos e mais cortes (somados aos que já existem). */
    fun applyTrim(start: Long, end: Long, more: List<LongArray>) {
        startMs = start.coerceIn(0, durationMs)
        endMs = end.coerceIn(startMs, durationMs)
        more.forEach { cuts.add(it.clone()) }
        normalizeCuts()
        select(-1)
    }

    fun setStart(ms: Long) {
        startMs = ms.coerceIn(0, (endMs - MIN_KEEP).coerceAtLeast(0))
        invalidate()
    }

    fun setEnd(ms: Long) {
        endMs = ms.coerceIn((startMs + MIN_KEEP).coerceAtMost(durationMs), durationMs)
        invalidate()
    }

    /** Corte de [a] a [b] (juntado a cortes vizinhos que encostem). */
    fun addCutRange(a: Long, b: Long) {
        val x = a.coerceIn(0, durationMs)
        val y = b.coerceIn(0, durationMs)
        if (y - x < MIN_CUT) return
        cuts.add(longArrayOf(x, y))
        normalizeCuts()
        select(cuts.indexOfFirst { it[0] <= x && it[1] >= y })
    }

    fun removeSelectedCut() {
        if (selectedCut !in cuts.indices) return
        cuts.removeAt(selectedCut)
        select(-1)
    }

    fun select(i: Int) {
        selectedCut = i
        invalidate()
        listener?.onCutSelected(i)
    }

    /** Junta cortes sobrepostos e mantém em ordem. */
    private fun normalizeCuts() {
        cuts.sortBy { it[0] }
        var i = 0
        while (i < cuts.size - 1) {
            if (cuts[i + 1][0] <= cuts[i][1]) {
                cuts[i][1] = max(cuts[i][1], cuts[i + 1][1])
                cuts.removeAt(i + 1)
            } else i++
        }
    }

    private fun xOf(ms: Long): Float =
        if (durationMs <= 0) pad else pad + ((width - 2 * pad) * ((ms - viewStart) / viewSpan)).toFloat()

    private fun msOf(x: Float): Long =
        if (durationMs <= 0) 0 else (viewStart + (x - pad) / (width - 2 * pad) * viewSpan).toLong().coerceIn(0, durationMs)

    // ---- Zoom ----

    private fun setView(start: Double, span: Double) {
        val minSpan = MIN_SPAN.toDouble().coerceAtMost(durationMs.toDouble())
        viewSpan = span.coerceIn(minSpan, durationMs.coerceAtLeast(1).toDouble())
        viewStart = start.coerceIn(0.0, (durationMs - viewSpan).coerceAtLeast(0.0))
        invalidate()
    }

    /** Amplia 2× em volta do ponto de reprodução (ou do meio, se ele não estiver à vista). */
    fun zoomIn() {
        val c = if (playheadMs >= viewStart && playheadMs <= viewStart + viewSpan) playheadMs.toDouble() else viewStart + viewSpan / 2
        val ns = viewSpan / 2
        setView(c - (c - viewStart) / 2, ns)
    }

    fun zoomOut() {
        val c = viewStart + viewSpan / 2
        val ns = viewSpan * 2
        setView(c - ns / 2, ns)
    }

    /** Durante a prévia: se o ponto sai da janela, a janela anda junto. */
    fun follow(ms: Long) {
        if (!zoomed) return
        if (ms < viewStart || ms > viewStart + viewSpan) setView(ms - viewSpan * 0.1, viewSpan)
    }

    /** Pico entre [a] e [b] ms: dos trechos de 10 ms quando cabem, senão da forma de onda geral. */
    private fun peakBetween(a: Double, b: Double): Float {
        if (durationMs <= 0) return 0f
        val bucketMs = durationMs.toDouble() / peaks.size.coerceAtLeast(1)
        var v = 0f
        if (levels.isNotEmpty() && (b - a) < bucketMs * 2) {
            val i0 = (a / 10).toInt().coerceIn(0, levels.size - 1)
            val i1 = (b / 10).toInt().coerceIn(i0 + 1, levels.size)
            for (k in i0 until i1) v = max(v, levels[k])
        } else if (peaks.isNotEmpty()) {
            val p0 = (a / bucketMs).toInt().coerceIn(0, peaks.size - 1)
            val p1 = (b / bucketMs).toInt().coerceIn(p0 + 1, peaks.size)
            for (k in p0 until p1) v = max(v, peaks[k])
        }
        return v
    }

    private fun inCut(ms: Long) = cuts.any { ms >= it[0] && ms < it[1] }

    override fun onDraw(c: Canvas) {
        onDrawn?.invoke()
        val h = height.toFloat()
        val top = 6 * dp
        val bottom = h - 6 * dp
        val mid = (top + bottom) / 2
        val usable = width - 2 * pad
        val pt = painter
        if (pt != null && usable > 0 && durationMs > 0) {
            pt.draw(c, pad, top, width - pad, bottom, viewStart, viewSpan)
        } else if (peaks.isNotEmpty() && usable > 0) {
            val bw = 3 * dp
            val gap = 1.5f * dp
            val n = (usable / (bw + gap)).toInt().coerceAtLeast(1)
            val per = viewSpan / n
            for (i in 0 until n) {
                val v = peakBetween(viewStart + i * per, viewStart + (i + 1) * per)
                val hh = max(2 * dp, (bottom - top) / 2 * v)
                val x = pad + i * (bw + gap)
                val ms = msOf(x + bw / 2)
                val kept = ms in startMs until endMs && !inCut(ms)
                r.set(x, mid - hh, x + bw, mid + hh)
                c.drawRoundRect(r, bw / 2, bw / 2, if (kept) barKept else barOut)
            }
        }
        // Com zoom: faixa no alto mostrando que parte do arquivo está à vista.
        if (zoomed && durationMs > 0) {
            c.drawRect(pad, 0f, width - pad, 3 * dp, overview)
            val a = pad + (usable * viewStart / durationMs).toFloat()
            val b = pad + (usable * (viewStart + viewSpan) / durationMs).toFloat()
            c.drawRect(a, 0f, max(b, a + 3 * dp), 3 * dp, overviewWin)
        }
        // Cortes no meio.
        cuts.forEachIndexed { i, cut ->
            val a = xOf(cut[0])
            val b = xOf(cut[1])
            c.drawRect(a, top, b, bottom, if (i == selectedCut) cutSel else cutFill)
            if (i == selectedCut) {
                c.drawLine(a, top, a, bottom, cutEdge)
                c.drawLine(b, top, b, bottom, cutEdge)
                c.drawCircle(a, top + 2 * dp, 6 * dp, cutEdge)
                c.drawCircle(b, bottom - 2 * dp, 6 * dp, cutEdge)
            }
        }
        // Trechos (editor de vídeo): apagados riscados, o selecionado em destaque, divisões.
        for (rm in removed) {
            val a = xOf(rm[0])
            val b = xOf(rm[1])
            c.drawRect(a, top, b, bottom, segRemoved)
            c.drawLine(a, top, b, bottom, segRemovedX)
            c.drawLine(a, bottom, b, top, segRemovedX)
        }
        if (selA >= 0 && selB > selA) {
            val a = xOf(selA)
            val b = xOf(selB)
            c.drawRect(a, 0f, b, h, segSel)
            c.drawLine(a, 0f, a, h, segSelEdge)
            c.drawLine(b, 0f, b, h, segSelEdge)
            c.drawLine(a, 1.5f * dp, b, 1.5f * dp, segSelEdge)
            c.drawLine(a, h - 1.5f * dp, b, h - 1.5f * dp, segSelEdge)
        }
        for (ms in bounds) {
            val x = xOf(ms)
            c.drawLine(x, top, x, bottom, segLine)
            c.drawCircle(x, top + 3 * dp, 3 * dp, segLine)
        }
        // Começo e fim cortados: escurece fora e põe as alças.
        val sx = xOf(startMs)
        val ex = xOf(endMs)
        if (sx > 0) c.drawRect(0f, 0f, sx, h, shade)
        if (ex < width) c.drawRect(ex.coerceAtLeast(0f), 0f, width.toFloat(), h, shade)
        c.drawRect(sx, 1 * dp, ex, h - 1 * dp, frame)
        drawHandle(c, sx, h, true)
        drawHandle(c, ex, h, false)
        // Corte marcado pela metade.
        if (markMs >= 0 && durationMs > 0) {
            val mx = xOf(markMs)
            var y = 0f
            while (y < h) {
                c.drawLine(mx, y, mx, minOf(y + 6 * dp, h), cutEdge)
                y += 10 * dp
            }
        }
        // Ponto de reprodução.
        if (durationMs > 0) {
            val px = xOf(playheadMs)
            c.drawLine(px, 0f, px, h, head)
        }
    }

    private fun drawHandle(c: Canvas, x: Float, h: Float, left: Boolean) {
        val w = 12 * dp
        if (left) r.set(x - w, 0f, x, h) else r.set(x, 0f, x + w, h)
        c.drawRoundRect(r, 4 * dp, 4 * dp, handle)
        val cx = r.centerX()
        c.drawLine(cx - 1.5f * dp, h / 2 - 8 * dp, cx - 1.5f * dp, h / 2 + 8 * dp, grip)
        c.drawLine(cx + 1.5f * dp, h / 2 - 8 * dp, cx + 1.5f * dp, h / 2 + 8 * dp, grip)
    }

    // ---- Toque ----

    private var drag = DRAG_NONE
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var moved = false
    /** Posição exata do que está sendo arrastado (passos relativos, como no player de vídeo). */
    private var exact = 0.0
    private var level = 0
    /** Dois dedos: zoom e arrastar a janela. */
    private var pinching = false
    private var pinchDist = 1f
    private var pinchSpan = 1.0
    private var pinchFocusMs = 0.0

    private fun dist(e: MotionEvent): Float {
        val dx = e.getX(0) - e.getX(1)
        val dy = e.getY(0) - e.getY(1)
        return kotlin.math.sqrt(dx * dx + dy * dy).coerceAtLeast(1f)
    }

    private fun focusX(e: MotionEvent) = (e.getX(0) + e.getX(1)) / 2

    /** Valor atual do que está sendo arrastado. */
    private fun dragValue(): Long = when (drag) {
        DRAG_START -> startMs
        DRAG_END -> endMs
        DRAG_CUT_A -> cuts.getOrNull(selectedCut)?.get(0) ?: 0
        DRAG_CUT_B -> cuts.getOrNull(selectedCut)?.get(1) ?: 0
        else -> msOf(downX)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (durationMs <= 0) return false
        val x = e.x
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                downX = x
                downY = e.y
                moved = false
                pinching = false
                drag = pick(x)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (e.pointerCount == 2) {
                    // Segundo dedo: vira zoom (o arraste de alça que vinha termina onde está).
                    if (drag != DRAG_NONE && moved) listener?.onRangeChanged(true)
                    if (moved) listener?.onFine(playheadMs, -1)
                    drag = DRAG_NONE
                    pinching = true
                    pinchDist = dist(e)
                    pinchSpan = viewSpan
                    pinchFocusMs = viewStart + (focusX(e) - pad) / (width - 2 * pad) * viewSpan
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (pinching) {
                    if (e.pointerCount >= 2) {
                        val ns = (pinchSpan * pinchDist / dist(e)).coerceIn(MIN_SPAN.toDouble().coerceAtMost(durationMs.toDouble()), durationMs.toDouble())
                        setView(pinchFocusMs - (focusX(e) - pad) / (width - 2 * pad) * ns, ns)
                    }
                    return true
                }
                if (!moved && abs(x - downX) < 6 * dp && abs(e.y - downY) < 6 * dp) return true
                if (!moved) {
                    moved = true
                    exact = dragValue().toDouble()
                    lastX = downX
                }
                // Ajuste fino: quanto mais o dedo se afasta (para cima ou para baixo) de onde
                // começou, mais devagar anda (1/2, 1/4... até 1/64).
                val away = abs(e.y - downY)
                level = if (away < FINE_START * dp) 0 else minOf(6, 1 + ((away - FINE_START * dp) / (FINE_STEP * dp)).toInt())
                exact = (exact + (x - lastX) / (width - 2 * pad) * viewSpan / (1 shl level)).coerceIn(0.0, durationMs.toDouble())
                lastX = x
                val ms = exact.toLong()
                when (drag) {
                    DRAG_START -> startMs = ms.coerceIn(0, endMs - MIN_KEEP)
                    DRAG_END -> endMs = ms.coerceIn(startMs + MIN_KEEP, durationMs)
                    DRAG_CUT_A -> cuts.getOrNull(selectedCut)?.let { cut ->
                        val lo = cuts.getOrNull(selectedCut - 1)?.get(1) ?: 0
                        cut[0] = ms.coerceIn(lo, cut[1] - MIN_CUT)
                    }
                    DRAG_CUT_B -> cuts.getOrNull(selectedCut)?.let { cut ->
                        val hi = cuts.getOrNull(selectedCut + 1)?.get(0) ?: durationMs
                        cut[1] = ms.coerceIn(cut[0] + MIN_CUT, hi)
                    }
                    else -> {
                        playheadMs = ms
                        listener?.onSeek(ms)
                    }
                }
                // Limites (alças não se cruzam): o valor exato segue o que ficou.
                exact = dragValue().takeIf { drag != DRAG_NONE }?.toDouble() ?: exact
                listener?.onFine(if (drag == DRAG_NONE) ms else dragValue(), level)
                if (drag != DRAG_NONE) {
                    invalidate()
                    listener?.onRangeChanged(false)
                }
            }
            MotionEvent.ACTION_UP -> {
                if (pinching) {
                    pinching = false
                    return true
                }
                if (!moved && drag == DRAG_NONE) {
                    val ms = msOf(x)
                    val hit = cuts.indexOfFirst { ms >= it[0] && ms < it[1] }
                    if (hit >= 0) {
                        select(if (hit == selectedCut) -1 else hit)
                    } else {
                        if (selectedCut >= 0) select(-1)
                        playheadMs = ms
                        listener?.onSeek(ms)
                        listener?.onTap(ms)
                    }
                } else if (drag != DRAG_NONE) {
                    listener?.onRangeChanged(true)
                }
                if (moved) listener?.onFine(playheadMs, -1)
                drag = DRAG_NONE
            }
            MotionEvent.ACTION_CANCEL -> {
                pinching = false
                if (drag != DRAG_NONE) listener?.onRangeChanged(true)
                if (moved) listener?.onFine(playheadMs, -1)
                drag = DRAG_NONE
            }
        }
        return true
    }

    /** O que está sob o dedo: alça de início/fim, borda do corte selecionado ou nada. */
    private fun pick(x: Float): Int {
        val slop = 22 * dp
        val cands = ArrayList<Pair<Float, Int>>()
        cuts.getOrNull(selectedCut)?.let {
            cands.add(abs(x - xOf(it[0])) to DRAG_CUT_A)
            cands.add(abs(x - xOf(it[1])) to DRAG_CUT_B)
        }
        cands.add(abs(x - (xOf(startMs) - 6 * dp)) to DRAG_START)
        cands.add(abs(x - (xOf(endMs) + 6 * dp)) to DRAG_END)
        val best = cands.minByOrNull { it.first } ?: return DRAG_NONE
        return if (best.first <= slop) best.second else DRAG_NONE
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val h = resolveSize((120 * dp).toInt(), heightMeasureSpec)
        setMeasuredDimension(getDefaultSize(suggestedMinimumWidth, widthMeasureSpec), h)
    }

    companion object {
        private const val AMBER = 0xFFFFC107.toInt()
        const val MIN_KEEP = 500L
        const val MIN_CUT = 100L
        /** Zoom máximo: 2 s na largura toda. */
        private const val MIN_SPAN = 2000L
        /** dp de afastamento até começar o ajuste fino, e altura de cada nível. */
        private const val FINE_START = 18f
        private const val FINE_STEP = 26f
        private const val DRAG_NONE = 0
        private const val DRAG_START = 1
        private const val DRAG_END = 2
        private const val DRAG_CUT_A = 3
        private const val DRAG_CUT_B = 4
    }
}
