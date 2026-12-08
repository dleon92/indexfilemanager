package app.index.files.data.music

import android.content.Context
import android.util.Log
import app.index.files.data.ListingCache
import app.index.files.data.Roots
import app.index.files.data.drive.DriveApi
import app.index.files.data.drive.DriveAuth
import app.index.files.data.drive.DriveChanges
import app.index.files.data.drive.DriveOffline
import app.index.files.security.Vault

/**
 * "Atualizar" do Index Music nas pastas de leitura do Drive: o registro de mudanças do Drive diz
 * quais pastas mudaram e só essas são listadas de novo (músicas novas, apagadas, trocadas). Se
 * alguma delas é mantida offline, a sincronização do offline baixa o que é novo ou mudou.
 * Sem rede ou sem conta, não faz nada (a varredura lê o que está guardado). Fora da main thread.
 */
object MusicDriveCheck {
    private const val TAG = "music"

    /** true = alguma pasta offline mudou e a sincronização do offline começou. */
    fun run(ctx: Context): Boolean {
        val app = ctx.applicationContext
        if (!DriveAuth.connected(app)) return false
        if (DriveOffline.network(app) == DriveOffline.RESULT_NO_NETWORK) return false
        val cache = ListingCache(app)
        var offlineChanged = false
        val seen = HashSet<String>()
        for (f in MusicStore(app).folders()) {
            val r = Roots.get(app, f.rootId) ?: continue
            if (!r.isDrive || Vault.isHiddenRoot(app, r)) continue
            // Caminho salvo = "Raiz/sub/pasta"; o da listagem é dentro da raiz.
            val rel = f.path.substringAfter('/', "")
            try {
                fun walk(id: String, path: String, depth: Int) {
                    if (depth > 32 || !seen.add("${f.rootId}|$id")) return
                    val items = if (DriveChanges.needsList(app, f.rootId, id, trustRecent = false)) {
                        DriveApi.children(app, id).also {
                            cache.write(f.rootId, id, path, it)
                            if (DriveOffline.isMarked(app, id)) offlineChanged = true
                        }
                    } else {
                        cache.read(f.rootId, id) ?: return
                    }
                    for (d in items) {
                        if (d.isDir && !d.name.startsWith('.') && !Vault.isHidden(app, f.rootId, d.id)) {
                            walk(d.id, if (path.isEmpty()) d.name else "$path/${d.name}", depth + 1)
                        }
                    }
                }
                walk(f.folderId, rel, 0)
            } catch (e: Exception) {
                // Sem rede no meio, conta desconectada: fica com o que já estava guardado.
                Log.w(TAG, "atualizar pastas do Drive", e)
            }
        }
        if (offlineChanged && DriveOffline.network(app) == DriveOffline.RESULT_OK) {
            DriveOffline.sync(app)
            return true
        }
        return false
    }
}
