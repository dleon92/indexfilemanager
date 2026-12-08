package app.index.files.data.music

import android.content.ContentValues
import android.content.Context
import android.util.Log
import app.index.files.data.AppDb
import app.index.files.data.ListingCache
import app.index.files.data.NaturalOrder
import app.index.files.data.Prefs
import app.index.files.data.Roots
import app.index.files.security.Vault

/**
 * Playlists das pastas (opção do Index Music): cada subpasta de uma pasta de leitura vira uma
 * playlist automática com o nome dela e as músicas dela (inclusive das subpastas de dentro).
 * Pasta de leitura sem subpastas não gera nenhuma; todas as músicas continuam em "Músicas".
 * São refeitas a cada varredura, como as de gênero (marcadas com "folder:" em auto_genre).
 * Apagar uma ou "parar de atualizar sozinha" faz ela não voltar mais.
 */
object FolderPlaylists {
    private const val TAG = "music"
    const val PREFIX = "folder:"

    fun isFolder(key: String) = key.startsWith(PREFIX)

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences("music_folder_pl", Context.MODE_PRIVATE)

    /** Subpastas que a pessoa apagou ou soltou: não são recriadas. */
    private fun dismissed(ctx: Context): Set<String> = sp(ctx).getStringSet("dismissed", emptySet()).orEmpty()

    fun dismiss(ctx: Context, key: String) {
        if (!isFolder(key)) return
        sp(ctx).edit().putStringSet("dismissed", dismissed(ctx) + key).apply()
    }

    fun clearDismissed(ctx: Context) = sp(ctx).edit().remove("dismissed").apply()

    private class Sub(val key: String, val name: String, val parent: String, val files: List<LibFile>)

    /**
     * Cria, refaz e tira as playlists das pastas conforme a opção e as pastas de leitura.
     * Devolve quantas foram criadas agora. Fora da main thread.
     */
    @Synchronized
    fun sync(ctx: Context): Int {
        val app = ctx.applicationContext
        val db = AppDb.get(app).writableDatabase
        val existing = db.rawQuery("SELECT id, auto_genre FROM playlists WHERE auto_genre LIKE '$PREFIX%'", null).use { c ->
            buildMap { while (c.moveToNext()) put(c.getString(1), c.getLong(0)) }
        }
        if (!Prefs.get(app).musicFolderPlaylists) {
            existing.values.forEach { delete(app, it) }
            return 0
        }
        val skip = dismissed(app)
        val subs = ArrayList<Sub>()
        val keep = HashSet<String>()
        val cache = ListingCache(app)
        for (f in MusicStore(app).folders()) {
            val r = Roots.get(app, f.rootId) ?: continue
            val rootPrefix = "$PREFIX${f.rootId}|"
            if (Vault.isHiddenRoot(app, r)) continue
            val children = cache.read(f.rootId, f.folderId)
                ?: runCatching { Roots.source(app, r).listChildren(f.folderId) }.getOrNull()
            if (children == null) {
                // Pasta fora do ar agora (cartão, Drive sem rede): as playlists dela ficam como estão.
                keep += existing.keys.filter { it.startsWith(rootPrefix) }
                continue
            }
            children.filter { it.isDir && !it.name.startsWith('.') && !Vault.isHidden(app, f.rootId, it.id) }
                .sortedWith { a, b -> NaturalOrder.compare(a.sortKey, b.sortKey) }
                .forEach { d ->
                    val key = rootPrefix + d.id
                    if (key in skip) return@forEach
                    val files = MusicLibrary.collectFiles(app, f.rootId, d.id, MusicLibrary.MAX_TRACKS)
                    if (files.isNotEmpty()) subs += Sub(key, d.name, f.name, files)
                }
        }
        // Mesmo nome em pastas de leitura diferentes: "Rock (Músicas)".
        val counts = subs.groupingBy { it.name.lowercase() }.eachCount()
        var created = 0
        for (s in subs) {
            keep += s.key
            val name = if ((counts[s.name.lowercase()] ?: 0) > 1) "${s.name} (${s.parent})" else s.name
            val id = existing[s.key] ?: db.insert("playlists", null, ContentValues(3).apply {
                put("name", name)
                put("created", System.currentTimeMillis())
                put("auto_genre", s.key)
            }).also { if (it >= 0) created++ }
            if (id >= 0) runCatching { fill(app, id, s.files) }.onFailure { Log.w(TAG, "playlist da pasta", it) }
        }
        for ((key, id) in existing) if (key !in keep) delete(app, id)
        return created
    }

    private fun delete(ctx: Context, id: Long) {
        val w = AppDb.get(ctx).writableDatabase
        w.beginTransaction()
        try {
            w.delete("playlist_tracks", "playlist_id=?", arrayOf(id.toString()))
            w.delete("playlists", "id=?", arrayOf(id.toString()))
            w.setTransactionSuccessful()
        } finally {
            w.endTransaction()
        }
    }

    private fun fill(ctx: Context, playlistId: Long, files: List<LibFile>) {
        val w = AppDb.get(ctx).writableDatabase
        w.beginTransaction()
        try {
            w.delete("playlist_tracks", "playlist_id=?", arrayOf(playlistId.toString()))
            files.forEachIndexed { i, lf ->
                w.insert("playlist_tracks", null, ContentValues(7).apply {
                    put("playlist_id", playlistId)
                    put("pos", i)
                    put("root_id", lf.rootId)
                    put("doc_id", lf.item.id)
                    put("name", lf.item.name)
                    put("mime", lf.item.mime)
                    put("size", lf.item.size)
                })
            }
            w.setTransactionSuccessful()
        } finally {
            w.endTransaction()
        }
    }
}
