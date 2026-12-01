package app.index.files.data.drive

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.os.OperationCanceledException
import android.util.Log
import androidx.core.content.FileProvider
import app.index.files.data.AppDb
import app.index.files.data.FileItem
import app.index.files.data.ListingCache
import app.index.files.data.Prefs
import app.index.files.data.Roots
import app.index.files.data.dl.Transfers
import app.index.files.data.music.MusicScanner
import app.index.files.security.Vault
import java.io.File
import java.util.concurrent.Executors

/**
 * "Manter offline" do Drive (como o "Sempre manter neste dispositivo" do Windows): pastas e
 * arquivos marcados ficam baixados no armazenamento privado do app (filesDir/drive_offline),
 * que outros gerenciadores de arquivos e a galeria não enxergam. No Index eles continuam
 * aparecendo só na própria pasta do Drive; ao abrir ou tocar, o app usa a cópia local em vez
 * do streaming. Pastas marcadas valem com as subpastas; a sincronização baixa o que é novo ou
 * mudou e apaga o que saiu do Drive ou foi desmarcado.
 *
 * Cada cópia fica em drive_offline/<id do Drive>/<nome do arquivo> (o nome certo aparece
 * para quem recebe o arquivo). Tabelas (AppDb v7): drive_pins (o que foi marcado) e
 * drive_offline (cada arquivo/pasta coberto por uma marcação, com a cópia local).
 */
object DriveOffline {
    private const val TAG = "Drive"
    /** Espaço livre que a sincronização sempre deixa no aparelho. */
    private const val FREE_MARGIN = 500L * 1024 * 1024

    class Pin(val id: String, val rootId: Long, val isDir: Boolean, val name: String, val path: String, val parent: String)

    /** Estado da sincronização (telas e notificação). */
    class Status(val running: Boolean, val done: Int, val total: Int, val result: Int, val bytesTotal: Long = 0)

    const val RESULT_NONE = 0
    const val RESULT_OK = 1
    const val RESULT_NO_NETWORK = 2
    const val RESULT_WAIT_WIFI = 3
    const val RESULT_NO_SPACE = 4
    const val RESULT_FAILED = 5
    const val RESULT_CANCELLED = 6

    private val exec = Executors.newSingleThreadExecutor { r -> Thread(r, "index-offline").apply { priority = Thread.NORM_PRIORITY - 1 } }
    private val main = Handler(Looper.getMainLooper())
    private val listeners = LinkedHashSet<() -> Unit>()

    /** Ids com o selo "offline": marcações, subpastas delas e arquivos já baixados. */
    @Volatile private var marked: Set<String> = emptySet()
    @Volatile private var pinned: Set<String> = emptySet()
    @Volatile private var loaded = false
    @Volatile var status = Status(false, 0, 0, RESULT_NONE)
        private set
    @Volatile private var signal: CancellationSignal? = null
    @Volatile private var again = false
    @Volatile private var bytesDone = 0L
    @Volatile private var current: File? = null
    /** Pastas (e marcações) com arquivos ainda não baixados: selo "parcialmente offline". */
    @Volatile private var partial: Set<String> = emptySet()
    /** Marcação do arquivo baixando agora e o sinal só dele (pausar a pasta para só ele). */
    @Volatile var currentPin: String? = null
        private set
    @Volatile private var fileSig: CancellationSignal? = null

    /** Bytes já baixados nesta sincronização (inclui o arquivo baixando agora). */
    fun bytesNow(): Long = bytesDone + (current?.length() ?: 0L)

    fun addListener(l: () -> Unit) = listeners.add(l)
    fun removeListener(l: () -> Unit) = listeners.remove(l)

    private fun changed() = main.post { listeners.toList().forEach { it() } }

    fun dir(ctx: Context) = File(ctx.applicationContext.filesDir, "drive_offline")

    private fun folderFor(ctx: Context, id: String) = File(dir(ctx), safe(id))

    private fun copyIn(folder: File): File? = folder.listFiles()?.firstOrNull { it.isFile && !it.name.endsWith(".part") }

    /**
     * Cópia local de [item], se já baixada e do mesmo tamanho (a data é conferida na
     * sincronização). Só disco e memória: pode ser chamada em qualquer thread.
     */
    fun localFile(ctx: Context, item: FileItem): File? {
        if (item.isDir || !isMarked(ctx, item.id)) return null
        val f = copyIn(folderFor(ctx, item.id)) ?: return null
        return f.takeIf { item.size <= 0 || it.length() == item.size }
    }

    /** Uri da cópia local para outro app (ou os players do próprio app), com o nome do arquivo. */
    fun shareUri(ctx: Context, file: File): Uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", file)

    /** Selo "offline" no item (arquivo baixado, pasta mantida offline ou subpasta dela). */
    fun isMarked(ctx: Context, id: String): Boolean {
        if (!loaded) reload(ctx)
        return id in marked
    }

    /** O próprio item foi marcado (e não só faz parte de uma pasta marcada). */
    fun isPinned(ctx: Context, id: String): Boolean {
        if (!loaded) reload(ctx)
        return id in pinned
    }

    fun anyPins(ctx: Context): Boolean {
        if (!loaded) reload(ctx)
        return pinned.isNotEmpty()
    }

    /** Pasta mantida offline com parte do conteúdo ainda fora do aparelho (pausada, interrompida ou nova). */
    fun isPartial(ctx: Context, id: String): Boolean {
        if (!loaded) reload(ctx)
        return id in partial
    }

    @Synchronized
    private fun reload(ctx: Context) {
        val db = AppDb.get(ctx).readableDatabase
        val p = HashSet<String>()
        val pinDirs = HashSet<String>()
        db.rawQuery("SELECT id, is_dir FROM drive_pins", null).use { c ->
            while (c.moveToNext()) {
                p.add(c.getString(0))
                if (c.getInt(1) != 0) pinDirs.add(c.getString(0))
            }
        }
        val out = HashSet<String>(p)
        val parentOf = HashMap<String, String>()
        val missing = ArrayList<String>()
        val dirs = HashSet<String>()
        db.rawQuery("SELECT file_id, is_dir, local_size, parent FROM drive_offline", null).use { c ->
            while (c.moveToNext()) {
                val id = c.getString(0)
                val isDir = c.getInt(1) != 0
                if (isDir || c.getLong(2) >= 0) out.add(id)
                parentOf[id] = c.getString(3)
                if (isDir) dirs.add(id) else if (c.getLong(2) < 0) missing.add(c.getString(3))
            }
        }
        // Cada arquivo que falta marca a pasta dele e as de cima, até a marcação.
        val part = HashSet<String>()
        for (start in missing) {
            var id = start
            var guard = 0
            while (id.isNotEmpty() && id in dirs && part.add(id) && guard++ < 64) {
                if (id in pinDirs) break
                id = parentOf[id].orEmpty()
            }
        }
        // Pasta marcada que ainda não foi sincronizada: nada baixado.
        for (d in pinDirs) if (d !in dirs) part.add(d)
        pinned = p
        marked = out
        partial = part
        loaded = true
    }

    /** Andamento de uma marcação: arquivos e bytes no Drive e já no aparelho. */
    class PinStats(val files: Int, val have: Int, val bytes: Long, val haveBytes: Long)

    /** Fora da main thread. */
    fun pinStats(ctx: Context): Map<String, PinStats> {
        val out = HashMap<String, PinStats>()
        AppDb.get(ctx).readableDatabase.rawQuery(
            "SELECT pin_id, SUM(is_dir=0), SUM(is_dir=0 AND local_size>=0), SUM(CASE WHEN is_dir=0 AND size>0 THEN size ELSE 0 END), " +
                "SUM(CASE WHEN is_dir=0 AND local_size>0 THEN local_size ELSE 0 END) FROM drive_offline GROUP BY pin_id",
            null,
        ).use { c ->
            while (c.moveToNext()) out[c.getString(0)] = PinStats(c.getInt(1), c.getInt(2), c.getLong(3), c.getLong(4))
        }
        return out
    }

    fun isPaused(ctx: Context, pinId: String) = pinId in Prefs.get(ctx).driveOfflinePaused

    /** Pausa a marcação: o arquivo dela que estiver baixando para (a parte baixada fica para continuar). */
    fun pause(ctx: Context, pinId: String) {
        val p = Prefs.get(ctx)
        p.driveOfflinePaused = p.driveOfflinePaused + pinId
        if (currentPin == pinId) fileSig?.cancel()
        changed()
    }

    /** Retoma: tira da pausa e sincroniza (com a sincronização rodando, roda de novo no fim). */
    fun resume(ctx: Context, pinId: String) {
        val p = Prefs.get(ctx)
        p.driveOfflinePaused = p.driveOfflinePaused - pinId
        changed()
        if (network(ctx) == RESULT_OK) sync(ctx)
    }

    fun pauseAll(ctx: Context) {
        val ids = pins(ctx).map { it.id }
        if (ids.isEmpty()) return
        val p = Prefs.get(ctx)
        p.driveOfflinePaused = p.driveOfflinePaused + ids
        fileSig?.cancel()
        changed()
    }

    fun resumeAll(ctx: Context) {
        val p = Prefs.get(ctx)
        if (p.driveOfflinePaused.isEmpty()) return
        p.driveOfflinePaused = emptySet()
        changed()
        if (anyPins(ctx) && network(ctx) == RESULT_OK) sync(ctx)
    }

    fun pins(ctx: Context): List<Pin> =
        AppDb.get(ctx).readableDatabase.rawQuery("SELECT id, root_id, is_dir, name, path, parent FROM drive_pins ORDER BY name COLLATE NOCASE", null).use { c ->
            val out = ArrayList<Pin>(c.count)
            while (c.moveToNext()) out.add(Pin(c.getString(0), c.getLong(1), c.getInt(2) != 0, c.getString(3), c.getString(4), c.getString(5)))
            out
        }

    /** Espaço usado pelas cópias locais. Fora da main thread. */
    fun usedBytes(ctx: Context): Long = dir(ctx).walkTopDown().filter { it.isFile }.sumOf { it.length() }

    /**
     * Marca itens de uma pasta para ficarem offline. [parent] = id da pasta onde estão;
     * [parentPath] = caminho dela dentro da raiz ("" na raiz). Fora da main thread.
     */
    fun pin(ctx: Context, rootId: Long, parent: String, parentPath: String, items: List<FileItem>) {
        val w = AppDb.get(ctx).writableDatabase
        w.beginTransaction()
        try {
            for (it in items) {
                if (!it.isDir && DriveSource.isGoogleDoc(it)) continue
                w.insertWithOnConflict("drive_pins", null, ContentValues(7).apply {
                    put("id", it.id)
                    put("root_id", rootId)
                    put("is_dir", if (it.isDir) 1 else 0)
                    put("name", it.name)
                    put("path", if (it.isDir) listOf(parentPath, it.name).filter { s -> s.isNotEmpty() }.joinToString("/") else parentPath)
                    put("parent", parent)
                    put("added", System.currentTimeMillis())
                }, SQLiteDatabase.CONFLICT_REPLACE)
            }
            w.setTransactionSuccessful()
        } finally {
            w.endTransaction()
        }
        reload(ctx)
        changed()
    }

    /** Uma pasta pelo id e pelo caminho dentro da raiz (pastas de leitura do Index Music). */
    fun pinFolder(ctx: Context, rootId: Long, folderId: String, name: String, path: String) {
        AppDb.get(ctx).writableDatabase.insertWithOnConflict("drive_pins", null, ContentValues(7).apply {
            put("id", folderId)
            put("root_id", rootId)
            put("is_dir", 1)
            put("name", name)
            put("path", path)
            put("parent", "")
            put("added", System.currentTimeMillis())
        }, SQLiteDatabase.CONFLICT_REPLACE)
        reload(ctx)
        changed()
    }

    /** A pasta raiz inteira (o caminho dos filhos dela é ""). */
    fun pinRoot(ctx: Context, rootId: Long, folderId: String, name: String) {
        AppDb.get(ctx).writableDatabase.insertWithOnConflict("drive_pins", null, ContentValues(7).apply {
            put("id", folderId)
            put("root_id", rootId)
            put("is_dir", 1)
            put("name", name)
            put("path", "")
            put("parent", "")
            put("added", System.currentTimeMillis())
        }, SQLiteDatabase.CONFLICT_REPLACE)
        reload(ctx)
        changed()
    }

    /**
     * Desmarca e apaga as cópias que nenhuma outra marcação cobre (não precisa de rede).
     * Devolve quantos itens eram marcações (os outros só fazem parte de uma pasta marcada).
     * Fora da main thread.
     */
    fun unpin(ctx: Context, ids: Collection<String>): Int {
        val w = AppDb.get(ctx).writableDatabase
        var removed = 0
        w.beginTransaction()
        try {
            for (id in ids) {
                removed += w.delete("drive_pins", "id=?", arrayOf(id))
                w.delete("drive_offline", "pin_id=?", arrayOf(id))
            }
            w.setTransactionSuccessful()
        } finally {
            w.endTransaction()
        }
        if (removed == 0) return 0
        Prefs.get(ctx).let { pr -> pr.driveOfflinePaused = pr.driveOfflinePaused - ids.toSet() }
        if (currentPin in ids) fileSig?.cancel()
        val still = HashSet<String>()
        w.rawQuery("SELECT file_id FROM drive_offline", null).use { c -> while (c.moveToNext()) still.add(c.getString(0)) }
        val freed = ArrayList<String>()
        dir(ctx).listFiles()?.forEach { f ->
            val id = idOf(f.name)
            if (id !in still) {
                freed.add(id)
                f.deleteRecursively()
            }
        }
        // Sincronização em andamento: roda de novo no fim (apaga o que ela ainda baixar desta marcação).
        if (status.running) again = true
        reload(ctx)
        changed()
        if (freed.isNotEmpty()) rescanMusic(ctx, freed)
        return removed
    }

    /** Tira tudo do aparelho (Configurações). Fora da main thread. */
    fun clearAll(ctx: Context) {
        signal?.cancel()
        unpin(ctx, pins(ctx).map { it.id })
        dir(ctx).deleteRecursively()
        reload(ctx)
        changed()
    }

    // ---- Sincronização ----

    /**
     * Baixa o que falta, atualiza o que mudou e apaga o que saiu. Chamar com o app visível
     * (o serviço em primeiro plano exige).
     */
    fun sync(ctx: Context) {
        val app = ctx.applicationContext
        synchronized(this) {
            if (status.running) {
                again = true
                return
            }
            status = Status(true, 0, 0, RESULT_NONE)
        }
        changed()
        OfflineService.start(app)
        exec.execute {
            var result: Int
            do {
                again = false
                result = try {
                    doSync(app)
                } catch (e: OperationCanceledException) {
                    RESULT_CANCELLED
                } catch (e: Exception) {
                    Log.w(TAG, "offline", e)
                    RESULT_FAILED
                }
            } while (again && result == RESULT_OK)
            if (result == RESULT_OK) Prefs.get(app).driveOfflineSyncedAt = System.currentTimeMillis()
            signal = null
            OfflineService.finish(app, result)
            reload(app)
            status = Status(false, status.done, status.total, result, status.bytesTotal)
            changed()
        }
    }

    /** Abertura do app: sincroniza se a última foi há mais de 6 h (ou não terminou). */
    fun syncIfDue(ctx: Context) {
        val app = ctx.applicationContext
        if (System.currentTimeMillis() - Prefs.get(app).driveOfflineSyncedAt < 6 * 3600_000L) return
        if (!anyPins(app) || !DriveAuth.connected(app)) return
        if (network(app) != RESULT_OK) return
        sync(app)
    }

    fun cancel() = signal?.cancel()

    fun network(ctx: Context): Int {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork)
        if (caps == null || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return RESULT_NO_NETWORK
        if (Prefs.get(ctx).driveOfflineWifiOnly && cm.isActiveNetworkMetered) return RESULT_WAIT_WIFI
        return RESULT_OK
    }

    private class Want(val item: FileItem, val pin: String, val parent: String)

    private fun doSync(ctx: Context): Int {
        network(ctx).let { if (it != RESULT_OK) return it }
        val sig = CancellationSignal()
        signal = sig
        val cache = ListingCache(ctx)
        val want = LinkedHashMap<String, Want>()
        val dirs = LinkedHashMap<String, String>() // pasta -> marcação
        val dirParent = HashMap<String, String>()
        // 1. O que as marcações cobrem hoje no Drive (e a listagem salva, para navegar sem rede).
        for (p in pins(ctx)) {
            sig.throwIfCanceled()
            val root = Roots.get(ctx, p.rootId)
            if (root == null || !root.isDrive || Vault.isHiddenRoot(ctx, root)) continue
            if (p.isDir) {
                fun walk(id: String, parent: String, path: String, depth: Int) {
                    if (depth > 32 || id in dirs) return
                    sig.throwIfCanceled()
                    val items = DriveApi.children(ctx, id)
                    cache.write(p.rootId, id, path, items)
                    dirs[id] = p.id
                    dirParent[id] = parent
                    for (it in items) {
                        if (it.isDir) {
                            if (!Vault.isHidden(ctx, p.rootId, it.id)) walk(it.id, id, if (path.isEmpty()) it.name else "$path/${it.name}", depth + 1)
                        } else if (!DriveSource.isGoogleDoc(it)) {
                            want.putIfAbsent(it.id, Want(it, p.id, id))
                        }
                    }
                }
                walk(p.id, "", p.path, 0)
            } else {
                val it = DriveApi.children(ctx, p.parent).firstOrNull { c -> c.id == p.id }
                if (it != null) want.putIfAbsent(it.id, Want(it, p.id, p.parent)) else Log.i(TAG, "offline: arquivo marcado saiu do Drive")
            }
        }
        // 2. Registro do que fica no aparelho (cópia boa = mesmo tamanho e data >= a do Drive).
        val db = AppDb.get(ctx).writableDatabase
        val local = HashMap<String, Long>()
        db.rawQuery("SELECT file_id, local_modified FROM drive_offline WHERE is_dir=0 AND local_size>=0", null).use { c ->
            while (c.moveToNext()) local[c.getString(0)] = c.getLong(1)
        }
        fun good(w: Want): File? {
            val f = copyIn(folderFor(ctx, w.item.id)) ?: return null
            val at = local[w.item.id] ?: return null
            return f.takeIf { it.length() == w.item.size && at >= w.item.modified }
        }
        val todo = ArrayList<Want>()
        val paused = Prefs.get(ctx).driveOfflinePaused
        db.beginTransaction()
        try {
            db.delete("drive_offline", null, null)
            for ((id, pin) in dirs) db.insertWithOnConflict("drive_offline", null, row(id, pin, true, -1, 0, dirParent[id].orEmpty(), -1), SQLiteDatabase.CONFLICT_IGNORE)
            for ((id, w) in want) {
                var f = good(w)
                // Renomeado no Drive: a cópia acompanha o nome (o conteúdo é o mesmo).
                if (f != null && f.name != safeName(w.item.name)) {
                    val to = File(f.parentFile, safeName(w.item.name))
                    if (f.renameTo(to)) f = to
                }
                if (f == null && w.pin !in paused) todo.add(w)
                db.insertWithOnConflict("drive_offline", null, row(id, w.pin, false, f?.length() ?: -1, if (f != null) local[id] ?: 0 else 0, w.parent, w.item.size), SQLiteDatabase.CONFLICT_IGNORE)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        // 3. Cópias que ninguém mais quer (desmarcadas ou que saíram do Drive).
        val d = dir(ctx).apply { mkdirs() }
        val gone = ArrayList<String>()
        d.listFiles()?.forEach { f ->
            val id = idOf(f.name)
            if (id !in want) {
                gone.add(id)
                f.deleteRecursively()
            }
        }
        reload(ctx)
        val bytesTotal = todo.sumOf { it.item.size.coerceAtLeast(0) }
        bytesDone = 0
        current = null
        status = Status(true, 0, todo.size, RESULT_NONE, bytesTotal)
        OfflineService.progress(ctx, 0, todo.size)
        changed()
        // 4. Downloads (novos e alterados).
        val fresh = ArrayList<String>()
        var result = RESULT_OK
        try {
            for ((i, w) in todo.withIndex()) {
                sig.throwIfCanceled()
                if (d.usableSpace - w.item.size < FREE_MARGIN) {
                    result = RESULT_NO_SPACE
                    break
                }
                network(ctx).let { if (it != RESULT_OK) return it }
                // Pausada enquanto esperava a vez.
                if (w.pin in Prefs.get(ctx).driveOfflinePaused) continue
                val folder = folderFor(ctx, w.item.id)
                val f = File(folder, safeName(w.item.name))
                // Parte já baixada desta mesma versão (pausa ou queda): continua dela.
                val part = File(folder, "${f.name}.${w.item.modified}.part")
                folder.listFiles()?.forEach { if (it != part) it.deleteRecursively() } // versão antiga (ou nome antigo)
                folder.mkdirs()
                current = part
                val fsig = CancellationSignal()
                fileSig = fsig
                currentPin = w.pin
                val entry = Transfers.begin(Transfers.OFFLINE, w.item.name, w.item.size).apply { tag = w.pin }
                var skip = false
                try {
                    if (w.item.size == 0L) f.writeBytes(ByteArray(0)) else fetch(ctx, w.item, part, f, sig, fsig, entry)
                    db.update("drive_offline", ContentValues(2).apply {
                        put("local_size", f.length())
                        put("local_modified", w.item.modified)
                    }, "file_id=?", arrayOf(w.item.id))
                    fresh.add(w.item.id)
                    synchronized(this) { marked = marked + w.item.id }
                } catch (e: OperationCanceledException) {
                    // Pausa só desta pasta: guarda a parte e segue com as outras.
                    if (sig.isCanceled || !fsig.isCanceled) throw e
                    skip = true
                } catch (e: Exception) {
                    if (e is AuthRequired) throw e
                    Log.w(TAG, "offline: download falhou", e)
                    // A parte fica: a próxima sincronização continua dela.
                    result = RESULT_FAILED
                } finally {
                    Transfers.end(entry)
                    fileSig = null
                    currentPin = null
                }
                if (skip) {
                    current = null
                    bytesDone += w.item.size.coerceAtLeast(0)
                    status = Status(true, i + 1, todo.size, RESULT_NONE, bytesTotal)
                    changed()
                    continue
                }
                current = null
                bytesDone += w.item.size.coerceAtLeast(0)
                status = Status(true, i + 1, todo.size, RESULT_NONE, bytesTotal)
                OfflineService.progress(ctx, i + 1, todo.size)
                changed()
            }
        } finally {
            current = null
            if (fresh.isNotEmpty() || gone.isNotEmpty()) rescanMusic(ctx, fresh + gone)
        }
        return result
    }

    /**
     * Músicas que ganharam (ou perderam) a cópia local: com ela as tags são lidas do arquivo
     * (antes, só pelo nome). Saem do índice e a varredura lê de novo.
     */
    private fun rescanMusic(ctx: Context, ids: List<String>) {
        val w = AppDb.get(ctx).writableDatabase
        w.beginTransaction()
        try {
            for (id in ids) w.delete("music_tracks", "doc_id=?", arrayOf(id))
            w.setTransactionSuccessful()
        } finally {
            w.endTransaction()
        }
        main.post { MusicScanner.start(ctx, 0) }
    }

    private fun row(id: String, pin: String, dir: Boolean, size: Long, modified: Long, parent: String, driveSize: Long) = ContentValues(7).apply {
        put("file_id", id)
        put("pin_id", pin)
        put("is_dir", if (dir) 1 else 0)
        put("local_size", size)
        put("local_modified", modified)
        put("parent", parent)
        put("size", driveSize)
    }

    /**
     * Baixa para [part] continuando do que já houver (Range) e renomeia para [dest] no fim.
     * [sig] cancela a sincronização; [fsig], só este arquivo (pausa da pasta).
     */
    private fun fetch(ctx: Context, item: FileItem, part: File, dest: File, sig: CancellationSignal, fsig: CancellationSignal, entry: Transfers.Entry) {
        var from = part.length()
        if (item.size > 0 && from > item.size) {
            part.delete()
            from = 0
        }
        entry.set(from)
        if (item.size <= 0 || from < item.size) {
            val c = DriveApi.openRange(ctx, item.id, from)
            try {
                val code = c.responseCode
                if (code != 416) {
                    // Servidor ignorou o Range: recomeça do zero.
                    val append = code == 206 && from > 0
                    if (!append) entry.set(0)
                    c.inputStream.use { input ->
                        java.io.FileOutputStream(part, append).use { out ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                sig.throwIfCanceled()
                                fsig.throwIfCanceled()
                                val n = input.read(buf)
                                if (n < 0) break
                                out.write(buf, 0, n)
                                entry.add(n.toLong())
                            }
                        }
                    }
                }
            } finally {
                c.disconnect()
            }
        }
        // Conexão encerrada antes do fim: a parte fica para continuar depois.
        if (item.size > 0 && part.length() != item.size) throw java.io.IOException("download incompleto")
        if (!part.renameTo(dest)) throw java.io.IOException("não foi possível salvar o arquivo")
    }

    /** Ids do Drive só têm letras, números, "-" e "_"; o resto vira "%xx" por segurança. */
    private fun safe(id: String): String = buildString {
        for (c in id) if (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '-' || c == '_') append(c) else append('%').append("%02x".format(c.code and 0xff))
    }

    private fun idOf(name: String): String {
        if ('%' !in name) return name
        val sb = StringBuilder()
        var i = 0
        while (i < name.length) {
            if (name[i] == '%' && i + 2 < name.length) {
                sb.append(name.substring(i + 1, i + 3).toInt(16).toChar())
                i += 3
            } else {
                sb.append(name[i])
                i++
            }
        }
        return sb.toString()
    }

    private fun safeName(s: String) = s.replace(Regex("[\\\\/:*?\"<>|\\u0000]"), "_").take(120).ifEmpty { "arquivo" }
}
