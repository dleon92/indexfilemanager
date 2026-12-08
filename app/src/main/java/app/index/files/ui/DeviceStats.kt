package app.index.files.ui

import android.app.ActivityManager
import android.app.usage.StorageStatsManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Typeface
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.os.storage.StorageManager
import android.provider.Settings
import android.text.format.Formatter
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import app.index.files.R
import app.index.files.data.Root

/**
 * Painel "Este aparelho" no topo da tela inicial: armazenamento por volume, memória, bateria e
 * um resumo das pastas liberadas. É o que diferencia a tela inicial de "Gerenciar pastas".
 * Só números do sistema: nenhum nome de arquivo aparece aqui.
 */
object DeviceStats {

    class Volume(val label: String, val used: Long, val total: Long)

    class Snapshot(
        val device: String,
        val volumes: List<Volume>,
        val ramUsed: Long,
        val ramTotal: Long,
        val battery: Int,
        val charging: Boolean,
        val tempC: Float,
        val folders: Int,
        val items: Int,
    )

    /** Coleta tudo (chamar fora da main: StatFs e StorageStatsManager podem demorar). */
    fun collect(ctx: Context, roots: List<Root>): Snapshot {
        val sm = ctx.getSystemService(StorageManager::class.java)
        val vols = ArrayList<Volume>()
        // Interno: StorageStatsManager dá o total "de caixa" (128 GB) em vez da partição de dados.
        runCatching {
            val ssm = ctx.getSystemService(StorageStatsManager::class.java)
            val total = ssm.getTotalBytes(StorageManager.UUID_DEFAULT)
            val free = ssm.getFreeBytes(StorageManager.UUID_DEFAULT)
            vols += Volume(ctx.getString(R.string.stats_internal), total - free, total)
        }.onFailure {
            val st = StatFs(Environment.getDataDirectory().path)
            vols += Volume(ctx.getString(R.string.stats_internal), st.totalBytes - st.availableBytes, st.totalBytes)
        }
        // Cartão SD / USB (o caminho do volume só é público no Android 11+).
        if (Build.VERSION.SDK_INT >= 30) {
            for (v in sm.storageVolumes) {
                if (v.isPrimary || v.state != Environment.MEDIA_MOUNTED) continue
                val dir = v.directory ?: continue
                runCatching {
                    val st = StatFs(dir.path)
                    if (st.totalBytes > 0) vols += Volume(v.getDescription(ctx), st.totalBytes - st.availableBytes, st.totalBytes)
                }
            }
        }

        val am = ctx.getSystemService(ActivityManager::class.java)
        val mi = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }

        val bat = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = bat?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = bat?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val status = bat?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val temp = bat?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE) ?: Int.MIN_VALUE

        val real = roots.filter { !it.isRecent }
        val device = runCatching { Settings.Global.getString(ctx.contentResolver, Settings.Global.DEVICE_NAME) }.getOrNull()
            ?.takeIf { it.isNotBlank() } ?: "${Build.MANUFACTURER.replaceFirstChar { it.uppercase() }} ${Build.MODEL}"
        return Snapshot(
            device = device,
            volumes = vols,
            ramUsed = mi.totalMem - mi.availMem,
            ramTotal = mi.totalMem,
            battery = if (level >= 0 && scale > 0) level * 100 / scale else -1,
            charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL,
            tempC = if (temp == Int.MIN_VALUE) Float.NaN else temp / 10f,
            folders = real.size,
            items = real.sumOf { maxOf(it.itemCount, 0) },
        )
    }

    /** Cabeçalho da lista da tela inicial (um único item). */
    class Adapter(private val onAdd: () -> Unit, private val onVault: () -> Unit) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        var snapshot: Snapshot? = null
            set(v) { field = v; notifyItemChanged(0) }

        /** Cartão "Pastas bloqueadas": só aparece depois do gesto secreto (3 arrastos para cima). */
        var showVault = false
            set(v) { if (field != v) { field = v; notifyItemChanged(0) } }

        /** Texto abaixo do painel (dica do painel lateral ou "nenhuma pasta"); null = nada. */
        var message: Int? = null
            set(v) { if (field != v) { field = v; notifyItemChanged(0) } }

        override fun getItemCount() = 1
        override fun getItemViewType(position: Int) = 0x57A7

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val v = LinearLayout(parent.context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            }
            return object : RecyclerView.ViewHolder(v) {}
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val root = holder.itemView as LinearLayout
            root.removeAllViews()
            build(root, snapshot, message, onAdd, if (showVault) onVault else null)
        }
    }

    private fun build(root: LinearLayout, s: Snapshot?, message: Int?, onAdd: () -> Unit, onVault: (() -> Unit)?) {
        val ctx = root.context
        val d = ctx.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val accent = ModuleSettings.attr(ctx, R.attr.idxAccent, 0xFFFFC107.toInt())
        val surface = ModuleSettings.attr(ctx, R.attr.idxSurface, 0xFF2A2740.toInt())
        val text = ModuleSettings.attr(ctx, R.attr.idxText, 0xFFFFFFFF.toInt())
        val secondary = ModuleSettings.attr(ctx, R.attr.idxTextSecondary, 0xFFAAAAAA.toInt())
        val warning = ModuleSettings.attr(ctx, R.attr.idxWarning, 0xFFFF7043.toInt())
        fun size(b: Long) = Formatter.formatShortFileSize(ctx, b)
        fun label(t: String, sz: Float, color: Int, bold: Boolean = false) = TextView(ctx).apply {
            this.text = t
            textSize = sz
            setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
        }
        fun bar(frac: Float, color: Int) = ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            progress = (frac.coerceIn(0f, 1f) * 1000).toInt()
            val track = GradientDrawable().apply { cornerRadius = dp(4).toFloat(); setColor((secondary and 0x00FFFFFF) or 0x33000000) }
            val fill = ClipDrawable(GradientDrawable().apply { cornerRadius = dp(4).toFloat(); setColor(color) }, Gravity.START, ClipDrawable.HORIZONTAL)
            progressDrawable = LayerDrawable(arrayOf(track, fill)).apply {
                setId(0, android.R.id.background); setId(1, android.R.id.progress)
            }
        }

        // Faixa de título, em âmbar: marca visual da tela inicial.
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(16))
            background = GradientDrawable().apply {
                cornerRadius = dp(18).toFloat()
                setColor(surface)
                setStroke(dp(1), (accent and 0x00FFFFFF) or 0x55000000)
            }
        }
        root.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            setMargins(dp(12), dp(12), dp(12), dp(8))
        })
        card.addView(label(ctx.getString(R.string.stats_title).uppercase(), 12f, accent, true).apply { letterSpacing = 0.08f })
        if (s == null) {
            card.addView(label(ctx.getString(R.string.stats_loading), 14f, secondary).apply { setPadding(0, dp(6), 0, 0) })
        } else {
            card.addView(label(s.device, 20f, text, true).apply { setPadding(0, dp(2), 0, dp(10)) })

            for (v in s.volumes) {
                val frac = if (v.total > 0) v.used.toFloat() / v.total else 0f
                val head = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.BOTTOM }
                head.addView(label(v.label, 14f, text, true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                head.addView(label(ctx.getString(R.string.stats_used_of, size(v.used), size(v.total)), 13f, secondary))
                card.addView(head)
                card.addView(bar(frac, if (frac > 0.9f) warning else accent), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(8)).apply {
                    topMargin = dp(6)
                })
                card.addView(label(ctx.getString(R.string.stats_free, size(v.total - v.used)), 12f, secondary).apply {
                    setPadding(0, dp(4), 0, dp(10))
                })
            }

            // Três blocos lado a lado: memória, bateria, pastas.
            val tiles = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            fun tile(title: Int, big: String, small: String, frac: Float?, color: Int) {
                val t = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(12), dp(10), dp(12), dp(10))
                    background = GradientDrawable().apply {
                        cornerRadius = dp(12).toFloat()
                        setColor((secondary and 0x00FFFFFF) or 0x1A000000)
                    }
                }
                t.addView(label(ctx.getString(title), 12f, secondary))
                t.addView(label(big, 18f, text, true).apply { setPadding(0, dp(2), 0, 0) })
                t.addView(label(small, 12f, secondary).apply { maxLines = 1 })
                if (frac != null) t.addView(bar(frac, color), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(4)).apply { topMargin = dp(6) })
                tiles.addView(t, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                    if (tiles.childCount > 0) marginStart = dp(8)
                })
            }
            val ramFrac = if (s.ramTotal > 0) s.ramUsed.toFloat() / s.ramTotal else 0f
            tile(R.string.stats_ram, "${(ramFrac * 100).toInt()}%", ctx.getString(R.string.stats_used_of, size(s.ramUsed), size(s.ramTotal)), ramFrac, accent)
            if (s.battery >= 0) {
                val sub = buildString {
                    append(ctx.getString(if (s.charging) R.string.stats_charging else R.string.stats_on_battery))
                    if (!s.tempC.isNaN()) append(" · %.0f °C".format(s.tempC))
                }
                tile(R.string.stats_battery, "${s.battery}%", sub, s.battery / 100f, if (s.battery <= 15 && !s.charging) warning else accent)
            }
            val items = ctx.resources.getQuantityString(R.plurals.item_count, s.items, s.items)
            tile(R.string.stats_folders, s.folders.toString(), items, null, accent)
            card.addView(tiles)
        }

        // Atalho das pastas bloqueadas: escondido até o gesto secreto.
        if (onVault != null) addVaultCard(root, onVault, surface, accent, text, secondary)

        if (message != null) {
            root.addView(label(ctx.getString(message), 14f, secondary).apply {
                gravity = Gravity.CENTER
                setPadding(dp(32), dp(24), dp(32), dp(4))
            })
            if (message == R.string.home_empty) {
                root.addView(Button(ctx, null, 0, androidx.appcompat.R.style.Widget_AppCompat_Button_Borderless_Colored).apply {
                    setText(R.string.add_folder)
                    setOnClickListener { onAdd() }
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                })
            }
        } else {
            root.addView(label(ctx.getString(R.string.stats_my_folders).uppercase(), 12f, secondary, true).apply {
                letterSpacing = 0.08f
                setPadding(dp(20), dp(10), dp(20), dp(2))
            })
        }
        root.visibility = View.VISIBLE
    }

    private fun addVaultCard(root: LinearLayout, onVault: () -> Unit, surface: Int, accent: Int, text: Int, secondary: Int) {
        val ctx = root.context
        val d = ctx.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        fun label(t: String, sz: Float, color: Int, bold: Boolean = false) = TextView(ctx).apply {
            this.text = t
            textSize = sz
            setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
        }
        val vault = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(12), dp(12), dp(12))
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(surface)
            }
            foreground = ctx.obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground)).run {
                getDrawable(0).also { recycle() }
            }
            isClickable = true
            setOnClickListener { onVault() }
        }
        vault.addView(android.widget.ImageView(ctx).apply {
            setImageResource(R.drawable.ic_lock)
            setColorFilter(accent)
        }, LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(14) })
        val vt = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        vt.addView(label(ctx.getString(R.string.protected_folders), 15f, text, true))
        vt.addView(label(ctx.getString(R.string.vault_home_sum), 12f, secondary))
        vault.addView(vt, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        vault.addView(android.widget.ImageView(ctx).apply {
            setImageResource(R.drawable.ic_chevron_right)
            setColorFilter(secondary)
        }, LinearLayout.LayoutParams(dp(20), dp(20)))
        root.addView(vault, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            setMargins(dp(12), dp(0), dp(12), dp(4))
        })

    }
}
