package app.index.files.ui

import android.os.Bundle
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.Toolbar
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import app.index.files.R
import app.index.files.security.AppLock

/**
 * Seletor de pastas do Index numa tela própria (aparelhos sem o seletor do sistema): escolhe uma
 * pasta do armazenamento interno, com "Nova pasta", e devolve o caminho em [EXTRA_PATH].
 * Usado pela pasta pública do offline do Drive.
 */
class FolderPickActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(Themes.current(this).style)
        super.onCreate(savedInstanceState)
        if (AppLock.secureScreen(this)) window.setFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE, android.view.WindowManager.LayoutParams.FLAG_SECURE)
        val toolbar = Toolbar(this)
        val host = FrameLayout(this).apply { id = R.id.folder_pick_host }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(toolbar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            addView(host, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, wi ->
            val b = wi.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(b.left, b.top, b.right, b.bottom)
            WindowInsetsCompat.CONSUMED
        }
        setContentView(root)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        toolbar.setNavigationOnClickListener { finish() }
        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction().replace(R.id.folder_pick_host, LocalPickerFragment.forPick()).commit()
        }
    }

    override fun onStart() {
        super.onStart()
        ModuleWindow.shown(this)
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) ModuleWindow.hidden()
    }

    companion object {
        const val EXTRA_PATH = "path"
    }
}
