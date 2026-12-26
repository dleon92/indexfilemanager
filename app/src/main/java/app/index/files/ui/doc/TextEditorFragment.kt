package app.index.files.ui.doc

import android.annotation.SuppressLint
import android.graphics.Typeface
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.text.format.Formatter
import android.util.Log
import android.util.TypedValue
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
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
import app.index.files.data.NotEditable
import app.index.files.ui.MainActivity
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/**
 * Editor de texto puro (.txt, .md, .log, .json…), aberto por cima do leitor de documentos.
 * Guarda a codificação (UTF-8, UTF-8 com BOM, UTF-16, Windows-1252) e as quebras de linha
 * (LF ou CRLF) do arquivo ao salvar. Salvar grava por cima e o editor continua aberto.
 */
class TextEditorFragment : Fragment(R.layout.fragment_text_editor), MainActivity.KeyTarget {

    private class Session(
        var item: FileItem, val src: FileSource, val parentId: String?, val markdown: Boolean,
        val onSaved: (FileItem) -> Unit,
    )

    /** Como o arquivo estava gravado (para salvar igual). */
    private class Format(val charset: Charset, val bom: ByteArray, val crlf: Boolean)

    /** Uma alteração: em [start], [old] virou [new]. */
    private class Change(var start: Int, var old: String, var new: String, var time: Long)

    private var session: Session? = null
    private lateinit var text: EditText
    private lateinit var info: TextView
    private lateinit var undoBtn: ImageButton
    private lateinit var redoBtn: ImageButton
    private var preview: WebView? = null
    private lateinit var formatBar: View
    private var format = Format(Charsets.UTF_8, ByteArray(0), false)
    private var loaded = false
    private var saving = false
    private var saved = ""
    private var dirty = false
    private val undo = ArrayList<Change>()
    private val redo = ArrayList<Change>()
    private var applying = false
    private var pendingOld = ""
    private val dirtyCheck = Runnable { refreshDirty() }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val s = pending
        pending = null
        if (s == null) {
            view.post { close() }
            return
        }
        session = s
        text = view.findViewById(R.id.te_text)
        info = view.findViewById(R.id.te_info)
        undoBtn = view.findViewById(R.id.te_undo)
        redoBtn = view.findViewById(R.id.te_redo)
        view.findViewById<TextView>(R.id.te_name).text = s.item.name
        view.findViewById<View>(R.id.te_back).setOnClickListener { confirmClose() }
        view.findViewById<View>(R.id.te_save).setOnClickListener { save() }
        undoBtn.setOnClickListener { step(undo, redo) }
        redoBtn.setOnClickListener { step(redo, undo) }
        view.findViewById<View>(R.id.te_preview).apply {
            visibility = if (s.markdown) View.VISIBLE else View.GONE
            setOnClickListener { togglePreview() }
        }
        // Formatos de código e dados: letra de largura fixa, sem corretor e sem maiúscula automática.
        val ext = s.item.name.substringAfterLast('.', "").lowercase()
        if (ext !in PROSE) {
            text.typeface = Typeface.MONOSPACE
            text.textSize = 14f
            text.inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        text.addTextChangedListener(watcher)
        formatBar = view.findViewById(R.id.te_format)
        if (s.markdown) buildFormatBar(view.findViewById(R.id.te_format_row))
        updateInfo()
        updateUndo()

        val top = view.findViewById<View>(R.id.te_top)
        val content = view.findViewById<View>(R.id.te_content)
        ViewCompat.setOnApplyWindowInsetsListener(view) { _, wi ->
            val b = wi.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val ime = wi.getInsets(WindowInsetsCompat.Type.ime())
            top.setPadding(b.left, b.top, b.right, 0)
            content.setPadding(b.left, 0, b.right, 0)
            formatBar.setPadding(b.left, 0, b.right, 0)
            view.setPadding(0, 0, 0, maxOf(b.bottom, ime.bottom))
            wi
        }
        ViewCompat.requestApplyInsets(view)
        requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = if (preview != null) togglePreview() else confirmClose()
        })
        load(s)
    }

    // ---- Abrir ----

    private fun load(s: Session) {
        val app = requireContext().applicationContext
        Bg.quiet({
            // Arquivo novo (vazio): nada a ler.
            if (s.item.size == 0L) ByteArray(0) to false else TextDocs.readCapped(s.src.openRead(s.item), MAX_BYTES)
        }) { r ->
            if (view == null) return@quiet
            view?.findViewById<View>(R.id.te_progress)?.visibility = View.GONE
            val (bytes, more) = r.getOrElse { e ->
                Log.w("Index", "editor de texto", e)
                Toast.makeText(app, R.string.te_load_failed, Toast.LENGTH_LONG).show()
                close()
                return@quiet
            }
            if (more) {
                Toast.makeText(app, getString(R.string.te_too_big, Formatter.formatShortFileSize(app, MAX_BYTES.toLong())), Toast.LENGTH_LONG).show()
                close()
                return@quiet
            }
            val (content, fmt) = decode(bytes)
            format = fmt
            saved = content
            applying = true
            text.setText(content)
            applying = false
            text.visibility = View.VISIBLE
            if (s.markdown) formatBar.visibility = View.VISIBLE
            loaded = true
            // Arquivo novo: já com o teclado aberto para escrever.
            if (content.isEmpty()) {
                text.requestFocus()
                imm()?.showSoftInput(text, 0)
            }
        }
    }

    // ---- Desfazer / refazer ----

    private val watcher = object : TextWatcher {
        override fun beforeTextChanged(t: CharSequence, start: Int, count: Int, after: Int) {
            if (!applying) pendingOld = t.subSequence(start, start + count).toString()
        }

        override fun onTextChanged(t: CharSequence, start: Int, before: Int, count: Int) {
            if (applying || !loaded) return
            record(start, pendingOld, t.subSequence(start, start + count).toString())
        }

        override fun afterTextChanged(e: Editable) {
            if (applying || !loaded) return
            text.removeCallbacks(dirtyCheck)
            text.postDelayed(dirtyCheck, 300)
            if (!dirty) {
                dirty = true
                updateInfo()
            }
        }
    }

    private fun record(start: Int, old: String, new: String) {
        if (old == new) return
        redo.clear()
        val now = System.currentTimeMillis()
        val last = undo.lastOrNull()
        // Digitação seguida (ou apagando seguido) vira um passo só, até uma pausa ou um espaço.
        if (last != null && now - last.time < MERGE_MS) {
            if (old.isEmpty() && last.old.isEmpty() && start == last.start + last.new.length && !new.startsWith(" ") && !new.startsWith("\n")) {
                last.new += new
                last.time = now
                updateUndo()
                return
            }
            if (new.isEmpty() && last.new.isEmpty() && start + old.length == last.start) {
                last.start = start
                last.old = old + last.old
                last.time = now
                updateUndo()
                return
            }
        }
        undo.add(Change(start, old, new, now))
        if (undo.size > MAX_STEPS) undo.removeAt(0)
        updateUndo()
    }

    /** Desfaz (de [from] = undo) ou refaz (de [from] = redo) um passo. */
    private fun step(from: ArrayList<Change>, to: ArrayList<Change>) {
        if (!loaded || preview != null) return
        val c = from.removeLastOrNull() ?: return
        val e = text.text ?: return
        val undoing = from === undo
        val (put, remove) = if (undoing) c.old to c.new else c.new to c.old
        applying = true
        val end = (c.start + remove.length).coerceAtMost(e.length)
        e.replace(c.start.coerceAtMost(e.length), end, put)
        applying = false
        text.setSelection((c.start + put.length).coerceAtMost(text.length()))
        c.time = 0 // não junta com a próxima digitação
        to.add(c)
        updateUndo()
        refreshDirty()
    }

    private fun updateUndo() {
        if (!::undoBtn.isInitialized) return
        undoBtn.isEnabled = undo.isNotEmpty()
        undoBtn.alpha = if (undo.isNotEmpty()) 1f else 0.35f
        redoBtn.isEnabled = redo.isNotEmpty()
        redoBtn.alpha = if (redo.isNotEmpty()) 1f else 0.35f
    }

    private fun refreshDirty() {
        if (view == null) return
        val d = text.text.toString() != saved
        if (d != dirty) {
            dirty = d
            updateInfo()
        }
    }

    private fun updateInfo() {
        val s = session ?: return
        val kind = when {
            preview != null -> getString(R.string.te_kind_preview)
            s.markdown -> getString(R.string.te_kind_md)
            else -> getString(R.string.te_kind_text)
        }
        info.text = when {
            saving -> getString(R.string.te_saving)
            dirty -> "$kind · ${getString(R.string.te_unsaved)}"
            else -> kind
        }
    }

    // ---- Formatação do Markdown ----

    private fun buildFormatBar(row: android.widget.LinearLayout) {
        val d = resources.displayMetrics.density
        fun btn(label: CharSequence, desc: Int, action: () -> Unit) {
            row.addView(TextView(requireContext()).apply {
                text = label
                contentDescription = getString(desc)
                tooltipText = getString(desc)
                gravity = android.view.Gravity.CENTER
                minWidth = (44 * d).toInt()
                setPadding((10 * d).toInt(), 0, (10 * d).toInt(), 0)
                textSize = 17f
                setTextColor(color(R.attr.idxText))
                val tv = TypedValue()
                requireContext().theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tv, true)
                setBackgroundResource(tv.resourceId)
                setOnClickListener { if (loaded && preview == null) action() }
            }, android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
        fun styled(t: String, span: Any) = android.text.SpannableString(t).apply { setSpan(span, 0, t.length, 0) }
        btn(styled("N", android.text.style.StyleSpan(Typeface.BOLD)), R.string.te_fmt_bold) { wrap("**") }
        btn(styled("I", android.text.style.StyleSpan(Typeface.ITALIC)), R.string.te_fmt_italic) { wrap("*") }
        btn(styled("S", android.text.style.StrikethroughSpan()), R.string.te_fmt_strike) { wrap("~~") }
        btn("H", R.string.te_fmt_heading) { heading() }
        btn("•", R.string.te_fmt_bullet) { linePrefix(Regex("^[-*+] (?!\\[[ xX]] )"), "- ") }
        btn("1.", R.string.te_fmt_numbered) { numbered() }
        btn("☐", R.string.te_fmt_task) { linePrefix(Regex("^[-*+] \\[[ xX]] "), "- [ ] ") }
        btn("❝", R.string.te_fmt_quote) { linePrefix(Regex("^> ?"), "> ") }
        btn(styled("</>", android.text.style.TypefaceSpan("monospace")), R.string.te_fmt_code) { code() }
        btn("—", R.string.te_fmt_rule) { rule() }
    }

    /** Troca [from, to) por [put] (um passo só no desfazer) e seleciona [selStart, selEnd). */
    private fun replace(from: Int, to: Int, put: String, selStart: Int, selEnd: Int = selStart) {
        val e = text.text ?: return
        undo.lastOrNull()?.time = 0 // não junta com a digitação anterior
        e.replace(from, to, put)
        undo.lastOrNull()?.time = 0
        val n = text.length()
        text.setSelection(selStart.coerceIn(0, n), selEnd.coerceIn(0, n))
        text.requestFocus()
    }

    private fun sel(): Pair<Int, Int> {
        val a = text.selectionStart.coerceAtLeast(0)
        val b = text.selectionEnd.coerceAtLeast(0)
        return minOf(a, b) to maxOf(a, b)
    }

    /** Negrito, itálico, riscado, código: põe ou tira [m] em volta da seleção. */
    private fun wrap(m: String) {
        val e = text.text?.toString() ?: return
        val (s, t) = sel()
        val k = m.length
        if (s == t) {
            // Cursor logo antes do fechamento (acabou de digitar dentro): só passa por cima.
            if (e.startsWith(m, s) && !(m == "*" && e.startsWith("**", s))) {
                text.setSelection(s + k)
                return
            }
            replace(s, s, m + m, s + k)
            return
        }
        val inner = e.substring(s, t)
        when {
            // A seleção já inclui os marcadores: tira.
            inner.length >= 2 * k && inner.startsWith(m) && inner.endsWith(m) && !(m == "*" && inner.startsWith("**") && !inner.startsWith("***")) ->
                replace(s, t, inner.substring(k, inner.length - k), s, t - 2 * k)
            // Marcadores logo em volta da seleção: tira (um "*" não conta se faz parte de "**").
            s >= k && e.startsWith(m, s - k) && e.startsWith(m, t) &&
                (m != "*" || ((s < 2 || e[s - 2] != '*') && (t + 1 >= e.length || e[t + 1] != '*'))) ->
                replace(s - k, t + k, inner, s - k, t - k)
            else -> replace(s, t, m + inner + m, s + k, t + k)
        }
    }

    /** Linhas tocadas pela seleção: início da primeira e fim da última. */
    private fun lineRange(e: String, s: Int, t: Int): Pair<Int, Int> {
        val start = e.lastIndexOf('\n', (s - 1).coerceAtLeast(-1)).let { if (s == 0) 0 else it + 1 }
        val endAt = if (t > s && t > 0 && e[t - 1] == '\n') t - 1 else t
        val end = e.indexOf('\n', endAt).let { if (it < 0) e.length else it }
        return start to end
    }

    /** Aplica [f] a cada linha da seleção, mantendo o cursor no lugar certo. */
    private fun mapLines(f: (List<String>) -> List<String>) {
        val e = text.text?.toString() ?: return
        val (s, t) = sel()
        val (a, b) = lineRange(e, s, t)
        val old = e.substring(a, b).split('\n')
        val new = f(old)
        val joined = new.joinToString("\n")
        val firstDelta = new[0].length - old[0].length
        if (s == t) replace(a, b, joined, (s + firstDelta).coerceAtLeast(a))
        else replace(a, b, joined, a, a + joined.length)
    }

    /** Lista, tarefa, citação: tira o prefixo se todas as linhas têm, senão põe (trocando outro tipo de lista). */
    private fun linePrefix(has: Regex, add: String) = mapLines { lines ->
        val body = lines.filter { it.isNotBlank() }.ifEmpty { lines }
        val all = body.all { has.containsMatchIn(it) }
        lines.map { l ->
            when {
                all -> has.replaceFirst(l, "")
                l.isBlank() && lines.size > 1 -> l
                else -> add + ANY_PREFIX.replaceFirst(l, "")
            }
        }
    }

    private fun numbered() = mapLines { lines ->
        val num = Regex("^\\d{1,9}[.)] ")
        val body = lines.filter { it.isNotBlank() }.ifEmpty { lines }
        if (body.all { num.containsMatchIn(it) }) return@mapLines lines.map { num.replaceFirst(it, "") }
        var n = 0
        lines.map { l -> if (l.isBlank() && lines.size > 1) l else "${++n}. " + ANY_PREFIX.replaceFirst(l, "") }
    }

    /** Título: sem → # → ## → ### → sem. */
    private fun heading() = mapLines { lines ->
        val h = Regex("^(#{1,6}) +")
        val level = h.find(lines[0])?.groupValues?.get(1)?.length ?: 0
        val next = if (level >= 3) 0 else level + 1
        lines.map { l ->
            val bare = h.replaceFirst(l, "")
            if (next == 0) bare else "#".repeat(next) + " " + bare
        }
    }

    /** Código: em linha (crases) ou, com várias linhas selecionadas, bloco ```. */
    private fun code() {
        val e = text.text?.toString() ?: return
        val (s, t) = sel()
        if (s == t || !e.substring(s, t).contains('\n')) {
            wrap("`")
            return
        }
        val (a, b) = lineRange(e, s, t)
        val block = e.substring(a, b)
        val fenced = "```\n$block\n```"
        replace(a, b, fenced, a, a + fenced.length)
    }

    /** Linha divisória numa linha própria, com o cursor na linha seguinte. */
    private fun rule() {
        val e = text.text?.toString() ?: return
        val (s, t) = sel()
        val before = if (s == 0 || e[s - 1] == '\n') "" else "\n"
        val put = "$before---\n"
        val cursor = s + put.length
        replace(s, t, put, cursor)
    }

    // ---- Pré-visualização do Markdown ----

    @SuppressLint("SetJavaScriptEnabled")
    private fun togglePreview() {
        val box = view?.findViewById<FrameLayout>(R.id.te_content) ?: return
        val p = preview
        if (p != null) {
            box.removeView(p)
            p.destroy()
            preview = null
            text.visibility = View.VISIBLE
            formatBar.visibility = View.VISIBLE
            updateInfo()
            return
        }
        if (!loaded) return
        imm()?.hideSoftInputFromWindow(text.windowToken, 0)
        val out = Html(6_000_000)
        TextDocs.markdown(text.text.toString(), out)
        if (out.length == 0) out.raw("<p class=\"note\">Documento sem texto.</p>")
        val html = out.build(css())
        val w = WebView(requireContext())
        w.settings.apply {
            javaScriptEnabled = false
            allowFileAccess = false
            allowContentAccess = false
            blockNetworkLoads = true
            blockNetworkImage = true
            cacheMode = WebSettings.LOAD_NO_CACHE
            defaultTextEncodingName = "utf-8"
        }
        w.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
        }
        w.setBackgroundColor(color(R.attr.idxBg))
        box.addView(w, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        w.loadDataWithBaseURL("about:blank", html, "text/html", "utf-8", null)
        preview = w
        text.visibility = View.INVISIBLE
        formatBar.visibility = View.GONE
        updateInfo()
    }

    private fun css(): Html.Css {
        val bg = color(R.attr.idxBg)
        val muted = color(R.attr.idxTextSecondary)
        fun ch(s: Int) = (((bg shr s) and 0xFF) * 0.82f + ((muted shr s) and 0xFF) * 0.18f).toInt() shl s
        return Html.Css(bg, color(R.attr.idxText), muted, color(R.attr.idxAccent), ch(16) or ch(8) or ch(0))
    }

    private fun color(attr: Int): Int {
        val tv = TypedValue()
        requireContext().theme.resolveAttribute(attr, tv, true)
        return tv.data
    }

    // ---- Salvar ----

    private fun save(then: (() -> Unit)? = null) {
        val s = session ?: return
        if (!loaded || saving) return
        val content = text.text.toString()
        if (content == saved && then == null) {
            Toast.makeText(requireContext(), R.string.te_saved, Toast.LENGTH_SHORT).show()
            return
        }
        saving = true
        updateInfo()
        val app = requireContext().applicationContext
        val fmt = format
        Bg.quiet({
            val (bytes, used) = encode(content, fmt)
            val out = File(File(app.cacheDir, "editor"), "text.tmp").apply { parentFile?.mkdirs() }
            try {
                out.writeBytes(bytes)
                val parent = s.parentId ?: runCatching { s.src.parentOf(s.item) }.getOrNull()
                val mime = s.item.mime.takeIf { it.startsWith("text/") } ?: if (s.markdown) "text/markdown" else "text/plain"
                val result = s.src.overwrite(parent, s.item, mime, out)
                if (result.id.startsWith("/")) android.media.MediaScannerConnection.scanFile(app, arrayOf(result.id), null, null)
                Triple(result, used, fmt.charset != used.charset)
            } finally {
                out.delete()
            }
        }) { r ->
            saving = false
            if (view == null) return@quiet
            val (item, used, switched) = r.getOrElse { e ->
                Log.w("Index", "salvar texto", e)
                updateInfo()
                val msg = if (e is NotEditable && s.src is app.index.files.data.UriSource) getString(R.string.te_read_only)
                else getString(R.string.te_save_failed, e.message ?: e.javaClass.simpleName)
                Toast.makeText(app, msg, Toast.LENGTH_LONG).show()
                return@quiet
            }
            item.rootId = s.item.rootId
            item.parentId = s.item.parentId
            item.parentPath = s.item.parentPath
            s.item = item
            format = used
            saved = content
            dirty = text.text.toString() != saved
            updateInfo()
            if (switched) Toast.makeText(app, R.string.te_utf8_note, Toast.LENGTH_LONG).show()
            else Toast.makeText(app, R.string.te_saved, Toast.LENGTH_SHORT).show()
            s.onSaved(item)
            then?.invoke()
        }
    }

    // ---- Fechar ----

    private fun confirmClose() {
        if (saving) return
        refreshDirty()
        if (!loaded || !dirty) {
            close()
            return
        }
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.te_discard_title)
            .setMessage(R.string.te_discard_msg)
            .setPositiveButton(R.string.te_save) { _, _ -> save { close() } }
            .setNegativeButton(R.string.te_discard) { _, _ -> close() }
            .setNeutralButton(R.string.te_keep, null)
            .show()
    }

    private fun close() {
        if (::text.isInitialized) imm()?.hideSoftInputFromWindow(text.windowToken, 0)
        val fm = parentFragmentManager
        if (!fm.isStateSaved) fm.beginTransaction().remove(this).commit()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        if (::text.isInitialized) text.removeCallbacks(dirtyCheck)
        preview?.destroy()
        preview = null
        session = null
    }

    private fun imm() = context?.getSystemService(android.view.inputmethod.InputMethodManager::class.java)

    // ---- Teclado físico ----

    override fun onKey(e: KeyEvent): Boolean {
        if (e.isCtrlPressed) {
            when (e.keyCode) {
                KeyEvent.KEYCODE_S -> { save(); return true }
                KeyEvent.KEYCODE_Z -> { if (e.isShiftPressed) step(redo, undo) else step(undo, redo); return true }
                KeyEvent.KEYCODE_Y -> { step(redo, undo); return true }
                KeyEvent.KEYCODE_P -> { if (session?.markdown == true) togglePreview(); return true }
                KeyEvent.KEYCODE_B -> { if (session?.markdown == true && preview == null) wrap("**"); return true }
                KeyEvent.KEYCODE_I -> { if (session?.markdown == true && preview == null) wrap("*"); return true }
            }
            return false
        }
        if (e.keyCode == KeyEvent.KEYCODE_ESCAPE) {
            if (preview != null) togglePreview() else confirmClose()
            return true
        }
        return false
    }

    companion object {
        private const val TAG = "text_editor"
        private const val MAX_BYTES = 2 * 1024 * 1024
        private const val MAX_STEPS = 500
        private const val MERGE_MS = 1200L
        private val PROSE = setOf("txt", "text", "md", "markdown", "")

        /** Qualquer prefixo de lista/tarefa/citação/numeração (trocado ao mudar o tipo da linha). */
        private val ANY_PREFIX = Regex("^(?:[-*+] \\[[ xX]] |[-*+] |\\d{1,9}[.)] |> ?)")
        private var pending: Session? = null

        /** Formatos que o editor abre (texto puro e Markdown). */
        fun canEdit(kind: DocKind) = kind == DocKind.TEXT || kind == DocKind.MARKDOWN

        /** Abre o editor por cima do leitor. [onSaved] recebe o arquivo depois de cada salvamento. */
        fun open(act: FragmentActivity, item: FileItem, src: FileSource, parentId: String?, markdown: Boolean, onSaved: (FileItem) -> Unit) {
            val fm = act.supportFragmentManager
            if (fm.isStateSaved || fm.findFragmentByTag(TAG) != null) return
            pending = Session(item, src, parentId, markdown, onSaved)
            fm.beginTransaction().add(R.id.viewer_host, TextEditorFragment(), TAG).commit()
        }

        fun find(act: FragmentActivity): TextEditorFragment? =
            act.supportFragmentManager.findFragmentByTag(TAG) as? TextEditorFragment

        private val UTF8_BOM = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())

        /** Texto com as quebras de linha como "\n" e o jeito como o arquivo estava gravado. */
        private fun decode(b: ByteArray): Pair<String, Format> {
            val (raw, fmt) = when {
                b.size >= 3 && b[0] == UTF8_BOM[0] && b[1] == UTF8_BOM[1] && b[2] == UTF8_BOM[2] ->
                    String(b, 3, b.size - 3, Charsets.UTF_8) to Format(Charsets.UTF_8, UTF8_BOM, false)
                b.size >= 2 && b[0] == 0xFF.toByte() && b[1] == 0xFE.toByte() ->
                    String(b, 2, b.size - 2, Charsets.UTF_16LE) to Format(Charsets.UTF_16LE, byteArrayOf(0xFF.toByte(), 0xFE.toByte()), false)
                b.size >= 2 && b[0] == 0xFE.toByte() && b[1] == 0xFF.toByte() ->
                    String(b, 2, b.size - 2, Charsets.UTF_16BE) to Format(Charsets.UTF_16BE, byteArrayOf(0xFE.toByte(), 0xFF.toByte()), false)
                else -> try {
                    Charsets.UTF_8.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                        .decode(ByteBuffer.wrap(b)).toString() to Format(Charsets.UTF_8, ByteArray(0), false)
                } catch (e: CharacterCodingException) {
                    val cp = Charset.forName("windows-1252")
                    String(b, cp) to Format(cp, ByteArray(0), false)
                }
            }
            val crlf = raw.contains("\r\n")
            val text = if (crlf || raw.contains('\r')) raw.replace("\r\n", "\n").replace('\r', '\n') else raw
            return text to Format(fmt.charset, fmt.bom, crlf)
        }

        /** Bytes para gravar; um texto que não cabe na codificação antiga vai em UTF-8. */
        private fun encode(text: String, fmt: Format): Pair<ByteArray, Format> {
            val body = if (fmt.crlf) text.replace("\n", "\r\n") else text
            val use = if (fmt.charset == Charsets.UTF_8 || fmt.charset.newEncoder().canEncode(body)) fmt
            else Format(Charsets.UTF_8, ByteArray(0), fmt.crlf)
            return (use.bom + body.toByteArray(use.charset)) to use
        }
    }
}
