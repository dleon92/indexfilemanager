package app.index.files.ui

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipDescription
import android.content.Intent
import android.os.Bundle
import android.text.format.DateUtils
import android.text.format.Formatter
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.Toolbar
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.index.files.Bg
import app.index.files.R
import app.index.files.data.FileItem
import app.index.files.data.FileSource
import app.index.files.data.IndexDocs
import app.index.files.data.ListingCache
import app.index.files.data.NaturalOrder
import app.index.files.data.Prefs
import app.index.files.data.Root
import app.index.files.data.Roots
import app.index.files.data.drive.DriveSource
import app.index.files.data.drive.StreamService
import app.index.files.security.AppLock
import app.index.files.security.Vault
import app.index.files.thumbs.ThumbnailManager

/**
 * Outro app pediu um arquivo (ACTION_GET_CONTENT) e a pessoa escolheu o Index: navega pelas pastas
 * do Index (aparelho e Drive) e devolve um ou mais arquivos do tipo pedido, só para leitura.
 * Pastas bloqueadas não aparecem. Com [ACTION_UNLOCK], só autentica (seletor do Android com o
 * Index bloqueado, ver [IndexDocs]).
 */
class PickFileActivity : AppCompatActivity() {

    private val auth = Auth(this)
    private val rootStack = ArrayList<String>() // ids da raiz até a pasta aberta
    private val names = ArrayList<String>()
    private var root: Root? = null
    private var src: FileSource? = null
    private var gen = 0
    private var askOnResume = false
    private var opened = false
    private val picked = LinkedHashMap<String, List<String>>() // chave -> ids, só com escolha múltipla
    private val drivePicked = HashSet<String>()
    private var pickedRoots = HashMap<String, Root>()

    private lateinit var path: TextView
    private lateinit var progress: View
    private lateinit var empty: View
    private lateinit var emptyText: TextView
    private lateinit var retry: Button
    private lateinit var use: Button
    private val adapter = Adapter()

    private val multiple get() = intent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false)
    private val mimes: Array<String> by lazy {
        intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES)?.takeIf { it.isNotEmpty() } ?: arrayOf(intent.type ?: "*/*")
    }

    private val backCb = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = up()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(Themes.current(this).style)
        super.onCreate(null) // recriada pelo sistema: recomeça na lista de pastas
        if (AppLock.secureScreen(this)) window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        val toolbar = Toolbar(this)
        val body = LayoutInflater.from(this).inflate(R.layout.fragment_drive_picker, null)
        val all = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(toolbar, LinearLayout.LayoutParams(-1, -2))
            addView(body, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        ViewCompat.setOnApplyWindowInsetsListener(all) { v, wi ->
            val b = wi.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(b.left, b.top, b.right, b.bottom)
            WindowInsetsCompat.CONSUMED
        }
        setContentView(all)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        setTitle(if (intent.action == ACTION_UNLOCK) R.string.app_name else if (multiple) R.string.pick_files_title else R.string.pick_file_title)
        toolbar.setNavigationOnClickListener { finish() }
        onBackPressedDispatcher.addCallback(this, backCb)

        path = body.findViewById(R.id.path)
        progress = body.findViewById(R.id.progress)
        empty = body.findViewById(R.id.empty)
        emptyText = body.findViewById(R.id.empty_text)
        retry = body.findViewById(R.id.empty_action)
        use = body.findViewById(R.id.add)
        body.findViewById<RecyclerView>(R.id.list).apply {
            layoutManager = LinearLayoutManager(this@PickFileActivity)
            adapter = this@PickFileActivity.adapter
        }
        use.visibility = View.GONE
        use.setOnClickListener { deliver() }

        if (AppLock.enabled(this)) {
            path.text = ""
            message(R.string.pick_locked, R.string.pick_unlock) { askUnlock() }
            askOnResume = true
        } else ready()
    }

    private fun askUnlock() = auth.confirmCurrent {
        AppLock.markUnlocked(this)
        IndexDocs.unlock(applicationContext)
        ready()
    }

    private fun ready() {
        opened = true
        if (intent.action == ACTION_UNLOCK) {
            setResult(RESULT_OK)
            finish()
        } else load()
    }

    override fun onStart() {
        super.onStart()
        ModuleWindow.shown(this)
        // Ficou fora da tela além do tempo do bloqueio: não continua mostrando as pastas.
        if (opened && AppLock.needsUnlock(this)) finish()
    }

    /** O pedido da digital/senha só abre com a tela já à vista. */
    override fun onResume() {
        super.onResume()
        if (askOnResume) {
            askOnResume = false
            window.decorView.post { if (!isFinishing) askUnlock() }
        }
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) ModuleWindow.hidden()
    }

    private fun message(text: Int, action: Int = 0, onClick: () -> Unit = {}) {
        progress.visibility = View.GONE
        emptyText.setText(text)
        empty.visibility = View.VISIBLE
        retry.visibility = if (action != 0) View.VISIBLE else View.GONE
        if (action != 0) retry.setText(action)
        retry.setOnClickListener { onClick() }
    }

    private fun up() {
        rootStack.removeAt(rootStack.size - 1)
        names.removeAt(names.size - 1)
        if (rootStack.isEmpty()) {
            root = null
            src = null
        }
        load()
    }

    private fun enterRoot(r: Root) {
        root = r
        src = Roots.source(applicationContext, r)
        rootStack.add(r.docId)
        names.add(r.alias)
        load()
    }

    private fun load() {
        val g = ++gen
        backCb.isEnabled = rootStack.isNotEmpty()
        path.text = if (names.isEmpty()) getString(R.string.pick_hint) else names.joinToString(" › ")
        empty.visibility = View.GONE
        progress.visibility = View.VISIBLE
        adapter.set(emptyList(), emptyList())
        val app = applicationContext
        val r = root
        val s = src
        if (r == null || s == null) {
            Bg.quiet({ Roots.all(app).filter { Roots.checkAvailable(app, it) } }) { res ->
                if (g != gen || isDestroyed) return@quiet
                progress.visibility = View.GONE
                val l = res.getOrDefault(emptyList())
                adapter.set(l, emptyList())
                if (l.isEmpty()) message(R.string.dest_no_folders)
            }
            return
        }
        val folder = rootStack.last()
        // Drive: o que já é conhecido aparece na hora; a listagem atual vem em seguida.
        if (r.isDrive) Bg.quiet({ ListingCache(app).read(r.id, folder)?.let { arrange(r, it) } }) { res ->
            val l = res.getOrNull()
            if (g == gen && !isDestroyed && progress.visibility == View.VISIBLE && !l.isNullOrEmpty()) adapter.set(emptyList(), l)
        }
        Bg.quiet({ arrange(r, s.listChildren(folder)) }) { res ->
            if (g != gen || isDestroyed) return@quiet
            progress.visibility = View.GONE
            res.onSuccess {
                adapter.set(emptyList(), it)
                if (it.isEmpty()) message(R.string.pick_none_here)
            }.onFailure {
                if (adapter.itemCount == 0) message(R.string.docs_list_failed, R.string.pick_retry) { load() }
            }
        }
    }

    /** Pastas (menos as bloqueadas) por nome e os arquivos do tipo pedido, mais recentes primeiro. */
    private fun arrange(r: Root, all: List<FileItem>): List<FileItem> {
        val hidden = Prefs.get(this).showHidden
        val visible = all.filter { hidden || !it.name.startsWith(".") }
        val dirs = visible.filter { it.isDir && !Vault.isHidden(this, r.id, it.id) }
            .sortedWith { a, b -> NaturalOrder.compare(a.sortKey, b.sortKey) }
        val files = visible.filter { f ->
            !f.isDir && !DriveSource.isGoogleDoc(f) && mimes.any { ClipDescription.compareMimeTypes(f.mime, it) }
        }.sortedByDescending { it.modified }
        return dirs + files
    }

    private fun keyOf(r: Root, id: String) = "${r.id}|$id"

    private fun click(item: FileItem) {
        val r = root ?: return
        if (item.isDir) {
            rootStack.add(item.id)
            names.add(item.name)
            load()
            return
        }
        val k = keyOf(r, item.id)
        if (multiple && picked.remove(k) != null) {
            pickedRoots.remove(k)
            drivePicked.remove(k)
        } else {
            picked[k] = rootStack + item.id
            pickedRoots[k] = r
            if (r.isDrive) drivePicked.add(k)
        }
        if (!multiple) deliver()
        else {
            use.visibility = if (picked.isEmpty()) View.GONE else View.VISIBLE
            use.text = resources.getQuantityString(R.plurals.pick_use, picked.size, picked.size)
            adapter.refresh()
        }
    }

    private fun deliver() {
        if (picked.isEmpty()) return
        // Aberto agora (com o Index à vista): a rede continua valendo enquanto o outro app lê do Drive.
        if (drivePicked.isNotEmpty()) StreamService.start(applicationContext)
        val uris = picked.map { (k, ids) -> IndexDocs.uriFor(this, pickedRoots.getValue(k), ids) }
        val clip = ClipData(ClipDescription("Index", mimes), ClipData.Item(uris[0]))
        for (u in uris.drop(1)) clip.addItem(ClipData.Item(u))
        val out = Intent().addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (uris.size == 1) out.data = uris[0]
        out.clipData = clip
        setResult(RESULT_OK, out)
        finish()
    }

    private class VH(v: View) : RecyclerView.ViewHolder(v) {
        val icon: ImageView = v.findViewById(R.id.icon)
        val name: TextView = v.findViewById(R.id.name)
        val meta: TextView = v.findViewById(R.id.meta)
    }

    private inner class Adapter : RecyclerView.Adapter<VH>() {
        private var roots: List<Root> = emptyList()
        private var items: List<FileItem> = emptyList()

        @SuppressLint("NotifyDataSetChanged")
        fun set(r: List<Root>, i: List<FileItem>) {
            roots = r
            items = i
            notifyDataSetChanged()
        }

        @SuppressLint("NotifyDataSetChanged")
        fun refresh() = notifyDataSetChanged()

        override fun getItemCount() = roots.size + items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(LayoutInflater.from(parent.context).inflate(R.layout.item_root, parent, false))

        override fun onBindViewHolder(h: VH, position: Int) {
            val tm = ThumbnailManager.get(this@PickFileActivity)
            h.itemView.isActivated = false
            h.itemView.foreground = null
            if (position < roots.size) {
                val r = roots[position]
                tm.cancel(h.icon)
                h.icon.scaleType = ImageView.ScaleType.CENTER
                h.icon.setImageResource(if (r.isDrive) R.drawable.ic_cloud else R.drawable.ic_folder)
                h.name.text = r.alias
                h.meta.setText(if (r.isDrive) R.string.source_drive else R.string.source_local_device)
                h.meta.visibility = View.VISIBLE
                h.itemView.setOnClickListener { enterRoot(r) }
                return
            }
            val it = items[position - roots.size]
            h.name.text = it.name
            val s = src
            if (it.isDir || s == null) {
                tm.cancel(h.icon)
                h.icon.scaleType = ImageView.ScaleType.CENTER
                h.icon.setImageResource(R.drawable.ic_folder)
                h.meta.visibility = View.GONE
            } else {
                tm.bind(h.icon, it, s, when (it.kind) {
                    FileItem.KIND_IMAGE -> R.drawable.ic_image
                    FileItem.KIND_VIDEO -> R.drawable.ic_video
                    FileItem.KIND_AUDIO -> R.drawable.ic_audio
                    else -> R.drawable.ic_file
                })
                val ctx = h.itemView.context
                h.meta.text = listOfNotNull(
                    Formatter.formatShortFileSize(ctx, it.size),
                    it.modified.takeIf { m -> m > 0 }?.let { m ->
                        DateUtils.formatDateTime(ctx, m, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_YEAR or DateUtils.FORMAT_NUMERIC_DATE)
                    },
                ).joinToString(" · ")
                h.meta.visibility = View.VISIBLE
                val on = root?.let { r -> keyOf(r, it.id) in picked } == true
                h.itemView.isActivated = on
                if (on) h.itemView.foreground = android.graphics.drawable.ColorDrawable(
                    ContextCompat.getColor(ctx, R.color.accent) and 0x00FFFFFF or 0x40000000,
                )
            }
            h.itemView.setOnClickListener { _ -> click(it) }
        }
    }

    companion object {
        const val ACTION_UNLOCK = "app.index.files.action.PICK_UNLOCK"
    }
}
