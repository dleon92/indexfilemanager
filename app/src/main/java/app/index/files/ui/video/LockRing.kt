package app.index.files.ui.video

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import app.index.files.R
import kotlin.math.cos
import kotlin.math.PI

/**
 * Cadeado do player bloqueado, pequeno, no canto. Parado, o cadeado gira na horizontal (como uma
 * moeda) para mostrar que está esperando; [startHold] (dedo segurando em qualquer lugar da tela)
 * enche o anel em volta como um relógio e, ao dar a volta completa, chama [onUnlock]. [reset] zera.
 * Não recebe toques: quem decide é o player.
 */
class LockRing @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {

    /** Tempo da volta completa. */
    var holdMs = 5000L

    /** Volta completa: desbloquear. */
    var onUnlock: () -> Unit = {}

    private val d = resources.displayMetrics.density
    private val amber = 0xFFFFC107.toInt()
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x66000000 }
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0x40FFFFFF }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = amber; strokeCap = Paint.Cap.ROUND
    }
    private val icon = ContextCompat.getDrawable(ctx, R.drawable.ic_lock)!!.mutate().apply { setTint(amber) }
    private val oval = RectF()
    private var progress = 0f

    // Relógio próprio (não ValueAnimator): com as animações desligadas no Android ele terminaria na hora.
    private var downAt = 0L
    private var spinStart = SystemClock.uptimeMillis()
    var holding = false
        private set

    private val frame = object : Runnable {
        override fun run() {
            if (!isAttachedToWindow || visibility != VISIBLE) return
            if (holding) {
                progress = ((SystemClock.uptimeMillis() - downAt).toFloat() / holdMs).coerceIn(0f, 1f)
                if (progress >= 1f) {
                    holding = false
                    progress = 0f
                    invalidate()
                    onUnlock()
                    return
                }
            }
            invalidate()
            postOnAnimation(this)
        }
    }

    override fun onDraw(c: Canvas) {
        val sw = if (width < 56 * d) 2.5f * d else 3.5f * d
        track.strokeWidth = sw
        ring.strokeWidth = sw
        val cx = width / 2f
        val cy = height / 2f
        val r = minOf(width, height) / 2f - sw
        c.drawCircle(cx, cy, r, bg)
        c.drawCircle(cx, cy, r, track)
        oval.set(cx - r, cy - r, cx + r, cy + r)
        if (progress > 0f) c.drawArc(oval, -90f, 360f * progress, false, ring)
        // Esperando: uma volta de "moeda" (1 s) e uma pausa (0,8 s). Segurando: parado, de frente.
        val sx = if (holding) 1f else {
            val t = (SystemClock.uptimeMillis() - spinStart) % 1800L
            if (t < 1000L) cos(t / 1000.0 * 2 * PI).toFloat() else 1f
        }
        val s = (r * 1.0f).toInt()
        c.save()
        c.scale(if (kotlin.math.abs(sx) < 0.08f) 0.08f * (if (sx < 0) -1 else 1) else sx, 1f, cx, cy)
        icon.setBounds((cx - s / 2).toInt(), (cy - s / 2).toInt(), (cx + s / 2).toInt(), (cy + s / 2).toInt())
        icon.draw(c)
        c.restore()
    }

    /** Mostra (girando, esperando). */
    fun show() {
        if (visibility != VISIBLE) {
            spinStart = SystemClock.uptimeMillis()
            visibility = VISIBLE
        }
        removeCallbacks(frame)
        postOnAnimation(frame)
    }

    fun hide() {
        reset()
        visibility = GONE
        removeCallbacks(frame)
    }

    /** Dedo encostou na tela: começa a encher o anel. */
    fun startHold() {
        show()
        holding = true
        downAt = SystemClock.uptimeMillis()
    }

    /** Dedo saiu antes da volta completa: zera e volta a girar. */
    fun reset() {
        if (holding) spinStart = SystemClock.uptimeMillis()
        holding = false
        progress = 0f
        invalidate()
    }

    override fun onDetachedFromWindow() {
        holding = false
        removeCallbacks(frame)
        super.onDetachedFromWindow()
    }
}
