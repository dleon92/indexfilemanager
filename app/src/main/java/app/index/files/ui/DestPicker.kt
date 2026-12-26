package app.index.files.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.index.files.Bg
import app.index.files.R
import app.index.files.data.FileItem
import app.index.files.data.FileOps
import app.index.files.data.ListingCache
import app.index.files.data.Loc
import app.index.files.data.NaturalOrder
import app.index.files.data.Root
import app.index.files.data.Roots
import app.index.files.data.VaultSource
import app.index.files.data.dl.Downloads
import app.index.files.security.Vault
import app.index.files.security.VaultEntry

/**
 * Escolhe uma pasta de destino numa janela só: pastas do Index (aparelho e Drive) e depois
 * subpastas, com o caminho no topo, voltar, "Nova pasta" (cria dentro da pasta à vista e entra
 * nela) e o botão de ação. [locked]: 3 arrastos para cima na lista abrem, com a autenticação das
 * pastas bloqueadas, as pastas bloqueadas como destino.
 */
object DestPicker {

    fun pick(
        act: FragmentActivity,
        android: Boolean = true,
        writable: Boolean = true,
        title: Int = R.string.dl_dest_title,
        here: Int = R.string.dl_save_here,
        locked: Boolean = false,
        done: (Downloads.Dest) -> Unit,
    ) {
        Picker(act, android, writable, title, here, locked, done).show()
    }

    private class Row(val icon: Int, val name: String, val meta: String?, val tint: Int = 0, val onClick: () -> Unit)

    private class Picker(
        val act: FragmentActivity, val showAndroid: Boolean, val writable: Boolean,
        val title: Int, val here: Int, val locked: Boolean, val done: (Downloads.Dest) -> Unit,
    ) {
        val app: Context = act.applicationContext
        val d = act.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()

        // Onde está: null = lista das pastas do Index; lockedList = lista das bloqueadas.
        var root: Root? = null
        var vault: VaultEntry? = null
        var lockedList = false
        val ids = ArrayList<String>()
        val names = ArrayList<String>()
        var gen = 0

        lateinit var dialog: AlertDialog
        lateinit var back: ImageButton
        lateinit var pathIcon: ImageView
        lateinit var path: TextView
        lateinit var list: RecyclerView
        lateinit var empty: TextView
        lateinit var loading: ProgressBar
        lateinit var newFolder: TextView
        lateinit var go: TextView
        val adapter = Adapter()

        fun color(res: Int) = ContextCompat.getColor(act, res)

        fun show() {
            val box = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }

            // Cabeçalho: voltar + título; abaixo, o caminho.
            val head = LinearLayout(act).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(8), dp(12), dp(16), 0)
            }
            back = ImageButton(act).apply {
                setImageResource(R.drawable.ic_back)
                imageTintList = ColorStateList.valueOf(color(R.color.text))
                setBackgroundResource(borderless())
                contentDescription = act.getString(R.string.back)
                setOnClickListener { up() }
            }
            head.addView(back, LinearLayout.LayoutParams(dp(44), dp(44)))
            head.addView(TextView(act).apply {
                setText(title)
                setTextColor(color(R.color.text))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                setPadding(dp(8), 0, 0, 0)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            box.addView(head)

            val crumb = LinearLayout(act).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(20), dp(6), dp(20), dp(10))
            }
            pathIcon = ImageView(act)
            crumb.addView(pathIcon, LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginEnd = dp(8) })
            path = TextView(act).apply {
                setTextColor(color(R.color.text_secondary))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.START
            }
            crumb.addView(path, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            box.addView(crumb)
            box.addView(divider())

            // Lista (altura fixa: a janela não pula de tamanho ao navegar).
            val h = (act.resources.displayMetrics.heightPixels * 0.5f).toInt().coerceIn(dp(240), dp(440))
            val frame = FrameLayout(act)
            list = RecyclerView(act).apply {
                layoutManager = LinearLayoutManager(act)
                adapter = this@Picker.adapter
                clipToPadding = false
                setPadding(0, dp(4), 0, dp(4))
            }
            frame.addView(list, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            empty = TextView(act).apply {
                setTextColor(color(R.color.text_secondary))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                gravity = Gravity.CENTER
                setPadding(dp(32), 0, dp(32), 0)
                visibility = View.GONE
            }
            frame.addView(empty, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            loading = ProgressBar(act).apply { visibility = View.GONE }
            frame.addView(loading, FrameLayout.LayoutParams(dp(40), dp(40), Gravity.CENTER))
            box.addView(frame, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h))
            box.addView(divider())

            // Rodapé: Nova pasta à esquerda; Cancelar e a ação à direita.
            val foot = LinearLayout(act).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(8), dp(8), dp(16), dp(12))
            }
            newFolder = textButton(R.string.new_folder, R.color.accent).apply {
                setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_add, 0, 0, 0)
                compoundDrawablePadding = dp(6)
                compoundDrawableTintList = ColorStateList.valueOf(color(R.color.accent))
                setOnClickListener { createFolder() }
            }
            foot.addView(newFolder)
            foot.addView(View(act), LinearLayout.LayoutParams(0, 1, 1f))
            foot.addView(textButton(R.string.cancel, R.color.text_secondary).apply { setOnClickListener { dialog.dismiss() } })
            go = TextView(act).apply {
                setText(here)
                setTextColor(color(R.color.on_accent))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                gravity = Gravity.CENTER
                setPadding(dp(20), 0, dp(20), 0)
                minHeight = dp(40)
                background = GradientDrawable().apply {
                    cornerRadius = dp(20).toFloat()
                    color = ContextCompat.getColorStateList(act, R.color.accent)
                }
                setOnClickListener { choose() }
            }
            foot.addView(go, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)).apply { marginStart = dp(8) })
            box.addView(foot)

            dialog = AlertDialog.Builder(act).setView(box).create()
            dialog.setOnKeyListener { _, code, e ->
                if (code == KeyEvent.KEYCODE_BACK && e.action == KeyEvent.ACTION_UP && (root != null || lockedList)) {
                    up()
                    true
                } else false
            }
            if (locked && act is MainActivity) {
                val s = SecretSwipe(act) {
                    if (lockedList || vault != null) return@SecretSwipe
                    list.performHapticFeedback(android.view.HapticFeedbackConstants.CONFIRM)
                    val open = { showLocked() }
                    if (Vault.gateIsOpen()) open() else act.vaultUi.openGate(open)
                }
                list.addOnItemTouchListener(object : RecyclerView.SimpleOnItemTouchListener() {
                    override fun onInterceptTouchEvent(rv: RecyclerView, e: MotionEvent): Boolean {
                        s.feed(e)
                        return false
                    }
                })
            }
            dialog.show()
            showRoots()
        }

        fun borderless() = TypedValue().also { act.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, it, true) }.resourceId

        fun divider() = View(act).apply {
            setBackgroundColor(color(R.color.divider))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1))
        }

        fun textButton(text: Int, c: Int) = TextView(act).apply {
            setText(text)
            setTextColor(color(c))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            gravity = Gravity.CENTER_VERTICAL
            minHeight = dp(40)
            setPadding(dp(12), 0, dp(12), 0)
            setBackgroundResource(TypedValue().also { act.theme.resolveAttribute(android.R.attr.selectableItemBackground, it, true) }.resourceId)
        }

        /** Cabeçalho e botões conforme o lugar. */
        fun chrome() {
            val r = root
            back.visibility = if (r != null || lockedList) View.VISIBLE else View.INVISIBLE
            when {
                r != null -> {
                    pathIcon.setImageResource(if (vault != null) R.drawable.ic_lock else if (r.isDrive) R.drawable.ic_cloud else R.drawable.ic_folder)
                    pathIcon.imageTintList = if (vault != null) ColorStateList.valueOf(color(R.color.accent)) else null
                    path.text = names.joinToString(" › ")
                }
                lockedList -> {
                    pathIcon.setImageResource(R.drawable.ic_lock)
                    pathIcon.imageTintList = ColorStateList.valueOf(color(R.color.accent))
                    path.setText(R.string.protected_folders)
                }
                else -> {
                    pathIcon.setImageResource(R.drawable.ic_folder)
                    pathIcon.imageTintList = null
                    path.setText(R.string.dest_pick_hint)
                }
            }
            val inFolder = r != null
            go.isEnabled = inFolder
            go.alpha = if (inFolder) 1f else 0.38f
            newFolder.visibility = if (inFolder && writable) View.VISIBLE else View.INVISIBLE
        }

        fun busy(on: Boolean) {
            loading.visibility = if (on) View.VISIBLE else View.GONE
            if (on) {
                empty.visibility = View.GONE
                adapter.set(emptyList())
            }
        }

        fun showRows(rows: List<Row>, emptyText: Int) {
            loading.visibility = View.GONE
            adapter.set(rows)
            list.scrollToPosition(0)
            empty.setText(emptyText)
            empty.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
        }

        fun showRoots() {
            root = null; vault = null; lockedList = false
            ids.clear(); names.clear()
            chrome()
            busy(true)
            val g = ++gen
            Bg.quiet({ Roots.all(app).filter { !it.isRecent && (!writable || Roots.canWrite(app, it)) && !Vault.isHiddenRoot(app, it) } }) { res ->
                if (g != gen || !dialog.isShowing) return@quiet
                val rows = ArrayList<Row>()
                if (showAndroid) rows.add(Row(R.drawable.ic_fab_download, act.getString(R.string.dl_dest_android), null, R.color.accent) {
                    dialog.dismiss()
                    done(Downloads.Dest(Downloads.DEST_ANDROID, "", ""))
                })
                for (r in res.getOrNull().orEmpty()) {
                    rows.add(Row(if (r.isDrive) R.drawable.ic_cloud else R.drawable.ic_folder, r.alias,
                        act.getString(if (r.isDrive) R.string.source_drive else R.string.source_local_device)) {
                        enter(r, arrayListOf(r.docId), arrayListOf(r.alias), null)
                    })
                }
                showRows(rows, R.string.dest_no_folders)
            }
        }

        fun showLocked() {
            root = null; vault = null; lockedList = true
            ids.clear(); names.clear()
            chrome()
            busy(true)
            val g = ++gen
            Bg.quiet({ Vault.entries(app).mapNotNull { e -> Roots.get(app, e.rootId)?.let { e to it } } }) { res ->
                if (g != gen || !dialog.isShowing) return@quiet
                val main = act as? MainActivity ?: return@quiet
                val rows = res.getOrNull().orEmpty().map { (e, r) ->
                    val where = if (e.isRoot) act.getString(if (r.isDrive) R.string.source_drive else R.string.source_local_device)
                    else e.names.dropLast(1).joinToString(" › ")
                    Row(R.drawable.ic_lock, e.names.last(), where, R.color.accent) {
                        main.vaultUi.openFolder(e) { enter(r, ArrayList(e.ids), ArrayList(e.names), e) }
                    }
                }
                showRows(rows, R.string.protected_empty_dest)
            }
        }

        fun enter(r: Root, newIds: ArrayList<String>, newNames: ArrayList<String>, v: VaultEntry?) {
            root = r; vault = v; lockedList = false
            ids.clear(); ids.addAll(newIds)
            names.clear(); names.addAll(newNames)
            load()
        }

        fun load() {
            val r = root ?: return
            chrome()
            busy(true)
            val g = ++gen
            val folder = ids.last()
            val inVault = vault != null
            Bg.quiet({ subfolders(app, r, folder, inVault) }) { res ->
                if (g != gen || !dialog.isShowing) return@quiet
                res.exceptionOrNull()?.let {
                    showRows(emptyList(), R.string.dest_no_subfolders)
                    empty.text = Downloads.errorText(app, it)
                    return@quiet
                }
                val rows = res.getOrThrow().map { f ->
                    Row(R.drawable.ic_folder, f.name, null) {
                        ids.add(f.id)
                        names.add(f.name)
                        load()
                    }
                }
                showRows(rows, if (writable) R.string.dest_no_subfolders else R.string.audio_no_subfolders)
            }
        }

        /** Sobe uma pasta; no topo volta para a lista (das bloqueadas, se veio de lá). */
        fun up() {
            val r = root
            val v = vault
            when {
                r == null && lockedList -> showRoots()
                r == null -> Unit
                v != null && ids.size <= v.ids.size -> showLocked()
                v == null && ids.size <= 1 -> showRoots()
                else -> {
                    ids.removeAt(ids.size - 1)
                    names.removeAt(names.size - 1)
                    load()
                }
            }
        }

        fun choose() {
            val r = root ?: return
            dialog.dismiss()
            done(Downloads.Dest(r.id, ids.joinToString("\n"), names.joinToString("\n"), vault?.id))
        }

        /** Cria a pasta dentro da que está à vista e entra nela. */
        fun createFolder() {
            val r = root ?: return
            val v = vault
            OpRunner.askName(act, R.string.new_folder, act.getString(R.string.new_folder), isFile = false) { name ->
                val src = Roots.source(app, r).let { b -> v?.let { VaultSource(b, it) } ?: b }
                val at = Loc(r, src, ids.last(), names.drop(1).joinToString("/"), v)
                busy(true)
                Bg.quiet({
                    val ops = FileOps(app) { _, _, _, _, _ -> }
                    val res = ops.createFolder(at, name)
                    ops.lastCreated ?: throw (res.firstError ?: java.io.IOException("pasta não criada"))
                }) { out ->
                    if (!dialog.isShowing || root !== r) return@quiet
                    out.onSuccess { f ->
                        ids.add(f.id)
                        names.add(f.name)
                        load()
                    }.onFailure {
                        Toast.makeText(act, Downloads.errorText(app, it), Toast.LENGTH_LONG).show()
                        load()
                    }
                }
            }
        }

        inner class Adapter : RecyclerView.Adapter<Holder>() {
            private var rows: List<Row> = emptyList()

            @android.annotation.SuppressLint("NotifyDataSetChanged")
            fun set(r: List<Row>) {
                rows = r
                notifyDataSetChanged()
            }

            override fun getItemCount() = rows.size

            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
                Holder(LayoutInflater.from(act).inflate(R.layout.item_root, parent, false))

            override fun onBindViewHolder(h: Holder, position: Int) {
                val row = rows[position]
                h.icon.setImageResource(row.icon)
                h.icon.imageTintList = if (row.tint != 0) ColorStateList.valueOf(color(row.tint)) else null
                h.name.text = row.name
                h.meta.text = row.meta
                h.meta.visibility = if (row.meta.isNullOrEmpty()) View.GONE else View.VISIBLE
                h.itemView.minimumHeight = if (row.meta.isNullOrEmpty()) dp(56) else dp(64)
                h.itemView.setOnClickListener { row.onClick() }
            }
        }

        inner class Holder(v: View) : RecyclerView.ViewHolder(v) {
            val icon: ImageView = v.findViewById(R.id.icon)
            val name: TextView = v.findViewById(R.id.name)
            val meta: TextView = v.findViewById(R.id.meta)

            init {
                // Ícone num círculo suave; seta à direita indica que entra na pasta.
                icon.background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    color = ContextCompat.getColorStateList(act, R.color.selection)
                }
                v.findViewById<ImageView>(R.id.more).apply {
                    visibility = View.VISIBLE
                    setImageResource(R.drawable.ic_chevron_right)
                    imageTintList = ColorStateList.valueOf(color(R.color.text_secondary))
                    isClickable = false
                    isFocusable = false
                    background = null
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }
            }
        }
    }

    private fun subfolders(ctx: Context, r: Root, id: String, inVault: Boolean): List<FileItem> {
        // Pasta bloqueada não está no índice comum: lista direto da origem.
        val items = (if (inVault) null else ListingCache(ctx).read(r.id, id)) ?: Roots.source(ctx, r).listChildren(id)
        return items.filter { it.isDir && !it.name.startsWith('.') && !Vault.isHidden(ctx, r.id, it.id) }
            .sortedWith { a, b -> NaturalOrder.compare(a.sortKey, b.sortKey) }
    }
}
