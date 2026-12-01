package app.index.files.ui.video

import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.widget.ProgressBar
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import app.index.files.Bg
import app.index.files.R
import app.index.files.data.FileItem
import app.index.files.data.FileSource
import app.index.files.data.subs.OpenSubtitles
import app.index.files.ui.MainActivity
import app.index.files.ui.SettingsFragment
import java.io.ByteArrayInputStream
import java.text.NumberFormat
import java.util.Locale

/**
 * "Buscar legenda" (toque longo num vídeo): pesquisa no OpenSubtitles pelo nome do arquivo (e
 * pelo hash, se o vídeo estiver no aparelho), lista com o idioma de cada legenda e baixa a
 * escolhida para a pasta do vídeo como "Nome.pt-BR.srt" — o nome que o player reconhece.
 */
object SubtitleSearch {

    /** [siblings]: o que já há na pasta (para não sobrescrever). [done]: recarregar a pasta. */
    fun start(frag: Fragment, source: FileSource, parentId: String, video: FileItem, siblings: List<FileItem>, done: (FileItem) -> Unit) {
        val ctx = frag.requireContext()
        if (!OpenSubtitles.hasKey(ctx)) {
            AlertDialog.Builder(ctx)
                .setTitle(R.string.subs_search)
                .setMessage(R.string.subs_need_key)
                .setPositiveButton(R.string.subs_open_settings) { _, _ ->
                    (frag.activity as? MainActivity)?.push(SettingsFragment.newInstance("video"))
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
            return
        }
        search(frag, source, parentId, video, siblings, OpenSubtitles.DEFAULT_LANGS, done)
    }

    private fun search(
        frag: Fragment, source: FileSource, parentId: String, video: FileItem, siblings: List<FileItem>, langs: String?, done: (FileItem) -> Unit,
    ) {
        val ctx = frag.requireContext()
        val app = ctx.applicationContext
        val base = video.name.substringBeforeLast('.')
        val wait = busy(frag, R.string.subs_searching)
        Bg.quiet({
            val hash = runCatching { source.openFd(video)?.use { OpenSubtitles.hash(it, video.size) } }.getOrNull()
            OpenSubtitles.search(app, base, hash, langs)
        }) { res ->
            wait.dismiss()
            if (!frag.isAdded) return@quiet
            val list = res.getOrElse { e -> return@quiet fail(frag, e) }
            val b = AlertDialog.Builder(frag.requireContext())
                .setTitle(if (langs == null) R.string.subs_results_all else R.string.subs_results)
                .setNegativeButton(R.string.cancel, null)
            if (langs != null) {
                b.setNeutralButton(R.string.subs_all_langs) { _, _ ->
                    if (frag.isAdded) search(frag, source, parentId, video, siblings, null, done)
                }
            }
            if (list.isEmpty()) {
                b.setMessage(R.string.subs_none)
            } else {
                b.setItems(list.map { row(frag, it) }.toTypedArray()) { _, i -> download(frag, source, parentId, base, siblings, list[i], done) }
            }
            b.show()
        }
    }

    /** "PT-BR  ✓ feita para este arquivo" / release · downloads. */
    private fun row(frag: Fragment, r: OpenSubtitles.Result): CharSequence {
        val s = SpannableStringBuilder()
        val start = s.length
        s.append(r.language.uppercase(Locale.ROOT).ifEmpty { "?" })
        s.setSpan(StyleSpan(Typeface.BOLD), start, s.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        val tags = buildList {
            add(langName(r.language))
            if (r.exact) add(frag.getString(R.string.subs_exact))
            if (r.hearingImpaired) add(frag.getString(R.string.subs_hi))
            if (r.machine) add(frag.getString(R.string.subs_machine))
        }.filter { it.isNotEmpty() }
        if (tags.isNotEmpty()) s.append("  ").append(tags.joinToString(" · "))
        s.append('\n')
        val sub = s.length
        s.append(r.release).append(" · ")
            .append(frag.resources.getQuantityString(R.plurals.subs_downloads, r.downloads, NumberFormat.getInstance().format(r.downloads)))
        s.setSpan(RelativeSizeSpan(0.85f), sub, s.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        s.setSpan(ForegroundColorSpan(0xFF8A8A8A.toInt()), sub, s.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        return s
    }

    private fun langName(code: String): String {
        if (code.isEmpty()) return ""
        val loc = Locale.forLanguageTag(code)
        return loc.getDisplayName(Locale("pt", "BR")).replaceFirstChar { it.titlecase(Locale("pt", "BR")) }
    }

    /** Sufixo do arquivo: "pt-BR" fica; "pt-PT" vira "pt"; os outros em minúsculas ("en"). */
    private fun tagOf(lang: String): String = when (lang.lowercase(Locale.ROOT)) {
        "pt-br" -> "pt-BR"
        "pt-pt" -> "pt"
        "" -> "und"
        else -> lang.lowercase(Locale.ROOT)
    }

    private fun download(
        frag: Fragment, source: FileSource, parentId: String, base: String, siblings: List<FileItem>,
        r: OpenSubtitles.Result, done: (FileItem) -> Unit,
    ) {
        if (!frag.isAdded) return
        val app = frag.requireContext().applicationContext
        val taken = siblings.map { it.name.lowercase(Locale.ROOT) }.toHashSet()
        val tag = tagOf(r.language)
        var name = "$base.$tag.srt"
        var n = 2
        while (name.lowercase(Locale.ROOT) in taken) name = "$base.$tag.${n++}.srt"
        val wait = busy(frag, R.string.subs_downloading)
        Bg.quiet({
            val d = OpenSubtitles.download(app, r.fileId)
            val saved = source.write(parentId, name, "application/x-subrip", d.bytes.size.toLong(), ByteArrayInputStream(d.bytes), { false }, {})
            saved to d.remaining
        }) { res ->
            wait.dismiss()
            val (saved, left) = res.getOrElse { e -> if (frag.isAdded) fail(frag, e) else Toast.makeText(app, R.string.subs_error, Toast.LENGTH_LONG).show(); return@quiet }
            val msg = if (left >= 0) app.getString(R.string.subs_saved_left, saved.name, left) else app.getString(R.string.subs_saved, saved.name)
            Toast.makeText(app, msg, Toast.LENGTH_LONG).show()
            done(saved)
        }
    }

    private fun fail(frag: Fragment, e: Throwable) {
        val ctx = frag.requireContext()
        val msg = when (e) {
            is OpenSubtitles.BadKey -> ctx.getString(R.string.subs_bad_key)
            is OpenSubtitles.Quota -> if (e.resetIn.isNotEmpty()) ctx.getString(R.string.subs_quota_reset, e.resetIn) else ctx.getString(R.string.subs_quota)
            is java.io.IOException -> ctx.getString(R.string.subs_network)
            else -> ctx.getString(R.string.subs_error)
        }
        val b = AlertDialog.Builder(ctx).setTitle(R.string.subs_search).setMessage(msg).setPositiveButton(android.R.string.ok, null)
        if (e is OpenSubtitles.BadKey) {
            b.setNeutralButton(R.string.subs_open_settings) { _, _ -> (frag.activity as? MainActivity)?.push(SettingsFragment.newInstance("video")) }
        }
        b.show()
    }

    private fun busy(frag: Fragment, msg: Int): AlertDialog {
        val ctx = frag.requireContext()
        val pad = (24 * ctx.resources.displayMetrics.density).toInt()
        return AlertDialog.Builder(ctx)
            .setTitle(msg)
            .setView(ProgressBar(ctx).apply { isIndeterminate = true; setPadding(pad, pad / 2, pad, pad / 2) })
            .setCancelable(false)
            .show()
    }
}
