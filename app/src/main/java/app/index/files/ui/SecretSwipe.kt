package app.index.files.ui

import android.content.Context
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs

/**
 * Gesto secreto das pastas bloqueadas: 3 arrastos para cima seguidos. Quem usa passa os toques em
 * [feed] (sem consumir) e recebe [onTriggered] uma vez por gesto completo.
 *
 * Conta pela distância percorrida, não pela velocidade na hora de soltar: um arrasto que desacelera
 * no fim, ou que a lista interrompe (CANCEL), também vale. Cada arrasto precisa subir pelo menos
 * [MIN_DP], ser mais vertical que horizontal e durar até [MAX_MS]; entre um e outro, até [GAP_MS].
 */
class SecretSwipe(ctx: Context, private val onTriggered: () -> Unit) {
    private val minDist = MIN_DP * ctx.resources.displayMetrics.density
    private var swipes = 0
    private var lastAt = 0L
    private var downX = 0f
    private var downY = 0f
    private var downAt = 0L
    private var lastX = 0f
    private var lastY = 0f
    private var tracking = false

    fun feed(e: MotionEvent) {
        // Coordenadas da tela: a lista rolando não muda a conta.
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                tracking = true
                downX = e.rawX
                downY = e.rawY
                lastX = downX
                lastY = downY
                downAt = e.eventTime
            }
            MotionEvent.ACTION_POINTER_DOWN -> tracking = false // dois dedos: pinça, não é o gesto
            MotionEvent.ACTION_MOVE -> {
                lastX = e.rawX
                lastY = e.rawY
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!tracking) return
                tracking = false
                if (e.actionMasked == MotionEvent.ACTION_UP) {
                    lastX = e.rawX
                    lastY = e.rawY
                }
                val dy = downY - lastY
                val dx = abs(lastX - downX)
                if (dy < minDist || dy < dx * 1.5f || e.eventTime - downAt > MAX_MS) return
                val now = SystemClock.uptimeMillis()
                if (now - lastAt > GAP_MS) swipes = 0
                lastAt = now
                if (++swipes >= 3) {
                    swipes = 0
                    lastAt = 0
                    onTriggered()
                }
            }
        }
    }

    companion object {
        private const val MIN_DP = 48f
        private const val MAX_MS = 1200L
        private const val GAP_MS = 1500L

        /** Liga o gesto aos toques de [v] (sem atrapalhar a rolagem nem os cliques). */
        @android.annotation.SuppressLint("ClickableViewAccessibility")
        fun attach(v: View, onTriggered: () -> Unit) {
            val s = SecretSwipe(v.context) {
                v.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                onTriggered()
            }
            v.setOnTouchListener { _, e -> s.feed(e); false }
        }
    }
}
