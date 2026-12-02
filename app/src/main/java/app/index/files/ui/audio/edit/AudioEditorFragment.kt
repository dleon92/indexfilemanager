package app.index.files.ui.audio.edit

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import app.index.files.Bg
import app.index.files.R
import app.index.files.audio.AudioPlayer
import app.index.files.data.FileItem
import app.index.files.data.FileSource
import app.index.files.data.Roots
import app.index.files.data.drive.DriveOffline
import app.index.files.data.drive.DriveSource
import app.index.files.data.music.MusicLibrary
import app.index.files.data.music.MusicScanner
import app.index.files.data.music.Track
import app.index.files.data.dl.Downloads
import app.index.files.ui.DestPicker
import app.index.files.security.Vault
import app.index.files.ui.MainActivity
import app.index.files.ui.audio.AudioFragment
import app.index.files.ui.video.VideoFragment
import java.io.File
import java.util.concurrent.CancellationException
import kotlin.math.roundToInt

/**
 * Editor de áudio (Index Music): linha do tempo do arquivo inteiro com alças de início e fim e
 * cortes no meio, volume, estilos (equalização), fade in/out, normalizar e prévia. Salva por cima
 * ou como outro arquivo, em MP3 (só cortes em MP3: sem regravar o som).
 */
class AudioEditorFragment : Fragment(), MainActivity.KeyTarget, WaveformView.Listener {

    private class Session(val track: Track, val source: FileSource, val mediaId: String)

    private var session: Session? = null
    private lateinit var wave: WaveformView
    private lateinit var times: TextView
    private lateinit var posText: TextView
    private lateinit var playBtn: ImageButton
    private lateinit var undoBtn: ImageButton
    private lateinit var redoBtn: ImageButton
    private lateinit var cutBtn: TextView
    /** Começo de um corte marcado pelo botão (o fim vem no próximo toque), ou -1. */
    private var markMs = -1L
    private var savedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
    private lateinit var removeCutBtn: TextView
    private lateinit var volLabel: TextView
    private lateinit var fadeInLabel: TextView
    private lateinit var fadeOutLabel: TextView
    private lateinit var volBar: SeekBar
    private lateinit var fadeInBar: SeekBar
    private lateinit var fadeOutBar: SeekBar
    private lateinit var normBox: CheckBox
    private lateinit var note: TextView
    private lateinit var busy: View
    private lateinit var busyText: TextView
    private lateinit var busyCancel: TextView
    private val styleChips = HashMap<AudioStyle, TextView>()

    private var srcFile: File? = null
    private var srcTemp = false
    private var parsed: Mp3File.Parsed? = null
    private var waveData: AudioRender.Waveform? = null

    private var gainDb = 0
    private var style = AudioStyle.NORMAL
    private var fadeInS = 0
    private var fadeOutS = 0
    private var normalize = false
    /** Velocidade em passos de 0,05 a partir de 0,5 (10 = 1,0). */
    private var speedStep = 10
    private var pitchSemis = 0
    private var noise = 0
    private var echoStep = 0 // ×50 ms
    private var echoAmt = 40
    private var reverbRoom = 50
    private var reverbAmt = 0
    private lateinit var echoLabel: TextView
    private lateinit var echoAmtLabel: TextView
    private lateinit var reverbLabel: TextView
    private lateinit var reverbAmtLabel: TextView
    private lateinit var echoBar: SeekBar
    private lateinit var echoAmtBar: SeekBar
    private lateinit var reverbBar: SeekBar
    private lateinit var reverbAmtBar: SeekBar
    /** Segurando o play: prévia em 2×. */
    private var fast = false
    private var fastWasPlaying = false
    private val noiseChips = ArrayList<TextView>()
    private lateinit var speedLabel: TextView
    private lateinit var pitchLabel: TextView
    private lateinit var speedBar: SeekBar
    private lateinit var pitchBar: SeekBar
    /** Tags como estão no arquivo e como ficarão (todas as chaves; vazio = sem o campo). */
    private var origTags: Map<String, String> = emptyMap()
    private val tags = LinkedHashMap<String, String>()

    private var preview: AudioPreview? = null
    @Volatile private var cancelled = false
    private var working = false
    private var saved = false

    private val dp get() = resources.displayMetrics.density
    private fun dp(v: Int) = (v * dp).roundToInt()

    private val speed get() = (50 + speedStep * 5) / 100f

    private val fx get() = AudioFx(
        gainDb.toFloat(), style, fadeInS * 1000, fadeOutS * 1000, normalize, speed, pitchSemis, noise,
        echoStep * 50, echoAmt, reverbRoom, reverbAmt,
    )

    private val tagsChanged get() = Mp3File.TAG_KEYS.any { (tags[it] ?: "").trim() != (origTags[it] ?: "") }

    private val isMp3 get() = parsed != null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val ctx = requireContext()
        val root = FrameLayout(ctx).apply {
            setBackgroundColor(0xFF101010.toInt())
            isClickable = true
            isFocusable = true
        }
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        root.addView(col, FrameLayout.LayoutParams(-1, -1))

        // Barra de cima: fechar, título (com o nome da música), recomeçar, salvar.
        val top = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(0xFF121212.toInt())
        }
        top.addView(iconButton(R.drawable.ic_close, R.string.ed_close) { confirmClose() })
        top.addView(TextView(ctx).apply {
            text = getString(R.string.ae_title) + " · " + (pending?.track?.title ?: "")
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
        top.addView(iconButton(R.drawable.ic_check, R.string.ed_save) { askSave() }.apply {
            imageTintList = ColorStateList.valueOf(AMBER)
        })
        col.addView(top, LinearLayout.LayoutParams(-1, dp(48)))

        // Paisagem: linha do tempo e botões principais à esquerda, ajustes do som à direita.
        val main = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        col.addView(main, LinearLayout.LayoutParams(-1, 0, 1f))

        val left = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(6), dp(8), dp(6))
        }
        main.addView(left, LinearLayout.LayoutParams(0, -1, 3f))
        wave = WaveformView(ctx)
        wave.listener = this
        left.addView(wave, LinearLayout.LayoutParams(-1, 0, 1f))

        times = small("")
        left.addView(times, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })

        // Tocar do começo do trecho, tocar/pausar, posição e desfazer corte.
        val transport = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        transport.addView(iconButton(R.drawable.ic_skip_prev, R.string.ae_from_start) { playFromStart() })
        playBtn = iconButton(R.drawable.ic_play, R.string.ae_preview) { togglePreview() }.apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(AMBER)
            }
            imageTintList = ColorStateList.valueOf(Color.BLACK)
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44)).apply {
                marginStart = dp(4)
                marginEnd = dp(10)
            }
        }
        transport.addView(playBtn)
        setupHoldFast()
        posText = TextView(ctx).apply {
            text = "0:00"
            setTextColor(Color.WHITE)
            textSize = 16f
            typeface = Typeface.MONOSPACE
        }
        transport.addView(posText, LinearLayout.LayoutParams(0, -2, 1f))
        transport.addView(chip("−") { wave.zoomOut() }.apply { contentDescription = getString(R.string.ae_zoom_out) })
        transport.addView(chip("+") { wave.zoomIn() }.apply { contentDescription = getString(R.string.ae_zoom_in) })
        removeCutBtn = chip(getString(R.string.ae_remove_cut)) { removeCut() }
        transport.addView(removeCutBtn)
        left.addView(transport, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(2) })

        // Cortes na posição do seletor (sem arrastar o dedo).
        val cutsRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        cutsRow.addView(chip(getString(R.string.ae_start_here)) { startHere() })
        cutBtn = chip(getString(R.string.ae_cut_mark)) { cutHere() }
        cutsRow.addView(cutBtn)
        cutsRow.addView(chip(getString(R.string.ae_end_here)) { endHere() })
        left.addView(HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            addView(cutsRow)
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })

        // Ajustes do som (rolam).
        val scroll = ScrollView(ctx).apply { setBackgroundColor(0xFF161616.toInt()) }
        val body = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, dp(12), dp(12))
        }
        scroll.addView(body)
        main.addView(scroll, LinearLayout.LayoutParams(0, -1, 2f))

        val tools = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        tools.addView(chip(getString(R.string.ae_silence)) { askSilence() })
        tools.addView(chip(getString(R.string.ae_tags)) { editTags() })
        tools.addView(chip(getString(R.string.ae_reset)) { reset() })
        body.addView(HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            addView(tools)
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })

        volLabel = label()
        body.addView(volLabel)
        volBar = slider(24, 12) { v ->
            gainDb = v - 12
            renderLabels()
            fxChanged()
        }
        body.addView(volBar)

        body.addView(label().apply { setText(R.string.ae_style) })
        val styles = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        for ((st, name) in listOf(
            AudioStyle.NORMAL to R.string.ae_style_normal, AudioStyle.JAZZ to R.string.ae_style_jazz,
            AudioStyle.METAL to R.string.ae_style_metal, AudioStyle.BOSSA to R.string.ae_style_bossa,
            AudioStyle.RADIO to R.string.ae_style_radio, AudioStyle.BASS to R.string.ae_style_bass,
            AudioStyle.VOICE to R.string.ae_style_voice, AudioStyle.ACOUSTIC to R.string.ae_style_acoustic,
            AudioStyle.ELECTRONIC to R.string.ae_style_electronic,
        )) {
            val c = chip(getString(name)) {
                style = st
                renderStyles()
                fxChanged()
            }
            styleChips[st] = c
            styles.addView(c)
        }
        body.addView(HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            addView(styles)
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })

        fadeInLabel = label()
        body.addView(fadeInLabel)
        fadeInBar = slider(10, 0) { v ->
            fadeInS = v
            renderLabels()
            fxChanged()
        }
        body.addView(fadeInBar)
        fadeOutLabel = label()
        body.addView(fadeOutLabel)
        fadeOutBar = slider(10, 0) { v ->
            fadeOutS = v
            renderLabels()
            fxChanged()
        }
        body.addView(fadeOutBar)

        normBox = CheckBox(ctx).apply {
            setText(R.string.ae_normalize)
            setTextColor(Color.WHITE)
            buttonTintList = ColorStateList.valueOf(AMBER)
            setOnCheckedChangeListener { _, on ->
                if (restoring) return@setOnCheckedChangeListener
                normalize = on
                fxChanged()
            }
        }
        body.addView(normBox, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })

        speedLabel = label()
        body.addView(speedLabel)
        speedBar = slider(30, 10) { v ->
            speedStep = v
            renderLabels()
            renderTimes()
            fxChanged()
        }
        body.addView(speedBar)
        pitchLabel = label()
        body.addView(pitchLabel)
        pitchBar = slider(12, 6) { v ->
            pitchSemis = v - 6
            renderLabels()
            fxChanged()
        }
        body.addView(pitchBar)

        body.addView(label().apply { setText(R.string.ae_noise) })
        val noiseRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        for ((lv, name) in listOf(0 to R.string.ae_noise_off, 1 to R.string.ae_noise_light, 2 to R.string.ae_noise_strong)) {
            val c = chip(getString(name)) {
                noise = lv
                renderNoise()
                fxChanged()
            }
            noiseChips.add(c)
            noiseRow.addView(c)
        }
        body.addView(noiseRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
        body.addView(small(getString(R.string.ae_noise_hint)).apply { setPadding(0, dp(4), 0, 0) })

        echoLabel = label()
        body.addView(echoLabel)
        echoBar = slider(20, 0) { v ->
            echoStep = v
            renderLabels()
            fxChanged()
        }
        body.addView(echoBar)
        echoAmtLabel = label()
        body.addView(echoAmtLabel)
        echoAmtBar = slider(20, 8) { v ->
            echoAmt = v * 5
            renderLabels()
            fxChanged()
        }
        body.addView(echoAmtBar)
        reverbAmtLabel = label()
        body.addView(reverbAmtLabel)
        reverbAmtBar = slider(20, 0) { v ->
            reverbAmt = v * 5
            renderLabels()
            fxChanged()
        }
        body.addView(reverbAmtBar)
        reverbLabel = label()
        body.addView(reverbLabel)
        reverbBar = slider(20, 10) { v ->
            reverbRoom = v * 5
            renderLabels()
            fxChanged()
        }
        body.addView(reverbBar)
        note = small("").apply { setPadding(0, dp(10), 0, 0) }
        body.addView(note)
        body.addView(small(getString(R.string.ae_hint)).apply { setPadding(0, dp(10), 0, 0) })

        busyText = TextView(ctx).apply {
            setTextColor(Color.WHITE)
            setPadding(0, dp(12), 0, 0)
        }
        busyCancel = TextView(ctx).apply {
            setText(R.string.ae_cancel)
            setTextColor(AMBER)
            textSize = 15f
            setPadding(dp(16), dp(16), dp(16), dp(8))
            setOnClickListener { cancelled = true }
        }
        busy = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(0xCC000000.toInt())
            isClickable = true
            addView(ProgressBar(ctx))
            addView(busyText)
            addView(busyCancel)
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
        val s = pending
        pending = null
        if (s == null) {
            view.post { close() }
            return
        }
        session = s
        // Sempre na horizontal: a linha do tempo fica larga e os botões cabem na mesma tela.
        val act = requireActivity()
        savedOrientation = act.requestedOrientation
        act.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = confirmClose()
        })
        ViewCompat.requestApplyInsets(view)
        view.requestFocus()
        renderStyles()
        renderNoise()
        renderLabels()
        load(s)
    }

    override fun onPause() {
        super.onPause()
        stopPreview()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        cancelled = true
        stopPreview()
        if (session != null) activity?.requestedOrientation = savedOrientation
        if (srcTemp) srcFile?.delete()
        srcFile = null
    }

    // ---- Abrir ----

    private fun load(s: Session) {
        setBusy(getString(R.string.ae_copying), true)
        val app = requireContext().applicationContext
        cancelled = false
        Thread {
            val r = runCatching {
                val item = s.track.toItem()
                val dir = File(app.cacheDir, "audioedit").apply { mkdirs() }
                dir.listFiles()?.forEach { it.delete() }
                var temp = false
                val f = File(item.id).takeIf { item.id.startsWith("/") && it.isFile }
                    ?: DriveOffline.localFile(app, item)?.takeIf { it.isFile }
                    ?: File(dir, "src." + item.ext.ifEmpty { "audio" }).also { out ->
                        temp = true
                        s.source.openRead(item).use { i -> out.outputStream().use { o -> i.copyTo(o, 256 * 1024) } }
                    }
                if (cancelled) throw CancellationException()
                val p = if (item.ext.equals("mp3", true) || s.track.mime == "audio/mpeg") runCatching { Mp3File.parse(f) }.getOrNull() else null
                val w = AudioRender.waveform(f, 2000, { cancelled }) { pr ->
                    Bg.main.post { if (view != null && working) busyText.text = getString(R.string.ae_loading, (pr * 100).roundToInt()) }
                }
                origTags = Mp3File.readTags(f)
                Triple(Pair(f, temp), p, w)
            }
            Bg.main.post {
                val res = r.getOrElse {
                    it.printStackTrace()
                    if (isAdded) {
                        if (it !is CancellationException) Toast.makeText(requireContext(), R.string.ae_load_failed, Toast.LENGTH_LONG).show()
                        close()
                    }
                    return@post
                }
                val (ft, p, w) = res
                if (view == null) {
                    if (ft.second) ft.first.delete()
                    return@post
                }
                srcFile = ft.first
                srcTemp = ft.second
                parsed = p
                waveData = w
                tags.clear()
                Mp3File.TAG_KEYS.forEach { tags[it] = origTags[it] ?: "" }
                wave.setWave(w.peaks, w.durationMs, w.levels)
                setIdle()
                history.clear()
                history.add(snap())
                histPos = 0
                renderUndo()
                rangeChanged()
            }
        }.start()
    }

    // ---- Linha do tempo ----

    override fun onRangeChanged(done: Boolean) {
        renderTimes()
        if (done) rangeChanged()
    }

    override fun onSeek(ms: Long) {
        posText.text = VideoFragment.timeTenths(ms)
        if (preview != null) {
            wave.removeCallbacks(restart)
            wave.postDelayed(restart, 200)
        }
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

    override fun onCutSelected(index: Int) {
        val on = index >= 0 || markMs >= 0
        removeCutBtn.isEnabled = on
        removeCutBtn.alpha = if (on) 1f else 0.4f
    }

    /** Posição do seletor (tocando ou parado). */
    private fun here(): Long {
        preview?.positionMs()?.takeIf { it >= 0 }?.let { wave.playheadMs = it }
        return wave.playheadMs
    }

    /** O áudio passa a começar no seletor. */
    private fun startHere() {
        if (wave.durationMs <= 0) return
        wave.setStart(here())
        rangeChanged()
    }

    /** O áudio passa a terminar no seletor. */
    private fun endHere() {
        if (wave.durationMs <= 0) return
        wave.setEnd(here())
        rangeChanged()
    }

    /** Primeiro toque marca o começo do corte; o segundo, o fim (pode ser tocando). */
    private fun cutHere() {
        if (wave.durationMs <= 0) return
        val at = here()
        if (markMs < 0) {
            markMs = at
            wave.markMs = at
            cutBtn.setText(R.string.ae_cut_end)
            styleChip(cutBtn, true)
            onCutSelected(wave.selectedCut)
            return
        }
        val a = minOf(markMs, at)
        val b = maxOf(markMs, at)
        clearMark()
        if (b - a < WaveformView.MIN_CUT) {
            Toast.makeText(requireContext(), R.string.ae_cut_short, Toast.LENGTH_SHORT).show()
            return
        }
        wave.addCutRange(a, b)
        rangeChanged()
    }

    private fun clearMark() {
        markMs = -1
        wave.markMs = -1
        cutBtn.setText(R.string.ae_cut_mark)
        styleChip(cutBtn, false)
        onCutSelected(wave.selectedCut)
    }

    /** Desfaz o corte selecionado (ou cancela o corte marcado pela metade). */
    private fun removeCut() {
        if (markMs >= 0) {
            clearMark()
            return
        }
        wave.removeSelectedCut()
        rangeChanged()
    }

    /** Toca do começo do que fica (o início cortado não toca). */
    private fun playFromStart() {
        val first = keepMs().firstOrNull()?.first ?: return
        wave.playheadMs = first
        posText.text = VideoFragment.timeTenths(first)
        startPreview(first)
    }

    private fun reset() {
        val w = waveData ?: return
        stopPreview()
        wave.setWave(w.peaks, w.durationMs, w.levels)
        gainDb = 0
        style = AudioStyle.NORMAL
        fadeInS = 0
        fadeOutS = 0
        normalize = false
        volBar.progress = 12
        fadeInBar.progress = 0
        fadeOutBar.progress = 0
        normBox.isChecked = false
        speedStep = 10
        pitchSemis = 0
        noise = 0
        speedBar.progress = 10
        pitchBar.progress = 6
        echoStep = 0
        echoAmt = 40
        reverbRoom = 50
        reverbAmt = 0
        echoBar.progress = 0
        echoAmtBar.progress = 8
        reverbBar.progress = 10
        reverbAmtBar.progress = 0
        renderNoise()
        Mp3File.TAG_KEYS.forEach { tags[it] = origTags[it] ?: "" }
        clearMark()
        renderStyles()
        renderLabels()
        rangeChanged()
    }

    // ---- Desfazer / refazer ----

    /** Tudo o que a edição tem num instante. */
    private class Snap(
        val start: Long, val end: Long, val cuts: List<LongArray>,
        val gainDb: Int, val style: AudioStyle, val fadeIn: Int, val fadeOut: Int, val normalize: Boolean,
        val speedStep: Int, val pitch: Int, val noise: Int, val tags: Map<String, String>,
        val echoStep: Int, val echoAmt: Int, val reverbRoom: Int, val reverbAmt: Int,
    ) {
        fun same(o: Snap) = start == o.start && end == o.end && cuts.size == o.cuts.size &&
            cuts.indices.all { cuts[it].contentEquals(o.cuts[it]) } && gainDb == o.gainDb && style == o.style &&
            fadeIn == o.fadeIn && fadeOut == o.fadeOut && normalize == o.normalize && speedStep == o.speedStep &&
            pitch == o.pitch && noise == o.noise && tags == o.tags && echoStep == o.echoStep &&
            echoAmt == o.echoAmt && reverbRoom == o.reverbRoom && reverbAmt == o.reverbAmt
    }

    private val history = ArrayList<Snap>()
    private var histPos = -1
    private var restoring = false
    private var sliding = false

    private fun snap() = Snap(
        wave.startMs, wave.endMs, wave.cuts.map { it.clone() }, gainDb, style, fadeInS, fadeOutS, normalize,
        speedStep, pitchSemis, noise, HashMap(tags), echoStep, echoAmt, reverbRoom, reverbAmt,
    )

    /** Guarda o estado atual como um passo (se mudou). */
    private fun commit() {
        if (restoring || histPos < 0) return
        val now = snap()
        if (history[histPos].same(now)) return
        while (history.size > histPos + 1) history.removeAt(history.size - 1)
        history.add(now)
        if (history.size > 200) history.removeAt(0)
        histPos = history.size - 1
        renderUndo()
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

    private fun restore(sn: Snap) {
        restoring = true
        try {
            clearMark()
            wave.setRange(sn.start, sn.end, sn.cuts)
            gainDb = sn.gainDb
            style = sn.style
            fadeInS = sn.fadeIn
            fadeOutS = sn.fadeOut
            normalize = sn.normalize
            speedStep = sn.speedStep
            pitchSemis = sn.pitch
            noise = sn.noise
            tags.clear()
            tags.putAll(sn.tags)
            echoStep = sn.echoStep
            echoAmt = sn.echoAmt
            reverbRoom = sn.reverbRoom
            reverbAmt = sn.reverbAmt
            echoBar.progress = echoStep
            echoAmtBar.progress = echoAmt / 5
            reverbBar.progress = reverbRoom / 5
            reverbAmtBar.progress = reverbAmt / 5
            volBar.progress = gainDb + 12
            fadeInBar.progress = fadeInS
            fadeOutBar.progress = fadeOutS
            normBox.isChecked = normalize
            speedBar.progress = speedStep
            pitchBar.progress = pitchSemis + 6
            renderStyles()
            renderNoise()
            renderLabels()
            renderTimes()
            renderNote()
            onCutSelected(wave.selectedCut)
            if (preview != null) startPreview(wave.playheadMs)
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

    private fun keepMs(): List<LongRange> =
        AudioRender.keepRanges(wave.startMs, wave.endMs, wave.cuts.map { it[0] until it[1] })

    private fun rangeChanged() {
        renderTimes()
        onCutSelected(wave.selectedCut)
        renderNote()
        commit()
        if (preview != null) startPreview(wave.playheadMs)
    }

    private fun fxChanged() {
        renderNote()
        // Sliders: o passo entra no histórico quando o dedo solta.
        if (!sliding) commit()
        if (preview != null) {
            // Muda na hora (recomeça do ponto onde está).
            wave.removeCallbacks(restart)
            wave.postDelayed(restart, 250)
        }
    }

    private val restart = Runnable { if (preview != null) startPreview(wave.playheadMs) }

    private fun hasChanges(): Boolean {
        val w = waveData ?: return false
        return wave.startMs > 0 || wave.endMs < w.durationMs || wave.cuts.isNotEmpty() || !fx.isPlain || tagsChanged
    }

    // ---- Prévia ----

    private fun togglePreview() {
        if (preview != null) stopPreview() else startPreview(wave.playheadMs)
    }

    private fun startPreview(fromMs: Long) {
        val f = srcFile ?: return
        val w = waveData ?: return
        stopPreview()
        val keep = keepMs()
        if (keep.isEmpty()) return
        // Ponto fora do que fica (cortado): começa no próximo trecho mantido.
        val from = keep.firstOrNull { it.last >= fromMs }?.let { maxOf(it.first, fromMs) } ?: keep.first().first
        var p: AudioPreview? = null
        val pfx = if (fast) fx.copy(speed = 2f) else fx
        p = AudioPreview(f, keep, pfx, w.peak, from) {
            Bg.main.post {
                if (preview === p) {
                    preview = null
                    renderPlay()
                }
            }
        }
        preview = p
        p.start()
        renderPlay()
        wave.removeCallbacks(tick)
        wave.post(tick)
    }

    /**
     * Segurar o play: toca em 2× enquanto o dedo estiver no botão (como nos apps de vídeo). Ao
     * soltar, volta à velocidade normal (ou para, se não estava tocando antes).
     */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun setupHoldFast() {
        val hold = Runnable {
            fast = true
            fastWasPlaying = preview != null
            playBtn.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            startPreview(here())
            renderPlay()
        }
        playBtn.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    v.isPressed = true
                    v.postDelayed(hold, 350)
                }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                    v.isPressed = false
                    v.removeCallbacks(hold)
                    if (fast) {
                        fast = false
                        val at = here()
                        if (fastWasPlaying) startPreview(at) else stopPreview()
                        renderPlay()
                    } else if (e.actionMasked == android.view.MotionEvent.ACTION_UP) {
                        togglePreview()
                    }
                }
            }
            true
        }
    }

    private fun stopPreview() {
        if (!::wave.isInitialized) return
        wave.removeCallbacks(tick)
        wave.removeCallbacks(restart)
        preview?.stop()
        preview = null
        if (view != null) renderPlay()
    }

    private val tick = object : Runnable {
        override fun run() {
            val p = preview ?: return
            val ms = p.positionMs()
            if (ms >= 0) {
                wave.playheadMs = ms
                wave.follow(ms)
                posText.text = VideoFragment.timeTenths(ms) + if (fast) "  ·  2×" else ""
            }
            wave.postDelayed(this, 50)
        }
    }

    // ---- Salvar ----

    private fun askSave() {
        if (working) return
        val s = session ?: return
        if (!hasChanges()) {
            Toast.makeText(requireContext(), R.string.ae_nothing, Toast.LENGTH_SHORT).show()
            return
        }
        stopPreview()
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.ae_save_title)
            .setItems(arrayOf(getString(R.string.ed_save_over), getString(R.string.ed_save_copy))) { _, which ->
                if (which == 0) confirmOverwrite(s) else askCopyName(s)
            }
            .show()
    }

    private fun confirmOverwrite(s: Session) {
        val msg = StringBuilder(getString(R.string.ae_save_over_confirm))
        if (!isMp3) msg.append("\n\n").append(getString(R.string.ae_save_over_convert, s.track.name, mp3Name(s.track.name)))
        if (s.source is DriveSource) msg.append("\n\n").append(getString(R.string.ed_save_over_drive))
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.ed_save_over)
            .setMessage(msg)
            .setPositiveButton(R.string.ed_save_over) { _, _ -> save(null) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun mp3Name(name: String) = name.substringBeforeLast('.', name) + ".mp3"

    /**
     * Nome e pasta do arquivo novo. [dest] null = mesma pasta do original; "Trocar pasta…" abre o
     * seletor de pastas do Index e volta para cá com o nome digitado.
     */
    private fun askCopyName(s: Session, typed: String? = null, dest: Downloads.Dest? = null) {
        val ctx = requireContext()
        val stem = s.track.name.substringBeforeLast('.', s.track.name)
        val name = typed ?: (stem + getString(R.string.ae_copy_suffix) + ".mp3")
        val input = EditText(ctx).apply {
            setText(name)
            setSingleLine()
            setSelection(0, (name.length - 4).coerceAtLeast(0))
        }
        val folder = TextView(ctx).apply {
            text = getString(
                R.string.ae_dest_folder,
                dest?.names?.replace("\n", " › ") ?: getString(R.string.ae_dest_same),
            )
            textSize = 13f
            setPadding(0, dp(10), 0, 0)
        }
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(input)
            addView(folder)
        }
        val d = AlertDialog.Builder(ctx)
            .setTitle(R.string.ed_copy_title)
            .setView(box)
            .setPositiveButton(R.string.ed_save) { _, _ ->
                var chosen = input.text.toString().trim()
                if (chosen.isEmpty()) return@setPositiveButton
                if (!chosen.endsWith(".mp3", true)) chosen += ".mp3"
                save(chosen, dest)
            }
            .setNeutralButton(R.string.ae_dest_change) { _, _ ->
                val keepName = input.text.toString()
                DestPicker.pick(requireActivity(), android = false, title = R.string.ae_dest_title, here = R.string.dl_save_here) { picked ->
                    if (isAdded) askCopyName(s, keepName, picked)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        d.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        d.show()
    }

    /** [newName] null = por cima do original; [dest] = outra pasta (só com [newName]). */
    private fun save(newName: String?, dest: Downloads.Dest? = null) {
        val s = session ?: return
        val src = srcFile ?: return
        val w = waveData ?: return
        val keep = keepMs()
        if (keep.isEmpty()) return
        val effects = fx
        val p = parsed
        val newTags = if (tagsChanged) HashMap(tags) else null
        val app = requireContext().applicationContext
        cancelled = false
        setBusy(getString(R.string.ae_saving, 0), true)
        Thread {
            val out = File(File(app.cacheDir, "audioedit"), "out.mp3")
            val r = runCatching {
                val progress: (Float) -> Unit = { pr ->
                    Bg.main.post { if (view != null && working) busyText.text = app.getString(R.string.ae_saving, (pr * 100).roundToInt()) }
                }
                if (p != null && effects.isPlain) {
                    // Só cortes: copia os quadros (amostras na taxa do MP3).
                    val keepSamples = keep.map { (it.first * p.sampleRate / 1000) until ((it.last + 1) * p.sampleRate / 1000) }
                    val id3 = if (newTags != null) Mp3File.id3Merge(p.id3v2, newTags, src) else p.id3v2
                    Mp3File.cut(src, p, keepSamples, out, { cancelled }, progress, id3)
                } else {
                    val id3 = when {
                        newTags != null && p != null -> Mp3File.id3Merge(p.id3v2, newTags, src)
                        newTags != null -> Mp3File.id3From(src, newTags)
                        else -> p?.id3v2?.takeIf { it.isNotEmpty() } ?: Mp3File.id3From(src)
                    }
                    AudioRender.toMp3(src, keep, effects, id3, w.bitrate, out, { cancelled }, progress)
                }
                if (cancelled) throw CancellationException()
                val item = s.track.toItem()
                val parent = runCatching { s.source.parentOf(item) }.getOrNull()
                    ?: item.id.takeIf { it.startsWith("/") }?.let { File(it).parent }
                val saved: FileItem = when {
                    newName != null && dest != null -> {
                        // Outra pasta escolhida: grava pela origem daquela pasta.
                        val root = Roots.get(app, dest.root) ?: throw java.io.IOException(app.getString(R.string.ae_no_folder))
                        val src2 = Roots.source(app, root)
                        val dir = dest.ids.substringAfterLast('\n')
                        if (src2.listChildren(dir).any { it.name.equals(newName, true) }) {
                            throw java.io.IOException(app.getString(R.string.ed_name_exists))
                        }
                        out.inputStream().use { src2.write(dir, newName, "audio/mpeg", out.length(), it, { false }, {}) }
                    }
                    newName == null && p != null -> s.source.overwrite(parent, item, "audio/mpeg", out)
                    else -> {
                        val dir = parent ?: throw java.io.IOException(app.getString(R.string.ae_no_folder))
                        val name = newName ?: mp3Name(item.name)
                        if (s.source.listChildren(dir).any { it.name.equals(name, true) }) {
                            throw java.io.IOException(app.getString(R.string.ed_name_exists))
                        }
                        val n = out.inputStream().use { s.source.write(dir, name, "audio/mpeg", out.length(), it, { false }, {}) }
                        // Por cima de um não MP3: o novo entrou, o antigo sai.
                        if (newName == null) s.source.delete(dir, item)
                        n
                    }
                }
                if (saved.id.startsWith("/")) {
                    android.media.MediaScannerConnection.scanFile(app, arrayOf(saved.id), null, null)
                }
                if (newName == null && item.id.startsWith("/") && saved.id != item.id) {
                    android.media.MediaScannerConnection.scanFile(app, arrayOf(item.id), null, null)
                }
                saved
            }
            out.delete()
            Bg.main.post {
                MusicScanner.start(app, 0)
                if (view == null) return@post
                setIdle()
                val item = r.getOrElse { e ->
                    if (e !is CancellationException) {
                        e.printStackTrace()
                        Toast.makeText(app, app.getString(R.string.ed_save_failed, e.message ?: e.javaClass.simpleName), Toast.LENGTH_LONG).show()
                    }
                    return@post
                }
                Toast.makeText(
                    app,
                    if (newName == null) app.getString(R.string.ae_saved_over) else app.getString(R.string.ed_saved_copy, item.name),
                    Toast.LENGTH_SHORT,
                ).show()
                if (newName == null) replaceInQueue(s, Track.of(s.track.rootId, item))
                saved = true
                close()
            }
        }.start()
    }

    /** Salvo por cima: a fila passa a tocar o arquivo novo (recarrega do começo). */
    private fun replaceInQueue(s: Session, nt: Track) {
        val act = activity ?: return
        val c = AudioFragment.find(act)?.player() ?: return
        val uri = MusicLibrary.Resolver(act).uriOf(nt) ?: return
        for (i in 0 until c.mediaItemCount) {
            val m = c.getMediaItemAt(i)
            if (m.mediaId != s.mediaId) continue
            c.replaceMediaItem(i, AudioPlayer.itemFor(nt, uri, AudioPlayer.folderCover(m)))
            if (i == c.currentMediaItemIndex) {
                c.seekTo(i, 0)
                c.prepare()
            }
        }
    }

    // ---- Fechar ----

    private fun confirmClose() {
        if (working) {
            cancelled = true
            return
        }
        if (saved || !hasChanges()) {
            close()
            return
        }
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.ed_discard_title)
            .setMessage(R.string.ae_discard_msg)
            .setPositiveButton(R.string.ed_discard) { _, _ -> close() }
            .setNegativeButton(R.string.ed_keep_editing, null)
            .show()
    }

    fun close() {
        val fm = parentFragmentManager
        if (!fm.isStateSaved && isAdded) fm.beginTransaction().remove(this).commit()
    }

    override fun onKey(e: KeyEvent): Boolean {
        when {
            e.isCtrlPressed && e.keyCode == KeyEvent.KEYCODE_S -> askSave()
            e.isCtrlPressed && e.keyCode == KeyEvent.KEYCODE_Z && e.isShiftPressed -> redo()
            e.isCtrlPressed && e.keyCode == KeyEvent.KEYCODE_Z -> undo()
            e.isCtrlPressed && e.keyCode == KeyEvent.KEYCODE_Y -> redo()
            e.keyCode == KeyEvent.KEYCODE_PLUS || e.keyCode == KeyEvent.KEYCODE_EQUALS || e.keyCode == KeyEvent.KEYCODE_NUMPAD_ADD -> wave.zoomIn()
            e.keyCode == KeyEvent.KEYCODE_MINUS || e.keyCode == KeyEvent.KEYCODE_NUMPAD_SUBTRACT -> wave.zoomOut()
            working -> return false
            e.keyCode == KeyEvent.KEYCODE_SPACE -> togglePreview()
            e.keyCode == KeyEvent.KEYCODE_MOVE_HOME -> playFromStart()
            e.keyCode == KeyEvent.KEYCODE_C -> cutHere()
            e.keyCode == KeyEvent.KEYCODE_LEFT_BRACKET -> startHere()
            e.keyCode == KeyEvent.KEYCODE_RIGHT_BRACKET -> endHere()
            e.keyCode == KeyEvent.KEYCODE_ESCAPE -> if (e.repeatCount == 0) confirmClose()
            else -> return false
        }
        return true
    }

    // ---- Desenho ----

    private fun setBusy(text: String, cancellable: Boolean) {
        working = true
        busyText.text = text
        busyCancel.visibility = if (cancellable) View.VISIBLE else View.GONE
        busy.visibility = View.VISIBLE
    }

    private fun setIdle() {
        working = false
        busy.visibility = View.GONE
    }

    private fun renderTimes() {
        val keep = keepMs()
        val total = (keep.sumOf { it.last - it.first + 1 } / speed).toLong()
        times.text = getString(R.string.ae_times, VideoFragment.timeTenths(wave.startMs), VideoFragment.timeTenths(wave.endMs), VideoFragment.timeTenths(total))
    }

    private fun renderLabels() {
        volLabel.text = getString(R.string.ae_volume, if (gainDb > 0) "+$gainDb" else gainDb.toString())
        fadeInLabel.text = getString(R.string.ae_fade_in, fadeInS.toString())
        fadeOutLabel.text = getString(R.string.ae_fade_out, fadeOutS.toString())
        speedLabel.text = getString(R.string.ae_speed, String.format(java.util.Locale("pt", "BR"), "%.2f", speed))
        pitchLabel.text = getString(R.string.ae_pitch, if (pitchSemis > 0) "+$pitchSemis" else pitchSemis.toString())
        echoLabel.text = if (echoStep == 0) getString(R.string.ae_echo_off) else getString(R.string.ae_echo_delay, echoStep * 50)
        echoAmtLabel.text = getString(R.string.ae_echo_amount, echoAmt)
        reverbAmtLabel.text = if (reverbAmt == 0) getString(R.string.ae_reverb_off) else getString(R.string.ae_reverb_amount, reverbAmt)
        reverbLabel.text = getString(R.string.ae_reverb_room, reverbRoom)
    }

    private fun renderNoise() {
        noiseChips.forEachIndexed { i, v -> styleChip(v, i == noise) }
    }

    // ---- Silêncio e tags ----

    private fun askSilence() {
        val w = waveData ?: return
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.ae_silence_title)
            .setItems(arrayOf(getString(R.string.ae_silence_ends), getString(R.string.ae_silence_all))) { _, which ->
                val r = AudioRender.silence(w.levels, wave.startMs, wave.endMs, which == 1)
                if (r == null) {
                    Toast.makeText(requireContext(), R.string.ae_silence_none, Toast.LENGTH_SHORT).show()
                    return@setItems
                }
                val before = keepMs().sumOf { it.last - it.first + 1 }
                wave.applyTrim(r.first, r.second, r.third)
                rangeChanged()
                val removed = before - keepMs().sumOf { it.last - it.first + 1 }
                Toast.makeText(
                    requireContext(),
                    if (removed <= 0) getString(R.string.ae_silence_none) else getString(R.string.ae_silence_done, VideoFragment.timeTenths(removed)),
                    Toast.LENGTH_SHORT,
                ).show()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun editTags() {
        val ctx = requireContext()
        val labels = intArrayOf(
            R.string.ae_tag_title, R.string.ae_tag_artist, R.string.ae_tag_album, R.string.ae_tag_album_artist,
            R.string.ae_tag_track, R.string.ae_tag_year, R.string.ae_tag_genre,
        )
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        val inputs = Mp3File.TAG_KEYS.mapIndexed { i, k ->
            box.addView(TextView(ctx).apply {
                setText(labels[i])
                textSize = 12f
                setPadding(0, dp(6), 0, 0)
            })
            EditText(ctx).apply {
                setText(tags[k] ?: "")
                setSingleLine()
                if (k == "TRCK" || k == "TYER") inputType = android.text.InputType.TYPE_CLASS_TEXT
                box.addView(this)
            }
        }
        AlertDialog.Builder(ctx)
            .setTitle(R.string.ae_tags_title)
            .setView(ScrollView(ctx).apply { addView(box) })
            .setPositiveButton(android.R.string.ok) { _, _ ->
                Mp3File.TAG_KEYS.forEachIndexed { i, k -> tags[k] = inputs[i].text.toString().trim() }
                renderNote()
                commit()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun renderStyles() {
        styleChips.forEach { (st, v) -> styleChip(v, st == style) }
    }

    private fun renderPlay() {
        val on = preview != null
        playBtn.setImageResource(if (on) R.drawable.ic_pause else R.drawable.ic_play)
        playBtn.contentDescription = getString(if (on) R.string.ae_pause else R.string.ae_preview)
        if (::posText.isInitialized) posText.setTextColor(if (fast) AMBER else Color.WHITE)
        if (fast) posText.text = VideoFragment.timeTenths(wave.playheadMs) + "  ·  2×"
    }

    private fun renderNote() {
        val w = waveData ?: return
        note.text = if (isMp3 && fx.isPlain) getString(if (tagsChanged) R.string.ae_lossless_tags else R.string.ae_lossless)
        else getString(R.string.ae_reencode, AudioRender.kbpsFor(w.bitrate, Mp3Encoder.outRate(w.rate)))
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
        setPadding(dp(14), dp(8), dp(14), dp(8))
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

    private fun small(text: String) = TextView(requireContext()).apply {
        this.text = text
        setTextColor(0xB3FFFFFF.toInt())
        textSize = 13f
    }

    private fun label() = TextView(requireContext()).apply {
        setTextColor(Color.WHITE)
        textSize = 14f
        setPadding(0, dp(14), 0, 0)
    }

    private fun slider(max: Int, start: Int, onChange: (Int) -> Unit) = SeekBar(requireContext()).apply {
        this.max = max
        progress = start
        progressTintList = ColorStateList.valueOf(AMBER)
        thumbTintList = ColorStateList.valueOf(AMBER)
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                if (fromUser) onChange(p)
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
        private const val TAG = "audio_editor"
        private const val AMBER = 0xFFFFC107.toInt()

        private var pending: Session? = null

        /** A música pode ser editada aqui? (arquivo de uma raiz do app, fora das pastas ocultas) */
        fun editable(act: FragmentActivity, t: Track): Boolean {
            if (t.rootId == 0L) return false
            val root = Roots.get(act, t.rootId) ?: return false
            return !Vault.isHiddenRoot(act, root)
        }

        /** Abre o editor por cima do player ([containerId]: onde o player está). */
        fun open(act: FragmentActivity, containerId: Int, t: Track, mediaId: String): Boolean {
            val fm = act.supportFragmentManager
            if (fm.isStateSaved || fm.findFragmentByTag(TAG) != null) return false
            val root = Roots.get(act, t.rootId)?.takeIf { !Vault.isHiddenRoot(act, it) } ?: return false
            pending = Session(t, Roots.source(act, root), mediaId)
            fm.beginTransaction().add(containerId, AudioEditorFragment(), TAG).commit()
            return true
        }

        fun find(act: FragmentActivity): AudioEditorFragment? =
            act.supportFragmentManager.findFragmentByTag(TAG) as? AudioEditorFragment
    }
}
