package app.index.files.ui

import android.app.DownloadManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.text.format.DateUtils
import android.text.format.Formatter
import android.util.TypedValue
import android.view.Gravity
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.PopupMenu
import androidx.core.content.FileProvider
import androidx.core.view.MenuProvider
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.index.files.Bg
import app.index.files.R
import app.index.files.data.FileItem
import app.index.files.data.ListingCache
import app.index.files.data.NaturalOrder
import app.index.files.data.Root
import app.index.files.data.Roots
import app.index.files.data.UriSource
import app.index.files.data.dl.Dl
import app.index.files.data.dl.DlStore
import app.index.files.data.dl.Downloads
import app.index.files.data.dl.Torrents
import app.index.files.security.Vault
import org.json.JSONObject
import java.io.File

/**
 * Gerenciador de downloads: links de arquivos, torrents e links magnet. Fila com pausar e
 * continuar, pasta de destino, ação ao concluir, downloads simultâneos e partes por arquivo.
 */
class DownloadsFragment : Fragment(R.layout.fragment_list) {

    private val adapter = Adapter()
    private var activity: DownloadsActivity? = null
    private var pinsGen = 0
    /** Atividade do Index (cache, offline): redesenha ao vivo; as pastas offline vêm do banco. */
    private val transferListener: () -> Unit = { activity?.rebuild(); syncEmpty() }
    private val offlineListener: () -> Unit = { loadPins() }
    private var gen = 0
    private var addDialog: AddDialog? = null
    private var lastLoad = 0L
    private val listener: () -> Unit = { refresh() }

    private val pickTorrent = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importTorrent(uri)
    }

    private val menu = object : MenuProvider {
        override fun onCreateMenu(menu: Menu, inflater: MenuInflater) {
            menu.add(0, 1, 0, R.string.dl_add).setIcon(R.drawable.ic_add).setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
            menu.add(0, 2, 1, R.string.dl_pause_all)
            menu.add(0, 3, 2, R.string.dl_resume_all)
            menu.add(0, 4, 3, R.string.dl_clear_done)
            menu.add(0, 5, 4, R.string.dl_settings)
        }

        override fun onMenuItemSelected(item: MenuItem): Boolean {
            val ctx = requireContext()
            when (item.itemId) {
                1 -> showAdd("")
                2 -> {
                    Downloads.pauseAll(ctx)
                    app.index.files.data.drive.DriveOffline.pauseAll(ctx)
                }
                3 -> {
                    Downloads.resumeAll(ctx)
                    Bg.quiet({ app.index.files.data.drive.DriveOffline.resumeAll(ctx.applicationContext) }) {}
                }
                4 -> clearDone()
                5 -> showSettings()
                else -> return false
            }
            return true
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val list = view.findViewById<RecyclerView>(R.id.list)
        list.layoutManager = LinearLayoutManager(requireContext())
        list.itemAnimator = null
        val act = DownloadsActivity(requireContext())
        activity = act
        list.adapter = androidx.recyclerview.widget.ConcatAdapter(
            androidx.recyclerview.widget.ConcatAdapter.Config.Builder()
                .setStableIdMode(androidx.recyclerview.widget.ConcatAdapter.Config.StableIdMode.ISOLATED_STABLE_IDS)
                .build(),
            act, adapter,
        )
        view.findViewById<TextView>(R.id.empty_text).setText(R.string.dl_empty)
        view.findViewById<Button>(R.id.empty_action).apply {
            setText(R.string.dl_add)
            setOnClickListener { showAdd("") }
        }
        requireActivity().addMenuProvider(menu, viewLifecycleOwner, Lifecycle.State.RESUMED)
        Downloads.addListener(listener)
        app.index.files.data.dl.Transfers.addListener(transferListener)
        app.index.files.data.drive.DriveOffline.addListener(offlineListener)
        load()
        loadPins()
        if (savedInstanceState == null) {
            val args = arguments
            val add = args?.getString(ARG_ADD).orEmpty()
            if (add.isNotEmpty()) view.post { if (isAdded) showAdd(add) }
            args?.getString(ARG_ADD_URI)?.let { u -> view.post { if (isAdded) importTorrent(Uri.parse(u)) } }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        Downloads.removeListener(listener)
        app.index.files.data.dl.Transfers.removeListener(transferListener)
        app.index.files.data.drive.DriveOffline.removeListener(offlineListener)
        activity = null
        addDialog = null
    }

    override fun onResume() {
        super.onResume()
        requireActivity().setTitle(R.string.dl_title)
    }

    private fun refresh() {
        // Andamento a cada segundo: só redesenha; a lista do banco no máximo a cada 1,5 s.
        if (view == null) return
        val now = System.currentTimeMillis()
        if (now - lastLoad > 1500) {
            load()
        } else {
            adapter.notifyItemRangeChanged(0, adapter.itemCount, PAYLOAD)
            activity?.rebuild()
            // A última mudança (ex.: concluído) não pode se perder: relê logo depois.
            val v = view ?: return
            v.removeCallbacks(reload)
            v.postDelayed(reload, 1600)
        }
    }

    private val reload = Runnable { if (view != null) load() }

    private fun load() {
        val g = ++gen
        lastLoad = System.currentTimeMillis()
        val app = requireContext().applicationContext
        Bg.quiet({ DlStore(app).all() }) { res ->
            val v = view ?: return@quiet
            if (g != gen) return@quiet
            val items = res.getOrDefault(emptyList())
            adapter.items = items
            adapter.notifyDataSetChanged()
            activity?.rebuild()
            syncEmpty()
            val pending = arguments?.getLong(ARG_OPEN, 0L) ?: 0L
            if (pending > 0) {
                arguments?.remove(ARG_OPEN)
                val folder = arguments?.getBoolean(ARG_FOLDER) == true
                items.firstOrNull { it.id == pending }?.let { d ->
                    if (d.state == Downloads.DONE) {
                        if (folder) openFolder(d) else openFile(d)
                    }
                }
            }
        }
    }

    /** Pastas offline e o andamento delas (relidas quando o offline muda). */
    private fun loadPins() {
        val act = activity ?: return
        val g = ++pinsGen
        val app = requireContext().applicationContext
        Bg.quiet({ act.loadPins(app) }) { res ->
            if (view == null || g != pinsGen) return@quiet
            res.getOrNull()?.let { activity?.setPins(it) }
            syncEmpty()
        }
    }

    private fun syncEmpty() {
        val v = view ?: return
        val empty = adapter.items.isEmpty() && activity?.isEmpty != false
        v.findViewById<View>(R.id.empty).visibility = if (empty) View.VISIBLE else View.GONE
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    // ---- Lista ----

    private inner class Holder(root: LinearLayout) : RecyclerView.ViewHolder(root) {
        val title: TextView
        val status: TextView
        val bar: ProgressBar
        val action: ImageButton
        val more: ImageButton

        init {
            val ctx = root.context
            root.orientation = LinearLayout.HORIZONTAL
            root.gravity = Gravity.CENTER_VERTICAL
            root.setPadding(dp(16), dp(10), dp(4), dp(10))
            root.layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            val tv = TypedValue()
            ctx.theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)
            root.setBackgroundResource(tv.resourceId)
            val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            title = TextView(ctx).apply {
                setTextAppearance(R.style.TextAppearance_Index_Body)
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
            }
            bar = ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal).apply { max = 1000 }
            status = TextView(ctx).apply {
                setTextAppearance(R.style.TextAppearance_Index_Secondary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                maxLines = 2
            }
            col.addView(title)
            col.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(10)).apply { topMargin = dp(4) })
            col.addView(status)
            root.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            ctx.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tv, true)
            action = ImageButton(ctx).apply { setBackgroundResource(tv.resourceId) }
            more = ImageButton(ctx).apply {
                setBackgroundResource(tv.resourceId)
                setImageResource(R.drawable.ic_more)
                contentDescription = ctx.getString(R.string.more_options)
            }
            root.addView(action, LinearLayout.LayoutParams(dp(44), dp(44)))
            root.addView(more, LinearLayout.LayoutParams(dp(40), dp(44)))
        }
    }

    private inner class Adapter : RecyclerView.Adapter<Holder>() {
        var items: List<Dl> = emptyList()

        init {
            setHasStableIds(true)
        }

        override fun getItemId(position: Int) = items[position].id
        override fun getItemCount() = items.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(LinearLayout(parent.context))

        override fun onBindViewHolder(h: Holder, position: Int, payloads: MutableList<Any>) = bind(h, items[position])
        override fun onBindViewHolder(h: Holder, position: Int) = bind(h, items[position])
    }

    private fun bind(h: Holder, d: Dl) {
        val ctx = h.itemView.context
        val lv = Downloads.live(d.id)
        val running = Downloads.isRunning(d.id)
        val done = if (running && lv != null) lv.done else d.done
        val size = if (running && lv != null) lv.size else d.size
        h.title.text = d.name.ifEmpty { if (d.isTorrent) ctx.getString(R.string.dl_torrent_noname) else d.src.substringAfterLast('/').take(80) }
        val f = { b: Long -> Formatter.formatShortFileSize(ctx, b) }
        val sizeText = if (size > 0) ctx.getString(R.string.dl_of, f(done), f(size)) else f(done)
        val state = if (running && d.state != Downloads.SAVING && lv?.saving != true) Downloads.RUNNING else d.state
        h.status.text = when (state) {
            Downloads.QUEUED -> ctx.getString(R.string.dl_state_queued) + " · " + sizeText
            Downloads.PAUSED -> ctx.getString(R.string.dl_state_paused) + " · " + sizeText
            Downloads.FAILED -> ctx.getString(R.string.dl_state_failed, d.error.ifEmpty { ctx.getString(R.string.crash_unexpected) })
            Downloads.SAVING -> ctx.getString(R.string.dl_state_saving, Downloads.destLabel(ctx, d.destRoot, d.destNames))
            Downloads.DONE -> ctx.getString(
                R.string.dl_state_done, f(d.size.coerceAtLeast(0)), Downloads.destLabel(ctx, d.destRoot, d.destNames),
                DateUtils.getRelativeTimeSpanString(d.finished, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS),
            )
            else -> {
                val speed = lv?.speed ?: 0L
                when {
                    lv?.saving == true -> ctx.getString(R.string.dl_state_saving, Downloads.destLabel(ctx, d.destRoot, d.destNames))
                    d.isTorrent && lv?.metadata == false -> ctx.getString(R.string.dl_state_metadata, (lv.peers).coerceAtLeast(0))
                    d.isTorrent && lv?.checking == true -> ctx.getString(R.string.dl_state_checking)
                    else -> {
                        val eta = if (speed > 0 && size > 0) DateUtils.formatElapsedTime(((size - done) / speed).coerceAtLeast(0)) else "–"
                        val base = ctx.getString(R.string.dl_state_running, sizeText, f(speed), eta)
                        if (d.isTorrent && lv != null && lv.peers >= 0) {
                            base + " · " + ctx.getString(R.string.dl_speed_up, f(lv.up)) + " · " +
                                ctx.resources.getQuantityString(R.plurals.dl_peers, lv.peers, lv.peers)
                        } else {
                            base
                        }
                    }
                }
            }
        }
        val showBar = state != Downloads.DONE
        h.bar.visibility = if (showBar) View.VISIBLE else View.GONE
        val saving = state == Downloads.SAVING || lv?.saving == true
        h.bar.isIndeterminate = (state == Downloads.RUNNING && size <= 0) || (saving && (lv == null || lv.size <= 0))
        h.bar.progress = when {
            saving && lv != null && lv.size > 0 -> (lv.done * 1000 / lv.size).toInt()
            size > 0 -> (done * 1000 / size).toInt().coerceIn(0, 1000)
            else -> 0
        }
        when (state) {
            Downloads.RUNNING, Downloads.QUEUED -> {
                h.action.visibility = if (saving) View.INVISIBLE else View.VISIBLE
                h.action.setImageResource(R.drawable.ic_pause)
                h.action.contentDescription = ctx.getString(R.string.dl_pause)
                h.action.setOnClickListener { Downloads.pause(ctx, d.id) }
            }
            Downloads.PAUSED, Downloads.FAILED -> {
                h.action.visibility = View.VISIBLE
                h.action.setImageResource(if (state == Downloads.FAILED) R.drawable.ic_refresh else R.drawable.ic_play)
                h.action.contentDescription = ctx.getString(if (state == Downloads.FAILED) R.string.dl_retry else R.string.dl_resume)
                h.action.setOnClickListener { Downloads.resume(ctx, d.id) }
            }
            Downloads.DONE -> {
                h.action.visibility = View.VISIBLE
                h.action.setImageResource(R.drawable.ic_open_with)
                h.action.contentDescription = ctx.getString(R.string.dl_open)
                h.action.setOnClickListener { openFile(d) }
            }
            else -> h.action.visibility = View.INVISIBLE
        }
        h.itemView.setOnClickListener { if (d.state == Downloads.DONE) openFile(d) else rowMenu(h.more, d) }
        h.more.setOnClickListener { rowMenu(it, d) }
    }

    private fun rowMenu(anchor: View, d: Dl) {
        val ctx = requireContext()
        val pm = PopupMenu(ctx, anchor)
        if (d.state == Downloads.DONE) {
            pm.menu.add(0, 1, 0, R.string.dl_open)
            pm.menu.add(0, 2, 1, R.string.dl_open_folder)
        }
        if (d.state == Downloads.FAILED) pm.menu.add(0, 3, 2, R.string.dl_retry)
        if (!d.src.startsWith("/")) pm.menu.add(0, 4, 3, R.string.dl_copy_link)
        pm.menu.add(0, 5, 4, R.string.dl_remove)
        if (d.state == Downloads.DONE) pm.menu.add(0, 6, 5, R.string.dl_remove_delete)
        pm.setOnMenuItemClickListener {
            when (it.itemId) {
                1 -> openFile(d)
                2 -> openFolder(d)
                3 -> Downloads.resume(ctx, d.id)
                4 -> {
                    ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("link", d.src))
                    Toast.makeText(ctx, R.string.dl_link_copied, Toast.LENGTH_SHORT).show()
                }
                5 -> Downloads.remove(ctx, d.id, false)
                6 -> AlertDialog.Builder(ctx)
                    .setMessage(R.string.dl_remove_delete_confirm)
                    .setPositiveButton(R.string.delete) { _, _ ->
                        val app = ctx.applicationContext
                        Downloads.remove(ctx, d.id, true) { ok ->
                            if (!ok) Toast.makeText(app, R.string.dl_delete_failed, Toast.LENGTH_SHORT).show()
                        }
                    }
                    .setNegativeButton(R.string.cancel, null)
                    .show()
            }
            true
        }
        pm.show()
    }

    private fun clearDone() {
        val app = requireContext().applicationContext
        Bg.quiet({ DlStore(app).all().filter { it.state == Downloads.DONE } }) { res ->
            res.getOrNull().orEmpty().forEach { Downloads.remove(app, it.id, false) }
        }
    }

    // ---- Abrir ----

    private fun result(d: Dl) = runCatching { JSONObject(d.result) }.getOrNull()

    private fun openFile(d: Dl) {
        val ctx = requireContext()
        val j = result(d) ?: return
        val name = j.optString("name")
        val mime = j.optString("mime").ifEmpty { "application/octet-stream" }
        val size = j.optLong("size", -1)
        if (j.optBoolean("dir")) {
            openFolder(d)
            return
        }
        when (j.optString("t")) {
            "ms" -> {
                val uri = Uri.parse(j.getString("uri"))
                FileOpener.open(this, UriSource(ctx, uri), FileItem(uri.toString(), name, mime, size, 0, false))
            }
            "file" -> {
                val f = File(j.getString("path"))
                if (!f.exists()) {
                    Toast.makeText(ctx, R.string.crash_not_found, Toast.LENGTH_SHORT).show()
                    return
                }
                val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
                FileOpener.open(this, UriSource(ctx, uri), FileItem(uri.toString(), name, mime, size, 0, false))
            }
            "root" -> {
                val app = ctx.applicationContext
                Bg.quiet({ Roots.get(app, d.destRoot)?.let { Roots.source(app, it) } }) { res ->
                    if (!isAdded) return@quiet
                    val src = res.getOrNull()
                    if (src == null) {
                        Toast.makeText(app, R.string.dl_err_dest, Toast.LENGTH_SHORT).show()
                        return@quiet
                    }
                    FileOpener.open(this, src, FileItem(j.getString("id"), name, mime, size, 0, false))
                }
            }
        }
    }

    private fun openFolder(d: Dl) {
        val ctx = requireContext()
        val j = result(d)
        if (d.destRoot != Downloads.DEST_ANDROID) {
            val ids = ArrayList(d.destIds.split("\n").filter { it.isNotEmpty() })
            val names = ArrayList(d.destNames.split("\n").filter { it.isNotEmpty() })
            if (j?.optBoolean("dir") == true) {
                ids.add(j.getString("id"))
                names.add(j.getString("name"))
            }
            (activity as? MainActivity)?.push(BrowserFragment.newInstance(d.destRoot, ids, names))
            return
        }
        try {
            startActivity(Intent(DownloadManager.ACTION_VIEW_DOWNLOADS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            Toast.makeText(ctx, R.string.no_app_to_open, Toast.LENGTH_SHORT).show()
        }
    }

    // ---- Adicionar ----

    private inner class AddDialog(val dialog: AlertDialog, val field: EditText, val destView: TextView, val doneView: TextView) {
        var dest = Downloads.dest(requireContext())
        var onDone = Downloads.onDone(requireContext())

        fun render() {
            val ctx = requireContext()
            destView.text = ctx.getString(R.string.dl_save_in, Downloads.destLabel(ctx, dest.root, dest.names))
            doneView.text = ctx.getString(R.string.dl_when_done, Downloads.onDoneLabels(ctx)[onDone])
        }
    }

    private fun optionRow(ctx: Context): TextView = TextView(ctx).apply {
        setTextAppearance(R.style.TextAppearance_Index_Body)
        setPadding(dp(4), dp(14), dp(4), dp(14))
        val tv = TypedValue()
        ctx.theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)
        setBackgroundResource(tv.resourceId)
    }

    /** Diálogo de novo download; [prefill] = link vindo de fora (ou, vazio, da área de transferência). */
    fun showAdd(prefill: String) {
        val ctx = requireContext()
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        val field = EditText(ctx).apply {
            hint = ctx.getString(R.string.dl_link_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            maxLines = 4
        }
        var text = prefill
        if (text.isEmpty()) {
            val clip = runCatching {
                ctx.getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString()?.trim()
            }.getOrNull().orEmpty()
            if (looksLikeLink(clip)) text = clip
        }
        field.setText(text)
        val torrentBtn = Button(ctx, null, androidx.appcompat.R.attr.borderlessButtonStyle).apply {
            setText(R.string.dl_pick_torrent)
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            setOnClickListener { pickTorrent.launch(arrayOf("application/x-bittorrent", "application/octet-stream", "*/*")) }
        }
        val destView = optionRow(ctx)
        val doneView = optionRow(ctx)
        val note = TextView(ctx).apply {
            setTextAppearance(R.style.TextAppearance_Index_Secondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            text = ctx.getString(R.string.dl_add_note)
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        box.addView(field)
        box.addView(torrentBtn)
        box.addView(destView)
        box.addView(doneView)
        box.addView(note)
        val dialog = AlertDialog.Builder(ctx)
            .setTitle(R.string.dl_add_title)
            .setView(box)
            .setPositiveButton(R.string.dl_start, null)
            .setNegativeButton(R.string.cancel, null)
            .create()
        val ad = AddDialog(dialog, field, destView, doneView)
        addDialog = ad
        ad.render()
        destView.setOnClickListener {
            DestPicker.pick(requireActivity()) { d ->
                ad.dest = d
                ad.render()
            }
        }
        doneView.setOnClickListener {
            AlertDialog.Builder(ctx)
                .setTitle(R.string.dl_on_done_title)
                .setSingleChoiceItems(Downloads.onDoneLabels(ctx), ad.onDone) { d, which ->
                    ad.onDone = which
                    ad.render()
                    d.dismiss()
                }
                .show()
        }
        dialog.setOnDismissListener { if (addDialog === ad) addDialog = null }
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val links = field.text.toString().split(Regex("\\s+")).map { it.trim() }.filter { it.isNotEmpty() }
            if (links.isEmpty()) {
                field.error = ctx.getString(R.string.dl_err_link)
                return@setOnClickListener
            }
            val bad = links.firstOrNull { !looksLikeLink(it) && !File(it).isFile }
            if (bad != null) {
                field.error = ctx.getString(R.string.dl_err_link)
                return@setOnClickListener
            }
            start(links, ad.dest, ad.onDone)
            dialog.dismiss()
        }
    }

    private fun looksLikeLink(s: String) =
        s.startsWith("http://", true) || s.startsWith("https://", true) || s.startsWith("magnet:?", true)

    private fun start(links: List<String>, dest: Downloads.Dest, onDone: Int) {
        val app = requireContext().applicationContext
        Bg.quiet({
            links.forEach { link ->
                if (link.startsWith("magnet:", true) && !Torrents.valid(link)) throw Downloads.DlError(app.getString(R.string.dl_err_magnet))
            }
            links.forEach { Downloads.add(app, it, dest, onDone) }
        }) { res ->
            res.onSuccess {
                Toast.makeText(app, app.resources.getQuantityString(R.plurals.dl_added, links.size, links.size), Toast.LENGTH_SHORT).show()
                load()
            }.onFailure { e ->
                Toast.makeText(app, Downloads.errorText(app, e), Toast.LENGTH_LONG).show()
            }
        }
    }

    /** Copia o .torrent escolhido para o app (o acesso ao arquivo original pode acabar). */
    private fun importTorrent(uri: Uri) {
        val app = requireContext().applicationContext
        Bg.quiet({
            val dir = File(app.filesDir, "torrents").apply { mkdirs() }
            val f = File(dir, "t${System.currentTimeMillis()}.torrent")
            app.contentResolver.openInputStream(uri)?.use { i -> f.outputStream().use { i.copyTo(it) } } ?: throw java.io.FileNotFoundException()
            if (f.length() > 20L * 1024 * 1024 || !Torrents.valid(f.path)) {
                f.delete()
                throw Downloads.DlError(app.getString(R.string.dl_err_torrent))
            }
            f.path
        }) { res ->
            if (!isAdded) return@quiet
            res.onSuccess { path ->
                val ad = addDialog
                if (ad != null && ad.dialog.isShowing) {
                    ad.field.setText(path)
                } else {
                    showAdd(path)
                }
            }.onFailure { e -> Toast.makeText(app, Downloads.errorText(app, e), Toast.LENGTH_LONG).show() }
        }
    }

    // ---- Configurações ----

    private fun showSettings() {
        val ctx = requireContext()
        val partsOpts = intArrayOf(1, 2, 4, 8, 16)
        val labels = arrayOf(
            ctx.getString(R.string.dl_set_max, Downloads.maxActive(ctx)),
            ctx.getString(R.string.dl_set_parts, Downloads.parts(ctx)),
            ctx.getString(R.string.dl_set_dest, Downloads.destLabel(ctx, Downloads.dest(ctx).root, Downloads.dest(ctx).names)),
            ctx.getString(R.string.dl_set_on_done, Downloads.onDoneLabels(ctx)[Downloads.onDone(ctx)]),
        )
        AlertDialog.Builder(ctx)
            .setTitle(R.string.dl_settings)
            .setItems(labels) { _, which ->
                when (which) {
                    0 -> {
                        val opts = (1..5).map { it.toString() }.toTypedArray()
                        AlertDialog.Builder(ctx)
                            .setTitle(R.string.dl_set_max_title)
                            .setSingleChoiceItems(opts, Downloads.maxActive(ctx) - 1) { d, i ->
                                Downloads.setMaxActive(ctx, i + 1)
                                d.dismiss()
                                showSettings()
                            }
                            .show()
                    }
                    1 -> {
                        val opts = partsOpts.map { ctx.resources.getQuantityString(R.plurals.dl_parts_n, it, it) }.toTypedArray()
                        AlertDialog.Builder(ctx)
                            .setTitle(R.string.dl_set_parts_title)
                            .setMessage(null)
                            .setSingleChoiceItems(opts, partsOpts.indexOf(Downloads.parts(ctx)).coerceAtLeast(0)) { d, i ->
                                Downloads.setParts(ctx, partsOpts[i])
                                d.dismiss()
                                showSettings()
                            }
                            .show()
                    }
                    2 -> DestPicker.pick(requireActivity()) { d ->
                        Downloads.setDest(ctx, d)
                        if (isAdded) showSettings()
                    }
                    3 -> AlertDialog.Builder(ctx)
                        .setTitle(R.string.dl_on_done_title)
                        .setSingleChoiceItems(Downloads.onDoneLabels(ctx), Downloads.onDone(ctx)) { d, i ->
                            Downloads.setOnDone(ctx, i)
                            d.dismiss()
                            showSettings()
                        }
                        .show()
                }
            }
            .setPositiveButton(R.string.ok, null)
            .show()
    }

    companion object {
        private const val ARG_OPEN = "open"
        private const val ARG_FOLDER = "folder"
        private const val ARG_ADD = "add"
        private const val ARG_ADD_URI = "add_uri"
        private val PAYLOAD = Any()

        fun newInstance(openId: Long = 0, folder: Boolean = false, add: String = "", addUri: Uri? = null) = DownloadsFragment().apply {
            arguments = Bundle().apply {
                putLong(ARG_OPEN, openId)
                putBoolean(ARG_FOLDER, folder)
                putString(ARG_ADD, add)
                if (addUri != null) putString(ARG_ADD_URI, addUri.toString())
            }
        }
    }
}

/**
 * Escolhe onde salvar: a pasta Download do Android ou uma pasta do Index (raiz e subpastas,
 * como no seletor de pastas do Index Music). Só pastas com permissão de escrita.
 */
object DestPicker {
    /**
     * Escolhe uma pasta: raiz e depois subpastas. [android] mostra "Download (Android)" no topo;
     * [writable] lista só as pastas onde dá para gravar.
     */
    fun pick(
        act: FragmentActivity,
        android: Boolean = true,
        writable: Boolean = true,
        title: Int = R.string.dl_dest_title,
        here: Int = R.string.dl_save_here,
        done: (Downloads.Dest) -> Unit,
    ) {
        val app = act.applicationContext
        Bg.quiet({ Roots.all(app).filter { !it.isRecent && (!writable || Roots.canWrite(app, it)) && !Vault.isHiddenRoot(app, it) } }) { res ->
            if (act.isFinishing) return@quiet
            val roots = res.getOrNull().orEmpty()
            val head = if (android) arrayOf(act.getString(R.string.dl_dest_android)) else emptyArray()
            val labels = head + roots.map { it.alias }
            val again = { pick(act, android, writable, title, here, done) }
            AlertDialog.Builder(act)
                .setTitle(title)
                .setItems(labels) { _, which ->
                    if (android && which == 0) {
                        done(Downloads.Dest(Downloads.DEST_ANDROID, "", ""))
                    } else {
                        val r = roots[which - head.size]
                        browse(act, r, arrayListOf(r.docId), arrayListOf(r.alias), here, again, done)
                    }
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
    }

    private fun browse(
        act: FragmentActivity, r: Root, ids: ArrayList<String>, names: ArrayList<String>,
        here: Int, roots: () -> Unit, done: (Downloads.Dest) -> Unit,
    ) {
        val app = act.applicationContext
        Bg.quiet({ subfolders(app, r, ids.last()) }) { res ->
            if (act.isFinishing) return@quiet
            val subs = res.getOrNull().orEmpty()
            val b = AlertDialog.Builder(act)
                .setTitle(names.joinToString(" › "))
                .setPositiveButton(here) { _, _ ->
                    done(Downloads.Dest(r.id, ids.joinToString("\n"), names.joinToString("\n")))
                }
                .setNeutralButton(if (ids.size > 1) R.string.audio_folder_up else R.string.audio_folder_roots) { _, _ ->
                    if (ids.size > 1) {
                        ids.removeAt(ids.size - 1)
                        names.removeAt(names.size - 1)
                        browse(act, r, ids, names, here, roots, done)
                    } else {
                        roots()
                    }
                }
                .setNegativeButton(R.string.cancel, null)
            if (res.isFailure) {
                b.setMessage(Downloads.errorText(app, res.exceptionOrNull()!!))
            } else if (subs.isEmpty()) {
                b.setMessage(R.string.audio_no_subfolders)
            } else {
                b.setItems(subs.map { it.name }.toTypedArray()) { _, which ->
                    ids.add(subs[which].id)
                    names.add(subs[which].name)
                    browse(act, r, ids, names, here, roots, done)
                }
            }
            b.show()
        }
    }

    private fun subfolders(ctx: Context, r: Root, id: String): List<FileItem> {
        val items = ListingCache(ctx).read(r.id, id) ?: Roots.source(ctx, r).listChildren(id)
        return items.filter { it.isDir && !it.name.startsWith('.') && !Vault.isHidden(ctx, r.id, it.id) }
            .sortedWith { a, b -> NaturalOrder.compare(a.sortKey, b.sortKey) }
    }
}
