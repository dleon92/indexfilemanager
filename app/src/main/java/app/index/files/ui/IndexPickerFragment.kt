package app.index.files.ui

import android.content.Context
import android.os.Bundle
import android.text.format.Formatter
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import androidx.core.os.bundleOf
import androidx.fragment.app.FragmentActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.index.files.Bg
import app.index.files.R
import app.index.files.data.FileItem
import app.index.files.data.FileSource
import app.index.files.data.ListingCache
import app.index.files.data.Prefs
import app.index.files.data.Root
import app.index.files.data.Roots
import app.index.files.security.Vault
import app.index.files.thumbs.ThumbnailManager
import java.text.DateFormat
import java.util.Date

/**
 * Seletor de arquivo do Index para as páginas iniciais dos módulos, com a cara do gerenciador: as
 * pastas do Index (aparelho, cartão, Drive), só subpastas e os arquivos que o módulo aceita
 * ([HomeKind.accepts]). Pastas protegidas não aparecem. O escolhido abre por cima; fechar volta
 * para cá, na mesma pasta.
 */
class IndexPickerFragment : Fragment(), MainActivity.KeyTarget {

    private val kind: HomeKind get() = HomeKind.valueOf(requireArguments().getString(ARG_KIND)!!)

    /** Pasta raiz escolhida (null = lista das pastas do Index). */
    private var root: Root? = null
    private var source: FileSource? = null
    private val ids = ArrayList<String>()
    private val names = ArrayList<String>()
    /** Todos os filhos da pasta à vista (inclusive legendas, para o player achar). */
    private var all: List<FileItem> = emptyList()
    private var roots: List<Root> = emptyList()
    private var gen = 0

    private lateinit var title: TextView
    private lateinit var path: TextView
    private lateinit var list: RecyclerView
    private lateinit var progress: ProgressBar
    private lateinit var empty: TextView
    private val adapter = Adapter()
    private var themed: Context? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        // Cores do tema do Index (a janela do módulo pode ter outro).
        val ctx = android.view.ContextThemeWrapper(requireContext(), Themes.current(requireActivity()).style)
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val bg = attr(ctx, android.R.attr.colorBackground)
        themed = ctx
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(bg)
            isClickable = true
        }
        val bar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(4), dp(16), dp(4))
        }
        bar.addView(ImageButton(ctx).apply {
            setImageResource(R.drawable.ic_back)
            setBackgroundResource(TypedValue().also { ctx.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, it, true) }.resourceId)
            contentDescription = getString(R.string.back)
            setOnClickListener { up() }
        }, LinearLayout.LayoutParams(dp(48), dp(48)))
        val texts = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(8), 0, 0, 0) }
        title = TextView(ctx).apply {
            setTextColor(ctx.getColor(R.color.text))
            textSize = 19f
            paint.isFakeBoldText = true
            isSingleLine = true
        }
        path = TextView(ctx).apply {
            setTextColor(ctx.getColor(R.color.text_secondary))
            textSize = 13f
            isSingleLine = true
            ellipsize = android.text.TextUtils.TruncateAt.START
        }
        texts.addView(title)
        texts.addView(path)
        bar.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        col.addView(bar)
        val box = FrameLayout(ctx)
        list = RecyclerView(ctx).apply {
            layoutManager = LinearLayoutManager(ctx)
            adapter = this@IndexPickerFragment.adapter
            clipToPadding = false
        }
        box.addView(list, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        progress = ProgressBar(ctx).apply { visibility = View.GONE }
        box.addView(progress, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        empty = TextView(ctx).apply {
            setTextColor(ctx.getColor(R.color.text_secondary))
            textSize = 15f
            gravity = Gravity.CENTER
            setPadding(dp(32), dp(32), dp(32), dp(32))
            visibility = View.GONE
        }
        box.addView(empty, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        col.addView(box, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        return col
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        ViewCompat.setOnApplyWindowInsetsListener(view) { v, wi ->
            val b = wi.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(b.left, b.top, b.right, 0)
            list.setPadding(0, 0, 0, b.bottom)
            wi
        }
        bars()
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = up()
        })
        render()
    }

    /** Barras do sistema na cor do tema do Index (o player as troca; ao voltar, refaz). */
    fun bars() {
        val win = requireActivity().window
        val light = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) != android.content.res.Configuration.UI_MODE_NIGHT_YES &&
            androidx.core.graphics.ColorUtils.calculateLuminance(attr(themed ?: requireContext(), android.R.attr.colorBackground)) > 0.5
        WindowCompat.getInsetsController(win, win.decorView).apply {
            isAppearanceLightStatusBars = light
            isAppearanceLightNavigationBars = light
        }
    }

    private fun up() {
        when {
            ids.size > 1 -> {
                ids.removeAt(ids.size - 1)
                names.removeAt(names.size - 1)
                render()
            }
            root != null -> {
                root = null
                source = null
                ids.clear()
                names.clear()
                render()
            }
            else -> close()
        }
    }

    private fun close() {
        val fm = parentFragmentManager
        if (!fm.isStateSaved) fm.beginTransaction().remove(this).commitNow()
        ModuleHomeFragment.find(requireActivity())?.bars()
    }

    private fun render() {
        val g = ++gen
        val r = root
        title.text = if (r == null) getString(kind.button) else names.last()
        path.text = if (r == null) getString(R.string.cinema_pick_roots) else names.joinToString(" › ")
        empty.visibility = View.GONE
        val ac = requireContext().applicationContext
        if (r == null) {
            adapter.set(emptyList(), null)
            progress.visibility = View.VISIBLE
            Bg.run({ Roots.all(ac).filter { !it.isRecent } }) { res ->
                if (g != gen || view == null) return@run
                progress.visibility = View.GONE
                roots = res.getOrDefault(emptyList())
                adapter.setRoots(roots)
                if (roots.isEmpty()) showEmpty(R.string.cinema_pick_no_roots)
            }
            return
        }
        val src = source ?: return
        val folder = ids.last()
        val showHidden = Prefs.get(ac).showHidden
        // Primeiro o que o Index já guardou (na hora, e sem rede); depois a pasta de verdade.
        Bg.run({ ListingCache(ac).read(r.id, folder) }) { res ->
            if (g != gen || view == null) return@run
            val cached = res.getOrNull()
            if (cached != null) show(cached, r, showHidden, src) else {
                adapter.set(emptyList(), src)
                progress.visibility = View.VISIBLE
            }
            Bg.run({ src.listChildren(folder) }) { fresh ->
                if (g != gen || view == null) return@run
                progress.visibility = View.GONE
                fresh.onSuccess { show(it, r, showHidden, src) }
                    .onFailure { if (cached == null) showEmpty(R.string.cinema_pick_failed) }
            }
        }
    }

    private fun show(items: List<FileItem>, r: Root, showHidden: Boolean, src: FileSource) {
        val ac = requireContext().applicationContext
        all = items
        val shown = items.filter {
            (showHidden || !it.name.startsWith('.')) &&
                (if (it.isDir) !Vault.isHidden(ac, r.id, it.id) else kind.accepts(it))
        }.sortedWith(compareBy<FileItem>({ !it.isDir }, { it.sortKey }))
        adapter.set(shown, src)
        if (shown.isEmpty()) showEmpty(R.string.cinema_pick_empty) else empty.visibility = View.GONE
        list.scrollToPosition(0)
    }

    private fun showEmpty(text: Int) {
        empty.setText(text)
        empty.visibility = View.VISIBLE
    }

    private fun openRoot(r: Root) {
        val ac = requireContext().applicationContext
        val src = runCatching { Roots.source(ac, r) }.getOrNull() ?: return run {
            Toast.makeText(ac, R.string.cinema_pick_failed, Toast.LENGTH_SHORT).show()
        }
        root = r
        source = src
        ids.clear(); names.clear()
        ids.add(r.docId); names.add(r.alias)
        render()
    }

    private fun tap(item: FileItem) {
        val src = source ?: return
        if (item.isDir) {
            ids.add(item.id)
            names.add(item.name)
            render()
            return
        }
        (activity as? HomeHost)?.homePicked(item, src, all, ids.last(), root?.id ?: 0L)
    }

    override fun onKey(e: KeyEvent): Boolean {
        when (e.keyCode) {
            KeyEvent.KEYCODE_ESCAPE, KeyEvent.KEYCODE_DEL -> up()
            else -> return false
        }
        return true
    }

    private inner class Adapter : RecyclerView.Adapter<Adapter.VH>() {
        private var items: List<FileItem> = emptyList()
        private var rootList: List<Root>? = null
        private var src: FileSource? = null
        private val date = Date()
        private val dateFmt = DateFormat.getDateInstance(DateFormat.SHORT)

        @android.annotation.SuppressLint("NotifyDataSetChanged")
        fun set(v: List<FileItem>, s: FileSource?) {
            rootList = null
            items = v
            src = s
            notifyDataSetChanged()
        }

        @android.annotation.SuppressLint("NotifyDataSetChanged")
        fun setRoots(v: List<Root>) {
            rootList = v
            items = emptyList()
            notifyDataSetChanged()
        }

        override fun getItemCount() = rootList?.size ?: items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(themed ?: parent.context).inflate(R.layout.item_list, parent, false)
            val h = VH(v)
            v.setOnClickListener {
                val p = h.bindingAdapterPosition
                if (p == RecyclerView.NO_POSITION) return@setOnClickListener
                val rl = rootList
                if (rl != null) openRoot(rl[p]) else tap(items[p])
            }
            return h
        }

        override fun onBindViewHolder(h: VH, position: Int) {
            val ctx = h.itemView.context
            val rl = rootList
            if (rl != null) {
                val r = rl[position]
                ThumbnailManager.get(ctx).cancel(h.icon)
                h.icon.badge = false
                h.icon.scaleType = android.widget.ImageView.ScaleType.CENTER
                h.icon.setImageResource(if (r.isDrive) R.drawable.ic_cloud else R.drawable.ic_folder)
                h.name.text = r.alias
                h.meta?.text = ctx.getString(if (r.isDrive) R.string.cinema_pick_drive else R.string.cinema_pick_device)
                return
            }
            val it = items[position]
            val s = src ?: return
            ThumbnailManager.get(ctx).bind(h.icon, it, s, if (it.isDir) R.drawable.ic_folder else R.drawable.ic_video)
            h.icon.badge = !it.isDir
            h.name.text = it.name
            h.meta?.text = if (it.isDir) ctx.getString(R.string.cinema_pick_folder) else {
                date.time = it.modified
                Formatter.formatShortFileSize(ctx, it.size) + " · " + dateFmt.format(date)
            }
        }

        override fun onViewRecycled(h: VH) = ThumbnailManager.get(h.itemView.context).cancel(h.icon)

        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val icon: ThumbView = v.findViewById(R.id.icon)
            val name: TextView = v.findViewById(R.id.name)
            val meta: TextView? = v.findViewById(R.id.meta)
        }
    }

    companion object {
        private const val TAG = "index_picker"
        private const val ARG_KIND = "kind"

        fun open(act: FragmentActivity, kind: HomeKind) {
            val fm = act.supportFragmentManager
            if (fm.isStateSaved || fm.findFragmentByTag(TAG) != null) return
            val f = IndexPickerFragment().apply { arguments = bundleOf(ARG_KIND to kind.name) }
            fm.beginTransaction().add(R.id.window_home_host, f, TAG).commitNow()
        }

        fun find(act: FragmentActivity): IndexPickerFragment? = act.supportFragmentManager.findFragmentByTag(TAG) as? IndexPickerFragment

        private fun attr(ctx: Context, a: Int): Int {
            val tv = TypedValue()
            ctx.theme.resolveAttribute(a, tv, true)
            return if (tv.resourceId != 0) ctx.getColor(tv.resourceId) else tv.data
        }
    }
}
