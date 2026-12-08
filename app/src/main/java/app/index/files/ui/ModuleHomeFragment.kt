package app.index.files.ui

import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.os.bundleOf
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import app.index.files.R
import app.index.files.data.FileItem
import app.index.files.data.FileSource

/**
 * O que cada módulo com página inicial escolhe: nome, ícone, textos, tipo de arquivo (seletor do
 * Index e "Outros apps…") e quais arquivos o seletor do Index mostra.
 */
enum class HomeKind(
    val label: Int, val icon: Int, val hint: Int, val button: Int, val mime: String,
    /** Ação que o Index usa para reabrir a página depois de desbloquear. */
    val action: String,
    val accepts: (FileItem) -> Boolean,
    /** Mostra "Outros apps…" (seletor do Android): o módulo abre arquivos de fora do Index. */
    val external: Boolean = true,
) {
    CINEMA(
        R.string.win_cinema, R.drawable.ic_cinema_launcher, R.string.cinema_home_hint, R.string.cinema_pick, "video/*",
        MainActivity.ACTION_CINEMA, { it.inPlayer },
    ),
    PHOTO_EDIT(
        R.string.win_photo_editor, R.drawable.ic_photo_editor_launcher, R.string.photoedit_home_hint, R.string.photoedit_pick, "image/*",
        MainActivity.ACTION_PHOTO_EDIT, { it.kind == FileItem.KIND_IMAGE },
    ),
    VIDEO_EDIT(
        R.string.ve_title, R.drawable.ic_video_editor_launcher, R.string.videoedit_home_hint, R.string.videoedit_pick, "video/*",
        MainActivity.ACTION_VIDEO_EDIT, { it.kind == FileItem.KIND_VIDEO },
    ),
    PHOTO(
        R.string.win_photo, R.drawable.ic_photo_launcher, R.string.photo_home_hint, R.string.photo_pick, "image/*",
        MainActivity.ACTION_PHOTO, { it.kind == FileItem.KIND_IMAGE },
    ),
    DOCS(
        R.string.win_docs, R.drawable.ic_docs_launcher, R.string.docs_home_hint, R.string.docs_pick, "*/*",
        MainActivity.ACTION_DOCS, { app.index.files.ui.doc.DocViewerFragment.canOpen(it) },
    ),
    AUDIO_EDIT(
        R.string.win_audio_editor, R.drawable.ic_audio_editor_launcher, R.string.audioedit_home_hint, R.string.audioedit_pick, "audio/*",
        MainActivity.ACTION_AUDIO_EDIT, { it.kind == FileItem.KIND_AUDIO },
        // O editor salva na pasta do arquivo: só arquivos das pastas do Index.
        external = false,
    ),
}

/** Janela com página inicial: recebe o arquivo escolhido. */
interface HomeHost {
    /** Escolhido no seletor do Index ([all]: a pasta inteira, para legendas e nomes livres). */
    fun homePicked(item: FileItem, source: FileSource, all: List<FileItem>, parentId: String)

    /** O mesmo, com a pasta raiz do Index de onde veio (quem precisa dela sobrescreve). */
    fun homePicked(item: FileItem, source: FileSource, all: List<FileItem>, parentId: String, rootId: Long) =
        homePicked(item, source, all, parentId)

    /** Escolhido em "Outros apps…" (seletor do Android). */
    fun homePickedUri(uri: Uri, mime: String?)

    /** Voltar na página inicial: sai do módulo. */
    fun homeClosed()
}

/**
 * Página inicial simples de um módulo (Index Cinema, editor de fotos, editor de vídeo): um botão
 * para escolher o arquivo no seletor do Index e, embaixo, "Outros apps…" (seletor do Android).
 * Fica por baixo do conteúdo: fechar o conteúdo volta para cá.
 */
class ModuleHomeFragment : Fragment(), MainActivity.KeyTarget {

    val kind: HomeKind get() = HomeKind.valueOf(requireArguments().getString(ARG_KIND)!!)

    private val pick = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) (activity as? HomeHost)?.homePickedUri(uri, activity?.contentResolver?.getType(uri))
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val ctx = requireContext()
        val k = kind
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(32), dp(32), dp(32), dp(32))
        }
        col.addView(ImageView(ctx).apply {
            setImageResource(k.icon)
            clipToOutline = true
            background = GradientDrawable().apply { cornerRadius = dp(28).toFloat(); setColor(0xFF1B1830.toInt()) }
        }, LinearLayout.LayoutParams(dp(112), dp(112)))
        col.addView(TextView(ctx).apply {
            setText(k.label)
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 26f
            paint.isFakeBoldText = true
            gravity = Gravity.CENTER
            setPadding(0, dp(20), 0, dp(6))
        })
        col.addView(TextView(ctx).apply {
            setText(k.hint)
            setTextColor(0xFFB3B3B3.toInt())
            textSize = 15f
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(28))
        })
        col.addView(TextView(ctx).apply {
            setText(k.button)
            setTextColor(0xFF1B1830.toInt())
            textSize = 17f
            paint.isFakeBoldText = true
            gravity = Gravity.CENTER
            setPadding(dp(28), dp(14), dp(28), dp(14))
            background = GradientDrawable().apply { cornerRadius = dp(28).toFloat(); setColor(0xFFFFC107.toInt()) }
            isFocusable = true
            setOnClickListener { browse() }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        // Arquivo fora das pastas do Index: o seletor do Android (outros apps, Downloads…).
        if (k.external) col.addView(TextView(ctx).apply {
            setText(R.string.cinema_pick_other)
            setTextColor(0xFFFFC107.toInt())
            textSize = 15f
            gravity = Gravity.CENTER
            setPadding(dp(20), dp(18), dp(20), dp(12))
            isFocusable = true
            setOnClickListener { choose() }
        })
        return FrameLayout(ctx).apply {
            setBackgroundColor(0xFF101014.toInt())
            isClickable = true
            addView(col, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            // Configurações deste app (e "Outros apps").
            addView(android.widget.ImageButton(ctx).apply {
                setImageResource(R.drawable.ic_fab_settings)
                setColorFilter(0xFFFFFFFF.toInt())
                contentDescription = getString(R.string.settings)
                val tv = android.util.TypedValue()
                if (ctx.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tv, true)) setBackgroundResource(tv.resourceId)
                else background = null
                setPadding(dp(12), dp(12), dp(12), dp(12))
                setOnClickListener { ModuleSettings.open(ctx, ModuleSettings.idOf(kind)) }
            }, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.TOP or Gravity.END).apply { setMargins(0, dp(4), dp(4), 0) })
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        ViewCompat.setOnApplyWindowInsetsListener(view) { v, wi ->
            val b = wi.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(b.left, b.top, b.right, b.bottom)
            wi
        }
        bars()
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = close()
        })
    }

    /** Barras do sistema claras sobre o fundo escuro (o conteúdo as troca; ao voltar, refaz). */
    fun bars() {
        val win = activity?.window ?: return
        WindowCompat.getInsetsController(win, win.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
    }

    /** As pastas do Index, com a cara do gerenciador. */
    private fun browse() {
        val act = activity ?: return
        IndexPickerFragment.open(act, kind)
    }

    private fun choose() {
        runCatching { pick.launch(arrayOf(kind.mime)) }.onFailure {
            Toast.makeText(requireContext(), R.string.cinema_no_picker, Toast.LENGTH_LONG).show()
        }
    }

    /** Sai do módulo (a janela fecha). */
    private fun close() {
        val act = activity ?: return
        val fm = parentFragmentManager
        if (!fm.isStateSaved) fm.beginTransaction().remove(this).commitNow()
        (act as? HomeHost)?.homeClosed()
    }

    override fun onKey(e: KeyEvent): Boolean {
        when (e.keyCode) {
            KeyEvent.KEYCODE_ESCAPE -> close()
            KeyEvent.KEYCODE_O -> if (e.isCtrlPressed) browse() else return false
            else -> return false
        }
        return true
    }

    companion object {
        private const val TAG = "module_home"
        private const val ARG_KIND = "kind"

        fun open(act: FragmentActivity, kind: HomeKind) {
            val fm = act.supportFragmentManager
            if (fm.isStateSaved || fm.findFragmentByTag(TAG) != null) return
            val f = ModuleHomeFragment().apply { arguments = bundleOf(ARG_KIND to kind.name) }
            fm.beginTransaction().replace(R.id.window_home_host, f, TAG).commitNow()
        }

        fun find(act: FragmentActivity): ModuleHomeFragment? = act.supportFragmentManager.findFragmentByTag(TAG) as? ModuleHomeFragment

        /** O conteúdo fechou por cima da página: barras do sistema de volta ao jeito dela (ou do seletor). */
        fun restoreBars(act: FragmentActivity) {
            IndexPickerFragment.find(act)?.bars() ?: find(act)?.bars()
        }

        /**
         * Volta ao Index para desbloquear quando a página está aberta (ela leva às pastas do
         * Index). true = a janela deve fechar.
         */
        fun needsUnlock(act: FragmentActivity): Boolean {
            val home = find(act) ?: return false
            if (!app.index.files.security.AppLock.needsUnlock(act)) return false
            runCatching {
                act.startActivity(
                    android.content.Intent(act, MainActivity::class.java).setAction(home.kind.action)
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
                )
            }
            return true
        }
    }
}
