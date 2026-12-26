package app.index.files.ui.video.cast

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import app.index.files.R

/**
 * "Projetar na TV": uma lista só com os Chromecasts (Google Cast) e as TVs DLNA achados na rede,
 * atualizada enquanto procura. Tocar num aparelho chama [onPick].
 */
object CastPicker {

    fun show(ctx: Context, onPick: (CastDevice) -> Unit) {
        val d = ctx.resources.displayMetrics.density
        var cast: List<CastDevice> = emptyList()
        var dlna: List<CastDevice> = emptyList()
        val items = ArrayList<CastDevice>()
        val castOn = GoogleCast.context(ctx) != null

        val status = TextView(ctx).apply {
            setText(R.string.cast_searching)
            setPadding((24 * d).toInt(), (8 * d).toInt(), (24 * d).toInt(), (8 * d).toInt())
        }
        val spinner = ProgressBar(ctx).apply { isIndeterminate = true }
        val head = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding((16 * d).toInt(), 0, (16 * d).toInt(), 0)
            addView(spinner, LinearLayout.LayoutParams((24 * d).toInt(), (24 * d).toInt()))
            addView(status, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        val adapter = object : ArrayAdapter<CastDevice>(ctx, android.R.layout.simple_list_item_2, android.R.id.text1, items) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val v = super.getView(position, convertView, parent)
                val dev = items[position]
                v.findViewById<TextView>(android.R.id.text1).text = dev.name
                v.findViewById<TextView>(android.R.id.text2).setText(
                    if (dev.id.startsWith("cast:")) R.string.cast_kind_cast else R.string.cast_kind_dlna,
                )
                return v
            }
        }
        val list = ListView(ctx).apply { this.adapter = adapter }
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, (8 * d).toInt(), 0, 0)
            addView(head)
            addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        fun refresh() {
            items.clear()
            items.addAll(cast)
            // Uma TV com Chromecast integrado também responde no DLNA: fica só a do Cast.
            val castNames = cast.map { it.name.lowercase() }.toSet()
            items.addAll(dlna.filter { it.name.lowercase() !in castNames })
            adapter.notifyDataSetChanged()
        }
        val castScan = GoogleCast.scan(ctx) { cast = it; refresh() }
        var dlnaScan = Dlna.scan(ctx) { dlna = it; refresh() }
        val dialog = AlertDialog.Builder(ctx)
            .setTitle(R.string.cast_title)
            .setView(box)
            .setNegativeButton(R.string.cancel, null)
            .setNeutralButton(R.string.cast_search_again, null)
            .create()
        val endSearch = Runnable {
            spinner.visibility = View.GONE
            status.setText(if (items.isEmpty()) (if (castOn) R.string.cast_none else R.string.cast_none_no_gms) else R.string.cast_pick)
        }
        dialog.setOnShowListener {
            box.postDelayed(endSearch, 9000)
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                dlnaScan.stop()
                spinner.visibility = View.VISIBLE
                status.setText(R.string.cast_searching)
                dlnaScan = Dlna.scan(ctx) { dlna = it; refresh() }
                box.removeCallbacks(endSearch)
                box.postDelayed(endSearch, 9000)
            }
        }
        list.setOnItemClickListener { _, _, pos, _ ->
            val dev = items.getOrNull(pos) ?: return@setOnItemClickListener
            dialog.dismiss()
            onPick(dev)
        }
        dialog.setOnDismissListener {
            box.removeCallbacks(endSearch)
            castScan?.stop()
            dlnaScan.stop()
        }
        dialog.show()
    }
}
