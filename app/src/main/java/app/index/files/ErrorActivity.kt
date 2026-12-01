package app.index.files

import android.app.Activity
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import app.index.files.ui.MainActivity

/**
 * Tela de erro: uma tela do Index não conseguiu abrir. Explica, mostra os detalhes técnicos
 * (para copiar) e reabre o app. Feita só com views simples, para não falhar também.
 */
class ErrorActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val text = intent.getStringExtra(EXTRA_TEXT) ?: getString(R.string.crash_unexpected)
        val details = intent.getStringExtra(EXTRA_DETAILS).orEmpty()
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(48), dp(24), dp(24))
            setBackgroundColor(0xFF121212.toInt())
        }
        col.addView(TextView(this).apply {
            setText(R.string.crash_screen_title)
            textSize = 22f
            setTextColor(0xFFFFFFFF.toInt())
            setTypeface(typeface, Typeface.BOLD)
        })
        col.addView(TextView(this).apply {
            setText(getString(R.string.crash_screen_message, text))
            textSize = 16f
            setTextColor(0xFFDDDDDD.toInt())
            setPadding(0, dp(12), 0, dp(16))
        })
        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        buttons.addView(Button(this).apply {
            setText(R.string.crash_copy)
            setOnClickListener { CrashGuard.copy(this@ErrorActivity, details) }
        })
        buttons.addView(Button(this).apply {
            setText(R.string.crash_reopen)
            setOnClickListener {
                startActivity(Intent(this@ErrorActivity, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
                finish()
            }
        })
        col.addView(buttons)
        col.addView(TextView(this).apply {
            setText(details)
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTextColor(0xFF9A9A9A.toInt())
            setPadding(0, dp(16), 0, 0)
            setTextIsSelectable(true)
        })
        setContentView(ScrollView(this).apply {
            setBackgroundColor(0xFF121212.toInt())
            addView(col, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        })
    }

    companion object {
        const val EXTRA_TEXT = "text"
        const val EXTRA_DETAILS = "details"
    }
}
