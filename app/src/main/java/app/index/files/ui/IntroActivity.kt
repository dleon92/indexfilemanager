package app.index.files.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import app.index.files.R
import app.index.files.data.Prefs
import app.index.files.data.Roots
import app.index.files.security.AppLock

/**
 * Apresentação do Index, na primeira abertura depois de instalado (e pelas configurações):
 * 1. as permissões que ele usa, cada uma com o motivo e "Conceder";
 * 2. "O Index é mais que um gerenciador de arquivos": cada módulo com o que faz, "Tela inicial"
 *    (atalho fixado) e "Gaveta de apps" (ícone próprio, liga/desliga).
 */
class IntroActivity : AppCompatActivity() {

    private var page = 0
    private lateinit var host: FrameLayout
    private val d get() = resources.displayMetrics.density
    private fun dp(v: Int) = (v * d).toInt()

    private val storagePerm = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        Roots.refreshLegacyFiles(this)
        render()
    }
    private val notifPerm = registerForActivityResult(ActivityResultContracts.RequestPermission()) { render() }
    private val allFiles = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { render() }

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(Themes.current(this).style)
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        page = savedInstanceState?.getInt(S_PAGE) ?: intent.getIntExtra(EXTRA_PAGE, 0)
        host = FrameLayout(this)
        ViewCompat.setOnApplyWindowInsetsListener(host) { v, wi ->
            val b = wi.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(b.left, b.top, b.right, b.bottom)
            WindowInsetsCompat.CONSUMED
        }
        setContentView(host)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (page > 0) {
                    page = 0
                    render()
                } else {
                    finish()
                }
            }
        })
        Prefs.get(this).introDone = true
        render()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(S_PAGE, page)
    }

    override fun onResume() {
        super.onResume()
        // Voltou das configurações do Android (permissão concedida lá).
        render()
    }

    override fun onStart() {
        super.onStart()
        ModuleWindow.shown(this)
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) ModuleWindow.hidden()
    }

    private fun attr(id: Int, fallback: Int): Int {
        val tv = TypedValue()
        return if (theme.resolveAttribute(id, tv, true)) tv.data else fallback
    }

    private fun render() {
        host.removeAllViews()
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply { addView(col) }
        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(12))
        }
        val frame = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(bottom, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        host.addView(frame)
        // Bolinhas da página.
        val dots = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        for (i in 0..1) dots.addView(View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(if (i == page) attr(R.attr.idxAccent, 0xFFFFC107.toInt()) else 0x55888888)
            }
        }, LinearLayout.LayoutParams(dp(8), dp(8)).apply { marginEnd = dp(6) })
        bottom.addView(dots, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (page == 0) {
            permissionsPage(col)
            bottom.addView(primary(R.string.intro_next) {
                page = 1
                render()
            })
        } else {
            modulesPage(col)
            bottom.addView(Button(this, null, 0, androidx.appcompat.R.style.Widget_AppCompat_Button_Borderless_Colored).apply {
                setText(R.string.intro_back)
                setOnClickListener {
                    page = 0
                    render()
                }
            })
            bottom.addView(primary(R.string.intro_done) { finish() })
        }
    }

    private fun primary(text: Int, click: () -> Unit) = Button(this, null, 0, androidx.appcompat.R.style.Widget_AppCompat_Button_Colored).apply {
        setText(text)
        setOnClickListener { click() }
    }

    private fun header(col: LinearLayout, title: Int, sub: Int, icon: Int?) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(28), dp(24), dp(12))
        }
        if (icon != null) box.addView(ImageView(this).apply { setImageResource(icon) }, LinearLayout.LayoutParams(dp(88), dp(88)))
        box.addView(TextView(this).apply {
            setText(title)
            textSize = 24f
            paint.isFakeBoldText = true
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, dp(6))
        })
        box.addView(TextView(this).apply {
            setText(sub)
            textSize = 15f
            gravity = Gravity.CENTER
            setTextAppearance(R.style.TextAppearance_Index_Secondary)
        })
        col.addView(box)
    }

    // ---- 1. Permissões ----

    private fun permissionsPage(col: LinearLayout) {
        header(col, R.string.intro_welcome, R.string.intro_perms_sub, R.drawable.ic_launcher)
        val files = if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        permRow(col, R.string.intro_perm_files, R.string.intro_perm_files_desc, files) {
            if (Build.VERSION.SDK_INT >= 30) {
                AppLock.beginOwnFlow()
                runCatching { allFiles.launch(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName"))) }
                    .recoverCatching { allFiles.launch(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
            } else {
                storagePerm.launch(arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE))
            }
        }
        if (Build.VERSION.SDK_INT >= 33) {
            val notif = checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            permRow(col, R.string.intro_perm_notif, R.string.intro_perm_notif_desc, notif) {
                notifPerm.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        permRow(col, R.string.intro_perm_internet, R.string.intro_perm_internet_desc, true, null)
        col.addView(TextView(this).apply {
            setText(R.string.intro_perms_later)
            textSize = 13f
            setPadding(dp(24), dp(12), dp(24), dp(16))
            setTextAppearance(R.style.TextAppearance_Index_Secondary)
        })
    }

    private fun permRow(col: LinearLayout, title: Int, desc: Int, granted: Boolean, grant: (() -> Unit)?) {
        val row = card(col)
        val text = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        text.addView(TextView(this).apply {
            setText(title)
            textSize = 16f
            paint.isFakeBoldText = true
        })
        text.addView(TextView(this).apply {
            setText(desc)
            textSize = 14f
            setPadding(0, dp(2), 0, 0)
            setTextAppearance(R.style.TextAppearance_Index_Secondary)
        })
        row.addView(text, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (granted || grant == null) {
            row.addView(TextView(this).apply {
                setText(if (grant == null) R.string.intro_perm_auto else R.string.intro_perm_granted)
                textSize = 14f
                setTextColor(attr(R.attr.idxAccent, 0xFFFFC107.toInt()))
                setPadding(dp(12), 0, 0, 0)
            })
        } else {
            row.addView(Button(this, null, 0, androidx.appcompat.R.style.Widget_AppCompat_Button_Borderless_Colored).apply {
                setText(R.string.intro_perm_grant)
                setOnClickListener { grant() }
            })
        }
    }

    private fun card(col: LinearLayout): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(14), dp(12), dp(14))
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(attr(R.attr.idxSurface, 0xFFFFFFFF.toInt()))
            }
        }
        col.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            setMargins(dp(16), dp(6), dp(16), dp(6))
        })
        return row
    }

    // ---- 2. Módulos ----

    private fun modulesPage(col: LinearLayout) {
        header(col, R.string.intro_more_title, R.string.intro_more_sub, null)
        val canPin = IndexModules.canPin(this)
        for (m in IndexModules.ALL) {
            val row = card(col)
            row.addView(ImageView(this).apply { setImageResource(m.icon) }, LinearLayout.LayoutParams(dp(52), dp(52)).apply { marginEnd = dp(14) })
            val text = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            text.addView(TextView(this).apply {
                setText(m.label)
                textSize = 16f
                paint.isFakeBoldText = true
            })
            text.addView(TextView(this).apply {
                setText(m.desc)
                textSize = 14f
                setPadding(0, dp(2), 0, dp(6))
                setTextAppearance(R.style.TextAppearance_Index_Secondary)
            })
            val btns = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            btns.addView(chip(getString(R.string.intro_home_screen), canPin) {
                if (!IndexModules.pin(this, m)) Toast.makeText(this, R.string.intro_pin_unsupported, Toast.LENGTH_LONG).show()
            })
            val inDrawer = IndexModules.inDrawer(this, m)
            val drawerText = when {
                m.alias == null -> getString(R.string.intro_drawer_always)
                inDrawer -> getString(R.string.intro_drawer_on)
                else -> getString(R.string.intro_drawer_add)
            }
            btns.addView(chip(drawerText, m.alias != null, selected = inDrawer) {
                IndexModules.setDrawer(this, m, !IndexModules.inDrawer(this, m))
                Toast.makeText(
                    this,
                    if (IndexModules.inDrawer(this, m)) R.string.intro_drawer_added else R.string.intro_drawer_removed,
                    Toast.LENGTH_SHORT,
                ).show()
                render()
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(8) })
            text.addView(btns)
            row.addView(text, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        if (!canPin) col.addView(TextView(this).apply {
            setText(R.string.intro_pin_unsupported)
            textSize = 13f
            setPadding(dp(24), dp(8), dp(24), dp(16))
            setTextAppearance(R.style.TextAppearance_Index_Secondary)
        })
    }

    /** Botão pequeno arredondado (contorno; preenchido quando [selected]). */
    private fun chip(text: String, enabled: Boolean, selected: Boolean = false, click: () -> Unit): TextView {
        val accent = attr(R.attr.idxAccent, 0xFFFFC107.toInt())
        return TextView(this).apply {
            this.text = text
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(7), dp(12), dp(7))
            isEnabled = enabled
            alpha = if (enabled) 1f else 0.45f
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setStroke(dp(1), accent)
                setColor(if (selected) accent else 0)
            }
            if (selected) setTextColor(attr(R.attr.idxOnAccent, 0xFF1B1830.toInt())) else setTextColor(accent)
            if (enabled) setOnClickListener { click() }
        }
    }

    companion object {
        private const val S_PAGE = "page"
        const val EXTRA_PAGE = "page"

        /** Primeira abertura depois de instalado: mostra a apresentação (atualizações não). */
        fun maybeShow(act: AppCompatActivity) {
            val p = Prefs.get(act)
            if (p.introDone) return
            val fresh = runCatching {
                val info = act.packageManager.getPackageInfo(act.packageName, 0)
                info.firstInstallTime == info.lastUpdateTime
            }.getOrDefault(false)
            if (!fresh) {
                p.introDone = true
                return
            }
            act.startActivity(Intent(act, IntroActivity::class.java))
        }
    }
}
