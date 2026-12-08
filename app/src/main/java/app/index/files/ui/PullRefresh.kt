package app.index.files.ui

import android.content.res.ColorStateList
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import app.index.files.R
import kotlin.math.min

/**
 * "Puxar para atualizar" sem biblioteca: com a lista no topo, arrastar para baixo puxa um painel
 * retangular do alto (a lista desce junto), com o estado escrito ("Puxe…", "Solte…"). Soltando
 * além do limite chama [onRefresh]; o painel fica com "Atualizando…" até [finish], mostra o
 * resultado ("Pasta atualizada", "Sem internet"…) e sobe. O mesmo painel avisa "Atualizando…"
 * quando a consulta da pasta demora ([setRefreshing]). Ignora pinça (dois dedos) e o arraste de
 * seleção ([enabled] = false).
 */
class PullRefresh(
    private val rv: RecyclerView,
    private val panel: View,
    private val icon: ImageView,
    private val spinner: View,
    private val label: TextView,
    private val enabled: () -> Boolean,
    private val onRefresh: () -> Unit,
) : RecyclerView.OnItemTouchListener {

    private val density = rv.resources.displayMetrics.density
    private val slop = ViewConfiguration.get(rv.context).scaledTouchSlop
    private val rest = 8 * density            // posição do painel enquanto atualiza
    private val trigger = 80 * density        // puxada (já amortecida) que dispara
    private val maxPull = 130 * density
    private val panelH get() = (panel.height.takeIf { it > 0 } ?: (52 * density).toInt()).toFloat()
    private val hidden get() = -panelH - 4 * density
    /** Quanto a lista fica abaixada enquanto atualiza (o painel "empurra" o conteúdo). */
    private val listRest get() = panelH + rest * 2

    private val accent: Int = run {
        val tv = android.util.TypedValue()
        if (rv.context.theme.resolveAttribute(R.attr.idxAccent, tv, true)) tv.data else 0xFFFFC107.toInt()
    }

    private var startY = 0f
    private var armed = false
    private var pulling = false
    private var refreshing = false
    /** Atualização pedida pelo usuário (puxada ou F5): mostra o resultado antes de subir. */
    private var userAsked = false
    private var overTrigger = false
    private val hideLater = Runnable { hide() }

    init {
        rv.addOnItemTouchListener(this)
    }

    override fun onInterceptTouchEvent(rv: RecyclerView, e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                startY = e.y
                pulling = false
                armed = !refreshing && enabled() && !rv.canScrollVertically(-1)
            }
            MotionEvent.ACTION_POINTER_DOWN -> armed = false // pinça
            MotionEvent.ACTION_MOVE -> if (armed && !pulling) {
                val dy = e.y - startY
                if (dy < -slop || !enabled()) armed = false
                else if (dy > slop && !rv.canScrollVertically(-1)) {
                    pulling = true
                    startY = e.y
                    rv.parent?.requestDisallowInterceptTouchEvent(true)
                    show()
                    return true
                }
            }
        }
        return pulling
    }

    override fun onTouchEvent(rv: RecyclerView, e: MotionEvent) {
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> drag(e.y - startY)
            MotionEvent.ACTION_POINTER_DOWN -> release(false)
            MotionEvent.ACTION_UP -> release(pullOf(e.y - startY) >= trigger)
            MotionEvent.ACTION_CANCEL -> release(false)
        }
    }

    override fun onRequestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {}

    /** Resistência: o painel anda metade do dedo, até [maxPull]. */
    private fun pullOf(dy: Float) = min(maxOf(dy, 0f) * 0.5f, maxPull)

    private fun drag(dy: Float) {
        val p = pullOf(dy)
        // O painel desce preso ao topo da lista, que vem junto.
        panel.translationY = hidden + p
        rv.translationY = p
        val f = min(p / trigger, 1f)
        panel.alpha = 0.4f + 0.6f * f
        icon.rotation = 270f * f
        val over = f >= 1f
        if (over != overTrigger) {
            overTrigger = over
            label.setText(if (over) R.string.pull_release else R.string.pull_hint)
            icon.alpha = if (over) 1f else 0.6f
            if (over) panel.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
        }
    }

    private fun release(fire: Boolean) {
        if (!pulling) return
        pulling = false
        armed = false
        if (fire) {
            userAsked = true
            setRefreshing(true)
            onRefresh()
        } else if (!refreshing) {
            hide()
        }
    }

    private fun show() {
        panel.removeCallbacks(hideLater)
        panel.animate().cancel()
        rv.animate().cancel()
        panel.visibility = View.VISIBLE
        panel.translationY = hidden
        overTrigger = false
        icon.setImageResource(R.drawable.ic_refresh)
        icon.imageTintList = ColorStateList.valueOf(accent)
        icon.visibility = View.VISIBLE
        icon.alpha = 0.6f
        spinner.visibility = View.GONE
        label.setText(R.string.pull_hint)
    }

    private fun hide() {
        panel.removeCallbacks(hideLater)
        panel.animate().cancel()
        panel.animate().translationY(hidden).alpha(0f).setDuration(260).setInterpolator(DecelerateInterpolator())
            .withEndAction { if (!refreshing && !pulling) panel.visibility = View.GONE }
            .start()
        rv.animate().cancel()
        rv.animate().translationY(0f).setDuration(260).setInterpolator(DecelerateInterpolator()).start()
        userAsked = false
    }

    /** Atualização pedida pelo teclado (F5): o painel desce sozinho e mostra o resultado no fim. */
    fun startManual() {
        userAsked = true
        setRefreshing(true)
    }

    /** Painel com "Atualizando…" parado no topo (puxada, F5 ou consulta lenta) ou recolhido sem aviso. */
    fun setRefreshing(on: Boolean) {
        if (on == refreshing && !pulling) {
            if (!on) return
            if (userAsked) dropList()
            return
        }
        refreshing = on
        if (on) {
            panel.removeCallbacks(hideLater)
            panel.animate().cancel()
            if (panel.visibility != View.VISIBLE) {
                panel.visibility = View.VISIBLE
                panel.translationY = hidden
                panel.alpha = 0f
            }
            icon.visibility = View.GONE
            spinner.visibility = View.VISIBLE
            label.setText(R.string.pull_refreshing)
            panel.animate().translationY(rest).alpha(1f).setDuration(220).setInterpolator(OvershootInterpolator(1.2f)).start()
            if (userAsked) dropList() else if (rv.translationY != 0f) rv.animate().translationY(0f).setDuration(220).start()
        } else if (!pulling) {
            hide()
        }
    }

    private fun dropList() {
        rv.animate().cancel()
        rv.animate().translationY(listRest).setDuration(220).setInterpolator(DecelerateInterpolator()).start()
    }

    /**
     * Fim da atualização. Pedida pelo usuário: mostra o resultado no painel por um instante e sobe;
     * aviso automático (consulta lenta): só sobe. true = o resultado apareceu no painel.
     */
    fun finish(result: Int): Boolean {
        if (!refreshing) return false
        refreshing = false
        if (pulling) return false
        if (!userAsked) {
            hide()
            return false
        }
        val (text, ic, tint, ms) = when (result) {
            UPDATED -> Quad(R.string.pull_updated, R.drawable.ic_check, accent, 1100L)
            UNCHANGED -> Quad(R.string.pull_unchanged, R.drawable.ic_check, accent, 1100L)
            SYNCING -> Quad(R.string.pull_syncing, R.drawable.ic_refresh, accent, 1800L)
            OFFLINE -> Quad(R.string.pull_offline, R.drawable.ic_cloud_off, ERROR, 2200L)
            else -> Quad(R.string.pull_failed, R.drawable.ic_error_outline, ERROR, 2200L)
        }
        spinner.visibility = View.GONE
        icon.visibility = View.VISIBLE
        icon.alpha = 1f
        icon.rotation = 0f
        icon.setImageResource(ic)
        icon.imageTintList = ColorStateList.valueOf(tint)
        label.setText(text)
        // Um "pulinho" do ícone ao trocar para o resultado.
        icon.scaleX = 0.4f
        icon.scaleY = 0.4f
        icon.animate().scaleX(1f).scaleY(1f).setDuration(260).setInterpolator(OvershootInterpolator(2.5f)).start()
        panel.removeCallbacks(hideLater)
        panel.postDelayed(hideLater, ms)
        return true
    }

    val isRefreshing get() = refreshing

    private data class Quad(val text: Int, val icon: Int, val tint: Int, val ms: Long)

    companion object {
        const val UPDATED = 1
        const val UNCHANGED = 2
        const val OFFLINE = 3
        const val FAILED = 4
        /** Pasta offline: a lista está em dia e a sincronização (envio e download) seguiu em segundo plano. */
        const val SYNCING = 5
        private const val ERROR = 0xFFE57373.toInt()

        /** Sem internet agora (ou a falha foi de rede). */
        fun isOffline(rv: View, e: Throwable?): Boolean {
            var c: Throwable? = e
            var guard = 0
            while (c != null && guard++ < 8) {
                if (c is java.net.UnknownHostException || c is java.net.ConnectException || c is java.net.SocketTimeoutException ||
                    c is java.net.NoRouteToHostException
                ) return true
                c = c.cause
            }
            val cm = rv.context.getSystemService(ConnectivityManager::class.java) ?: return false
            val caps = cm.getNetworkCapabilities(cm.activeNetwork)
            return caps == null || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }
    }
}
