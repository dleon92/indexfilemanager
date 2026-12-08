package app.index.files.ui.audio

import android.content.Context
import android.widget.Toast
import app.index.files.Bg
import app.index.files.R
import app.index.files.data.Roots
import app.index.files.data.drive.DriveOffline
import app.index.files.data.music.MusicFolder
import app.index.files.ui.OfflineDest

/** "Manter offline" nas pastas de leitura do Index Music que estão no Drive. */
object OfflineFolder {
    const val NOT_DRIVE = 0
    const val ONLINE = 1
    const val PINNED = 2
    /** Dentro de uma pasta já mantida offline (desmarca-se pela de cima). */
    const val COVERED = 3

    /** Fora da main thread. */
    fun state(ctx: Context, f: MusicFolder): Int {
        val r = Roots.get(ctx, f.rootId) ?: return NOT_DRIVE
        if (!r.isDrive) return NOT_DRIVE
        return when {
            DriveOffline.isPinned(ctx, f.folderId) -> PINNED
            DriveOffline.isMarked(ctx, f.folderId) -> COVERED
            else -> ONLINE
        }
    }

    fun label(state: Int) = if (state == PINNED) R.string.offline_remove_folder else R.string.offline_keep_folder

    /** Liga ou desliga; [done] redesenha a lista. */
    fun toggle(ctx: Context, f: MusicFolder, state: Int, done: () -> Unit) {
        val app = ctx.applicationContext
        when (state) {
            PINNED -> Bg.run({ DriveOffline.unpin(app, listOf(f.folderId)) }) {
                Toast.makeText(app, R.string.offline_removed, Toast.LENGTH_SHORT).show()
                done()
            }
            COVERED -> Toast.makeText(app, R.string.offline_part_of_pin, Toast.LENGTH_LONG).show()
            ONLINE -> {
                val act = ctx as? androidx.fragment.app.FragmentActivity
                if (act == null) pinNow(app, f, DriveOffline.MODE_PRIVATE, "", false, done)
                else OfflineDest.choose(act, null) { mode, dest, upload -> pinNow(app, f, mode, dest, upload, done) }
            }
        }
    }

    private fun pinNow(app: Context, f: MusicFolder, mode: Int, dest: String, upload: Boolean, done: () -> Unit) {
            Bg.run({
                // Caminho salvo = "Raiz/sub/pasta"; o da marcação é dentro da raiz ("" = a raiz).
                val rel = f.path.substringAfter('/', "")
                if (rel.isEmpty()) DriveOffline.pinRoot(app, f.rootId, f.folderId, f.name, mode, dest, upload) else DriveOffline.pinFolder(app, f.rootId, f.folderId, f.name, rel, mode, dest, upload)
            }) {
                val net = DriveOffline.network(app)
                Toast.makeText(
                    app,
                    when (net) {
                        DriveOffline.RESULT_NO_NETWORK -> R.string.offline_no_network
                        DriveOffline.RESULT_WAIT_WIFI -> R.string.offline_wait_wifi
                        else -> R.string.offline_added
                    },
                    Toast.LENGTH_LONG,
                ).show()
                if (net == DriveOffline.RESULT_OK) DriveOffline.sync(app)
                done()
            }
    }
}
