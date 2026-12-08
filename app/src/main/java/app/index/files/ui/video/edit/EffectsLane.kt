package app.index.files.ui.video.edit

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import kotlin.math.max
import kotlin.math.min

/**
 * Faixas embaixo da linha do tempo: uma por efeito (pixelado, lupa, texto, cores, velocidade…),
 * com uma barra em todo o tempo em que ele vale no clipe à vista. Segue o zoom da linha do tempo.
 * Toque numa barra: vai para o começo dela e escolhe o efeito.
 */
class EffectsLane(context: Context) : View(context) {

    /** Uma faixa: ícone, cor e trechos (ms do arquivo do clipe à vista). [tag]: o que tocar escolhe. */
    class Row(val icon: String, val color: Int, val ranges: List<LongRange>, val tag: Any?)

    /** Janela à vista da linha do tempo: início, duração (ms) e margem lateral (px). */
    var view: () -> Triple<Double, Double, Float> = { Triple(0.0, 1.0, 0f) }
    var rows: () -> List<Row> = { emptyList() }
    var onPick: (Row, Long) -> Unit = { _, _ -> }

    private val dp = resources.displayMetrics.density
    private val rowH = 15 * dp
    private val bar = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 10 * dp
        color = 0xFF000000.toInt()
        isFakeBoldText = true
    }
    private val r = RectF()
    private var last: List<Row> = emptyList()
    private var shownRows = -1

    /** Recalcula a altura (quantas faixas) e redesenha. */
    fun refresh() {
        val n = min(rows().size, MAX_ROWS)
        if (n != shownRows) {
            shownRows = n
            visibility = if (n == 0) GONE else VISIBLE
            requestLayout()
        }
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val n = max(shownRows, 0)
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), (n * rowH + if (n > 0) 2 * dp else 0f).toInt())
    }

    override fun onDraw(c: Canvas) {
        val (start, span, pad) = view()
        val list = rows().take(MAX_ROWS)
        last = list
        val usable = width - 2 * pad
        if (usable <= 0 || span <= 0) return
        list.forEachIndexed { i, row ->
            val top = i * rowH + 2 * dp
            val bottom = top + rowH - 3 * dp
            bar.color = row.color
            for (rg in row.ranges) {
                val a = pad + (usable * ((rg.first - start) / span)).toFloat()
                val b = pad + (usable * ((rg.last + 1 - start) / span)).toFloat()
                if (b < pad || a > width - pad) continue
                val x0 = max(a, pad)
                val x1 = min(max(b, a + 3 * dp), width - pad)
                r.set(x0, top, x1, bottom)
                c.drawRoundRect(r, 4 * dp, 4 * dp, bar)
                // Ícone no começo da barra (e preso à esquerda se o começo saiu da vista).
                if (x1 - x0 > 12 * dp) {
                    c.save()
                    c.clipRect(r)
                    c.drawText(row.icon, x0 + 3 * dp, bottom - 2.5f * dp, text)
                    c.restore()
                }
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) return true
        if (e.actionMasked != MotionEvent.ACTION_UP) return true
        val i = ((e.y - 2 * dp) / rowH).toInt()
        val row = last.getOrNull(i) ?: return true
        val (start, span, pad) = view()
        val usable = width - 2 * pad
        if (usable <= 0) return true
        val ms = (start + (e.x - pad) / usable * span).toLong()
        val hit = row.ranges.firstOrNull { ms >= it.first - span * 0.01 && ms <= it.last + span * 0.01 } ?: row.ranges.firstOrNull() ?: return true
        onPick(row, hit.first)
        return true
    }

    companion object {
        const val MAX_ROWS = 6
    }
}
