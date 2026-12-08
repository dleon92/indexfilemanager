package app.index.files.ui.audio.edit

import android.content.Context
import android.net.Uri
import android.widget.Toast
import app.index.files.R
import app.index.files.data.FileItem
import app.index.files.data.FileSource
import app.index.files.data.music.Track
import app.index.files.ui.HomeHost
import app.index.files.ui.HomeKind
import app.index.files.ui.ModuleWindow

/**
 * Janela própria do editor de músicas (separada nos apps recentes): a página inicial escolhe uma
 * música das pastas do Index e abre o editor por cima dela (o mesmo do Index Music, sem o player).
 */
class AudioEditWindow : ModuleWindow(), HomeHost {
    override val windowLabel = R.string.win_audio_editor
    override val windowIcon = R.drawable.ic_audio_editor_launcher
    override val homeKind = HomeKind.AUDIO_EDIT

    override fun homePicked(item: FileItem, source: FileSource, all: List<FileItem>, parentId: String) =
        homePicked(item, source, all, parentId, 0L)

    override fun homePicked(item: FileItem, source: FileSource, all: List<FileItem>, parentId: String, rootId: Long) {
        val t = Track(rootId, item.id, item.name, item.mime, item.size)
        if (rootId == 0L || !AudioEditorFragment.editable(this, t) || !AudioEditorFragment.open(this, R.id.viewer_host, t, "")) {
            Toast.makeText(this, R.string.ae_not_editable, Toast.LENGTH_LONG).show()
        }
    }

    /** Sem "Outros apps…" ([HomeKind.AUDIO_EDIT]): o editor salva na pasta do arquivo. */
    override fun homePickedUri(uri: Uri, mime: String?) {
        Toast.makeText(this, R.string.ae_not_editable, Toast.LENGTH_LONG).show()
    }

    override fun homeClosed() = done()

    companion object {
        /** Página inicial do editor de músicas. */
        fun home(ctx: Context) = ModuleWindow.home(ctx, AudioEditWindow::class.java)
    }
}
