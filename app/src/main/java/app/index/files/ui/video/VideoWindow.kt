package app.index.files.ui.video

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
 * Janela própria do Index Cinema: o player de vídeo, separado nos apps recentes. Pelo ícone, menu
 * ou botão flutuante abre a página inicial (escolher um vídeo), que fica por baixo do player.
 */
class VideoWindow : ModuleWindow(), HomeHost {
    override val windowLabel = R.string.win_cinema
    override val windowIcon = R.drawable.ic_cinema_launcher
    override val homeKind = HomeKind.CINEMA

    override fun homePicked(item: FileItem, source: FileSource, all: List<FileItem>, parentId: String) {
        if (!VideoFragment.canPlay(item, source) || !VideoFragment.open(this, item, source, all, parentId)) {
            Toast.makeText(this, R.string.cinema_open_failed, Toast.LENGTH_LONG).show()
        }
    }

    override fun homePickedUri(uri: Uri, mime: String?) {
        val ac = applicationContext
        Bg.run({
            val src = UriSource(ac, uri)
            src to src.item(mime)
        }) { res ->
            if (isFinishing) return@run
            val (src, item) = res.getOrNull() ?: return@run Toast.makeText(ac, R.string.cinema_open_failed, Toast.LENGTH_LONG).show()
            if (!VideoFragment.open(this, item, src, emptyList())) Toast.makeText(ac, R.string.cinema_open_failed, Toast.LENGTH_LONG).show()
        }
    }

    override fun homeClosed() = done()

    companion object {
        /** Página inicial do Index Cinema. */
        fun home(ctx: Context) = ModuleWindow.home(ctx, VideoWindow::class.java)
    }
}
