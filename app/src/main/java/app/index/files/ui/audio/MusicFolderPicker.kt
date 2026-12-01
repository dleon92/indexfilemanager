package app.index.files.ui.audio

import android.content.Context
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.FragmentActivity
import app.index.files.Bg
import app.index.files.R
import app.index.files.data.FileItem
import app.index.files.data.ListingCache
import app.index.files.data.NaturalOrder
import app.index.files.data.Root
import app.index.files.data.Roots
import app.index.files.data.music.MusicStore
import app.index.files.security.Vault

/**
 * Escolhe uma pasta de leitura do player: primeiro a pasta raiz (as liberadas no Index), depois
 * as subpastas, até "Usar esta pasta". Só pastas que o Index já mostra (nada de protegidas).
 */
object MusicFolderPicker {

    fun pick(act: FragmentActivity, done: () -> Unit) {
        val app = act.applicationContext
        Bg.run({ Roots.all(app).filter { !it.isRecent } }) { res ->
            if (act.isFinishing) return@run
            val roots = res.getOrNull().orEmpty()
            if (roots.isEmpty()) {
                Toast.makeText(app, R.string.audio_no_roots, Toast.LENGTH_SHORT).show()
                return@run
            }
            AlertDialog.Builder(act)
                .setTitle(R.string.audio_add_folder)
                .setItems(roots.map { it.alias }.toTypedArray()) { _, which ->
                    val r = roots[which]
                    browse(act, r, arrayListOf(r.docId), arrayListOf(r.alias), done)
                }
                .setNegativeButton(R.string.cancel, null)
                .show()
        }
    }

    private fun browse(act: FragmentActivity, r: Root, ids: ArrayList<String>, names: ArrayList<String>, done: () -> Unit) {
        val app = act.applicationContext
        Bg.run({ subfolders(app, r, ids.last()) }) { res ->
            if (act.isFinishing) return@run
            val subs = res.getOrNull().orEmpty()
            val b = AlertDialog.Builder(act)
                .setTitle(names.joinToString(" › "))
                .setPositiveButton(R.string.audio_use_folder) { _, _ ->
                    val path = names.joinToString("/")
                    Bg.run({ MusicStore(app).addFolder(r.id, ids.last(), names.last(), path) }) { added ->
                        Toast.makeText(
                            app,
                            if (added.getOrNull() == true) app.getString(R.string.audio_folder_added, names.last()) else app.getString(R.string.audio_folder_exists),
                            Toast.LENGTH_SHORT,
                        ).show()
                        done()
                    }
                }
                .setNeutralButton(if (ids.size > 1) R.string.audio_folder_up else R.string.audio_folder_roots) { _, _ ->
                    if (ids.size > 1) {
                        ids.removeAt(ids.size - 1)
                        names.removeAt(names.size - 1)
                        browse(act, r, ids, names, done)
                    } else {
                        pick(act, done)
                    }
                }
                .setNegativeButton(R.string.cancel, null)
            if (subs.isEmpty()) {
                b.setMessage(R.string.audio_no_subfolders)
            } else {
                b.setItems(subs.map { it.name }.toTypedArray()) { _, which ->
                    ids.add(subs[which].id)
                    names.add(subs[which].name)
                    browse(act, r, ids, names, done)
                }
            }
            b.show()
        }
    }

    private fun subfolders(ctx: Context, r: Root, id: String): List<FileItem> {
        val items = ListingCache(ctx).read(r.id, id) ?: Roots.source(ctx, r).listChildren(id)
        return items.filter { it.isDir && !it.name.startsWith('.') && !Vault.isHidden(ctx, r.id, it.id) }
            .sortedWith { a, b -> NaturalOrder.compare(a.sortKey, b.sortKey) }
    }

    /** Adiciona a pasta aberta no navegador ([path] = "Raiz/sub/pasta"). */
    fun addFolder(ctx: Context, rootId: Long, folderId: String, name: String, path: String) {
        val app = ctx.applicationContext
        Bg.run({ MusicStore(app).addFolder(rootId, folderId, name, path) }) { added ->
            Toast.makeText(
                app,
                if (added.getOrNull() == true) app.getString(R.string.audio_folder_added, name) else app.getString(R.string.audio_folder_exists),
                Toast.LENGTH_SHORT,
            ).show()
        }
    }
}
