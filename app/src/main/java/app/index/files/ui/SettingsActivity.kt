package app.index.files.ui

import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.Toolbar
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import app.index.files.R

/**
 * Configurações de um app do Index aberto em janela própria (Index Music, Cinema, Photo,
 * Documents e os editores): as opções dele e "Outros apps". Fica na tarefa do app que abriu.
 */
class SettingsActivity : AppCompatActivity(), SettingsHost {

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(Themes.current(this).style)
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val mp = ViewGroup.LayoutParams.MATCH_PARENT
        val toolbar = Toolbar(this)
        val content = FrameLayout(this).apply {
            id = R.id.settings_host
            setBackgroundColor(ModuleSettings.attr(this@SettingsActivity, android.R.attr.colorBackground, 0xFFFFFFFF.toInt()))
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(ModuleSettings.attr(this@SettingsActivity, R.attr.idxToolbar, 0xFF202020.toInt()))
            addView(toolbar, LinearLayout.LayoutParams(mp, actionBarSize()))
            addView(content, LinearLayout.LayoutParams(mp, 0, 1f))
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, wi ->
            val b = wi.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(b.left, b.top, b.right, 0)
            content.setPadding(0, 0, 0, b.bottom)
            content.clipToPadding = false
            wi
        }
        setContentView(root)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        toolbar.setNavigationOnClickListener { onBackPressedDispatcher.onBackPressed() }
        supportFragmentManager.addOnBackStackChangedListener {
            if (supportFragmentManager.findFragmentById(R.id.settings_host) == null) finish()
        }
        if (savedInstanceState == null) {
            val id = intent.getStringExtra(EXTRA_MODULE) ?: run { finish(); return }
            supportFragmentManager.beginTransaction().replace(R.id.settings_host, ModuleSettings.fragmentFor(id)).commit()
        }
    }

    private fun actionBarSize(): Int {
        val tv = android.util.TypedValue()
        return if (theme.resolveAttribute(androidx.appcompat.R.attr.actionBarSize, tv, true)) {
            android.util.TypedValue.complexToDimensionPixelSize(tv.data, resources.displayMetrics)
        } else {
            (56 * resources.displayMetrics.density).toInt()
        }
    }

    override fun push(f: Fragment) {
        if (supportFragmentManager.isStateSaved) return
        supportFragmentManager.beginTransaction().replace(R.id.settings_host, f).addToBackStack(null).commit()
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
        const val EXTRA_MODULE = "module"
    }
}
