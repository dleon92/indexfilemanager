package app.index.files.ui.video.edit

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.StatFs
import android.provider.OpenableColumns
import android.text.format.Formatter
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.exoplayer.ExoPlayer
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.index.files.thumbs.Decode
import app.index.files.Bg
import app.index.files.DiagLog
import app.index.files.ui.audio.edit.AudioRender
import app.index.files.R
import app.index.files.data.FileItem
import app.index.files.data.FileSource
import app.index.files.data.FsSource
import app.index.files.data.Roots
import app.index.files.data.VaultSource
import app.index.files.data.dl.Downloads
import app.index.files.data.drive.DriveOffline
import app.index.files.data.drive.DriveSource
import app.index.files.ui.DestPicker
import app.index.files.ui.MainActivity
import app.index.files.ui.audio.edit.WaveformView
import app.index.files.ui.video.VideoFragment
import java.io.File
import java.util.concurrent.CancellationException
import kotlin.math.roundToInt

/**
 * Editor de vídeo (como o de áudio, sempre na horizontal): prévia com os efeitos, linha do tempo
 * com miniaturas, cortes na posição do seletor, juntar clipes, girar, espelhar, recortar, cores,
 * velocidade, som, música de fundo, textos e formas. Salva com corte rápido (sem recodificar)
 * quando dá, ou recodificando no aparelho (Media3 Transformer), em segundo plano.
 */
@UnstableApi
class VideoEditorFragment : Fragment(), MainActivity.KeyTarget, WaveformView.Listener, OverlayView.Listener {

    /** O que abrir: um arquivo do Index ou uma Uri de outro app. */
    class Open(
        val item: FileItem? = null, val source: FileSource? = null, val parentId: String? = null,
        val uri: Uri? = null, val name: String? = null, val writable: Boolean = false,
        val onSaved: ((FileItem?, Boolean) -> Unit)? = null,
        /** Continuar este rascunho (Configurações ou o Android fechou o editor). */
        val resume: String? = null,
    )

    /** Pasta do rascunho desta sessão (projeto e cópias: Drive, imagens). */
    var draftId: String = ""
        private set
    private var closing = false
    private var discardDraft = false

    private var open: Open? = null

    /**
     * Vídeo de pasta bloqueada: nada de rascunho guardado (nem em "Edições em andamento"), as
     * cópias de trabalho saem ao fechar, o resultado não vai para a galeria e o nome não aparece
     * nos apps recentes. As cópias ficam só na área privada do app enquanto o editor trabalha.
     */
    private val locked get() = open?.source is VaultSource
    private val clips = ArrayList<Clip>()
    private var sel = 0
    private var fx = VideoFx()
    private val overlays = ArrayList<Overlay>()
    private var selOverlay = -1
    private var cropEditing = false
    private var sameFormat = true

    private lateinit var wave: WaveformView
    private lateinit var lane: EffectsLane
    private lateinit var fit: FitFrame
    private lateinit var surface: SurfaceView
    private lateinit var overlayView: OverlayView
    private lateinit var times: TextView
    private lateinit var posText: TextView
    private lateinit var playBtn: ImageButton
    private lateinit var undoBtn: ImageButton
    private lateinit var redoBtn: ImageButton
    private lateinit var selStartBtn: TextView
    private lateinit var deleteSegBtn: TextView
    private lateinit var wholeBtn: TextView
    private lateinit var segTitle: TextView
    private lateinit var clipList: RecyclerView
    private lateinit var note: TextView
    private lateinit var busy: View
    private lateinit var busyText: TextView
    private lateinit var busyBar: ProgressBar
    private lateinit var busyCancel: TextView
    private lateinit var busyBackground: TextView
    private lateinit var panel: LinearLayout
    private var markMs = -1L
    /** Trecho escolhido (id) no clipe atual; -1 = o vídeo inteiro. */
    private var selSegId = -1
    private var savedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED

    private var player: ExoPlayer? = null
    private var music: ExoPlayer? = null
    private var effectsOn = false
    private var fast = false
    private var fastWasPlaying = false
    private val thumbs = HashMap<Clip, ThumbStrip>()

    @Volatile private var cancelled = false
    private var working = false
    private var saved = false
    /** Exportação deste editor (para acompanhar e cancelar). */
    private var job: VideoExport.Job? = null

    private val dp get() = resources.displayMetrics.density
    private fun dp(v: Int) = (v * dp).roundToInt()

    private val clip get() = clips.getOrNull(sel)

    private val addPicker = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        uris.forEach { keepAccess(it) }
        if (uris.isNotEmpty()) addClips(uris)
    }
    private val musicPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            keepAccess(uri)
            setMusic(uri)
        }
    }

    /** A exportação em segundo plano pode passar do fim desta tela: guarda a permissão de leitura. */
    private fun keepAccess(uri: Uri) {
        runCatching { requireContext().contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    }

    // ---- Tela ----

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val ctx = requireContext()
        val root = FrameLayout(ctx).apply {
            setBackgroundColor(0xFF101010.toInt())
            isClickable = true
            isFocusable = true
        }
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        root.addView(col, FrameLayout.LayoutParams(-1, -1))

        val top = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(0xFF121212.toInt())
        }
        top.addView(iconButton(R.drawable.ic_close, R.string.ed_close) { confirmClose() })
        top.addView(TextView(ctx).apply {
            text = getString(R.string.ve_title) + " · " + (pending?.item?.name ?: pending?.name ?: "")
            setTextColor(Color.WHITE)
            textSize = 16f
            isSingleLine = true
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(8), 0, dp(8), 0)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        undoBtn = iconButton(R.drawable.ic_undo, R.string.ed_undo) { undo() }
        redoBtn = iconButton(R.drawable.ic_redo, R.string.ed_redo) { redo() }
        top.addView(undoBtn)
        top.addView(redoBtn)
        top.addView(iconButton(R.drawable.ic_fullscreen, R.string.ve_full) { enterFull() })
        top.addView(iconButton(R.drawable.ic_fullscreen_edit, R.string.ve_full_edit) { enterEditFull() })
        top.addView(iconButton(R.drawable.ic_keyboard, R.string.ve_keys) { showKeys() })
        top.addView(iconButton(R.drawable.ic_info, R.string.ve_info) { showDetails() })
        col.addView(top, LinearLayout.LayoutParams(-1, dp(48)))

        val main = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        col.addView(main, LinearLayout.LayoutParams(-1, 0, 1f))

        // Esquerda: prévia, clipes, linha do tempo e botões principais.
        val left = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(4), dp(6), dp(4))
        }
        main.addView(left, LinearLayout.LayoutParams(0, -1, 3f))
        fit = FitFrame(ctx).apply { setBackgroundColor(Color.BLACK) }
        surface = SurfaceView(ctx)
        overlayView = OverlayView(ctx).also {
            it.listener = this
            // Só o relógio na prévia; os tempos aparecem ao tocar nele.
            it.durationLabel = { "⏱" }
        }
        fit.addView(surface)
        stillView = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(Color.BLACK)
            visibility = View.GONE
        }
        fit.addView(stillView)
        fit.addView(overlayView)
        left.addView(fit, LinearLayout.LayoutParams(-1, 0, 1f))

        clipList = RecyclerView(ctx).apply {
            layoutManager = LinearLayoutManager(ctx, LinearLayoutManager.HORIZONTAL, false)
            adapter = ClipAdapter()
            overScrollMode = View.OVER_SCROLL_NEVER
            // Larguras proporcionais à duração: refaz quando a largura da linha muda.
            addOnLayoutChangeListener { _, l, _, r, _, ol, _, or_, _ -> if (r - l != or_ - ol) post { refreshClips() } }
        }
        ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT, 0) {
            override fun onMove(rv: RecyclerView, a: RecyclerView.ViewHolder, b: RecyclerView.ViewHolder): Boolean {
                val from = a.bindingAdapterPosition
                val to = b.bindingAdapterPosition
                if (from < 0 || to < 0) return false
                val keep = clip
                val c = clips.removeAt(from)
                clips.add(to, c)
                sel = clips.indexOf(keep).coerceAtLeast(0)
                rv.adapter?.notifyItemMoved(from, to)
                return true
            }

            override fun onSwiped(vh: RecyclerView.ViewHolder, direction: Int) = Unit

            override fun clearView(rv: RecyclerView, vh: RecyclerView.ViewHolder) {
                super.clearView(rv, vh)
                rv.adapter?.notifyDataSetChanged()
                clipsChanged()
            }
        }).attachToRecyclerView(clipList)
        left.addView(clipList, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })

        wave = WaveformView(ctx)
        wave.listener = this
        left.addView(wave, LinearLayout.LayoutParams(-1, dp(64)).apply { topMargin = dp(4) })
        // Faixas dos efeitos, alinhadas com a linha do tempo (seguem o zoom).
        lane = EffectsLane(ctx).apply {
            view = { Triple(wave.viewStartMs, wave.viewSpanMs, wave.edgePad) }
            rows = { effectRows() }
            onPick = { row, ms -> pickEffect(row, ms) }
        }
        wave.onDrawn = { lane.invalidate() }
        left.addView(lane, LinearLayout.LayoutParams(-1, -2))
        times = small("")
        left.addView(times, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(2) })

        val transport = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        transport.addView(iconButton(R.drawable.ic_skip_prev, R.string.ae_from_start) { playFromStart() })
        playBtn = iconButton(R.drawable.ic_play, R.string.ae_preview) { togglePlay() }.apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(AMBER)
            }
            imageTintList = ColorStateList.valueOf(Color.BLACK)
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)).apply {
                marginStart = dp(2)
                marginEnd = dp(8)
            }
        }
        transport.addView(playBtn)
        setupHoldFast()
        posText = TextView(ctx).apply {
            text = "0:00.0"
            setTextColor(Color.WHITE)
            textSize = 15f
            typeface = Typeface.MONOSPACE
        }
        transport.addView(posText, LinearLayout.LayoutParams(0, -2, 1f))
        // Toque: um quadro; segurar: toca (ou volta) devagar, a 0,2×, até soltar.
        transport.addView(chip("◀|") { stepFrame(-1) }.apply { contentDescription = getString(R.string.ve_frame_back); slowHold(this, -SLOW_RATE) { stepFrame(-1) } })
        transport.addView(chip("|▶") { stepFrame(1) }.apply { contentDescription = getString(R.string.ve_frame_fwd); slowHold(this, SLOW_RATE) { stepFrame(1) } })
        transport.addView(chip("−") { wave.zoomOut() }.apply { contentDescription = getString(R.string.ae_zoom_out) })
        transport.addView(chip("+") { wave.zoomIn() }.apply { contentDescription = getString(R.string.ae_zoom_in) })
        left.addView(transport, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(2) })

        val cutsRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        selStartBtn = chip(getString(R.string.ve_sel_start)) { markStart() }
        cutsRow.addView(selStartBtn)
        cutsRow.addView(chip(getString(R.string.ve_sel_end)) { markEnd() })
        cutsRow.addView(chip(getString(R.string.ve_cut_here)) { cutHere() })
        deleteSegBtn = chip(getString(R.string.ve_seg_delete)) { toggleRemoveSeg() }
        cutsRow.addView(deleteSegBtn)
        wholeBtn = chip(getString(R.string.ve_seg_whole)) { selectSeg(null) }
        cutsRow.addView(wholeBtn)
        left.addView(HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            addView(cutsRow)
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })

        // Direita: ferramentas (rolam).
        val scroll = ScrollView(ctx).apply { setBackgroundColor(0xFF161616.toInt()) }
        panel = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, dp(12), dp(12))
        }
        scroll.addView(panel)
        main.addView(scroll, LinearLayout.LayoutParams(0, -1, 2f))

        busyText = TextView(ctx).apply {
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(12), dp(16), 0)
        }
        busyBar = ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            progressTintList = ColorStateList.valueOf(AMBER)
        }
        busyCancel = TextView(ctx).apply {
            setText(R.string.ae_cancel)
            setTextColor(AMBER)
            textSize = 15f
            setPadding(dp(16), dp(16), dp(16), dp(8))
            setOnClickListener {
                cancelled = true
                job?.cancel()
            }
        }
        busyBackground = TextView(ctx).apply {
            setText(R.string.ve_background)
            setTextColor(AMBER)
            textSize = 15f
            setPadding(dp(16), dp(16), dp(16), dp(8))
            visibility = View.GONE
            setOnClickListener { leaveRunning() }
        }
        busy = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(0xCC000000.toInt())
            isClickable = true
            addView(ProgressBar(ctx))
            addView(busyBar, LinearLayout.LayoutParams(dp(260), -2).apply { topMargin = dp(8) })
            addView(busyText)
            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                addView(busyCancel)
                addView(busyBackground)
            })
        }
        root.addView(busy, FrameLayout.LayoutParams(-1, -1))

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, wi ->
            val b = wi.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            col.setPadding(b.left, b.top, b.right, b.bottom)
            wi
        }
        return root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val o = pending
        pending = null
        if (o == null) {
            view.post { close() }
            return
        }
        open = o
        draftId = o.resume ?: VideoDraft.newId()
        VideoDraft.cleanOrphans(requireContext(), draftId)
        val act = requireActivity()
        savedOrientation = act.requestedOrientation
        act.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        act.onBackPressedDispatcher.addCallback(viewLifecycleOwner, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = if (fullExit != null) exitFull() else confirmClose()
        })
        ViewCompat.requestApplyInsets(view)
        view.requestFocus()
        buildPanel()
        if (o.resume != null) loadDraft(o.resume, null) else load(o)
    }

    override fun onPause() {
        super.onPause()
        pausePlayer()
        saveDraft()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        cancelled = true
        job?.onDone = null
        wave.removeCallbacks(tick)
        player?.release()
        player = null
        music?.release()
        music = null
        thumbs.values.forEach { it.close() }
        thumbs.clear()
        if (open != null) activity?.requestedOrientation = savedOrientation
        // Cópias temporárias: a exportação em segundo plano apaga quando terminar.
        // Inclui os clipes tirados (o desfazer podia trazê-los de volta); cortes dividem o arquivo.
        // Ficam no rascunho, a menos que tenha sido descartado (ou salvo / sem edição) ao fechar.
        // Fechado pelo Android (sem passar por close): fica, para continuar depois.
        if (draftId.isEmpty()) return
        val app = requireContext().applicationContext
        if (!locked && (!closing || !discardDraft)) {
            saveDraft()
            return
        }
        val running = job?.takeIf { !it.finished }
        if (running == null) VideoDraft.delete(app, draftId) else {
            VideoDraft.clearProject(app, draftId)
            running.tempsAfter.addAll(VideoDraft.dir(app, draftId).walkBottomUp().filter { it.isFile })
        }
    }

    // ---- Abrir ----

    private fun load(o: Open) {
        setBusy(getString(R.string.ve_opening), true)
        val app = requireContext().applicationContext
        cancelled = false
        Thread {
            val r = runCatching {
                cleanCache(app)
                val src = if (o.item != null && o.source != null) srcFromItem(app, o.item, o.source, o.parentId) else srcFromUri(app, o.uri!!, o.name, o.writable)
                if (cancelled) {
                    src.temp?.delete()
                    throw CancellationException()
                }
                val info = VideoInfo.read(app, src.uri) ?: run {
                    src.temp?.delete()
                    throw Unsupported()
                }
                Clip(src, info)
            }
            Bg.main.post {
                val c = r.getOrElse {
                    if (isAdded) {
                        if (it !is CancellationException) {
                            DiagLog.error("abrir no editor de vídeo", it)
                            Toast.makeText(requireContext(), if (it is Unsupported) R.string.ve_unsupported else R.string.ve_open_failed, Toast.LENGTH_LONG).show()
                        }
                        close()
                    }
                    return@post
                }
                if (view == null) {
                    c.src.temp?.delete()
                    return@post
                }
                clips.add(c)
                sel = 0
                setIdle()
                showClip()
                startPlayer()
                history.clear()
                history.add(snap())
                histPos = 0
                renderUndo()
                renderAll()
                taskTitle()
                offerDraft(o, c)
            }
        }.start()
    }

    /** Identifica o vídeo aberto (para achar um rascunho dele). */
    private fun keyOf(o: Open): String? = when {
        o.item != null -> "item:" + o.item.id
        o.uri != null -> "uri:" + o.uri
        else -> null
    }

    private fun keyOf(s: VideoSrc): String? = when {
        s.item != null -> "item:" + s.item.id
        s.temp == null -> "uri:" + s.uri
        else -> null
    }

    private var openKey: String? = null

    /** Há uma edição guardada deste mesmo vídeo: continuar ou começar do zero. */
    private fun offerDraft(o: Open, first: Clip) {
        if (locked) return
        val key = keyOf(o) ?: return
        openKey = key
        val app = requireContext().applicationContext
        Bg.quiet({ VideoDraft.list(app).firstOrNull { it.key == key && it.id != draftId } }) { r ->
            val d = r.getOrNull() ?: return@quiet
            if (view == null || working) return@quiet
            val whenText = android.text.format.DateUtils.formatDateTime(
                app, d.savedAt,
                android.text.format.DateUtils.FORMAT_SHOW_DATE or android.text.format.DateUtils.FORMAT_SHOW_TIME,
            )
            AlertDialog.Builder(requireContext())
                .setTitle(R.string.ve_draft_found_title)
                .setMessage(getString(R.string.ve_draft_found_msg, whenText))
                .setPositiveButton(R.string.ve_draft_continue) { _, _ ->
                    // Troca para o rascunho; o vídeo já aberto é usado no lugar do guardado.
                    val old = draftId
                    draftId = d.id
                    clips.clear()
                    thumbs.values.forEach { it.close() }
                    thumbs.clear()
                    player?.release()
                    player = null
                    VideoDraft.delete(app, old, listOfNotNull(first.src.temp))
                    loadDraft(d.id, first)
                }
                .setNegativeButton(R.string.ve_draft_fresh) { _, _ -> VideoDraft.delete(app, d.id) }
                .setCancelable(false)
                .show()
        }
    }

    // ---- Rascunho ----

    /** Grava o projeto (só se houver edição); chamado a cada mudança e ao sair da tela. */
    private fun saveDraft() {
        if (locked) return
        if (draftId.isEmpty() || clips.isEmpty() || histPos < 0) return
        val ctx = context ?: return
        if (!hasChanges()) {
            VideoDraft.clearProject(ctx, draftId)
            return
        }
        val j = org.json.JSONObject()
        j.put("v", 1)
        j.put("savedAt", System.currentTimeMillis())
        j.put("name", clips.first().src.name)
        j.put("key", openKey ?: keyOf(clips.first().src) ?: "")
        j.put("outMs", clips.sumOf { it.outMs() })
        j.put("sel", sel)
        j.put("pos", runCatching { here() }.getOrDefault(0L))
        j.put("fx", VideoDraft.fxJson(fx))
        j.put("clips", org.json.JSONArray().apply {
            clips.forEach { c ->
                val s = c.src
                put(org.json.JSONObject().apply {
                    put("uri", s.uri.toString())
                    put("name", s.name)
                    put("size", s.size)
                    s.temp?.let { put("temp", it.absolutePath) }
                    s.item?.let { put("itemId", it.id); put("itemMime", it.mime) }
                    s.parentId?.let { put("parent", it) }
                    put("fs", s.source is FsSource)
                    put("writable", s.externalWritable)
                    keyOf(s)?.let { put("key", it) }
                    if (c.info.image) put("image", org.json.JSONArray().apply { put(c.info.width); put(c.info.height); put(c.info.durationMs) })
                    put("start", c.startMs)
                    put("end", c.endMs)
                    put("segs", org.json.JSONArray().apply { c.segs.forEach { put(VideoDraft.segJson(it)) } })
                })
            }
        })
        j.put("overlays", org.json.JSONArray().apply { overlays.forEach { put(VideoDraft.overlayJson(it)) } })
        VideoDraft.save(ctx, draftId, j)
    }

    /** Abre um rascunho. [opened]: o vídeo que o usuário acabou de abrir (com pasta e origem). */
    private fun loadDraft(id: String, opened: Clip?) {
        setBusy(getString(R.string.ve_draft_loading), false)
        val app = requireContext().applicationContext
        val openedKey = opened?.let { keyOf(it.src) }
        Thread {
            var missing = 0
            val r = runCatching {
                val j = VideoDraft.read(app, id) ?: throw java.io.IOException("rascunho ilegível")
                val ids = HashMap<Int, Int>()
                val list = ArrayList<Clip>()
                val arr = j.optJSONArray("clips") ?: org.json.JSONArray()
                for (i in 0 until arr.length()) {
                    val cj = arr.optJSONObject(i) ?: continue
                    val c = draftClip(app, cj, opened, openedKey)
                    if (c == null) {
                        missing++
                        continue
                    }
                    c.startMs = cj.optLong("start").coerceIn(0, c.info.durationMs)
                    c.endMs = cj.optLong("end", c.info.durationMs).coerceIn(c.startMs, c.info.durationMs)
                    val segs = cj.optJSONArray("segs")
                    if (segs != null && segs.length() > 0) {
                        c.segs.clear()
                        for (k in 0 until segs.length()) c.segs.add(VideoDraft.seg(segs.getJSONObject(k), ids))
                        c.segs.last().to = maxOf(c.segs.last().to, c.info.durationMs)
                    }
                    list.add(c)
                }
                val ov = ArrayList<Overlay>()
                j.optJSONArray("overlays")?.let { a -> for (i in 0 until a.length()) ov.add(VideoDraft.overlay(a.getJSONObject(i), ids)) }
                Triple(list, ov, j)
            }
            Bg.main.post {
                if (view == null) return@post
                setIdle()
                val (list, ov, j) = r.getOrElse { e ->
                    DiagLog.error("abrir rascunho do editor de vídeo", e)
                    Toast.makeText(requireContext(), R.string.ve_draft_failed, Toast.LENGTH_LONG).show()
                    close(discard = false)
                    return@post
                }
                if (list.isEmpty()) {
                    Toast.makeText(requireContext(), R.string.ve_draft_gone, Toast.LENGTH_LONG).show()
                    close(discard = false)
                    return@post
                }
                if (missing > 0) Toast.makeText(requireContext(), getString(R.string.ve_draft_missing, missing), Toast.LENGTH_LONG).show()
                openKey = j.optString("key").takeIf { it.isNotEmpty() }
                clips.clear()
                clips.addAll(list)
                overlays.clear()
                overlays.addAll(ov)
                ov.mapNotNull { it.image }.forEach { overlayFiles.add(File(it)) }
                fx = VideoDraft.fx(j.optJSONObject("fx"))
                sel = j.optInt("sel").coerceIn(0, clips.size - 1)
                showClip()
                startPlayer()
                if (fx.musicUri != null) startMusic(fx.musicUri)
                history.clear()
                history.add(snap())
                histPos = 0
                renderUndo()
                checkSameFormat()
                refreshShown()
                renderAll()
                taskTitle()
                val pos = j.optLong("pos")
                wave.post {
                    if (view == null) return@post
                    wave.playheadMs = pos
                    seekTo(sel, pos)
                }
            }
        }.start()
    }

    /** Um clipe do rascunho; null se o vídeo não está mais acessível. */
    private fun draftClip(app: Context, cj: org.json.JSONObject, opened: Clip?, openedKey: String?): Clip? {
        val key = cj.optString("key").takeIf { it.isNotEmpty() }
        val tempPath = cj.optString("temp").takeIf { it.isNotEmpty() }
        val temp = tempPath?.let { File(it) }?.takeIf { it.isFile }
        val name = cj.optString("name", "video.mp4")
        val img = cj.optJSONArray("image")
        if (img != null) {
            val f = temp ?: return null
            val src = VideoSrc(Uri.fromFile(f), name, f.length(), null, null, null, temp = f)
            return Clip(src, StillImage.info(img.optInt(0), img.optInt(1), img.optLong(2)))
        }
        // O mesmo vídeo que foi aberto agora: com pasta e origem (salvar por cima, mesma pasta).
        val src: VideoSrc = if (opened != null && key != null && key == openedKey) {
            val o = opened.src
            // Cópia (Drive): a do rascunho, ou a recém-baixada levada para a pasta dele.
            val copy = temp ?: o.temp?.let { f ->
                val n = File(VideoDraft.media(app, draftId), f.name)
                if (f.renameTo(n)) n else f
            }
            if (copy != null) VideoSrc(Uri.fromFile(copy), o.name, o.size, o.item, o.source, o.parentId, temp = copy) else o
        } else {
            val itemId = cj.optString("itemId").takeIf { it.isNotEmpty() }
            val parent = cj.optString("parent").takeIf { it.isNotEmpty() }
            val file = itemId?.takeIf { cj.optBoolean("fs") && it.startsWith("/") }?.let { File(it) }?.takeIf { it.isFile }
            when {
                file != null -> {
                    val item = FileItem(file.path, file.name, cj.optString("itemMime", "video/*"), file.length(), file.lastModified(), false)
                    VideoSrc(Uri.fromFile(file), file.name, file.length(), item, FsSource(app), parent ?: file.parent)
                }
                temp != null -> VideoSrc(Uri.fromFile(temp), name, temp.length(), null, null, null, temp = temp)
                else -> VideoSrc(Uri.parse(cj.optString("uri")), name, cj.optLong("size", -1), null, null, null, externalWritable = cj.optBoolean("writable"))
            }
        }
        val info = VideoInfo.read(app, src.uri) ?: return null
        return Clip(src, info)
    }

    /** Nome na lista de apps recentes (o editor tem janela própria). */
    private fun taskTitle() {
        val act = activity as? VideoEditActivity ?: return
        val name = clips.firstOrNull()?.src?.name ?: return
        val label = if (locked) getString(R.string.ve_title) else getString(R.string.ve_title) + " · " + name
        @Suppress("DEPRECATION")
        act.setTaskDescription(
            if (android.os.Build.VERSION.SDK_INT >= 28) android.app.ActivityManager.TaskDescription(label, R.drawable.ic_video_editor_launcher)
            else android.app.ActivityManager.TaskDescription(label),
        )
    }

    private class Unsupported : java.io.IOException("formato não suportado")

    /** Arquivo do Index: caminho direto, documento do SAF ou cópia do Drive no cache. */
    private fun srcFromItem(app: Context, item: FileItem, source: FileSource, parentId: String?): VideoSrc {
        if (item.id.startsWith("/") && File(item.id).isFile) {
            return VideoSrc(Uri.fromFile(File(item.id)), item.name, item.size, item, source, parentId ?: File(item.id).parent)
        }
        if (source is DriveSource) {
            DriveOffline.localFile(app, item)?.takeIf { it.isFile }?.let {
                return VideoSrc(Uri.fromFile(it), item.name, item.size, item, source, parentId)
            }
            // Drive: baixa para o cache e edita a cópia (ao salvar, envia de volta).
            val f = File(VideoDraft.media(app, draftId), "src_" + System.nanoTime() + "." + item.ext.ifEmpty { "mp4" })
            copy(source.openRead(item), f, item.size)
            return VideoSrc(Uri.fromFile(f), item.name, item.size, item, source, parentId, temp = f)
        }
        return VideoSrc(source.uriFor(item), item.name, item.size, item, source, parentId)
    }

    /** Uri de outro app: direto se der para ler em qualquer ponto; senão, uma cópia. */
    private fun srcFromUri(app: Context, uri: Uri, name0: String?, writable: Boolean): VideoSrc {
        val cr = app.contentResolver
        var name = name0
        var size = -1L
        runCatching {
            cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    if (name == null) name = c.getString(0)
                    if (!c.isNull(1)) size = c.getLong(1)
                }
            }
        }
        val n = name ?: uri.lastPathSegment?.substringAfterLast('/') ?: "video.mp4"
        if (uri.scheme == "file" || seekable(app, uri)) return VideoSrc(uri, n, size, null, null, null, externalWritable = writable)
        val f = File(VideoDraft.media(app, draftId), "src_" + System.nanoTime() + "." + n.substringAfterLast('.', "mp4"))
        copy(cr.openInputStream(uri) ?: throw java.io.IOException("não abriu"), f, size)
        return VideoSrc(Uri.fromFile(f), n, f.length(), null, null, null, temp = f, externalWritable = writable)
    }

    private fun seekable(app: Context, uri: Uri): Boolean = runCatching {
        app.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
            pfd.statSize > 0 && android.system.Os.lseek(pfd.fileDescriptor, 0, android.system.OsConstants.SEEK_SET) == 0L
        } ?: false
    }.getOrDefault(false)

    private fun copy(input: java.io.InputStream, out: File, size: Long) {
        var ok = false
        try {
            input.use { i ->
                out.outputStream().use { o ->
                    val buf = ByteArray(256 * 1024)
                    var done = 0L
                    var last = 0L
                    while (true) {
                        if (cancelled) throw CancellationException()
                        val n = i.read(buf)
                        if (n < 0) break
                        o.write(buf, 0, n)
                        done += n
                        val now = System.currentTimeMillis()
                        if (size > 0 && now - last > 200) {
                            last = now
                            val pct = (done * 100 / size).toInt()
                            Bg.main.post { if (view != null && working) busyText.text = getString(R.string.ve_downloading, pct) }
                        }
                    }
                }
            }
            ok = true
        } finally {
            if (!ok) out.delete()
        }
    }

    // ---- Clipes ----

    private fun showClip() {
        val c = clip ?: return
        wave.setWave(FloatArray(0), c.info.durationMs)
        wave.setRange(c.startMs, c.endMs, emptyList())
        val (fw, fh) = c.info.width to c.info.height
        wave.painter = thumbs.getOrPut(c) { ThumbStrip(requireContext(), c.src.uri, fw.toFloat() / fh, wave, still = c.info.image) }
        clearMark()
        if (c.segs.none { it.id == selSegId }) selSegId = -1
        renderSegs()
        refreshClips()
    }

    private fun addClips(uris: List<Uri>) {
        if (working) return
        setBusy(getString(R.string.ve_opening), true)
        val app = requireContext().applicationContext
        cancelled = false
        Thread {
            val added = ArrayList<Clip>()
            var bad = 0
            for (u in uris) {
                if (cancelled) break
                val r = runCatching {
                    if (app.contentResolver.getType(u)?.startsWith("image/") == true) return@runCatching stillClip(app, u)
                    val s = srcFromUri(app, u, null, false)
                    val info = VideoInfo.read(app, s.uri)
                    if (info == null) {
                        s.temp?.delete()
                        null
                    } else Clip(s, info)
                }.getOrNull()
                if (r == null) bad++ else added.add(r)
            }
            Bg.main.post {
                if (view == null) {
                    added.forEach { it.src.temp?.delete() }
                    return@post
                }
                setIdle()
                if (bad > 0) Toast.makeText(requireContext(), R.string.ve_some_unsupported, Toast.LENGTH_LONG).show()
                if (added.isEmpty()) return@post
                // Entra depois do clipe escolhido (no meio de um vídeo cortado, por exemplo).
                val at = (sel + 1).coerceIn(0, clips.size)
                clips.addAll(at, added)
                sel = at
                showClip()
                clipsChanged()
            }
        }.start()
    }

    /** Imagem como clipe: cópia preparada (desvirada, tamanho contido) e duração inicial. */
    private fun stillClip(app: Context, u: Uri): Clip? {
        val s = srcFromUri(app, u, null, false)
        val out = File(VideoDraft.media(app, draftId), "img_" + System.nanoTime() + ".jpg")
        try {
            val (w, h) = StillImage.prepare(app, s.uri, out) ?: run {
                out.delete()
                return null
            }
            return Clip(VideoSrc(Uri.fromFile(out), s.name, out.length(), null, null, null, temp = out), StillImage.info(w, h, StillImage.DEFAULT_MS))
        } catch (e: Exception) {
            out.delete()
            throw e
        } finally {
            s.temp?.delete()
        }
    }

    private fun secs(ms: Long): String {
        val v = ms / 1000.0
        return if (v == Math.floor(v)) v.toLong().toString() + " s" else String.format(java.util.Locale.getDefault(), "%.1f s", v)
    }

    /** Duração da imagem do botão [i] (em segundos, com decimais). */
    private fun askImageDuration(i: Int) {
        val c = clips.getOrNull(i)?.takeIf { it.info.image } ?: return
        val ctx = requireContext()
        val input = EditText(ctx).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
            setText(secs(c.outMs()).removeSuffix(" s"))
            selectAll()
        }
        val box = FrameLayout(ctx).apply {
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(input)
        }
        val d = AlertDialog.Builder(ctx)
            .setTitle(R.string.ve_image_dur_title)
            .setView(box)
            .setPositiveButton(android.R.string.ok, null)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        d.setOnShowListener {
            input.requestFocus()
            d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val v = input.text.toString().trim().replace(',', '.').toDoubleOrNull()
                val ms = v?.let { (it * 1000).toLong() }
                if (ms == null || ms < StillImage.MIN_MS || ms > StillImage.MAX_MS) {
                    Toast.makeText(ctx, R.string.ve_image_dur_bad, Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                d.dismiss()
                setImageDuration(c, ms)
            }
        }
        d.show()
    }

    /** Troca a imagem por uma igual com outra duração (trechos esticados na mesma proporção). */
    private fun setImageDuration(c: Clip, ms: Long) {
        val i = clips.indexOf(c)
        if (i < 0) return
        val n = Clip(c.src, StillImage.withDuration(c.info, ms))
        val k = ms.toDouble() / (c.endMs - c.startMs).coerceAtLeast(1)
        n.segs.clear()
        for (s in c.segs) {
            val a = ((s.from - c.startMs) * k).toLong().coerceIn(0, ms)
            val b = ((s.to - c.startMs) * k).toLong().coerceIn(0, ms)
            if (b - a < 1) continue
            n.segs.add(Seg(s.id, a, b, s.fx, s.removed))
        }
        if (n.segs.isEmpty()) n.segs.add(Seg(Seg.newId(), 0, ms, c.segs.first().fx))
        n.segs.first().from = 0
        n.segs.last().to = ms
        thumbs.remove(c)?.close()
        clips[i] = n
        if (n.segs.none { it.id == selSegId }) selSegId = -1
        showClip()
        clipsChanged()
    }

    private fun removeClip(i: Int) {
        if (clips.size < 2 || i !in clips.indices) return
        val keep = clip
        val c = clips.removeAt(i)
        thumbs.remove(c)?.close()
        sel = clips.indexOf(keep).takeIf { it >= 0 } ?: i.coerceAtMost(clips.size - 1)
        showClip()
        clipsChanged()
    }

    private fun selectClip(i: Int) {
        if (i == sel || i !in clips.indices) return
        sel = i
        showClip()
        renderAll()
    }

    /** Ordem ou lista de clipes mudou. */
    private fun clipsChanged() {
        sel = sel.coerceIn(0, clips.size - 1)
        refreshClips()
        checkSameFormat()
        commit()
        rebuildPlaylist()
        renderAll()
    }

    private fun checkSameFormat() {
        val uris = clips.map { it.src.uri }
        val app = requireContext().applicationContext
        Bg.quiet({ FastCut.sameFormat(app, uris) }) { r ->
            sameFormat = r.getOrDefault(false)
            if (view != null) renderNote()
        }
    }

    /** Larguras atuais dos botões dos clipes (0 = ainda sem largura da linha). */
    private var clipWidths = IntArray(0)

    /** Refaz os botões dos clipes (larguras, nomes e durações). */
    private fun refreshClips() {
        clipWidths = computeClipWidths()
        clipList.adapter?.notifyDataSetChanged()
    }

    /**
     * Cada clipe ocupa da linha a parte proporcional à sua duração no total. Os curtos demais
     * ficam com um mínimo (para caber o número e o ✕) e os outros dividem o resto.
     */
    private fun computeClipWidths(): IntArray {
        val n = clips.size
        val gap = dp(4)
        val avail = clipList.width - clipList.paddingLeft - clipList.paddingRight - gap * (n - 1)
        if (n == 0 || avail <= 0) return IntArray(n)
        // Imagens precisam de mais espaço (a duração fica no botão).
        val min = if (n > 1) dp(if (clips.any { it.info.image }) 120 else 72) else 0
        val dur = clips.map { it.outMs().coerceAtLeast(1).toDouble() }
        val small = BooleanArray(n)
        while (true) {
            val free = avail - min * small.count { it }
            val total = dur.indices.filter { !small[it] }.sumOf { dur[it] }
            val next = dur.indices.filter { !small[it] && dur[it] / total * free < min }
            if (next.isNotEmpty() && next.size < small.count { !it }) {
                next.forEach { small[it] = true }
                continue
            }
            val out = IntArray(n) { i -> if (small[i] || next.isNotEmpty()) min else (dur[i] / total * free).toInt() }
            // O que sobra do arredondamento vai para o último, para fechar a linha.
            val rest = avail - out.sum()
            if (rest > 0) out[n - 1] += rest
            return out
        }
    }

    private inner class ClipAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = clips.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val ctx = parent.context
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = RecyclerView.LayoutParams(-2, -2)
            }
            val label = TextView(ctx).apply {
                textSize = 13f
                setSingleLine(true)
                // Corta o meio do nome: o número e a duração sempre aparecem.
                ellipsize = TextUtils.TruncateAt.MIDDLE
                setPadding(dp(12), dp(8), dp(4), dp(8))
            }
            val remove = TextView(ctx).apply {
                text = "✕"
                textSize = 14f
                gravity = Gravity.CENTER
                setPadding(dp(8), dp(8), dp(12), dp(8))
                contentDescription = getString(R.string.ve_remove_clip)
            }
            // Imagens: a duração fica no próprio botão (toque para mudar).
            val dur = TextView(ctx).apply {
                textSize = 13f
                gravity = Gravity.CENTER
                setPadding(dp(8), dp(4), dp(8), dp(4))
                contentDescription = getString(R.string.ve_image_dur_title)
            }
            row.addView(label)
            row.addView(dur, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(2) })
            row.addView(remove, LinearLayout.LayoutParams(-2, -2))
            return object : RecyclerView.ViewHolder(row) {}
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val row = holder.itemView as LinearLayout
            val label = row.getChildAt(0) as TextView
            val dur = row.getChildAt(1) as TextView
            val remove = row.getChildAt(2) as TextView
            val c = clips[position]
            val w = clipWidths.getOrNull(position) ?: 0
            row.layoutParams = RecyclerView.LayoutParams(if (w > 0) w else -2, -2).apply {
                marginEnd = if (position < clips.size - 1) dp(4) else 0
            }
            label.layoutParams = if (w > 0) LinearLayout.LayoutParams(0, -2, 1f) else LinearLayout.LayoutParams(-2, -2)
            val still = c.info.image
            label.text = if (still) getString(R.string.ve_clip_label_image, position + 1, c.src.name)
            else getString(R.string.ve_clip_label, position + 1, c.src.name, VideoFragment.time(c.outMs()))
            val on = position == sel
            row.background = GradientDrawable().apply {
                cornerRadius = 18 * dp
                if (on) setColor(AMBER) else {
                    setColor(0xFF2A2A2A.toInt())
                    setStroke(dp(1), 0xFF444444.toInt())
                }
            }
            val fg = if (on) Color.BLACK else Color.WHITE
            label.setTextColor(fg)
            label.typeface = if (on) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            remove.setTextColor(fg)
            remove.visibility = if (clips.size > 1) View.VISIBLE else View.GONE
            dur.visibility = if (still) View.VISIBLE else View.GONE
            if (still) {
                dur.text = getString(R.string.ve_image_dur_btn, secs(c.outMs()))
                dur.setTextColor(fg)
                dur.background = GradientDrawable().apply {
                    cornerRadius = 12 * dp
                    setStroke(dp(1), if (on) 0x99000000.toInt() else 0xFF888888.toInt())
                }
                dur.setOnClickListener { holder.bindingAdapterPosition.takeIf { it >= 0 }?.let { askImageDuration(it) } }
            }
            row.setOnClickListener { holder.bindingAdapterPosition.takeIf { it >= 0 }?.let { selectClip(it) } }
            remove.setOnClickListener { holder.bindingAdapterPosition.takeIf { it >= 0 }?.let { removeClip(it) } }
        }
    }

    // ---- Linha do tempo ----

    override fun onRangeChanged(done: Boolean) {
        val c = clip ?: return
        c.startMs = wave.startMs
        c.endMs = wave.endMs
        renderTimes()
        if (done) rangeChanged()
    }

    override fun onSeek(ms: Long) {
        posText.text = VideoFragment.timeTenths(ms)
        seekTo(sel, ms)
        if (overlays.any { it.timed || it.keys.size > 1 }) refreshShown()
    }

    override fun onFine(ms: Long, level: Int) {
        if (level < 0) {
            posText.text = VideoFragment.timeTenths(wave.playheadMs)
            posText.setTextColor(Color.WHITE)
            return
        }
        posText.text = if (level == 0) VideoFragment.timeTenths(ms) else getString(R.string.video_fine, VideoFragment.timeTenths(ms), 1 shl level)
        posText.setTextColor(if (level > 0) AMBER else Color.WHITE)
    }

    override fun onCutSelected(index: Int) = Unit

    private fun here(): Long {
        currentSrcMs()?.let { (ci, ms) -> if (ci == sel) wave.playheadMs = ms }
        return wave.playheadMs
    }

    // ---- Trechos ----

    private fun curSeg(): Seg? = if (selSegId < 0) null else clip?.segs?.firstOrNull { it.id == selSegId }

    /** Efeitos mostrados no painel: do trecho escolhido ou, sem escolha, do trecho no seletor. */
    private fun shownFx(): SegFx = (curSeg() ?: clip?.segAt(wave.playheadMs))?.fx ?: SegFx()

    /** Toque na linha do tempo: escolhe o trecho (quando o clipe tem mais de um). */
    override fun onTap(ms: Long) {
        val c = clip ?: return
        if (c.segs.size < 2) return
        val s = c.segAt(ms)
        if (s.id == selSegId) return
        selectSeg(s, seek = false)
    }

    private fun markStart() {
        if (wave.durationMs <= 0) return
        if (markMs >= 0) {
            clearMark()
            return
        }
        markMs = here()
        wave.markMs = markMs
        styleChip(selStartBtn, true)
    }

    private fun markEnd() {
        val c = clip ?: return
        if (markMs < 0) {
            Toast.makeText(requireContext(), R.string.ve_sel_need_start, Toast.LENGTH_SHORT).show()
            return
        }
        val at = here()
        val a = minOf(markMs, at)
        val b = maxOf(markMs, at)
        clearMark()
        if (b - a < Clip.MIN_SEG) {
            Toast.makeText(requireContext(), R.string.ve_sel_short, Toast.LENGTH_SHORT).show()
            return
        }
        splitAt(c, a)
        splitAt(c, b)
        // O trecho criado (ou, perto de uma divisão que já existia, o que começa ali).
        val s = c.segs.firstOrNull { kotlin.math.abs(it.from - a) < Clip.MIN_SEG && it.to > a } ?: c.segAt(a)
        selSegId = s.id
        segsChanged()
        seekTo(sel, s.from)
        wave.playheadMs = s.from
    }

    /**
     * Corta o clipe no seletor: vira dois clipes (dois botões), e dá para pôr outro vídeo entre
     * eles. Os dois usam o mesmo arquivo; cada um fica com os seus trechos e efeitos.
     */
    private fun cutHere() {
        val c = clip ?: return
        clearMark()
        val at = here()
        if (at - c.startMs < Clip.MIN_SEG || c.endMs - at < Clip.MIN_SEG) {
            Toast.makeText(requireContext(), R.string.ve_cut_edge, Toast.LENGTH_SHORT).show()
            return
        }
        val b = Clip(c.src, c.info)
        b.startMs = at
        b.endMs = c.endMs
        b.segs.clear()
        for (s in c.segs) {
            val n = Seg(Seg.newId(), s.from, s.to, s.fx, s.removed)
            b.segs.add(n)
            // Textos do trecho também na cópia dele no clipe novo.
            overlays.forEach { o -> o.segs?.let { if (s.id in it) o.segs = it + n.id } }
        }
        c.endMs = at
        clips.add(sel + 1, b)
        sel++
        selSegId = -1
        showClip()
        wave.playheadMs = at
        clipsChanged()
        seekTo(sel, at)
    }

    /** Divide e leva os textos do trecho para a parte nova. */
    private fun splitAt(c: Clip, at: Long): Boolean {
        val (old, new) = c.split(at) ?: return false
        overlays.forEach { o -> o.segs?.let { if (old.id in it) o.segs = it + new.id } }
        return true
    }

    private fun clearMark() {
        markMs = -1
        wave.markMs = -1
        if (::selStartBtn.isInitialized) styleChip(selStartBtn, false)
    }

    private fun selectSeg(s: Seg?, seek: Boolean = true) {
        selSegId = s?.id ?: -1
        if (s != null && seek && !s.removed) {
            val ms = here()
            if (ms < s.from || ms >= s.to) {
                wave.playheadMs = s.from
                seekTo(sel, s.from)
            }
        }
        renderSegs()
        renderAll()
        refreshShown()
        previewChanged()
    }

    private fun toggleRemoveSeg() {
        val s = curSeg() ?: return
        val c = clip ?: return
        if (!s.removed && c.keep().none { it.seg !== s } && clips.size == 1) {
            Toast.makeText(requireContext(), R.string.ve_seg_last, Toast.LENGTH_SHORT).show()
            return
        }
        s.removed = !s.removed
        segsChanged()
    }

    /** Trechos mudaram (divisão, apagar): linha do tempo, prévia e histórico. */
    private fun segsChanged() {
        renderSegs()
        refreshClips()
        commit()
        rebuildPlaylist()
        renderAll()
        refreshShown()
    }

    private fun renderSegs() {
        val c = clip ?: return
        val s = curSeg()
        wave.setSegments(
            c.segs.drop(1).map { it.from }.toLongArray(),
            c.segs.filter { it.removed }.map { longArrayOf(it.from, it.to) },
            s?.from ?: -1, s?.to ?: -1,
        )
        renderSegButtons()
    }

    private fun renderSegButtons() {
        if (!::deleteSegBtn.isInitialized) return
        val s = curSeg()
        deleteSegBtn.isEnabled = s != null
        deleteSegBtn.alpha = if (s != null) 1f else 0.4f
        deleteSegBtn.setText(if (s?.removed == true) R.string.ve_seg_restore else R.string.ve_seg_delete)
        wholeBtn.visibility = if (s != null) View.VISIBLE else View.GONE
        if (::segTitle.isInitialized) {
            val c = clip
            segTitle.text = if (s == null || c == null) getString(R.string.ve_editing_whole) else {
                val t = getString(R.string.ve_editing_seg, c.segs.indexOf(s) + 1, VideoFragment.timeTenths(s.from), VideoFragment.timeTenths(s.to))
                if (s.removed) t + getString(R.string.ve_editing_removed) else t
            }
        }
    }

    private fun stepFrame(dir: Int) {
        val c = clip ?: return
        pausePlayer()
        val step = (1000f / c.info.fps).roundToInt().coerceAtLeast(1)
        val ms = (here() + dir * step).coerceIn(0, c.info.durationMs)
        wave.playheadMs = ms
        posText.text = VideoFragment.timeTenths(ms)
        seekTo(sel, ms)
        if (overlays.any { it.timed || it.keys.size > 1 }) refreshShown()
    }

    private fun rangeChanged() {
        renderTimes()
        onCutSelected(wave.selectedCut)
        renderNote()
        refreshClips()
        commit()
        rebuildPlaylist()
    }

    // ---- Prévia ----

    /** Trechos tocados em ordem: (clipe, trecho do arquivo). */
    /** Imagem do trecho na prévia (o ExoPlayer não passa imagens pelos efeitos de vídeo). */
    private lateinit var stillView: ImageView

    private class Piece(val clip: Int, val r: LongRange, val seg: Seg)
    private var pieces = listOf<Piece>()

    private fun startPlayer() {
        val ctx = requireContext()
        val p = ExoPlayer.Builder(ctx).build()
        player = p
        p.setVideoSurfaceView(surface)
        p.addListener(object : Player.Listener {
            override fun onVideoSizeChanged(vs: VideoSize) {
                if (player === p) updateAspect()
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (player !== p) return
                renderPlay()
                if (isPlaying) {
                    music?.let { m ->
                        syncMusic()
                        m.play()
                    }
                } else music?.pause()
            }

            override fun onPlaybackStateChanged(state: Int) = renderPlay()

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                if (player !== p) return
                // Cada trecho com os seus efeitos, velocidade e volume.
                applyPreview()
                refreshShown()
            }

            override fun onPlayerError(error: PlaybackException) {
                DiagLog.error("prévia do editor de vídeo", error)
                if (player !== p) return
                // Falha passageira do Media3 (ex.: NPE no ExternalTextureManager ao redesenhar
                // durante uma busca): recria o player com os efeitos. Só se repetir logo em
                // seguida é que a prévia passa a mostrar sem efeitos.
                val now = android.os.SystemClock.elapsedRealtime()
                if (effectsOn && !previewFailed && now - lastPreviewError > PREVIEW_RETRY_MS) {
                    lastPreviewError = now
                    wave.post { if (view != null) restartPlayer() }
                    return
                }
                lastPreviewError = now
                if (effectsOn && !previewFailed) {
                    // Efeitos na prévia falharam (aparelho/formato): mostra sem eles.
                    previewFailed = true
                    renderNote()
                    wave.post { if (view != null) restartPlayer() }
                }
                Toast.makeText(ctx, R.string.ve_preview_failed, Toast.LENGTH_SHORT).show()
            }
        })
        // O ExoPlayer só monta o processador de efeitos se já houver uma lista de efeitos quando
        // o vídeo começa (no primeiro "enable" do renderizador). Trocar a lista com o vídeo em
        // andamento trava a prévia (sobretudo girar, que muda o tamanho do quadro); por isso
        // girar e recortar recriam o player (restartPlayer) e o resto é lido a cada quadro.
        effectsKey = effectsKeyNow()
        effectsOn = false
        if (!previewFailed) runCatching {
            liveFx.update(pieceSeg()?.fx ?: clip?.segAt(wave.playheadMs)?.fx ?: SegFx())
            p.setVideoEffects(liveFx.effects(fx, !cropEditing))
            effectsOn = true
        }.onFailure { DiagLog.error("efeitos na prévia", it) }
        rebuildPlaylist()
        applyPreview()
        wave.removeCallbacks(tick)
        wave.post(tick)
    }

    private fun effectsKeyNow() = listOf(fx.rotation, fx.crop?.toList(), cropEditing).toString()

    /** Recria o player da prévia (com a lista de efeitos nova) no mesmo ponto. */
    private fun restartPlayer() {
        val old = player ?: return
        val at = currentSrcMs()
        val playing = old.isPlaying
        player = null
        old.release()
        if (at != null) {
            if (at.first != sel && at.first in clips.indices) {
                sel = at.first
                showClip()
            }
            wave.playheadMs = at.second
        }
        startPlayer()
        if (playing) player?.play()
    }

    private var previewFailed = false
    private var lastPreviewError = 0L

    private fun rebuildPlaylist() {
        val p = player ?: return
        val at = currentSrcMs()
        val playing = p.isPlaying
        val list = ArrayList<Piece>()
        clips.forEachIndexed { i, c -> c.keep().forEach { list.add(Piece(i, it.r, it.seg)) } }
        pieces = list
        p.setMediaItems(list.map { pc ->
            val c = clips[pc.clip]
            // Imagem: fica na tela pelo tempo do trecho (a prévia mostra stillView por cima).
            if (c.info.image) return@map MediaItem.Builder().setUri(c.src.uri).setImageDurationMs(pc.r.last + 1 - pc.r.first).build()
            MediaItem.Builder().setUri(c.src.uri)
                .setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder().setStartPositionMs(pc.r.first).setEndPositionMs(pc.r.last + 1).build(),
                ).build()
        })
        p.prepare()
        val (ci, ms) = at ?: (sel to wave.playheadMs)
        seekTo(ci, ms)
        if (playing) p.play()
        applyPreview()
    }

    /** Clipe e posição no arquivo do que está na tela. */
    private fun currentSrcMs(): Pair<Int, Long>? {
        val p = player ?: return null
        val pc = pieces.getOrNull(p.currentMediaItemIndex) ?: return null
        return pc.clip to (pc.r.first + p.currentPosition).coerceAtMost(pc.r.last)
    }

    private fun seekTo(ci: Int, ms: Long) {
        val p = player ?: return
        if (pieces.isEmpty()) return
        var idx = pieces.indexOfFirst { it.clip == ci && it.r.last >= ms }
        if (idx < 0) idx = pieces.indexOfLast { it.clip == ci }.coerceAtLeast(0)
        val pc = pieces[idx]
        val changed = idx != p.currentMediaItemIndex
        p.seekTo(idx, (ms - pc.r.first).coerceIn(0, pc.r.last - pc.r.first))
        syncMusic()
        if (changed) {
            applyPreview()
            refreshShown()
        }
    }

    private fun outputMs(): Long {
        val p = player ?: return 0
        var t = 0L
        for (i in 0 until p.currentMediaItemIndex.coerceAtMost(pieces.size)) t += ((pieces[i].r.last - pieces[i].r.first + 1) / pieces[i].seg.fx.speed).toLong()
        val sp = pieces.getOrNull(p.currentMediaItemIndex)?.seg?.fx?.speed ?: 1f
        return t + (p.currentPosition / sp).toLong()
    }

    private fun syncMusic() {
        val m = music ?: return
        val d = m.duration
        if (d <= 0) return
        m.seekTo(outputMs() % d)
    }

    private fun togglePlay() {
        val p = player ?: return
        if (p.isPlaying) {
            p.pause()
            return
        }
        if (p.playbackState == Player.STATE_ENDED) seekTo(0, pieces.firstOrNull()?.r?.first ?: 0)
        p.play()
    }

    private fun pausePlayer() {
        player?.pause()
        music?.pause()
    }

    private fun playFromStart() {
        val first = pieces.firstOrNull() ?: return
        if (first.clip != sel) selectClip(first.clip)
        wave.playheadMs = first.r.first
        seekTo(first.clip, first.r.first)
        player?.play()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupHoldFast() {
        val hold = Runnable {
            fast = true
            fastWasPlaying = player?.isPlaying == true
            playBtn.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            applySpeed()
            player?.play()
            renderPlay()
        }
        playBtn.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.isPressed = true
                    v.postDelayed(hold, 350)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.isPressed = false
                    v.removeCallbacks(hold)
                    if (fast) {
                        fast = false
                        applySpeed()
                        if (!fastWasPlaying) pausePlayer()
                        renderPlay()
                    } else if (e.actionMasked == MotionEvent.ACTION_UP) {
                        togglePlay()
                    }
                }
            }
            true
        }
    }

    /** Segurar [v]: toca na velocidade [rate] (negativa = voltando) até soltar; toque = [tap]. */
    @SuppressLint("ClickableViewAccessibility")
    private fun slowHold(v: View, rate: Float, tap: () -> Unit) {
        var held = false
        val start = Runnable {
            held = true
            v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            startHold(rate)
        }
        v.setOnTouchListener { view, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (working) return@setOnTouchListener false
                    view.isPressed = true
                    held = false
                    view.postDelayed(start, 350)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    view.isPressed = false
                    view.removeCallbacks(start)
                    if (held) {
                        held = false
                        endHold()
                        renderPlay()
                    } else if (e.actionMasked == MotionEvent.ACTION_UP) tap()
                }
            }
            true
        }
    }

    private var lastPieceSeg = -1

    private val tick = object : Runnable {
        override fun run() {
            val p = player ?: return
            currentSrcMs()?.let { (ci, ms) ->
                if (p.isPlaying) {
                    if (ci != sel) selectClip(ci)
                    wave.playheadMs = ms
                    wave.follow(ms)
                    posText.text = VideoFragment.timeTenths(ms) + if (fast) "  ·  2×" else ""
                    val sid = pieceSeg()?.id ?: -1
                    if (sid != lastPieceSeg) {
                        lastPieceSeg = sid
                        if (curSeg() == null) renderAll()
                    }
                    // Textos com duração entram e saem enquanto toca.
                    if (overlays.any { it.timed || it.keys.size > 1 }) refreshShown()
                }
            }
            wave.postDelayed(this, if (overlays.any { it.keys.size > 1 }) 25 else 50)
        }
    }

    /** Trecho que está na prévia agora. */
    private fun pieceSeg(): Seg? = player?.let { pieces.getOrNull(it.currentMediaItemIndex)?.seg }

    private fun applySpeed() {
        val sp = pieceSeg()?.fx?.speed ?: 1f
        val k = if (holdRate > 0f) holdRate else if (fast) 2f else 1f
        player?.playbackParameters = PlaybackParameters(sp * k)
        music?.playbackParameters = PlaybackParameters(k)
    }

    /** O que já está aplicado na prévia (para não reiniciar os efeitos sem precisar). */
    private var effectsKey = ""
    private var redrawNudge = false
    private val liveFx = PreviewFx()

    /** Efeitos, velocidade e volumes do trecho na prévia (como ficará no arquivo). */
    private fun applyPreview() {
        val p = player ?: return
        val sf = pieceSeg()?.fx ?: SegFx()
        // Espelho e cores mudam sem trocar a lista (lidos a cada quadro); a lista só muda com
        // girar e recortar.
        val live = liveFx.update(sf)
        val key = effectsKeyNow()
        if (previewFailed) {
            effectsKey = key
        } else if (key != effectsKey) {
            restartPlayer()
            return
        } else if (live && !p.isPlaying) {
            // Parado: busca o mesmo quadro de novo para ele sair com o espelho e as cores novos
            // (o REDRAW do Media3 precisa de um cache que o ExoPlayer não liga). O ExoPlayer
            // ignora a busca para a posição exata em que já está, então alterna 1 ms.
            redrawNudge = !redrawNudge
            val pc = pieces.getOrNull(p.currentMediaItemIndex)
            val max = pc?.let { it.r.last - it.r.first } ?: Long.MAX_VALUE
            val at = p.currentPosition
            p.seekTo(p.currentMediaItemIndex, if (redrawNudge && at + 1 <= max) at + 1 else if (at >= 1) at - 1 else at + 1)
        }
        updateAspect()
        renderStill()
        applySpeed()
        p.volume = if (sf.mute || previewMuted) 0f else (sf.volume / 100f).coerceAtMost(1f)
        music?.volume = if (previewMuted) 0f else (fx.musicVolume / 100f).coerceAtMost(1f)
        overlayView.showOverlays = !cropEditing
    }

    private var stillKey: Any? = null
    @Volatile private var stillGen = 0
    /** Uma thread que some quando fica parada (não precisa ser encerrada ao fechar). */
    private val stillExec = java.util.concurrent.ThreadPoolExecutor(0, 1, 5, java.util.concurrent.TimeUnit.SECONDS, java.util.concurrent.LinkedBlockingQueue()) { r -> Thread(r, "ve-still") }
    /** Imagem-fonte em tamanho de tela (só usada na thread ve-still). */
    private var stillSrc: Pair<Uri, Bitmap>? = null

    /** Mostra a imagem do trecho em vista com os efeitos (feitos na CPU, em segundo plano). */
    private fun renderStill() {
        val p = player
        val pc = p?.let { pieces.getOrNull(it.currentMediaItemIndex) }
        val c = pc?.let { clips.getOrNull(it.clip) }
        if (pc == null || c == null || !c.info.image) {
            stillView.visibility = View.GONE
            stillKey = null
            return
        }
        stillView.visibility = View.VISIBLE
        val sf = pc.seg.fx
        val f = fx
        val withCrop = !cropEditing
        val lenses = liveLenses()
        val key = listOf(c.src.uri, f.rotation, f.crop?.toList(), withCrop, sf.rotation, sf.flipH, sf.flipV, sf.color, lenses)
        if (key == stillKey) return
        stillKey = key
        val gen = ++stillGen
        val app = requireContext().applicationContext
        val uri = c.src.uri
        stillExec.execute {
            if (gen != stillGen) return@execute
            val out = runCatching {
                val src = stillSrc?.takeIf { it.first == uri }?.second
                    ?: StillImage.load(app, uri, 1280).also { stillSrc = uri to it }
                StillImage.render(src, f, sf, withCrop).also { Lens.applyCpu(it, lenses) }
            }.onFailure { DiagLog.error("prévia da imagem", it) }.getOrNull()
            Bg.main.post { if (gen == stillGen && view != null && out != null) stillView.setImageBitmap(out) }
        }
    }

    /** Formato do quadro na tela: o do clipe em vista depois de girar (e recortar). */
    private fun updateAspect() {
        val p = player
        val c = p?.let { pieces.getOrNull(it.currentMediaItemIndex) }?.let { clips.getOrNull(it.clip) } ?: clip ?: return
        val (w, h) = Render.frameSize(c.info, if (cropEditing) fx.copy(crop = null) else fx)
        fit.aspect = w.toFloat() / h
    }

    private fun previewChanged() {
        // Uma mudança nova tenta de novo os efeitos que falharam antes.
        if (previewFailed) {
            previewFailed = false
            effectsKey = ""
        }
        wave.removeCallbacks(previewTask)
        wave.postDelayed(previewTask, 60)
    }

    private val previewTask = Runnable { if (view != null) applyPreview() }

    private fun startMusic(uri: Uri?) {
        music?.release()
        music = null
        if (uri == null) return
        val m = ExoPlayer.Builder(requireContext()).build()
        m.setMediaItem(MediaItem.fromUri(uri))
        m.repeatMode = Player.REPEAT_MODE_ONE
        m.prepare()
        m.volume = if (previewMuted) 0f else (fx.musicVolume / 100f).coerceAtMost(1f)
        music = m
        if (player?.isPlaying == true) {
            syncMusic()
            m.play()
        }
    }

    // ---- Ferramentas (painel da direita) ----

    private val presetChips = HashMap<Int, TextView>()
    private val cropChips = HashMap<Int, TextView>()
    private lateinit var invertBox: CheckBox
    private lateinit var muteBox: CheckBox
    private lateinit var cropDone: TextView
    private val sliders = ArrayList<Pair<SeekBar, () -> Int>>()
    private lateinit var speedLabel: TextView
    private lateinit var speedBar: SeekBar
    private lateinit var volLabel: TextView
    private lateinit var musicRow: LinearLayout
    private lateinit var musicName: TextView
    private lateinit var musicVolLabel: TextView
    private lateinit var overlayTools: LinearLayout
    private lateinit var thickLabel: TextView
    private lateinit var thickBar: SeekBar
    private lateinit var amountLabel: TextView
    private lateinit var amountBar: SeekBar
    private lateinit var overlayColors: View
    private lateinit var overlayFillChip: TextView
    private lateinit var overlayTextChip: TextView
    private lateinit var rotateChip: TextView
    private lateinit var flipChip: TextView
    private lateinit var colorBox: LinearLayout

    /** Espelhar: menu com horizontal e vertical (cada um liga e desliga). */
    private fun showFlipMenu(anchor: View) {
        val sf = shownFx()
        val m = android.widget.PopupMenu(requireContext(), anchor)
        m.menu.add(0, 1, 0, R.string.ve_flip_h).apply { isCheckable = true; isChecked = sf.flipH }
        m.menu.add(0, 2, 1, R.string.ve_flip_v).apply { isCheckable = true; isChecked = sf.flipV }
        m.setOnMenuItemClickListener {
            if (it.itemId == 1) {
                val v = !shownFx().flipH
                setSeg { s -> s.copy(flipH = v) }
            } else {
                val v = !shownFx().flipV
                setSeg { s -> s.copy(flipV = v) }
            }
            true
        }
        m.show()
    }
    private val colorLabels = ArrayList<Pair<TextView, () -> String>>()

    private fun buildPanel() {
        val ctx = requireContext()
        segTitle = TextView(ctx).apply {
            setTextColor(AMBER)
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(10), 0, 0)
        }
        panel.addView(segTitle)
        val tools = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        tools.addView(chip(getString(R.string.ve_add_clip)) { addPicker.launch(arrayOf("video/*", "image/*")) })
        tools.addView(chip(getString(R.string.ae_reset)) { reset() })
        panel.addView(hscroll(tools), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })

        // Exportar: vídeo, só o áudio ou GIF.
        panel.addView(label(getString(R.string.ve_export_area)))
        panel.addView(hscroll(LinearLayout(ctx).apply {
            addView(chip(getString(R.string.ve_export_video)) { askSave(convert = true) })
            addView(chip(getString(R.string.ve_export_audio)) { askExtractAudio() })
            addView(chip(getString(R.string.ve_export_frame)) { extractFrame() })
            addView(chip(getString(R.string.ve_export_gif)) { askGif() })
        }))

        // Girar e espelhar.
        panel.addView(label(getString(R.string.ve_rotate_title)))
        panel.addView(hscroll(LinearLayout(ctx).apply {
            rotateChip = chip(getString(R.string.ve_rotate)) { rotate() }
            addView(rotateChip)
            flipChip = chip(getString(R.string.ve_flip)) { showFlipMenu(flipChip) }
            addView(flipChip)
        }))

        // Recortar.
        panel.addView(label(getString(R.string.ve_crop_title)))
        val crops = LinearLayout(ctx)
        for ((id, name) in listOf(
            CROP_NONE to R.string.ve_crop_none, CROP_FREE to R.string.ve_crop_free, CROP_1_1 to R.string.ve_crop_1_1,
            CROP_9_16 to R.string.ve_crop_9_16, CROP_16_9 to R.string.ve_crop_16_9, CROP_4_5 to R.string.ve_crop_4_5,
        )) {
            val c = chip(getString(name)) { chooseCrop(id) }
            cropChips[id] = c
            crops.addView(c)
        }
        panel.addView(hscroll(crops))
        cropDone = chip(getString(R.string.ve_crop_done)) { endCrop() }.apply { visibility = View.GONE }
        panel.addView(cropDone, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(6) })

        // Cores: começa recolhido; tocar no título abre e fecha.
        colorBox = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        panel.addView(label(getString(R.string.ve_colors_title)))
        val more = small("").apply {
            setTextColor(AMBER)
            setPadding(0, dp(8), 0, dp(4))
        }
        fun renderMore() {
            more.text = getString(if (colorBox.visibility == View.VISIBLE) R.string.ve_colors_less else R.string.ve_colors_more)
        }
        renderMore()
        more.setOnClickListener {
            colorBox.visibility = if (colorBox.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            renderMore()
        }
        val presets = LinearLayout(ctx)
        for ((id, name) in listOf(
            ColorFx.PRESET_NONE to R.string.ve_preset_none, ColorFx.PRESET_BW to R.string.ve_preset_bw,
            ColorFx.PRESET_SEPIA to R.string.ve_preset_sepia, ColorFx.PRESET_VIVID to R.string.ve_preset_vivid,
            ColorFx.PRESET_COOL to R.string.ve_preset_cool, ColorFx.PRESET_WARM to R.string.ve_preset_warm,
            ColorFx.PRESET_FADED to R.string.ve_preset_faded,
        )) {
            val c = chip(getString(name)) { setSeg { it.copy(color = it.color.copy(preset = id)) } }
            presetChips[id] = c
            presets.addView(c)
        }
        panel.addView(hscroll(presets))
        panel.addView(more)
        panel.addView(colorBox)
        invertBox = check(getString(R.string.ve_invert)) { on -> setSeg { it.copy(color = it.color.copy(invert = on)) } }
        colorBox.addView(invertBox)
        colorSlider(R.string.ve_brightness, { shownFx().color.brightness }) { s, v -> s.copy(color = s.color.copy(brightness = v)) }
        colorSlider(R.string.ve_contrast, { shownFx().color.contrast }) { s, v -> s.copy(color = s.color.copy(contrast = v)) }
        colorSlider(R.string.ve_saturation, { shownFx().color.saturation }) { s, v -> s.copy(color = s.color.copy(saturation = v)) }
        colorSlider(R.string.ve_warmth, { shownFx().color.warmth }) { s, v -> s.copy(color = s.color.copy(warmth = v)) }
        colorSlider(R.string.ve_blacks, { shownFx().color.blacks }) { s, v -> s.copy(color = s.color.copy(blacks = v)) }
        colorSlider(R.string.ve_whites, { shownFx().color.whites }) { s, v -> s.copy(color = s.color.copy(whites = v)) }
        colorSlider(R.string.ve_shadows, { shownFx().color.shadows }) { s, v -> s.copy(color = s.color.copy(shadows = v)) }
        colorSlider(R.string.ve_red, { shownFx().color.red }) { s, v -> s.copy(color = s.color.copy(red = v)) }
        colorSlider(R.string.ve_green, { shownFx().color.green }) { s, v -> s.copy(color = s.color.copy(green = v)) }
        colorSlider(R.string.ve_blue, { shownFx().color.blue }) { s, v -> s.copy(color = s.color.copy(blue = v)) }

        // Velocidade.
        speedLabel = label("")
        panel.addView(speedLabel)
        speedBar = slider(SPEEDS.size - 1, SPEEDS.indexOf(100)) { i ->
            val v = SPEEDS[i]
            setSeg(slide = true) { it.copy(speed100 = v) }
        }
        sliders.add(speedBar to { SPEEDS.indexOf(shownFx().speed100).coerceAtLeast(0) })
        panel.addView(speedBar)

        // Som e música.
        panel.addView(label(getString(R.string.ve_audio_title)))
        muteBox = check(getString(R.string.ve_mute)) { on -> setSeg { it.copy(mute = on) } }
        panel.addView(muteBox)
        volLabel = small("")
        panel.addView(volLabel)
        val volBar = slider(40, 20) { v -> setSeg(slide = true) { it.copy(volume = v * 5) } }
        sliders.add(volBar to { shownFx().volume / 5 })
        panel.addView(volBar)
        panel.addView(hscroll(LinearLayout(ctx).apply {
            addView(chip(getString(R.string.ve_silence)) { askSilence() })
        }))
        musicRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        musicName = small("")
        musicRow.addView(chip(getString(R.string.ve_music)) { musicPicker.launch(arrayOf("audio/*")) })
        musicRow.addView(chip(getString(R.string.ve_music_remove)) { setMusicUri(null, null) })
        panel.addView(hscroll(musicRow), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        panel.addView(musicName)
        musicVolLabel = small("")
        panel.addView(musicVolLabel)
        val mvBar = slider(40, 12) { v -> setFx(fx.copy(musicVolume = v * 5), slide = true) }
        sliders.add(mvBar to { fx.musicVolume / 5 })
        panel.addView(mvBar)

        // Textos e formas.
        panel.addView(label(getString(R.string.ve_overlay_title)))
        panel.addView(hscroll(LinearLayout(ctx).apply {
            addView(chip(getString(R.string.ve_add_text)) { addText() })
            var shapes: TextView? = null
            shapes = chip(getString(R.string.ve_add_shapes)) { shapes?.let { showShapesMenu(it) } }
            addView(shapes)
            addView(chip(getString(R.string.ve_add_image)) { overlayImagePicker.launch(arrayOf("image/*")) })
            addView(chip(getString(R.string.ve_add_lens)) { addShape(Overlay.LENS) })
            addView(chip(getString(R.string.ve_add_blur)) { addShape(Overlay.BLUR) })
            addView(chip(getString(R.string.ve_add_pixel)) { addShape(Overlay.PIXEL) })
        }))
        overlayTools = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val colors = LinearLayout(ctx)
        overlayColors = colors
        for (c in OVERLAY_COLORS) {
            colors.addView(View(ctx).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(c)
                    setStroke(dp(1), 0xFF888888.toInt())
                }
                layoutParams = LinearLayout.LayoutParams(dp(30), dp(30)).apply { marginEnd = dp(8) }
                setOnClickListener { editOverlay { it.color = c } }
            })
        }
        overlayTools.addView(hscroll(colors), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        overlayTools.addView(hscroll(LinearLayout(ctx).apply {
            overlayFillChip = chip(getString(R.string.ve_overlay_fill)) { editOverlay { it.filled = !it.filled } }
            addView(overlayFillChip)
            overlayTextChip = chip(getString(R.string.ve_overlay_edit_text)) { editSelectedText() }
            addView(overlayTextChip)
            overlayFrontChip = chip(getString(R.string.ed_bring_front)) { restackOverlay(+1) }
            overlayBackChip = chip(getString(R.string.ed_send_back)) { restackOverlay(-1) }
            addView(overlayFrontChip)
            addView(overlayBackChip)
            addView(chip(getString(R.string.ve_overlay_delete)) { deleteOverlay() })
        }), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        thickLabel = small(getString(R.string.ve_ov_thickness))
        overlayTools.addView(thickLabel)
        thickBar = slider(40, 12) { v -> editOverlay { it.size = (v.coerceAtLeast(1)) * 0.005f } }
        overlayTools.addView(thickBar)
        amountLabel = small("")
        overlayTools.addView(amountLabel)
        amountBar = slider(100, 50) { v ->
            editOverlay { o ->
                o.amount = when (o.kind) {
                    Overlay.LENS -> 1.2f + v / 100f * 3.8f
                    Overlay.BLUR, Overlay.PIXEL -> v / 100f
                    else -> (v - 50) / 50f
                }
            }
            renderOverlayTools()
        }
        overlayTools.addView(amountBar)
        overlayTools.addView(small(getString(R.string.ve_overlay_hint)).apply { setPadding(0, dp(4), 0, 0) })
        panel.addView(overlayTools)

        note = small("").apply { setPadding(0, dp(12), 0, 0) }
        panel.addView(note)
        panel.addView(small(getString(R.string.ve_hint)).apply { setPadding(0, dp(10), 0, 0) })
        renderSegButtons()
    }

    private fun colorSlider(title: Int, get: () -> Int, set: (SegFx, Int) -> SegFx) {
        val l = small("")
        colorLabels.add(l to { getString(title, signed(get())) })
        colorBox.addView(l.apply { setPadding(0, dp(8), 0, 0) })
        val bar = slider(200, 100) { v -> setSeg(slide = true) { set(it, v - 100) } }
        sliders.add(bar to { get() + 100 })
        colorBox.addView(bar)
    }

    private fun signed(v: Int) = if (v > 0) "+$v" else v.toString()

    /** Muda os efeitos ([slide] = arrastando; o passo vai para o histórico ao soltar). */
    private fun setFx(n: VideoFx, slide: Boolean = false) {
        if (restoring || n == fx) return
        val musicChanged = n.musicUri != fx.musicUri
        fx = n
        if (musicChanged) startMusic(n.musicUri)
        if (!slide) commit()
        renderAll()
        previewChanged()
    }

    /**
     * Muda os efeitos do trecho escolhido ou, sem escolha, de todos os trechos ([change] recebe
     * os efeitos de cada um, para mexer só no que mudou). [slide] = arrastando.
     */
    private fun setSeg(slide: Boolean = false, change: (SegFx) -> SegFx) {
        if (restoring) return
        val targets = curSeg()?.let { listOf(it) } ?: clips.flatMap { it.segs }
        val stills = clips.filter { it.info.image }.flatMap { it.segs }.toSet()
        var any = false
        for (s in targets) {
            // Imagem não tem velocidade (a duração dela é escolhida à parte).
            val n = change(s.fx).let { if (s in stills) it.copy(speed100 = 100) else it }
            if (n != s.fx) {
                s.fx = n
                any = true
            }
        }
        if (!any) return
        if (!slide) commit()
        renderAll()
        refreshClips()
        previewChanged()
    }

    private fun rotate() {
        if (curSeg() != null) {
            setSeg { it.copy(rotation = (it.rotation + 90) % 360) }
        } else {
            setFx(fx.copy(rotation = (fx.rotation + 90) % 360, crop = null))
        }
    }

    // ---- Recorte ----

    private fun chooseCrop(id: Int) {
        val c = clip ?: return
        if (id == CROP_NONE) {
            cropEditing = false
            setFx(fx.copy(crop = null, cropAspect = CROP_NONE))
            renderCropMode()
            return
        }
        val (fw, fh) = Render.frameSize(c.info, fx.copy(crop = null))
        val a = aspectOf(id)
        val rect = OverlayView.centeredCrop(a, fw, fh)
        fx = fx.copy(crop = rect, cropAspect = id)
        startCrop()
        commit()
        renderAll()
    }

    private fun aspectOf(id: Int) = when (id) {
        CROP_1_1 -> 1f
        CROP_9_16 -> 9f / 16f
        CROP_16_9 -> 16f / 9f
        CROP_4_5 -> 4f / 5f
        else -> 0f
    }

    private fun startCrop() {
        val c = clip ?: return
        val (fw, fh) = Render.frameSize(c.info, fx.copy(crop = null))
        cropEditing = true
        overlayView.frameW = fw
        overlayView.frameH = fh
        overlayView.cropAspect = aspectOf(fx.cropAspect)
        overlayView.crop = (fx.crop ?: floatArrayOf(0f, 0f, 1f, 1f)).clone()
        overlayView.cropMode = true
        fit.aspect = fw.toFloat() / fh
        renderCropMode()
        applyPreview()
    }

    private fun endCrop() {
        cropEditing = false
        overlayView.cropMode = false
        renderCropMode()
        applyPreview()
        if (!effectsOn) renderAll()
    }

    override fun onCropChanged(done: Boolean) {
        if (!done) return
        fx = fx.copy(crop = overlayView.crop.clone())
        commit()
        renderNote()
    }

    private fun renderCropMode() {
        cropDone.visibility = if (cropEditing) View.VISIBLE else View.GONE
        cropChips.forEach { (id, v) -> styleChip(v, if (fx.crop == null) id == CROP_NONE else id == fx.cropAspect) }
    }

    // ---- Textos e formas ----

    /** Textos e formas do trecho em vista (o escolhido, ou o que está no seletor). */
    private var shown: List<Overlay> = emptyList()

    private fun ctxSegId(): Int = curSeg()?.id ?: pieceSeg()?.id ?: clip?.segAt(wave.playheadMs)?.id ?: -1

    private fun refreshShown() {
        if (view == null) return
        val id = ctxSegId()
        val t = outputMs()
        // Efeitos que acompanham o movimento: na posição deste momento.
        for (o in overlays) if (o.keys.isNotEmpty()) o.moveTo(t)
        val n = overlays.filter { it.shownIn(id) && it.activeAt(t) }
        if (n.size == shown.size && n.indices.all { n[it] === shown[it] }) {
            // Mesmos itens, mas os que acompanham o movimento mudaram de lugar.
            lensChanged()
            overlayView.invalidate()
            return
        }
        val keep = shown.getOrNull(selOverlay)
        shown = n
        overlayView.items = n
        lensChanged()
        selectOverlay(if (keep != null) n.indexOf(keep) else -1)
        overlayView.invalidate()
    }

    /** Novo texto ou forma: no trecho escolhido ou no vídeo inteiro. */
    private fun addOverlay(o: Overlay) {
        o.segs = curSeg()?.let { setOf(it.id) }
        overlays.add(o)
        refreshShown()
        selectOverlay(shown.indexOf(o))
        overlaysChanged()
    }

    private fun addText() {
        askText("") { t ->
            if (t.isBlank()) return@askText
            addOverlay(Overlay(Overlay.TEXT, text = t, size = 0.08f, x = 0.5f, y = 0.8f))
        }
    }

    /** Cópias das imagens sobrepostas (apagadas ao fechar o editor). */
    private val overlayFiles = ArrayList<File>()

    private val overlayImagePicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) addOverlayImage(uri)
    }

    /** Imagem por cima do vídeo: cópia PNG (mantém a transparência), centralizada. */
    private fun addOverlayImage(uri: Uri) {
        if (working) return
        val app = requireContext().applicationContext
        val out = File(VideoDraft.media(app, draftId), "ovl_" + System.nanoTime() + ".png")
        Bg.quiet<Pair<Int, Int>>({
            val b = Decode.image(app.contentResolver, uri, 1600) ?: throw java.io.IOException("imagem ilegível")
            try {
                out.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
                b.width to b.height
            } finally {
                b.recycle()
            }
        }) { r ->
            if (view == null) {
                out.delete()
                return@quiet
            }
            r.onSuccess { (iw: Int, ih: Int) ->
                overlayFiles.add(out)
                val fw: Int = if (overlayView.width > 0) overlayView.width else 16
                val fh: Int = if (overlayView.height > 0) overlayView.height else 9
                // Um terço da largura do quadro, sem distorcer (o maior lado cabe no quadro).
                var w = 0.35f
                var h = w * ih / iw * fw / fh
                if (h > 0.8f) {
                    w *= 0.8f / h
                    h = 0.8f
                }
                addOverlay(Overlay(Overlay.IMAGE, x = 0.5f, y = 0.5f, w = w, h = h, image = out.path))
            }.onFailure {
                out.delete()
                DiagLog.error("imagem sobreposta no editor de vídeo", it)
                Toast.makeText(app, R.string.ve_some_unsupported, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun showShapesMenu(anchor: View) {
        val m = android.widget.PopupMenu(requireContext(), anchor)
        m.menu.add(0, Overlay.RECT, 0, R.string.ve_shape_rect)
        m.menu.add(0, Overlay.OVAL, 1, R.string.ve_shape_oval)
        m.menu.add(0, Overlay.ARROW, 2, R.string.ve_shape_arrow)
        m.menu.add(0, Overlay.CURVE, 3, R.string.ve_shape_curve)
        m.menu.add(0, Overlay.LINE, 4, R.string.ve_shape_line)
        m.menu.add(0, Overlay.HEART, 5, R.string.ve_shape_heart)
        m.menu.add(0, Overlay.STAR, 6, R.string.ve_shape_star)
        m.setOnMenuItemClickListener {
            addShape(it.itemId)
            true
        }
        m.show()
    }

    private fun addShape(kind: Int) {
        val w = 0.25f
        // Quadrado, círculo, coração, estrela e lupa começam perfeitos (mesma medida em pixels).
        val fw = if (overlayView.width > 0) overlayView.width.toFloat() else 16f
        val fh = if (overlayView.height > 0) overlayView.height.toFloat() else 9f
        val square = Overlay.squarish(kind)
        val h = if (!square) 0.2f else (w * fw / fh).coerceAtMost(0.8f)
        val ww = if (!square) w else h * fh / fw
        val amount = when (kind) {
            Overlay.CURVE -> 0.3f
            Overlay.LENS -> Lens.DEFAULT_ZOOM
            Overlay.BLUR, Overlay.PIXEL -> Lens.DEFAULT_STRENGTH
            else -> 0f
        }
        val o = Overlay(kind, color = 0xFFF44336.toInt(), size = 0.06f, w = ww, h = h, amount = amount)
        if (Overlay.tracked(kind)) {
            // Começa neste quadro; o ⏭ leva para os seguintes e o ✕ encerra.
            pausePlayer()
            o.startMs = outputMs()
            o.mark(o.startMs)
        }
        addOverlay(o)
    }

    private fun editSelectedText() {
        val o = shown.getOrNull(selOverlay) ?: return
        if (o.kind != Overlay.TEXT) return
        askText(o.text) { t ->
            if (t.isBlank()) return@askText
            o.text = t
            overlaysChanged()
        }
    }

    private fun askText(initial: String, done: (String) -> Unit) {
        val ctx = requireContext()
        val input = EditText(ctx).apply {
            setText(initial)
            setSelection(initial.length)
            minLines = 1
            maxLines = 4
        }
        val d = AlertDialog.Builder(ctx)
            .setTitle(R.string.ve_text_title)
            .setView(FrameLayout(ctx).apply {
                setPadding(dp(20), dp(8), dp(20), 0)
                addView(input)
            })
            .setPositiveButton(android.R.string.ok) { _, _ -> done(input.text.toString().trimEnd()) }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        d.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        d.show()
    }

    private fun editOverlay(change: (Overlay) -> Unit) {
        val o = shown.getOrNull(selOverlay) ?: return
        change(o)
        overlaysChanged()
    }

    private lateinit var overlayFrontChip: TextView
    private lateinit var overlayBackChip: TextView

    /**
     * Uma camada para frente (+1) ou para trás (-1) entre os itens visíveis agora: passa por cima
     * (ou por baixo) do vizinho na tela. A ordem da lista é a de desenho.
     */
    private fun restackOverlay(dir: Int) {
        val o = shown.getOrNull(selOverlay) ?: return
        val other = shown.getOrNull(selOverlay + dir) ?: return
        overlays.remove(o)
        val at = overlays.indexOf(other)
        if (at < 0) {
            overlays.add(o)
        } else {
            overlays.add(if (dir > 0) at + 1 else at, o)
        }
        refreshShown()
        selectOverlay(shown.indexOf(o))
        overlaysChanged()
    }

    private fun deleteOverlay() {
        val o = shown.getOrNull(selOverlay) ?: return
        overlays.remove(o)
        selectOverlay(-1)
        refreshShown()
        overlaysChanged()
    }

    private fun selectOverlay(i: Int) {
        selOverlay = i
        overlayView.selected = i
        renderOverlayTools()
    }

    override fun onOverlayMagnet(on: Boolean) {
        Toast.makeText(requireContext(), if (on) R.string.ve_magnet_on else R.string.ve_magnet_off, Toast.LENGTH_SHORT).show()
    }

    override fun onOverlaySelected(index: Int) {
        selOverlay = index
        renderOverlayTools()
    }

    override fun onOverlayDelete(index: Int) {
        if (index != selOverlay) return
        val o = shown.getOrNull(index) ?: return
        val t = outputMs()
        if (!Overlay.tracked(o.kind) || t <= o.startMs + Overlay.KEY_NEAR_MS) {
            deleteOverlay()
            return
        }
        // Efeito que acompanha o movimento: encerrar aqui ou apagar só ele, inteiro.
        AlertDialog.Builder(requireContext())
            .setItems(arrayOf(getString(R.string.ve_track_end_here), getString(R.string.ve_track_delete_all))) { _, which ->
                if (which == 1) {
                    if (overlays.remove(o)) {
                        selectOverlay(-1)
                        refreshShown()
                        overlaysChanged()
                    }
                    return@setItems
                }
                // Termina neste quadro (o que veio antes fica).
                o.durMs = t - o.startMs
                o.keys.removeAll { it.t >= t - Overlay.KEY_NEAR_MS }
                Toast.makeText(requireContext(), R.string.ve_track_end, Toast.LENGTH_SHORT).show()
                refreshShown()
                overlaysChanged()
            }
            .show()
    }

    /** ⏭: guarda a posição deste quadro e vai para o próximo com o efeito no mesmo lugar. */
    override fun onOverlayNextFrame(index: Int) {
        val o = shown.getOrNull(index) ?: return
        val c = clip ?: return
        pausePlayer()
        val t = outputMs()
        o.mark(t)
        val step = (1000f / c.info.fps / curSpeedOf()).roundToInt().coerceAtLeast(1)
        if (o.durMs > 0 && t + 2 * step >= o.startMs + o.durMs) o.durMs = t + 2 * step - o.startMs
        stepFrame(1)
        refreshShown()
        overlaysChanged()
    }

    private var holdDur = 0L

    /** Segurar o ⏭: o vídeo toca normal com o efeito parado; ao soltar, pausa ali para ajustar. */
    override fun onOverlayHoldNext(index: Int, down: Boolean) {
        val o = shown.getOrNull(index) ?: return
        val p = player ?: return
        if (down) {
            o.mark(outputMs())
            // Sem fim antes da hora enquanto toca (o fim volta ao soltar, esticado se preciso).
            holdDur = o.durMs
            o.durMs = 0
            if (p.playbackState == Player.STATE_ENDED) return
            p.play()
            return
        }
        pausePlayer()
        if (holdDur > 0) o.durMs = maxOf(holdDur, outputMs() + 100 - o.startMs)
        holdDur = 0
        refreshShown()
        overlaysChanged()
    }

    private fun curSpeedOf(): Float = pieceSeg()?.fx?.speed?.takeIf { it > 0f } ?: 1f

    /**
     * Quando o item aparece: começo (início do vídeo, o seletor ou onde já está) e duração
     * (vazio = até o fim do vídeo).
     */
    override fun onOverlayDuration(index: Int) {
        val o = shown.getOrNull(index) ?: return
        val ctx = requireContext()
        val now = outputMs()
        val input = EditText(ctx).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
            if (o.durMs > 0) setText(secs(o.durMs).removeSuffix(" s"))
            selectAll()
        }
        val note = TextView(ctx).apply {
            text = getString(R.string.ve_ov_dur_hint)
            textSize = 13f
            alpha = 0.7f
        }
        val group = android.widget.RadioGroup(ctx)
        fun option(id: Int, text: String) = android.widget.RadioButton(ctx).apply {
            this.id = id
            this.text = text
            group.addView(this)
        }
        option(1, getString(R.string.ve_ov_start_zero))
        option(2, getString(R.string.ve_ov_start_here, VideoFragment.timeTenths(now)))
        val keep = o.startMs > 0 && kotlin.math.abs(o.startMs - now) >= 100
        if (keep) option(3, getString(R.string.ve_ov_start_keep, VideoFragment.timeTenths(o.startMs)))
        group.check(if (keep) 3 else if (o.startMs > 0) 2 else 1)
        val summary = when {
            o.durMs > 0 -> getString(R.string.ve_ov_sum_range, VideoFragment.timeTenths(o.startMs), VideoFragment.timeTenths(o.startMs + o.durMs), secs(o.durMs))
            o.startMs > 0 -> getString(R.string.ve_ov_sum_from, VideoFragment.timeTenths(o.startMs))
            else -> getString(R.string.ve_ov_sum_all)
        }
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(TextView(ctx).apply {
                text = summary
                setPadding(0, 0, 0, dp(8))
            })
            addView(input)
            addView(note)
            addView(TextView(ctx).apply {
                text = getString(R.string.ve_ov_start_title)
                setPadding(0, dp(12), 0, 0)
            })
            addView(group)
        }
        val d = AlertDialog.Builder(ctx)
            .setTitle(R.string.ve_ov_dur_title)
            .setView(box)
            .setPositiveButton(android.R.string.ok, null)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        d.setOnShowListener {
            d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val txt = input.text.toString().trim().replace(',', '.')
                val ms = if (txt.isEmpty()) 0L else txt.toDoubleOrNull()?.let { (it * 1000).toLong() } ?: -1L
                if (ms != 0L && ms < 100) {
                    Toast.makeText(ctx, R.string.ve_ov_dur_bad, Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                d.dismiss()
                o.startMs = when (group.checkedRadioButtonId) {
                    1 -> 0L
                    2 -> now
                    else -> o.startMs
                }
                o.durMs = ms
                refreshShown()
                overlaysChanged()
            }
        }
        d.show()
    }

    /** Clipe, parte e onde ela começa no vídeo final (na ordem). */
    private class TimePart(val clip: Int, val part: Part, val outStart: Long)

    private fun timeline(): List<TimePart> {
        val out = ArrayList<TimePart>()
        var at = 0L
        clips.forEachIndexed { i, c ->
            for (p in c.keep()) {
                out.add(TimePart(i, p, at))
                at += p.outMs
            }
        }
        return out
    }

    /** Momento do vídeo final de [ms] (do arquivo) no clipe [ci]. */
    private fun outAt(tl: List<TimePart>, ci: Int, ms: Long): Long {
        val tp = tl.firstOrNull { it.clip == ci && ms >= it.part.r.first && ms <= it.part.r.last }
            ?: tl.lastOrNull { it.clip == ci && it.part.r.last < ms } ?: return 0
        return tp.outStart + ((ms.coerceIn(tp.part.r.first, tp.part.r.last) - tp.part.r.first) / tp.part.seg.fx.speed).toLong()
    }

    /** Momentos em que algum texto/forma entra ou sai (para dividir as partes na exportação). */
    private fun overlayCuts(ov: List<Overlay>): LongArray =
        ov.filter { it.timed }.flatMap { if (it.durMs > 0) listOf(it.startMs, it.startMs + it.durMs) else listOf(it.startMs) }
            .filter { it > 0 }.distinct().sorted().toLongArray()

    override fun onOverlayChanged(done: Boolean) {
        val o = shown.getOrNull(selOverlay)
        if (o != null && Overlay.tracked(o.kind)) {
            // Mexeu neste quadro: vira uma marca dele.
            o.mark(outputMs())
            lensChanged()
        }
        if (done) overlaysChanged()
    }

    /** Lupas do que está na tela agora (sem lupa enquanto recorta). */
    private fun liveLenses(): List<Lens> = if (cropEditing) emptyList() else Lens.at(shown, outputMs())

    private var lensRedraw = false

    /** Passa as lupas para a prévia e, parada, redesenha o quadro (no máximo ~12 vezes/s). */
    private fun lensChanged() {
        val l = liveLenses()
        if (l == liveFx.lens.lenses) return
        liveFx.lens.lenses = l
        if (clip?.info?.image == true) renderStill()
        val p = player ?: return
        if (p.isPlaying || lensRedraw) return
        lensRedraw = true
        wave.postDelayed({
            lensRedraw = false
            val q = player ?: return@postDelayed
            if (!q.isPlaying) {
                redrawNudge = !redrawNudge
                val pc = pieces.getOrNull(q.currentMediaItemIndex)
                val max = pc?.let { it.r.last - it.r.first } ?: Long.MAX_VALUE
                val at = q.currentPosition
                q.seekTo(q.currentMediaItemIndex, if (redrawNudge && at + 1 <= max) at + 1 else if (at >= 1) at - 1 else at + 1)
            }
        }, 80)
    }

    private fun overlaysChanged() {
        lane.refresh()
        lensChanged()
        overlayView.invalidate()
        commit()
        renderNote()
    }

    private fun renderOverlayTools() {
        val o = shown.getOrNull(selOverlay)
        overlayTools.visibility = if (o != null) View.VISIBLE else View.GONE
        if (o == null) return
        // Imagem e lupa não têm cor nem preenchimento; só texto tem "editar texto".
        val colored = Overlay.colored(o.kind)
        (overlayColors.parent as? View)?.visibility = if (colored) View.VISIBLE else View.GONE
        overlayFillChip.visibility = if (colored && o.kind !in setOf(Overlay.LINE, Overlay.ARROW, Overlay.CURVE)) View.VISIBLE else View.GONE
        overlayTextChip.visibility = if (o.kind == Overlay.TEXT) View.VISIBLE else View.GONE
        overlayFrontChip.alpha = if (selOverlay < shown.size - 1) 1f else 0.4f
        overlayBackChip.alpha = if (selOverlay > 0) 1f else 0.4f
        val stroked = Overlay.stroked(o.kind)
        thickLabel.visibility = if (stroked) View.VISIBLE else View.GONE
        thickBar.visibility = thickLabel.visibility
        if (stroked) thickBar.progress = (o.size / 0.005f).roundToInt().coerceIn(1, 40)
        val amt = o.kind == Overlay.CURVE || Overlay.tracked(o.kind)
        amountLabel.visibility = if (amt) View.VISIBLE else View.GONE
        amountBar.visibility = amountLabel.visibility
        if (o.kind == Overlay.LENS) {
            amountLabel.text = getString(R.string.ve_ov_zoom, String.format(java.util.Locale.getDefault(), "%.1f", o.amount))
            amountBar.progress = ((o.amount - 1.2f) / 3.8f * 100).roundToInt().coerceIn(0, 100)
        } else if (o.kind == Overlay.BLUR || o.kind == Overlay.PIXEL) {
            amountLabel.text = getString(R.string.ve_ov_strength)
            amountBar.progress = (o.amount * 100).roundToInt().coerceIn(0, 100)
        } else if (o.kind == Overlay.CURVE) {
            amountLabel.text = getString(R.string.ve_ov_curve)
            amountBar.progress = (o.amount * 50 + 50).roundToInt().coerceIn(0, 100)
        }
    }

    // ---- Música ----

    private fun setMusic(uri: Uri) {
        val ctx = requireContext()
        var name: String? = null
        runCatching {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) name = c.getString(0)
            }
        }
        setMusicUri(uri, name ?: getString(R.string.ve_music_default))
    }

    private fun setMusicUri(uri: Uri?, name: String?) {
        setFx(fx.copy(musicUri = uri, musicName = name))
    }

    // ---- Desfazer / refazer ----

    private class ClipState(val clip: Clip, val start: Long, val end: Long, val segs: List<Seg>)

    private class Snap(val clips: List<ClipState>, val fx: VideoFx, val overlays: List<Overlay>) {
        fun same(o: Snap): Boolean {
            if (fx != o.fx || clips.size != o.clips.size || overlays.size != o.overlays.size) return false
            for (i in clips.indices) {
                val a = clips[i]
                val b = o.clips[i]
                if (a.clip !== b.clip || a.start != b.start || a.end != b.end || a.segs.size != b.segs.size) return false
                if (a.segs.indices.any { !a.segs[it].same(b.segs[it]) }) return false
            }
            return overlays.indices.all { overlays[it].same(o.overlays[it]) }
        }
    }

    private val history = ArrayList<Snap>()
    private var histPos = -1
    private var restoring = false
    private var sliding = false

    private fun snap() = Snap(
        clips.map { c -> ClipState(c, c.startMs, c.endMs, c.segs.map { it.copy() }) },
        fx, overlays.map { it.copy() },
    )

    private fun commit() {
        if (restoring || histPos < 0 || sliding) return
        val now = snap()
        if (history[histPos].same(now)) return
        while (history.size > histPos + 1) history.removeAt(history.size - 1)
        history.add(now)
        if (history.size > 200) history.removeAt(0)
        histPos = history.size - 1
        renderUndo()
        saveDraft()
    }

    private fun undo() {
        if (histPos <= 0 || working) return
        histPos--
        restore(history[histPos])
    }

    private fun redo() {
        if (histPos >= history.size - 1 || working) return
        histPos++
        restore(history[histPos])
    }

    private fun restore(s: Snap) {
        try { restoreSnap(s) } finally { saveDraft() }
    }

    private fun restoreSnap(s: Snap) {
        restoring = true
        try {
            val cur = clips.firstOrNull { it === clip }
            clips.clear()
            s.clips.forEach { st ->
                st.clip.startMs = st.start
                st.clip.endMs = st.end
                st.clip.segs.clear()
                st.segs.forEach { st.clip.segs.add(it.copy()) }
                clips.add(st.clip)
            }
            sel = clips.indexOf(cur).takeIf { it >= 0 } ?: 0
            val musicChanged = s.fx.musicUri != fx.musicUri
            fx = s.fx
            if (musicChanged) startMusic(fx.musicUri)
            overlays.clear()
            s.overlays.forEach { overlays.add(it.copy()) }
            selectOverlay(-1)
            shown = emptyList()
            if (cropEditing) endCrop()
            showClip()
            refreshShown()
            checkSameFormat()
            rebuildPlaylist()
            renderAll()
            applyPreview()
        } finally {
            restoring = false
        }
        renderUndo()
    }

    private fun renderUndo() {
        val u = histPos > 0
        val r = histPos in 0 until history.size - 1
        undoBtn.isEnabled = u
        undoBtn.alpha = if (u) 1f else 0.35f
        redoBtn.isEnabled = r
        redoBtn.alpha = if (r) 1f else 0.35f
    }

    // ---- Faixas de efeitos ----

    /** O que tem efeito no clipe à vista, e onde (ms do arquivo dele). */
    private fun effectRows(): List<EffectsLane.Row> {
        val c = clip ?: return emptyList()
        val out = ArrayList<EffectsLane.Row>()
        // Partes deste clipe com o começo de cada uma no vídeo final.
        val mine = ArrayList<Pair<Part, Long>>()
        var t = 0L
        clips.forEachIndexed { i, cl -> cl.keep().forEach { p -> if (i == sel) mine.add(p to t); t += p.outMs } }
        val total = t
        for (o in overlays) {
            val a = o.startMs
            val b = if (o.durMs > 0) o.startMs + o.durMs else total
            val rs = ArrayList<LongRange>()
            for ((p, os) in mine) {
                if (!o.shownIn(p.seg.id)) continue
                val x0 = maxOf(a, os)
                val x1 = minOf(b, os + p.outMs)
                if (x1 <= x0) continue
                val sp = p.seg.fx.speed
                val s0 = p.r.first + ((x0 - os) * sp).toLong()
                val s1 = p.r.first + ((x1 - os) * sp).toLong()
                rs.add(s0 until maxOf(s1, s0 + 1))
            }
            if (rs.isNotEmpty()) out.add(EffectsLane.Row(overlayLabel(o), overlayColor(o.kind), mergeRanges(rs), o))
        }
        fun segRow(label: Int, color: Int, has: (SegFx) -> Boolean) {
            val rs = c.segs.filter { !it.removed && has(it.fx) }
                .map { maxOf(it.from, c.startMs) until minOf(it.to, c.endMs) }
                .filter { !it.isEmpty() }
            if (rs.isNotEmpty()) out.add(EffectsLane.Row(getString(label), color, mergeRanges(rs), SEG_TAG))
        }
        segRow(R.string.ve_lane_colors, 0xFF80CBC4.toInt()) { !it.visualPlain }
        segRow(R.string.ve_lane_speed, 0xFF90CAF9.toInt()) { it.speed100 != 100 }
        segRow(R.string.ve_lane_sound, 0xFFCE93D8.toInt()) { it.mute || it.volume != 100 }
        val whole = listOf(c.startMs until c.endMs)
        if (fx.hasCrop || fx.rotation != 0) out.add(EffectsLane.Row(getString(R.string.ve_lane_frame), 0xFFBCAAA4.toInt(), whole, null))
        if (fx.musicUri != null) out.add(EffectsLane.Row(getString(R.string.ve_lane_music), 0xFFA5D6A7.toInt(), whole, null))
        return out
    }

    private fun mergeRanges(rs: List<LongRange>): List<LongRange> {
        val out = ArrayList<LongRange>()
        for (r in rs.sortedBy { it.first }) {
            val l = out.lastOrNull()
            if (l != null && r.first <= l.last + 2) out[out.size - 1] = l.first..maxOf(l.last, r.last) else out.add(r)
        }
        return out
    }

    private fun overlayLabel(o: Overlay): String = when (o.kind) {
        Overlay.TEXT -> "T " + o.text.replace('\n', ' ').take(18)
        Overlay.IMAGE -> getString(R.string.ve_lane_image)
        Overlay.LENS -> getString(R.string.ve_lane_lens)
        Overlay.BLUR -> getString(R.string.ve_lane_blur)
        Overlay.PIXEL -> getString(R.string.ve_lane_pixel)
        else -> getString(R.string.ve_lane_shape)
    }

    private fun overlayColor(kind: Int): Int = when (kind) {
        Overlay.TEXT -> 0xFFFFE082.toInt()
        Overlay.IMAGE -> 0xFFFFCC80.toInt()
        Overlay.LENS -> 0xFF81D4FA.toInt()
        Overlay.BLUR -> 0xFFB0BEC5.toInt()
        Overlay.PIXEL -> 0xFFEF9A9A.toInt()
        else -> 0xFFF48FB1.toInt()
    }

    /** Toque numa faixa: vai ao começo e escolhe o efeito (objeto ou trecho). */
    private fun pickEffect(row: EffectsLane.Row, ms: Long) {
        if (working) return
        pausePlayer()
        val c = clip ?: return
        val at = ms.coerceIn(c.startMs, (c.endMs - 1).coerceAtLeast(c.startMs))
        wave.playheadMs = at
        seekTo(sel, at)
        when (val tag = row.tag) {
            is Overlay -> {
                refreshShown()
                val i = shown.indexOf(tag)
                if (i >= 0) selectOverlay(i)
            }
            SEG_TAG -> if (c.segs.size > 1) selectSeg(c.segAt(at), seek = false) else refreshShown()
            else -> refreshShown()
        }
        wave.invalidate()
    }

    /** Tem edição ainda não exportada. */
    fun isEdited() = !saved && hasChanges()

    private fun hasChanges(): Boolean = clips.size > 1 || clips.any { it.edited } || fx != VideoFx() || overlays.isNotEmpty()

    private fun reset() {
        if (clips.isEmpty()) return
        val keep = clips.first()
        clips.drop(1).forEach { c -> thumbs.remove(c)?.close() }
        clips.clear()
        clips.add(keep)
        keep.resetSegs()
        sel = 0
        selSegId = -1
        overlays.clear()
        selectOverlay(-1)
        shown = emptyList()
        overlayView.items = shown
        if (cropEditing) endCrop()
        val hadMusic = fx.musicUri != null
        fx = VideoFx()
        if (hadMusic) startMusic(null)
        showClip()
        clipsChanged()
        applyPreview()
    }

    // ---- Desenho ----

    private fun renderAll() {
        if (view == null) return
        lane.refresh()
        restoring = true
        try {
            sliders.forEach { (bar, get) -> bar.progress = get() }
            invertBox.isChecked = shownFx().color.invert
            muteBox.isChecked = shownFx().mute
        } finally {
            restoring = false
        }
        val sf = shownFx()
        presetChips.forEach { (id, v) -> styleChip(v, sf.color.preset == id) }
        colorLabels.forEach { (l, text) -> l.text = text() }
        speedLabel.text = getString(R.string.ve_speed, speedText(sf.speed100))
        volLabel.text = getString(R.string.ve_volume, sf.volume)
        styleChip(flipChip, sf.flipH || sf.flipV)
        flipChip.text = getString(R.string.ve_flip) + (if (sf.flipH) " ↔" else "") + (if (sf.flipV) " ↕" else "")
        // Com um trecho escolhido, gira só ele; sem escolha, o vídeo inteiro (muda o formato).
        val rot = if (curSeg() != null) sf.rotation else fx.rotation
        rotateChip.text = when {
            curSeg() != null && rot == 0 -> getString(R.string.ve_rotate_seg)
            curSeg() != null -> getString(R.string.ve_rotate_seg_now, rot)
            rot == 0 -> getString(R.string.ve_rotate)
            else -> getString(R.string.ve_rotate_now, rot)
        }
        styleChip(rotateChip, rot != 0)
        renderSegButtons()
        musicName.text = fx.musicName?.let { getString(R.string.ve_music_name, it) } ?: getString(R.string.ve_music_none)
        musicVolLabel.text = getString(R.string.ve_music_volume, fx.musicVolume)
        musicVolLabel.alpha = if (fx.musicUri != null) 1f else 0.4f
        renderCropMode()
        renderOverlayTools()
        renderTimes()
        renderNote()
        onCutSelected(wave.selectedCut)
    }

    private fun speedText(s100: Int): String =
        String.format(java.util.Locale("pt", "BR"), if (s100 % 100 == 0) "%.0f×" else if (s100 % 10 == 0) "%.1f×" else "%.2f×", s100 / 100f)

    private fun renderTimes() {
        val c = clip ?: return
        val out = clips.sumOf { it.outMs() }
        times.text = getString(
            R.string.ae_times, VideoFragment.timeTenths(c.startMs), VideoFragment.timeTenths(c.endMs), VideoFragment.timeTenths(out),
        )
    }

    private fun renderPlay() {
        if (view == null) return
        val on = player?.isPlaying == true
        playBtn.setImageResource(if (on) R.drawable.ic_pause else R.drawable.ic_play)
        playBtn.contentDescription = getString(if (on) R.string.ae_pause else R.string.ae_preview)
        posText.setTextColor(if (fast) AMBER else Color.WHITE)
    }

    /** Corte rápido possível? (só cortes, girar em 90° e tirar o som, formatos que dá para copiar) */
    private fun losslessPossible(): Boolean {
        val parts = clips.flatMap { it.keep() }
        return parts.isNotEmpty() && fx.losslessOk && overlays.isEmpty() &&
            parts.all { it.seg.fx.copy(mute = false).isPlain } && (parts.all { it.seg.fx.mute } || parts.none { it.seg.fx.mute }) &&
            clips.all { FastCut.supports(it.info) } && (clips.size == 1 || sameFormat)
    }

    private fun renderNote() {
        if (!::note.isInitialized) return
        val parts = ArrayList<String>()
        parts.add(getString(if (losslessPossible()) R.string.ve_note_fast else R.string.ve_note_reencode))
        if (clips.any { it.info.hdr }) parts.add(getString(R.string.ve_note_hdr))
        if (clips.any { c -> c.segs.any { it.fx.volume > 100 } }) parts.add(getString(R.string.ve_note_boost))
        if (previewFailed) parts.add(getString(R.string.ve_note_preview))
        if (open?.source is DriveSource) parts.add(getString(R.string.ve_note_drive))
        note.text = parts.joinToString("\n\n")
    }

    private fun setBusy(text: String, cancellable: Boolean, background: Boolean = false, progress: Float = -1f) {
        working = true
        busyText.text = text
        busyCancel.visibility = if (cancellable) View.VISIBLE else View.GONE
        busyBackground.visibility = if (background) View.VISIBLE else View.GONE
        busyBar.visibility = if (progress >= 0) View.VISIBLE else View.GONE
        if (progress >= 0) busyBar.progress = (progress * 1000).toInt()
        busy.visibility = View.VISIBLE
    }

    private fun setIdle() {
        working = false
        busy.visibility = View.GONE
    }

    // ---- Salvar ----

    private fun canOverwrite(): Boolean {
        val s = clips.firstOrNull()?.src ?: return false
        return (s.item != null && s.source != null) || s.externalWritable
    }

    private fun askSave(convert: Boolean = false) {
        if (working || clips.isEmpty()) return
        if (cropEditing) endCrop()
        if (!convert && !hasChanges()) {
            Toast.makeText(requireContext(), R.string.ve_nothing, Toast.LENGTH_SHORT).show()
            return
        }
        if (VideoExport.busy) {
            Toast.makeText(requireContext(), R.string.ve_busy, Toast.LENGTH_LONG).show()
            return
        }
        pausePlayer()
        val items = arrayListOf(getString(R.string.ve_save_new))
        if (canOverwrite()) items.add(getString(R.string.ve_save_over))
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.ae_save_title)
            .setItems(items.toTypedArray()) { _, which -> askOptions(overwrite = which == 1) }
            .show()
    }

    // ---- Silêncios ----

    /** Acha as pausas do som do clipe e separa em trechos (para apagar, "tipo YouTube"). */
    private fun askSilence() {
        val c = clip ?: return
        if (working) return
        if (!c.info.hasAudio) {
            Toast.makeText(requireContext(), R.string.ve_silence_no_audio, Toast.LENGTH_SHORT).show()
            return
        }
        val opts = longArrayOf(400, 800, 1500)
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.ve_silence_title)
            .setItems(arrayOf(getString(R.string.ve_silence_short), getString(R.string.ve_silence_mid), getString(R.string.ve_silence_long))) { _, which ->
                findSilence(c, opts[which])
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun findSilence(c: Clip, minMs: Long) {
        pausePlayer()
        clearMark()
        val app = requireContext().applicationContext
        cancelled = false
        setBusy(getString(R.string.ve_silence_working), true, progress = 0f)
        Thread {
            val r = runCatching {
                AudioRender.levels({ it.setDataSource(app, c.src.uri, null) }, { cancelled }) { pr ->
                    Bg.main.post { if (view != null && working) busyBar.progress = (pr * 1000).toInt() }
                }
            }
            Bg.main.post {
                if (view == null) return@post
                setIdle()
                val levels = r.getOrElse { e ->
                    if (e !is java.util.concurrent.CancellationException) {
                        DiagLog.error("Editor de vídeo: procurar silêncio", e)
                        Toast.makeText(requireContext(), R.string.ve_silence_failed, Toast.LENGTH_LONG).show()
                    }
                    return@post
                }
                if (!clips.contains(c)) return@post
                applySilence(c, levels, minMs)
            }
        }.start()
    }

    private fun applySilence(c: Clip, levels: FloatArray, minMs: Long) {
        val pad = minOf(200L, minMs / 4)
        val found = AudioRender.silence(levels, c.startMs, c.endMs, true, minMs, pad)
        val ranges = ArrayList<LongRange>()
        if (found == null) {
            // Sem som nenhum: o clipe todo é silêncio.
            ranges.add(c.startMs until c.endMs)
        } else {
            val (ns, ne, cuts) = found
            if (ns - c.startMs >= minMs) ranges.add(c.startMs until ns)
            cuts.forEach { ranges.add(it[0] until it[1]) }
            if (c.endMs - ne >= minMs) ranges.add(ne until c.endMs)
        }
        // Só o que ainda está no resultado.
        val live = ranges.filter { r -> c.keep().any { p -> p.r.first < r.last && p.r.last > r.first } && r.last - r.first >= Clip.MIN_SEG }
        if (live.isEmpty()) {
            Toast.makeText(requireContext(), R.string.ae_silence_none, Toast.LENGTH_SHORT).show()
            return
        }
        for (r in live) {
            splitAt(c, r.first)
            splitAt(c, r.last + 1)
        }
        val silent = c.segs.filter { s -> !s.removed && live.any { r -> s.from >= r.first - 1 && s.to <= r.last + 2 } }
        val total = silent.sumOf { s -> (minOf(s.to, c.endMs) - maxOf(s.from, c.startMs)).coerceAtLeast(0) }
        selSegId = silent.firstOrNull()?.id ?: -1
        segsChanged()
        silent.firstOrNull()?.let { s -> wave.playheadMs = s.from; seekTo(sel, s.from) }
        val all = silent.size == c.keep().size && clips.size == 1
        val b = AlertDialog.Builder(requireContext())
            .setTitle(R.string.ve_silence_title)
            .setMessage(getString(R.string.ve_silence_found, silent.size, VideoFragment.timeTenths(total)))
            .setNegativeButton(R.string.ve_silence_keep, null)
        if (!all) b.setPositiveButton(R.string.ve_silence_delete) { _, _ ->
            silent.forEach { it.removed = true }
            selSegId = -1
            segsChanged()
            Toast.makeText(requireContext(), getString(R.string.ae_silence_done, VideoFragment.timeTenths(total)), Toast.LENGTH_LONG).show()
        }
        b.show()
    }

    // ---- Tela cheia ----

    private var fullExit: (() -> Unit)? = null
    private var previewMuted = false
    private var muteBtn: ImageButton? = null

    /** Prévia ocupando a tela toda: toque pausa/continua; botões discretos de som e de sair. */
    private fun enterFull() {
        if (fullExit != null || clips.isEmpty() || working) return
        if (cropEditing) endCrop()
        selectOverlay(-1)
        val ctx = requireContext()
        val root = requireView() as FrameLayout
        val parent = fit.parent as ViewGroup
        val idx = parent.indexOfChild(fit)
        val lp = fit.layoutParams
        parent.removeView(fit)
        val box = FrameLayout(ctx).apply {
            setBackgroundColor(Color.BLACK)
            isClickable = true
        }
        box.addView(fit, FrameLayout.LayoutParams(-1, -1))
        // Por cima da prévia: os objetos aparecem, mas não são editados aqui.
        // Quatro faixas lado a lado: toque pausa/continua; segurar toca rápido
        // (1: volta 4×, 2: volta 2×, 3: avança 2×, 4: avança 4×).
        val badge = TextView(ctx).apply {
            setTextColor(Color.WHITE)
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(14), dp(6), dp(14), dp(6))
            background = GradientDrawable().apply {
                cornerRadius = 18 * dp
                setColor(0x88000000.toInt())
            }
            visibility = View.GONE
        }
        val hideBadge = Runnable { badge.visibility = View.GONE }
        // Guia das faixas: aparece ao entrar e a cada toque, e some sozinho.
        val hints = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            alpha = 0f
            isClickable = false
        }
        val labels = arrayOf("◀◀" + "\n" + "4×", "◀" + "\n" + "2×", "▶" + "\n" + "2×", "▶▶" + "\n" + "4×")
        for (i in 0 until 4) {
            hints.addView(FrameLayout(ctx).apply {
                background = GradientDrawable().apply {
                    setColor(0x22FFFFFF)
                    setStroke(dp(1), 0x55FFFFFF)
                }
                addView(TextView(ctx).apply {
                    text = labels[i]
                    gravity = Gravity.CENTER
                    setTextColor(0xDDFFFFFF.toInt())
                    textSize = 20f
                    typeface = Typeface.DEFAULT_BOLD
                    setShadowLayer(4f, 0f, 1f, Color.BLACK)
                }, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
                addView(TextView(ctx).apply {
                    text = getString(R.string.ve_full_hold)
                    gravity = Gravity.CENTER
                    setTextColor(0xAAFFFFFF.toInt())
                    textSize = 12f
                    setShadowLayer(4f, 0f, 1f, Color.BLACK)
                }, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER).apply { topMargin = dp(56) })
                if (i == 0 || i == 3) addView(TextView(ctx).apply {
                    text = getString(if (i == 0) R.string.ve_full_back10 else R.string.ve_full_fwd10)
                    gravity = Gravity.CENTER
                    setTextColor(0xCCFFFFFF.toInt())
                    textSize = 13f
                    setShadowLayer(4f, 0f, 1f, Color.BLACK)
                }, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(32) })
            }, LinearLayout.LayoutParams(0, -1, 1f))
        }
        val hideHints = Runnable { hints.animate().alpha(0f).setDuration(400).start() }
        fun showHints(ms: Long) {
            hints.removeCallbacks(hideHints)
            hints.animate().cancel()
            hints.animate().alpha(1f).setDuration(150).start()
            hints.postDelayed(hideHints, ms)
        }
        box.addView(View(ctx).apply {
            var rate = 0f
            var held = false
            var lastUp = 0L
            var lastZone = -1
            var zone = 0
            val single = Runnable {
                togglePlay()
                showHints(1500)
            }
            val start = Runnable {
                held = true
                badge.text = when {
                    rate <= -4f -> "◀◀ 4×"
                    rate < 0f -> "◀ 2×"
                    rate >= 4f -> "4× ▶▶"
                    else -> "2× ▶"
                }
                badge.visibility = View.VISIBLE
                startHold(rate)
            }
            setOnTouchListener { v, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        zone = (e.x / v.width.coerceAtLeast(1) * 4).toInt().coerceIn(0, 3)
                        rate = floatArrayOf(-4f, -2f, 2f, 4f)[zone]
                        held = false
                        v.postDelayed(start, HOLD_MS)
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        v.removeCallbacks(start)
                        if (held) {
                            held = false
                            badge.visibility = View.GONE
                            endHold()
                        } else if (e.actionMasked == MotionEvent.ACTION_UP) {
                            // Dois toques do mesmo lado: ±10 s; um toque só: pausa/continua.
                            val now = android.os.SystemClock.uptimeMillis()
                            val side = zone / 2
                            if (now - lastUp < DOUBLE_TAP_MS && lastZone == side) {
                                v.removeCallbacks(single)
                                lastUp = 0
                                val fwd = side == 1
                                jumpOutput(if (fwd) 10_000 else -10_000)
                                badge.text = if (fwd) "+10 s ▶▶" else "◀◀ −10 s"
                                badge.visibility = View.VISIBLE
                                badge.removeCallbacks(hideBadge)
                                badge.postDelayed(hideBadge, 700)
                            } else {
                                lastUp = now
                                lastZone = side
                                v.postDelayed(single, DOUBLE_TAP_MS)
                            }
                        }
                    }
                }
                true
            }
        }, FrameLayout.LayoutParams(-1, -1))
        box.addView(hints, 1, FrameLayout.LayoutParams(-1, -1))
        // Embaixo: tempo atual / total e barra para arrastar (sempre à vista, discreta).
        val timeText = TextView(ctx).apply {
            setTextColor(0xDDFFFFFF.toInt())
            textSize = 13f
            setShadowLayer(4f, 0f, 1f, Color.BLACK)
            setPadding(dp(16), 0, dp(8), 0)
        }
        var dragging = false
        val bar = SeekBar(ctx).apply {
            max = 1000
            progressTintList = ColorStateList.valueOf(AMBER)
            thumbTintList = ColorStateList.valueOf(AMBER)
            progressBackgroundTintList = ColorStateList.valueOf(0x66FFFFFF)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, pr: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    val total = outputTotalMs()
                    jumpOutput(total * pr / 1000 - outputMs())
                    timeText.text = VideoFragment.time(total * pr / 1000) + " / " + VideoFragment.time(total)
                }
                override fun onStartTrackingTouch(sb: SeekBar) { dragging = true }
                override fun onStopTrackingTouch(sb: SeekBar) { dragging = false }
            })
        }
        val bottom = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(0x99000000.toInt(), 0x00000000),
            )
            setPadding(0, dp(16), dp(12), dp(8))
            addView(timeText)
            addView(bar, LinearLayout.LayoutParams(0, -2, 1f))
        }
        box.addView(bottom, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        val ticker = object : Runnable {
            override fun run() {
                if (fullExit == null || !bottom.isAttachedToWindow) return
                if (!dragging) {
                    val total = outputTotalMs()
                    val now = outputMs().coerceIn(0, total)
                    timeText.text = VideoFragment.time(now) + " / " + VideoFragment.time(total)
                    bar.progress = if (total > 0) (now * 1000 / total).toInt() else 0
                }
                bottom.postDelayed(this, 200)
            }
        }
        bottom.post(ticker)
        box.addView(badge, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = dp(20) })
        hints.post { showHints(3000) }
        fun faint(icon: Int, desc: Int, g: Int, onClick: () -> Unit) = iconButton(icon, desc, onClick).apply {
            alpha = 0.55f
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0x66000000)
            }
            layoutParams = FrameLayout.LayoutParams(dp(40), dp(40), g).apply { setMargins(dp(16), dp(16), dp(16), dp(16)) }
        }
        box.addView(faint(R.drawable.ic_close, R.string.ve_full_exit, Gravity.TOP or Gravity.START) { exitFull() })
        box.addView(faint(R.drawable.ic_fullscreen_edit, R.string.ve_full_edit, Gravity.BOTTOM or Gravity.END) {
            exitFull()
            enterEditFull()
        }.apply { (layoutParams as FrameLayout.LayoutParams).bottomMargin = dp(56) })
        val mute = faint(R.drawable.ic_volume_up, R.string.ve_preview_mute, Gravity.TOP or Gravity.END) { toggleMute() }
        muteBtn = mute
        box.addView(mute)
        updateMuteBtn()
        root.addView(box, FrameLayout.LayoutParams(-1, -1))
        val win = requireActivity().window
        val bars = androidx.core.view.WindowInsetsControllerCompat(win, box)
        bars.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars.hide(WindowInsetsCompat.Type.systemBars())
        box.requestFocus()
        fullExit = {
            bars.show(WindowInsetsCompat.Type.systemBars())
            box.removeView(fit)
            parent.addView(fit, idx, lp)
            root.removeView(box)
            muteBtn = null
        }
        if (player?.isPlaying != true) togglePlay()
    }

    /** Duração do resultado (ms), com as velocidades de cada trecho. */
    private fun outputTotalMs(): Long = pieces.sumOf { ((it.r.last - it.r.first + 1) / it.seg.fx.speed).toLong() }

    /** Pula [delta] ms no resultado (tela cheia, toque duplo). */
    private fun jumpOutput(delta: Long) {
        val p = player ?: return
        if (pieces.isEmpty()) return
        var want = (outputMs() + delta).coerceAtLeast(0)
        var idx = 0
        while (idx < pieces.size) {
            val pc = pieces[idx]
            val len = ((pc.r.last - pc.r.first + 1) / pc.seg.fx.speed).toLong()
            if (want < len || idx == pieces.size - 1) break
            want -= len
            idx++
        }
        val pc = pieces[idx]
        val pos = (want * pc.seg.fx.speed).toLong().coerceIn(0, pc.r.last - pc.r.first)
        val moved = idx != p.currentMediaItemIndex
        p.seekTo(idx, pos)
        if (moved) applyPreview()
        syncMusic()
        refreshShown()
    }

    /** Velocidade enquanto segura (negativa = voltando); 0 = normal. */
    private var holdRate = 0f
    private var holdWasPlaying = false

    private fun startHold(rate: Float) {
        val p = player ?: return
        holdWasPlaying = p.isPlaying
        holdRate = rate
        if (rate > 0f) {
            if (p.playbackState == Player.STATE_ENDED) return
            applySpeed()
            p.play()
            return
        }
        // O player não toca de trás para frente: pausa e vai voltando aos saltos.
        p.pause()
        music?.pause()
        wave.post(rewindStep)
    }

    private val rewindStep = object : Runnable {
        override fun run() {
            val p = player ?: return
            if (holdRate >= 0f || view == null) return
            if (p.playbackState != Player.STATE_BUFFERING) {
                val sp = pieceSeg()?.fx?.speed ?: 1f
                val step = (-holdRate * REWIND_TICK_MS * sp).toLong()
                var idx = p.currentMediaItemIndex
                var pos = p.currentPosition - step
                if (pos < 0 && idx > 0) {
                    idx--
                    val pc = pieces.getOrNull(idx)
                    pos = (pc?.let { it.r.last - it.r.first } ?: 0L) + pos
                }
                val moved = idx != p.currentMediaItemIndex
                p.seekTo(idx, pos.coerceAtLeast(0))
                if (moved) applyPreview()
                currentSrcMs()?.let { (ci, ms) ->
                    if (ci != sel) selectClip(ci)
                    wave.playheadMs = ms
                }
                refreshShown()
                if (idx == 0 && pos <= 0) return
            }
            wave.postDelayed(this, REWIND_TICK_MS)
        }
    }

    private fun endHold() {
        val p = player ?: return
        val back = holdRate < 0f
        holdRate = 0f
        wave.removeCallbacks(rewindStep)
        applySpeed()
        if (back) {
            syncMusic()
            if (holdWasPlaying) togglePlay()
        } else if (!holdWasPlaying) {
            p.pause()
            music?.pause()
        }
    }

    // ---- Tela cheia de edição ----

    /** Na tela cheia de edição (prévia grande, objetos editáveis, linha do tempo e ferramentas à mão). */
    private var editFull = false

    /**
     * Tela cheia para editar: a prévia ocupa quase toda a tela e continua aceitando mover,
     * redimensionar, recortar e os botões ✕ ⏱ ⏭ dos objetos. Embaixo ficam a linha do tempo,
     * as faixas dos efeitos e os controles de reprodução; as ferramentas abrem numa coluna ao lado.
     * As próprias views do editor são levadas para cá e devolvidas ao sair.
     */
    private fun enterEditFull() {
        if (fullExit != null || clips.isEmpty() || working) return
        val ctx = requireContext()
        val root = requireView() as FrameLayout
        val transport = playBtn.parent as? ViewGroup ?: return
        val tools = panel.parent as? View ?: return
        // Tira cada view do lugar guardando onde estava; devolve na ordem inversa.
        val moved = ArrayList<Triple<View, ViewGroup, Pair<Int, ViewGroup.LayoutParams>>>()
        fun take(v: View): View {
            val pr = v.parent as ViewGroup
            moved.add(Triple(v, pr, pr.indexOfChild(v) to v.layoutParams))
            pr.removeView(v)
            return v
        }
        val box = FrameLayout(ctx).apply {
            setBackgroundColor(Color.BLACK)
            isClickable = true
            isFocusable = true
        }
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        box.addView(col, FrameLayout.LayoutParams(-1, -1))
        val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        col.addView(row, LinearLayout.LayoutParams(-1, 0, 1f))
        row.addView(take(fit), LinearLayout.LayoutParams(0, -1, 1f))
        val sw = resources.displayMetrics.widthPixels
        val toolsW = minOf(dp(340), (sw * 0.42f).toInt())
        row.addView(take(tools), LinearLayout.LayoutParams(toolsW, -1))
        tools.visibility = if (editTools) View.VISIBLE else View.GONE

        val strip = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF101010.toInt())
            setPadding(dp(8), dp(2), dp(8), 0)
        }
        col.addView(strip, LinearLayout.LayoutParams(-1, -2))
        val timeline = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        timeline.addView(take(wave), LinearLayout.LayoutParams(-1, dp(56)))
        timeline.addView(take(lane), LinearLayout.LayoutParams(-1, -2))
        timeline.visibility = if (editTimeline) View.VISIBLE else View.GONE
        strip.addView(timeline, LinearLayout.LayoutParams(-1, -2))

        val ctl = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        ctl.addView(iconButton(R.drawable.ic_close, R.string.ve_full_exit) { exitFull() })
        ctl.addView(take(undoBtn))
        ctl.addView(take(redoBtn))
        ctl.addView(take(transport), LinearLayout.LayoutParams(0, -2, 1f))
        lateinit var timelineBtn: ImageButton
        lateinit var toolsBtn: ImageButton
        fun mark(b: ImageButton, on: Boolean) {
            b.imageTintList = ColorStateList.valueOf(if (on) AMBER else Color.WHITE)
        }
        timelineBtn = iconButton(R.drawable.ic_timeline, R.string.ve_full_timeline) {
            editTimeline = !editTimeline
            timeline.visibility = if (editTimeline) View.VISIBLE else View.GONE
            mark(timelineBtn, editTimeline)
        }
        toolsBtn = iconButton(R.drawable.ic_tune, R.string.ve_full_tools) {
            editTools = !editTools
            tools.visibility = if (editTools) View.VISIBLE else View.GONE
            mark(toolsBtn, editTools)
        }
        mark(timelineBtn, editTimeline)
        mark(toolsBtn, editTools)
        ctl.addView(timelineBtn)
        ctl.addView(toolsBtn)
        val mute = iconButton(R.drawable.ic_volume_up, R.string.ve_preview_mute) { toggleMute() }
        muteBtn = mute
        ctl.addView(mute)
        updateMuteBtn()
        strip.addView(ctl, LinearLayout.LayoutParams(-1, -2))

        // Barras do sistema escondidas; só o recorte da câmera é respeitado.
        ViewCompat.setOnApplyWindowInsetsListener(box) { _, wi ->
            val c = wi.getInsets(WindowInsetsCompat.Type.displayCutout())
            col.setPadding(c.left, c.top, c.right, c.bottom)
            wi
        }
        root.addView(box, FrameLayout.LayoutParams(-1, -1))
        ViewCompat.requestApplyInsets(box)
        val win = requireActivity().window
        val bars = androidx.core.view.WindowInsetsControllerCompat(win, box)
        bars.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars.hide(WindowInsetsCompat.Type.systemBars())
        box.requestFocus()
        editFull = true
        fullExit = {
            bars.show(WindowInsetsCompat.Type.systemBars())
            tools.visibility = View.VISIBLE
            for ((v, pr, at) in moved.asReversed()) {
                (v.parent as? ViewGroup)?.removeView(v)
                pr.addView(v, at.first.coerceAtMost(pr.childCount), at.second)
            }
            root.removeView(box)
            muteBtn = null
            view?.post { refreshClips() }
        }
    }

    /** Lembrados entre uma tela cheia de edição e outra. */
    private var editTimeline = true
    private var editTools = false

    private fun exitFull() {
        val f = fullExit ?: return
        if (holdRate != 0f) endHold()
        fullExit = null
        editFull = false
        pausePlayer()
        f()
        view?.requestFocus()
    }

    /** Só a prévia: não muda o som do arquivo exportado. */
    private fun toggleMute() {
        previewMuted = !previewMuted
        Toast.makeText(requireContext(), if (previewMuted) R.string.ve_muted else R.string.ve_unmuted, Toast.LENGTH_SHORT).show()
        updateMuteBtn()
        applyPreview()
    }

    private fun updateMuteBtn() {
        muteBtn?.setImageResource(if (previewMuted) R.drawable.ic_volume_off else R.drawable.ic_volume_up)
    }

    /** Lista dos atalhos de teclado do editor. */
    private fun showKeys() {
        val ctx = requireContext()
        val rows = resources.getStringArray(R.array.ve_keys_list)
        val sb = android.text.SpannableStringBuilder()
        rows.forEachIndexed { i, row ->
            val (k, v) = row.split("|", limit = 2).let { it[0] to it.getOrElse(1) { "" } }
            if (i > 0) sb.append('\n')
            val st = sb.length
            sb.append(k)
            sb.setSpan(android.text.style.StyleSpan(Typeface.BOLD), st, sb.length, 0)
            sb.append("   ").append(v)
        }
        AlertDialog.Builder(ctx)
            .setTitle(R.string.ve_keys)
            .setView(ScrollView(ctx).apply {
                addView(TextView(ctx).apply {
                    text = sb
                    textSize = 14f
                    setLineSpacing(dp(4).toFloat(), 1f)
                    setPadding(dp(24), dp(8), dp(24), dp(8))
                })
            })
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    /** Informações do clipe selecionado: arquivo, faixas e metadados. */
    private fun showDetails() {
        val clip = clips.getOrNull(sel) ?: clips.firstOrNull() ?: return
        val ctx = requireContext()
        val app = ctx.applicationContext
        Bg.quiet({ VideoDetails.read(app, clip.src, clip.info) }) { r ->
            if (!isAdded) return@quiet
            val sections = r.getOrNull() ?: return@quiet
            val box = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(20), dp(4), dp(20), dp(8))
            }
            for (s in sections) {
                box.addView(dlgLabel(s.title))
                val sb = android.text.SpannableStringBuilder()
                s.rows.forEachIndexed { i, (k, v) ->
                    if (i > 0) sb.append('\n')
                    val st = sb.length
                    sb.append(k).append(": ")
                    sb.setSpan(android.text.style.ForegroundColorSpan(0xFF999999.toInt()), st, sb.length, 0)
                    sb.append(v)
                }
                box.addView(TextView(ctx).apply {
                    text = sb
                    textSize = 14f
                    setTextIsSelectable(true)
                })
            }
            AlertDialog.Builder(ctx)
                .setTitle(if (clips.size > 1) getString(R.string.ve_info_n, clips.indexOf(clip) + 1) else getString(R.string.ve_info))
                .setView(ScrollView(ctx).apply { addView(box) })
                .setPositiveButton(android.R.string.ok, null)
                .show()
        }
    }

    /** Opções de exportação com a estimativa do tamanho. */
    private fun askOptions(overwrite: Boolean) {
        val ctx = requireContext()
        val lossless = losslessPossible()
        var opts = ExportOpts(precise = !lossless)
        val first = Render.base(clips)
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(4))
        }
        val modeFast = dlgChip(getString(R.string.ve_mode_fast))
        val modePrecise = dlgChip(getString(R.string.ve_mode_precise))
        val estimate = TextView(ctx).apply {
            textSize = 14f
            setPadding(0, dp(12), 0, 0)
        }
        val resChips = ArrayList<Pair<Int, TextView>>()
        val qChips = ArrayList<Pair<Int, TextView>>()
        val fmtChips = ArrayList<Pair<Boolean, TextView>>()
        val origChip = dlgChip(getString(R.string.ve_same_as_original))
        val srcHevc = first.videoMime == androidx.media3.common.MimeTypes.VIDEO_H265
        val srcFps = first.fps.roundToInt().coerceAtLeast(1)
        val sdr = CheckBox(ctx).apply {
            setText(R.string.ve_to_sdr)
            isChecked = true
        }
        var refresh: () -> Unit = {}
        if (lossless) {
            box.addView(dlgLabel(getString(R.string.ve_mode)))
            box.addView(hscrollDlg(LinearLayout(ctx).apply {
                addView(modeFast)
                addView(modePrecise)
            }))
            modeFast.setOnClickListener { opts = opts.copy(precise = false, shortSide = 0); refresh() }
            modePrecise.setOnClickListener { opts = opts.copy(precise = true); refresh() }
        } else {
            box.addView(TextView(ctx).apply {
                text = getString(R.string.ve_mode_reencode_only)
                textSize = 13f
            })
        }
        box.addView(dlgLabel(getString(R.string.ve_params)))
        box.addView(hscrollDlg(LinearLayout(ctx).apply { addView(origChip) }))
        origChip.setOnClickListener {
            opts = opts.copy(
                shortSide = 0, fps = 0, hevc = srcHevc, quality = 0, videoKbps = 0, targetMb = 0f,
                audio = ExportOpts.AUDIO_KEEP, audioKbps = 128, gopS = 1, precise = true,
            )
            refresh()
        }
        box.addView(dlgLabel(getString(R.string.ve_format)))
        val fmtRow = LinearLayout(ctx)
        for ((h, name) in listOf(false to R.string.ve_fmt_h264, true to R.string.ve_fmt_h265)) {
            val c = dlgChip(getString(name))
            c.setOnClickListener { opts = opts.copy(hevc = h, precise = true); refresh() }
            fmtChips.add(h to c)
            fmtRow.addView(c)
        }
        box.addView(hscrollDlg(fmtRow))
        box.addView(dlgLabel(getString(R.string.ve_resolution)))
        val resRow = LinearLayout(ctx)
        val short = minOf(Render.frameSize(first, fx).first, Render.frameSize(first, fx).second)
        for (s in listOf(0, 1080, 720, 480, 360, 240)) {
            if (s != 0 && s >= short) continue
            val c = dlgChip(if (s == 0) getString(R.string.ve_res_original, short) else getString(R.string.ve_res_p, s))
            c.setOnClickListener { opts = opts.copy(shortSide = s, precise = true); refresh() }
            resChips.add(s to c)
            resRow.addView(c)
        }
        box.addView(hscrollDlg(resRow))
        box.addView(dlgLabel(getString(R.string.ve_quality)))
        val qRow = LinearLayout(ctx)
        for ((q, name) in listOf(0 to R.string.ve_q_high, 1 to R.string.ve_q_medium, 2 to R.string.ve_q_low)) {
            val c = dlgChip(getString(name))
            c.setOnClickListener { opts = opts.copy(quality = q, precise = true); refresh() }
            qChips.add(q to c)
            qRow.addView(c)
        }
        qRow.addView(dlgChip(getString(R.string.ve_q_custom)).also { c ->
            c.setOnClickListener {
                val now = Render.videoBitrateFor(clips, fx, opts.copy(targetMb = 0f, videoKbps = 0)) / 1000
                opts = opts.copy(videoKbps = now.coerceIn(KBPS_MIN, KBPS_MAX), targetMb = 0f, precise = true)
                refresh()
            }
            qChips.add(3 to c)
        })
        box.addView(hscrollDlg(qRow))
        val kbpsLabel = small("")
        box.addView(kbpsLabel)
        val kbpsBar = SeekBar(ctx).apply {
            max = (KBPS_MAX - KBPS_MIN) / KBPS_STEP
            progressTintList = ColorStateList.valueOf(AMBER)
            thumbTintList = ColorStateList.valueOf(AMBER)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    opts = opts.copy(videoKbps = KBPS_MIN + p * KBPS_STEP, precise = true)
                    refresh()
                }
                override fun onStartTrackingTouch(sb: SeekBar) = Unit
                override fun onStopTrackingTouch(sb: SeekBar) = Unit
            })
        }
        box.addView(kbpsBar)

        // Tamanho alvo: a taxa do vídeo sai da conta (tamanho ÷ duração, menos o som). A barra vai
        // do menor tamanho possível (vídeo na taxa mínima) ao maior que ainda melhora algo
        // (qualidade alta, que já para na taxa do original), com os ajustes atuais.
        box.addView(dlgLabel(getString(R.string.ve_target)))
        val targetOff = dlgChip(getString(R.string.ve_target_off))
        val targetOn = dlgChip(getString(R.string.ve_target_on))
        box.addView(hscrollDlg(LinearLayout(ctx).apply {
            addView(targetOff)
            addView(targetOn)
        }))
        var tMin = 1f
        var tMax = 2f
        fun targetBounds(o: ExportOpts) {
            val base = o.copy(targetMb = 0f, precise = true)
            tMin = (Render.estimate(clips, fx, base.copy(videoKbps = 40)) / 1_000_000f).coerceAtLeast(0.1f)
            tMax = (Render.estimate(clips, fx, base.copy(videoKbps = 0, quality = 0)) / 1_000_000f).coerceAtLeast(tMin * 1.1f)
        }
        fun mbAt(p: Int) = tMin * Math.pow((tMax / tMin).toDouble(), p / TARGET_STEPS.toDouble()).toFloat()
        fun stepOf(mb: Float) = (Math.log((mb / tMin).toDouble()) / Math.log((tMax / tMin).toDouble()) * TARGET_STEPS).roundToInt().coerceIn(0, TARGET_STEPS)
        fun tidy(mb: Float) = if (mb < 10f) (mb * 10).roundToInt() / 10f else mb.roundToInt().toFloat()
        val targetLabel = small("")
        val targetBar = SeekBar(ctx).apply {
            max = TARGET_STEPS
            progressTintList = ColorStateList.valueOf(AMBER)
            thumbTintList = ColorStateList.valueOf(AMBER)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    opts = opts.copy(targetMb = tidy(mbAt(p)).coerceIn(tMin, tMax), precise = true)
                    refresh()
                }
                override fun onStartTrackingTouch(sb: SeekBar) = Unit
                override fun onStopTrackingTouch(sb: SeekBar) = Unit
            })
        }
        box.addView(targetLabel)
        box.addView(targetBar)
        targetOff.setOnClickListener { opts = opts.copy(targetMb = 0f, precise = true); refresh() }
        targetOn.setOnClickListener {
            if (opts.targetMb > 0f) return@setOnClickListener
            targetBounds(opts)
            // Começa no tamanho que sairia sem alvo.
            val now = Render.estimate(clips, fx, opts.copy(precise = true)) / 1_000_000f
            opts = opts.copy(targetMb = tidy(now.coerceIn(tMin, tMax)), precise = true)
            refresh()
        }

        val fpsLabel = dlgLabel("")
        box.addView(fpsLabel)
        val fpsBar = SeekBar(ctx).apply {
            max = srcFps - 1
            progress = srcFps - 1
            progressTintList = ColorStateList.valueOf(AMBER)
            thumbTintList = ColorStateList.valueOf(AMBER)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    val v = p + 1
                    opts = opts.copy(fps = if (v >= srcFps) 0 else v, precise = true)
                    refresh()
                }
                override fun onStartTrackingTouch(sb: SeekBar) = Unit
                override fun onStopTrackingTouch(sb: SeekBar) = Unit
            })
        }
        box.addView(fpsBar)

        // Som.
        box.addView(dlgLabel(getString(R.string.ve_sound)))
        val soundChips = ArrayList<Pair<Int, TextView>>()
        box.addView(hscrollDlg(LinearLayout(ctx).apply {
            for ((v, name) in listOf(ExportOpts.AUDIO_KEEP to R.string.ve_sound_keep, ExportOpts.AUDIO_MONO to R.string.ve_sound_mono, ExportOpts.AUDIO_NONE to R.string.ve_sound_none)) {
                val c = dlgChip(getString(name))
                c.setOnClickListener { opts = opts.copy(audio = v, precise = true); refresh() }
                soundChips.add(v to c)
                addView(c)
            }
        }))
        val akChips = ArrayList<Pair<Int, TextView>>()
        val akRow = hscrollDlg(LinearLayout(ctx).apply {
            for (k in listOf(128, 96, 64)) {
                val c = dlgChip(getString(R.string.ve_sound_kbps, k))
                c.setOnClickListener { opts = opts.copy(audioKbps = k, precise = true); refresh() }
                akChips.add(k to c)
                addView(c)
            }
        })
        akRow.layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) }
        box.addView(akRow)

        // Quadros-chave.
        box.addView(dlgLabel(getString(R.string.ve_gop)))
        val gopChips = ArrayList<Pair<Int, TextView>>()
        box.addView(hscrollDlg(LinearLayout(ctx).apply {
            for (g in listOf(1, 3, 5)) {
                val c = dlgChip(if (g == 1) getString(R.string.ve_gop_default) else getString(R.string.ve_gop_n, g))
                c.setOnClickListener { opts = opts.copy(gopS = g, precise = true); refresh() }
                gopChips.add(g to c)
                addView(c)
            }
        }))
        box.addView(small(getString(R.string.ve_gop_hint)))


        if (clips.any { it.info.hdr }) {
            box.addView(sdr)
            sdr.setOnCheckedChangeListener { _, on -> opts = opts.copy(toSdr = on); refresh() }
        }
        box.addView(estimate)
        val app = ctx.applicationContext
        val free = runCatching { StatFs(cacheDir(app).path).availableBytes }.getOrDefault(-1L)
        var enough = true
        refresh = {
            val fastMode = lossless && !opts.precise
            styleDlgChip(modeFast, fastMode)
            styleDlgChip(modePrecise, !fastMode)
            resChips.forEach { (s, c) -> styleDlgChip(c, !fastMode && opts.shortSide == s); c.alpha = if (fastMode) 0.5f else 1f }
            val targeted = opts.targetMb > 0f
            val qNow = if (opts.videoKbps > 0) 3 else opts.quality
            qChips.forEach { (q, c) -> styleDlgChip(c, !fastMode && !targeted && qNow == q); c.alpha = if (fastMode || targeted) 0.5f else 1f }
            val custom = opts.videoKbps > 0 && !targeted
            kbpsBar.visibility = if (custom) View.VISIBLE else View.GONE
            kbpsLabel.visibility = kbpsBar.visibility
            if (custom) {
                kbpsBar.progress = (opts.videoKbps - KBPS_MIN) / KBPS_STEP
                kbpsLabel.text = getString(R.string.ve_kbps, String.format(java.util.Locale.getDefault(), "%.2f", opts.videoKbps / 1000f))
            }
            styleDlgChip(targetOff, !fastMode && !targeted)
            styleDlgChip(targetOn, !fastMode && targeted)
            targetOff.alpha = if (fastMode) 0.5f else 1f
            targetOn.alpha = targetOff.alpha
            val showBar = targeted && !fastMode
            targetBar.visibility = if (showBar) View.VISIBLE else View.GONE
            targetLabel.visibility = targetBar.visibility
            if (showBar) {
                // Resolução, fps e som mudam os limites: o alvo fica dentro deles.
                targetBounds(opts)
                val inRange = opts.targetMb.coerceIn(tMin, tMax)
                if (inRange != opts.targetMb) opts = opts.copy(targetMb = inRange)
                targetBar.progress = stepOf(opts.targetMb)
                val f = { mb: Float -> if (mb < 10f) String.format(java.util.Locale.getDefault(), "%.1f", mb) else mb.roundToInt().toString() }
                targetLabel.text = getString(R.string.ve_target_range, f(opts.targetMb), f(tMin), f(tMax))
            }
            soundChips.forEach { (v, c) -> styleDlgChip(c, !fastMode && opts.audio == v); c.alpha = if (fastMode) 0.5f else 1f }
            akRow.visibility = if (opts.audio == ExportOpts.AUDIO_NONE) View.GONE else View.VISIBLE
            akChips.forEach { (k, c) -> styleDlgChip(c, !fastMode && opts.audioKbps == k); c.alpha = if (fastMode) 0.5f else 1f }
            gopChips.forEach { (g, c) -> styleDlgChip(c, !fastMode && opts.gopS == g); c.alpha = if (fastMode) 0.5f else 1f }
            fmtChips.forEach { (h, c) -> styleDlgChip(c, !fastMode && opts.hevc == h); c.alpha = if (fastMode) 0.5f else 1f }
            val fpsNow = if (opts.fps == 0) srcFps else opts.fps
            fpsBar.progress = fpsNow - 1
            fpsBar.isEnabled = !fastMode
            fpsBar.alpha = if (fastMode) 0.5f else 1f
            fpsLabel.text = getString(R.string.ve_fps_title) + ": " +
                if (opts.fps == 0) getString(R.string.ve_fps_original, srcFps) else getString(R.string.ve_fps_n, opts.fps)
            styleDlgChip(origChip, !fastMode && opts.shortSide == 0 && opts.hevc == srcHevc && opts.reencodeDefault)
            origChip.alpha = if (fastMode) 0.5f else 1f
            sdr.alpha = if (fastMode) 0.5f else 1f
            val est = if (fastMode) fastEstimate() else Render.estimate(clips, fx, opts)
            enough = free < 0 || free > est * 11 / 10 + (50L shl 20)
            val sb = StringBuilder(getString(R.string.ve_estimate, Formatter.formatShortFileSize(ctx, est)))
            if (free >= 0) sb.append("  ·  ").append(getString(R.string.ve_free, Formatter.formatShortFileSize(ctx, free)))
            if (fastMode) {
                sb.append("\n").append(getString(R.string.ve_fast_info))
                if (clips.any { it.info.hdr }) sb.append("\n").append(getString(R.string.ve_hdr_kept))
            } else {
                val (ow, oh) = Render.outSize(first, fx, opts)
                sb.append("\n").append(getString(R.string.ve_out_size, ow, oh))
                val want = Render.videoBitrateFor(clips, fx, opts)
                sb.append(" · ").append(getString(R.string.ve_kbps, String.format(java.util.Locale.getDefault(), "%.2f", want / 1_000_000f)))
                if (opts.targetMb > 0f && want < 400_000) sb.append("\n").append(getString(R.string.ve_target_low))
                if (lossless) sb.append("\n").append(getString(R.string.ve_precise_info))
            }
            if (!enough) sb.append("\n\n").append(getString(R.string.ve_no_space))
            estimate.text = sb
            estimate.setTextColor(if (enough) 0xFF888888.toInt() else 0xFFF44336.toInt())
        }
        refresh()
        val d = AlertDialog.Builder(ctx)
            .setTitle(R.string.ve_export_title)
            .setView(ScrollView(ctx).apply { addView(box) })
            .setPositiveButton(R.string.ve_continue, null)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        d.setOnShowListener {
            d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if (!enough) {
                    Toast.makeText(ctx, R.string.ve_no_space, Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                d.dismiss()
                val o = if (lossless) opts else opts.copy(precise = true)
                if (overwrite) confirmOverwrite(o) else askName(o)
            }
        }
        d.show()
    }

    /** Corte rápido: proporcional ao que fica de cada arquivo. */
    private fun fastEstimate(): Long = clips.sumOf { c ->
        val size = c.src.size.takeIf { it > 0 } ?: (c.info.bitrate.toLong() * c.info.durationMs / 8000)
        size * c.keptMs() / c.info.durationMs.coerceAtLeast(1)
    }

    /** Extensão do arquivo final. */
    private fun outExt(opts: ExportOpts): String =
        if (losslessPossible() && !opts.precise) FastCut.container(clips.first().info.videoMime, false).second else "mp4"

    private fun confirmOverwrite(opts: ExportOpts) {
        val s = clips.first().src
        val ext = outExt(opts)
        val srcExt = s.name.substringAfterLast('.', "").lowercase()
        val renamed = srcExt != ext && !(ext == "mp4" && srcExt in setOf("mov", "m4v", "qt"))
        val msg = StringBuilder(getString(R.string.ve_over_confirm))
        if (renamed && s.item != null) msg.append("\n\n").append(getString(R.string.ve_over_rename, s.name, stem(s.name) + "." + ext))
        if (s.source is DriveSource) msg.append("\n\n").append(getString(R.string.ed_save_over_drive))
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.ve_save_over)
            .setMessage(msg)
            .setPositiveButton(R.string.ve_save_over) { _, _ -> export(opts, null, null) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun stem(n: String) = n.substringBeforeLast('.', n)

    /** Nome e pasta do arquivo novo (pasta do original por padrão; "Trocar pasta…"). */
    private fun askName(opts: ExportOpts, typed: String? = null, dest: Downloads.Dest? = null, ext: String = outExt(opts), done: ((String, Downloads.Dest?) -> Unit)? = null) {
        val ctx = requireContext()
        val s = clips.first().src
        val sameDir = s.source != null && s.parentId != null
        if (dest == null && !sameDir) {
            // Sem pasta do original (veio de outro app): escolhe primeiro.
            DestPicker.pick(requireActivity(), android = false, title = R.string.ae_dest_title, here = R.string.dl_save_here) { picked ->
                if (isAdded) askName(opts, typed, picked, ext, done)
            }
            return
        }
        val name = typed ?: (stem(s.name) + getString(R.string.ve_copy_suffix) + "." + ext)
        val input = EditText(ctx).apply {
            setText(name)
            setSingleLine()
            setSelection(0, (name.length - ext.length - 1).coerceAtLeast(0))
        }
        val folder = TextView(ctx).apply {
            text = getString(R.string.ae_dest_folder, dest?.names?.replace("\n", " › ") ?: getString(R.string.ae_dest_same))
            textSize = 13f
            setPadding(0, dp(10), 0, 0)
        }
        val d = AlertDialog.Builder(ctx)
            .setTitle(R.string.ed_copy_title)
            .setView(LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(20), dp(8), dp(20), 0)
                addView(input)
                addView(folder)
            })
            .setPositiveButton(R.string.ed_save) { _, _ ->
                var chosen = input.text.toString().trim().replace('/', '_')
                if (chosen.isEmpty()) return@setPositiveButton
                if (!chosen.endsWith(".$ext", true)) chosen += ".$ext"
                if (done != null) done(chosen, dest) else export(opts, chosen, dest)
            }
            .setNeutralButton(R.string.ae_dest_change) { _, _ ->
                val keep = input.text.toString()
                DestPicker.pick(requireActivity(), android = false, title = R.string.ae_dest_title, here = R.string.dl_save_here) { picked ->
                    if (isAdded) askName(opts, keep, picked, ext, done)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        d.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        d.show()
    }

    /** Onde gravar o resultado: por cima do original, na pasta dele ou noutra pasta. */
    private class Target(val overwrite: Boolean, val name: String?, val dest: Downloads.Dest?)

    private fun export(opts: ExportOpts, newName: String?, dest: Downloads.Dest?) {
        val snapClips = snapClips()
        val f = fx
        val ov = overlays.map { it.copy() }
        val lossless = losslessPossible() && !opts.precise
        val target = Target(newName == null, newName, dest)
        val app = requireContext().applicationContext
        val ext = outExt(opts)
        val note = exportNote(snapClips, f, ov, opts, lossless, ext)
        runJob(R.string.ve_exporting, note) { job ->
            val out = File(cacheDir(app), "out_" + System.nanoTime() + "." + ext)
            try {
                if (lossless) {
                    val segs = snapClips.flatMap { c -> c.keepRanges().map { FastCut.Seg(c.src.uri, it.first, it.last + 1) } }
                    val first = snapClips.first().info
                    val muted = snapClips.flatMap { it.keep() }.all { it.seg.fx.mute }
                    FastCut.run(
                        app, segs, out, FastCut.container(first.videoMime, false).first, first.rotation + f.rotation,
                        video = true, audio = !muted, location = first.location, cancelled = { job.cancelled },
                    ) { job.progress = it * 0.9f }
                } else {
                    val single = snapClips.size == 1 && snapClips[0].keepRanges().size == 1
                    // Sem nada para recodificar além do corte (fps, qualidade, som... exigem passar por tudo).
                    val plain = f == VideoFx() && ov.isEmpty() && opts.shortSide == 0 && !opts.hevc && opts.reencodeDefault &&
                        snapClips.all { c -> c.keep().all { it.seg.fx.isPlain } } && snapClips.none { it.info.image } &&
                        !(snapClips[0].info.hdr && opts.toSdr)
                    val (ow, oh) = Render.outSize(Render.base(snapClips), f, opts)
                    val bmps = OverlayBitmaps(ov, ow, oh)
                    try {
                        // Corte preciso de um trecho só: recodifica só o começo (otimização do Media3).
                        val comp = if (single && plain) Render.composition(snapClips, f, opts, { _, _ -> null }, bare = true)
                        else Render.composition(snapClips, f, opts, bmps::get, bmps::key, cuts = overlayCuts(ov), lenses = bmps::lenses)
                        VideoExport.transform(
                            { l -> Render.transformer(app, snapClips, f, opts, single && plain, l) },
                            comp, out, job,
                        ) { job.progress = it * 0.9f }
                    } finally {
                        bmps.recycle()
                    }
                }
                job.check()
                if (out.length() <= 0 || VideoInfo.read(app, Uri.fromFile(out)) == null) throw java.io.IOException(app.getString(R.string.ve_bad_output))
                job.stage = R.string.ve_saving
                deliver(app, snapClips.first().src, out, target, ext, if (ext == "webm") "video/webm" else if (ext == "3gp") "video/3gpp" else "video/mp4", job)
            } finally {
                out.delete()
            }
        }
    }

    /**
     * O que a exportação tem (clipes, formato, efeitos e objetos), para o registro de erros.
     * Só números e tipos: nada de nomes de arquivos nem textos.
     */
    private fun exportNote(cl: List<Clip>, f: VideoFx, ov: List<Overlay>, opts: ExportOpts, lossless: Boolean, ext: String): String = runCatching {
        val b = StringBuilder()
        val imgs = cl.count { it.info.image }
        b.append("clipes: ").append(cl.size)
        if (imgs > 0) b.append(" (").append(imgs).append(" imagem)")
        cl.filter { !it.info.image }.forEachIndexed { i, c ->
            val n = c.info
            b.append("\n  vídeo ").append(i + 1).append(": ").append(n.width).append('x').append(n.height)
                .append(' ').append(n.videoMime).append(" ").append(String.format(java.util.Locale.US, "%.2f", n.fps)).append(" fps")
                .append(if (n.hdr) " HDR" else "").append(" · ").append(n.durationMs).append(" ms · partes ").append(c.keep().size)
            val sp = c.keep().map { it.seg.fx.speed100 }.distinct().filter { it != 100 }
            if (sp.isNotEmpty()) b.append(" · velocidade ").append(sp.joinToString("/"))
            if (c.keep().any { !it.seg.fx.color.isPlain }) b.append(" · cores")
        }
        val (ow, oh) = Render.outSize(Render.base(cl), f, opts)
        b.append("\nsaída: ").append(ext).append(' ').append(ow).append('x').append(oh)
            .append(" · lado menor ").append(if (opts.shortSide == 0) "original" else opts.shortSide.toString())
            .append(" · qualidade ").append(opts.quality).append(if (opts.hevc) " · HEVC" else "")
            .append(" · fps ").append(if (opts.fps == 0) "original" else opts.fps.toString())
            .append(if (opts.videoKbps > 0) " · " + opts.videoKbps + " kbps" else "")
            .append(if (opts.targetMb > 0f) " · alvo " + opts.targetMb + " MB" else "")
            .append(" · som ").append(listOf("normal", "mono", "sem")[opts.audio]).append(' ').append(opts.audioKbps).append(" kbps")
            .append(" · quadro-chave ").append(opts.gopS).append(" s")
            .append(if (opts.toSdr) "" else " · mantém HDR").append(if (lossless) " · sem recodificar" else "")
        b.append("\nvídeo: giro ").append(f.rotation).append(if (f.crop != null) " · recorte" else "").append(if (f.musicUri != null) " · música" else "")
        if (ov.isNotEmpty()) {
            val names = mapOf(
                Overlay.TEXT to "texto", Overlay.RECT to "retângulo", Overlay.OVAL to "círculo", Overlay.ARROW to "seta",
                Overlay.IMAGE to "imagem", Overlay.LINE to "linha", Overlay.HEART to "coração", Overlay.STAR to "estrela",
                Overlay.CURVE to "seta curva", Overlay.LENS to "lupa", Overlay.BLUR to "desfoque", Overlay.PIXEL to "pixelado",
            )
            b.append("\nobjetos: ").append(ov.groupBy { it.kind }.entries.joinToString(", ") { (k, l) ->
                (names[k] ?: "tipo $k") + " " + l.size + (if (Overlay.tracked(k)) " (marcas " + l.sumOf { it.keys.size } + ")" else "")
            })
            val timed = ov.count { it.timed }
            if (timed > 0) b.append(" · com tempo: ").append(timed)
        }
        b.toString()
    }.getOrElse { "resumo indisponível: " + it.javaClass.simpleName }

    /** Roda um trabalho em segundo plano e mostra o progresso aqui (se o editor estiver aberto). */
    private fun runJob(stage: Int, note: String = "", work: (VideoExport.Job) -> String) {
        val app = requireContext().applicationContext
        val j = VideoExport.Job { jb ->
            jb.stage = stage
            work(jb)
        }
        j.note = note
        j.onDone = { done -> onJobDone(app, done) }
        if (!VideoExport.start(app, j)) {
            Toast.makeText(app, R.string.ve_busy, Toast.LENGTH_LONG).show()
            return
        }
        job = j
        cancelled = false
        setBusy(getString(stage, 0), true, background = true, progress = 0f)
        wave.post(jobTick)
    }

    private val jobTick = object : Runnable {
        override fun run() {
            val j = job ?: return
            if (j.finished || view == null) return
            busyText.text = getString(j.stage, (j.progress * 100).toInt())
            busyBar.progress = (j.progress * 1000).toInt()
            wave.postDelayed(this, 250)
        }
    }

    private fun onJobDone(app: Context, j: VideoExport.Job) {
        if (view == null) return
        setIdle()
        job = null
        val e = j.error
        if (e != null) {
            if (e !is CancellationException) {
                AlertDialog.Builder(requireContext())
                    .setTitle(R.string.ve_failed_title)
                    .setMessage(errorText(app, e))
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
            }
            return
        }
        Toast.makeText(app, j.result ?: app.getString(R.string.ve_saved), Toast.LENGTH_LONG).show()
    }

    /** Fecha o editor e deixa a exportação continuar (notificação). */
    private fun leaveRunning() {
        job?.onDone = null
        saved = true
        close()
    }

    // ---- Quadro, GIF e áudio ----

    /** Cópia dos clipes e trechos (a exportação continua mesmo se a edição mudar). */
    private fun snapClips(): List<Clip> = clips.map { c ->
        Clip(c.src, c.info).also { n ->
            n.startMs = c.startMs
            n.endMs = c.endMs
            n.segs.clear()
            c.segs.forEach { n.segs.add(it.copy()) }
        }
    }

    /** Textos e formas desenhados uma vez por conjunto (cada trecho pode ter os seus). */
    private class OverlayBitmaps(val ov: List<Overlay>, val w: Int, val h: Int) {
        private val cache = HashMap<String, Bitmap?>()
        fun key(s: Seg, t: Long) = ov.indices.filter { ov[it].shownIn(s.id) && ov[it].activeAt(t) }.joinToString(",")
        fun get(s: Seg, t: Long): Bitmap? = cache.getOrPut(key(s, t)) { Overlays.bitmap(w, h, ov.filter { it.shownIn(s.id) && it.activeAt(t) }) }
        fun recycle() = cache.values.forEach { it?.recycle() }
        fun lenses(s: Seg): ((Long) -> List<Lens>)? {
            val l = ov.filter { Overlay.tracked(it.kind) && it.shownIn(s.id) }
            return if (l.isEmpty()) null else { t -> Lens.at(l, t) }
        }
    }

    /** Pasta do original quando houver; senão o seletor. [done] null = pasta do original. */
    private fun pickFolder(done: (Downloads.Dest?) -> Unit) {
        val s = clips.first().src
        if (s.source != null && s.parentId != null) done(null)
        else DestPicker.pick(requireActivity(), android = false, title = R.string.ae_dest_title, here = R.string.dl_save_here) { if (isAdded) done(it) }
    }

    /** Quadro atual como foto (com girar, recortar, cores e textos do trecho), em JPEG. */
    private fun extractFrame() {
        val c = clip ?: return
        if (working) return
        pausePlayer()
        val at = here()
        val f = fx
        val sg = c.segAt(at)
        val segFx = sg.fx
        val tNow = outAt(timeline(), sel, at)
        val ov = overlays.filter { it.shownIn(sg.id) && it.activeAt(tNow) }.map { it.copy() }
        val app = requireContext().applicationContext
        pickFolder { dest ->
            setBusy(getString(R.string.ve_frame_working), false)
            Thread {
                val r = runCatching {
                    val out = File(cacheDir(app), "frame_" + System.nanoTime() + ".jpg")
                    try {
                        val bmp = if (c.info.image) StillImage.load(app, c.src.uri, 4096).let { s -> StillImage.render(s, f, segFx, true).also { if (it !== s) s.recycle() } }
                        else Frames(app, c.src.uri, Render.visual(f, segFx, true)).use { it.get(at) }
                        val b = if (bmp.isMutable) bmp else bmp.copy(Bitmap.Config.ARGB_8888, true).also { bmp.recycle() }
                        Lens.applyCpu(b, Lens.at(ov, tNow))
                        if (ov.isNotEmpty()) Overlays.draw(Canvas(b), b.width, b.height, ov)
                        out.outputStream().use { o -> b.compress(Bitmap.CompressFormat.JPEG, 95, o) }
                        b.recycle()
                        val name = stem(c.src.name) + "_" + VideoFragment.timeTenths(at).replace(':', '-').replace('.', '-') + ".jpg"
                        deliverNew(app, c.src, out, name, dest, "image/jpeg", null).name
                    } finally {
                        out.delete()
                    }
                }
                Bg.main.post {
                    if (view == null) return@post
                    setIdle()
                    r.onSuccess { Toast.makeText(app, app.getString(R.string.ve_frame_saved, it), Toast.LENGTH_LONG).show() }
                        .onFailure {
                            DiagLog.error("extrair quadro", it)
                            Toast.makeText(app, errorText(app, it), Toast.LENGTH_LONG).show()
                        }
                }
            }.start()
        }
    }

    /** Partes para o GIF: o trecho escolhido ou o que fica do clipe atual. */
    private fun gifParts(c: Clip): List<Part> {
        val s = curSeg()
        return if (s != null) listOf(Part(s.from until s.to, s.copy())) else c.keep().map { Part(it.r, it.seg.copy()) }
    }

    private fun askGif() {
        val c = clip ?: return
        if (working) return
        if (VideoExport.busy) {
            Toast.makeText(requireContext(), R.string.ve_busy, Toast.LENGTH_LONG).show()
            return
        }
        pausePlayer()
        val parts = gifParts(c)
        if (parts.isEmpty()) return
        val dur = parts.sumOf { it.outMs }
        val widths = intArrayOf(320, 480, 640)
        val labels = widths.map { getString(R.string.ve_gif_width, it) }.toTypedArray()
        AlertDialog.Builder(requireContext())
            .setTitle(getString(if (curSeg() != null) R.string.ve_gif_title_seg else R.string.ve_gif_title, VideoFragment.timeTenths(minOf(dur, GIF_MAX_MS))))
            .setItems(labels) { _, which ->
                val ext = "gif"
                askName(ExportOpts(), stem(c.src.name) + "." + ext, null, ext) { name, dest -> makeGif(c, parts, widths[which], name, dest) }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun makeGif(c: Clip, parts: List<Part>, width: Int, name: String, dest: Downloads.Dest?) {
        val app = requireContext().applicationContext
        val f = fx
        val ov = overlays.map { it.copy() }
        val tl = timeline()
        val ci = clips.indexOf(c)
        val (fw, fh) = Render.frameSize(c.info, f)
        val gw = minOf(width, fw) and 1.inv()
        val gh = ((gw.toFloat() * fh / fw).roundToInt() and 1.inv()).coerceAtLeast(2)
        runJob(R.string.ve_gif_working, "tipo: GIF") { job ->
            val out = File(cacheDir(app), "gif_" + System.nanoTime() + ".gif")
            try {
                val fps = 10
                // Momentos de cada quadro, por parte (cada uma com a sua velocidade).
                val plan = ArrayList<Pair<Part, List<Long>>>()
                var outMs = 0L
                for (p in parts) {
                    val times = ArrayList<Long>()
                    val step = 1000.0 / fps * p.seg.fx.speed
                    var t = p.r.first.toDouble()
                    while (t <= p.r.last && outMs < GIF_MAX_MS) {
                        times.add(t.toLong())
                        t += step
                        outMs += 1000 / fps
                    }
                    if (times.isNotEmpty()) plan.add(p to times)
                }
                val total = plan.sumOf { it.second.size }.coerceAtLeast(1)
                var done = 0
                val enc = GifEncoder(out, gw, gh, 1000 / fps)
                for ((p, times) in plan) {
                    val effects = Render.visual(f, p.seg.fx, true) + Presentation.createForWidthAndHeight(gw, gh, Presentation.LAYOUT_SCALE_TO_FIT)
                    val segOv = ov.filter { it.shownIn(p.seg.id) }
                    fun pov(t: Long) = segOv.filter { it.activeAt(outAt(tl, ci, t)) }
                    if (c.info.image) {
                        // Imagem: o mesmo quadro repetido pelo tempo dela (textos conforme o tempo).
                        val s = StillImage.load(app, c.src.uri, maxOf(gw, gh) * 2)
                        val r = StillImage.render(s, f, p.seg.fx, true)
                        val still = StillImage.fit(r, gw, gh)
                        if (r !== s) r.recycle()
                        s.recycle()
                        for (t in times) {
                            job.check()
                            val now = pov(t)
                            if (now.isEmpty()) enc.add(still) else {
                                val b = still.copy(Bitmap.Config.ARGB_8888, true)
                                Lens.applyCpu(b, Lens.at(now, outAt(tl, ci, t)))
                                Overlays.draw(Canvas(b), gw, gh, now)
                                enc.add(b)
                                b.recycle()
                            }
                            done++
                            job.progress = done.toFloat() / total * 0.7f
                        }
                        still.recycle()
                        continue
                    }
                    Frames(app, c.src.uri, effects).use { fr ->
                        for (t in times) {
                            job.check()
                            val b0 = fr.get(t)
                            val b = if (b0.isMutable) b0 else b0.copy(Bitmap.Config.ARGB_8888, true).also { b0.recycle() }
                            val now = pov(t)
                            Lens.applyCpu(b, Lens.at(now, outAt(tl, ci, t)))
                            if (now.isNotEmpty()) Overlays.draw(Canvas(b), b.width, b.height, now)
                            enc.add(b)
                            b.recycle()
                            done++
                            job.progress = done.toFloat() / total * 0.7f
                        }
                    }
                }
                enc.finish({ job.cancelled }) { job.progress = 0.7f + it * 0.25f }
                job.stage = R.string.ve_saving
                app.getString(R.string.ve_gif_saved, deliverNew(app, c.src, out, name, dest, "image/gif", job).name)
            } finally {
                out.delete()
            }
        }
    }

    private fun askExtractAudio() {
        if (working || clips.isEmpty()) return
        val s = curSeg()
        if (if (s != null) clip?.info?.hasAudio != true else clips.none { it.info.hasAudio }) {
            Toast.makeText(requireContext(), R.string.ve_no_audio, Toast.LENGTH_SHORT).show()
            return
        }
        if (VideoExport.busy) {
            Toast.makeText(requireContext(), R.string.ve_busy, Toast.LENGTH_LONG).show()
            return
        }
        pausePlayer()
        val c = clip ?: clips.first()
        askName(ExportOpts(), stem(c.src.name) + ".m4a", null, "m4a") { name, dest -> extractAudio(name, dest) }
    }

    /** Som do trecho escolhido ou de tudo o que fica (com o volume e a velocidade de cada trecho). */
    private fun extractAudio(name: String, dest: Downloads.Dest?) {
        val app = requireContext().applicationContext
        val s = curSeg()
        val snap = if (s != null) {
            val c = clip!!
            listOf(Clip(c.src, c.info).also { n ->
                n.segs.clear()
                n.segs.add(Seg(s.id, s.from, s.to, s.fx.copy(mute = false)))
            })
        } else snapClips().filter { it.info.hasAudio }.onEach { c -> c.segs.forEach { it.fx = it.fx.copy(mute = false) } }
        val f = fx.copy(musicUri = null)
        val plainAudio = snap.all { c -> c.keep().all { it.seg.fx.volume == 100 && it.seg.fx.speed100 == 100 } }
        val copyOk = snap.all { FastCut.audioCopyOk(it.info) } && plainAudio && (snap.size == 1 || sameFormat)
        runJob(R.string.ve_audio_working, "tipo: só o áudio") { job ->
            val out = File(cacheDir(app), "audio_" + System.nanoTime() + ".m4a")
            try {
                if (copyOk) {
                    val segs = snap.flatMap { c -> c.keepRanges().map { FastCut.Seg(c.src.uri, it.first, it.last + 1) } }
                    FastCut.run(app, segs, out, FastCut.container("", true).first, 0, video = false, audio = true, location = null, cancelled = { job.cancelled }) { job.progress = it * 0.9f }
                } else {
                    val o = ExportOpts(precise = true)
                    VideoExport.transform({ l -> Render.transformer(app, snap, f, o, false, l) }, Render.composition(snap, f, o, { _, _ -> null }, audioOnly = true), out, job) { job.progress = it * 0.9f }
                }
                job.check()
                job.stage = R.string.ve_saving
                app.getString(R.string.ve_audio_saved, deliverNew(app, snap.first().src, out, name, dest, "audio/mp4", job).name)
            } finally {
                out.delete()
            }
        }
    }

    // ---- Fechar ----

    private fun confirmClose() {
        if (working) {
            if (job != null) leaveRunning() else cancelled = true
            return
        }
        if (cropEditing) {
            endCrop()
            return
        }
        if (saved || !hasChanges()) {
            close(discard = true)
            return
        }
        if (locked) {
            // Pasta bloqueada: não há rascunho para guardar.
            AlertDialog.Builder(requireContext())
                .setTitle(R.string.ed_discard_title)
                .setMessage(R.string.ve_discard_msg)
                .setPositiveButton(R.string.ed_discard) { _, _ -> close(discard = true) }
                .setNegativeButton(R.string.ed_keep_editing, null)
                .show()
            return
        }
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.ve_close_title)
            .setMessage(R.string.ve_close_msg)
            .setPositiveButton(R.string.ve_close_keep) { _, _ -> close(discard = false) }
            .setNegativeButton(R.string.ed_discard) { _, _ -> close(discard = true) }
            .setNeutralButton(R.string.ed_keep_editing, null)
            .show()
    }

    /** Fecha o editor. [discard]: apaga o rascunho; senão fica em "Edições em andamento". */
    fun close(discard: Boolean = saved || !hasChanges()) {
        closing = true
        discardDraft = discard
        if (!discard) saveDraft()
        val act = activity as? VideoEditActivity
        if (act != null && !act.isFinishing) {
            act.editorClosed(this)
            return
        }
        val fm = parentFragmentManager
        if (!fm.isStateSaved && isAdded) fm.beginTransaction().remove(this).commit()
    }

    override fun onKey(e: KeyEvent): Boolean {
        if (editFull) {
            // Tela cheia de edição: Esc, F ou E saem; o resto funciona como no editor.
            if (!e.isCtrlPressed && (e.keyCode == KeyEvent.KEYCODE_ESCAPE || e.keyCode == KeyEvent.KEYCODE_F || e.keyCode == KeyEvent.KEYCODE_E)) {
                if (e.repeatCount == 0) exitFull()
                return true
            }
        } else if (fullExit != null) {
            when (e.keyCode) {
                KeyEvent.KEYCODE_ESCAPE, KeyEvent.KEYCODE_F -> if (e.repeatCount == 0) exitFull()
                KeyEvent.KEYCODE_M -> if (e.repeatCount == 0) toggleMute()
                KeyEvent.KEYCODE_SPACE -> togglePlay()
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_COMMA -> stepFrame(-1)
                KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_PERIOD -> stepFrame(1)
                KeyEvent.KEYCODE_MOVE_HOME -> playFromStart()
                else -> return false
            }
            return true
        }
        when {
            e.keyCode == KeyEvent.KEYCODE_F && !e.isCtrlPressed -> if (e.repeatCount == 0) enterFull()
            e.keyCode == KeyEvent.KEYCODE_E && !e.isCtrlPressed && !editFull -> if (e.repeatCount == 0) enterEditFull()
            e.keyCode == KeyEvent.KEYCODE_M && !e.isCtrlPressed -> if (e.repeatCount == 0) toggleMute()
            e.keyCode == KeyEvent.KEYCODE_I && !e.isCtrlPressed -> if (e.repeatCount == 0) showDetails()
            e.keyCode == KeyEvent.KEYCODE_SLASH && e.isShiftPressed -> showKeys()
            e.keyCode == KeyEvent.KEYCODE_F1 -> showKeys()
            e.isCtrlPressed && e.keyCode == KeyEvent.KEYCODE_S -> askSave()
            e.isCtrlPressed && e.keyCode == KeyEvent.KEYCODE_Z && e.isShiftPressed -> redo()
            e.isCtrlPressed && e.keyCode == KeyEvent.KEYCODE_Z -> undo()
            e.isCtrlPressed && e.keyCode == KeyEvent.KEYCODE_Y -> redo()
            e.keyCode == KeyEvent.KEYCODE_PLUS || e.keyCode == KeyEvent.KEYCODE_EQUALS || e.keyCode == KeyEvent.KEYCODE_NUMPAD_ADD -> wave.zoomIn()
            e.keyCode == KeyEvent.KEYCODE_MINUS || e.keyCode == KeyEvent.KEYCODE_NUMPAD_SUBTRACT -> wave.zoomOut()
            working -> return false
            e.keyCode == KeyEvent.KEYCODE_SPACE -> togglePlay()
            e.keyCode == KeyEvent.KEYCODE_MOVE_HOME -> playFromStart()
            e.keyCode == KeyEvent.KEYCODE_DPAD_LEFT || e.keyCode == KeyEvent.KEYCODE_COMMA -> stepFrame(-1)
            e.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT || e.keyCode == KeyEvent.KEYCODE_PERIOD -> stepFrame(1)
            e.keyCode == KeyEvent.KEYCODE_C -> cutHere()
            e.keyCode == KeyEvent.KEYCODE_LEFT_BRACKET -> markStart()
            e.keyCode == KeyEvent.KEYCODE_RIGHT_BRACKET -> markEnd()
            e.keyCode == KeyEvent.KEYCODE_FORWARD_DEL || e.keyCode == KeyEvent.KEYCODE_DEL -> toggleRemoveSeg()
            e.keyCode == KeyEvent.KEYCODE_ESCAPE && curSeg() != null -> selectSeg(null)
            e.keyCode == KeyEvent.KEYCODE_ESCAPE -> if (e.repeatCount == 0) confirmClose()
            else -> return false
        }
        return true
    }

    // ---- Peças da interface ----

    private fun iconButton(icon: Int, desc: Int, onClick: () -> Unit) = ImageButton(requireContext()).apply {
        setImageResource(icon)
        imageTintList = ColorStateList.valueOf(Color.WHITE)
        contentDescription = getString(desc)
        val tv = android.util.TypedValue()
        context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tv, true)
        setBackgroundResource(tv.resourceId)
        layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
        setOnClickListener { onClick() }
    }

    private fun chip(text: String, onClick: () -> Unit) = TextView(requireContext()).apply {
        this.text = text
        textSize = 14f
        gravity = Gravity.CENTER
        setPadding(dp(12), dp(8), dp(12), dp(8))
        layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(6) }
        styleChip(this, false)
        setOnClickListener { onClick() }
    }

    private fun styleChip(v: TextView, on: Boolean) {
        v.background = GradientDrawable().apply {
            cornerRadius = 18 * dp
            if (on) setColor(AMBER) else {
                setColor(0xFF2A2A2A.toInt())
                setStroke(dp(1), 0xFF444444.toInt())
            }
        }
        v.setTextColor(if (on) Color.BLACK else Color.WHITE)
        v.typeface = if (on) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
    }

    /** Chips dos diálogos (tema claro ou escuro do app). */
    private fun dlgChip(text: String) = TextView(requireContext()).apply {
        this.text = text
        textSize = 14f
        gravity = Gravity.CENTER
        setPadding(dp(12), dp(8), dp(12), dp(8))
        layoutParams = LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(6) }
    }

    private fun styleDlgChip(v: TextView, on: Boolean) {
        v.background = GradientDrawable().apply {
            cornerRadius = 18 * dp
            if (on) setColor(AMBER) else {
                setColor(Color.TRANSPARENT)
                setStroke(dp(1), 0xFF888888.toInt())
            }
        }
        if (on) v.setTextColor(Color.BLACK) else v.setTextColor(dlgText)
        v.typeface = if (on) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
    }

    private val dlgText: ColorStateList? by lazy {
        val a = requireContext().obtainStyledAttributes(intArrayOf(android.R.attr.textColorPrimary))
        try { a.getColorStateList(0) } finally { a.recycle() }
    }

    private fun dlgLabel(text: String) = TextView(requireContext()).apply {
        this.text = text
        textSize = 14f
        typeface = Typeface.DEFAULT_BOLD
        setPadding(0, dp(12), 0, dp(4))
    }

    private fun hscrollDlg(v: View) = HorizontalScrollView(requireContext()).apply {
        isHorizontalScrollBarEnabled = false
        addView(v)
    }

    private fun hscroll(v: View) = HorizontalScrollView(requireContext()).apply {
        isHorizontalScrollBarEnabled = false
        addView(v)
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) }
    }

    private fun small(text: String) = TextView(requireContext()).apply {
        this.text = text
        setTextColor(0xB3FFFFFF.toInt())
        textSize = 13f
    }

    private fun label(text: String) = TextView(requireContext()).apply {
        this.text = text
        setTextColor(Color.WHITE)
        textSize = 14f
        typeface = Typeface.DEFAULT_BOLD
        setPadding(0, dp(14), 0, dp(2))
    }

    private fun check(text: String, onChange: (Boolean) -> Unit) = CheckBox(requireContext()).apply {
        this.text = text
        setTextColor(Color.WHITE)
        buttonTintList = ColorStateList.valueOf(AMBER)
        setOnCheckedChangeListener { _, on -> if (!restoring) onChange(on) }
    }

    private fun slider(max: Int, start: Int, onChange: (Int) -> Unit) = SeekBar(requireContext()).apply {
        this.max = max
        progress = start
        progressTintList = ColorStateList.valueOf(AMBER)
        thumbTintList = ColorStateList.valueOf(AMBER)
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                if (fromUser && !restoring) onChange(p)
            }

            override fun onStartTrackingTouch(sb: SeekBar) {
                sliding = true
            }

            override fun onStopTrackingTouch(sb: SeekBar) {
                sliding = false
                commit()
            }
        })
    }

    companion object {
        private const val TARGET_STEPS = 1000
        private const val PREVIEW_RETRY_MS = 15_000L
        private const val SLOW_RATE = 0.2f
        private const val SEG_TAG = "seg"
        private const val HOLD_MS = 280L
        private const val DOUBLE_TAP_MS = 280L
        private const val REWIND_TICK_MS = 80L
        private const val KBPS_MIN = 100
        private const val KBPS_MAX = 40_000
        private const val KBPS_STEP = 100
        private const val TAG = "video_editor"
        private const val AMBER = 0xFFFFC107.toInt()
        private const val GIF_MAX_MS = 15_000L
        private const val CROP_NONE = 0
        private const val CROP_FREE = 1
        private const val CROP_1_1 = 2
        private const val CROP_9_16 = 3
        private const val CROP_16_9 = 4
        private const val CROP_4_5 = 5
        /** Velocidades ×100 (0,1× a 10×). */
        private val SPEEDS = listOf(10, 25, 50, 75, 100, 125, 150, 200, 300, 400, 500, 600, 800, 1000)
        private val OVERLAY_COLORS = intArrayOf(
            0xFFFFFFFF.toInt(), 0xFF000000.toInt(), 0xFFF44336.toInt(), 0xFFFFC107.toInt(),
            0xFF4CAF50.toInt(), 0xFF2196F3.toInt(), 0xFFE91E63.toInt(), 0xFF9C27B0.toInt(),
        )

        private var pending: Open? = null

        fun cacheDir(ctx: Context) = File(ctx.cacheDir, "videoedit").apply { mkdirs() }

        /** Sobras de uma sessão anterior (o app foi fechado no meio). */
        private fun cleanCache(ctx: Context) {
            if (VideoExport.busy) return
            val old = System.currentTimeMillis() - 60_000
            cacheDir(ctx).listFiles()?.forEach { if (it.lastModified() < old) it.delete() }
        }

        /** O vídeo pode ser editado aqui? (pastas bloqueadas também: ver [locked]) */
        @Suppress("UNUSED_PARAMETER")
        fun editable(item: FileItem, source: FileSource): Boolean = !item.isDir

        /** Abre o editor por cima de [containerId]. */
        fun open(act: FragmentActivity, containerId: Int, o: Open): Boolean {
            val fm = act.supportFragmentManager
            if (fm.isStateSaved || fm.findFragmentByTag(TAG) != null) return false
            pending = o
            fm.beginTransaction().add(containerId, VideoEditorFragment(), TAG).commit()
            return true
        }

        fun find(act: FragmentActivity): VideoEditorFragment? =
            act.supportFragmentManager.findFragmentByTag(TAG) as? VideoEditorFragment

        fun errorText(ctx: Context, e: Throwable): String {
            val root = generateSequence(e) { it.cause }.last()
            return when {
                e is Unsupported -> ctx.getString(R.string.ve_unsupported)
                root is java.io.IOException && root.message?.contains("ENOSPC") == true -> ctx.getString(R.string.ve_no_space)
                e is androidx.media3.transformer.ExportException -> ctx.getString(R.string.ve_export_failed_codec, e.errorCodeName)
                else -> ctx.getString(R.string.ed_save_failed, e.message ?: e.javaClass.simpleName)
            }
        }

        /** Grava [out] no destino: por cima do original ou um arquivo novo. Devolve a mensagem. */
        private fun deliver(app: Context, src: VideoSrc, out: File, t: Target, ext: String, mime: String, job: VideoExport.Job): String {
            if (!t.overwrite) {
                val item = deliverNew(app, src, out, t.name!!, t.dest, mime, job)
                return app.getString(R.string.ed_saved_copy, item.name)
            }
            val item = src.item
            val source = src.source
            if (item != null && source != null) {
                val parent = src.parentId ?: runCatching { source.parentOf(item) }.getOrNull()
                val srcExt = item.ext
                val sameKind = srcExt == ext || ext == "mp4" && srcExt in setOf("mov", "m4v", "qt")
                if (sameKind) {
                    val saved = source.overwrite(parent, item, mime, out)
                    if (source !is VaultSource && saved.id.startsWith("/")) android.media.MediaScannerConnection.scanFile(app, arrayOf(saved.id), null, null)
                } else {
                    // Outro formato: grava o novo com a extensão certa e só então apaga o antigo.
                    val dir = parent ?: throw java.io.IOException(app.getString(R.string.ae_no_folder))
                    val name = unique(source.listChildren(dir).map { it.name }.toSet(), item.name.substringBeforeLast('.') + "." + ext)
                    val n = out.inputStream().use { source.write(dir, name, mime, out.length(), it, { job.cancelled }, {}) }
                    source.delete(dir, item)
                    if (source !is VaultSource && n.id.startsWith("/")) android.media.MediaScannerConnection.scanFile(app, arrayOf(n.id, item.id), null, null)
                }
                return app.getString(R.string.ve_saved_over)
            }
            // Outro app (ACTION_EDIT): grava pela própria Uri.
            app.contentResolver.openOutputStream(src.uri, "wt")?.use { o -> out.inputStream().use { it.copyTo(o, 256 * 1024) } }
                ?: throw java.io.IOException(app.getString(R.string.ve_no_write))
            return app.getString(R.string.ve_saved_over)
        }

        /** Arquivo novo na pasta do original ([dest] null) ou em [dest]; o nome não repete. */
        private fun deliverNew(app: Context, src: VideoSrc, out: File, name0: String, dest: Downloads.Dest?, mime: String, job: VideoExport.Job?): FileItem {
            val (source, dir) = if (dest != null) {
                val root = Roots.get(app, dest.root) ?: throw java.io.IOException(app.getString(R.string.ae_no_folder))
                Roots.source(app, root) to dest.ids.substringAfterLast('\n')
            } else {
                val s = src.source ?: throw java.io.IOException(app.getString(R.string.ae_no_folder))
                s to (src.parentId ?: src.item?.let { runCatching { s.parentOf(it) }.getOrNull() } ?: throw java.io.IOException(app.getString(R.string.ae_no_folder)))
            }
            val name = unique(source.listChildren(dir).map { it.name }.toSet(), name0)
            val saved = out.inputStream().use { source.write(dir, name, mime, out.length(), it, { job?.cancelled == true }, { n -> job?.let { j -> j.progress = 0.9f + 0.1f * n / out.length().coerceAtLeast(1) } }) }
            // Pasta bloqueada: fora da galeria.
            if (source !is VaultSource && saved.id.startsWith("/")) android.media.MediaScannerConnection.scanFile(app, arrayOf(saved.id), null, null)
            return saved
        }

        /** "nome.mp4" → "nome (2).mp4" se já existir. */
        private fun unique(existing: Set<String>, name: String): String {
            val lower = existing.map { it.lowercase() }.toSet()
            if (name.lowercase() !in lower) return name
            val st = name.substringBeforeLast('.', name)
            val ext = name.substringAfterLast('.', "")
            var i = 2
            while (true) {
                val n = "$st ($i)" + if (ext.isEmpty()) "" else ".$ext"
                if (n.lowercase() !in lower) return n
                i++
            }
        }
    }
}
