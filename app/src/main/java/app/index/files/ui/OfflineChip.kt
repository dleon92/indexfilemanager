package app.index.files.ui

import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.format.Formatter
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import app.index.files.R
import app.index.files.data.drive.DriveOffline

/**
 * Selo flutuante no canto do app enquanto os arquivos "offline" do Drive baixam: contagem,
 * porcentagem e barra. Toque abre o gerenciador de downloads; tocar e segurar, os detalhes (ocultar,
 * cancelar). Só números, nunca nomes.
 */
class OfflineChip(private val act: AppCompatActivity) {
    private val d = act.resources.displayMetrics.density
    private fun dp(v: Int) = (v * d).toInt()
    private val main = Handler(Looper.getMainLooper())
    private var hidden = false
    private var wasRunning = false
    private var bottomInset = 0

    private val title = TextView(act).apply {
        setTextColor(0xFFFFFFFF.toInt())
        textSize = 13f
        paint.isFakeBoldText = true
        text = act.getString(R.string.offline_chip_title)
    }
    private val line = TextView(act).apply {
        setTextColor(0xFFB3B3B3.toInt())
        textSize = 12f
    }
    private val bar = ProgressBar(act, null, android.R.attr.progressBarStyleHorizontal).apply {
        max = 1000
        progressTintList = android.content.res.ColorStateList.valueOf(0xFFFFC107.toInt())
        progressBackgroundTintList = android.content.res.ColorStateList.valueOf(0x33FFFFFF)
    }
    private val chip = LinearLayout(act).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(12), dp(8), dp(14), dp(8))
        background = GradientDrawable().apply {
            setColor(0xF0202020.toInt())
            cornerRadius = dp(16).toFloat()
            setStroke(dp(1), 0x66FFC107)
        }
        elevation = dp(8).toFloat()
        visibility = View.GONE
        contentDescription = act.getString(R.string.offline_chip_title)
        addView(ImageView(act).apply {
            setImageResource(R.drawable.ic_offline_badge)
            setColorFilter(0xFFFFC107.toInt())
        }, LinearLayout.LayoutParams(dp(20), dp(20)))
        val texts = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), 0, 0, 0)
            addView(title)
            addView(line)
            addView(bar, LinearLayout.LayoutParams(dp(150), dp(4)).apply { topMargin = dp(4) })
        }
        addView(texts)
        setOnClickListener { openManager() }
        setOnLongClickListener {
            details()
            true
        }
    }

    private val listener: () -> Unit = { update() }
    private val tick = object : Runnable {
        override fun run() {
            update()
            if (DriveOffline.status.running) main.postDelayed(this, 700)
        }
    }

    fun attach() {
        val root = act.findViewById<FrameLayout>(android.R.id.content)
        root.addView(chip, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START))
        ViewCompat.setOnApplyWindowInsetsListener(chip) { v, ins ->
            bottomInset = ins.getInsets(WindowInsetsCompat.Type.systemBars()).bottom
            place(v)
            ins
        }
        place(chip)
        DriveOffline.addListener(listener)
        update()
    }

    fun detach() {
        DriveOffline.removeListener(listener)
        main.removeCallbacks(tick)
    }

    /** Acima da barra do player (e da barra de navegação). */
    private fun place(v: View) {
        (v.layoutParams as? FrameLayout.LayoutParams)?.let {
            it.setMargins(dp(12), 0, dp(12), bottomInset + dp(76))
            v.layoutParams = it
        }
    }

    private fun update() {
        val s = DriveOffline.status
        if (s.running && !wasRunning) hidden = false
        wasRunning = s.running
        val show = s.running && !hidden
        chip.visibility = if (show) View.VISIBLE else View.GONE
        if (!show) return
        chip.bringToFront()
        line.text = text(s)
        val now = DriveOffline.bytesNow()
        bar.isIndeterminate = s.total == 0
        if (s.total > 0) {
            bar.progress = if (s.bytesTotal > 0) (now * 1000 / s.bytesTotal).toInt().coerceIn(0, 1000) else s.done * 1000 / s.total
        }
        main.removeCallbacks(tick)
        main.postDelayed(tick, 700)
    }

    private fun text(s: DriveOffline.Status): String {
        if (s.total == 0) return act.getString(R.string.offline_notif_checking)
        val now = DriveOffline.bytesNow()
        val pct = if (s.bytesTotal > 0) (now * 100 / s.bytesTotal).toInt().coerceIn(0, 100) else s.done * 100 / s.total
        return act.getString(
            R.string.offline_chip_line, s.done, s.total, pct,
            Formatter.formatShortFileSize(act, now), Formatter.formatShortFileSize(act, s.bytesTotal),
        )
    }

    /** O gerenciador de downloads (se já não estiver na tela). */
    private fun openManager() {
        val main = act as? MainActivity ?: return details()
        if (act.supportFragmentManager.fragments.any { it is DownloadsFragment && it.isVisible }) return
        main.openDownloadManager()
    }

    private fun details() {
        val s = DriveOffline.status
        AlertDialog.Builder(act)
            .setTitle(R.string.offline_notif_title)
            .setMessage(act.getString(R.string.offline_chip_detail, text(s)))
            .setPositiveButton(R.string.offline_chip_hide) { _, _ ->
                hidden = true
                update()
            }
            .setNegativeButton(R.string.offline_chip_cancel) { _, _ -> DriveOffline.cancel() }
            .show()
    }
}
