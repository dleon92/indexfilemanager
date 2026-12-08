package app.index.files.ui.viewer

import android.content.Context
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
 * Janela própria do Index Photo: o visualizador de fotos, separado nos apps recentes. Pelo ícone
 * ou atalho abre a página inicial (escolher uma foto), que fica por baixo do visualizador.
 */
class PhotoWindow : ModuleWindow(), HomeHost {
    override val windowLabel = R.string.win_photo
    override val windowIcon = R.drawable.ic_photo_launcher
    override val homeKind = HomeKind.PHOTO

    override fun homePicked(item: FileItem, source: FileSource, all: List<FileItem>, parentId: String) {
        // As outras fotos da pasta ficam para passar com o dedo.
        val photos = all.filter { it.kind == FileItem.KIND_IMAGE }.ifEmpty { listOf(item) }
        val start = photos.indexOfFirst { it.id == item.id }.coerceAtLeast(0)
        ViewerFragment.open(this, photos, start, { source }, { parentId }) {}
    }

    override fun homePickedUri(uri: Uri, mime: String?) {
        val ac = applicationContext
        Bg.run({
            val src = UriSource(ac, uri)
            src to src.item(mime)
        }) { res ->
            if (isFinishing) return@run
            val (src, item) = res.getOrNull() ?: return@run Toast.makeText(ac, R.string.photo_open_failed, Toast.LENGTH_LONG).show()
            ViewerFragment.open(this, listOf(item), 0, { src }) {}
        }
    }

    override fun homeClosed() = done()

    companion object {
        /** Página inicial do Index Photo. */
        fun home(ctx: Context) = ModuleWindow.home(ctx, PhotoWindow::class.java)
    }
}
