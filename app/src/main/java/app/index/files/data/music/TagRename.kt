package app.index.files.data.music

import android.content.ContentValues
import android.content.Context
import android.util.Log
import app.index.files.data.AppDb
import app.index.files.data.FileItem
import app.index.files.data.Roots
import app.index.files.data.drive.DriveApi
import app.index.files.data.drive.DriveSource
import app.index.files.data.normalizeName
import app.index.files.security.Vault
import java.io.File

/**
 * Renomeia músicas pelas tags lidas no player, no formato
 * "Artista - Música (observações, part. Convidado e Outro)".
 *
 * Participações vêm da tag de artista (segundo artista em diante: "A; B", "A / B", "A feat. B";
 * "AC/DC", sem espaços, segue um nome só)
 * e do título ("Música (feat. B)", "Música ft. B"); observações são os outros parênteses e
 * colchetes do título ("Ao Vivo", "Remix", "Acústico").
 */
object TagRename {
    private val ARTIST_SPLIT = Regex(
        "\\s*(?:;|\\u0000|\\s/\\s|\\s+(?:feat\\.?|ft\\.?|featuring|part\\.?|participa[çc][ãa]o(?: especial)?(?: de)?)\\s+)\\s*",
        RegexOption.IGNORE_CASE,
    )
    private val FEAT_PREFIX = Regex(
        "^(?:feat\\.?|ft\\.?|featuring|part\\.?|participa[çc][ãa]o(?: especial)?(?: de)?)\\s+",
        RegexOption.IGNORE_CASE,
    )
    private val TITLE_FEAT = Regex("\\s+(?:feat\\.?|ft\\.?|featuring)\\s+", RegexOption.IGNORE_CASE)
    private val GROUP = Regex("\\(([^()]*)\\)|\\[([^\\[\\]]*)]")
    private val NAMES_SPLIT = Regex("\\s*(?:,|;|\\s&\\s|\\se\\s|\\sand\\s)\\s*", RegexOption.IGNORE_CASE)
    private val BAD = Regex("[\\\\/:*?\"<>|\\u0000-\\u001f]")

    /** Nome novo (com a extensão de [fileName]), ou null sem artista e título nas tags. */
    fun build(artistTag: CharSequence?, titleTag: CharSequence?, fileName: String): String? {
        val artists = artistTag?.toString()?.trim().orEmpty()
        var title = titleTag?.toString()?.trim().orEmpty()
        if (artists.isEmpty() || title.isEmpty()) return null

        val parts = artists.split(ARTIST_SPLIT).map { it.trim() }.filter { it.isNotEmpty() }
        val main = parts.firstOrNull() ?: return null
        val feats = ArrayList<String>()
        parts.drop(1).forEach { feats.add(it) }

        val notes = ArrayList<String>()
        title = GROUP.replace(title) { m ->
            val inner = (m.groups[1] ?: m.groups[2])?.value?.trim().orEmpty()
            when {
                inner.isEmpty() -> ""
                FEAT_PREFIX.containsMatchIn(inner) -> {
                    inner.replaceFirst(FEAT_PREFIX, "").split(NAMES_SPLIT).forEach { feats.add(it) }
                    ""
                }
                else -> {
                    notes.add(inner)
                    ""
                }
            }
        }
        // "Música feat. B" sem parênteses.
        TITLE_FEAT.find(title)?.let { m ->
            title.substring(m.range.last + 1).split(NAMES_SPLIT).forEach { feats.add(it) }
            title = title.substring(0, m.range.first)
        }
        title = title.replace(Regex("\\s+"), " ").trim().trim('-', '–', ' ')
        // Título que já traz o artista: "Artista - Música".
        if (title.startsWith("$main - ", ignoreCase = true)) title = title.substring(main.length + 3).trim()
        if (title.isEmpty()) return null

        val seen = HashSet<String>().apply { add(normalizeName(main)) }
        val guests = feats.map { it.trim() }.filter { it.isNotEmpty() && seen.add(normalizeName(it)) }
        val extras = ArrayList<String>(notes)
        if (guests.isNotEmpty()) extras.add("part. " + joinPt(guests))

        var name = "$main - $title"
        if (extras.isNotEmpty()) name += " (" + extras.joinToString(", ") + ")"
        name = BAD.replace(name, " ").replace(Regex("\\s+"), " ").trim().trimEnd('.')
        if (name.length > 180) name = name.take(180).trim()
        val ext = fileName.substringAfterLast('.', "")
        return if (ext.isEmpty()) name else "$name.$ext"
    }

    /** Primeiro artista da tag ("A; B", "A feat. B" → "A"). */
    fun mainArtist(artistTag: String): String =
        artistTag.split(ARTIST_SPLIT).map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: artistTag.trim()

    private fun joinPt(names: List<String>) =
        if (names.size == 1) names[0] else names.dropLast(1).joinToString(", ") + " e " + names.last()

    /**
     * Renomeia [t] para [name] (fora da main thread). Devolve a música com o id e o nome novos,
     * ou null se não deu (arquivo de outro app, pasta protegida, nome já usado, sem permissão).
     * Playlists e o índice de busca passam a apontar para o arquivo renomeado.
     */
    fun rename(ctx: Context, t: Track, name: String): Track? {
        if (t.rootId == 0L || name == t.name || name.equals(t.name, ignoreCase = true)) return null
        val r = Roots.get(ctx, t.rootId) ?: return null
        if (r.isDriveRecent || Vault.isHiddenRoot(ctx, r)) return null
        val item = t.toItem()
        val renamed: FileItem = try {
            if (t.docId.startsWith("/")) {
                val from = File(t.docId)
                val to = File(from.parentFile, name)
                if (to.exists() || !from.renameTo(to)) return null
                FileItem(to.path, to.name, t.mime, to.length(), to.lastModified(), false)
            } else if (r.isDrive) {
                val parent = DriveApi.parents(ctx, t.docId).firstOrNull() ?: return null
                DriveSource(ctx).rename(parent, item, name)
            } else {
                Roots.source(ctx, r).rename("", item, name)
            }
        } catch (e: Exception) {
            Log.w("audio", "renomear pelas tags", e)
            return null
        }
        val nt = Track(t.rootId, renamed.id, renamed.name, t.mime, t.size)
        val w = AppDb.get(ctx).writableDatabase
        w.beginTransaction()
        try {
            w.update("playlist_tracks", ContentValues(2).apply {
                put("doc_id", nt.docId)
                put("name", nt.name)
            }, "root_id=? AND doc_id=?", arrayOf(t.rootId.toString(), t.docId))
            w.update("files", ContentValues(3).apply {
                put("doc_id", nt.docId)
                put("name", nt.name)
                put("name_norm", normalizeName(nt.name))
            }, "root_id=? AND doc_id=?", arrayOf(t.rootId.toString(), t.docId))
            MusicIndex(ctx).renamed(t.rootId, t.docId, nt.docId, nt.name)
            w.setTransactionSuccessful()
        } catch (e: Exception) {
            Log.w("audio", "atualizar índice após renomear", e)
        } finally {
            w.endTransaction()
        }
        return nt
    }
}
