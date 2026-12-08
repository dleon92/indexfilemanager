package app.index.files.ui

import android.content.Context
import android.os.Bundle
import android.os.Environment
import android.os.storage.StorageManager
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.index.files.Bg
import app.index.files.R
import app.index.files.data.Indexer
import app.index.files.data.Prefs
import app.index.files.data.Roots
import app.index.files.data.normalizeName
import app.index.files.security.Vault
import java.io.File

/**
 * Escolha de uma pasta do aparelho pelo caminho ("Acesso a todos os arquivos"): aceita também
 * o que o seletor do sistema recusa (Download inteira, raiz do armazenamento, raiz do cartão).
 * Navega só por pastas, a partir dos volumes de armazenamento. Mesmo layout do seletor do Drive.
 * Modo "escolher" ([forPick]): só o armazenamento interno, com "Nova pasta", e devolve o caminho
 * para a tela que abriu ([FolderPickActivity]) em vez de adicionar a pasta ao Index.
 */
class LocalPickerFragment : Fragment(R.layout.fragment_drive_picker) {

    private val paths = ArrayList<String>()
    private val names = ArrayList<String>()
    private var gen = 0

    private val adapter = PickAdapter { p, name -> enter(p, name) }
    private lateinit var path: TextView
    private lateinit var progress: View
    private lateinit var empty: View
    private lateinit var emptyText: TextView
    private lateinit var add: Button
    private val pickMode get() = arguments?.getBoolean(ARG_PICK) == true

    private val backCb = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() {
            paths.removeAt(paths.size - 1)
            names.removeAt(names.size - 1)
            render()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requireActivity().onBackPressedDispatcher.addCallback(this, backCb)
        savedInstanceState?.getStringArrayList(S_PATHS)?.let { paths.addAll(it) }
        savedInstanceState?.getStringArrayList(S_NAMES)?.let { names.addAll(it) }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putStringArrayList(S_PATHS, paths)
        outState.putStringArrayList(S_NAMES, names)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        path = view.findViewById(R.id.path)
        progress = view.findViewById(R.id.progress)
        empty = view.findViewById(R.id.empty)
        emptyText = view.findViewById(R.id.empty_text)
        view.findViewById<View>(R.id.empty_action).visibility = View.GONE
        add = view.findViewById(R.id.add)
        val list = view.findViewById<RecyclerView>(R.id.list)
        list.layoutManager = LinearLayoutManager(requireContext())
        list.adapter = adapter
        add.setOnClickListener { if (pickMode) pickCurrent() else addCurrent() }
        if (pickMode) {
            add.setText(R.string.offline_dest_use)
            // "Nova pasta" ao lado do botão de usar a pasta aberta.
            val bar = add.parent as ViewGroup
            val i = bar.indexOfChild(add)
            bar.removeView(add)
            val row = android.widget.LinearLayout(requireContext()).apply { orientation = android.widget.LinearLayout.HORIZONTAL }
            newFolder = Button(requireContext(), null, 0, androidx.appcompat.R.style.Widget_AppCompat_Button_Borderless_Colored).apply {
                setText(R.string.new_folder)
                setOnClickListener { askNewFolder() }
            }
            row.addView(newFolder, android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(add, android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            bar.addView(row, i, android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        render()
    }

    override fun onResume() {
        super.onResume()
        requireActivity().setTitle(if (pickMode) R.string.offline_dest_pick_title else R.string.local_pick_title)
    }

    private fun enter(p: String, name: String) {
        paths.add(p)
        names.add(name)
        render()
    }

    private fun render() {
        val g = ++gen
        backCb.isEnabled = paths.isNotEmpty()
        path.text = if (names.isEmpty()) getString(R.string.local_pick_hint) else names.joinToString(" › ")
        add.isEnabled = paths.isNotEmpty()
        newFolder?.isEnabled = paths.isNotEmpty()
        empty.visibility = View.GONE
        adapter.set(emptyList())
        progress.visibility = View.VISIBLE
        val app = requireContext().applicationContext
        val dir = paths.lastOrNull()
        Bg.run({ if (dir == null) volumes(app) else folders(app, dir) }) { res ->
            if (g != gen || view == null) return@run
            progress.visibility = View.GONE
            val items = res.getOrDefault(emptyList())
            adapter.set(items)
            if (items.isEmpty()) {
                emptyText.setText(if (dir == null) R.string.folder_add_failed else R.string.drive_no_subfolders)
                empty.visibility = View.VISIBLE
            }
        }
    }

    /** Armazenamento interno e cartões montados. */
    private fun volumes(ctx: Context): List<Entry> {
        val out = ArrayList<Entry>()
        if (pickMode) {
            // Pasta pública: só o armazenamento interno (no Android 10 o cartão não aceita gravação pelo caminho).
            @Suppress("DEPRECATION")
            val d = Environment.getExternalStorageDirectory()
            out.add(Entry(d.absolutePath, ctx.getString(R.string.source_local_device), R.drawable.ic_folder))
            return out
        }
        val sm = ctx.getSystemService(StorageManager::class.java)
        for (v in sm.storageVolumes) {
            if (v.state != Environment.MEDIA_MOUNTED) continue
            val d = (if (android.os.Build.VERSION.SDK_INT >= 30) v.directory else null) ?: continue
            out.add(Entry(d.absolutePath, v.getDescription(ctx), R.drawable.ic_folder))
        }
        if (out.isEmpty()) {
            val d = Environment.getExternalStorageDirectory()
            out.add(Entry(d.absolutePath, ctx.getString(R.string.source_local_device), R.drawable.ic_folder))
        }
        return out
    }

    private fun folders(ctx: Context, dir: String): List<Entry> {
        val showHidden = Prefs.get(ctx).showHidden
        val list = File(dir).listFiles { f -> f.isDirectory } ?: return emptyList()
        return list
            .filter { (showHidden || !it.name.startsWith(".")) && !Vault.isHiddenTag(ctx, Roots.FILE, it.absolutePath) }
            .sortedBy { normalizeName(it.name) }
            .map { Entry(it.absolutePath, it.name, R.drawable.ic_folder) }
    }

    private fun addCurrent() {
        val p = paths.lastOrNull() ?: return
        val name = names.last()
        val app = requireContext().applicationContext
        add.isEnabled = false
        Bg.quiet({ Roots.addFile(app, File(p), name) }) { res ->
            res.onSuccess { newId ->
                if (newId == -1L) {
                    Toast.makeText(app, R.string.folder_already_added, Toast.LENGTH_SHORT).show()
                } else {
                    Indexer.start(app, newId)
                }
                if (view == null) return@quiet
                parentFragmentManager.setFragmentResult(MainActivity.ROOTS_CHANGED, Bundle.EMPTY)
                parentFragmentManager.popBackStack()
            }.onFailure {
                Toast.makeText(app, R.string.folder_add_failed, Toast.LENGTH_SHORT).show()
                if (view != null) add.isEnabled = true
            }
        }
    }

    private var newFolder: Button? = null

    /** Devolve a pasta aberta para quem pediu (a tela confere se serve). */
    private fun pickCurrent() {
        val p = paths.lastOrNull() ?: return
        val act = activity ?: return
        act.setResult(android.app.Activity.RESULT_OK, android.content.Intent().putExtra(FolderPickActivity.EXTRA_PATH, p))
        act.finish()
    }

    private fun askNewFolder() {
        val dir = paths.lastOrNull() ?: return
        val ctx = requireContext()
        val input = android.widget.EditText(ctx).apply {
            setSingleLine()
            setHint(R.string.new_folder)
        }
        val pad = (20 * resources.displayMetrics.density).toInt()
        val box = android.widget.FrameLayout(ctx).apply {
            setPadding(pad, pad / 2, pad, 0)
            addView(input)
        }
        androidx.appcompat.app.AlertDialog.Builder(ctx)
            .setTitle(R.string.new_folder)
            .setView(box)
            .setPositiveButton(R.string.ok) { _, _ ->
                val name = input.text.toString().trim()
                if (name.isEmpty() || name == "." || name == ".." || name.any { it in "/\\:*?\"<>|" }) {
                    Toast.makeText(ctx, R.string.offline_dest_bad_name, Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val f = File(dir, name)
                Bg.run({ f.isDirectory || f.mkdirs() }) { res ->
                    if (res.getOrNull() != true) {
                        Toast.makeText(ctx.applicationContext, R.string.offline_dest_cant_write, Toast.LENGTH_SHORT).show()
                    } else if (view != null) {
                        enter(f.absolutePath, name)
                    }
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private class Entry(val path: String, val name: String, val icon: Int)

    private class PickAdapter(private val onClick: (String, String) -> Unit) : RecyclerView.Adapter<PickAdapter.VH>() {
        private var items: List<Entry> = emptyList()

        @android.annotation.SuppressLint("NotifyDataSetChanged")
        fun set(v: List<Entry>) {
            items = v
            notifyDataSetChanged()
        }

        override fun getItemCount() = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_root, parent, false)
            val h = VH(v)
            v.setOnClickListener {
                val p = h.bindingAdapterPosition
                if (p != RecyclerView.NO_POSITION) onClick(items[p].path, items[p].name)
            }
            h.meta.visibility = View.GONE
            return h
        }

        override fun onBindViewHolder(h: VH, position: Int) {
            val e = items[position]
            h.icon.setImageResource(e.icon)
            h.name.text = e.name
        }

        class VH(v: View) : RecyclerView.ViewHolder(v) {
            val icon: ImageView = v.findViewById(R.id.icon)
            val name: TextView = v.findViewById(R.id.name)
            val meta: TextView = v.findViewById(R.id.meta)
        }
    }

    companion object {
        private const val S_PATHS = "paths"
        private const val S_NAMES = "names"
        private const val ARG_PICK = "pick"

        /** Modo "escolher uma pasta" ([FolderPickActivity]). */
        fun forPick() = LocalPickerFragment().apply { arguments = Bundle().apply { putBoolean(ARG_PICK, true) } }
    }
}
