package app.index.files.ui.doc

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import app.index.files.Bg
import app.index.files.R
import app.index.files.data.FileItem
import app.index.files.data.FileSource
import app.index.files.data.UriSource
import app.index.files.ui.HomeHost
import app.index.files.ui.HomeKind
import app.index.files.ui.ModuleWindow

/**
 * Janela própria do Index Documents (separada nos apps recentes): o leitor de documentos aberto
 * pelo Index ou por outros apps ("Abrir com" → Index Documents). Aberto de fora, mostra só o
 * documento recebido, sem o resto do app; fechar o leitor volta para quem chamou. Pelo ícone ou
 * atalho abre a página inicial (escolher um documento).
 */
class DocActivity : ModuleWindow(), HomeHost {
    override val windowLabel = R.string.win_docs
    override val windowIcon = R.drawable.ic_docs_launcher
    override val homeKind = HomeKind.DOCS

    override fun openExternal(i: Intent): Boolean {
        val uri = i.data
        if (i.action != Intent.ACTION_VIEW || uri == null || (uri.scheme != "content" && uri.scheme != "file")) return false
        val src = UriSource(this, uri)
        val item = runCatching { src.item(i.type) }.getOrNull()
        if (item == null || !DocViewerFragment.open(this, item, src)) {
            Toast.makeText(this, R.string.doc_failed, Toast.LENGTH_SHORT).show()
            return false
        }
        return true
    }

    override fun homePicked(item: FileItem, source: FileSource, all: List<FileItem>, parentId: String) {
        if (!DocViewerFragment.open(this, item, source)) Toast.makeText(this, R.string.doc_failed, Toast.LENGTH_SHORT).show()
    }

    override fun homePickedUri(uri: Uri, mime: String?) {
        val ac = applicationContext
        Bg.run({
            val src = UriSource(ac, uri)
            src to src.item(mime)
        }) { res ->
            if (isFinishing) return@run
            val (src, item) = res.getOrNull() ?: return@run Toast.makeText(ac, R.string.doc_failed, Toast.LENGTH_SHORT).show()
            if (!DocViewerFragment.open(this, item, src)) Toast.makeText(ac, R.string.doc_failed, Toast.LENGTH_SHORT).show()
        }
    }

    override fun homeClosed() = done()

    companion object {
        /** Página inicial do Index Documents. */
        fun home(ctx: Context) = ModuleWindow.home(ctx, DocActivity::class.java)
    }
}
