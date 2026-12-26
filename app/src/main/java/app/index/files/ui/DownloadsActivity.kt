package app.index.files.ui

import app.index.files.security.Vault
import android.content.Context
import android.text.format.Formatter
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.PopupMenu
import androidx.recyclerview.widget.RecyclerView
import app.index.files.Bg
import app.index.files.R
import app.index.files.data.dl.Downloads
import app.index.files.data.dl.Transfers
import app.index.files.data.drive.DriveOffline

/**
 * Parte de cima do gerenciador de downloads: o que o próprio Index baixa ou envia.
 * Velocidade total (baixando e enviando), as pastas mantidas offline do Drive (com pausar,
 * retomar e o estado parcial) e o cache em andamento (miniaturas, capas, streaming), que some
 * da lista ao terminar.
 */
class DownloadsActivity(private val ctx: Context) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private sealed class Row(val id: Long) {
        class Header(val down: Long, val up: Long) : Row(1)
        class Pin(val pin: DriveOffline.Pin, val stats: DriveOffline.PinStats?, val entry: Transfers.Entry?) : Row(1000L + (pin.id.hashCode().toLong() and 0xffffffL))
        class Item(val t: Transfers.Entry) : Row(10_000_000L + t.key)
    }

    private var rows: List<Row> = emptyList()
    private var pins: List<DriveOffline.Pin> = emptyList()
    private var stats: Map<String, DriveOffline.PinStats> = emptyMap()

    /** Há algo para mostrar (o aviso de lista vazia depende disso). */
    val isEmpty get() = rows.isEmpty()

    init {
        setHasStableIds(true)
    }

    private fun dp(v: Int) = (v * ctx.resources.displayMetrics.density).toInt()
    private fun f(b: Long) = Formatter.formatShortFileSize(ctx, b.coerceAtLeast(0))

    /** Pastas offline e o andamento delas (do banco). Fora da main thread. */
    fun loadPins(app: Context): Pair<List<DriveOffline.Pin>, Map<String, DriveOffline.PinStats>> {
        // Pastas bloqueadas só aparecem com a seção delas aberta (depois da autenticação).
        val v = Vault
        return DriveOffline.pins(app).filter { !it.isLocked || v.gateIsOpen() || v.isOpen(it.vault) } to DriveOffline.pinStats(app)
    }

    /** Nome da marcação; a de pasta bloqueada não guarda nome: o da pasta protegida, se for ela mesma. */
    private fun title(p: DriveOffline.Pin): String {
        if (!p.isLocked) return p.name
        val e = Vault.entry(ctx, p.vault)
        return if (e != null && e.folderId == p.id) e.name else ctx.getString(R.string.dl_offline_locked_title)
    }

    fun setPins(p: Pair<List<DriveOffline.Pin>, Map<String, DriveOffline.PinStats>>) {
        pins = p.first
        stats = p.second
        rebuild()
    }

    /** Recalcula as linhas com o estado ao vivo (a cada segundo enquanto houver atividade). */
    @android.annotation.SuppressLint("NotifyDataSetChanged")
    fun rebuild() {
        val live = Transfers.all()
        val out = ArrayList<Row>()
        val (tDown, tUp) = Transfers.speeds()
        val (_, _, dlDown) = Downloads.totals()
        val down = tDown + dlDown
        val up = tUp + Downloads.upTotal()
        val cache = live.filter { it.kind != Transfers.OFFLINE }
        if (pins.isNotEmpty() || cache.isNotEmpty() || Downloads.activeCount > 0) out.add(Row.Header(down, up))
        for (p in pins) out.add(Row.Pin(p, stats[p.id], live.firstOrNull { it.kind == Transfers.OFFLINE && it.tag == p.id }))
        for (t in cache) out.add(Row.Item(t))
        rows = out
        notifyDataSetChanged()
    }

    override fun getItemCount() = rows.size
    override fun getItemId(position: Int) = rows[position].id
    override fun getItemViewType(position: Int) = if (rows[position] is Row.Header) 0 else 1

    private class HeaderHolder(val text: TextView) : RecyclerView.ViewHolder(text)

    private inner class RowHolder(root: LinearLayout) : RecyclerView.ViewHolder(root) {
        val title: TextView
        val status: TextView
        val bar: ProgressBar
        val action: ImageButton
        val more: ImageButton

        init {
            root.orientation = LinearLayout.HORIZONTAL
            root.gravity = Gravity.CENTER_VERTICAL
            root.setPadding(dp(16), dp(10), dp(4), dp(10))
            root.layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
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
                maxLines = 3
            }
            col.addView(title)
            col.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(10)).apply { topMargin = dp(4) })
            col.addView(status)
            root.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            val tv = TypedValue()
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

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder =
        if (viewType == 0) {
            HeaderHolder(TextView(ctx).apply {
                setTextAppearance(R.style.TextAppearance_Index_Secondary)
                setPadding(dp(16), dp(12), dp(16), dp(4))
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            })
        } else {
            RowHolder(LinearLayout(ctx))
        }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val r = rows[position]) {
            is Row.Header -> (holder as HeaderHolder).text.text = ctx.getString(R.string.dl_speed_total, f(r.down), f(r.up))
            is Row.Pin -> bindPin(holder as RowHolder, r)
            is Row.Item -> bindItem(holder as RowHolder, r.t)
        }
    }

    private fun bindPin(h: RowHolder, r: Row.Pin) {
        val p = r.pin
        val s = r.stats
        val paused = DriveOffline.isPaused(ctx, p.id)
        val running = DriveOffline.status.running
        val e = r.entry
        // Entre um arquivo e outro (arquivos pequenos baixam em instantes) segue "baixando".
        val active = e != null || (running && Transfers.tagActive(p.id))
        h.title.text = title(p)
        val files = s?.files ?: 0
        val have = s?.have ?: 0
        val bytes = s?.bytes ?: 0L
        val haveBytes = (s?.haveBytes ?: 0L) + (e?.done ?: 0L)
        val kind = ctx.getString(if (p.isLocked) R.string.dl_offline_folder_locked else if (p.sendsUp) R.string.dl_offline_folder_sync else if (p.isPublic) R.string.dl_offline_folder_public else if (p.isDir) R.string.dl_offline_folder else R.string.dl_offline_file)
        val count = ctx.resources.getQuantityString(R.plurals.dl_offline_files, files, have, files)
        val sizes = if (bytes > 0) ctx.getString(R.string.dl_of, f(haveBytes), f(bytes)) else f(haveBytes)
        val complete = s != null && files > 0 && have >= files
        h.status.text = kind + " · " + when {
            active -> ctx.getString(R.string.dl_offline_running, count, sizes, f(Transfers.tagSpeed(p.id)))
            paused -> ctx.getString(R.string.dl_offline_paused, count, sizes)
            s == null && running -> ctx.getString(R.string.offline_notif_checking)
            s == null -> ctx.getString(R.string.dl_offline_waiting)
            files == 0 -> ctx.getString(R.string.dl_offline_empty)
            complete -> ctx.getString(R.string.dl_offline_complete, count, f(bytes.coerceAtLeast(haveBytes)))
            running -> ctx.getString(R.string.dl_offline_queued, count, sizes)
            else -> ctx.getString(R.string.dl_offline_partial, count, sizes)
        }
        h.bar.visibility = if (complete && e == null) View.GONE else View.VISIBLE
        h.bar.isIndeterminate = s == null && running && !paused
        h.bar.progress = when {
            bytes > 0 -> (haveBytes * 1000 / bytes).toInt().coerceIn(0, 1000)
            files > 0 -> have * 1000 / files
            else -> 0
        }
        h.action.visibility = View.VISIBLE
        when {
            paused -> {
                h.action.setImageResource(R.drawable.ic_play)
                h.action.contentDescription = ctx.getString(R.string.dl_resume)
                h.action.setOnClickListener { DriveOffline.resume(ctx, p.id) }
            }
            complete -> {
                h.action.setImageResource(R.drawable.ic_refresh)
                h.action.contentDescription = ctx.getString(R.string.dl_offline_sync)
                h.action.setOnClickListener { syncNow() }
            }
            else -> {
                h.action.setImageResource(R.drawable.ic_pause)
                h.action.contentDescription = ctx.getString(R.string.dl_pause)
                h.action.setOnClickListener { DriveOffline.pause(ctx, p.id) }
            }
        }
        h.more.visibility = View.VISIBLE
        h.more.setOnClickListener { pinMenu(it, p, paused) }
        h.itemView.setOnClickListener { pinMenu(h.more, p, paused) }
    }

    private fun syncNow() {
        val net = DriveOffline.network(ctx)
        if (net == DriveOffline.RESULT_OK) {
            DriveOffline.sync(ctx)
        } else {
            android.widget.Toast.makeText(
                ctx, if (net == DriveOffline.RESULT_WAIT_WIFI) R.string.offline_wait_wifi else R.string.dl_offline_no_network,
                android.widget.Toast.LENGTH_SHORT,
            ).show()
        }
    }

    private fun pinMenu(anchor: View, p: DriveOffline.Pin, paused: Boolean) {
        val pm = PopupMenu(ctx, anchor)
        pm.menu.add(0, 1, 0, if (paused) R.string.dl_resume else R.string.dl_pause)
        pm.menu.add(0, 2, 1, R.string.dl_offline_sync)
        if (p.isDir && !p.isLocked && ctx is androidx.fragment.app.FragmentActivity) pm.menu.add(0, 4, 2, R.string.dl_offline_where)
        pm.menu.add(0, 3, 3, R.string.dl_offline_unpin)
        pm.setOnMenuItemClickListener {
            when (it.itemId) {
                1 -> if (paused) DriveOffline.resume(ctx, p.id) else DriveOffline.pause(ctx, p.id)
                2 -> {
                    if (paused) DriveOffline.resume(ctx, p.id) else syncNow()
                }
                4 -> OfflineDest.change(ctx as androidx.fragment.app.FragmentActivity, p.id)
                3 -> AlertDialog.Builder(ctx)
                    .setMessage(ctx.getString(R.string.dl_offline_unpin_confirm, title(p)))
                    .setPositiveButton(R.string.dl_offline_unpin) { _, _ ->
                        val app = ctx.applicationContext
                        Bg.run({ DriveOffline.unpin(app, listOf(p.id)) }) {}
                    }
                    .setNegativeButton(R.string.cancel, null)
                    .show()
            }
            true
        }
        pm.show()
    }

    private fun bindItem(h: RowHolder, t: Transfers.Entry) {
        val label = ctx.getString(
            when (t.kind) {
                Transfers.THUMB -> R.string.dl_cache_thumb
                Transfers.COVER -> R.string.dl_cache_cover
                Transfers.OPEN -> R.string.dl_cache_open
                Transfers.STREAM -> R.string.dl_cache_stream
                else -> R.string.dl_upload_drive
            },
        )
        h.title.text = t.name.ifEmpty { label }
        val sizes = if (t.size > 0) ctx.getString(R.string.dl_of, f(t.done), f(t.size)) else f(t.done)
        val speed = ctx.getString(if (t.isUpload) R.string.dl_speed_up else R.string.dl_speed_down, f(t.speed))
        val tag = if (t.isCache) ctx.getString(R.string.dl_cache_tag, label) else label
        h.status.text = "$tag · $sizes · $speed"
        h.bar.visibility = View.VISIBLE
        h.bar.isIndeterminate = t.size <= 0
        if (t.size > 0) h.bar.progress = (t.done * 1000 / t.size).toInt().coerceIn(0, 1000)
        h.action.visibility = View.INVISIBLE
        h.more.visibility = View.GONE
        h.itemView.setOnClickListener(null)
        h.itemView.isClickable = false
    }
}
