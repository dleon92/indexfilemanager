package app.index.files.ui

import android.content.Context
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.os.bundleOf
import androidx.fragment.app.Fragment
import app.index.files.R

/** Tela que empilha páginas de configuração (o Index e a [SettingsActivity] dos outros apps). */
interface SettingsHost {
    fun push(f: Fragment)
}

/**
 * Configurações de cada app do Index: cada um mostra só as opções dele e "Outros apps" (os demais,
 * com abrir, atalho na tela inicial, ícone na gaveta e as configurações deles).
 */
object ModuleSettings {

    const val FILES = "files"

    /** Categorias ([SettingsCategory]) de cada app; vazio = só "Outros apps". */
    fun categories(id: String): List<String> = when (id) {
        FILES -> listOf("appearance", "files", "thumbs", "drive", "downloads", SettingsCategory.WEB, "security", "data")
        "music" -> listOf("music")
        "cinema" -> listOf("video")
        "photo" -> listOf("photos")
        "docs" -> listOf("docs")
        else -> emptyList()
    }

    fun hasOwn(id: String) = categories(id).isNotEmpty()

    /** A página de configurações do app [id] (o gerenciador de arquivos só abre no próprio Index). */
    fun fragmentFor(id: String): Fragment {
        val cats = categories(id)
        return when {
            id == FILES -> SettingsHomeFragment()
            cats.size == 1 -> SettingsFragment.newInstance(cats[0], id)
            else -> OtherAppsFragment.newInstance(id)
        }
    }

    /** Configurações do app [id] a partir de uma janela dele (Index Music, Cinema, editores…). */
    fun open(ctx: Context, id: String) {
        if (id == FILES) {
            openFilesSettings(ctx)
            return
        }
        ctx.startActivity(Intent(ctx, SettingsActivity::class.java).putExtra(SettingsActivity.EXTRA_MODULE, id))
    }

    /** As configurações do gerenciador de arquivos ficam no Index (tarefa principal). */
    fun openFilesSettings(ctx: Context) {
        ctx.startActivity(
            Intent(ctx, MainActivity::class.java).setAction(MainActivity.ACTION_SETTINGS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
        )
    }

    /** Abre o app na tarefa dele (o gerenciador volta para a janela aberta, sem outra cópia). */
    fun launch(ctx: Context, m: IndexModules.Module) {
        val i = m.intent(ctx).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (m.id == FILES) {
            i.addCategory(Intent.CATEGORY_LAUNCHER).addFlags(Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        }
        runCatching { ctx.startActivity(i) }.onFailure {
            Toast.makeText(ctx, R.string.other_apps_open_failed, Toast.LENGTH_SHORT).show()
        }
    }

    /** O app de cada página inicial ([HomeKind]). */
    fun idOf(kind: HomeKind) = when (kind) {
        HomeKind.CINEMA -> "cinema"
        HomeKind.PHOTO_EDIT -> "photoedit"
        HomeKind.VIDEO_EDIT -> "videoedit"
        HomeKind.PHOTO -> "photo"
        HomeKind.DOCS -> "docs"
        HomeKind.AUDIO_EDIT -> "audioedit"
    }

    /** Botão pequeno arredondado (contorno; preenchido quando [selected]). */
    fun chip(ctx: Context, text: String, enabled: Boolean = true, selected: Boolean = false, click: () -> Unit): TextView {
        val d = ctx.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val accent = attr(ctx, R.attr.idxAccent, 0xFFFFC107.toInt())
        return TextView(ctx).apply {
            this.text = text
            textSize = 13f
            gravity = Gravity.CENTER
            maxLines = 1
            setPadding(dp(12), dp(7), dp(12), dp(7))
            isEnabled = enabled
            alpha = if (enabled) 1f else 0.45f
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setStroke(dp(1), accent)
                setColor(if (selected) accent else 0)
            }
            setTextColor(if (selected) attr(ctx, R.attr.idxOnAccent, 0xFF1B1830.toInt()) else accent)
            if (enabled) setOnClickListener { click() }
        }
    }

    fun attr(ctx: Context, id: Int, fallback: Int): Int {
        val tv = TypedValue()
        return if (ctx.theme.resolveAttribute(id, tv, true)) tv.data else fallback
    }

    /** Linha "Outros apps" no fim de uma página de configurações. */
    fun otherAppsRow(inflater: LayoutInflater, parent: ViewGroup, current: String, host: () -> SettingsHost?): View {
        val row = inflater.inflate(R.layout.row_setting, parent, false)
        row.findViewById<TextView>(R.id.title).setText(R.string.other_apps)
        row.findViewById<TextView>(R.id.summary).setText(R.string.other_apps_sum)
        row.setOnClickListener { host()?.push(OtherAppsFragment.newInstance(current)) }
        return row
    }
}

/**
 * "Outros apps": os demais apps do Index, cada um com o que faz, "Abrir", "Atalho na tela inicial",
 * o ícone na gaveta de apps (liga/desliga) e "Configurações" (as dele, quando tem).
 */
class OtherAppsFragment : Fragment() {

    private val current get() = requireArguments().getString(ARG_CURRENT) ?: ModuleSettings.FILES
    private lateinit var list: LinearLayout

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        list = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.VERTICAL
            val p = (8 * resources.displayMetrics.density).toInt()
            setPadding(0, p, 0, p * 2)
        }
        render()
        return ScrollView(requireContext()).apply { addView(list) }
    }

    override fun onResume() {
        super.onResume()
        requireActivity().setTitle(R.string.other_apps)
        // Voltou do Android (atalho confirmado, ícone mudado em outro lugar).
        render()
    }

    private fun render() {
        val ctx = requireContext()
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        list.removeAllViews()
        val canPin = IndexModules.canPin(ctx)
        for (m in IndexModules.ALL) {
            if (m.id == current) continue
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(dp(14), dp(14), dp(10), dp(14))
                background = GradientDrawable().apply {
                    cornerRadius = dp(14).toFloat()
                    setColor(ModuleSettings.attr(ctx, R.attr.idxSurface, 0xFFFFFFFF.toInt()))
                }
            }
            list.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                setMargins(dp(12), dp(5), dp(12), dp(5))
            })
            row.addView(ImageView(ctx).apply { setImageResource(m.icon) }, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginEnd = dp(12) })
            val text = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            text.addView(TextView(ctx).apply {
                setText(m.label)
                textSize = 16f
                paint.isFakeBoldText = true
            })
            text.addView(TextView(ctx).apply {
                setText(m.desc)
                textSize = 13f
                setPadding(0, dp(2), 0, dp(8))
                setTextAppearance(R.style.TextAppearance_Index_Secondary)
            })
            val btns = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            fun add(v: View) = btns.addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(8) })
            add(ModuleSettings.chip(ctx, getString(R.string.other_apps_open)) { ModuleSettings.launch(ctx, m) })
            add(ModuleSettings.chip(ctx, getString(R.string.intro_home_screen), canPin) {
                if (!IndexModules.pin(ctx, m)) Toast.makeText(ctx, R.string.intro_pin_unsupported, Toast.LENGTH_LONG).show()
            })
            val inDrawer = IndexModules.inDrawer(ctx, m)
            val drawerText = when {
                m.alias == null -> getString(R.string.intro_drawer_always)
                inDrawer -> getString(R.string.intro_drawer_on)
                else -> getString(R.string.intro_drawer_add)
            }
            add(ModuleSettings.chip(ctx, drawerText, m.alias != null, selected = inDrawer) {
                IndexModules.setDrawer(ctx, m, !IndexModules.inDrawer(ctx, m))
                Toast.makeText(
                    ctx,
                    if (IndexModules.inDrawer(ctx, m)) R.string.intro_drawer_added else R.string.intro_drawer_removed,
                    Toast.LENGTH_SHORT,
                ).show()
                render()
            })
            if (ModuleSettings.hasOwn(m.id)) add(ModuleSettings.chip(ctx, getString(R.string.other_apps_settings)) { openSettings(m.id) })
            text.addView(HorizontalScrollView(ctx).apply {
                isHorizontalScrollBarEnabled = false
                addView(btns)
            })
            row.addView(text, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        // Créditos também aqui: é a página de configurações dos editores (sem configurações próprias).
        list.addView(AboutCredits.section(ctx))
    }

    private fun openSettings(id: String) {
        val act = activity ?: return
        if (id == ModuleSettings.FILES && act !is MainActivity) {
            ModuleSettings.openFilesSettings(act)
            return
        }
        (act as? SettingsHost)?.push(ModuleSettings.fragmentFor(id))
    }

    companion object {
        private const val ARG_CURRENT = "current"

        fun newInstance(current: String) = OtherAppsFragment().apply { arguments = bundleOf(ARG_CURRENT to current) }
    }
}
