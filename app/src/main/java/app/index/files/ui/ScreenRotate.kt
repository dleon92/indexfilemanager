package app.index.files.ui

import android.app.Activity
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Point
import android.view.Surface
import android.view.View
import android.widget.ImageButton
import app.index.files.R

/**
 * Botão "girar a tela" do player de vídeo e do visualizador de fotos. É uma chave: na
 * horizontal trava na vertical, na vertical trava na horizontal, seja qual for a posição do
 * aparelho. Só vale enquanto a reprodução estiver aberta: ao sair, o app volta à orientação de
 * antes (o resto do app segue na vertical como sempre).
 *
 * O botão fica sempre no mesmo ponto físico da tela: a posição é calculada no sistema de
 * coordenadas "natural" do aparelho e convertida para a rotação atual, então depois de girar
 * ele continua debaixo do dedo.
 */
object ScreenRotate {
    private var owner: Any? = null
    private var saved = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED

    /** Troca vertical ⇄ horizontal (travada). */
    fun toggle(act: Activity, who: Any) {
        if (owner == null) {
            saved = act.requestedOrientation
            owner = who
        }
        val landscapeNow = act.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        act.requestedOrientation =
            if (landscapeNow) ActivityInfo.SCREEN_ORIENTATION_PORTRAIT else ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
    }

    /** Ao fechar a reprodução: só quem travou a tela a devolve. */
    fun restore(act: Activity?, who: Any) {
        if (owner !== who) return
        owner = null
        act?.requestedOrientation = saved
    }

    /**
     * Liga o botão: toque troca a orientação; a posição acompanha cada layout (giro incluído).
     * O botão deve estar num FrameLayout que ocupa a tela, com gravity top|start.
     */
    fun bind(btn: ImageButton, who: Any, act: () -> Activity?, onTap: () -> Unit = {}) {
        describe(btn)
        btn.setOnClickListener {
            act()?.let { toggle(it, who) }
            onTap()
        }
        val parent = btn.parent as View
        parent.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> btn.post { place(btn); describe(btn) } }
        btn.post { place(btn) }
    }

    private fun describe(btn: ImageButton) {
        val land = btn.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        btn.contentDescription = btn.context.getString(if (land) R.string.rotate_portrait else R.string.rotate_landscape)
    }

    /** Ponto fixo no aparelho: perto da borda direita natural, na altura do meio. */
    private fun place(btn: View) {
        val display = btn.display ?: return
        val parent = btn.parent as? View ?: return
        val d = btn.resources.displayMetrics.density
        val real = Point()
        @Suppress("DEPRECATION")
        display.getRealSize(real)
        val rot = display.rotation
        val sideways = rot == Surface.ROTATION_90 || rot == Surface.ROTATION_270
        val w0 = if (sideways) real.y else real.x
        val h0 = if (sideways) real.x else real.y
        val px = w0 - 96 * d
        val py = h0 / 2f
        val (x, y) = when (rot) {
            Surface.ROTATION_90 -> py to (w0 - px)
            Surface.ROTATION_180 -> (w0 - px) to (h0 - py)
            Surface.ROTATION_270 -> (h0 - py) to px
            else -> px to py
        }
        val loc = IntArray(2)
        parent.getLocationOnScreen(loc)
        val size = (if (btn.width > 0) btn.width else (48 * d).toInt()) / 2f
        val sizeY = (if (btn.height > 0) btn.height else (48 * d).toInt()) / 2f
        val tx = x - loc[0] - size
        val ty = y - loc[1] - sizeY
        if (btn.translationX != tx || btn.translationY != ty) {
            btn.translationX = tx
            btn.translationY = ty
        }
    }
}
