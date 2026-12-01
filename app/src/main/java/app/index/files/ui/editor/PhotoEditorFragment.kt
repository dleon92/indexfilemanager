package app.index.files.ui.editor

import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ProgressBar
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
import app.index.files.data.FileItem
import app.index.files.data.FileSource
import app.index.files.data.drive.DriveSource
import app.index.files.ui.MainActivity
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Editor de fotos simples (Index Photo): girar, espelhar, endireitar, recortar, ajustes de cor,
 * inverter cores, desenhar, texto, formas e borrar/pixelar. Desfazer/refazer pelo histórico de
 * operações. Salva por cima (Drive: nova versão do mesmo arquivo) ou como outro arquivo,
 * mantendo os dados EXIF do original.
 */
class PhotoEditorFragment : Fragment(), EditorView.Listener, MainActivity.KeyTarget {

    private class Session(
        val item: FileItem,
        val source: FileSource,
        val parentId: String?,
        val siblingNames: Set<String>,
        val onSaved: (FileItem, Boolean) -> Unit,
    )

    private var session: Session? = null
    private lateinit var editor: EditorView
    private lateinit var panel: LinearLayout
    private lateinit var tools: LinearLayout
    private lateinit var busy: View
    private lateinit var busyText: TextView
    private lateinit var undoBtn: ImageButton
    private lateinit var redoBtn: ImageButton

    // Foto: original decodificada (nunca alterada) e o resultado atual.
    private var base: Bitmap? = null
    private var current: Bitmap? = null
    private var origFile: File? = null
    private var origW = 0
    private var origH = 0
    private var working = false

    // Estado das ferramentas.
    private var tool = EditorView.TOOL_NONE
    private val toolChips = HashMap<Int, TextView>()
    private var color = 0xFFF44336.toInt()
    private var size = 12
    private var obscurePixelate = true
    private var obscureStrength = 50
    private val adjust = IntArray(6)
    private var angle = 0f

    private val dp get() = resources.displayMetrics.density
    private fun dp(v: Int) = (v * dp).roundToInt()

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val ctx = requireContext()
        val root = FrameLayout(ctx).apply {
            setBackgroundColor(Color.BLACK)
            isClickable = true
            isFocusable = true
        }
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        root.addView(col, FrameLayout.LayoutParams(-1, -1))

        // Barra de cima: fechar, título, desfazer, refazer, salvar.
        val top = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(0xFF121212.toInt())
        }
        top.addView(iconButton(R.drawable.ic_close, R.string.ed_close) { confirmClose() })
        top.addView(TextView(ctx).apply {
            setText(R.string.ed_title)
            setTextColor(Color.WHITE)
            textSize = 17f
            setPadding(dp(8), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        undoBtn = iconButton(R.drawable.ic_undo, R.string.ed_undo) { undo() }
        redoBtn = iconButton(R.drawable.ic_redo, R.string.ed_redo) { redoOne() }
        top.addView(undoBtn)
        top.addView(redoBtn)
        top.addView(iconButton(R.drawable.ic_check, R.string.ed_save) { askSave() }.apply {
            imageTintList = ColorStateList.valueOf(AMBER)
        })
        col.addView(top, LinearLayout.LayoutParams(-1, -2))

        editor = EditorView(ctx)
        editor.listener = this
        col.addView(editor, LinearLayout.LayoutParams(-1, 0, 1f))

        panel = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF121212.toInt())
            setPadding(dp(12), dp(4), dp(12), dp(4))
        }
        col.addView(panel, LinearLayout.LayoutParams(-1, -2))

        tools = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(8), dp(6), dp(8), dp(6))
        }
        val scroll = HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            setBackgroundColor(0xFF1C1C1C.toInt())
            addView(tools)
        }
        col.addView(scroll, LinearLayout.LayoutParams(-1, -2))

        busyText = TextView(ctx).apply {
            setTextColor(Color.WHITE)
            setPadding(0, dp(12), 0, 0)
        }
        busy = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(0x99000000.toInt())
            isClickable = true
            addView(ProgressBar(ctx))
            addView(busyText)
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
        buildTools()
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = confirmClose()
        })
        ViewCompat.requestApplyInsets(view)
        view.requestFocus()
        load(s)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        current?.let { if (it !== base) it.recycle() }
        base?.recycle()
        current = null
        base = null
        origFile?.delete()
        origFile = null
    }

    // ---- Abrir ----

    private fun load(s: Session) {
        setBusy(getString(R.string.ed_loading))
        val app = requireContext().applicationContext
        Bg.quiet({
            val dir = File(app.cacheDir, "editor").apply { mkdirs() }
            dir.listFiles()?.forEach { it.delete() }
            val f = File(dir, "orig." + s.item.ext.ifEmpty { "img" })
            s.source.openRead(s.item).use { i -> f.outputStream().use { o -> i.copyTo(o, 256 * 1024) } }
            // Original + atual + uma cópia de passagem precisam caber na memória.
            val limit = minOf(16_000_000L, Runtime.getRuntime().maxMemory() / 20)
            val l = PhotoSave.load(f, limit) ?: throw java.io.IOException("formato não suportado")
            f to l
        }) { r ->
            val (f, l) = r.getOrElse {
                r.exceptionOrNull()?.let { r2 -> r2.printStackTrace() }
                if (isAdded) {
                    Toast.makeText(requireContext(), R.string.ed_load_failed, Toast.LENGTH_LONG).show()
                    close()
                }
                return@quiet
            }
            if (view == null) {
                l.bmp.recycle()
                f.delete()
                return@quiet
            }
            origFile = f
            origW = l.origW
            origH = l.origH
            base = l.bmp
            current = l.bmp.copy(Bitmap.Config.ARGB_8888, true)
            editor.setBitmap(current, true)
            setIdle()
        }
    }

    // ---- Histórico ----

    /** Um passo: edições na foto (pode não ter) e como ficam os textos/formas depois dele. */
    private class Step(val raster: List<EditOp>, val objs: List<EdObj>)

    private val steps = ArrayList<Step>()
    private val redoSteps = ArrayList<Step>()
    private var selected = -1

    /** Textos e formas ainda ajustáveis (por cima da foto). */
    private val objects: List<EdObj> get() = steps.lastOrNull()?.objs ?: emptyList()

    private fun pushStep(st: Step) {
        redoSteps.clear()
        steps.add(st)
        runStep(st)
    }

    /** Edição na foto. [bake]: textos/formas são gravados antes (girar, recortar, cores...). */
    private fun pushRaster(op: EditOp, bake: Boolean) {
        val objs = objects
        val list = if (bake && objs.isNotEmpty()) listOf(EditOp.DrawObjects(objs), op) else listOf(op)
        if (bake) select(-1)
        pushStep(Step(list, if (bake) emptyList() else objs))
    }

    private fun pushObjects(list: List<EdObj>) = pushStep(Step(emptyList(), list))

    private fun replaceSelected(o: EdObj) {
        val i = selected
        if (i !in objects.indices) return
        pushObjects(objects.toMutableList().also { it[i] = o })
        select(i)
    }

    private fun runStep(st: Step) {
        syncObjects()
        if (st.raster.isEmpty()) {
            renderHistory()
            return
        }
        val cur = current ?: return
        val fail = {
            steps.remove(st)
            syncObjects()
            Toast.makeText(requireContext(), R.string.ed_no_memory, Toast.LENGTH_LONG).show()
            replay()
        }
        if (st.raster.all { it.inPlace }) {
            try {
                var b = cur
                for (op in st.raster) b = op.apply(b)
                current = b
            } catch (e: Throwable) {
                fail()
                return
            }
            editor.setBitmap(current, false)
            renderHistory()
            return
        }
        setBusy(getString(R.string.ed_working))
        Bg.quiet({
            var b = cur
            for (op in st.raster) {
                val nb = op.apply(b)
                if (nb !== b && b !== cur) b.recycle()
                b = nb
            }
            b
        }) { r ->
            if (view == null) return@quiet
            setIdle()
            val nb = r.getOrNull()
            if (nb == null) {
                fail()
                return@quiet
            }
            if (nb !== cur) {
                current = nb
                editor.setBitmap(nb, false)
                if (cur !== base) cur.recycle()
            } else {
                editor.setBitmap(nb, false)
            }
            renderHistory()
        }
    }

    private fun syncObjects() {
        editor.objects = objects
        if (selected >= objects.size) select(-1)
    }

    private fun select(i: Int) {
        selected = i
        editor.selected = i
    }

    private fun undo() {
        if (working) return
        if (discardPending()) return
        val st = steps.removeLastOrNull() ?: return
        redoSteps.add(st)
        select(-1)
        if (st.raster.isEmpty()) {
            syncObjects()
            buildPanel()
            renderHistory()
        } else {
            replay()
        }
    }

    private fun redoOne() {
        if (working) return
        discardPending()
        val st = redoSteps.removeLastOrNull() ?: return
        steps.add(st)
        select(-1)
        buildPanel()
        runStep(st)
    }

    /** Refaz tudo a partir do original (depois de desfazer). */
    private fun replay() {
        val b = base ?: return
        val list = steps.flatMap { it.raster }
        setBusy(getString(R.string.ed_working))
        Bg.quiet({
            var cur = b.copy(Bitmap.Config.ARGB_8888, true)
            for (op in list) {
                val nb = op.apply(cur)
                if (nb !== cur) cur.recycle()
                cur = nb
            }
            cur
        }) { r ->
            if (view == null) return@quiet
            val nb = r.getOrNull()
            if (nb == null) {
                Toast.makeText(requireContext(), R.string.ed_no_memory, Toast.LENGTH_LONG).show()
            } else {
                val old = current
                current = nb
                editor.setBitmap(nb, false)
                if (old != null && old !== base && old !== nb) old.recycle()
            }
            syncObjects()
            buildPanel()
            setIdle()
        }
    }

    private fun renderHistory() {
        val canUndo = steps.isNotEmpty() || hasPending()
        undoBtn.isEnabled = canUndo
        undoBtn.alpha = if (canUndo) 1f else 0.35f
        redoBtn.isEnabled = redoSteps.isNotEmpty()
        redoBtn.alpha = if (redoSteps.isNotEmpty()) 1f else 0.35f
    }

    private fun setBusy(text: String) {
        working = true
        busyText.text = text
        busy.visibility = View.VISIBLE
    }

    private fun setIdle() {
        working = false
        busy.visibility = View.GONE
        renderHistory()
    }

    // ---- Ferramentas ----

    private fun buildTools() {
        tools.removeAllViews()
        toolChip(R.string.ed_crop, EditorView.TOOL_CROP)
        actionChip(R.string.ed_rotate_left) { instant(EditOp.Rotate90(false)) }
        actionChip(R.string.ed_rotate_right) { instant(EditOp.Rotate90(true)) }
        toolChip(R.string.ed_straighten, EditorView.TOOL_STRAIGHTEN)
        actionChip(R.string.ed_flip_h) { instant(EditOp.Flip(true)) }
        actionChip(R.string.ed_flip_v) { instant(EditOp.Flip(false)) }
        toolChip(R.string.ed_adjust, EditorView.TOOL_ADJUST)
        actionChip(R.string.ed_invert) { instant(EditOp.Colors(EditOp.INVERT)) }
        toolChip(R.string.ed_draw, EditorView.TOOL_DRAW)
        toolChip(R.string.ed_text, EditorView.TOOL_TEXT)
        toolChip(R.string.ed_shapes, EditorView.TOOL_SHAPE)
        toolChip(R.string.ed_obscure, EditorView.TOOL_OBSCURE)
        selectTool(EditorView.TOOL_NONE)
    }

    private fun instant(op: EditOp) {
        if (working || current == null) return
        applyPending()
        selectTool(EditorView.TOOL_NONE)
        pushRaster(op, bake = true)
    }

    private fun toolChip(label: Int, t: Int) {
        val c = chip(getString(label)) {
            if (working || current == null) return@chip
            applyPending()
            selectTool(if (tool == t) EditorView.TOOL_NONE else t)
        }
        toolChips[t] = c
        tools.addView(c)
    }

    private fun actionChip(label: Int, onClick: () -> Unit) {
        tools.addView(chip(getString(label)) { onClick() })
    }

    private fun selectTool(t: Int, keepSelection: Boolean = false) {
        if (!keepSelection) select(-1)
        tool = t
        editor.previewColors = null
        editor.previewAngle = 0f
        angle = 0f
        adjust.fill(0)
        editor.tool = t
        for ((k, v) in toolChips) styleChip(v, k == t)
        applyToolParams()
        buildPanel()
        renderHistory()
    }

    /** Há ajuste/endireitar/recorte em andamento (ainda não aplicado)? */
    private fun hasPending(): Boolean = when (tool) {
        EditorView.TOOL_ADJUST -> adjust.any { it != 0 }
        EditorView.TOOL_STRAIGHTEN -> angle != 0f
        EditorView.TOOL_CROP -> current != null && !editor.cropIsFull()
        else -> false
    }

    /** Ao trocar de ferramenta ou salvar, o que está em prévia vira edição. */
    private fun applyPending() {
        if (!hasPending()) return
        val op = when (tool) {
            EditorView.TOOL_ADJUST -> EditOp.Colors(EditOp.adjustMatrix(adjust[0], adjust[1], adjust[2], adjust[3], adjust[4], adjust[5]))
            EditorView.TOOL_STRAIGHTEN -> EditOp.Straighten(angle)
            EditorView.TOOL_CROP -> {
                val r = editor.crop
                EditOp.Crop(android.graphics.Rect(r.left.roundToInt(), r.top.roundToInt(), r.right.roundToInt(), r.bottom.roundToInt()))
            }
            else -> return
        }
        val t = tool
        selectTool(EditorView.TOOL_NONE)
        pushRaster(op, bake = true)
        // Continua na mesma ferramenta depois de aplicar (ex.: outro ajuste).
        if (t != EditorView.TOOL_CROP) selectTool(t)
    }

    /** Desfazer com prévia aberta: só descarta a prévia. */
    private fun discardPending(): Boolean {
        if (!hasPending()) return false
        selectTool(tool)
        return true
    }

    private fun applyToolParams() {
        val b = current ?: return
        val unit = max(b.width, b.height) / 1500f
        editor.color = color
        editor.strokeWidthImg = max(1f, size * unit)
    }

    private fun textSize(): Float {
        val b = current ?: return 48f
        return (12 + size * 3) * max(b.width, b.height) / 1500f
    }

    private fun buildPanel() {
        panel.removeAllViews()
        when (tool) {
            EditorView.TOOL_CROP -> {
                hint(R.string.ed_hint_crop)
                val b = current
                val ratios = listOf(
                    getString(R.string.ed_ratio_free) to 0f,
                    getString(R.string.ed_ratio_original) to (if (b != null) b.width.toFloat() / b.height else 0f),
                    "1:1" to 1f, "4:3" to 4f / 3, "3:4" to 3f / 4, "16:9" to 16f / 9, "9:16" to 9f / 16,
                )
                val chips = ArrayList<TextView>()
                val row = rowScroll()
                ratios.forEachIndexed { i, (label, r) ->
                    val c = chip(label) {
                        editor.setCropRatio(r)
                        chips.forEachIndexed { j, v -> styleChip(v, j == i) }
                        renderHistory()
                    }
                    styleChip(c, i == 0)
                    chips.add(c)
                    row.addView(c)
                }
                editor.setCropRatio(0f)
                applyRow()
            }
            EditorView.TOOL_STRAIGHTEN -> {
                val label = label("")
                fun show() { label.text = getString(R.string.ed_angle, String.format("%.1f", angle)) }
                show()
                slider(-450, 450, 0) { v ->
                    angle = v / 10f
                    editor.previewAngle = angle
                    show()
                    renderHistory()
                }
                applyRow()
            }
            EditorView.TOOL_ADJUST -> {
                val names = intArrayOf(R.string.ed_brightness, R.string.ed_contrast, R.string.ed_saturation, R.string.ed_red, R.string.ed_green, R.string.ed_blue)
                names.forEachIndexed { i, n ->
                    labeledSlider(getString(n), -100, 100, 0) { v ->
                        adjust[i] = v
                        editor.previewColors = if (adjust.any { it != 0 })
                            EditOp.adjustMatrix(adjust[0], adjust[1], adjust[2], adjust[3], adjust[4], adjust[5]) else null
                        renderHistory()
                    }
                }
                applyRow()
            }
            EditorView.TOOL_DRAW -> {
                hint(R.string.ed_hint_draw)
                colors()
                labeledSlider(getString(R.string.ed_size), 1, 100, size) { size = it; applyToolParams() }
            }
            EditorView.TOOL_TEXT -> {
                if (!selectionRow()) hint(R.string.ed_hint_text)
                colors()
                sizeSlider()
            }
            EditorView.TOOL_SHAPE -> {
                if (!selectionRow()) hint(R.string.ed_hint_shape)
                val kinds = listOf(
                    R.string.ed_shape_rect to EditOp.SHAPE_RECT, R.string.ed_shape_square to EditOp.SHAPE_SQUARE,
                    R.string.ed_shape_circle to EditOp.SHAPE_CIRCLE, R.string.ed_shape_oval to EditOp.SHAPE_OVAL,
                    R.string.ed_shape_line to EditOp.SHAPE_LINE, R.string.ed_shape_arrow to EditOp.SHAPE_ARROW,
                    R.string.ed_shape_star to EditOp.SHAPE_STAR,
                )
                val row = rowScroll()
                val chips = ArrayList<TextView>()
                for ((label, k) in kinds) {
                    val c = chip(getString(label)) {
                        editor.shapeKind = k
                        chips.forEach { styleChip(it, it.tag == k) }
                        renderFill()
                        (objects.getOrNull(selected) as? EdObj.ShapeObj)?.let { o ->
                            if (o.kind != k) replaceSelected(o.copy(kind = k))
                        }
                    }
                    c.tag = k
                    styleChip(c, editor.shapeKind == k)
                    chips.add(c)
                    row.addView(c)
                }
                val fill = chip(getString(R.string.ed_fill)) {}
                fillChip = fill
                renderFill()
                fill.setOnClickListener {
                    // Linha não tem o que preencher.
                    if (editor.shapeKind == EditOp.SHAPE_LINE) return@setOnClickListener
                    editor.shapeFill = !editor.shapeFill
                    renderFill()
                    (objects.getOrNull(selected) as? EdObj.ShapeObj)?.let { o -> replaceSelected(o.copy(fill = editor.shapeFill)) }
                }
                row.addView(fill)
                colors()
                sizeSlider()
            }
            EditorView.TOOL_OBSCURE -> {
                hint(R.string.ed_hint_obscure)
                val row = rowScroll()
                val pix = chip(getString(R.string.ed_pixelate)) {}
                val blur = chip(getString(R.string.ed_blur)) {}
                fun render() {
                    styleChip(pix, obscurePixelate)
                    styleChip(blur, !obscurePixelate)
                }
                pix.setOnClickListener { obscurePixelate = true; render() }
                blur.setOnClickListener { obscurePixelate = false; render() }
                render()
                row.addView(pix)
                row.addView(blur)
                labeledSlider(getString(R.string.ed_strength), 1, 100, obscureStrength) { obscureStrength = it }
            }
        }
        panel.visibility = if (panel.childCount > 0) View.VISIBLE else View.GONE
    }

    private var fillChip: TextView? = null

    private fun renderFill() {
        val f = fillChip ?: return
        val line = editor.shapeKind == EditOp.SHAPE_LINE
        styleChip(f, editor.shapeFill && !line)
        f.alpha = if (line) 0.4f else 1f
    }

    /** Com um texto/forma selecionado: Excluir (e Editar texto). */
    private fun selectionRow(): Boolean {
        val o = objects.getOrNull(selected) ?: return false
        val row = rowScroll()
        if (o is EdObj.TextObj) row.addView(chip(getString(R.string.ed_edit_text)) { editText(selected) })
        row.addView(chip(getString(R.string.ed_delete)) {
            val i = selected
            if (i !in objects.indices) return@chip
            select(-1)
            pushObjects(objects.toMutableList().also { it.removeAt(i) })
            buildPanel()
        })
        hint(R.string.ed_hint_selected)
        return true
    }

    /** Tamanho: do próximo item ou do selecionado (prévia ao arrastar, edição ao soltar). */
    private fun sizeSlider() {
        labeledSlider(getString(R.string.ed_size), 1, 100, size, onDone = {
            objects.getOrNull(selected)?.let { replaceSelected(resized(it)) }
        }) {
            size = it
            applyToolParams()
            objects.getOrNull(selected)?.let { o -> editor.previewSelected(resized(o)) }
        }
    }

    private fun resized(o: EdObj): EdObj = when (o) {
        is EdObj.TextObj -> o.copy(size = textSize())
        is EdObj.ShapeObj -> o.copy(width = editor.strokeWidthImg)
    }

    private fun unit(): Float = current?.let { max(it.width, it.height) / 1500f } ?: 1f

    private fun applyRow() {
        val row = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        row.addView(chip(getString(R.string.ed_reset)) { if (!working) selectTool(tool) })
        row.addView(chip(getString(R.string.ed_apply)) { if (!working) applyPending() }.also { styleChip(it, true) })
        panel.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
    }

    // ---- Edições vindas da tela ----

    override fun onStroke(pts: FloatArray) {
        if (working) return
        pushRaster(EditOp.Stroke(pts, color, editor.strokeWidthImg), bake = false)
    }

    override fun onShape(x0: Float, y0: Float, x1: Float, y1: Float) {
        if (working) return
        val o = EdObj.ShapeObj(editor.shapeKind, x0, y0, x1, y1, color, editor.strokeWidthImg, editor.shapeFill)
        pushObjects(objects + o)
        select(objects.size - 1)
        buildPanel()
    }

    override fun onObscure(r: RectF) {
        if (working) return
        pushRaster(EditOp.Obscure(r, obscurePixelate, obscureStrength), bake = false)
    }

    override fun onTextTap(x: Float, y: Float) {
        if (working) return
        askText("") { t ->
            pushObjects(objects + EdObj.TextObj(t, x, y, textSize(), color))
            select(objects.size - 1)
            buildPanel()
        }
    }

    override fun onSelect(index: Int) {
        if (working) return
        select(index)
        val o = objects.getOrNull(index)
        if (o == null) {
            buildPanel()
            return
        }
        // Os controles passam a mostrar (e mudar) o item tocado.
        color = o.color
        val target = when (o) {
            is EdObj.TextObj -> {
                size = ((o.size / unit() - 12) / 3).roundToInt().coerceIn(1, 100)
                EditorView.TOOL_TEXT
            }
            is EdObj.ShapeObj -> {
                size = (o.width / unit()).roundToInt().coerceIn(1, 100)
                editor.shapeKind = o.kind
                editor.shapeFill = o.fill
                EditorView.TOOL_SHAPE
            }
        }
        if (tool != target) selectTool(target, keepSelection = true) else {
            applyToolParams()
            buildPanel()
        }
    }

    override fun onObjectEdited(index: Int, obj: EdObj) {
        if (working || index !in objects.indices) return
        pushObjects(objects.toMutableList().also { it[index] = obj })
        select(index)
    }

    override fun onObjectTap(index: Int) {
        if (objects.getOrNull(index) is EdObj.TextObj) editText(index)
    }

    private fun editText(index: Int) {
        val o = objects.getOrNull(index) as? EdObj.TextObj ?: return
        askText(o.text) { t -> if (t != o.text) replaceSelected(o.copy(text = t)) }
    }

    private fun askText(initial: String, done: (String) -> Unit) {
        val ctx = requireContext()
        val input = EditText(ctx).apply {
            setHint(R.string.ed_text_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            maxLines = 5
            setText(initial)
            setSelection(initial.length)
        }
        val box = FrameLayout(ctx).apply {
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(input)
        }
        val d = AlertDialog.Builder(ctx)
            .setTitle(R.string.ed_text_title)
            .setView(box)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val t = input.text.toString().trimEnd()
                if (t.isNotBlank() && view != null && !working) done(t)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        d.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        d.show()
        input.requestFocus()
    }

    // ---- Salvar ----

    private fun askSave() {
        val s = session ?: return
        if (working || current == null) return
        applyPending()
        if (working) {
            // Aplicando a prévia: salva quando terminar.
            busy.post(object : Runnable {
                override fun run() {
                    if (view == null) return
                    if (working) busy.postDelayed(this, 100) else askSave()
                }
            })
            return
        }
        if (steps.isEmpty()) {
            Toast.makeText(requireContext(), R.string.ed_nothing, Toast.LENGTH_SHORT).show()
            return
        }
        val fmt = PhotoSave.formatFor(s.item.ext)
        if (fmt == null) {
            // HEIC, BMP...: não dá para gravar no mesmo formato; só cópia em JPEG.
            AlertDialog.Builder(requireContext())
                .setTitle(R.string.ed_save_title)
                .setMessage(getString(R.string.ed_save_over_format, s.item.ext.uppercase()))
                .setPositiveButton(R.string.ed_save_copy) { _, _ -> askCopyName(PhotoSave.JPEG) }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
            return
        }
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.ed_save_title)
            .setItems(arrayOf(getString(R.string.ed_save_over), getString(R.string.ed_save_copy))) { _, which ->
                if (which == 0) confirmOverwrite(fmt) else askCopyName(fmt)
            }
            .show()
    }

    private fun confirmOverwrite(fmt: PhotoSave.Format) {
        val s = session ?: return
        val b = current ?: return
        val msg = StringBuilder(getString(R.string.ed_save_over_confirm))
        val loaded = base
        if (loaded != null && (loaded.width < origW || loaded.height < origH)) {
            msg.append("\n\n").append(getString(R.string.ed_save_over_reduced, b.width, b.height, origW, origH))
        }
        if (s.source is DriveSource) msg.append("\n\n").append(getString(R.string.ed_save_over_drive))
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.ed_save_over)
            .setMessage(msg)
            .setPositiveButton(R.string.ed_save_over) { _, _ -> save(fmt, null) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun askCopyName(fmt: PhotoSave.Format) {
        val s = session ?: return
        val ctx = requireContext()
        val stem = s.item.name.substringBeforeLast('.', s.item.name)
        val ext = if (fmt === PhotoSave.JPEG) "jpg" else s.item.ext
        var name = stem + getString(R.string.ed_copy_suffix) + "." + ext
        var n = 2
        while (name in s.siblingNames) name = stem + getString(R.string.ed_copy_suffix) + " ($n)." + ext.also { n++ }
        val input = EditText(ctx).apply {
            setText(name)
            setSingleLine()
            setSelection(0, name.length - ext.length - 1)
        }
        val box = FrameLayout(ctx).apply {
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(input)
        }
        val d = AlertDialog.Builder(ctx)
            .setTitle(R.string.ed_copy_title)
            .setView(box)
            .setPositiveButton(R.string.ed_save) { _, _ ->
                val chosen = input.text.toString().trim()
                if (chosen.isEmpty()) return@setPositiveButton
                if (chosen in s.siblingNames) {
                    Toast.makeText(ctx, getString(R.string.ed_save_failed, getString(R.string.ed_name_exists)), Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                save(fmt, chosen)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        d.window?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        d.show()
    }

    /** [newName] null = por cima do original. */
    private fun save(fmt: PhotoSave.Format, newName: String?) {
        val s = session ?: return
        // Textos e formas entram na foto ao salvar (desfazer volta a deixá-los ajustáveis).
        if (objects.isNotEmpty()) {
            select(-1)
            pushStep(Step(listOf(EditOp.DrawObjects(objects)), emptyList()))
        }
        val b = current ?: return
        setBusy(getString(R.string.ed_saving))
        val app = requireContext().applicationContext
        val orig = origFile
        Bg.quiet({
            val out = File(File(app.cacheDir, "editor"), "out." + fmt.ext)
            try {
                PhotoSave.write(b, fmt, out, orig)
                // Lista sem a pasta (Recentes): a origem descobre pelo próprio arquivo.
                val parent = s.parentId ?: runCatching { s.source.parentOf(s.item) }.getOrNull()
                val saved = if (newName == null) {
                    s.source.overwrite(parent, s.item, fmt.mime, out)
                } else {
                    val dir = parent ?: throw java.io.IOException(app.getString(R.string.ed_no_folder))
                    out.inputStream().use { s.source.write(dir, newName, fmt.mime, out.length(), it, { false }, {}) }
                }
                // Arquivo comum: a galeria do aparelho vê a mudança.
                if (saved.id.startsWith("/")) {
                    android.media.MediaScannerConnection.scanFile(app, arrayOf(saved.id), null, null)
                }
                saved
            } finally {
                out.delete()
            }
        }) { r ->
            if (view == null) return@quiet
            setIdle()
            val saved = r.getOrElse { e ->
                Toast.makeText(requireContext(), getString(R.string.ed_save_failed, e.message ?: e.javaClass.simpleName), Toast.LENGTH_LONG).show()
                return@quiet
            }
            // Mesmos dados de busca do item original (raiz/pasta).
            saved.rootId = s.item.rootId
            saved.parentId = s.item.parentId
            saved.parentPath = s.item.parentPath
            Toast.makeText(
                requireContext(),
                if (newName == null) getString(R.string.ed_saved_over) else getString(R.string.ed_saved_copy, saved.name),
                Toast.LENGTH_SHORT,
            ).show()
            steps.clear()
            redoSteps.clear()
            s.onSaved(saved, newName == null)
            close()
        }
    }

    // ---- Fechar ----

    private fun confirmClose() {
        if (working && current == null) {
            close()
            return
        }
        if (steps.isEmpty() && !hasPending()) {
            close()
            return
        }
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.ed_discard_title)
            .setMessage(R.string.ed_discard_msg)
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
            e.isCtrlPressed && e.keyCode == KeyEvent.KEYCODE_Z && e.isShiftPressed -> redoOne()
            e.isCtrlPressed && e.keyCode == KeyEvent.KEYCODE_Z -> undo()
            e.isCtrlPressed && e.keyCode == KeyEvent.KEYCODE_Y -> redoOne()
            e.isCtrlPressed && e.keyCode == KeyEvent.KEYCODE_S -> askSave()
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

    private fun hint(text: Int) {
        panel.addView(TextView(requireContext()).apply {
            setText(text)
            setTextColor(0xB3FFFFFF.toInt())
            textSize = 13f
            setPadding(0, dp(2), 0, dp(4))
        })
    }

    private fun label(text: String) = TextView(requireContext()).apply {
        this.text = text
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        panel.addView(this)
    }

    private fun rowScroll(): LinearLayout {
        val row = LinearLayout(requireContext()).apply { orientation = LinearLayout.HORIZONTAL }
        panel.addView(HorizontalScrollView(requireContext()).apply {
            isHorizontalScrollBarEnabled = false
            addView(row)
        }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(4) })
        return row
    }

    private fun slider(min: Int, maxV: Int, value: Int, onChange: (Int) -> Unit): SeekBar {
        val sb = SeekBar(requireContext()).apply {
            max = maxV - min
            progress = value - min
            progressTintList = ColorStateList.valueOf(AMBER)
            thumbTintList = ColorStateList.valueOf(AMBER)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) { if (fromUser) onChange(p + min) }
                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) {}
            })
        }
        panel.addView(sb, LinearLayout.LayoutParams(-1, dp(36)))
        return sb
    }

    private fun labeledSlider(name: String, min: Int, maxV: Int, value: Int, onDone: ((Int) -> Unit)? = null, onChange: (Int) -> Unit) {
        val row = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val lbl = TextView(requireContext()).apply {
            text = name
            setTextColor(Color.WHITE)
            textSize = 13f
        }
        val num = TextView(requireContext()).apply {
            text = value.toString()
            setTextColor(0xB3FFFFFF.toInt())
            textSize = 13f
            gravity = Gravity.END
        }
        val sb = SeekBar(requireContext()).apply {
            max = maxV - min
            progress = value - min
            progressTintList = ColorStateList.valueOf(AMBER)
            thumbTintList = ColorStateList.valueOf(AMBER)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) {
                    num.text = (p + min).toString()
                    if (fromUser) onChange(p + min)
                }
                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) {}
            })
        }
        if (onDone != null) sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) {
                num.text = (p + min).toString()
                if (fromUser) onChange(p + min)
            }
            override fun onStartTrackingTouch(s: SeekBar) {}
            override fun onStopTrackingTouch(s: SeekBar) = onDone(s.progress + min)
        })
        row.addView(lbl, LinearLayout.LayoutParams(dp(88), -2))
        row.addView(sb, LinearLayout.LayoutParams(0, dp(36), 1f))
        row.addView(num, LinearLayout.LayoutParams(dp(36), -2))
        panel.addView(row, LinearLayout.LayoutParams(-1, -2))
    }

    private fun colors() {
        val row = rowScroll()
        val swatches = ArrayList<View>()
        for (c in PALETTE) {
            val v = View(requireContext())
            fun paint(on: Boolean) {
                v.background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(c)
                    setStroke(dp(if (on) 3 else 1), if (on) AMBER else 0xFF666666.toInt())
                }
            }
            v.tag = c
            paint(c == color)
            v.setOnClickListener {
                color = c
                applyToolParams()
                objects.getOrNull(selected)?.let { o -> if (o.color != c) replaceSelected(o.withColor(c)) }
                for (s in swatches) {
                    val sc = s.tag as Int
                    (s.background as GradientDrawable).setStroke(dp(if (sc == c) 3 else 1), if (sc == c) AMBER else 0xFF666666.toInt())
                }
            }
            swatches.add(v)
            row.addView(v, LinearLayout.LayoutParams(dp(32), dp(32)).apply { marginEnd = dp(10) })
        }
    }

    companion object {
        private const val TAG = "photo_editor"
        private const val AMBER = 0xFFFFC107.toInt()
        private val PALETTE = intArrayOf(
            0xFFFFFFFF.toInt(), 0xFF000000.toInt(), 0xFFF44336.toInt(), 0xFFFF9800.toInt(),
            0xFFFFC107.toInt(), 0xFF4CAF50.toInt(), 0xFF2196F3.toInt(), 0xFF9C27B0.toInt(),
        )

        private var pending: Session? = null

        /**
         * Abre o editor por cima do visualizador. [onSaved] recebe o arquivo salvo e se ele
         * substituiu o original (true) ou é um arquivo novo (false).
         */
        fun open(
            act: FragmentActivity, item: FileItem, source: FileSource, parentId: String?,
            siblingNames: Set<String>, onSaved: (FileItem, Boolean) -> Unit,
        ) {
            val fm = act.supportFragmentManager
            if (fm.isStateSaved || fm.findFragmentByTag(TAG) != null) return
            pending = Session(item, source, parentId, siblingNames, onSaved)
            fm.beginTransaction().add(R.id.viewer_host, PhotoEditorFragment(), TAG).commit()
        }

        fun find(act: FragmentActivity): PhotoEditorFragment? =
            act.supportFragmentManager.findFragmentByTag(TAG) as? PhotoEditorFragment
    }
}
