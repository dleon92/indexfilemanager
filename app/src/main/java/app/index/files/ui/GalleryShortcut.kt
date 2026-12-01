package app.index.files.ui

import android.content.Context
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import app.index.files.R
import app.index.files.data.Prefs

/**
 * Atalho "Galeria" ao segurar o ícone do app. Só existe com a pasta da galeria definida nas
 * Configurações; sem ela o atalho sai do menu (e, se tiver ido para a tela inicial, fica cinza).
 */
object GalleryShortcut {
    const val ACTION = "app.index.files.action.GALLERY"
    private const val ID = "gallery"

    /** Põe ou tira o atalho conforme a pasta da galeria. */
    fun sync(ctx: Context) {
        val app = ctx.applicationContext
        runCatching {
            if (Prefs.get(app).galleryRoot != 0L) {
                val info = ShortcutInfoCompat.Builder(app, ID)
                    .setShortLabel(app.getString(R.string.shortcut_gallery))
                    .setLongLabel(app.getString(R.string.shortcut_gallery_long))
                    .setIcon(IconCompat.createWithResource(app, R.drawable.ic_shortcut_gallery))
                    .setIntent(Intent(app, MainActivity::class.java).setAction(ACTION))
                    .setRank(0)
                    .build()
                ShortcutManagerCompat.enableShortcuts(app, listOf(info))
                ShortcutManagerCompat.pushDynamicShortcut(app, info)
            } else {
                ShortcutManagerCompat.removeDynamicShortcuts(app, listOf(ID))
                ShortcutManagerCompat.disableShortcuts(app, listOf(ID), app.getString(R.string.gallery_folder_cleared))
            }
        }
    }

    /** Pasta removida da lista do Index: se era a da galeria, a galeria deixa de existir. */
    fun rootRemoved(ctx: Context, rootId: Long) {
        val p = Prefs.get(ctx)
        if (p.galleryRoot == rootId) {
            p.setGallery(0L)
            sync(ctx)
        }
    }
}
