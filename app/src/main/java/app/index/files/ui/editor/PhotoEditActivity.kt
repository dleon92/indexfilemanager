package app.index.files.ui.editor

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import android.widget.Toast
import androidx.core.content.IntentCompat
import app.index.files.R
import app.index.files.data.FileItem
import app.index.files.data.FileSource
import app.index.files.data.FsSource
import app.index.files.data.NotEditable
import app.index.files.data.UriSource
import app.index.files.Bg
import app.index.files.ui.HomeHost
import app.index.files.ui.HomeKind
import app.index.files.ui.ModuleWindow
import java.io.File
import java.io.InputStream

/**
 * Janela própria do editor de fotos (separada nos apps recentes, com ícone próprio). Abre fotos do
 * Index (pelo visualizador) e de outros apps: "Editar" (ACTION_EDIT) ou "Compartilhar"
 * (ACTION_SEND), por exemplo da barrinha da captura de tela. Quando a foto é um arquivo comum
 * do aparelho, funciona como dentro do Index (salvar por cima ou cópia na mesma pasta); senão,
 * salva por cima só se o outro app deu permissão de escrita, e a cópia vai para Imagens.
 */
class PhotoEditActivity : ModuleWindow(), HomeHost {
    override val windowLabel = R.string.win_photo_editor
    override val windowIcon = R.drawable.ic_photo_editor_launcher
    override val homeKind = HomeKind.PHOTO_EDIT

    override fun homePicked(item: FileItem, source: FileSource, all: List<FileItem>, parentId: String) {
        PhotoEditorFragment.open(this, item, source, parentId, all.map { it.name }.toSet()) { _, _ -> }
    }

    override fun homePickedUri(uri: Uri, mime: String?) {
        openExternal(Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime))
    }

    override fun homeClosed() = done()

    /** O editor tem as próprias cores (tema do app, como antes). */
    override fun applyTheme() {}

    override fun openExternal(i: Intent): Boolean {
        val uri: Uri? = when (i.action) {
            Intent.ACTION_SEND -> IntentCompat.getParcelableExtra(i, Intent.EXTRA_STREAM, Uri::class.java)
            else -> i.data
        }
        if (uri == null) {
            Toast.makeText(this, R.string.ed_load_failed, Toast.LENGTH_LONG).show()
            return false
        }
        val writable = i.action == Intent.ACTION_EDIT &&
            i.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION != 0
        val type = i.type
        val app = applicationContext
        Bg.quiet({ resolve(app, uri, type, writable) }) { r ->
            if (isFinishing || isDestroyed) return@quiet
            val t = r.getOrNull()
            if (t == null) {
                Toast.makeText(this, R.string.ed_load_failed, Toast.LENGTH_LONG).show()
                // Escolhida na página inicial: fica nela.
                if (!keepOpen()) finish()
                return@quiet
            }
            val (source, item, parent) = t
            val siblings = runCatching { parent?.let { File(it).list()?.toSet() } }.getOrNull() ?: emptySet()
            PhotoEditorFragment.open(this, item, source, parent, siblings) { _, _ -> }
        }
        return true
    }

    companion object {
        /** Página inicial do editor de fotos. */
        fun home(ctx: Context) = ModuleWindow.home(ctx, PhotoEditActivity::class.java)

        /** Arquivo comum (com acesso a todos os arquivos) ou a própria Uri do outro app. */
        private fun resolve(app: Context, uri: Uri, type: String?, writable: Boolean): Triple<FileSource, FileItem, String?> {
            val path = when (uri.scheme) {
                "file" -> uri.path
                "content" -> runCatching {
                    app.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)?.use { c ->
                        if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null
                    }
                }.getOrNull()
                else -> null
            }
            val f = path?.let { File(it) }
            val parent = f?.parentFile
            if (f != null && parent != null && f.isFile && f.canRead() && f.canWrite() && parent.canWrite()) {
                val mime = type?.takeIf { it.startsWith("image/") } ?: runCatching { app.contentResolver.getType(uri) }.getOrNull() ?: "image/*"
                return Triple(FsSource(app), FileItem(f.path, f.name, mime, f.length(), f.lastModified(), false), parent.path)
            }
            val shared = SharedImage(app, uri, writable)
            return Triple(shared, shared.item(type), shared.copyDir())
        }
    }

    /**
     * Foto de outro app sem arquivo comum à vista: lê pela Uri; "por cima" grava pela Uri (se
     * permitido); a cópia vai para a pasta Imagens.
     */
    private class SharedImage(ctx: Context, private val uri: Uri, private val writable: Boolean) : FileSource by UriSource(ctx, uri) {
        private val app = ctx.applicationContext
        private val inner = UriSource(ctx, uri)
        private val fs = FsSource(ctx)

        fun item(type: String?) = inner.item(type)

        fun copyDir(): String? = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES)
            .takeIf { (it.isDirectory || it.mkdirs()) && it.canWrite() }?.path

        override fun parentOf(item: FileItem): String? = copyDir()

        override fun overwrite(parent: String?, item: FileItem, mime: String, file: File): FileItem {
            if (!writable) throw NotEditable(app.getString(R.string.ed_ext_no_write))
            app.contentResolver.openOutputStream(uri, "wt")?.use { o -> file.inputStream().use { it.copyTo(o, 256 * 1024) } }
                ?: throw NotEditable(app.getString(R.string.ed_ext_no_write))
            return item
        }

        override fun write(
            parent: String, name: String, mime: String, size: Long, input: InputStream,
            cancelled: () -> Boolean, onBytes: (Long) -> Unit,
        ): FileItem = fs.write(parent, name, mime, size, input, cancelled, onBytes)
    }
}
