package app.index.files.ui

import android.content.ActivityNotFoundException
import android.util.Log
import android.widget.Toast
import androidx.fragment.app.Fragment
import app.index.files.Bg
import app.index.files.R
import app.index.files.data.FileItem
import app.index.files.data.FileSource
import app.index.files.data.drive.AuthRequired
import app.index.files.data.drive.DriveApi
import app.index.files.data.drive.DriveSource

/**
 * Abre um arquivo no app adequado. O Drive baixa antes (fora da main thread).
 * [chooser] ("Abrir com..."): sempre mostra a lista de apps, ignorando o app padrão.
 */
object FileOpener {
    /**
     * Antes de abrir: item do Drive sem tamanho (atalho) ganha o tamanho do arquivo de verdade,
     * para o player transmitir em vez de baixar tudo. Os demais seguem direto.
     */
    fun withRealSize(f: Fragment, src: FileSource, item: FileItem, then: (FileItem) -> Unit) {
        if (item.isDir || item.size > 0 || !src.cacheTag.endsWith("drive") ||
            DriveSource.isGoogleDoc(item)
        ) {
            then(item)
            return
        }
        val app = f.requireContext().applicationContext
        Bg.quiet({ DriveApi.withSize(app, item) }) { r ->
            if (f.view != null) then(r.getOrDefault(item))
        }
    }

    fun open(f: Fragment, src: FileSource, item: FileItem, chooser: Boolean = false) {
        // APK: instalador do próprio Index ("Abrir com..." continua oferecendo os outros apps).
        if (!chooser && ApkInstaller.isApk(item)) {
            ApkInstaller.start(f.requireActivity(), src, item)
            return
        }
        val app = f.requireContext().applicationContext
        if (src.needsDownload(item)) {
            Toast.makeText(app, app.getString(R.string.drive_downloading, item.name), Toast.LENGTH_SHORT).show()
        }
        Bg.quiet({ src.openIntent(item) }) { res ->
            val act = f.activity ?: return@quiet
            res.onSuccess { intent ->
                try {
                    // "Abrir com...": lista própria (a do sistema lia o arquivo antes de aparecer).
                    if (chooser) OpenWith.pick(act, intent) else act.startActivity(intent)
                } catch (e: ActivityNotFoundException) {
                    Toast.makeText(app, R.string.no_app_to_open, Toast.LENGTH_SHORT).show()
                }
            }.onFailure { e ->
                Log.w("Index", "abrir ${item.name}", e)
                if (e is AuthRequired) {
                    (act as? MainActivity)?.askConnect()
                } else {
                    Toast.makeText(app, R.string.drive_open_failed, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
}
