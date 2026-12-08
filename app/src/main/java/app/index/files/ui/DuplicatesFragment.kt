package app.index.files.ui

import android.annotation.SuppressLint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.format.DateFormat
import android.text.format.Formatter
import android.view.Gravity
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.MenuProvider
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.index.files.Bg
import app.index.files.R
import app.index.files.data.Duplicates
import app.index.files.data.FileSource
import app.index.files.data.Roots
import app.index.files.thumbs.ThumbnailManager

/**
 * Arquivos duplicados (mesmo conteúdo). Cada grupo mostra as cópias com miniatura, pasta e data;
 * tocar abre o arquivo para conferir. Todas menos uma vêm marcadas; "Excluir" apaga as marcadas
 * em lote. Nunca deixa marcar todas as cópias de um grupo (sempre sobra uma).
 */
class DuplicatesFragment : Fragment() {

    /** Sobrevive à rotação: a busca continua e o resultado não se perde. */
    class State : ViewModel() {
        var started = false
        var running = false
        var stage = 0
        var done = 0
        var total = 0
        var groups: MutableList<Duplicates.Group>? = null
        var error = false
        /** Marcadas para apagar: "raiz:id". */
        val marked = HashSet<String>()
        var engine: Duplicates? = null
        var listener: (() -> Unit)? = null

        override fun onCleared() {
            engine?.cancelled?.set(true)
        }
    }

    private lateinit var st: State
    private lateinit var list: RecyclerView
    private lateinit var statusBox: LinearLayout
    private lateinit var statusText: TextView
    private lateinit var statusBar: ProgressBar
    private lateinit var cancelBtn: Button
    private lateinit var bottom: LinearLayout
    private lateinit var summary: TextView
    private lateinit var deleteBtn: Button
    private val adapter = Adapter()
    private val sources = HashMap<Long, FileSource>()

    /** Pasta bloqueada aberta (segura o desbloqueio enquanto esta tela existir, como a pesquisa). */
    private var vaultId: String? = null
    private var vault: app.index.files.security.VaultEntry? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        vaultId = arguments?.getString(ARG_VAULT)
        vaultId?.let { app.index.files.security.Vault.retain(it) }
    }

    override fun onDestroy() {
        super.onDestroy()
        val id = vaultId ?: return
        if (app.index.files.security.Vault.release(id)) {
            app.index.files.data.VaultIndex.drop(id)
            ThumbnailManager.get(requireContext()).dropDecrypted()
            (activity as? MainActivity)?.applySecureFlag()
        }
    }

    private val d get() = resources.displayMetrics.density
    private fun dp(v: Int) = (v * d).toInt()
    private fun attr(id: Int, fb: Int) = ModuleSettings.attr(requireContext(), id, fb)

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val ctx = requireContext()
        val accent = attr(R.attr.idxAccent, 0xFFFFC107.toInt())
        val root = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }

        statusBox = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(12))
        }
        statusText = TextView(ctx).apply { setTextAppearance(R.style.TextAppearance_Index_Body) }
        statusBar = ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal).apply { max = 1000 }
        cancelBtn = Button(ctx, null, 0, androidx.appcompat.R.style.Widget_AppCompat_Button_Borderless_Colored).apply {
            setText(R.string.cancel)
            setOnClickListener { st.engine?.cancelled?.set(true); parentFragmentManager.popBackStack() }
        }
        statusBox.addView(statusText)
        statusBox.addView(statusBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(8)).apply { topMargin = dp(10) })
        statusBox.addView(cancelBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.END
            topMargin = dp(4)
        })
        root.addView(statusBox)

        list = RecyclerView(ctx).apply {
            layoutManager = LinearLayoutManager(ctx)
            adapter = this@DuplicatesFragment.adapter
            clipToPadding = false
            setPadding(0, 0, 0, dp(12))
            itemAnimator = null
        }
        root.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        bottom = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(10), dp(12), dp(10))
            setBackgroundColor(attr(R.attr.idxSurface, 0xFF2A2740.toInt()))
            visibility = View.GONE
        }
        summary = TextView(ctx).apply { setTextAppearance(R.style.TextAppearance_Index_Secondary) }
        deleteBtn = Button(ctx).apply {
            isAllCaps = false
            setTextColor(attr(R.attr.idxOnAccent, 0xFF1B1830.toInt()))
            background = GradientDrawable().apply { cornerRadius = dp(20).toFloat(); setColor(accent) }
            setPadding(dp(18), 0, dp(18), 0)
            setOnClickListener { deleteMarked() }
        }
        bottom.addView(summary, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bottom.addView(deleteBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)))
        root.addView(bottom)
        return root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        vaultId?.let { id ->
            vault = app.index.files.security.Vault.entry(requireContext(), id)?.takeIf { app.index.files.security.Vault.isOpen(id) }
            if (vault == null) {
                // Trancada (ou processo recriado sem desbloqueio): nada aparece.
                parentFragmentManager.popBackStack()
                return
            }
        }
        st = ViewModelProvider(this)[State::class.java]
        st.listener = { if (this.view != null) render() }
        requireActivity().addMenuProvider(menu, viewLifecycleOwner, Lifecycle.State.RESUMED)
        if (!st.started) start()
        render()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        if (::st.isInitialized) st.listener = null
    }

    override fun onResume() {
        super.onResume()
        requireActivity().setTitle(R.string.dup_title)
    }

    // ---- Busca ----

    private fun start() {
        st.started = true
        st.running = true
        val app = requireContext().applicationContext
        val rootId = requireArguments().getLong(ARG_ROOT)
        val folder = requireArguments().getString(ARG_FOLDER)
        val similar = requireArguments().getBoolean(ARG_SIMILAR)
        val engine = Duplicates(app, vault)
        st.engine = engine
        val state = st
        Bg.run({
            val scope = if (folder != null) {
                listOfNotNull(Roots.get(app, rootId)?.let { it to folder })
            } else {
                Roots.all(app).filter { !it.isRecent }.onEach { it.available = Roots.checkAvailable(app, it) }
                    .filter { it.available }.map { it to it.docId }
            }
            val progress = Duplicates.Progress { stage, done, total ->
                Bg.main.post {
                    state.stage = stage; state.done = done; state.total = total
                    state.listener?.invoke()
                }
            }
            if (similar) engine.findSimilar(scope, progress) else engine.find(scope, progress)
        }) { res ->
            state.running = false
            res.onSuccess { groups ->
                state.groups = groups.toMutableList()
                // Idênticos: todas menos a primeira vêm marcadas. Parecidos: nada marcado (confira antes).
                for (g in groups) if (g.identical) for (e in g.entries.drop(1)) state.marked.add(key(e))
            }.onFailure { state.error = !engine.cancelled.get() }
            state.listener?.invoke()
        }
    }

    private fun key(e: Duplicates.Entry) = "${e.root.id}:${e.item.id}"

    private fun src(e: Duplicates.Entry) = sources.getOrPut(e.root.id) {
        Roots.source(requireContext(), e.root).let { b -> vault?.let { app.index.files.data.VaultSource(b, it) } ?: b }
    }

    // ---- Tela ----

    private fun render() {
        val ctx = context ?: return
        val groups = st.groups
        if (st.running || groups == null) {
            statusBox.visibility = View.VISIBLE
            cancelBtn.visibility = if (st.running) View.VISIBLE else View.GONE
            statusBar.visibility = if (st.running) View.VISIBLE else View.GONE
            statusText.text = when {
                st.error -> getString(R.string.dup_error)
                !st.running -> getString(R.string.dup_cancelled)
                else -> getString(
                    when (st.stage) {
                        0 -> R.string.dup_stage_index
                        1 -> R.string.dup_stage_head
                        2 -> R.string.dup_stage_full
                        else -> R.string.dup_stage_duration
                    },
                ) + if (st.total > 0) "  ${st.done} / ${st.total}" else ""
            }
            statusBar.isIndeterminate = st.total <= 0
            if (st.total > 0) statusBar.progress = (st.done * 1000L / st.total).toInt()
            bottom.visibility = View.GONE
            adapter.rebuild(emptyList())
            return
        }
        if (groups.isEmpty()) {
            statusBox.visibility = View.VISIBLE
            statusBar.visibility = View.GONE
            cancelBtn.visibility = View.GONE
            statusText.setText(R.string.dup_none)
            bottom.visibility = View.GONE
            adapter.rebuild(emptyList())
            return
        }
        statusBox.visibility = View.VISIBLE
        statusBar.visibility = View.GONE
        cancelBtn.visibility = View.GONE
        statusText.text = if (requireArguments().getBoolean(ARG_SIMILAR)) {
            getString(R.string.dup_found_similar, resources.getQuantityString(R.plurals.dup_groups_similar, groups.size, groups.size))
        } else {
            getString(
                R.string.dup_found,
                resources.getQuantityString(R.plurals.dup_groups, groups.size, groups.size),
                Formatter.formatShortFileSize(ctx, groups.sumOf { it.size * (it.entries.size - 1) }),
            )
        }
        adapter.rebuild(groups)
        renderBottom()
    }

    private fun renderBottom() {
        val groups = st.groups ?: return
        var n = 0
        var bytes = 0L
        for (g in groups) for (e in g.entries) if (key(e) in st.marked) { n++; bytes += e.item.size }
        bottom.visibility = View.VISIBLE
        summary.text = getString(R.string.dup_marked, n, Formatter.formatShortFileSize(requireContext(), bytes))
        deleteBtn.text = getString(R.string.dup_delete_n, n)
        deleteBtn.isEnabled = n > 0
        deleteBtn.alpha = if (n > 0) 1f else 0.4f
    }

    private fun toggle(g: Duplicates.Group, e: Duplicates.Entry, pos: Int) {
        val k = key(e)
        if (k in st.marked) {
            st.marked.remove(k)
        } else {
            // Sempre sobra uma cópia.
            val left = g.entries.count { key(it) !in st.marked }
            if (left <= 1) {
                Toast.makeText(requireContext(), R.string.dup_keep_one, Toast.LENGTH_SHORT).show()
                adapter.notifyItemChanged(pos) // desfaz o toque na caixa
                return
            }
            st.marked.add(k)
        }
        adapter.notifyItemChanged(pos)
        renderBottom()
    }

    private fun deleteMarked() {
        val groups = st.groups ?: return
        val items = groups.flatMap { g -> g.entries.filter { key(it) in st.marked } }.map { e ->
            e.item.also { it.rootId = e.root.id }
        }
        if (items.isEmpty()) return
        ScatterDelete.confirm(activity as MainActivity, items, vault) { gone ->
            for (g in groups) g.entries.removeAll { key(it) in gone }
            groups.removeAll { it.entries.size < 2 }
            st.marked.removeAll(gone)
            if (view != null) render()
            if (gone.isNotEmpty()) {
                Toast.makeText(requireContext(), resources.getQuantityString(R.plurals.dup_deleted, gone.size, gone.size), Toast.LENGTH_SHORT).show()
            }
        }
    }

    private val menu = object : MenuProvider {
        override fun onCreateMenu(menu: Menu, inflater: MenuInflater) {
            menu.add(0, 1, 0, R.string.dup_mark_all_but_one)
            menu.add(0, 2, 1, R.string.dup_unmark_all)
        }

        override fun onMenuItemSelected(item: MenuItem): Boolean {
            val groups = st.groups ?: return true
            when (item.itemId) {
                1 -> { st.marked.clear(); for (g in groups) for (e in g.entries.drop(1)) st.marked.add(key(e)) }
                2 -> st.marked.clear()
                else -> return false
            }
            render()
            return true
        }
    }

    // ---- Lista: cabeçalho por grupo + uma linha por cópia ----

    private inner class Adapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        /** Cabeçalho: (grupo, índice do grupo, null); linha: (grupo, índice, entrada). */
        private val rows = ArrayList<Triple<Duplicates.Group, Int, Duplicates.Entry?>>()

        @SuppressLint("NotifyDataSetChanged")
        fun rebuild(groups: List<Duplicates.Group>) {
            rows.clear()
            for ((i, g) in groups.withIndex()) {
                rows.add(Triple(g, i, null))
                for (e in g.entries) rows.add(Triple(g, i, e))
            }
            notifyDataSetChanged()
        }

        override fun getItemCount() = rows.size
        override fun getItemViewType(position: Int) = if (rows[position].third == null) 0 else 1

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val ctx = parent.context
            val v: View = if (viewType == 0) {
                TextView(ctx).apply {
                    setPadding(dp(20), dp(18), dp(20), dp(6))
                    setTextColor(attr(R.attr.idxAccent, 0xFFFFC107.toInt()))
                    textSize = 12f
                    typeface = Typeface.DEFAULT_BOLD
                    letterSpacing = 0.06f
                }
            } else {
                Row(ctx)
            }
            v.layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            return object : RecyclerView.ViewHolder(v) {}
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val (g, i, e) = rows[position]
            if (e == null) {
                (holder.itemView as TextView).text = if (g.identical) {
                    getString(R.string.dup_group_header, i + 1, g.entries.size, Formatter.formatShortFileSize(requireContext(), g.size))
                } else {
                    val why = buildList {
                        if (g.reasons and Duplicates.NAME != 0) add(getString(R.string.dup_why_name))
                        if (g.reasons and Duplicates.DURATION != 0) add(getString(R.string.dup_why_duration))
                        if (g.reasons and Duplicates.SIZE != 0) add(getString(R.string.dup_why_size))
                    }.joinToString(", ")
                    getString(R.string.dup_group_similar, i + 1, g.entries.size, why)
                }.uppercase()
                return
            }
            (holder.itemView as Row).bind(g, e, key(e) in st.marked) { toggle(g, e, holder.bindingAdapterPosition) }
        }
    }

    /** Uma cópia: miniatura, nome, onde está e data; caixa para marcar; tocar abre. */
    private inner class Row(ctx: android.content.Context) : LinearLayout(ctx) {
        val thumb = ImageView(ctx).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        val name = TextView(ctx).apply { setTextAppearance(R.style.TextAppearance_Index_Body); maxLines = 2 }
        val meta = TextView(ctx).apply { setTextAppearance(R.style.TextAppearance_Index_Secondary); textSize = 12.5f; maxLines = 2 }
        val badge = TextView(ctx).apply { textSize = 11f; typeface = Typeface.DEFAULT_BOLD; setPadding(dp(8), dp(2), dp(8), dp(2)) }
        val check = CheckBox(ctx)

        init {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(8), dp(8), dp(8))
            val tv = android.util.TypedValue()
            ctx.theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)
            setBackgroundResource(tv.resourceId)
            val frame = FrameLayout(ctx).apply {
                background = GradientDrawable().apply { cornerRadius = dp(8).toFloat(); setColor(0x22888888) }
                clipToOutline = true
                addView(thumb, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            }
            addView(frame, LayoutParams(dp(56), dp(56)).apply { marginEnd = dp(12) })
            val col = LinearLayout(ctx).apply { orientation = VERTICAL }
            col.addView(name)
            col.addView(meta)
            col.addView(badge, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
            addView(col, LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(check)
        }

        fun bind(g: Duplicates.Group, e: Duplicates.Entry, marked: Boolean, onToggle: () -> Unit) {
            val f = e.item
            name.text = f.name
            val where = if (f.parentPath.isEmpty()) e.root.alias else "${e.root.alias} › ${f.parentPath.replace("/", " › ")}"
            val date = if (f.modified > 0) DateFormat.getMediumDateFormat(context).format(java.util.Date(f.modified)) else ""
            val facts = buildList {
                if (date.isNotEmpty()) add(date)
                if (!g.identical) add(Formatter.formatShortFileSize(context, f.size))
                if (e.durationMs > 0) add(android.text.format.DateUtils.formatElapsedTime(e.durationMs / 1000))
            }.joinToString(" · ")
            meta.text = if (facts.isEmpty()) where else "$where\n$facts"
            val accent = attr(R.attr.idxAccent, 0xFFFFC107.toInt())
            val warn = attr(R.attr.idxWarning, 0xFFFF7043.toInt())
            badge.setText(if (marked) R.string.dup_tag_delete else R.string.dup_tag_keep)
            badge.setTextColor(if (marked) warn else accent)
            badge.background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setStroke(dp(1), if (marked) warn else accent)
            }
            check.setOnCheckedChangeListener(null)
            check.isChecked = marked
            check.setOnCheckedChangeListener { _, _ -> onToggle() }
            ThumbnailManager.get(context).bind(thumb, f, src(e), FileAdapter.iconFor(f.kind))
            // Tocar abre o arquivo para conferir se é mesmo igual; a caixa marca/desmarca.
            setOnClickListener { FileOpener.open(this@DuplicatesFragment, src(e), f) }
            setOnLongClickListener { onToggle(); true }
            alpha = if (marked) 0.75f else 1f
        }
    }

    companion object {
        private const val ARG_ROOT = "root"
        private const val ARG_FOLDER = "folder"
        private const val ARG_SIMILAR = "similar"
        private const val ARG_VAULT = "vault"

        /**
         * [folder] null = todas as pastas; [similar] = nome, tamanho ou duração parecidos (não só idênticos);
         * [vaultId] = dentro dessa pasta bloqueada (aberta).
         */
        fun newInstance(rootId: Long, folder: String?, similar: Boolean = false, vaultId: String? = null) = DuplicatesFragment().apply {
            arguments = Bundle().apply {
                putLong(ARG_ROOT, rootId)
                if (folder != null) putString(ARG_FOLDER, folder)
                putBoolean(ARG_SIMILAR, similar)
                if (vaultId != null) putString(ARG_VAULT, vaultId)
            }
        }
    }
}
