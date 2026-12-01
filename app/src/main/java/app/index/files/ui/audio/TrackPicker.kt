package app.index.files.ui.audio

import android.app.Dialog
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.FragmentActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.index.files.Bg
import app.index.files.R
import app.index.files.data.music.MTrack
import app.index.files.data.music.MusicIndex
import app.index.files.data.music.MusicSort
import app.index.files.data.music.MusicStore
import java.text.Normalizer

/**
 * Escolher várias músicas do Index Music de uma vez para uma playlist: busca (sem acento),
 * "marcar todas" das encontradas, toque marca uma, toque longo marca do último toque até ali.
 * As que já estão na playlist aparecem marcadas e apagadas.
 */
object TrackPicker {

    private const val WHITE = 0xFFFFFFFF.toInt()
    private const val SUB = 0xFFB3B3B3.toInt()
    private const val ACCENT = 0xFFFFC107.toInt()
    private const val BG = 0xFF121212.toInt()

    private class Item(val t: MTrack, val hay: String, val inList: Boolean)

    fun show(act: FragmentActivity, playlistId: Long, playlistName: String, done: () -> Unit = {}) {
        val app = act.applicationContext
        Bg.run({
            val have = MusicStore(app).tracks(playlistId).map { it.second.key }.toHashSet()
            MusicIndex(app).allTracks().map { t ->
                Item(t, norm(listOf(t.title, t.artist, t.album, t.albumArtist, t.genre, t.name).joinToString(" ")), t.key in have)
            }
        }) { res ->
            if (act.isFinishing) return@run
            val all = res.getOrNull().orEmpty()
            if (all.isEmpty()) {
                Toast.makeText(app, R.string.picker_no_tracks, Toast.LENGTH_LONG).show()
                done()
                return@run
            }
            open(act, playlistId, playlistName, all, done)
        }
    }

    private fun open(act: FragmentActivity, playlistId: Long, playlistName: String, all: List<Item>, done: () -> Unit) {
        val app = act.applicationContext
        val d = act.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val dialog = Dialog(act, android.R.style.Theme_DeviceDefault_NoActionBar)
        val picked = LinkedHashSet<String>()
        var sort = MusicSort.get(act, "picker", MusicSort.ADDED)
        var base: List<Item> = MusicSort.sort(all, sort) { it.t }
        var shown: List<Item> = base
        var query: List<String> = emptyList()
        var anchor = -1
        var applyFilter: () -> Unit = {}

        val root = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(BG)
        }
        // Barra de cima: fechar, título e contador.
        val bar = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(8), dp(16), dp(4))
        }
        bar.addView(ImageButton(act).apply {
            setImageResource(R.drawable.ic_close)
            setColorFilter(WHITE)
            background = null
            contentDescription = act.getString(R.string.cancel)
            setOnClickListener { dialog.dismiss() }
        }, LinearLayout.LayoutParams(dp(48), dp(48)))
        val titles = LinearLayout(act).apply { orientation = LinearLayout.VERTICAL }
        titles.addView(TextView(act).apply {
            text = act.getString(R.string.picker_title, playlistName)
            setTextColor(WHITE)
            textSize = 18f
            paint.isFakeBoldText = true
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        val count = TextView(act).apply {
            setTextColor(SUB)
            textSize = 13f
        }
        titles.addView(count)
        bar.addView(titles, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val sortBtn = ImageButton(act).apply {
            setImageResource(R.drawable.ic_sort)
            setColorFilter(WHITE)
            background = null
            contentDescription = act.getString(R.string.sort_by)
        }
        bar.addView(sortBtn, LinearLayout.LayoutParams(dp(48), dp(48)))
        root.addView(bar)
        // Sem isto o título fica debaixo da barra do relógio (tela de ponta a ponta).
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, ins ->
            val b = ins.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(b.left, b.top, b.right, b.bottom)
            WindowInsetsCompat.CONSUMED
        }
        val sortLabel = TextView(act).apply {
            setTextColor(SUB)
            textSize = 13f
            setPadding(dp(16), dp(2), dp(16), dp(2))
        }

        val input = EditText(act).apply {
            hint = act.getString(R.string.picker_search)
            setHintTextColor(0xFF8A8A8A.toInt())
            setTextColor(WHITE)
            textSize = 16f
            isSingleLine = true
            background = GradientDrawable().apply { setColor(0xFF2A2A2A.toInt()); cornerRadius = dp(8).toFloat() }
            setPadding(dp(14), dp(10), dp(14), dp(10))
        }
        root.addView(FrameLayout(act).apply {
            setPadding(dp(16), dp(4), dp(16), dp(4))
            addView(input)
        })

        // "Marcar todas" das que aparecem (depois da busca, marca só as encontradas).
        val allRow = TextView(act).apply {
            setTextColor(ACCENT)
            textSize = 14f
            paint.isFakeBoldText = true
            setPadding(dp(16), dp(10), dp(16), dp(10))
        }
        val tools = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        tools.addView(allRow, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        tools.addView(sortLabel)
        root.addView(tools)

        val rv = RecyclerView(act).apply {
            layoutManager = LinearLayoutManager(act)
            clipToPadding = false
            setPadding(0, 0, 0, dp(8))
        }
        root.addView(rv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        val addBtn = TextView(act).apply {
            gravity = Gravity.CENTER
            textSize = 16f
            paint.isFakeBoldText = true
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        root.addView(FrameLayout(act).apply {
            setPadding(dp(16), dp(8), dp(16), dp(16))
            addView(addBtn)
        })

        fun selectable(it: Item) = !it.inList
        fun refreshCounts() {
            val n = picked.size
            count.text = act.resources.getQuantityString(R.plurals.picker_selected, n, n)
            val free = shown.filter(::selectable)
            val allOn = free.isNotEmpty() && free.all { it.t.key in picked }
            allRow.text = act.getString(if (allOn) R.string.picker_none else R.string.picker_all, free.size)
            allRow.alpha = if (free.isEmpty()) 0.4f else 1f
            addBtn.text = if (n == 0) act.getString(R.string.picker_pick_some) else act.resources.getQuantityString(R.plurals.picker_add, n, n)
            addBtn.setTextColor(if (n == 0) SUB else 0xFF000000.toInt())
            addBtn.background = GradientDrawable().apply {
                setColor(if (n == 0) 0xFF2A2A2A.toInt() else ACCENT)
                cornerRadius = dp(24).toFloat()
            }
        }

        class Holder(v: View, val check: ImageView, val title: TextView, val sub: TextView) : RecyclerView.ViewHolder(v)
        val adapter = object : RecyclerView.Adapter<Holder>() {
            override fun getItemCount() = shown.size
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
                val row = LinearLayout(act).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = dp(60)
                    setPadding(dp(16), dp(6), dp(16), dp(6))
                    layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    val tv = android.util.TypedValue()
                    act.theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)
                    setBackgroundResource(tv.resourceId)
                }
                val check = ImageView(act).apply { setPadding(dp(3), dp(3), dp(3), dp(3)) }
                row.addView(check, LinearLayout.LayoutParams(dp(26), dp(26)))
                val texts = LinearLayout(act).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(16), 0, 0, 0)
                }
                val title = TextView(act).apply {
                    setTextColor(WHITE)
                    textSize = 15f
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
                val sub = TextView(act).apply {
                    setTextColor(SUB)
                    textSize = 13f
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
                texts.addView(title)
                texts.addView(sub)
                row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                return Holder(row, check, title, sub)
            }

            override fun onBindViewHolder(h: Holder, position: Int) {
                val it = shown[position]
                val on = it.inList || it.t.key in picked
                h.title.text = it.t.title.ifEmpty { it.t.name }
                val parts = listOf(it.t.artist, it.t.album).filter { s -> s.isNotEmpty() }
                h.sub.text = if (it.inList) act.getString(R.string.picker_in_list) else parts.joinToString(" · ")
                h.itemView.alpha = if (it.inList) 0.45f else 1f
                h.check.setImageResource(if (on) R.drawable.ic_check else 0)
                h.check.setColorFilter(0xFF000000.toInt())
                h.check.background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    if (on) setColor(ACCENT) else { setColor(0); setStroke(dp(2), SUB) }
                }
                h.itemView.setOnClickListener {
                    val p = h.bindingAdapterPosition
                    if (p < 0 || !selectable(shown[p])) return@setOnClickListener
                    val k = shown[p].t.key
                    if (!picked.remove(k)) picked.add(k)
                    anchor = p
                    notifyItemChanged(p)
                    refreshCounts()
                }
                // Toque longo: marca tudo entre o último toque e aqui (ou só esta, sem toque antes).
                h.itemView.setOnLongClickListener {
                    val p = h.bindingAdapterPosition
                    if (p < 0) return@setOnLongClickListener true
                    val from = if (anchor in shown.indices) minOf(anchor, p) else p
                    val to = if (anchor in shown.indices) maxOf(anchor, p) else p
                    for (i in from..to) if (selectable(shown[i])) picked.add(shown[i].t.key)
                    anchor = p
                    notifyItemRangeChanged(from, to - from + 1)
                    refreshCounts()
                    Toast.makeText(app, act.resources.getQuantityString(R.plurals.picker_selected, picked.size, picked.size), Toast.LENGTH_SHORT).show()
                    true
                }
            }
        }
        rv.adapter = adapter
        applyFilter = {
            shown = if (query.isEmpty()) base else base.filter { i -> query.all { w -> i.hay.contains(w) } }
            anchor = -1
            adapter.notifyDataSetChanged()
            refreshCounts()
        }

        allRow.setOnClickListener {
            val free = shown.filter(::selectable)
            if (free.isEmpty()) return@setOnClickListener
            if (free.all { it.t.key in picked }) free.forEach { picked.remove(it.t.key) } else free.forEach { picked.add(it.t.key) }
            adapter.notifyDataSetChanged()
            refreshCounts()
        }
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                query = norm(s?.toString().orEmpty()).split(' ').filter { it.isNotEmpty() }
                applyFilter()
            }
        })
        sortLabel.text = act.getString(MusicSort.label(sort))
        val pickSort = View.OnClickListener { v ->
            val pm = androidx.appcompat.widget.PopupMenu(act, v)
            MusicSort.LIBRARY.forEachIndexed { i, m -> pm.menu.add(0, m, i, MusicSort.label(m)).isCheckable = true }
            pm.menu.setGroupCheckable(0, true, true)
            pm.menu.findItem(sort)?.isChecked = true
            pm.setOnMenuItemClickListener { mi ->
                sort = mi.itemId
                MusicSort.set(act, "picker", sort)
                sortLabel.text = act.getString(MusicSort.label(sort))
                base = MusicSort.sort(all, sort) { it.t }
                applyFilter()
                rv.scrollToPosition(0)
                true
            }
            pm.show()
        }
        sortBtn.setOnClickListener(pickSort)
        sortLabel.setOnClickListener(pickSort)
        addBtn.setOnClickListener {
            if (picked.isEmpty()) return@setOnClickListener
            val tracks = all.filter { it.t.key in picked }.map { it.t.track() }
            dialog.dismiss()
            Bg.run({ MusicStore(app).addTracks(playlistId, tracks) }) { r ->
                val n = r.getOrNull() ?: 0
                Toast.makeText(app, app.resources.getQuantityString(R.plurals.audio_added_to, n, n, playlistName), Toast.LENGTH_SHORT).show()
                done()
            }
        }
        refreshCounts()
        dialog.setContentView(root)
        dialog.window?.apply {
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(BG))
            setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN)
            androidx.core.view.WindowCompat.setDecorFitsSystemWindows(this, false)
        }
        dialog.show()
    }

    private fun norm(s: String): String =
        Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")
}
