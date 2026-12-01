package app.index.files.data.dl

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import app.index.files.data.AppDb

/** Um download do gerenciador (tabela "downloads" do [AppDb] v12). */
class Dl(
    val id: Long,
    val kind: Int,
    /** Link http(s), link magnet ou caminho do .torrent copiado para o app. */
    val src: String,
    val name: String,
    /** Raiz do Index onde salvar; [Downloads.DEST_ANDROID] = pasta Download do Android. */
    val destRoot: Long,
    /** Ids das pastas desde a raiz (separados por \n); vazio na pasta Download do Android. */
    val destIds: String,
    /** Nomes das pastas desde a raiz (separados por \n), para mostrar e abrir no Index. */
    val destNames: String,
    val size: Long,
    val done: Long,
    val state: Int,
    val error: String,
    val parts: Int,
    val onDone: Int,
    val created: Long,
    val finished: Long,
    val mime: String,
    /** Onde ficou o arquivo pronto (ver [Downloads.open]). */
    val result: String,
) {
    val isTorrent get() = kind == Downloads.KIND_TORRENT
    val destLabel get() = destNames.replace("\n", " › ")
}

/** Partes de um download por link (cada uma baixa um trecho do arquivo). */
class DlPart(val idx: Int, val start: Long, val end: Long, var done: Long)

/** Fora da main thread. */
class DlStore(ctx: Context) {
    private val db = AppDb.get(ctx)

    private fun dl(c: Cursor) = Dl(
        c.getLong(0), c.getInt(1), c.getString(2), c.getString(3), c.getLong(4), c.getString(5), c.getString(6),
        c.getLong(7), c.getLong(8), c.getInt(9), c.getString(10), c.getInt(11), c.getInt(12), c.getLong(13), c.getLong(14),
        c.getString(15), c.getString(16),
    )

    private val cols = "id, kind, src, name, dest_root, dest_ids, dest_names, size, done, state, error, parts, on_done, created, finished, mime, result"

    fun all(): List<Dl> = db.readableDatabase.rawQuery("SELECT $cols FROM downloads ORDER BY created DESC", null).use { c ->
        val out = ArrayList<Dl>(c.count)
        while (c.moveToNext()) out.add(dl(c))
        out
    }

    fun get(id: Long): Dl? = db.readableDatabase.rawQuery("SELECT $cols FROM downloads WHERE id=?", arrayOf(id.toString())).use { c ->
        if (c.moveToFirst()) dl(c) else null
    }

    fun insert(kind: Int, src: String, name: String, destRoot: Long, destIds: String, destNames: String, parts: Int, onDone: Int): Long =
        db.writableDatabase.insert("downloads", null, ContentValues(16).apply {
            put("kind", kind)
            put("src", src)
            put("name", name)
            put("dest_root", destRoot)
            put("dest_ids", destIds)
            put("dest_names", destNames)
            put("size", -1L)
            put("done", 0L)
            put("state", Downloads.QUEUED)
            put("error", "")
            put("parts", parts)
            put("on_done", onDone)
            put("created", System.currentTimeMillis())
            put("finished", 0L)
            put("mime", "")
            put("result", "")
        })

    fun update(id: Long, cv: ContentValues) {
        db.writableDatabase.update("downloads", cv, "id=?", arrayOf(id.toString()))
    }

    fun setState(id: Long, state: Int, error: String = "") = update(id, ContentValues(2).apply {
        put("state", state)
        put("error", error)
    })

    fun delete(id: Long) {
        val w = db.writableDatabase
        w.delete("dl_parts", "dl_id=?", arrayOf(id.toString()))
        w.delete("downloads", "id=?", arrayOf(id.toString()))
    }

    /** Os que estavam baixando quando o app foi fechado voltam para a fila. */
    fun requeueInterrupted() {
        db.writableDatabase.execSQL("UPDATE downloads SET state=${Downloads.QUEUED} WHERE state IN (${Downloads.RUNNING}, ${Downloads.SAVING})")
    }

    fun parts(id: Long): List<DlPart> =
        db.readableDatabase.rawQuery("SELECT idx, start_at, end_at, done FROM dl_parts WHERE dl_id=? ORDER BY idx", arrayOf(id.toString())).use { c ->
            val out = ArrayList<DlPart>(c.count)
            while (c.moveToNext()) out.add(DlPart(c.getInt(0), c.getLong(1), c.getLong(2), c.getLong(3)))
            out
        }

    fun saveParts(id: Long, parts: List<DlPart>) {
        val w = db.writableDatabase
        w.beginTransaction()
        try {
            w.delete("dl_parts", "dl_id=?", arrayOf(id.toString()))
            for (p in parts) {
                w.insert("dl_parts", null, ContentValues(5).apply {
                    put("dl_id", id)
                    put("idx", p.idx)
                    put("start_at", p.start)
                    put("end_at", p.end)
                    put("done", p.done)
                })
            }
            w.setTransactionSuccessful()
        } finally {
            w.endTransaction()
        }
    }

    fun clearParts(id: Long) {
        db.writableDatabase.delete("dl_parts", "dl_id=?", arrayOf(id.toString()))
    }
}
